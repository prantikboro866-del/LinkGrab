package com.example.model

import androidx.annotation.Keep
import com.example.BuildConfig
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

enum class ThemeMode {
  DARK,
  LIGHT,
  SYSTEM;

  companion object {
    fun fromString(raw: String?): ThemeMode =
      entries.firstOrNull { it.name == raw } ?: DARK
  }
}

enum class MediaFormat(val label: String, val extension: String, val isAudioOnly: Boolean) {
  MP4("MP4 Video", "mp4", false),
  MP3("MP3 Audio", "mp3", true);

  companion object {
    fun fromString(raw: String?): MediaFormat =
      when (raw?.trim()?.uppercase(java.util.Locale.US)) {
        "MP3", "M4A" -> MP3
        else -> MP4
      }
  }
}

enum class MediaQuality(val label: String, val forAudio: Boolean) {
  Q_1080P("1080p", false),
  Q_720P("720p", false),
  Q_360P("360p", false),
  Q_320KBPS("320kbps", true),
  Q_256KBPS("256kbps", true);

  companion object {
    fun fromLabel(raw: String?): MediaQuality =
      entries.firstOrNull { it.label == raw } ?: Q_720P
  }
}

enum class DownloadStatus(val wireValue: String) {
  QUEUED("queued"),
  PROCESSING("processing"),
  READY("ready"),
  FAILED("failed");

  companion object {
    fun fromWire(raw: String?): DownloadStatus =
      entries.firstOrNull { it.wireValue == raw } ?: QUEUED
  }
}

@Keep
@IgnoreExtraProperties
data class UserSettings(
  val themeMode: String = ThemeMode.DARK.name,
  val defaultFormat: String = MediaFormat.MP4.name,
  val defaultQuality: String = MediaQuality.Q_720P.label,
  val backendBaseUrl: String = DEFAULT_BACKEND_BASE_URL,
) {
  fun effectiveBackendUrl(): String {
    val trimmed = backendBaseUrl.trim().trimEnd('/')
    if (trimmed.isBlank()) return DEFAULT_BACKEND_BASE_URL
    val lower = trimmed.lowercase(java.util.Locale.US)
    if (lower.contains(".run.app") || lower.contains(".cloudfunctions.net")) {
      return DEFAULT_BACKEND_BASE_URL
    }
    return trimmed
  }

  fun toMap(): Map<String, Any> =
    mapOf(
      "themeMode" to themeMode,
      "defaultFormat" to defaultFormat,
      "defaultQuality" to defaultQuality,
      "backendBaseUrl" to backendBaseUrl,
    )

  companion object {
    val DEFAULT_BACKEND_BASE_URL: String
      get() = BuildConfig.API_BASE_URL.trim().trimEnd('/').ifBlank { "https://linkgrab-1.onrender.com" }
  }
}

@Keep
@IgnoreExtraProperties
data class UserProfile(
  @DocumentId val id: String = "",
  val userId: String = "",
  val displayName: String = "",
  val email: String = "",
  val photoURL: String? = null,
  val legalAccepted: Boolean = false,
  val settings: UserSettings = UserSettings(),
  @ServerTimestamp val createdAt: Timestamp? = null,
  @ServerTimestamp val updatedAt: Timestamp? = null,
)

@Keep
@IgnoreExtraProperties
data class DownloadJob(
  @DocumentId val id: String = "",
  val userId: String = "",
  val url: String = "",
  val title: String = "",
  val uploader: String = "",
  val thumbnail: String? = null,
  val format: String = MediaFormat.MP4.name,
  val quality: String = MediaQuality.Q_720P.label,
  val status: String = DownloadStatus.QUEUED.wireValue,
  val progress: Long = 0L,
  val localUri: String? = null,
  val storagePath: String? = null,
  val error: String? = null,
  @ServerTimestamp val createdAt: Timestamp? = null,
  @ServerTimestamp val updatedAt: Timestamp? = null,
) {
  val statusEnum: DownloadStatus
    get() = DownloadStatus.fromWire(status)

  val formatEnum: MediaFormat
    get() = MediaFormat.fromString(format)
}

data class FormatChoice(
  val format: MediaFormat,
  val quality: MediaQuality,
  val sizeLabel: String? = null,
  val available: Boolean = true,
  val directVideoUrl: String? = null,
  val directAudioUrl: String? = null,
  val requestUserAgent: String? = null,
)

data class PlaylistEntry(
  val id: String,
  val title: String,
  val durationText: String,
  val url: String,
  val selected: Boolean = true,
)

data class FetchedMediaInfo(
  val sourceUrl: String,
  val directMediaUrl: String?,
  val title: String,
  val uploader: String,
  val durationSeconds: Long?,
  val durationText: String,
  val thumbnailUrl: String?,
  val sourceHost: String,
  val isDirectDownloadable: Boolean,
  val requiresCloudBackend: Boolean,
  val availableFormats: List<FormatChoice>,
  val playlistItems: List<PlaylistEntry> = emptyList(),
  val contentLengthBytes: Long? = null,
)

sealed interface UiState<out T> {
  data object Loading : UiState<Nothing>
  data class Success<T>(val data: T) : UiState<T>
  data class Error(val message: String) : UiState<Nothing>
}

data class ApiHealthReport(
  val endpointUrl: String,
  val httpStatusCode: Int?,
  val apiStatus: String?,
  val apiMessage: String?,
  val rawResponseBody: String,
  val latencyMs: Long,
  val coldStartRetried: Boolean,
  val checkedAtEpochMs: Long,
  val isHealthy: Boolean,
  val isTimedOut: Boolean = false,
  val errorMessage: String? = null,
  val ytDlpVersion: String? = null,
  val ffmpegAvailable: Boolean? = null,
  val jsRuntime: String? = null,
) {
  val hasExtractorTools: Boolean
    get() = ytDlpVersion != "missing" && ffmpegAvailable != false
}

sealed interface ApiHealthUiState {
  data object Idle : ApiHealthUiState

  data class Checking(
    val endpointUrl: String,
    val elapsedSeconds: Int,
    val isColdStartLikely: Boolean,
    val isRetryingColdStart: Boolean,
    val statusNote: String,
  ) : ApiHealthUiState

  data class Result(val report: ApiHealthReport) : ApiHealthUiState
}

enum class SyncTaskStatus {
  IDLE,
  SYNCING,
  COMPLETED,
  FAILED,
}

data class FirebaseSyncProgress(
  val taskId: String = "",
  val label: String = "",
  val detail: String = "",
  val progress: Int = 0,
  val status: SyncTaskStatus = SyncTaskStatus.IDLE,
) {
  val isActive: Boolean
    get() = status == SyncTaskStatus.SYNCING
}

