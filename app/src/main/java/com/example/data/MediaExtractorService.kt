package com.example.data

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat as AndroidMediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import com.example.model.FetchedMediaInfo
import com.example.model.FormatChoice
import com.example.model.MediaFormat
import com.example.model.MediaQuality
import com.example.model.PlaylistEntry
import com.example.security.UrlSafetyValidator
import com.example.security.UrlValidationResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.TimeUnit

class MediaExtractorService(private val appContext: Context) {

  companion object {
    private const val TAG = "MediaExtractor"
    private const val MAX_DURATION_SECONDS = 3600L // 60 min cap
    private const val MAX_FILE_SIZE_BYTES = 500L * 1024L * 1024L // 500 MB cap

    private const val UA_DEFAULT = "LinkGrab/1.0 Android"
    private const val UA_ANDROID_VR =
      "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
    private const val UA_IOS =
      "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X; en_US)"
    private const val UA_ANDROID =
      "com.google.android.youtube/20.10.38 (Linux; U; Android 14; en_US) gzip"
  }

  private val ssrfSafeDns =
    object : Dns {
      override fun lookup(hostname: String): List<InetAddress> {
        val addresses = Dns.SYSTEM.lookup(hostname)
        val safe = addresses.filter { UrlSafetyValidator.isSafePublicAddress(it) }
        if (safe.isEmpty()) {
          throw IOException("Blocked connection to private or restricted IP address for host: $hostname")
        }
        return safe
      }
    }

  private val client: OkHttpClient =
    OkHttpClient.Builder()
      .dns(ssrfSafeDns)
      .connectTimeout(15, TimeUnit.SECONDS)
      .readTimeout(45, TimeUnit.SECONDS)
      .followRedirects(true)
      .followSslRedirects(true)
      .build()

  suspend fun fetchMediaInfo(
    rawUrl: String,
    customBackendUrl: String,
    firebaseIdToken: String?,
  ): Result<FetchedMediaInfo> =
    withContext(Dispatchers.IO) {
      try {
        val validation = UrlSafetyValidator.validate(rawUrl)
        if (validation is UrlValidationResult.Invalid) {
          return@withContext Result.failure(IllegalArgumentException(validation.reason))
        }
        val valid = validation as UrlValidationResult.Valid

        // 1. Optional custom Cloud Functions / Cloud Run yt-dlp backend
        val trimmedBackend = customBackendUrl.trim().trimEnd('/')
        if (trimmedBackend.isNotEmpty() && !firebaseIdToken.isNullOrBlank()) {
          val backendCheck = UrlSafetyValidator.validate(trimmedBackend)
          if (backendCheck is UrlValidationResult.Valid) {
            val remoteResult =
              fetchFromBackend(backendCheck.normalizedUrl, valid.normalizedUrl, firebaseIdToken)
            if (remoteResult.isSuccess) return@withContext remoteResult
          }
        }

        // 2. Native YouTube extraction (video + playlist)
        if (isYouTubeHost(valid.host)) {
          val ytInfo = tryExtractYouTube(valid.normalizedUrl, valid.host, hasBackend = trimmedBackend.isNotEmpty())
          if (ytInfo != null) {
            return@withContext Result.success(ytInfo)
          }
        }

        // 3. Native Vimeo extraction
        if (valid.host.contains("vimeo.com")) {
          val vimeoInfo = tryExtractVimeo(valid.normalizedUrl, valid.host)
          if (vimeoInfo != null) {
            return@withContext Result.success(vimeoInfo)
          }
        }

        // 4. Direct media file inspection (MP4, WebM, MP3, M4A, etc.)
        val directInfo = tryInspectDirectMedia(valid.normalizedUrl, valid.host)
        if (directInfo != null) {
          return@withContext Result.success(directInfo)
        }

        // 5. Public oEmbed fallback (SoundCloud, etc.)
        val oembedInfo = tryFetchOEmbed(valid.normalizedUrl, valid.host)
        if (oembedInfo != null) {
          return@withContext Result.success(oembedInfo)
        }

        // 6. HTML OpenGraph / <video> / <source> tag extraction
        val ogInfo = tryFetchOpenGraphMetadata(valid.normalizedUrl, valid.host)
        if (ogInfo != null) {
          return@withContext Result.success(ogInfo)
        }

        Result.failure(
          IllegalStateException(
            "Unable to extract playable media from this URL. Try a direct MP4/MP3/M4A link, YouTube, Vimeo, or configure a Cloud Run backend in Settings."
          )
        )
      } catch (e: Exception) {
        Log.w(TAG, "Failed to fetch media info", e)
        Result.failure(e)
      }
    }

  private fun isYouTubeHost(host: String): Boolean =
    host == "youtu.be" ||
      host.endsWith(".youtu.be") ||
      host == "youtube.com" ||
      host.endsWith(".youtube.com") ||
      host == "youtube-nocookie.com" ||
      host.endsWith(".youtube-nocookie.com")

  private fun extractYouTubeVideoId(url: String): String? {
    val parsed = Uri.parse(url)
    val host = parsed.host?.lowercase(Locale.US).orEmpty()
    if (host.contains("youtu.be")) {
      return parsed.pathSegments.firstOrNull()?.takeIf { it.length == 11 }
    }
    parsed.getQueryParameter("v")?.takeIf { it.length == 11 }?.let { return it }
    val segments = parsed.pathSegments
    val markerIdx = segments.indexOfFirst { it == "shorts" || it == "live" || it == "embed" || it == "v" }
    if (markerIdx >= 0 && markerIdx + 1 < segments.size) {
      return segments[markerIdx + 1].takeIf { it.length == 11 }
    }
    return null
  }

  private fun extractYouTubePlaylistId(url: String): String? =
    Uri.parse(url).getQueryParameter("list")?.takeIf { it.length >= 8 }

  private data class InnertubeClientConfig(
    val clientName: String,
    val clientNameHeaderId: String,
    val clientVersion: String,
    val userAgent: String,
    val deviceMake: String? = null,
    val deviceModel: String? = null,
    val osName: String? = null,
    val osVersion: String? = null,
    val androidSdkVersion: Int? = null,
  )

  private fun tryExtractYouTube(
    url: String,
    host: String,
    hasBackend: Boolean,
  ): FetchedMediaInfo? {
    val videoId = extractYouTubeVideoId(url)
    val playlistId = extractYouTubePlaylistId(url)
    val playlistItems =
      if (playlistId != null) tryFetchYouTubePlaylist(playlistId) else emptyList()

    val targetVideoId =
      videoId ?: playlistItems.firstOrNull()?.let { extractYouTubeVideoId(it.url) }

    if (targetVideoId == null) {
      if (playlistItems.isNotEmpty()) {
        return FetchedMediaInfo(
          sourceUrl = url,
          directMediaUrl = null,
          title = "YouTube Playlist (${playlistItems.size} items)",
          uploader = "YouTube",
          durationSeconds = null,
          durationText = "${playlistItems.size} videos",
          thumbnailUrl = null,
          sourceHost = host,
          isDirectDownloadable = true,
          requiresCloudBackend = false,
          availableFormats =
            listOf(
              FormatChoice(MediaFormat.MP4, MediaQuality.Q_720P),
              FormatChoice(MediaFormat.MP4, MediaQuality.Q_360P),
              FormatChoice(MediaFormat.M4A, MediaQuality.Q_256KBPS),
            ),
          playlistItems = playlistItems,
        )
      }
      return null
    }

    val clients =
      listOf(
        InnertubeClientConfig(
          clientName = "ANDROID_VR",
          clientNameHeaderId = "28",
          clientVersion = "1.60.19",
          userAgent = UA_ANDROID_VR,
          deviceMake = "Oculus",
          deviceModel = "Quest 3",
          osName = "Android",
          osVersion = "12L",
          androidSdkVersion = 32,
        ),
        InnertubeClientConfig(
          clientName = "IOS",
          clientNameHeaderId = "5",
          clientVersion = "20.10.4",
          userAgent = UA_IOS,
          deviceMake = "Apple",
          deviceModel = "iPhone16,2",
          osName = "iPhone",
          osVersion = "18.3.2.22D82",
        ),
        InnertubeClientConfig(
          clientName = "ANDROID",
          clientNameHeaderId = "3",
          clientVersion = "20.10.38",
          userAgent = UA_ANDROID,
          osName = "Android",
          osVersion = "14",
          androidSdkVersion = 34,
        ),
      )

    for (cfg in clients) {
      val extracted = queryInnertubePlayer(targetVideoId, url, host, playlistItems, cfg, hasBackend)
      if (extracted != null) {
        return extracted
      }
    }

    // Fallback to oEmbed so at least metadata loads cleanly
    return tryFetchOEmbed(url, host)
  }

  private fun queryInnertubePlayer(
    videoId: String,
    sourceUrl: String,
    host: String,
    playlistItems: List<PlaylistEntry>,
    cfg: InnertubeClientConfig,
    hasBackend: Boolean,
  ): FetchedMediaInfo? {
    return try {
      val clientJson =
        JSONObject().apply {
          put("clientName", cfg.clientName)
          put("clientVersion", cfg.clientVersion)
          put("hl", "en")
          put("gl", "US")
          cfg.deviceMake?.let { put("deviceMake", it) }
          cfg.deviceModel?.let { put("deviceModel", it) }
          cfg.osName?.let { put("osName", it) }
          cfg.osVersion?.let { put("osVersion", it) }
          cfg.androidSdkVersion?.let { put("androidSdkVersion", it) }
        }
      val payload =
        JSONObject()
          .apply {
            put("context", JSONObject().put("client", clientJson))
            put("videoId", videoId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
          }
          .toString()

      val req =
        Request.Builder()
          .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
          .header("User-Agent", cfg.userAgent)
          .header("X-YouTube-Client-Name", cfg.clientNameHeaderId)
          .header("X-YouTube-Client-Version", cfg.clientVersion)
          .header("Content-Type", "application/json")
          .header("Origin", "https://www.youtube.com")
          .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
          .build()

      val json =
        client.newCall(req).execute().use { resp ->
          if (!resp.isSuccessful) return null
          JSONObject(resp.body?.string().orEmpty())
        }

      val playability = json.optJSONObject("playabilityStatus")?.optString("status")
      if (playability != "OK") return null

      val details = json.optJSONObject("videoDetails") ?: return null
      val durationSec = details.optString("lengthSeconds").toLongOrNull()
      if (durationSec != null && durationSec > MAX_DURATION_SECONDS) {
        throw IllegalArgumentException("Media exceeds the 60-minute safety duration limit.")
      }

      val title = details.optString("title", "YouTube Video").take(280)
      val uploader = details.optString("author", "YouTube Creator").take(180)
      val thumbs = details.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
      val thumbnailUrl =
        if (thumbs != null && thumbs.length() > 0) {
          thumbs.getJSONObject(thumbs.length() - 1).optString("url").takeIf { it.isNotBlank() }
        } else {
          "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"
        }

      val streaming = json.optJSONObject("streamingData") ?: return null
      val muxedFormats = streaming.optJSONArray("formats") ?: JSONArray()
      val adaptiveFormats = streaming.optJSONArray("adaptiveFormats") ?: JSONArray()

      data class RawStream(
        val url: String,
        val mimeType: String,
        val height: Int,
        val bitrate: Long,
        val contentLength: Long?,
      )

      fun parseStreams(arr: JSONArray): List<RawStream> =
        buildList {
          for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val directUrl = item.optString("url")
            if (directUrl.isBlank()) continue
            if (UrlSafetyValidator.validate(directUrl) !is UrlValidationResult.Valid) continue
            add(
              RawStream(
                url = directUrl,
                mimeType = item.optString("mimeType").lowercase(Locale.US),
                height = item.optInt("height", 0),
                bitrate = item.optLong("bitrate", 0L),
                contentLength = item.optString("contentLength").toLongOrNull(),
              )
            )
          }
        }

      val muxed = parseStreams(muxedFormats).filter { it.mimeType.contains("video/mp4") }
      val adaptiveVideoMp4 =
        parseStreams(adaptiveFormats)
          .filter { it.mimeType.contains("video/mp4") && it.mimeType.contains("avc1") }
      val adaptiveAudioM4a =
        parseStreams(adaptiveFormats)
          .filter { it.mimeType.contains("audio/mp4") }
          .sortedByDescending { it.bitrate }

      val bestAudio = adaptiveAudioM4a.firstOrNull()
      val probeUrl = muxed.firstOrNull()?.url ?: bestAudio?.url ?: return null
      if (!verifyStreamReachable(probeUrl, cfg.userAgent)) {
        return null
      }

      val choices = mutableListOf<FormatChoice>()

      fun addVideoQuality(quality: MediaQuality, targetHeight: Int) {
        val muxedMatch = muxed.firstOrNull { it.height in (targetHeight - 40)..(targetHeight + 40) }
        if (muxedMatch != null) {
          choices.add(
            FormatChoice(
              format = MediaFormat.MP4,
              quality = quality,
              sizeLabel = muxedMatch.contentLength?.let(::formatFileSize),
              available = true,
              directVideoUrl = muxedMatch.url,
              directAudioUrl = null,
              requestUserAgent = cfg.userAgent,
            )
          )
          return
        }
        val adaptiveMatch =
          adaptiveVideoMp4
            .filter { it.height in (targetHeight - 60)..(targetHeight + 60) }
            .maxByOrNull { it.bitrate }
        if (adaptiveMatch != null && bestAudio != null) {
          val estSize =
            if (adaptiveMatch.contentLength != null && bestAudio.contentLength != null) {
              formatFileSize(adaptiveMatch.contentLength + bestAudio.contentLength)
            } else {
              null
            }
          choices.add(
            FormatChoice(
              format = MediaFormat.MP4,
              quality = quality,
              sizeLabel = estSize,
              available = true,
              directVideoUrl = adaptiveMatch.url,
              directAudioUrl = bestAudio.url,
              requestUserAgent = cfg.userAgent,
            )
          )
        }
      }

      addVideoQuality(MediaQuality.Q_1080P, 1080)
      addVideoQuality(MediaQuality.Q_720P, 720)
      addVideoQuality(MediaQuality.Q_360P, 360)

      // Fallback if video has unusual height (e.g. vertical Shorts)
      if (choices.isEmpty() && muxed.isNotEmpty()) {
        val bestMuxed = muxed.maxByOrNull { it.height }!!
        choices.add(
          FormatChoice(
            format = MediaFormat.MP4,
            quality = if (bestMuxed.height >= 680) MediaQuality.Q_720P else MediaQuality.Q_360P,
            sizeLabel = bestMuxed.contentLength?.let(::formatFileSize),
            available = true,
            directVideoUrl = bestMuxed.url,
            directAudioUrl = null,
            requestUserAgent = cfg.userAgent,
          )
        )
      }

      if (bestAudio != null) {
        choices.add(
          FormatChoice(
            format = MediaFormat.M4A,
            quality = MediaQuality.Q_256KBPS,
            sizeLabel = bestAudio.contentLength?.let(::formatFileSize),
            available = true,
            directVideoUrl = null,
            directAudioUrl = bestAudio.url,
            requestUserAgent = cfg.userAgent,
          )
        )
      }

      if (hasBackend) {
        choices.add(FormatChoice(MediaFormat.MP3, MediaQuality.Q_320KBPS, null, true))
      }

      if (choices.isEmpty()) return null

      FetchedMediaInfo(
        sourceUrl = sourceUrl,
        directMediaUrl = choices.firstOrNull()?.let { it.directVideoUrl ?: it.directAudioUrl },
        title = title,
        uploader = uploader,
        durationSeconds = durationSec,
        durationText = durationSec?.let(::formatDuration) ?: "YouTube Video",
        thumbnailUrl = thumbnailUrl,
        sourceHost = host,
        isDirectDownloadable = true,
        requiresCloudBackend = false,
        availableFormats = choices,
        playlistItems = playlistItems,
        contentLengthBytes = muxed.firstOrNull()?.contentLength ?: bestAudio?.contentLength,
      )
    } catch (e: IllegalArgumentException) {
      throw e
    } catch (e: Exception) {
      Log.w(TAG, "Innertube client ${cfg.clientName} failed", e)
      null
    }
  }

  private fun verifyStreamReachable(streamUrl: String, userAgent: String): Boolean {
    return try {
      val req =
        Request.Builder()
          .url(streamUrl)
          .header("User-Agent", userAgent)
          .header("Range", "bytes=0-0")
          .get()
          .build()
      client.newCall(req).execute().use { resp ->
        resp.isSuccessful || resp.code == 206
      }
    } catch (_: Exception) {
      false
    }
  }

  private fun tryFetchYouTubePlaylist(playlistId: String): List<PlaylistEntry> {
    return try {
      val payload =
        JSONObject()
          .apply {
            put(
              "context",
              JSONObject()
                .put(
                  "client",
                  JSONObject().apply {
                    put("clientName", "WEB")
                    put("clientVersion", "2.20250201.00.00")
                    put("hl", "en")
                    put("gl", "US")
                  },
                ),
            )
            put("browseId", if (playlistId.startsWith("VL")) playlistId else "VL$playlistId")
          }
          .toString()

      val req =
        Request.Builder()
          .url("https://www.youtube.com/youtubei/v1/browse?prettyPrint=false")
          .header("Content-Type", "application/json")
          .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
          .build()

      val json =
        client.newCall(req).execute().use { resp ->
          if (!resp.isSuccessful) return emptyList()
          JSONObject(resp.body?.string().orEmpty())
        }

      val results = mutableListOf<PlaylistEntry>()
      collectPlaylistVideoRenderers(json, results)
      results.distinctBy { it.id }.take(30)
    } catch (_: Exception) {
      emptyList()
    }
  }

  private fun collectPlaylistVideoRenderers(node: Any?, out: MutableList<PlaylistEntry>) {
    if (out.size >= 30 || node == null) return
    when (node) {
      is JSONObject -> {
        val renderer = node.optJSONObject("playlistVideoRenderer")
        if (renderer != null) {
          val vid = renderer.optString("videoId")
          val title =
            renderer
              .optJSONObject("title")
              ?.optJSONArray("runs")
              ?.optJSONObject(0)
              ?.optString("text")
              .orEmpty()
          val lengthText =
            renderer.optJSONObject("lengthText")?.optString("simpleText").orEmpty().ifBlank { "--:--" }
          if (vid.isNotBlank() && title.isNotBlank()) {
            out.add(
              PlaylistEntry(
                id = vid,
                title = title,
                durationText = lengthText,
                url = "https://www.youtube.com/watch?v=$vid",
                selected = true,
              )
            )
          }
        }
        val keys = node.keys()
        while (keys.hasNext()) {
          collectPlaylistVideoRenderers(node.opt(keys.next()), out)
        }
      }
      is JSONArray -> {
        for (i in 0 until node.length()) {
          collectPlaylistVideoRenderers(node.opt(i), out)
        }
      }
    }
  }

  private fun tryExtractVimeo(url: String, host: String): FetchedMediaInfo? {
    val idMatch = Regex("""vimeo\.com/(?:video/)?(\d+)""").find(url) ?: return null
    val vimeoId = idMatch.groupValues[1]
    val req =
      Request.Builder()
        .url("https://player.vimeo.com/video/$vimeoId/config")
        .header("User-Agent", UA_DEFAULT)
        .build()
    return try {
      client.newCall(req).execute().use { resp ->
        if (!resp.isSuccessful) return null
        val json = JSONObject(resp.body?.string().orEmpty())
        val video = json.optJSONObject("video") ?: return null
        val title = video.optString("title", "Vimeo Video").take(280)
        val uploader = video.optJSONObject("owner")?.optString("name", host) ?: host
        val durationSec = video.optLong("duration", 0L).takeIf { it > 0L }
        val thumb = video.optJSONObject("thumbs")?.optString("base")?.takeIf { it.isNotBlank() }
        val progressive =
          json.optJSONObject("request")?.optJSONObject("files")?.optJSONArray("progressive")
            ?: return null

        val choices = mutableListOf<FormatChoice>()
        for (i in 0 until progressive.length()) {
          val stream = progressive.optJSONObject(i) ?: continue
          val streamUrl = stream.optString("url")
          if (UrlSafetyValidator.validate(streamUrl) !is UrlValidationResult.Valid) continue
          val height = stream.optInt("height", 0)
          val quality =
            when {
              height >= 1000 -> MediaQuality.Q_1080P
              height >= 680 -> MediaQuality.Q_720P
              else -> MediaQuality.Q_360P
            }
          choices.add(
            FormatChoice(
              format = MediaFormat.MP4,
              quality = quality,
              available = true,
              directVideoUrl = streamUrl,
              requestUserAgent = UA_DEFAULT,
            )
          )
        }
        val distinct = choices.distinctBy { it.format to it.quality }
        if (distinct.isEmpty()) return null

        FetchedMediaInfo(
          sourceUrl = url,
          directMediaUrl = distinct.first().directVideoUrl,
          title = title,
          uploader = uploader.take(180),
          durationSeconds = durationSec,
          durationText = durationSec?.let(::formatDuration) ?: "Vimeo Video",
          thumbnailUrl = thumb,
          sourceHost = host,
          isDirectDownloadable = true,
          requiresCloudBackend = false,
          availableFormats = distinct,
        )
      }
    } catch (_: Exception) {
      null
    }
  }

  private fun fetchFromBackend(
    backendBaseUrl: String,
    targetUrl: String,
    idToken: String,
  ): Result<FetchedMediaInfo> {
    return try {
      val payload = JSONObject().apply { put("url", targetUrl) }.toString()
      val request =
        Request.Builder()
          .url("$backendBaseUrl/fetchMediaInfo")
          .header("Authorization", "Bearer $idToken")
          .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
          .build()

      client.newCall(request).execute().use { resp ->
        val bodyStr = resp.body?.string().orEmpty()
        if (!resp.isSuccessful) {
          val errMsg =
            runCatching { JSONObject(bodyStr).optString("error") }.getOrNull().orEmpty()
          return Result.failure(
            IOException(errMsg.ifBlank { "Backend returned HTTP ${resp.code}" })
          )
        }
        val json = JSONObject(bodyStr)
        val durationSec = json.optLong("durationSeconds", 0L).takeIf { it > 0L }
        if (durationSec != null && durationSec > MAX_DURATION_SECONDS) {
          return Result.failure(
            IllegalArgumentException("Media exceeds the 60-minute safety duration limit.")
          )
        }
        val playlistJson = json.optJSONArray("playlistItems")
        val playlist =
          buildList {
            if (playlistJson != null) {
              for (i in 0 until playlistJson.length()) {
                val item = playlistJson.getJSONObject(i)
                add(
                  PlaylistEntry(
                    id = item.optString("id", "item_$i"),
                    title = item.optString("title", "Track ${i + 1}"),
                    durationText = item.optString("durationText", "--:--"),
                    url = item.optString("url", targetUrl),
                    selected = true,
                  )
                )
              }
            }
          }
        val formatsJson = json.optJSONArray("formats")
        val formats =
          buildList {
            if (formatsJson != null && formatsJson.length() > 0) {
              for (i in 0 until formatsJson.length()) {
                val f = formatsJson.getJSONObject(i)
                add(
                  FormatChoice(
                    format = MediaFormat.fromString(f.optString("format")),
                    quality = MediaQuality.fromLabel(f.optString("quality")),
                    sizeLabel = f.optString("sizeLabel").takeIf { it.isNotBlank() },
                    available = f.optBoolean("available", true),
                  )
                )
              }
            } else {
              addAll(defaultVideoAndAudioFormats())
            }
          }

        Result.success(
          FetchedMediaInfo(
            sourceUrl = targetUrl,
            directMediaUrl = json.optString("directMediaUrl").takeIf { it.isNotBlank() },
            title = json.optString("title", "Untitled Media").take(280),
            uploader = json.optString("uploader", "Unknown Creator").take(180),
            durationSeconds = durationSec,
            durationText = durationSec?.let(::formatDuration) ?: json.optString("durationText", "Live / Unknown"),
            thumbnailUrl = json.optString("thumbnail").takeIf { it.isNotBlank() },
            sourceHost = json.optString("sourceHost", "Cloud Extractor"),
            isDirectDownloadable = true,
            requiresCloudBackend = false,
            availableFormats = formats,
            playlistItems = playlist,
            contentLengthBytes = json.optLong("contentLengthBytes", 0L).takeIf { it > 0L },
          )
        )
      }
    } catch (e: Exception) {
      Result.failure(e)
    }
  }

  private fun tryInspectDirectMedia(url: String, host: String): FetchedMediaInfo? {
    val lowerPath = url.substringBefore('?').lowercase(Locale.US)
    val looksLikeMediaExt =
      listOf(".mp4", ".m4v", ".webm", ".mov", ".mp3", ".m4a", ".aac", ".ogg", ".wav")
        .any { lowerPath.endsWith(it) }

    val headRequest =
      Request.Builder()
        .url(url)
        .head()
        .header("User-Agent", UA_DEFAULT)
        .build()

    var contentType = ""
    var contentLength: Long? = null
    try {
      client.newCall(headRequest).execute().use { response ->
        if (response.isSuccessful) {
          contentType = response.header("Content-Type").orEmpty().lowercase(Locale.US)
          contentLength = response.header("Content-Length")?.toLongOrNull()
        }
      }
    } catch (_: Exception) {
      if (!looksLikeMediaExt) return null
    }

    val isVideo =
      contentType.startsWith("video/") ||
        lowerPath.endsWith(".mp4") ||
        lowerPath.endsWith(".webm") ||
        lowerPath.endsWith(".mov") ||
        lowerPath.endsWith(".m4v")
    val isAudio =
      contentType.startsWith("audio/") ||
        lowerPath.endsWith(".mp3") ||
        lowerPath.endsWith(".m4a") ||
        lowerPath.endsWith(".aac") ||
        lowerPath.endsWith(".ogg") ||
        lowerPath.endsWith(".wav")

    if (!isVideo && !isAudio) return null

    if (contentLength != null && contentLength > MAX_FILE_SIZE_BYTES) {
      throw IllegalArgumentException("File size exceeds the 500 MB safety limit.")
    }

    var title =
      Uri.parse(url).lastPathSegment?.substringBeforeLast('.')?.replace('_', ' ')?.replace('-', ' ')
        ?.takeIf { it.isNotBlank() } ?: "Direct Media File"
    var uploader = host
    var durationSeconds: Long? = null
    var height: Int? = null

    val retriever = MediaMetadataRetriever()
    try {
      retriever.setDataSource(url, emptyMap())
      retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
        ?.takeIf { it.isNotBlank() }
        ?.let { title = it }
      retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
        ?.takeIf { it.isNotBlank() }
        ?.let { uploader = it }
      retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
        ?.toLongOrNull()
        ?.let { ms -> durationSeconds = (ms / 1000L).coerceAtLeast(1L) }
      height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
    } catch (_: Exception) {
      // Proceed with header metadata
    } finally {
      runCatching { retriever.release() }
    }

    val sizeLabel = contentLength?.let(::formatFileSize)
    val formats =
      if (isAudio && !isVideo) {
        val primaryFmt = if (lowerPath.endsWith(".m4a")) MediaFormat.M4A else MediaFormat.MP3
        listOf(
          FormatChoice(
            format = primaryFmt,
            quality = MediaQuality.Q_320KBPS,
            sizeLabel = sizeLabel,
            available = true,
            directAudioUrl = url,
            requestUserAgent = UA_DEFAULT,
          )
        )
      } else {
        val detectedQuality =
          when {
            (height ?: 0) >= 1000 -> MediaQuality.Q_1080P
            (height ?: 0) >= 680 -> MediaQuality.Q_720P
            else -> MediaQuality.Q_360P
          }
        listOf(
          FormatChoice(
            format = MediaFormat.MP4,
            quality = detectedQuality,
            sizeLabel = sizeLabel,
            available = true,
            directVideoUrl = url,
            requestUserAgent = UA_DEFAULT,
          )
        )
      }

    return FetchedMediaInfo(
      sourceUrl = url,
      directMediaUrl = url,
      title = title.take(280),
      uploader = uploader.take(180),
      durationSeconds = durationSeconds,
      durationText = durationSeconds?.let(::formatDuration) ?: "Unknown",
      thumbnailUrl = null,
      sourceHost = host,
      isDirectDownloadable = true,
      requiresCloudBackend = false,
      availableFormats = formats,
      contentLengthBytes = contentLength,
    )
  }

  private fun tryFetchOEmbed(url: String, host: String): FetchedMediaInfo? {
    val encoded = URLEncoder.encode(url, "UTF-8")
    val endpoint =
      when {
        host.contains("youtube.com") || host.contains("youtu.be") ->
          "https://www.youtube.com/oembed?url=$encoded&format=json"
        host.contains("vimeo.com") ->
          "https://vimeo.com/api/oembed.json?url=$encoded"
        host.contains("soundcloud.com") ->
          "https://soundcloud.com/oembed?url=$encoded&format=json"
        else -> return null
      }

    val req = Request.Builder().url(endpoint).header("User-Agent", UA_DEFAULT).build()
    return try {
      client.newCall(req).execute().use { resp ->
        if (!resp.isSuccessful) return null
        val json = JSONObject(resp.body?.string().orEmpty())
        val title = json.optString("title").takeIf { it.isNotBlank() } ?: return null
        val author = json.optString("author_name").ifBlank { host }
        val thumb = json.optString("thumbnail_url").takeIf { it.isNotBlank() }
        val durationSec = json.optLong("duration", 0L).takeIf { it > 0L }
        val isAudioPlatform = host.contains("soundcloud.com")

        FetchedMediaInfo(
          sourceUrl = url,
          directMediaUrl = null,
          title = title.take(280),
          uploader = author.take(180),
          durationSeconds = durationSec,
          durationText = durationSec?.let(::formatDuration) ?: "Platform Stream",
          thumbnailUrl = thumb,
          sourceHost = host,
          isDirectDownloadable = false,
          requiresCloudBackend = true,
          availableFormats =
            if (isAudioPlatform) defaultAudioFormats() else defaultVideoAndAudioFormats(),
        )
      }
    } catch (_: Exception) {
      null
    }
  }

  private fun tryFetchOpenGraphMetadata(url: String, host: String): FetchedMediaInfo? {
    val req =
      Request.Builder()
        .url(url)
        .header("User-Agent", "Mozilla/5.0 (Linux; Android 15) LinkGrab/1.0")
        .build()
    return try {
      client.newCall(req).execute().use { resp ->
        if (!resp.isSuccessful) return null
        val ctype = resp.header("Content-Type").orEmpty().lowercase(Locale.US)
        if (!ctype.contains("text/html") && !ctype.contains("application/xhtml")) return null

        val html = resp.body?.string()?.take(200_000).orEmpty()
        val ogTitle = extractMetaContent(html, "og:title") ?: extractHtmlTitle(html) ?: return null
        val ogImage = extractMetaContent(html, "og:image")
        val ogVideo =
          extractMetaContent(html, "og:video:secure_url")
            ?: extractMetaContent(html, "og:video:url")
            ?: extractMetaContent(html, "og:video")
            ?: extractHtmlMediaTag(html)
        val siteName = extractMetaContent(html, "og:site_name") ?: host

        val validDirectStream =
          ogVideo?.let { videoUrl ->
            val v = UrlSafetyValidator.validate(videoUrl)
            if (v is UrlValidationResult.Valid &&
              (videoUrl.contains(".mp4", true) ||
                videoUrl.contains(".m4a", true) ||
                videoUrl.contains(".mp3", true) ||
                videoUrl.contains(".webm", true))
            ) {
              v.normalizedUrl
            } else {
              null
            }
          }

        FetchedMediaInfo(
          sourceUrl = url,
          directMediaUrl = validDirectStream,
          title = ogTitle.take(280),
          uploader = siteName.take(180),
          durationSeconds = null,
          durationText = if (validDirectStream != null) "Direct Stream" else "Web Media",
          thumbnailUrl = ogImage,
          sourceHost = host,
          isDirectDownloadable = validDirectStream != null,
          requiresCloudBackend = validDirectStream == null,
          availableFormats =
            if (validDirectStream != null) {
              listOf(
                FormatChoice(
                  format = MediaFormat.MP4,
                  quality = MediaQuality.Q_720P,
                  available = true,
                  directVideoUrl = validDirectStream,
                  requestUserAgent = UA_DEFAULT,
                )
              )
            } else {
              defaultVideoAndAudioFormats()
            },
        )
      }
    } catch (_: Exception) {
      null
    }
  }

  suspend fun requestBackendDownload(
    backendBaseUrl: String,
    targetUrl: String,
    format: MediaFormat,
    quality: MediaQuality,
    idToken: String,
  ): Result<String> =
    withContext(Dispatchers.IO) {
      try {
        val payload =
          JSONObject()
            .apply {
              put("url", targetUrl)
              put("format", format.name)
              put("quality", quality.label)
            }
            .toString()

        val req =
          Request.Builder()
            .url("${backendBaseUrl.trimEnd('/')}/createDownload")
            .header("Authorization", "Bearer $idToken")
            .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        client.newCall(req).execute().use { resp ->
          val body = resp.body?.string().orEmpty()
          if (!resp.isSuccessful) {
            val err = runCatching { JSONObject(body).optString("error") }.getOrNull().orEmpty()
            return@withContext Result.failure(IOException(err.ifBlank { "Backend download failed (${resp.code})" }))
          }
          val signedUrl = JSONObject(body).optString("downloadUrl")
          if (signedUrl.isBlank()) {
            Result.failure(IOException("Backend did not return a downloadUrl."))
          } else {
            Result.success(signedUrl)
          }
        }
      } catch (e: Exception) {
        Result.failure(e)
      }
    }

  suspend fun downloadMuxedToDevice(
    videoUrl: String,
    audioUrl: String,
    userAgent: String,
    fileTitle: String,
    onProgress: suspend (Int) -> Unit,
  ): Result<String> =
    withContext(Dispatchers.IO) {
      val videoTemp = File.createTempFile("lg_vid_", ".mp4", appContext.cacheDir)
      val audioTemp = File.createTempFile("lg_aud_", ".m4a", appContext.cacheDir)
      val mergedTemp = File.createTempFile("lg_mux_", ".mp4", appContext.cacheDir)
      try {
        downloadUrlToFile(videoUrl, userAgent, videoTemp) { pct ->
          onProgress((5 + (pct * 0.45f)).toInt())
        }
        downloadUrlToFile(audioUrl, userAgent, audioTemp) { pct ->
          onProgress((50 + (pct * 0.30f)).toInt())
        }
        onProgress(85)
        muxVideoAndAudio(videoTemp, audioTemp, mergedTemp)
        onProgress(95)
        val savedUri = writeFileToDownloads(mergedTemp, fileTitle, MediaFormat.MP4)
        onProgress(100)
        Result.success(savedUri)
      } catch (e: Exception) {
        Log.e(TAG, "Muxed download failed", e)
        Result.failure(e)
      } finally {
        videoTemp.delete()
        audioTemp.delete()
        mergedTemp.delete()
      }
    }

  suspend fun downloadToDevice(
    downloadUrl: String,
    fileTitle: String,
    format: MediaFormat,
    userAgent: String = UA_DEFAULT,
    onProgress: suspend (Int) -> Unit,
  ): Result<String> =
    withContext(Dispatchers.IO) {
      try {
        val validation = UrlSafetyValidator.validate(downloadUrl)
        if (validation is UrlValidationResult.Invalid) {
          return@withContext Result.failure(IllegalArgumentException(validation.reason))
        }
        val valid = validation as UrlValidationResult.Valid

        val req =
          Request.Builder()
            .url(valid.normalizedUrl)
            .header("User-Agent", userAgent)
            .build()

        client.newCall(req).execute().use { resp ->
          if (!resp.isSuccessful) {
            return@withContext Result.failure(IOException("Download failed with HTTP ${resp.code}"))
          }
          val body = resp.body ?: return@withContext Result.failure(IOException("Empty response body"))
          val totalBytes = body.contentLength()
          if (totalBytes > MAX_FILE_SIZE_BYTES) {
            return@withContext Result.failure(IllegalArgumentException("File exceeds 500 MB limit."))
          }

          val safeFileName =
            sanitizeFileName(fileTitle) + "_" + System.currentTimeMillis() + "." + format.extension
          val mimeType = mimeTypeFor(format)

          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = appContext.contentResolver
            val contentValues =
              ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, safeFileName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/LinkGrab")
                put(MediaStore.Downloads.IS_PENDING, 1)
              }
            val itemUri =
              resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, contentValues)
                ?: return@withContext Result.failure(IOException("Unable to create Downloads entry."))

            try {
              resolver.openOutputStream(itemUri)?.use { output ->
                streamWithProgress(body.byteStream(), output, totalBytes, onProgress)
              } ?: throw IOException("Unable to open output stream")

              val completedValues = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
              resolver.update(itemUri, completedValues, null, null)
              Result.success(itemUri.toString())
            } catch (e: Exception) {
              resolver.delete(itemUri, null, null)
              throw e
            }
          } else {
            val dir =
              File(appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "LinkGrab")
                .apply { mkdirs() }
            val outFile = File(dir, safeFileName)
            FileOutputStream(outFile).use { output ->
              streamWithProgress(body.byteStream(), output, totalBytes, onProgress)
            }
            Result.success(Uri.fromFile(outFile).toString())
          }
        }
      } catch (e: Exception) {
        Result.failure(e)
      }
    }

  private suspend fun downloadUrlToFile(
    url: String,
    userAgent: String,
    dest: File,
    onProgress: suspend (Int) -> Unit,
  ) {
    val validation = UrlSafetyValidator.validate(url)
    if (validation is UrlValidationResult.Invalid) {
      throw IllegalArgumentException(validation.reason)
    }
    val req = Request.Builder().url((validation as UrlValidationResult.Valid).normalizedUrl).header("User-Agent", userAgent).build()
    client.newCall(req).execute().use { resp ->
      if (!resp.isSuccessful) throw IOException("Stream failed with HTTP ${resp.code}")
      val body = resp.body ?: throw IOException("Empty stream body")
      val total = body.contentLength()
      if (total > MAX_FILE_SIZE_BYTES) throw IllegalArgumentException("File exceeds 500 MB limit.")
      FileOutputStream(dest).use { out ->
        streamWithProgress(body.byteStream(), out, total, onProgress)
      }
    }
  }

  private fun muxVideoAndAudio(videoFile: File, audioFile: File, outputFile: File) {
    val videoExtractor = MediaExtractor()
    val audioExtractor = MediaExtractor()
    var muxer: MediaMuxer? = null
    try {
      videoExtractor.setDataSource(videoFile.absolutePath)
      audioExtractor.setDataSource(audioFile.absolutePath)

      val mux = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
      muxer = mux

      var videoTrackIdx = -1
      var muxVideoTrack = -1
      for (i in 0 until videoExtractor.trackCount) {
        val fmt = videoExtractor.getTrackFormat(i)
        if (fmt.getString(AndroidMediaFormat.KEY_MIME)?.startsWith("video/") == true) {
          videoExtractor.selectTrack(i)
          videoTrackIdx = i
          muxVideoTrack = mux.addTrack(fmt)
          break
        }
      }

      var audioTrackIdx = -1
      var muxAudioTrack = -1
      for (i in 0 until audioExtractor.trackCount) {
        val fmt = audioExtractor.getTrackFormat(i)
        if (fmt.getString(AndroidMediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
          audioExtractor.selectTrack(i)
          audioTrackIdx = i
          muxAudioTrack = mux.addTrack(fmt)
          break
        }
      }

      if (videoTrackIdx < 0 || audioTrackIdx < 0) {
        throw IOException("Missing video or audio track during MP4 muxing")
      }

      mux.start()
      val buffer = ByteBuffer.allocate(2 * 1024 * 1024)
      val info = MediaCodec.BufferInfo()

      while (true) {
        buffer.clear()
        val sampleSize = videoExtractor.readSampleData(buffer, 0)
        if (sampleSize < 0) break
        info.offset = 0
        info.size = sampleSize
        info.presentationTimeUs = videoExtractor.sampleTime
        info.flags = videoExtractor.sampleFlags
        mux.writeSampleData(muxVideoTrack, buffer, info)
        videoExtractor.advance()
      }

      while (true) {
        buffer.clear()
        val sampleSize = audioExtractor.readSampleData(buffer, 0)
        if (sampleSize < 0) break
        info.offset = 0
        info.size = sampleSize
        info.presentationTimeUs = audioExtractor.sampleTime
        info.flags = audioExtractor.sampleFlags
        mux.writeSampleData(muxAudioTrack, buffer, info)
        audioExtractor.advance()
      }

      mux.stop()
    } finally {
      runCatching { muxer?.release() }
      runCatching { videoExtractor.release() }
      runCatching { audioExtractor.release() }
    }
  }

  private fun writeFileToDownloads(source: File, fileTitle: String, format: MediaFormat): String {
    val safeFileName =
      sanitizeFileName(fileTitle) + "_" + System.currentTimeMillis() + "." + format.extension
    val mimeType = mimeTypeFor(format)
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      val resolver = appContext.contentResolver
      val values =
        ContentValues().apply {
          put(MediaStore.Downloads.DISPLAY_NAME, safeFileName)
          put(MediaStore.Downloads.MIME_TYPE, mimeType)
          put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/LinkGrab")
          put(MediaStore.Downloads.IS_PENDING, 1)
        }
      val uri =
        resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
          ?: throw IOException("Unable to create Downloads entry.")
      try {
        resolver.openOutputStream(uri)?.use { out ->
          FileInputStream(source).use { inp -> inp.copyTo(out) }
        } ?: throw IOException("Unable to open Downloads stream")
        resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        uri.toString()
      } catch (e: Exception) {
        resolver.delete(uri, null, null)
        throw e
      }
    } else {
      val dir =
        File(appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "LinkGrab")
          .apply { mkdirs() }
      val dest = File(dir, safeFileName)
      source.copyTo(dest, overwrite = true)
      Uri.fromFile(dest).toString()
    }
  }

  private fun mimeTypeFor(format: MediaFormat): String =
    when (format) {
      MediaFormat.MP4 -> "video/mp4"
      MediaFormat.MP3 -> "audio/mpeg"
      MediaFormat.M4A -> "audio/mp4"
    }

  private suspend fun streamWithProgress(
    input: java.io.InputStream,
    output: java.io.OutputStream,
    totalBytes: Long,
    onProgress: suspend (Int) -> Unit,
  ) {
    val buffer = ByteArray(16 * 1024)
    var downloaded = 0L
    var lastReported = -1
    input.use { src ->
      while (true) {
        val read = src.read(buffer)
        if (read == -1) break
        downloaded += read
        if (downloaded > MAX_FILE_SIZE_BYTES) {
          throw IOException("Stream exceeded 500 MB safety limit.")
        }
        output.write(buffer, 0, read)
        val pct =
          if (totalBytes > 0L) ((downloaded * 100L) / totalBytes).toInt().coerceIn(5, 98)
          else 50
        if (pct - lastReported >= 10) {
          lastReported = pct
          onProgress(pct)
        }
      }
    }
    output.flush()
    onProgress(100)
  }

  private fun sanitizeFileName(raw: String): String =
    raw.replace(Regex("[^a-zA-Z0-9._\\- ]"), "_").trim().take(60).ifBlank { "linkgrab_media" }

  private fun extractMetaContent(html: String, propertyName: String): String? {
    val regex =
      Regex(
        """<meta[^>]+(?:property|name)=["']${Regex.escape(propertyName)}["'][^>]+content=["']([^"']+)["']""",
        RegexOption.IGNORE_CASE,
      )
    val match = regex.find(html)?.groupValues?.getOrNull(1)
    if (match != null) return decodeHtmlEntities(match)
    val reverseRegex =
      Regex(
        """<meta[^>]+content=["']([^"']+)["'][^>]+(?:property|name)=["']${Regex.escape(propertyName)}["']""",
        RegexOption.IGNORE_CASE,
      )
    return reverseRegex.find(html)?.groupValues?.getOrNull(1)?.let(::decodeHtmlEntities)
  }

  private fun extractHtmlMediaTag(html: String): String? =
    Regex("""<(?:video|audio|source)[^>]+src=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
      .find(html)
      ?.groupValues
      ?.getOrNull(1)
      ?.let(::decodeHtmlEntities)

  private fun extractHtmlTitle(html: String): String? =
    Regex("""<title[^>]*>([^<]+)</title>""", RegexOption.IGNORE_CASE)
      .find(html)
      ?.groupValues
      ?.getOrNull(1)
      ?.let(::decodeHtmlEntities)
      ?.trim()
      ?.takeIf { it.isNotBlank() }

  private fun decodeHtmlEntities(text: String): String =
    text
      .replace("&amp;", "&")
      .replace("&quot;", "\"")
      .replace("&#39;", "'")
      .replace("&lt;", "<")
      .replace("&gt;", ">")

  private fun defaultVideoAndAudioFormats(): List<FormatChoice> =
    listOf(
      FormatChoice(MediaFormat.MP4, MediaQuality.Q_1080P, null, true),
      FormatChoice(MediaFormat.MP4, MediaQuality.Q_720P, null, true),
      FormatChoice(MediaFormat.MP4, MediaQuality.Q_360P, null, true),
      FormatChoice(MediaFormat.MP3, MediaQuality.Q_320KBPS, null, true),
      FormatChoice(MediaFormat.M4A, MediaQuality.Q_256KBPS, null, true),
    )

  private fun defaultAudioFormats(): List<FormatChoice> =
    listOf(
      FormatChoice(MediaFormat.MP3, MediaQuality.Q_320KBPS, null, true),
      FormatChoice(MediaFormat.M4A, MediaQuality.Q_256KBPS, null, true),
    )

  private fun formatDuration(seconds: Long): String {
    val hrs = seconds / 3600
    val mins = (seconds % 3600) / 60
    val secs = seconds % 60
    return if (hrs > 0) String.format(Locale.US, "%d:%02d:%02d", hrs, mins, secs)
    else String.format(Locale.US, "%d:%02d", mins, secs)
  }

  private fun formatFileSize(bytes: Long): String {
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1.0) String.format(Locale.US, "%.1f MB", mb)
    else String.format(Locale.US, "%.0f KB", bytes / 1024.0)
  }
}
