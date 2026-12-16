package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.R
import com.example.ui.theme.LinkGrabTheme

@Composable
fun LinkGrabNavbar(
  isSignedIn: Boolean,
  userDisplayName: String?,
  userPhotoUrl: String?,
  isDarkTheme: Boolean,
  isHistorySelected: Boolean,
  compactWidth: Boolean,
  onLogoClick: () -> Unit,
  onPrivacyClick: () -> Unit,
  onHelpClick: () -> Unit,
  onHistoryClick: () -> Unit,
  onSignInClick: () -> Unit,
  onToggleTheme: () -> Unit,
  onOpenSettings: () -> Unit,
  onOpenDiagnostics: () -> Unit,
  onSignOut: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val colors = LinkGrabTheme.colors
  var menuExpanded by remember { mutableStateOf(false) }

  Surface(
    modifier = modifier.fillMaxWidth(),
    color = colors.canvasBg.copy(alpha = 0.85f),
    border = BorderStroke(1.dp, colors.glassCardBorder.copy(alpha = 0.6f)),
  ) {
    Row(
      modifier =
        Modifier.fillMaxWidth()
          .padding(horizontal = if (compactWidth) 10.dp else 16.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      // Left: Brand Logo + Gradient Name + v1.0 pill
      Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
          Modifier.weight(1f, fill = false)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onLogoClick)
            .padding(end = 4.dp)
            .testTag("navbar_logo"),
      ) {
        Box(
          modifier =
            Modifier.size(if (compactWidth) 34.dp else 38.dp)
              .clip(RoundedCornerShape(10.dp))
              .background(colors.inputFieldBg)
              .border(1.8.dp, colors.logoBorderBrush, RoundedCornerShape(10.dp)),
          contentAlignment = Alignment.Center,
        ) {
          Icon(
            imageVector = Icons.Rounded.Download,
            contentDescription = stringResource(R.string.app_name),
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(if (compactWidth) 18.dp else 20.dp),
          )
        }
        Spacer(modifier = Modifier.width(if (compactWidth) 6.dp else 8.dp))
        Text(
          text = stringResource(R.string.app_name),
          style =
            MaterialTheme.typography.titleLarge.copy(
              fontSize = if (compactWidth) 17.sp else 20.sp,
              brush = colors.heroTextBrush,
              fontWeight = FontWeight.ExtraBold,
            ),
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Spacer(modifier = Modifier.width(if (compactWidth) 5.dp else 7.dp))
        Surface(
          shape = RoundedCornerShape(999.dp),
          color = colors.pillBg,
          border = BorderStroke(1.dp, colors.pillBorder),
        ) {
          Text(
            text = stringResource(R.string.version_badge),
            style =
              MaterialTheme.typography.labelSmall.copy(
                fontSize = if (compactWidth) 10.sp else 11.sp
              ),
            color = colors.textSecondary,
            modifier =
              Modifier.padding(
                horizontal = if (compactWidth) 6.dp else 7.dp,
                vertical = if (compactWidth) 2.dp else 3.dp,
              ),
            maxLines = 1,
          )
        }
      }

      // Right: Privacy, Help, History / Sign in, Theme Toggle, Avatar
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compactWidth) 0.dp else 2.dp),
      ) {
        IconButton(
          onClick = onPrivacyClick,
          modifier = Modifier.size(48.dp).testTag("privacy_button"),
        ) {
          Icon(
            imageVector = Icons.Rounded.Shield,
            contentDescription = stringResource(R.string.privacy_label),
            tint = colors.shieldTint,
            modifier = Modifier.size(20.dp),
          )
        }

        IconButton(
          onClick = onHelpClick,
          modifier = Modifier.size(48.dp).testTag("help_button"),
        ) {
          Icon(
            imageVector = Icons.AutoMirrored.Rounded.HelpOutline,
            contentDescription = stringResource(R.string.help_label),
            tint = colors.helpTint,
            modifier = Modifier.size(20.dp),
          )
        }

        if (isSignedIn) {
          Surface(
            onClick = onHistoryClick,
            shape = RoundedCornerShape(10.dp),
            color =
              if (isHistorySelected) colors.pillBg else colors.canvasBg.copy(alpha = 0f),
            border =
              if (isHistorySelected) BorderStroke(1.dp, colors.pillBorder) else null,
            modifier = Modifier.testTag("history_button"),
          ) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            ) {
              Icon(
                imageVector = Icons.Rounded.History,
                contentDescription = stringResource(R.string.history_label),
                tint = colors.historyTint,
                modifier = Modifier.size(18.dp),
              )
              if (!compactWidth) {
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                  text = stringResource(R.string.history_label),
                  style = MaterialTheme.typography.labelLarge,
                  color = colors.textPrimary,
                )
              }
            }
          }
        } else {
          Surface(
            onClick = onSignInClick,
            shape = RoundedCornerShape(10.dp),
            color = colors.pillBg,
            border = BorderStroke(1.dp, colors.pillBorder),
            modifier = Modifier.testTag("navbar_signin_button"),
          ) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            ) {
              Icon(
                imageVector = Icons.Rounded.Person,
                contentDescription = stringResource(R.string.sign_in_label),
                tint = colors.historyTint,
                modifier = Modifier.size(16.dp),
              )
              Spacer(modifier = Modifier.width(6.dp))
              Text(
                text = stringResource(R.string.sign_in_label),
                style = MaterialTheme.typography.labelLarge,
                color = colors.textPrimary,
              )
            }
          }
        }

        Surface(
          onClick = onToggleTheme,
          shape = RoundedCornerShape(11.dp),
          color = colors.pillBg,
          border = BorderStroke(1.dp, colors.pillBorder),
          modifier = Modifier.padding(start = 4.dp).size(40.dp).testTag("theme_toggle_button"),
        ) {
          Box(contentAlignment = Alignment.Center) {
            Icon(
              imageVector = if (isDarkTheme) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,
              contentDescription = "Toggle theme",
              tint = colors.themeIconTint,
              modifier = Modifier.size(18.dp),
            )
          }
        }

        if (isSignedIn) {
          Box(modifier = Modifier.padding(start = 4.dp)) {
            Surface(
              onClick = { menuExpanded = true },
              shape = CircleShape,
              color = colors.pillBg,
              border = BorderStroke(1.2.dp, colors.logoBorderBrush),
              modifier = Modifier.size(38.dp).testTag("avatar_menu_button"),
            ) {
              if (!userPhotoUrl.isNullOrBlank()) {
                AsyncImage(
                  model = userPhotoUrl,
                  contentDescription = userDisplayName ?: "Account menu",
                  contentScale = ContentScale.Crop,
                  modifier = Modifier.size(38.dp).clip(CircleShape),
                )
              } else {
                Box(contentAlignment = Alignment.Center) {
                  Text(
                    text = (userDisplayName?.firstOrNull() ?: 'U').uppercaseChar().toString(),
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.textPrimary,
                  )
                }
              }
            }

            DropdownMenu(
              expanded = menuExpanded,
              onDismissRequest = { menuExpanded = false },
            ) {
              if (!userDisplayName.isNullOrBlank()) {
                DropdownMenuItem(
                  text = {
                    Text(
                      text = userDisplayName,
                      style = MaterialTheme.typography.labelLarge,
                      maxLines = 1,
                      overflow = TextOverflow.Ellipsis,
                    )
                  },
                  onClick = {},
                  enabled = false,
                )
              }
              DropdownMenuItem(
                text = { Text(stringResource(R.string.settings_label)) },
                leadingIcon = {
                  Icon(Icons.Rounded.Settings, contentDescription = null)
                },
                onClick = {
                  menuExpanded = false
                  onOpenSettings()
                },
              )
              DropdownMenuItem(
                text = { Text(stringResource(R.string.api_diagnostics_label)) },
                leadingIcon = {
                  Icon(Icons.Rounded.MonitorHeart, contentDescription = null)
                },
                onClick = {
                  menuExpanded = false
                  onOpenDiagnostics()
                },
              )
              DropdownMenuItem(
                text = { Text(stringResource(R.string.sign_out_label)) },
                leadingIcon = {
                  Icon(Icons.AutoMirrored.Rounded.Logout, contentDescription = null)
                },
                onClick = {
                  menuExpanded = false
                  onSignOut()
                },
              )
            }
          }
        }
      }
    }
  }
}
