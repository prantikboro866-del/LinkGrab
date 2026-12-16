package com.example.ui.viewmodel

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.LinkGrabRepository
import com.example.data.MediaExtractorService
import com.example.data.ThemePreferences
import com.example.model.DownloadJob
import com.example.model.FetchedMediaInfo
import com.example.model.FormatChoice
import com.example.model.MediaFormat
import com.example.model.MediaQuality
import com.example.model.ThemeMode
import com.example.model.UiState
import com.example.model.UserProfile
import com.example.model.UserSettings
import com.example.security.UrlSafetyValidator
import com.example.security.UrlValidationResult
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

enum class AppRoute {
  HOME,
  HISTORY,
  SETTINGS,
  DIAGNOSTICS,
}

data class LinkGrabUiState(
  val urlInput: String = "",
  val urlValidationError: String? = null,
  val isUrlValid: Boolean = false,
  val isFetching: Boolean = false,
  val fetchedMedia: FetchedMediaInfo? = null,
  val selectedFormat: MediaFormat = MediaFormat.MP4,
  val selectedQuality: MediaQuality = MediaQuality.Q_720P,
  val activeJobId: String? = null,
  val showLegalConsentDialog: Boolean = false,
  val toastMessage: String? = null,
  val currentRoute: AppRoute = AppRoute.HOME,
)

class LinkGrabViewModel(
  private val repository: LinkGrabRepository,
  private val extractor: MediaExtractorService,
  private val themePreferences: ThemePreferences,
  private val currentUser: FirebaseUser,
) : ViewModel() {

  private val uid: String = currentUser.uid

  private val _uiState = MutableStateFlow(LinkGrabUiState())
  val uiState: StateFlow<LinkGrabUiState> = _uiState.asStateFlow()

  val profileState: StateFlow<UiState<UserProfile?>> =
    repository
      .observeUserProfile(uid)
      .map<UserProfile?, UiState<UserProfile?>> { UiState.Success(it) }
      .catch { error ->
        val firestoreError =
          generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
        if (firestoreError == null && error is CancellationException) throw error
        val rootError = firestoreError ?: error
        Log.w(TAG, "Error observing profile", rootError)
        emit(UiState.Error(rootError.message ?: "Failed to load profile"))
      }
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = UiState.Loading,
      )

  val downloadsState: StateFlow<UiState<List<DownloadJob>>> =
    repository
      .observeDownloads(uid)
      .map<List<DownloadJob>, UiState<List<DownloadJob>>> { UiState.Success(it) }
      .catch { error ->
        val firestoreError =
          generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
        if (firestoreError == null && error is CancellationException) throw error
        val rootError = firestoreError ?: error
        Log.w(TAG, "Error observing downloads", rootError)
        emit(UiState.Error(rootError.message ?: "Failed to load download history"))
      }
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = UiState.Loading,
      )

  @OptIn(ExperimentalCoroutinesApi::class)
  val activeJobFlow: StateFlow<DownloadJob?> =
    uiState
      .map { it.activeJobId }
      .distinctUntilChanged()
      .flatMapLatest { jobId ->
        if (jobId.isNullOrBlank()) flowOf(null)
        else repository.observeDownloadJob(uid, jobId).catch { emit(null) }
      }
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = null,
      )

  init {
    viewModelScope.launch {
      val savedTheme = themePreferences.themeMode.first()
      repository.ensureUserProfile(currentUser, savedTheme.name).onFailure { err ->
        showToast(err.localizedMessage ?: "Unable to sync user profile")
      }
    }
  }

  fun navigateTo(route: AppRoute) {
    _uiState.update { it.copy(currentRoute = route) }
  }

  fun dismissActiveJob() {
    _uiState.update { it.copy(activeJobId = null) }
  }

  fun onUrlChanged(newUrl: String) {
    val validation =
      if (newUrl.isBlank()) null else UrlSafetyValidator.validate(newUrl)
    val isValid = validation is UrlValidationResult.Valid
    val errorMsg =
      if (validation is UrlValidationResult.Invalid && newUrl.trim().length > 6) {
        validation.reason
      } else {
        null
      }
    _uiState.update {
      it.copy(
        urlInput = newUrl,
        isUrlValid = isValid,
        urlValidationError = errorMsg,
      )
    }
  }

  fun fetchMedia() {
    val rawUrl = _uiState.value.urlInput
    val validation = UrlSafetyValidator.validate(rawUrl)
    if (validation is UrlValidationResult.Invalid) {
      _uiState.update { it.copy(urlValidationError = validation.reason, isUrlValid = false) }
      return
    }

    val profile = (profileState.value as? UiState.Success)?.data
    val backendUrl = (profile?.settings ?: UserSettings()).effectiveBackendUrl()

    viewModelScope.launch {
      _uiState.update { it.copy(isFetching = true, urlValidationError = null, fetchedMedia = null, activeJobId = null) }
      val idToken = runCatching { currentUser.getIdToken(false).await().token }.getOrNull()
      val result = extractor.fetchMediaInfo(rawUrl, backendUrl, idToken)
      result
        .onSuccess { info ->
          val preferredFormat = MediaFormat.fromString(profile?.settings?.defaultFormat)
          val preferredQuality = MediaQuality.fromLabel(profile?.settings?.defaultQuality)
          val candidateFormats =
            if (info.availableFormats.any { it.format == preferredFormat }) {
              info.availableFormats.filter { it.format == preferredFormat }
            } else {
              info.availableFormats
            }
          val matchingFmt =
            candidateFormats.firstOrNull { it.quality == preferredQuality }
              ?: candidateFormats.firstOrNull()
          _uiState.update {
            it.copy(
              isFetching = false,
              fetchedMedia = info,
              selectedFormat = matchingFmt?.format ?: MediaFormat.MP4,
              selectedQuality = matchingFmt?.quality ?: MediaQuality.Q_720P,
            )
          }
        }
        .onFailure { err ->
          _uiState.update {
            it.copy(
              isFetching = false,
              urlValidationError = err.localizedMessage ?: "Failed to inspect media URL",
            )
          }
        }
    }
  }

  fun selectFormat(format: MediaFormat) {
    val fetched = _uiState.value.fetchedMedia ?: return
    val defaultQuality =
      fetched.availableFormats.firstOrNull { it.format == format }?.quality
        ?: if (format.isAudioOnly) MediaQuality.Q_320KBPS else MediaQuality.Q_720P
    _uiState.update { it.copy(selectedFormat = format, selectedQuality = defaultQuality) }
  }

  fun selectQuality(quality: MediaQuality) {
    _uiState.update { it.copy(selectedQuality = quality) }
  }

  fun togglePlaylistItem(entryId: String) {
    _uiState.update { state ->
      val media = state.fetchedMedia ?: return@update state
      val updatedItems =
        media.playlistItems.map { item ->
          if (item.id == entryId) item.copy(selected = !item.selected) else item
        }
      state.copy(fetchedMedia = media.copy(playlistItems = updatedItems))
    }
  }

  fun setAllPlaylistItemsSelected(selected: Boolean) {
    _uiState.update { state ->
      val media = state.fetchedMedia ?: return@update state
      state.copy(
        fetchedMedia =
          media.copy(playlistItems = media.playlistItems.map { it.copy(selected = selected) })
      )
    }
  }

  fun startDownloadAfterConsentCheck() {
    val profile = (profileState.value as? UiState.Success)?.data
    if (profile != null && !profile.legalAccepted) {
      _uiState.update { it.copy(showLegalConsentDialog = true) }
      return
    }
    executeDownload()
  }

  fun confirmLegalAndStartDownload() {
    viewModelScope.launch {
      repository.acceptLegalTerms(uid)
      _uiState.update { it.copy(showLegalConsentDialog = false) }
      executeDownload()
    }
  }

  fun dismissLegalDialog() {
    _uiState.update { it.copy(showLegalConsentDialog = false) }
  }

  private fun executeDownload() {
    if (!currentUser.isEmailVerified) {
      showToast("Email verification is required before downloading.")
      return
    }
    val media = _uiState.value.fetchedMedia ?: return
    val format = _uiState.value.selectedFormat
    val quality = _uiState.value.selectedQuality
    val profile = (profileState.value as? UiState.Success)?.data
    val backendUrl = (profile?.settings ?: UserSettings()).effectiveBackendUrl()

    val targets =
      if (media.playlistItems.isNotEmpty()) {
        media.playlistItems.filter { it.selected }.map { it.url to it.title }
      } else {
        listOf(media.sourceUrl to media.title)
      }

    if (targets.isEmpty()) {
      showToast("Select at least one playlist item to download.")
      return
    }

    if (media.requiresCloudBackend && backendUrl.isBlank()) {
      showToast(
        "Set your yt-dlp Cloud Run endpoint URL in Settings to download from this platform."
      )
      return
    }

    val singleChoice =
      media.availableFormats.firstOrNull { it.format == format && it.quality == quality }
        ?: media.availableFormats.firstOrNull { it.format == format }

    viewModelScope.launch {
      val idToken =
        if (backendUrl.isNotBlank()) {
          runCatching { currentUser.getIdToken(false).await().token }.getOrNull()
        } else {
          null
        }
      for ((targetUrl, targetTitle) in targets) {
        val isPlaylistItem = media.playlistItems.isNotEmpty() && targetUrl != media.sourceUrl
        val trackInfo =
          if (isPlaylistItem && backendUrl.isBlank()) {
            extractor.fetchMediaInfo(targetUrl, backendUrl, idToken).getOrNull()
          } else {
            null
          }
        val trackChoice =
          if (trackInfo != null) {
            trackInfo.availableFormats.firstOrNull { it.format == format && it.quality == quality }
              ?: trackInfo.availableFormats.firstOrNull { it.format == format }
              ?: trackInfo.availableFormats.firstOrNull()
          } else if (!isPlaylistItem) {
            singleChoice
          } else {
            null
          }
        val trackFormat = trackChoice?.format ?: format
        val trackQuality = trackChoice?.quality ?: quality
        val trackDirectUrl =
          if (trackInfo != null) trackInfo.directMediaUrl
          else if (!isPlaylistItem) media.directMediaUrl
          else null
        val trackRequiresBackend =
          if (trackInfo != null) trackInfo.requiresCloudBackend else media.requiresCloudBackend

        val quotaResult = repository.checkAndConsumeHourlyQuota(uid)
        if (quotaResult.isFailure) {
          showToast(quotaResult.exceptionOrNull()?.localizedMessage ?: "Hourly download limit reached.")
          break
        }

        val jobIdResult =
          repository.createDownloadJob(
            userId = uid,
            url = targetUrl,
            title = targetTitle,
            uploader = trackInfo?.uploader ?: media.uploader,
            thumbnailUrl = trackInfo?.thumbnailUrl ?: media.thumbnailUrl,
            format = trackFormat,
            quality = trackQuality,
          )
        if (jobIdResult.isFailure) {
          showToast(jobIdResult.exceptionOrNull()?.localizedMessage ?: "Failed to create download job.")
          continue
        }
        val jobId = jobIdResult.getOrThrow()
        _uiState.update { it.copy(activeJobId = jobId) }

        runDownloadPipeline(
          jobId = jobId,
          targetUrl = targetUrl,
          selectedChoice = trackChoice,
          directMediaUrl = trackDirectUrl,
          requiresCloudBackend = trackRequiresBackend,
          backendUrl = backendUrl,
          title = targetTitle,
          format = trackFormat,
          quality = trackQuality,
        )
      }
    }
  }

  fun redownloadJob(job: DownloadJob) {
    if (!currentUser.isEmailVerified) {
      showToast("Email verification is required before downloading.")
      return
    }
    val profile = (profileState.value as? UiState.Success)?.data
    val backendUrl = (profile?.settings ?: UserSettings()).effectiveBackendUrl()
    val format = MediaFormat.fromString(job.format)
    val quality = MediaQuality.fromLabel(job.quality)

    viewModelScope.launch {
      val idToken = runCatching { currentUser.getIdToken(false).await().token }.getOrNull()
      val inspected = extractor.fetchMediaInfo(job.url, backendUrl, idToken).getOrNull()
      if (backendUrl.isBlank() && (inspected?.requiresCloudBackend == true)) {
        showToast(
          "This platform link requires your yt-dlp Cloud Run endpoint URL in Settings."
        )
        return@launch
      }

      val matchingChoice =
        inspected?.availableFormats?.firstOrNull { it.format == format && it.quality == quality }
          ?: inspected?.availableFormats?.firstOrNull { it.format == format }
      val effectiveFormat = matchingChoice?.format ?: format
      val effectiveQuality = matchingChoice?.quality ?: quality

      val quotaResult = repository.checkAndConsumeHourlyQuota(uid)
      if (quotaResult.isFailure) {
        showToast(quotaResult.exceptionOrNull()?.localizedMessage ?: "Hourly limit reached.")
        return@launch
      }
      val newJobId =
        repository
          .createDownloadJob(
            userId = uid,
            url = job.url,
            title = job.title,
            uploader = job.uploader,
            thumbnailUrl = job.thumbnail,
            format = effectiveFormat,
            quality = effectiveQuality,
          )
          .getOrElse { err ->
            showToast(err.localizedMessage ?: "Failed to queue re-download.")
            return@launch
          }
      _uiState.update {
        it.copy(
          urlInput = job.url,
          isUrlValid = true,
          urlValidationError = null,
          fetchedMedia = inspected,
          selectedFormat = effectiveFormat,
          selectedQuality = effectiveQuality,
          activeJobId = newJobId,
          currentRoute = AppRoute.HOME,
        )
      }
      runDownloadPipeline(
        jobId = newJobId,
        targetUrl = job.url,
        selectedChoice = matchingChoice,
        directMediaUrl = inspected?.directMediaUrl,
        requiresCloudBackend = inspected?.requiresCloudBackend ?: false,
        backendUrl = backendUrl,
        title = job.title,
        format = effectiveFormat,
        quality = effectiveQuality,
      )
    }
  }

  private suspend fun runDownloadPipeline(
    jobId: String,
    targetUrl: String,
    selectedChoice: FormatChoice?,
    directMediaUrl: String?,
    requiresCloudBackend: Boolean,
    backendUrl: String,
    title: String,
    format: MediaFormat,
    quality: MediaQuality,
  ) {
    repository.updateJobProcessing(uid, jobId, 10)

    val directStreamUrl = selectedChoice?.directVideoUrl ?: selectedChoice?.directAudioUrl ?: directMediaUrl

    val saveResult: Result<String> =
      when {
        backendUrl.isNotBlank() -> {
          val idToken = runCatching { currentUser.getIdToken(false).await().token }.getOrNull()
          repository.updateJobProcessing(uid, jobId, 20)
          val backendStream =
            extractor.requestBackendDownload(backendUrl, targetUrl, format, quality, idToken)
          val backendSaved =
            backendStream.fold(
              onSuccess = { signedUrl ->
                var lastSyncedProgress = 30
                repository.updateJobProcessing(uid, jobId, 30)
                extractor.downloadToDevice(
                  downloadUrl = signedUrl,
                  fileTitle = title,
                  format = format,
                  useBackendTimeouts = true,
                ) { pct ->
                  if (pct - lastSyncedProgress >= 15 && pct < 100) {
                    lastSyncedProgress = pct
                    repository.updateJobProcessing(uid, jobId, pct)
                  }
                }
              },
              onFailure = { Result.failure(it) },
            )
          val canDirectFallback =
            if (format == MediaFormat.MP3) {
              selectedChoice?.directAudioUrl != null ||
                directStreamUrl?.substringBefore('?')?.endsWith(".mp3", ignoreCase = true) == true
            } else {
              selectedChoice?.directVideoUrl != null ||
                selectedChoice?.directAudioUrl != null ||
                !directStreamUrl.isNullOrBlank()
            }
          if (backendSaved.isFailure && canDirectFallback) {
            var lastSyncedProgress = 25
            extractor.downloadMediaChoice(
              sourceUrl = targetUrl,
              selectedChoice = selectedChoice,
              directMediaUrl = directStreamUrl,
              fileTitle = title,
              format = format,
              quality = quality,
            ) { pct ->
              if (pct - lastSyncedProgress >= 15 && pct < 100) {
                lastSyncedProgress = pct
                repository.updateJobProcessing(uid, jobId, pct)
              }
            }
          } else {
            backendSaved
          }
        }
        requiresCloudBackend && selectedChoice == null && directStreamUrl.isNullOrBlank() -> {
          Result.failure(
            IllegalStateException(
              "This platform link requires your yt-dlp backend URL in Settings. Direct MP4/MP3 links download natively."
            )
          )
        }
        else -> {
          var lastSyncedProgress = 15
          extractor.downloadMediaChoice(
            sourceUrl = targetUrl,
            selectedChoice = selectedChoice,
            directMediaUrl = directStreamUrl,
            fileTitle = title,
            format = format,
            quality = quality,
          ) { pct ->
            if (pct - lastSyncedProgress >= 15 && pct < 100) {
              lastSyncedProgress = pct
              repository.updateJobProcessing(uid, jobId, pct)
            }
          }
        }
      }

    saveResult
      .onSuccess { savedUri ->
        repository.markJobReady(
          userId = uid,
          jobId = jobId,
          localUri = savedUri,
          storagePath = if (backendUrl.isNotBlank()) "downloads/$uid/$jobId.${format.extension}" else null,
        )
        showToast("Saved to Downloads/LinkGrab!")
      }
      .onFailure { err ->
        val msg = err.localizedMessage ?: "Failed to save media file"
        repository.markJobFailed(uid, jobId, msg)
        showToast(msg)
      }
  }

  fun deleteJob(jobId: String) {
    viewModelScope.launch {
      repository
        .deleteDownloadJob(uid, jobId)
        .onSuccess { showToast("Removed from history") }
        .onFailure { err -> showToast(err.localizedMessage ?: "Delete failed") }
    }
  }

  fun clearHistory() {
    viewModelScope.launch {
      repository
        .clearHistory(uid)
        .onSuccess { showToast("Download history cleared") }
        .onFailure { err -> showToast(err.localizedMessage ?: "Failed to clear history") }
    }
  }

  fun updateTheme(isDark: Boolean) {
    val nextMode = if (isDark) ThemeMode.DARK else ThemeMode.LIGHT
    viewModelScope.launch {
      themePreferences.setThemeMode(nextMode)
      val profile = (profileState.value as? UiState.Success)?.data
      if (profile != null) {
        repository.updateSettings(uid, profile.settings.copy(themeMode = nextMode.name))
      }
    }
  }

  fun saveSettings(settings: UserSettings) {
    viewModelScope.launch {
      themePreferences.setThemeMode(ThemeMode.fromString(settings.themeMode))
      repository
        .updateSettings(uid, settings)
        .onSuccess { showToast("Settings saved") }
        .onFailure { err -> showToast(err.localizedMessage ?: "Failed to update settings") }
    }
  }

  fun deleteAccountData(onComplete: () -> Unit) {
    viewModelScope.launch {
      repository
        .deleteAllUserData(uid)
        .onSuccess {
          showToast("Account data deleted")
          onComplete()
        }
        .onFailure { err -> showToast(err.localizedMessage ?: "Failed to delete account data") }
    }
  }

  fun showToast(message: String) {
    _uiState.update { it.copy(toastMessage = message) }
  }

  fun clearToast() {
    _uiState.update { it.copy(toastMessage = null) }
  }

  private companion object {
    const val TAG = "LinkGrabVM"
    const val STOP_TIMEOUT_MILLIS = 5000L
  }
}
