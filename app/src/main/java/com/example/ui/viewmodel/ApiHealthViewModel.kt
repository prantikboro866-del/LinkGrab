package com.example.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.MediaExtractorService
import com.example.model.ApiHealthUiState
import com.example.model.UserSettings
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class ApiHealthViewModel(
  private val extractor: MediaExtractorService,
) : ViewModel() {

  private val _healthState = MutableStateFlow<ApiHealthUiState>(ApiHealthUiState.Idle)
  val healthState: StateFlow<ApiHealthUiState> = _healthState.asStateFlow()

  private var activeCheckJob: Job? = null

  init {
    checkHealth(UserSettings.DEFAULT_BACKEND_BASE_URL)
  }

  fun checkHealth(endpointUrl: String = UserSettings.DEFAULT_BACKEND_BASE_URL) {
    val targetUrl = endpointUrl.trim().trimEnd('/').ifBlank { UserSettings.DEFAULT_BACKEND_BASE_URL }
    activeCheckJob?.cancel()

    activeCheckJob =
      viewModelScope.launch {
        _healthState.value =
          ApiHealthUiState.Checking(
            endpointUrl = targetUrl,
            elapsedSeconds = 0,
            isColdStartLikely = false,
            isRetryingColdStart = false,
            statusNote = "Connecting to LinkGrab API…",
          )

        val tickerJob =
          launch {
            var seconds = 0
            while (isActive) {
              delay(1000L)
              seconds++
              _healthState.update { current ->
                if (current is ApiHealthUiState.Checking) {
                  val coldStartLikely = seconds >= 4 || current.isRetryingColdStart
                  val note =
                    when {
                      current.isRetryingColdStart -> current.statusNote
                      coldStartLikely ->
                        "Waking Render free instance… cold starts can take up to 60s."
                      else -> current.statusNote
                    }
                  current.copy(
                    elapsedSeconds = seconds,
                    isColdStartLikely = coldStartLikely,
                    statusNote = note,
                  )
                } else {
                  current
                }
              }
            }
          }

        try {
          val report =
            extractor.checkBackendHealth(
              backendBaseUrl = targetUrl,
              onColdStartRetry = { retryNote ->
                _healthState.update { current ->
                  if (current is ApiHealthUiState.Checking) {
                    current.copy(
                      isColdStartLikely = true,
                      isRetryingColdStart = true,
                      statusNote = retryNote,
                    )
                  } else {
                    current
                  }
                }
              },
            )
          _healthState.value = ApiHealthUiState.Result(report)
        } finally {
          tickerJob.cancel()
        }
      }
  }
}
