package com.example.ui.viewmodel

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.LinkGrabRepository
import com.example.data.MediaExtractorService
import com.example.data.ThemePreferences
import com.example.model.DownloadJob
import com.example.model.FetchedMediaInfo
import com.example.model.FirebaseSyncProgress
import com.example.model.FormatChoice
import com.example.model.MediaFormat
import com.example.model.MediaQuality
import com.example.model.SyncTaskStatus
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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
import kotlinx.coroutines.isActive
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
  val liveJobProgress: Map<String, Int> = emptyMap(),
  val firebaseSync: FirebaseSyncProgress = FirebaseSyncProgress(),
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

  private var syncAutoDismissJob: Job? = null

  init {
    viewModelScope.launch {
      startFirebaseSync(
        taskId = "initial_sync",
        label = "Syncing with Cloud Firestore",
        detail = "Loading user preferences & profile…",
        progress = 20,
      )
      val savedTheme = themePreferences.themeMode.first()
      val profileResult = repository.ensureUserProfile(currentUser, savedTheme.name)
      if (profileResult.isFailure) {
        val msg = profileResult.exceptionOrNull()?.localizedMessage ?: "Unable to sync user profile"
        failFirebaseSync("initial_sync", "Cloud Firestore sync failed", msg)
        showToast(msg)
        return@launch
      }

      updateFirebaseSync(
        taskId = "initial_sync",
        label = "Syncing with Cloud Firestore",
        detail = "Fetching profile & download history snapshots…",
        progress = 60,
      )
      profileState.first { it !is UiState.Loading }
      updateFirebaseSync(
        taskId = "initial_sync",
        label = "Syncing with Cloud Firestore",
        detail = "Loading download history…",
        progress = 85,
      )
      downloadsState.first { it !is UiState.Loading }
      completeFirebaseSync(
        taskId = "initial_sync",
        label = "Cloud Firestore synced",
        detail = "Profile & download history up to date",
      )
    }
  }

  private fun startFirebaseSync(taskId: String, label: String, detail: String, progress: Int = 15) {
    syncAutoDismissJob?.cancel()
    _uiState.update {
      it.copy(
        firebaseSync =
          FirebaseSyncProgress(
            taskId = taskId,
            label = label,
            detail = detail,
            progress = progress.coerceIn(0, 100),
            status = SyncTaskStatus.SYNCING,
          )
      )
    }
  }

  private fun updateFirebaseSync(taskId: String, label: String, detail: String, progress: Int) {
    syncAutoDismissJob?.cancel()
    _uiState.update { state ->
      state.copy(
        firebaseSync =
          FirebaseSyncProgress(
            taskId = taskId,
            label = label,
            detail = detail,
            progress = progress.coerceIn(0, 100),
            status = SyncTaskStatus.SYNCING,
          )
      )
    }
  }

  private fun completeFirebaseSync(taskId: String, label: String, detail: String) {
    syncAutoDismissJob?.cancel()
    _uiState.update {
      it.copy(
        firebaseSync =
          FirebaseSyncProgress(
            taskId = taskId,
            label = label,
            detail = detail,
            progress = 100,
            status = SyncTaskStatus.COMPLETED,
          )
      )
    }
    syncAutoDismissJob =
      viewModelScope.launch {
        delay(1600L)
        _uiState.update { current ->
          if (current.firebaseSync.taskId == taskId && current.firebaseSync.status == SyncTaskStatus.COMPLETED) {
            current.copy(firebaseSync = FirebaseSyncProgress())
          } else {
            current
          }
        }
      }
  }

  private fun failFirebaseSync(taskId: String, label: String, detail: String) {
    syncAutoDismissJob?.cancel()
    _uiState.update {
      it.copy(
        firebaseSync =
          FirebaseSyncProgress(
            taskId = taskId,
            label = label,
            detail = detail,
            progress = it.firebaseSync.progress.coerceIn(5, 99),
            status = SyncTaskStatus.FAILED,
          )
      )
    }
  }

  fun dismissFirebaseSync() {
    syncAutoDismissJob?.cancel()
    _uiState.update { it.copy(firebaseSync = FirebaseSyncProgress()) }
  }

  private fun setLiveJobProgress(jobId: String, progress: Int) {
    val clamped = progress.coerceIn(0, 100)
    _uiState.update { state ->
      val prev = state.liveJobProgress[jobId]
      if (prev == clamped) state
      else state.copy(liveJobProgress = state.liveJobProgress + (jobId to clamped))
    }
  }

  fun navigateTo(route: AppRoute) {
    _uiState.update { it.copy(currentRoute = route) }
  }

  fun dismissActiveJob() {
    _uiState.update {
      val nextMap = if (it.activeJobId != null) it.liveJobProgress - it.activeJobId else it.liveJobProgress
      it.copy(activeJobId = null, liveJobProgress = nextMap)
    }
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
      startFirebaseSync(
        taskId = "legal_consent",
        label = "Syncing copyright consent",
        detail = "Saving acceptance to Cloud Firestore…",
        progress = 40,
      )
      repository.acceptLegalTerms(uid)
        .onSuccess {
          completeFirebaseSync("legal_consent", "Consent saved", "Synced to Cloud Firestore")
        }
        .onFailure { err ->
          failFirebaseSync("legal_consent", "Sync failed", err.localizedMessage ?: "Could not save consent")
        }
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
        "Set your Render backend URL in Settings to download from this platform."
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

        startFirebaseSync(
          taskId = "job_queue",
          label = "Creating Firestore download job",
          detail = "Checking hourly quota…",
          progress = 30,
        )
        val quotaResult = repository.checkAndConsumeHourlyQuota(uid)
        if (quotaResult.isFailure) {
          val msg = quotaResult.exceptionOrNull()?.localizedMessage ?: "Hourly download limit reached."
          failFirebaseSync("job_queue", "Quota check failed", msg)
          showToast(msg)
          break
        }

        updateFirebaseSync(
          taskId = "job_queue",
          label = "Creating Firestore download job",
          detail = "Writing job metadata to Cloud Firestore…",
          progress = 70,
        )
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
          val msg = jobIdResult.exceptionOrNull()?.localizedMessage ?: "Failed to create download job."
          failFirebaseSync("job_queue", "Job creation failed", msg)
          showToast(msg)
          continue
        }
        val jobId = jobIdResult.getOrThrow()
        completeFirebaseSync("job_queue", "Job queued in Firestore", "Starting media download…")
        setLiveJobProgress(jobId, 5)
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
          "This platform link requires your Render backend URL in Settings."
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
    setLiveJobProgress(jobId, 10)
    repository.updateJobProcessing(uid, jobId, 10)

    val directStreamUrl = selectedChoice?.directVideoUrl ?: selectedChoice?.directAudioUrl ?: directMediaUrl

    val saveResult: Result<String> =
      when {
        backendUrl.isNotBlank() -> {
          val idToken = runCatching { currentUser.getIdToken(false).await().token }.getOrNull()
          setLiveJobProgress(jobId, 15)
          repository.updateJobProcessing(uid, jobId, 15)

          val transcodePulseJob =
            viewModelScope.launch {
              var pct = 16
              while (isActive && pct <= 33) {
                delay(900L)
                setLiveJobProgress(jobId, pct)
                pct++
              }
            }
          val backendStream =
            try {
              extractor.requestBackendDownload(backendUrl, targetUrl, format, quality, idToken)
            } finally {
              transcodePulseJob.cancel()
            }

          val backendSaved =
            backendStream.fold(
              onSuccess = { signedUrl ->
                var lastSyncedProgress = 35
                setLiveJobProgress(jobId, 35)
                repository.updateJobProcessing(uid, jobId, 35)
                extractor.downloadToDevice(
                  downloadUrl = signedUrl,
                  fileTitle = title,
                  format = format,
                  useBackendTimeouts = true,
                ) { pct ->
                  val mappedPct = (35 + (pct * 0.65f)).toInt().coerceIn(35, 100)
                  setLiveJobProgress(jobId, mappedPct)
                  if (mappedPct - lastSyncedProgress >= 10 && mappedPct < 100) {
                    lastSyncedProgress = mappedPct
                    repository.updateJobProcessing(uid, jobId, mappedPct)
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
            var lastSyncedProgress = 20
            setLiveJobProgress(jobId, 20)
            extractor.downloadMediaChoice(
              sourceUrl = targetUrl,
              selectedChoice = selectedChoice,
              directMediaUrl = directStreamUrl,
              fileTitle = title,
              format = format,
              quality = quality,
            ) { pct ->
              setLiveJobProgress(jobId, pct)
              if (pct - lastSyncedProgress >= 10 && pct < 100) {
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
              "This platform link requires your Render backend URL in Settings. Direct MP4/MP3 links download natively."
            )
          )
        }
        else -> {
          var lastSyncedProgress = 15
          setLiveJobProgress(jobId, 15)
          extractor.downloadMediaChoice(
            sourceUrl = targetUrl,
            selectedChoice = selectedChoice,
            directMediaUrl = directStreamUrl,
            fileTitle = title,
            format = format,
            quality = quality,
          ) { pct ->
            setLiveJobProgress(jobId, pct)
            if (pct - lastSyncedProgress >= 10 && pct < 100) {
              lastSyncedProgress = pct
              repository.updateJobProcessing(uid, jobId, pct)
            }
          }
        }
      }

    saveResult
      .onSuccess { savedUri ->
        setLiveJobProgress(jobId, 100)
        startFirebaseSync(
          taskId = "job_finish_$jobId",
          label = "Syncing download completion",
          detail = "Updating Firestore record…",
          progress = 60,
        )
        repository.markJobReady(
          userId = uid,
          jobId = jobId,
          localUri = savedUri,
          storagePath = if (backendUrl.isNotBlank()) "downloads/$uid/$jobId.${format.extension}" else null,
        ).onSuccess {
          completeFirebaseSync("job_finish_$jobId", "Firestore record synced", "Saved to Downloads/LinkGrab")
        }.onFailure { err ->
          failFirebaseSync("job_finish_$jobId", "Firestore sync error", err.localizedMessage ?: "Failed to update job")
        }
        showToast("Saved to Downloads/LinkGrab!")
      }
      .onFailure { err ->
        val msg = err.localizedMessage ?: "Failed to save media file"
        startFirebaseSync(
          taskId = "job_fail_$jobId",
          label = "Updating job status",
          detail = "Recording failure state in Cloud Firestore…",
          progress = 55,
        )
        repository.markJobFailed(uid, jobId, msg)
          .onSuccess {
            completeFirebaseSync("job_fail_$jobId", "Status synced to Firestore", "Download marked as failed")
          }
          .onFailure { syncErr ->
            failFirebaseSync("job_fail_$jobId", "Firestore sync error", syncErr.localizedMessage ?: msg)
          }
        showToast(msg)
      }
  }

  fun deleteJob(jobId: String) {
    viewModelScope.launch {
      startFirebaseSync(
        taskId = "delete_$jobId",
        label = "Syncing deletion with Firestore",
        detail = "Removing download record…",
        progress = 45,
      )
      repository
        .deleteDownloadJob(uid, jobId)
        .onSuccess {
          completeFirebaseSync("delete_$jobId", "Record removed", "Firestore history updated")
          showToast("Removed from history")
        }
        .onFailure { err ->
          val msg = err.localizedMessage ?: "Delete failed"
          failFirebaseSync("delete_$jobId", "Firestore delete failed", msg)
          showToast(msg)
        }
    }
  }

  fun clearHistory() {
    viewModelScope.launch {
      startFirebaseSync(
        taskId = "clear_history",
        label = "Clearing Firestore history",
        detail = "Preparing batch delete…",
        progress = 10,
      )
      repository
        .clearHistory(uid) { pct, detail ->
          if (pct < 100) {
            updateFirebaseSync("clear_history", "Clearing Firestore history", detail, pct)
          }
        }
        .onSuccess {
          completeFirebaseSync("clear_history", "Firestore history cleared", "All download records removed")
          showToast("Download history cleared")
        }
        .onFailure { err ->
          val msg = err.localizedMessage ?: "Failed to clear history"
          failFirebaseSync("clear_history", "History sync failed", msg)
          showToast(msg)
        }
    }
  }

  fun updateTheme(isDark: Boolean) {
    val nextMode = if (isDark) ThemeMode.DARK else ThemeMode.LIGHT
    viewModelScope.launch {
      themePreferences.setThemeMode(nextMode)
      val profile = (profileState.value as? UiState.Success)?.data
      if (profile != null) {
        startFirebaseSync(
          taskId = "theme_sync",
          label = "Syncing theme preference",
          detail = "Saving ${nextMode.name.lowercase()} theme to Firestore…",
          progress = 50,
        )
        repository.updateSettings(uid, profile.settings.copy(themeMode = nextMode.name))
          .onSuccess {
            completeFirebaseSync("theme_sync", "Theme synced", "Saved to Cloud Firestore")
          }
          .onFailure { err ->
            failFirebaseSync("theme_sync", "Theme sync failed", err.localizedMessage ?: "Sync failed")
          }
      }
    }
  }

  fun saveSettings(settings: UserSettings) {
    viewModelScope.launch {
      startFirebaseSync(
        taskId = "save_settings",
        label = "Syncing preferences to Firestore",
        detail = "Saving theme, format & backend settings…",
        progress = 35,
      )
      themePreferences.setThemeMode(ThemeMode.fromString(settings.themeMode))
      repository
        .updateSettings(uid, settings)
        .onSuccess {
          completeFirebaseSync("save_settings", "Preferences synced", "Saved to Cloud Firestore")
          showToast("Settings saved")
        }
        .onFailure { err ->
          val msg = err.localizedMessage ?: "Failed to update settings"
          failFirebaseSync("save_settings", "Settings sync failed", msg)
          showToast(msg)
        }
    }
  }

  fun deleteAccountData(onComplete: () -> Unit) {
    viewModelScope.launch {
      startFirebaseSync(
        taskId = "delete_account",
        label = "Deleting Firestore account data",
        detail = "Clearing history & profile records…",
        progress = 10,
      )
      repository
        .deleteAllUserData(uid) { pct, detail ->
          if (pct < 100) {
            updateFirebaseSync("delete_account", "Deleting Firestore account data", detail, pct)
          }
        }
        .onSuccess {
          completeFirebaseSync("delete_account", "Account data deleted", "All Firestore records removed")
          showToast("Account data deleted")
          onComplete()
        }
        .onFailure { err ->
          val msg = err.localizedMessage ?: "Failed to delete account data"
          failFirebaseSync("delete_account", "Deletion sync failed", msg)
          showToast(msg)
        }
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
