package com.example.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import com.example.R
import com.example.auth.onGoogleSignInClicked
import com.example.model.ApiHealthUiState
import com.example.model.MediaFormat
import com.example.model.MediaQuality
import com.example.model.ThemeMode
import com.example.model.UserSettings
import com.example.ui.theme.LinkGrabTheme

@Composable
fun LegalNoticeFooterCard(modifier: Modifier = Modifier) {
  val colors = LinkGrabTheme.colors
  Surface(
    modifier = modifier.fillMaxWidth(),
    shape = RoundedCornerShape(18.dp),
    color = colors.glassCardBg,
    border = BorderStroke(1.dp, colors.glassCardBorder),
  ) {
    Text(
      text =
        buildAnnotatedString {
          withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = colors.textPrimary)) {
            append(stringResource(R.string.legal_notice_title))
            append(" ")
          }
          withStyle(SpanStyle(color = colors.textSecondary)) {
            append(stringResource(R.string.legal_notice_body))
          }
        },
      style = MaterialTheme.typography.bodySmall,
      textAlign = TextAlign.Center,
      modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
    )
  }
}

@Composable
fun AuthDialog(
  onDismiss: () -> Unit,
  onAuthSuccess: () -> Unit,
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val credentialManager = remember { CredentialManager.create(context) }
  val colors = LinkGrabTheme.colors

  var agreed by remember { mutableStateOf(true) }
  var isLoading by remember { mutableStateOf(false) }
  var errorMsg by remember { mutableStateOf<String?>(null) }

  AlertDialog(
    onDismissRequest = { if (!isLoading) onDismiss() },
    containerColor = MaterialTheme.colorScheme.surface,
    title = {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
          imageVector = Icons.Rounded.Lock,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.primary,
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text("Sign in to LinkGrab")
      }
    },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
          text =
            "Sign in with Google to inspect links, sync download history in Cloud Firestore, and save media files.",
          style = MaterialTheme.typography.bodyMedium,
          color = colors.textSecondary,
        )

        Surface(
          onClick = { agreed = !agreed },
          shape = RoundedCornerShape(12.dp),
          color = colors.inputFieldBg,
          border = BorderStroke(1.dp, colors.inputFieldBorder),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Checkbox(
              checked = agreed,
              onCheckedChange = { agreed = it },
              modifier = Modifier.testTag("auth_legal_checkbox"),
            )
            Text(
              text =
                "I agree to only download content I own or have permission / Creative Commons rights to use.",
              style = MaterialTheme.typography.bodySmall,
              color = colors.textPrimary,
            )
          }
        }

        if (!errorMsg.isNullOrBlank()) {
          Text(
            text = errorMsg.orEmpty(),
            style = MaterialTheme.typography.bodySmall,
            color = colors.errorTint,
          )
        }
      }
    },
    confirmButton = {
      Button(
        onClick = {
          errorMsg = null
          isLoading = true
          onGoogleSignInClicked(
            context = context,
            credentialManager = credentialManager,
            onAuthSuccess = {
              isLoading = false
              onAuthSuccess()
            },
            onAuthError = { msg ->
              isLoading = false
              errorMsg = msg
            },
            scope = scope,
            onAuthCancelled = { isLoading = false },
          )
        },
        enabled = agreed && !isLoading,
        modifier = Modifier.testTag("google_signin_button"),
      ) {
        if (isLoading) {
          CircularProgressIndicator(
            modifier = Modifier.size(18.dp),
            color = MaterialTheme.colorScheme.onPrimary,
            strokeWidth = 2.dp,
          )
          Spacer(modifier = Modifier.width(8.dp))
        }
        Text("Sign in with Google")
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss, enabled = !isLoading) {
        Text("Cancel")
      }
    },
  )
}

@Composable
fun LegalConsentDialog(
  onConfirm: () -> Unit,
  onDismiss: () -> Unit,
) {
  var checked by remember { mutableStateOf(false) }
  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = MaterialTheme.colorScheme.surface,
    title = { Text("Confirm Copyright Responsibility") },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
          text = stringResource(R.string.legal_notice_body),
          style = MaterialTheme.typography.bodyMedium,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
          Checkbox(
            checked = checked,
            onCheckedChange = { checked = it },
            modifier = Modifier.testTag("legal_confirm_checkbox"),
          )
          Text(
            text = "I agree and will comply with copyright law.",
            style = MaterialTheme.typography.bodySmall,
          )
        }
      }
    },
    confirmButton = {
      Button(
        onClick = onConfirm,
        enabled = checked,
        modifier = Modifier.testTag("legal_confirm_button"),
      ) {
        Text("I Agree & Download")
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) { Text("Cancel") }
    },
  )
}

@Composable
fun PrivacyDialog(onDismiss: () -> Unit) {
  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = MaterialTheme.colorScheme.surface,
    icon = { Icon(Icons.Rounded.Shield, contentDescription = null, tint = LinkGrabTheme.colors.shieldTint) },
    title = { Text("Privacy & Safety Safeguards") },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("• Google Sign-In isolates your download history under your private Firestore user document.")
        Text("• Built-in URL & DNS validation blocks localhost, private LAN IPs, and cloud metadata endpoints.")
        Text("• Hourly rate limit (10 downloads/hour) and 500 MB file size cap protect device and service health.")
        Text("• Saved media files are written directly to your device's Downloads/LinkGrab folder.")
      }
    },
    confirmButton = {
      TextButton(onClick = onDismiss) { Text("Got it") }
    },
  )
}

@Composable
fun HelpDialog(onDismiss: () -> Unit) {
  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = MaterialTheme.colorScheme.surface,
    icon = {
      Icon(
        Icons.AutoMirrored.Rounded.HelpOutline,
        contentDescription = null,
        tint = LinkGrabTheme.colors.helpTint,
      )
    },
    title = { Text("How LinkGrab Works") },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("1. Sign in with Google and paste or share any public media URL.")
        Text("2. Tap Fetch Media to inspect title, thumbnail, duration, and available formats.")
        Text("3. Direct MP4 and MP3 links download natively onto your phone.")
        Text("4. For YouTube/playlist extraction and MP3/MP4 transcoding via yt-dlp + ffmpeg, LinkGrab calls your Render backend (${UserSettings.DEFAULT_BACKEND_BASE_URL}).")
      }
    },
    confirmButton = {
      TextButton(onClick = onDismiss) { Text("Close") }
    },
  )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
  settings: UserSettings,
  userEmail: String,
  apiHealthState: ApiHealthUiState,
  onRunApiHealthCheck: (String) -> Unit,
  onBack: () -> Unit,
  onSaveSettings: (UserSettings) -> Unit,
  onClearHistory: () -> Unit,
  onDeleteAccountData: () -> Unit,
  modifier: Modifier = Modifier,
) {
  BackHandler(onBack = onBack)
  val colors = LinkGrabTheme.colors
  var themeMode by remember(settings) { mutableStateOf(ThemeMode.fromString(settings.themeMode)) }
  var defaultFormat by remember(settings) { mutableStateOf(MediaFormat.fromString(settings.defaultFormat)) }
  var defaultQuality by remember(settings) { mutableStateOf(MediaQuality.fromLabel(settings.defaultQuality)) }
  var backendUrl by remember(settings) { mutableStateOf(settings.effectiveBackendUrl()) }
  var confirmDeleteDialog by remember { mutableStateOf(false) }

  Column(
    modifier =
      modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
    verticalArrangement = Arrangement.spacedBy(16.dp),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      IconButton(onClick = onBack, modifier = Modifier.size(48.dp).testTag("settings_back_button")) {
        Icon(
          imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
          contentDescription = "Back",
          tint = colors.textPrimary,
        )
      }
      Spacer(modifier = Modifier.width(4.dp))
      Text(
        text = "Settings",
        style = MaterialTheme.typography.headlineMedium,
        color = colors.textPrimary,
      )
    }

    Surface(
      shape = RoundedCornerShape(20.dp),
      color = colors.glassCardBg,
      border = BorderStroke(1.dp, colors.glassCardBorder),
    ) {
      Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("Account", style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
        Text("Signed in as $userEmail", style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)

        HorizontalDivider(color = colors.glassCardBorder)

        Text("Theme", style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
          ThemeMode.entries.forEach { mode ->
            val selected = themeMode == mode
            Surface(
              onClick = { themeMode = mode },
              shape = RoundedCornerShape(10.dp),
              color = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.2f) else colors.inputFieldBg,
              border = BorderStroke(1.dp, if (selected) MaterialTheme.colorScheme.primary else colors.inputFieldBorder),
            ) {
              Text(
                text = mode.name.lowercase().replaceFirstChar { it.uppercase() },
                style = MaterialTheme.typography.labelLarge,
                color = colors.textPrimary,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
              )
            }
          }
        }

        Text("Default Format", style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
          MediaFormat.entries.forEach { fmt ->
            val selected = defaultFormat == fmt
            Surface(
              onClick = {
                defaultFormat = fmt
                defaultQuality = if (fmt.isAudioOnly) MediaQuality.Q_320KBPS else MediaQuality.Q_720P
              },
              shape = RoundedCornerShape(10.dp),
              color = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.2f) else colors.inputFieldBg,
              border = BorderStroke(1.dp, if (selected) MaterialTheme.colorScheme.primary else colors.inputFieldBorder),
            ) {
              Text(
                text = fmt.name,
                style = MaterialTheme.typography.labelLarge,
                color = colors.textPrimary,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
              )
            }
          }
        }

        Text("Default Quality", style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
          MediaQuality.entries.filter { it.forAudio == defaultFormat.isAudioOnly }.forEach { q ->
            val selected = defaultQuality == q
            Surface(
              onClick = { defaultQuality = q },
              shape = RoundedCornerShape(10.dp),
              color = if (selected) colors.pillBg else colors.inputFieldBg,
              border = BorderStroke(1.dp, if (selected) MaterialTheme.colorScheme.secondary else colors.inputFieldBorder),
            ) {
              Text(
                text = q.label,
                style = MaterialTheme.typography.labelMedium,
                color = colors.textPrimary,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
              )
            }
          }
        }

        Text(
          text = "yt-dlp Cloud Functions / Cloud Run URL (Optional)",
          style = MaterialTheme.typography.titleMedium,
          color = colors.textPrimary,
        )
        OutlinedTextField(
          value = backendUrl,
          onValueChange = { backendUrl = it },
          placeholder = { Text(UserSettings.DEFAULT_BACKEND_BASE_URL) },
          singleLine = true,
          modifier = Modifier.fillMaxWidth().testTag("backend_url_input"),
        )

        Button(
          onClick = {
            onSaveSettings(
              UserSettings(
                themeMode = themeMode.name,
                defaultFormat = defaultFormat.name,
                defaultQuality = defaultQuality.label,
                backendBaseUrl = backendUrl.trim(),
              )
            )
          },
          modifier = Modifier.fillMaxWidth().testTag("save_settings_button"),
        ) {
          Text("Save Preferences")
        }
      }
    }

    ApiHealthDiagnosticCard(
      healthState = apiHealthState,
      targetUrl = backendUrl.trim().ifBlank { UserSettings.DEFAULT_BACKEND_BASE_URL },
      onRunHealthCheck = onRunApiHealthCheck,
    )

    Surface(
      shape = RoundedCornerShape(20.dp),
      color = colors.glassCardBg,
      border = BorderStroke(1.dp, colors.errorTint.copy(alpha = 0.35f)),
    ) {
      Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Data & Danger Zone", style = MaterialTheme.typography.titleMedium, color = colors.errorTint)
        OutlinedButton(
          onClick = onClearHistory,
          modifier = Modifier.fillMaxWidth(),
        ) {
          Text("Clear Download History")
        }
        Button(
          onClick = { confirmDeleteDialog = true },
          colors = ButtonDefaults.buttonColors(containerColor = colors.errorTint),
          modifier = Modifier.fillMaxWidth().testTag("delete_account_data_button"),
        ) {
          Icon(Icons.Rounded.DeleteForever, contentDescription = null)
          Spacer(modifier = Modifier.width(8.dp))
          Text("Delete Account Data & Sign Out")
        }
      }
    }

    Spacer(modifier = Modifier.height(24.dp))
  }

  if (confirmDeleteDialog) {
    AlertDialog(
      onDismissRequest = { confirmDeleteDialog = false },
      title = { Text("Delete all account data?") },
      text = {
        Text("This permanently deletes your Firestore profile, download history, and rate-limit records, then signs you out.")
      },
      confirmButton = {
        Button(
          onClick = {
            confirmDeleteDialog = false
            onDeleteAccountData()
          },
          colors = ButtonDefaults.buttonColors(containerColor = colors.errorTint),
        ) {
          Text("Delete Everything")
        }
      },
      dismissButton = {
        TextButton(onClick = { confirmDeleteDialog = false }) { Text("Cancel") }
      },
    )
  }
}
