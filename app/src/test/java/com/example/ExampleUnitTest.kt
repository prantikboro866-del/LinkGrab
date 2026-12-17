package com.example

import com.example.model.ApiHealthReport
import com.example.model.FirebaseSyncProgress
import com.example.model.MediaFormat
import com.example.model.SyncTaskStatus
import com.example.model.UserSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExampleUnitTest {
  @Test
  fun centralizedApiBaseUrl_pointsToRender() {
    assertEquals("https://linkgrab-1.onrender.com", UserSettings.DEFAULT_BACKEND_BASE_URL)
    assertEquals("https://linkgrab-1.onrender.com", UserSettings(backendBaseUrl = "").effectiveBackendUrl())
  }

  @Test
  fun legacyCloudRunUrl_fallsBackToRender() {
    val legacy = UserSettings(backendBaseUrl = "https://linkgrab-ytdlp-xyz.a.run.app")
    assertEquals(UserSettings.DEFAULT_BACKEND_BASE_URL, legacy.effectiveBackendUrl())
  }

  @Test
  fun mediaFormat_restrictsToMp3AndMp4() {
    assertEquals(MediaFormat.MP3, MediaFormat.fromString("mp3"))
    assertEquals(MediaFormat.MP4, MediaFormat.fromString("mp4"))
    assertEquals(MediaFormat.MP4, MediaFormat.fromString("mkv"))
  }

  @Test
  fun healthReport_detectsMissingExtractorTools() {
    val base =
      ApiHealthReport(
        endpointUrl = "https://linkgrab-1.onrender.com",
        httpStatusCode = 200,
        apiStatus = "success",
        apiMessage = "ok",
        rawResponseBody = "{}",
        latencyMs = 120L,
        coldStartRetried = false,
        checkedAtEpochMs = 0L,
        isHealthy = true,
      )
    assertFalse(base.copy(ytDlpVersion = "missing", ffmpegAvailable = false).hasExtractorTools)
    assertFalse(base.copy(ytDlpVersion = "2026.1.1", ffmpegAvailable = false).hasExtractorTools)
    assertTrue(base.copy(ytDlpVersion = "2026.1.1", ffmpegAvailable = true).hasExtractorTools)
  }

  @Test
  fun firebaseSyncProgress_isActiveOnlyWhileSyncing() {
    assertFalse(FirebaseSyncProgress().isActive)
    assertTrue(FirebaseSyncProgress(taskId = "sync", status = SyncTaskStatus.SYNCING, progress = 42).isActive)
    assertFalse(FirebaseSyncProgress(taskId = "sync", status = SyncTaskStatus.COMPLETED, progress = 100).isActive)
    assertFalse(FirebaseSyncProgress(taskId = "sync", status = SyncTaskStatus.FAILED, progress = 42).isActive)
  }
}
