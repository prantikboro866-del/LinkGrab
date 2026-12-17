package com.example

import android.app.DownloadManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.auth.attemptAutoSignIn
import com.example.auth.authStateFlow
import com.example.auth.signOutUser
import com.example.data.LinkGrabRepository
import com.example.data.MediaExtractorService
import com.example.data.ThemePreferences
import com.example.model.ApiHealthUiState
import com.example.model.SyncTaskStatus
import com.example.model.ThemeMode
import com.example.model.UiState
import com.example.model.UserSettings
import com.example.security.UrlSafetyValidator
import com.example.security.UrlValidationResult
import com.example.ui.components.ApiHealthDiagnosticScreen
import com.example.ui.components.ApiStatusPill
import com.example.ui.components.AuthDialog
import com.example.ui.components.DownloadProgressIndicatorCard
import com.example.ui.components.FirebaseSyncProgressCard
import com.example.ui.components.HelpDialog
import com.example.ui.components.HeroInputCard
import com.example.ui.components.HistoryScreen
import com.example.ui.components.LegalConsentDialog
import com.example.ui.components.LegalNoticeFooterCard
import com.example.ui.components.LinkGrabNavbar
import com.example.ui.components.MediaResultCard
import com.example.ui.components.MediaResultSkeleton
import com.example.ui.components.PrivacyDialog
import com.example.ui.components.SettingsScreen
import com.example.ui.theme.LinkGrabTheme
import com.example.ui.viewmodel.ApiHealthViewModel
import com.example.ui.viewmodel.AppRoute
import com.example.ui.viewmodel.LinkGrabViewModel
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

  private var sharedTextState by mutableStateOf<String?>(null)

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    extractSharedUrl(intent)?.let { sharedTextState = it }
    setContent {
      LinkGrabRoot(
        sharedUrl = sharedTextState,
        onConsumedSharedUrl = { sharedTextState = null },
      )
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    extractSharedUrl(intent)?.let { sharedTextState = it }
  }

  private fun extractSharedUrl(intent: Intent?): String? {
    if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
      return intent.getStringExtra(Intent.EXTRA_TEXT)?.trim()?.takeIf { it.isNotBlank() }
    }
    return null
  }
}

@Composable
private fun LinkGrabRoot(
  sharedUrl: String?,
  onConsumedSharedUrl: () -> Unit,
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val themePrefs = remember { ThemePreferences(context.applicationContext) }
  val savedThemeMode by themePrefs.themeMode.collectAsStateWithLifecycle(initialValue = ThemeMode.DARK)

  val isDarkTheme =
    when (savedThemeMode) {
      ThemeMode.DARK -> true
      ThemeMode.LIGHT -> false
      ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }

  val auth = remember { Firebase.auth }
  val currentUser by auth.authStateFlow().collectAsStateWithLifecycle(initialValue = auth.currentUser)

  val apiHealthViewModel: ApiHealthViewModel =
    viewModel(
      factory =
        viewModelFactory {
          initializer {
            val app =
              checkNotNull(this[APPLICATION_KEY]) {
                "APPLICATION_KEY missing from CreationExtras"
              }
            ApiHealthViewModel(MediaExtractorService(app.applicationContext))
          }
        }
    )
  val apiHealthState by apiHealthViewModel.healthState.collectAsStateWithLifecycle()

  LaunchedEffect(Unit) {
    val cm = CredentialManager.create(context)
    attemptAutoSignIn(
      context = context,
      credentialManager = cm,
      onAuthSuccess = {},
      onUnauthenticated = {},
      scope = scope,
    )
  }

  LinkGrabTheme(darkTheme = isDarkTheme) {
    val user = currentUser
    if (user == null) {
      SignedOutLinkGrabScreen(
        isDarkTheme = isDarkTheme,
        sharedUrl = sharedUrl,
        apiHealthState = apiHealthState,
        onRunApiHealthCheck = apiHealthViewModel::checkHealth,
        onConsumedSharedUrl = onConsumedSharedUrl,
        onToggleTheme = {
          scope.launch {
            themePrefs.setThemeMode(if (isDarkTheme) ThemeMode.LIGHT else ThemeMode.DARK)
          }
        },
      )
    } else {
      key(user.uid) {
        AuthenticatedLinkGrabApp(
          currentUser = user,
          isDarkTheme = isDarkTheme,
          sharedUrl = sharedUrl,
          apiHealthState = apiHealthState,
          onRunApiHealthCheck = apiHealthViewModel::checkHealth,
          onConsumedSharedUrl = onConsumedSharedUrl,
        )
      }
    }
  }
}

@Composable
private fun SignedOutLinkGrabScreen(
  isDarkTheme: Boolean,
  sharedUrl: String?,
  apiHealthState: ApiHealthUiState,
  onRunApiHealthCheck: (String) -> Unit,
  onConsumedSharedUrl: () -> Unit,
  onToggleTheme: () -> Unit,
) {
  var urlInput by remember { mutableStateOf("") }
  var showAuthDialog by remember { mutableStateOf(false) }
  var showPrivacyDialog by remember { mutableStateOf(false) }
  var showHelpDialog by remember { mutableStateOf(false) }
  var showDiagnostics by remember { mutableStateOf(false) }
  val snackbarHostState = remember { SnackbarHostState() }

  LaunchedEffect(sharedUrl) {
    if (!sharedUrl.isNullOrBlank()) {
      urlInput = sharedUrl
      showDiagnostics = false
      onConsumedSharedUrl()
    }
  }

  val validation = if (urlInput.isBlank()) null else UrlSafetyValidator.validate(urlInput)
  val isUrlValid = validation is UrlValidationResult.Valid
  val validationError =
    if (validation is UrlValidationResult.Invalid && urlInput.trim().length > 6) validation.reason
    else null

  LinkGrabShell(
    snackbarHostState = snackbarHostState,
    topBar = { compactWidth ->
      LinkGrabNavbar(
        isSignedIn = false,
        userDisplayName = null,
        userPhotoUrl = null,
        isDarkTheme = isDarkTheme,
        isHistorySelected = false,
        compactWidth = compactWidth,
        onLogoClick = { showDiagnostics = false },
        onPrivacyClick = { showPrivacyDialog = true },
        onHelpClick = { showHelpDialog = true },
        onHistoryClick = { showAuthDialog = true },
        onSignInClick = { showAuthDialog = true },
        onToggleTheme = onToggleTheme,
        onOpenSettings = { showAuthDialog = true },
        onOpenDiagnostics = { showDiagnostics = true },
        onSignOut = {},
      )
    },
  ) { compactLayout ->
    if (showDiagnostics) {
      ApiHealthDiagnosticScreen(
        healthState = apiHealthState,
        configuredUrl = UserSettings.DEFAULT_BACKEND_BASE_URL,
        onRunHealthCheck = onRunApiHealthCheck,
        onBack = { showDiagnostics = false },
      )
    } else {
      HeroLandingContent(
        urlInput = urlInput,
        isUrlValid = isUrlValid,
        validationError = validationError,
        isFetching = false,
        compactLayout = compactLayout,
        apiHealthState = apiHealthState,
        onOpenDiagnostics = { showDiagnostics = true },
        onUrlChange = { urlInput = it },
        onFetchClick = { showAuthDialog = true },
      )
    }
  }

  if (showAuthDialog) {
    AuthDialog(
      onDismiss = { showAuthDialog = false },
      onAuthSuccess = { showAuthDialog = false },
    )
  }
  if (showPrivacyDialog) {
    PrivacyDialog(onDismiss = { showPrivacyDialog = false })
  }
  if (showHelpDialog) {
    HelpDialog(onDismiss = { showHelpDialog = false })
  }
}

@Composable
private fun AuthenticatedLinkGrabApp(
  currentUser: FirebaseUser,
  isDarkTheme: Boolean,
  sharedUrl: String?,
  apiHealthState: ApiHealthUiState,
  onRunApiHealthCheck: (String) -> Unit,
  onConsumedSharedUrl: () -> Unit,
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val credentialManager = remember { CredentialManager.create(context) }

  val viewModel: LinkGrabViewModel =
    viewModel(
      key = currentUser.uid,
      factory =
        viewModelFactory {
          initializer {
            val app =
              checkNotNull(this[APPLICATION_KEY]) {
                "APPLICATION_KEY missing from CreationExtras"
              }
            val databaseId = app.getString(R.string.firestore_database_id)
            val db = FirebaseFirestore.getInstance(databaseId)
            val repository = LinkGrabRepository(db = db)
            val extractor = MediaExtractorService(app.applicationContext)
            val themePrefs = ThemePreferences(app.applicationContext)
            LinkGrabViewModel(
              repository = repository,
              extractor = extractor,
              themePreferences = themePrefs,
              currentUser = currentUser,
            )
          }
        },
    )

  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  val profileState by viewModel.profileState.collectAsStateWithLifecycle()
  val downloadsState by viewModel.downloadsState.collectAsStateWithLifecycle()

  val snackbarHostState = remember { SnackbarHostState() }
  var showPrivacyDialog by remember { mutableStateOf(false) }
  var showHelpDialog by remember { mutableStateOf(false) }

  LaunchedEffect(sharedUrl) {
    if (!sharedUrl.isNullOrBlank()) {
      viewModel.onUrlChanged(sharedUrl)
      viewModel.navigateTo(AppRoute.HOME)
      onConsumedSharedUrl()
    }
  }

  LaunchedEffect(uiState.toastMessage) {
    val msg = uiState.toastMessage
    if (!msg.isNullOrBlank()) {
      snackbarHostState.showSnackbar(msg)
      viewModel.clearToast()
    }
  }

  val profile = (profileState as? UiState.Success)?.data
  val settings = profile?.settings ?: UserSettings()
  val downloads = (downloadsState as? UiState.Success)?.data.orEmpty()
  val activeDocJob by viewModel.activeJobFlow.collectAsStateWithLifecycle()
  val activeJob = activeDocJob ?: downloads.firstOrNull { it.id == uiState.activeJobId }

  val openSavedUri: (String) -> Unit = { uriString ->
    val viewIntent =
      Intent(Intent.ACTION_VIEW).apply {
        data = Uri.parse(uriString)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
      }
    runCatching { context.startActivity(viewIntent) }
      .onFailure {
        runCatching {
          context.startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS))
        }.onFailure {
          viewModel.showToast("Saved to Downloads/LinkGrab")
        }
      }
  }

  LinkGrabShell(
    snackbarHostState = snackbarHostState,
    topBar = { compactWidth ->
      LinkGrabNavbar(
        isSignedIn = true,
        userDisplayName = currentUser.displayName ?: profile?.displayName,
        userPhotoUrl = currentUser.photoUrl?.toString() ?: profile?.photoURL,
        isDarkTheme = isDarkTheme,
        isHistorySelected = uiState.currentRoute == AppRoute.HISTORY,
        compactWidth = compactWidth,
        onLogoClick = { viewModel.navigateTo(AppRoute.HOME) },
        onPrivacyClick = { showPrivacyDialog = true },
        onHelpClick = { showHelpDialog = true },
        onHistoryClick = {
          viewModel.navigateTo(
            if (uiState.currentRoute == AppRoute.HISTORY) AppRoute.HOME else AppRoute.HISTORY
          )
        },
        onSignInClick = {},
        onToggleTheme = { viewModel.updateTheme(!isDarkTheme) },
        onOpenSettings = { viewModel.navigateTo(AppRoute.SETTINGS) },
        onOpenDiagnostics = { viewModel.navigateTo(AppRoute.DIAGNOSTICS) },
        onSignOut = { signOutUser(credentialManager, scope) },
      )
    },
  ) { compactLayout ->
    Column(modifier = Modifier.fillMaxSize()) {
      AnimatedVisibility(visible = uiState.firebaseSync.status != SyncTaskStatus.IDLE) {
        Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
          FirebaseSyncProgressCard(
            sync = uiState.firebaseSync,
            onDismiss = viewModel::dismissFirebaseSync,
          )
        }
      }

      Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
        when (uiState.currentRoute) {
          AppRoute.HOME -> {
            HeroLandingContent(
              urlInput = uiState.urlInput,
              isUrlValid = uiState.isUrlValid,
              validationError = uiState.urlValidationError,
              isFetching = uiState.isFetching,
              compactLayout = compactLayout,
              apiHealthState = apiHealthState,
              onOpenDiagnostics = { viewModel.navigateTo(AppRoute.DIAGNOSTICS) },
              onUrlChange = viewModel::onUrlChanged,
              onFetchClick = viewModel::fetchMedia,
            ) {
              androidx.compose.animation.AnimatedVisibility(visible = uiState.isFetching) {
                MediaResultSkeleton()
              }
              val media = uiState.fetchedMedia
              if (!uiState.isFetching && media != null) {
                MediaResultCard(
                  media = media,
                  selectedFormat = uiState.selectedFormat,
                  selectedQuality = uiState.selectedQuality,
                  activeJob = activeJob,
                  liveJobProgress = activeJob?.id?.let { uiState.liveJobProgress[it] },
                  hasCustomBackend = settings.effectiveBackendUrl().isNotBlank(),
                  onSelectFormat = viewModel::selectFormat,
                  onSelectQuality = viewModel::selectQuality,
                  onTogglePlaylistItem = viewModel::togglePlaylistItem,
                  onSelectAllPlaylist = viewModel::setAllPlaylistItemsSelected,
                  onStartDownload = viewModel::startDownloadAfterConsentCheck,
                  onOpenSavedFile = openSavedUri,
                  onRetryJob = viewModel::redownloadJob,
                  onDismissProgress = viewModel::dismissActiveJob,
                  onOpenSettings = { viewModel.navigateTo(AppRoute.SETTINGS) },
                )
              } else if (!uiState.isFetching && activeJob != null) {
                DownloadProgressIndicatorCard(
                  job = activeJob,
                  onOpenSavedFile = openSavedUri,
                  onRetry = viewModel::redownloadJob,
                  onDismiss = viewModel::dismissActiveJob,
                  showJobHeaderTitle = true,
                  liveProgressOverride = uiState.liveJobProgress[activeJob.id],
                )
              }
            }
          }
          AppRoute.HISTORY -> {
            HistoryScreen(
              downloadsState = downloadsState,
              liveJobProgress = uiState.liveJobProgress,
              onBack = { viewModel.navigateTo(AppRoute.HOME) },
              onRedownload = viewModel::redownloadJob,
              onDeleteJob = viewModel::deleteJob,
              onOpenSavedFile = openSavedUri,
              onClearAll = viewModel::clearHistory,
            )
          }
          AppRoute.SETTINGS -> {
            SettingsScreen(
              settings = settings,
              userEmail = currentUser.email ?: profile?.email.orEmpty(),
              apiHealthState = apiHealthState,
              onRunApiHealthCheck = onRunApiHealthCheck,
              onBack = { viewModel.navigateTo(AppRoute.HOME) },
              onSaveSettings = viewModel::saveSettings,
              onClearHistory = viewModel::clearHistory,
              onDeleteAccountData = {
                viewModel.deleteAccountData {
                  signOutUser(credentialManager, scope)
                }
              },
            )
          }
          AppRoute.DIAGNOSTICS -> {
            ApiHealthDiagnosticScreen(
              healthState = apiHealthState,
              configuredUrl = settings.effectiveBackendUrl(),
              onRunHealthCheck = onRunApiHealthCheck,
              onBack = { viewModel.navigateTo(AppRoute.HOME) },
            )
          }
        }
      }
    }
  }

  if (uiState.showLegalConsentDialog) {
    LegalConsentDialog(
      onConfirm = viewModel::confirmLegalAndStartDownload,
      onDismiss = viewModel::dismissLegalDialog,
    )
  }
  if (showPrivacyDialog) {
    PrivacyDialog(onDismiss = { showPrivacyDialog = false })
  }
  if (showHelpDialog) {
    HelpDialog(onDismiss = { showHelpDialog = false })
  }
}

@Composable
private fun LinkGrabShell(
  snackbarHostState: SnackbarHostState,
  topBar: @Composable (compactWidth: Boolean) -> Unit,
  content: @Composable (compactLayout: Boolean) -> Unit,
) {
  val colors = LinkGrabTheme.colors

  BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
    val compactWidth = maxWidth < 460.dp
    val compactInputLayout = maxWidth < 600.dp

    Box(
      modifier =
        Modifier.fillMaxSize()
          .background(colors.canvasBg)
          .drawBehind {
            drawCircle(
              brush =
                Brush.radialGradient(
                  colors = listOf(colors.radialGlowTop, Color.Transparent),
                  center = Offset(size.width * 0.28f, size.height * 0.16f),
                  radius = size.maxDimension * 0.55f,
                ),
            )
            drawCircle(
              brush =
                Brush.radialGradient(
                  colors = listOf(colors.radialGlowAccent, Color.Transparent),
                  center = Offset(size.width * 0.78f, size.height * 0.24f),
                  radius = size.maxDimension * 0.45f,
                ),
            )
          }
    ) {
      Scaffold(
        modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
        containerColor = Color.Transparent,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = { topBar(compactWidth) },
      ) { innerPadding ->
        Box(
          modifier = Modifier.fillMaxSize().padding(innerPadding),
          contentAlignment = Alignment.TopCenter,
        ) {
          Box(modifier = Modifier.fillMaxSize().widthIn(max = 780.dp)) {
            content(compactInputLayout)
          }
        }
      }
    }
  }
}

@Composable
private fun HeroLandingContent(
  urlInput: String,
  isUrlValid: Boolean,
  validationError: String?,
  isFetching: Boolean,
  compactLayout: Boolean,
  apiHealthState: ApiHealthUiState,
  onOpenDiagnostics: () -> Unit,
  onUrlChange: (String) -> Unit,
  onFetchClick: () -> Unit,
  resultSection: @Composable () -> Unit = {},
) {
  val colors = LinkGrabTheme.colors

  BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
    val viewportHeight = maxHeight
    Column(
      modifier =
        Modifier.fillMaxWidth()
          .heightIn(min = viewportHeight)
          .verticalScroll(rememberScrollState())
          .padding(horizontal = 20.dp, vertical = 24.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
      Spacer(modifier = Modifier.height(6.dp))

      Text(
        text = stringResource(R.string.hero_title),
        style =
          (if (compactLayout) MaterialTheme.typography.displayMedium
          else MaterialTheme.typography.displayLarge)
            .copy(
              brush = colors.heroTextBrush,
              fontWeight = FontWeight.ExtraBold,
            ),
        textAlign = TextAlign.Center,
      )

      Text(
        text = stringResource(R.string.hero_subtitle),
        style = MaterialTheme.typography.bodyLarge,
        color = colors.textSecondary,
        textAlign = TextAlign.Center,
        modifier = Modifier.widthIn(max = 560.dp),
      )

      HeroInputCard(
        urlInput = urlInput,
        isUrlValid = isUrlValid,
        validationError = validationError,
        isFetching = isFetching,
        compactLayout = compactLayout,
        onUrlChange = onUrlChange,
        onFetchClick = onFetchClick,
      )

      resultSection()

      Spacer(modifier = Modifier.weight(1f))

      ApiStatusPill(
        healthState = apiHealthState,
        onClick = onOpenDiagnostics,
      )

      LegalNoticeFooterCard()
    }
  }
}
