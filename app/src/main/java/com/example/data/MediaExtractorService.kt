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
import com.example.model.ApiHealthReport
import com.example.model.FetchedMediaInfo
import com.example.model.FormatChoice
import com.example.model.MediaFormat
import com.example.model.MediaQuality
import com.example.model.PlaylistEntry
import com.example.model.UserSettings
import com.example.security.UrlSafetyValidator
import com.example.security.UrlValidationResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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

    private const val UA_DEFAULT =
      "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Mobile Safari/537.36"
    private const val UA_ANDROID_VR =
      "com.google.android.apps.youtube.vr.oculus/1.62.27 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
    private const val UA_ANDROID_CREATOR =
      "com.google.android.apps.youtube.creator/24.30.100 (Linux; U; Android 14; en_US) gzip"
    private const val UA_IOS =
      "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X; en_US)"
    private const val UA_ANDROID =
      "com.google.android.youtube/20.10.38 (Linux; U; Android 14; en_US) gzip"
    private const val CHUNK_SIZE_BYTES = 2L * 1024L * 1024L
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

  private val backendClient: OkHttpClient =
    client.newBuilder()
      .connectTimeout(60, TimeUnit.SECONDS)
      .readTimeout(240, TimeUnit.SECONDS)
      .writeTimeout(30, TimeUnit.SECONDS)
      .callTimeout(270, TimeUnit.SECONDS)
      .build()

  private val healthCheckClient: OkHttpClient =
    client.newBuilder()
      .connectTimeout(35, TimeUnit.SECONDS)
      .readTimeout(45, TimeUnit.SECONDS)
      .writeTimeout(15, TimeUnit.SECONDS)
      .callTimeout(70, TimeUnit.SECONDS)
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

        // 1. Centralized Render Web Service yt-dlp backend (HTTPS)
        val httpsBackend = normalizeHttpsBackendUrl(customBackendUrl)
        var backendFailure: Throwable? = null
        if (httpsBackend != null) {
          val backendCheck = UrlSafetyValidator.validate(httpsBackend)
          if (backendCheck is UrlValidationResult.Valid) {
            val remoteResult =
              fetchFromBackend(backendCheck.normalizedUrl.trimEnd('/'), valid.normalizedUrl, firebaseIdToken)
            if (remoteResult.isSuccess) return@withContext remoteResult
            backendFailure = remoteResult.exceptionOrNull()
          }
        }

        // 2. Native YouTube extraction (video + playlist)
        if (isYouTubeHost(valid.host)) {
          val ytInfo = tryExtractYouTube(valid.normalizedUrl, valid.host, hasBackend = httpsBackend != null)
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

        // 4. Direct media file inspection (MP4 and MP3 only)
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
          backendFailure
            ?: IllegalStateException(
              "Unable to extract playable media from this URL. Try a direct MP4/MP3 link, YouTube, or Vimeo."
            )
        )
      } catch (e: Exception) {
        Log.w(TAG, "Failed to fetch media info", e)
        Result.failure(e)
      }
    }

  private fun normalizeHttpsBackendUrl(rawUrl: String): String? {
    val trimmed = rawUrl.trim().trimEnd('/')
    if (trimmed.isEmpty()) return null
    return when {
      trimmed.startsWith("https://", ignoreCase = true) -> trimmed
      trimmed.startsWith("http://", ignoreCase = true) ->
        "https://${trimmed.removePrefix("http://").removePrefix("HTTP://")}"
      trimmed.contains("://") -> null
      else -> "https://$trimmed"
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
    skipUserAgent: String? = null,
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
              FormatChoice(MediaFormat.MP3, MediaQuality.Q_320KBPS),
              FormatChoice(MediaFormat.MP3, MediaQuality.Q_256KBPS),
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
          clientVersion = "1.62.27",
          userAgent = UA_ANDROID_VR,
          deviceMake = "Oculus",
          deviceModel = "Quest 3",
          osName = "Android",
          osVersion = "12L",
          androidSdkVersion = 32,
        ),
        InnertubeClientConfig(
          clientName = "ANDROID_CREATOR",
          clientNameHeaderId = "14",
          clientVersion = "24.30.100",
          userAgent = UA_ANDROID_CREATOR,
          osName = "Android",
          osVersion = "14",
          androidSdkVersion = 34,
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
        InnertubeClientConfig(
          clientName = "TVHTML5_SIMPLY_EMBEDDED_PLAYER",
          clientNameHeaderId = "85",
          clientVersion = "2.0",
          userAgent = UA_DEFAULT,
        ),
      )

    for (cfg in clients) {
      if (skipUserAgent != null && cfg.userAgent == skipUserAgent) continue
      val extracted = queryInnertubePlayer(targetVideoId, url, host, playlistItems, cfg, hasBackend)
      if (extracted != null) {
        return extracted
      }
    }

    // Fallback: parse ytInitialPlayerResponse from the watch HTML page
    val watchExtracted = tryExtractYouTubeFromWatchHtml(targetVideoId, url, host, playlistItems, hasBackend)
    if (watchExtracted != null) {
      return watchExtracted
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
            val contextObj = JSONObject().put("client", clientJson)
            if (cfg.clientName == "TVHTML5_SIMPLY_EMBEDDED_PLAYER") {
              contextObj.put(
                "thirdParty",
                JSONObject().put("embedUrl", "https://www.youtube.com/"),
              )
            }
            put("context", contextObj)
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

      return parseYouTubePlayerJson(
        json = json,
        videoId = videoId,
        sourceUrl = sourceUrl,
        host = host,
        playlistItems = playlistItems,
        userAgent = cfg.userAgent,
        hasBackend = hasBackend,
      )
    } catch (e: IllegalArgumentException) {
      throw e
    } catch (e: Exception) {
      Log.w(TAG, "Innertube client ${cfg.clientName} failed", e)
      null
    }
  }

  private fun tryExtractYouTubeFromWatchHtml(
    videoId: String,
    sourceUrl: String,
    host: String,
    playlistItems: List<PlaylistEntry>,
    hasBackend: Boolean,
  ): FetchedMediaInfo? {
    return try {
      val req =
        Request.Builder()
          .url("https://www.youtube.com/watch?v=$videoId&bpctr=9999999999&has_verified=1")
          .header("User-Agent", UA_DEFAULT)
          .header("Accept-Language", "en-US,en;q=0.9")
          .build()
      val html =
        client.newCall(req).execute().use { resp ->
          if (!resp.isSuccessful) return null
          resp.body?.string()?.take(900_000).orEmpty()
        }
      val playerJsonText = extractBalancedJsonObject(html, "ytInitialPlayerResponse") ?: return null
      val json = JSONObject(playerJsonText)
      parseYouTubePlayerJson(
        json = json,
        videoId = videoId,
        sourceUrl = sourceUrl,
        host = host,
        playlistItems = playlistItems,
        userAgent = UA_DEFAULT,
        hasBackend = hasBackend,
      )
    } catch (e: IllegalArgumentException) {
      throw e
    } catch (_: Exception) {
      null
    }
  }

  private fun extractBalancedJsonObject(html: String, marker: String): String? {
    val idx = html.indexOf(marker)
    if (idx < 0) return null
    val braceStart = html.indexOf('{', idx)
    if (braceStart < 0) return null
    var depth = 0
    var inString = false
    var escaped = false
    for (i in braceStart until html.length) {
      val ch = html[i]
      if (escaped) {
        escaped = false
        continue
      }
      if (ch == '\\' && inString) {
        escaped = true
        continue
      }
      if (ch == '"') {
        inString = !inString
        continue
      }
      if (!inString) {
        if (ch == '{') depth++
        else if (ch == '}') {
          depth--
          if (depth == 0) return html.substring(braceStart, i + 1)
        }
      }
    }
    return null
  }

  private fun parseYouTubePlayerJson(
    json: JSONObject,
    videoId: String,
    sourceUrl: String,
    host: String,
    playlistItems: List<PlaylistEntry>,
    userAgent: String,
    hasBackend: Boolean,
  ): FetchedMediaInfo? {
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

      val bestAudio =
        adaptiveAudioM4a.firstOrNull { verifyStreamReachable(it.url, userAgent) }
      val choices = mutableListOf<FormatChoice>()

      fun addVideoQuality(quality: MediaQuality, targetHeight: Int) {
        val muxedMatch = muxed.firstOrNull { it.height in (targetHeight - 40)..(targetHeight + 40) }
        if (muxedMatch != null && verifyStreamReachable(muxedMatch.url, userAgent)) {
          choices.add(
            FormatChoice(
              format = MediaFormat.MP4,
              quality = quality,
              sizeLabel = muxedMatch.contentLength?.let(::formatFileSize),
              available = true,
              directVideoUrl = muxedMatch.url,
              directAudioUrl = null,
              requestUserAgent = userAgent,
            )
          )
          return
        }
        val adaptiveMatch =
          adaptiveVideoMp4
            .filter { it.height in (targetHeight - 60)..(targetHeight + 60) }
            .maxByOrNull { it.bitrate }
        if (
          adaptiveMatch != null &&
          bestAudio != null &&
          verifyStreamReachable(adaptiveMatch.url, userAgent)
        ) {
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
              requestUserAgent = userAgent,
            )
          )
        }
      }

      addVideoQuality(MediaQuality.Q_1080P, 1080)
      addVideoQuality(MediaQuality.Q_720P, 720)
      addVideoQuality(MediaQuality.Q_360P, 360)

      // Fallback if video has unusual height (e.g. vertical Shorts)
      if (choices.isEmpty() && muxed.isNotEmpty()) {
        val bestMuxed =
          muxed
            .sortedByDescending { it.height }
            .firstOrNull { verifyStreamReachable(it.url, userAgent) }
        if (bestMuxed != null) {
          choices.add(
            FormatChoice(
              format = MediaFormat.MP4,
              quality = if (bestMuxed.height >= 680) MediaQuality.Q_720P else MediaQuality.Q_360P,
              sizeLabel = bestMuxed.contentLength?.let(::formatFileSize),
              available = true,
              directVideoUrl = bestMuxed.url,
              directAudioUrl = null,
              requestUserAgent = userAgent,
            )
          )
        }
      }

      if (hasBackend && (choices.isNotEmpty() || bestAudio != null)) {
        choices.add(FormatChoice(MediaFormat.MP3, MediaQuality.Q_320KBPS, null, true))
        choices.add(FormatChoice(MediaFormat.MP3, MediaQuality.Q_256KBPS, null, true))
      }

      if (choices.isEmpty()) return null

      return FetchedMediaInfo(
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
  }

  private fun verifyStreamReachable(streamUrl: String, userAgent: String): Boolean {
    fun probe(targetUrl: String, useRangeHeader: Boolean): Boolean {
      return try {
        val builder =
          Request.Builder()
            .url(targetUrl)
            .header("User-Agent", userAgent)
            .header("Accept", "*/*")
            .header("Accept-Encoding", "identity")
        if (useRangeHeader) {
          builder.header("Range", "bytes=0-4095")
        }
        client.newCall(builder.get().build()).execute().use { resp ->
          if (!resp.isSuccessful && resp.code != 206) return false
          val bodyStream = resp.body?.byteStream() ?: return false
          val probeBuf = ByteArray(64)
          bodyStream.read(probeBuf) > 0
        }
      } catch (_: Exception) {
        false
      }
    }

    if (probe(streamUrl, useRangeHeader = true)) return true
    if (streamUrl.contains("googlevideo.com", ignoreCase = true)) {
      val sep = if (streamUrl.contains('?')) "&" else "?"
      return probe("${streamUrl}${sep}range=0-4095", useRangeHeader = false)
    }
    return false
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
        .header("Referer", "https://vimeo.com/")
        .header("Accept", "application/json")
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

  private fun JSONObject.optNonBlankString(key: String): String? {
    if (isNull(key)) return null
    return optString(key).trim().takeIf { it.isNotEmpty() }
  }

  private fun sanitizeUserFacingError(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.contains("file is larger than max-filesize", ignoreCase = true)) {
      return "This media file exceeds the 500 MB safety limit. Try a lower quality or MP3 format."
    }
    val looksTechnical =
      trimmed.contains("/tmp/", ignoreCase = true) ||
        trimmed.contains("linkgrab_jobs", ignoreCase = true) ||
        trimmed.contains("Command failed:", ignoreCase = true) ||
        trimmed.contains("yt-dlp -U", ignoreCase = true) ||
        trimmed.contains("--audio-quality", ignoreCase = true) ||
        trimmed.contains("--max-filesize", ignoreCase = true) ||
        trimmed.contains("ERROR: [", ignoreCase = true)
    return if (looksTechnical) {
      "Unable to extract media from this URL. Please try again."
    } else {
      trimmed.take(220)
    }
  }

  private fun formatBackendHttpError(code: Int, body: String): String {
    val parsed = runCatching { JSONObject(body) }.getOrNull()
    val nestedErrorMsg = parsed?.optJSONObject("error")?.optNonBlankString("message")
    if (!nestedErrorMsg.isNullOrBlank()) {
      return sanitizeUserFacingError(nestedErrorMsg)
    }
    val legacyError =
      parsed
        ?.takeIf { it.optJSONObject("error") == null }
        ?.optNonBlankString("error")
        ?: parsed?.optNonBlankString("message")
    if (!legacyError.isNullOrBlank()) {
      return sanitizeUserFacingError(legacyError)
    }
    return when (code) {
      400 -> "Invalid or unsupported media URL (HTTP 400)."
      401 -> "Authentication required or unauthorized (HTTP 401)."
      404 -> "Backend endpoint or media file not found (HTTP 404)."
      413 -> "This media file exceeds the 500 MB safety limit (HTTP 413)."
      422 -> "Unable to extract media information from this URL (HTTP 422)."
      500 -> "LinkGrab server encountered an internal error (HTTP 500)."
      502, 503, 504 -> "LinkGrab server is starting up or temporarily unavailable (HTTP $code). Please try again."
      else -> "LinkGrab server returned HTTP $code."
    }
  }

  private fun formatBackendNetworkError(e: Exception): String =
    when (e) {
      is java.net.SocketTimeoutException,
      is java.io.InterruptedIOException ->
        "Server timed out while waking up or processing media. Render free instances can take up to 60s on cold start—please retry."
      is java.net.UnknownHostException ->
        "Cannot resolve LinkGrab server hostname. Check your internet connection."
      is java.net.ConnectException ->
        "Unable to connect to LinkGrab server. Check your internet connection and retry."
      else -> e.localizedMessage ?: "Network request to LinkGrab server failed."
    }

  private fun warmUpBackendHealth(backendBaseUrl: String) {
    runCatching {
      val ping = Request.Builder().url("$backendBaseUrl/health").get().build()
      healthCheckClient.newCall(ping).execute().close()
    }
  }

  private data class RuntimeDiagSnapshot(
    val ytDlpVersion: String? = null,
    val ffmpegAvailable: Boolean? = null,
    val jsRuntime: String? = null,
  )

  private fun fetchRuntimeDiagnostics(backendBaseUrl: String): RuntimeDiagSnapshot? =
    runCatching {
      val req =
        Request.Builder()
          .url("$backendBaseUrl/diagnostics")
          .header("Accept", "application/json")
          .header("Cache-Control", "no-cache")
          .get()
          .build()
      healthCheckClient.newCall(req).execute().use { resp ->
        val raw = resp.body?.string().orEmpty()
        val json = JSONObject(raw)
        RuntimeDiagSnapshot(
          ytDlpVersion = json.optNonBlankString("yt_dlp_version"),
          ffmpegAvailable =
            if (json.has("ffmpeg_available")) json.optBoolean("ffmpeg_available") else null,
          jsRuntime = json.optNonBlankString("js_runtime"),
        )
      }
    }.getOrNull()

  suspend fun checkBackendHealth(
    backendBaseUrl: String = UserSettings.DEFAULT_BACKEND_BASE_URL,
    onColdStartRetry: (suspend (String) -> Unit)? = null,
  ): ApiHealthReport =
    withContext(Dispatchers.IO) {
      val startedAtMs = System.currentTimeMillis()
      val normalizedInput = normalizeHttpsBackendUrl(backendBaseUrl)
      if (normalizedInput == null) {
        return@withContext ApiHealthReport(
          endpointUrl = backendBaseUrl.ifBlank { UserSettings.DEFAULT_BACKEND_BASE_URL },
          httpStatusCode = null,
          apiStatus = null,
          apiMessage = null,
          rawResponseBody = "",
          latencyMs = 0L,
          coldStartRetried = false,
          checkedAtEpochMs = System.currentTimeMillis(),
          isHealthy = false,
          errorMessage = "Invalid backend URL. Enter a valid https:// host.",
        )
      }

      val validation = UrlSafetyValidator.validate(normalizedInput)
      if (validation is UrlValidationResult.Invalid) {
        return@withContext ApiHealthReport(
          endpointUrl = normalizedInput,
          httpStatusCode = null,
          apiStatus = null,
          apiMessage = null,
          rawResponseBody = "",
          latencyMs = 0L,
          coldStartRetried = false,
          checkedAtEpochMs = System.currentTimeMillis(),
          isHealthy = false,
          errorMessage = validation.reason,
        )
      }

      val targetUrl = (validation as UrlValidationResult.Valid).normalizedUrl.trimEnd('/')
      var coldStartRetried = false
      var lastHttpCode: Int? = null
      var lastBody = ""
      var lastErrorMsg: String? = null
      var timedOut = false

      for (attempt in 0 until 2) {
        try {
          val request =
            Request.Builder()
              .url(targetUrl)
              .header("Accept", "application/json")
              .header("Cache-Control", "no-cache")
              .get()
              .build()

          healthCheckClient.newCall(request).execute().use { resp ->
            val rawBody = resp.body?.string().orEmpty()
            lastHttpCode = resp.code
            lastBody = rawBody

            if (resp.code in setOf(502, 503, 504) && attempt == 0) {
              coldStartRetried = true
              onColdStartRetry?.invoke(
                "Render returned HTTP ${resp.code} while waking up. Pinging /health and retrying…"
              )
              warmUpBackendHealth(targetUrl)
              delay(2500L)
              return@use
            }

            val parsedJson = runCatching { JSONObject(rawBody) }.getOrNull()
            val apiStatus = parsedJson?.optNonBlankString("status")
            val apiMessage = parsedJson?.optNonBlankString("message")
            val prettyBody =
              parsedJson?.let { runCatching { it.toString(2) }.getOrNull() }
                ?: rawBody.ifBlank { "(empty response body)" }
            val elapsedMs = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(1L)

            return@withContext if (resp.isSuccessful) {
              val diag = fetchRuntimeDiagnostics(targetUrl)
              ApiHealthReport(
                endpointUrl = targetUrl,
                httpStatusCode = resp.code,
                apiStatus = apiStatus ?: "ok",
                apiMessage = apiMessage ?: "HTTP ${resp.code} OK",
                rawResponseBody = prettyBody,
                latencyMs = elapsedMs,
                coldStartRetried = coldStartRetried,
                checkedAtEpochMs = System.currentTimeMillis(),
                isHealthy = true,
                isTimedOut = false,
                errorMessage = null,
                ytDlpVersion = diag?.ytDlpVersion,
                ffmpegAvailable = diag?.ffmpegAvailable,
                jsRuntime = diag?.jsRuntime,
              )
            } else {
              ApiHealthReport(
                endpointUrl = targetUrl,
                httpStatusCode = resp.code,
                apiStatus = apiStatus,
                apiMessage = apiMessage,
                rawResponseBody = prettyBody,
                latencyMs = elapsedMs,
                coldStartRetried = coldStartRetried,
                checkedAtEpochMs = System.currentTimeMillis(),
                isHealthy = false,
                isTimedOut = resp.code == 504,
                errorMessage = formatBackendHttpError(resp.code, rawBody),
              )
            }
          }
        } catch (e: kotlinx.coroutines.CancellationException) {
          throw e
        } catch (e: Exception) {
          val isTimeout =
            e is java.net.SocketTimeoutException || e is java.io.InterruptedIOException
          val isRetryable =
            attempt == 0 && (isTimeout || e is java.net.ConnectException)
          if (isRetryable) {
            coldStartRetried = true
            onColdStartRetry?.invoke(
              "Connection timed out on cold start. Pinging /health and retrying…"
            )
            warmUpBackendHealth(targetUrl)
            delay(2000L)
            continue
          }
          timedOut = isTimeout
          lastErrorMsg = formatBackendNetworkError(e)
          break
        }
      }

      val elapsedMs = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(1L)
      ApiHealthReport(
        endpointUrl = targetUrl,
        httpStatusCode = lastHttpCode,
        apiStatus = null,
        apiMessage = null,
        rawResponseBody = lastBody,
        latencyMs = elapsedMs,
        coldStartRetried = coldStartRetried,
        checkedAtEpochMs = System.currentTimeMillis(),
        isHealthy = false,
        isTimedOut = timedOut || lastHttpCode == 504,
        errorMessage =
          lastErrorMsg
            ?: lastHttpCode?.let { formatBackendHttpError(it, lastBody) }
            ?: "Unable to reach LinkGrab API.",
      )
    }

  private data class BackendResponse(val code: Int, val body: String)

  private fun executeBackendPostWithColdStartRetry(
    backendBaseUrl: String,
    path: String,
    payloadJson: String,
    idToken: String?,
  ): BackendResponse {
    var lastException: Exception? = null
    var lastResp: BackendResponse? = null

    for (attempt in 0 until 2) {
      try {
        val reqBuilder =
          Request.Builder()
            .url("${backendBaseUrl.trimEnd('/')}$path")
            .header("Accept", "application/json")
            .post(payloadJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
        if (!idToken.isNullOrBlank()) {
          reqBuilder.header("Authorization", "Bearer $idToken")
        }
        backendClient.newCall(reqBuilder.build()).execute().use { resp ->
          val bodyStr = resp.body?.string().orEmpty()
          val current = BackendResponse(resp.code, bodyStr)
          lastResp = current
          if (resp.code in setOf(502, 503, 504) && attempt == 0) {
            warmUpBackendHealth(backendBaseUrl.trimEnd('/'))
            Thread.sleep(2500L)
            return@use
          }
          return current
        }
      } catch (e: Exception) {
        lastException = e
        val isRetryable =
          attempt == 0 &&
            (e is java.net.SocketTimeoutException || e is java.net.ConnectException)
        if (isRetryable) {
          warmUpBackendHealth(backendBaseUrl.trimEnd('/'))
          runCatching { Thread.sleep(2000L) }
          continue
        }
        throw IOException(formatBackendNetworkError(e), e)
      }
    }

    return lastResp
      ?: throw IOException(
        lastException?.let(::formatBackendNetworkError) ?: "Backend request failed."
      )
  }

  private fun fetchFromBackend(
    backendBaseUrl: String,
    targetUrl: String,
    idToken: String?,
  ): Result<FetchedMediaInfo> {
    return try {
      val payload = JSONObject().apply { put("url", targetUrl) }.toString()
      val resp =
        executeBackendPostWithColdStartRetry(
          backendBaseUrl = backendBaseUrl,
          path = "/fetchMediaInfo",
          payloadJson = payload,
          idToken = idToken,
        )
      if (resp.code !in 200..299) {
        return Result.failure(IOException(formatBackendHttpError(resp.code, resp.body)))
      }

      val json = JSONObject(resp.body)
      val durationSec =
        if (json.isNull("durationSeconds")) null
        else json.optLong("durationSeconds", 0L).takeIf { it > 0L }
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
              val item = playlistJson.optJSONObject(i) ?: continue
              add(
                PlaylistEntry(
                  id = item.optNonBlankString("id") ?: "item_$i",
                  title = item.optNonBlankString("title") ?: "Track ${i + 1}",
                  durationText = item.optNonBlankString("durationText") ?: "--:--",
                  url = item.optNonBlankString("url") ?: targetUrl,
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
              val f = formatsJson.optJSONObject(i) ?: continue
              val parsedFormat =
                when (f.optNonBlankString("format")?.uppercase(Locale.US)) {
                  "MP4" -> MediaFormat.MP4
                  "MP3" -> MediaFormat.MP3
                  else -> null
                } ?: continue
              add(
                FormatChoice(
                  format = parsedFormat,
                  quality = MediaQuality.fromLabel(f.optNonBlankString("quality")),
                  sizeLabel = f.optNonBlankString("sizeLabel"),
                  available = f.optBoolean("available", true),
                )
              )
            }
          }
          if (isEmpty()) {
            addAll(defaultVideoAndAudioFormats())
          }
        }.distinctBy { it.format to it.quality }

      Result.success(
        FetchedMediaInfo(
          sourceUrl = targetUrl,
          directMediaUrl = json.optNonBlankString("directMediaUrl"),
          title = (json.optNonBlankString("title") ?: "Untitled Media").take(280),
          uploader = (json.optNonBlankString("uploader") ?: "Unknown Creator").take(180),
          durationSeconds = durationSec,
          durationText =
            durationSec?.let(::formatDuration)
              ?: json.optNonBlankString("durationText")
              ?: "Live / Unknown",
          thumbnailUrl = json.optNonBlankString("thumbnail"),
          sourceHost = json.optNonBlankString("sourceHost") ?: "LinkGrab API",
          isDirectDownloadable = true,
          requiresCloudBackend = false,
          availableFormats = formats,
          playlistItems = playlist,
          contentLengthBytes =
            if (json.isNull("contentLengthBytes")) null
            else json.optLong("contentLengthBytes", 0L).takeIf { it > 0L },
        )
      )
    } catch (e: Exception) {
      Result.failure(e)
    }
  }

  private fun tryInspectDirectMedia(url: String, host: String): FetchedMediaInfo? {
    val lowerPath = url.substringBefore('?').lowercase(Locale.US)
    val looksLikeMediaExt = lowerPath.endsWith(".mp4") || lowerPath.endsWith(".mp3")

    val headRequest =
      Request.Builder()
        .url(url)
        .head()
        .header("User-Agent", UA_DEFAULT)
        .header("Accept", "*/*")
        .header("Referer", "https://$host/")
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
      if (contentType.isBlank()) {
        val rangeReq =
          Request.Builder()
            .url(url)
            .header("User-Agent", UA_DEFAULT)
            .header("Accept", "*/*")
            .header("Range", "bytes=0-0")
            .get()
            .build()
        client.newCall(rangeReq).execute().use { resp ->
          if (resp.isSuccessful || resp.code == 206) {
            contentType = resp.header("Content-Type").orEmpty().lowercase(Locale.US)
            contentLength =
              parseContentRangeTotal(resp.header("Content-Range"))
                ?: resp.header("Content-Length")?.toLongOrNull()
          }
        }
      }
    } catch (_: Exception) {
      if (!looksLikeMediaExt) return null
    }

    val isVideo = contentType.startsWith("video/mp4") || lowerPath.endsWith(".mp4")
    val isAudio =
      contentType.startsWith("audio/mpeg") ||
        contentType.startsWith("audio/mp3") ||
        lowerPath.endsWith(".mp3")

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
        listOf(
          FormatChoice(
            format = MediaFormat.MP3,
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
        .header("User-Agent", UA_DEFAULT)
        .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
        .header("Accept-Language", "en-US,en;q=0.9")
        .build()
    return try {
      client.newCall(req).execute().use { resp ->
        if (!resp.isSuccessful) return null
        val ctype = resp.header("Content-Type").orEmpty().lowercase(Locale.US)
        if (!ctype.contains("text/html") && !ctype.contains("application/xhtml")) return null

        val html = resp.body?.string()?.take(200_000).orEmpty()
        val ogTitle = extractMetaContent(html, "og:title") ?: extractHtmlTitle(html) ?: return null
        val ogImage = extractMetaContent(html, "og:image")
        val rawCandidate =
          extractMetaContent(html, "og:video:secure_url")
            ?: extractMetaContent(html, "og:video:url")
            ?: extractMetaContent(html, "og:video")
            ?: extractMetaContent(html, "twitter:player:stream")
            ?: extractMetaContent(html, "og:audio:secure_url")
            ?: extractMetaContent(html, "og:audio:url")
            ?: extractMetaContent(html, "og:audio")
            ?: extractHtmlMediaTag(html)
            ?: extractJsonLdContentUrl(html)
        val siteName = extractMetaContent(html, "og:site_name") ?: host

        val resolvedMedia =
          rawCandidate?.let { candidate ->
            runCatching { java.net.URL(java.net.URL(url), candidate).toString() }.getOrNull()
          }
        val validDirectInfo =
          resolvedMedia?.let { resolved ->
            val v = UrlSafetyValidator.validate(resolved)
            if (v is UrlValidationResult.Valid) {
              tryInspectDirectMedia(v.normalizedUrl, v.host)
                ?: if (
                  resolved.contains(".mp4", true) ||
                  resolved.contains(".mp3", true)
                ) {
                  val fallbackFmt =
                    if (resolved.contains(".mp3", true)) MediaFormat.MP3 else MediaFormat.MP4
                  val fallbackQuality =
                    if (fallbackFmt.isAudioOnly) MediaQuality.Q_320KBPS else MediaQuality.Q_720P
                  FetchedMediaInfo(
                    sourceUrl = url,
                    directMediaUrl = v.normalizedUrl,
                    title = ogTitle.take(280),
                    uploader = siteName.take(180),
                    durationSeconds = null,
                    durationText = "Direct Stream",
                    thumbnailUrl = ogImage,
                    sourceHost = host,
                    isDirectDownloadable = true,
                    requiresCloudBackend = false,
                    availableFormats =
                      listOf(
                        FormatChoice(
                          format = fallbackFmt,
                          quality = fallbackQuality,
                          available = true,
                          directVideoUrl = if (fallbackFmt.isAudioOnly) null else v.normalizedUrl,
                          directAudioUrl = if (fallbackFmt.isAudioOnly) v.normalizedUrl else null,
                          requestUserAgent = UA_DEFAULT,
                        )
                      ),
                  )
                } else {
                  null
                }
            } else {
              null
            }
          }

        FetchedMediaInfo(
          sourceUrl = url,
          directMediaUrl = validDirectInfo?.directMediaUrl,
          title = ogTitle.take(280),
          uploader = siteName.take(180),
          durationSeconds = validDirectInfo?.durationSeconds,
          durationText =
            if (validDirectInfo != null) validDirectInfo.durationText else "Web Media",
          thumbnailUrl = ogImage,
          sourceHost = host,
          isDirectDownloadable = validDirectInfo != null,
          requiresCloudBackend = validDirectInfo == null,
          availableFormats =
            validDirectInfo?.availableFormats ?: defaultVideoAndAudioFormats(),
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
    idToken: String?,
  ): Result<String> =
    withContext(Dispatchers.IO) {
      try {
        val httpsBase =
          normalizeHttpsBackendUrl(backendBaseUrl)
            ?: return@withContext Result.failure(
              IllegalArgumentException("Invalid backend URL. Use an https:// URL.")
            )
        val baseCheck = UrlSafetyValidator.validate(httpsBase)
        if (baseCheck is UrlValidationResult.Invalid) {
          return@withContext Result.failure(IllegalArgumentException(baseCheck.reason))
        }
        val normalizedBase = (baseCheck as UrlValidationResult.Valid).normalizedUrl.trimEnd('/')

        val payload =
          JSONObject()
            .apply {
              put("url", targetUrl)
              put("format", format.name)
              put("quality", quality.label)
            }
            .toString()

        val resp =
          executeBackendPostWithColdStartRetry(
            backendBaseUrl = normalizedBase,
            path = "/createDownload",
            payloadJson = payload,
            idToken = idToken,
          )
        if (resp.code !in 200..299) {
          return@withContext Result.failure(IOException(formatBackendHttpError(resp.code, resp.body)))
        }

        val rawUrl = JSONObject(resp.body).optNonBlankString("downloadUrl")
        if (rawUrl.isNullOrBlank()) {
          return@withContext Result.failure(IOException("Backend did not return a downloadUrl."))
        }
        val resolvedUrl =
          when {
            rawUrl.startsWith("/") -> "$normalizedBase$rawUrl"
            rawUrl.startsWith("http://", ignoreCase = true) ->
              "https://${rawUrl.removePrefix("http://").removePrefix("HTTP://")}"
            else -> rawUrl
          }
        Result.success(resolvedUrl)
      } catch (e: Exception) {
        Result.failure(e)
      }
    }

  private class HttpStatusException(val code: Int, message: String) : IOException(message)

  suspend fun downloadMediaChoice(
    sourceUrl: String,
    selectedChoice: FormatChoice?,
    directMediaUrl: String?,
    fileTitle: String,
    format: MediaFormat,
    quality: MediaQuality,
    onProgress: suspend (Int) -> Unit,
  ): Result<String> =
    withContext(Dispatchers.IO) {
      val firstAttempt =
        executeChoiceDownload(
          selectedChoice = selectedChoice,
          directMediaUrl = directMediaUrl,
          fallbackUrl = sourceUrl,
          fileTitle = fileTitle,
          format = format,
          onProgress = onProgress,
        )
      if (firstAttempt.isSuccess) return@withContext firstAttempt

      val err = firstAttempt.exceptionOrNull()
      val isForbidden =
        (err as? HttpStatusException)?.code == 403 ||
          err?.message?.contains("403", ignoreCase = true) == true
      val host = Uri.parse(sourceUrl).host?.lowercase(Locale.US).orEmpty()

      if (isForbidden && isYouTubeHost(host)) {
        Log.w(TAG, "Got HTTP 403 on YouTube stream; refreshing via alternate Innertube clients")
        val refreshed =
          tryExtractYouTube(
            url = sourceUrl,
            host = host,
            hasBackend = false,
            skipUserAgent = selectedChoice?.requestUserAgent,
          )
        if (refreshed != null && refreshed.availableFormats.isNotEmpty()) {
          val retryChoice =
            refreshed.availableFormats.firstOrNull { it.format == format && it.quality == quality }
              ?: refreshed.availableFormats.firstOrNull { it.format == format }
              ?: refreshed.availableFormats.first()
          return@withContext executeChoiceDownload(
            selectedChoice = retryChoice,
            directMediaUrl = refreshed.directMediaUrl,
            fallbackUrl = sourceUrl,
            fileTitle = fileTitle,
            format = retryChoice.format,
            onProgress = onProgress,
          )
        }
      }
      firstAttempt
    }

  private suspend fun executeChoiceDownload(
    selectedChoice: FormatChoice?,
    directMediaUrl: String?,
    fallbackUrl: String,
    fileTitle: String,
    format: MediaFormat,
    onProgress: suspend (Int) -> Unit,
  ): Result<String> {
    val userAgent = selectedChoice?.requestUserAgent ?: UA_DEFAULT
    if (selectedChoice?.directVideoUrl != null && selectedChoice.directAudioUrl != null) {
      return downloadMuxedToDevice(
        videoUrl = selectedChoice.directVideoUrl,
        audioUrl = selectedChoice.directAudioUrl,
        userAgent = userAgent,
        fileTitle = fileTitle,
        onProgress = onProgress,
      )
    }
    val streamUrl =
      selectedChoice?.directVideoUrl ?: selectedChoice?.directAudioUrl ?: directMediaUrl ?: fallbackUrl
    return downloadToDevice(
      downloadUrl = streamUrl,
      fileTitle = fileTitle,
      format = format,
      userAgent = userAgent,
      onProgress = onProgress,
    )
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
    useBackendTimeouts: Boolean = false,
    onProgress: suspend (Int) -> Unit,
  ): Result<String> =
    withContext(Dispatchers.IO) {
      val tempFile = File.createTempFile("lg_dl_", ".${format.extension}", appContext.cacheDir)
      try {
        downloadUrlToFile(downloadUrl, userAgent, tempFile, useBackendTimeouts, onProgress = { pct ->
          onProgress((5 + (pct * 0.85f)).toInt())
        })
        onProgress(95)
        val savedUri = writeFileToDownloads(tempFile, fileTitle, format)
        onProgress(100)
        Result.success(savedUri)
      } catch (e: Exception) {
        Result.failure(e)
      } finally {
        tempFile.delete()
      }
    }

  private suspend fun downloadUrlToFile(
    url: String,
    userAgent: String,
    dest: File,
    useBackendTimeouts: Boolean = false,
    onProgress: suspend (Int) -> Unit,
  ) {
    val validation = UrlSafetyValidator.validate(url)
    if (validation is UrlValidationResult.Invalid) {
      throw IllegalArgumentException(validation.reason)
    }
    val valid = validation as UrlValidationResult.Valid
    val normalizedUrl = valid.normalizedUrl
    val isGoogleVideo = valid.host.contains("googlevideo.com")
    val httpClient = if (useBackendTimeouts) backendClient else client

    // Attempt 1: Single GET with matching UA (and Referer for standard CDNs)
    val attempt1Code =
      trySingleGetToFile(
        url = normalizedUrl,
        userAgent = userAgent,
        referer = if (isGoogleVideo) null else "https://${valid.host}/",
        dest = dest,
        httpClient = httpClient,
        onProgress = onProgress,
      )
    if (attempt1Code == 200 || attempt1Code == 206) return

    // Attempt 2: For standard CDNs returning 403, retry with browser UA and without Referer
    if (attempt1Code == 403 && !isGoogleVideo) {
      val attempt2Code =
        trySingleGetToFile(
          url = normalizedUrl,
          userAgent = UA_DEFAULT,
          referer = null,
          dest = dest,
          httpClient = httpClient,
          onProgress = onProgress,
        )
      if (attempt2Code == 200 || attempt2Code == 206) return
    }

    // Attempt 3: Chunked Range header download (bypasses single-GET CDN / googlevideo 403 throttling)
    if (attempt1Code == 403 || attempt1Code == 416 || isGoogleVideo) {
      val chunkHeaderOk =
        tryChunkedRangeToFile(
          url = normalizedUrl,
          userAgent = userAgent,
          useQueryRange = false,
          dest = dest,
          onProgress = onProgress,
        )
      if (chunkHeaderOk) return

      if (isGoogleVideo) {
        val chunkQueryOk =
          tryChunkedRangeToFile(
            url = normalizedUrl,
            userAgent = userAgent,
            useQueryRange = true,
            dest = dest,
            onProgress = onProgress,
          )
        if (chunkQueryOk) return
      }
    }

    val msg =
      if (attempt1Code == 403) {
        "Download blocked (HTTP 403). Try another quality/format, or verify your Render backend URL in Settings."
      } else {
        "Download failed with HTTP $attempt1Code"
      }
    throw HttpStatusException(attempt1Code, msg)
  }

  private suspend fun trySingleGetToFile(
    url: String,
    userAgent: String,
    referer: String?,
    dest: File,
    httpClient: OkHttpClient = client,
    onProgress: suspend (Int) -> Unit,
  ): Int {
    val builder =
      Request.Builder()
        .url(url)
        .header("User-Agent", userAgent)
        .header("Accept", "*/*")
        .header("Accept-Encoding", "identity")
    if (referer != null) {
      builder.header("Referer", referer)
    }
    httpClient.newCall(builder.build()).execute().use { resp ->
      if (!resp.isSuccessful) return resp.code
      val body = resp.body ?: throw IOException("Empty stream body")
      val total = body.contentLength()
      if (total > MAX_FILE_SIZE_BYTES) throw IllegalArgumentException("File exceeds 500 MB limit.")
      FileOutputStream(dest).use { out ->
        streamWithProgress(body.byteStream(), out, total, onProgress)
      }
      return resp.code
    }
  }

  private suspend fun tryChunkedRangeToFile(
    url: String,
    userAgent: String,
    useQueryRange: Boolean,
    dest: File,
    onProgress: suspend (Int) -> Unit,
  ): Boolean {
    return try {
      var offset = 0L
      var totalSize =
        if (useQueryRange) Uri.parse(url).getQueryParameter("clen")?.toLongOrNull() ?: -1L
        else -1L
      FileOutputStream(dest).use { out ->
        while (true) {
          val end =
            if (totalSize > 0L) minOf(offset + CHUNK_SIZE_BYTES - 1L, totalSize - 1L)
            else offset + CHUNK_SIZE_BYTES - 1L
          val chunkUrl =
            if (useQueryRange) {
              val sep = if (url.contains('?')) "&" else "?"
              "$url${sep}range=$offset-$end"
            } else {
              url
            }
          val reqBuilder =
            Request.Builder()
              .url(chunkUrl)
              .header("User-Agent", userAgent)
              .header("Accept", "*/*")
              .header("Accept-Encoding", "identity")
          if (!useQueryRange) {
            reqBuilder.header("Range", "bytes=$offset-$end")
          }
          var finishedFullBody = false
          var reachedEof = false
          var chunkBytesRead = 0L
          client.newCall(reqBuilder.build()).execute().use { resp ->
            if (offset > 0L && resp.code == 416) {
              reachedEof = true
              return@use
            }
            if (!resp.isSuccessful && resp.code != 206) {
              return false
            }
            val body = resp.body ?: return false
            if (resp.code == 200 && offset == 0L && !useQueryRange) {
              val len = body.contentLength()
              if (len > MAX_FILE_SIZE_BYTES) throw IllegalArgumentException("File exceeds 500 MB limit.")
              streamWithProgress(body.byteStream(), out, len, onProgress)
              finishedFullBody = true
              return@use
            }
            if (totalSize <= 0L) {
              totalSize = parseContentRangeTotal(resp.header("Content-Range")) ?: -1L
              if (totalSize > MAX_FILE_SIZE_BYTES) {
                throw IllegalArgumentException("File exceeds 500 MB limit.")
              }
            }
            val buf = ByteArray(16 * 1024)
            body.byteStream().use { src ->
              while (true) {
                val read = src.read(buf)
                if (read == -1) break
                out.write(buf, 0, read)
                chunkBytesRead += read
                offset += read
                if (offset > MAX_FILE_SIZE_BYTES) {
                  throw IOException("Stream exceeded 500 MB safety limit.")
                }
              }
            }
            if (totalSize > 0L) {
              onProgress(((offset * 100L) / totalSize).toInt().coerceIn(5, 98))
            }
          }
          if (finishedFullBody || reachedEof) break
          if (chunkBytesRead == 0L) break
          if (totalSize > 0L && offset >= totalSize) break
          if (totalSize <= 0L && chunkBytesRead < CHUNK_SIZE_BYTES) break
        }
        out.flush()
      }
      onProgress(100)
      dest.length() > 0L
    } catch (e: IllegalArgumentException) {
      throw e
    } catch (_: Exception) {
      false
    }
  }

  private fun parseContentRangeTotal(contentRange: String?): Long? {
    if (contentRange.isNullOrBlank()) return null
    return contentRange.substringAfter('/', "").trim().toLongOrNull()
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
        info.flags = extractorFlagsToCodecFlags(videoExtractor.sampleFlags)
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
        info.flags = extractorFlagsToCodecFlags(audioExtractor.sampleFlags)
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

  private fun extractorFlagsToCodecFlags(sampleFlags: Int): Int {
    var codecFlags = 0
    if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
      codecFlags = codecFlags or MediaCodec.BUFFER_FLAG_KEY_FRAME
    }
    if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) != 0) {
      codecFlags = codecFlags or MediaCodec.BUFFER_FLAG_PARTIAL_FRAME
    }
    return codecFlags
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

  private fun extractJsonLdContentUrl(html: String): String? =
    Regex(""""contentUrl"\s*:\s*"(https?://[^"]+)"""", RegexOption.IGNORE_CASE)
      .find(html)
      ?.groupValues
      ?.getOrNull(1)
      ?.replace("\\/", "/")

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
      FormatChoice(MediaFormat.MP3, MediaQuality.Q_256KBPS, null, true),
    )

  private fun defaultAudioFormats(): List<FormatChoice> =
    listOf(
      FormatChoice(MediaFormat.MP3, MediaQuality.Q_320KBPS, null, true),
      FormatChoice(MediaFormat.MP3, MediaQuality.Q_256KBPS, null, true),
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
