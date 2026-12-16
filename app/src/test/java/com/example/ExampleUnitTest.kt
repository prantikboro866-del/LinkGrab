package com.example

import com.example.model.MediaFormat
import com.example.model.UserSettings
import org.junit.Assert.assertEquals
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
}
