package com.example.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.model.ApiHealthReport
import com.example.model.ApiHealthUiState
import com.example.model.UserSettings
import com.example.ui.theme.LinkGrabTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ApiStatusPill(
  healthState: ApiHealthUiState,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val colors = LinkGrabTheme.colors

  val (dotColor, statusText, isBusy) =
    when (healthState) {
      ApiHealthUiState.Idle -> Triple(colors.textMuted, "API Health: Tap to test Render", false)
      is ApiHealthUiState.Checking -> {
        val text =
          if (healthState.isColdStartLikely || healthState.isRetryingColdStart) {
            "Waking Render API (${healthState.elapsedSeconds}s / ~60s)…"
          } else {
            "Checking Render API (${healthState.elapsedSeconds}s)…"
          }
        Triple(colors.warningTint, text, true)
      }
      is ApiHealthUiState.Result -> {
        val r = healthState.report
        when {
          r.isHealthy && !r.hasExtractorTools ->
            Triple(
              colors.warningTint,
              "Render API Degraded • Missing yt-dlp/FFmpeg",
              false,
            )
          r.isHealthy ->
            Triple(
              colors.successTint,
              "Render API Online • ${formatLatency(r.latencyMs)} • Diagnostics",
              false,
            )
          r.isTimedOut ->
            Triple(colors.warningTint, "Render API Timed Out • Tap to retry", false)
          else ->
            Triple(colors.errorTint, "Render API Offline • Tap to inspect", false)
        }
      }
    }

  Surface(
    onClick = onClick,
    shape = RoundedCornerShape(999.dp),
    color = colors.glassCardBg,
    border = BorderStroke(1.dp, colors.glassCardBorder),
    modifier = modifier.heightIn(min = 48.dp).testTag("api_status_pill"),
  ) {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
      if (isBusy) {
        CircularProgressIndicator(
          modifier = Modifier.size(14.dp),
          strokeWidth = 2.dp,
          color = dotColor,
        )
      } else {
        Box(
          modifier = Modifier.size(9.dp).clip(CircleShape).background(dotColor)
        )
      }
      Text(
        text = statusText,
        style = MaterialTheme.typography.labelMedium,
        color = colors.textSecondary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    }
  }
}

@Composable
fun ApiHealthDiagnosticScreen(
  healthState: ApiHealthUiState,
  configuredUrl: String,
  onRunHealthCheck: (String) -> Unit,
  onBack: () -> Unit,
  modifier: Modifier = Modifier,
) {
  BackHandler(onBack = onBack)
  val colors = LinkGrabTheme.colors

  Column(
    modifier =
      modifier.fillMaxSize()
        .verticalScroll(rememberScrollState())
        .padding(horizontal = 16.dp, vertical = 12.dp),
    verticalArrangement = Arrangement.spacedBy(16.dp),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      IconButton(
        onClick = onBack,
        modifier = Modifier.size(48.dp).testTag("diagnostics_back_button"),
      ) {
        Icon(
          imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
          contentDescription = "Back",
          tint = colors.textPrimary,
        )
      }
      Spacer(modifier = Modifier.width(4.dp))
      Text(
        text = "API Health Diagnostics",
        style = MaterialTheme.typography.headlineMedium,
        color = colors.textPrimary,
      )
    }

    ApiHealthDiagnosticCard(
      healthState = healthState,
      targetUrl = configuredUrl.ifBlank { UserSettings.DEFAULT_BACKEND_BASE_URL },
      onRunHealthCheck = onRunHealthCheck,
    )

    Surface(
      shape = RoundedCornerShape(18.dp),
      color = colors.glassCardBg,
      border = BorderStroke(1.dp, colors.glassCardBorder),
    ) {
      Column(
        modifier = Modifier.fillMaxWidth().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Text(
          text = "Live Render Endpoints",
          style = MaterialTheme.typography.titleMedium,
          color = colors.textPrimary,
        )
        EndpointRow("GET /", "Live service banner & status check")
        EndpointRow("GET /health", "yt-dlp & FFmpeg readiness probe")
        EndpointRow("GET /diagnostics", "yt-dlp version, FFmpeg & JS runtime info")
        EndpointRow("POST /fetchMediaInfo", "Extracts title, duration, and formats")
        EndpointRow("POST /createDownload", "Generates signed /files/<token> stream")
      }
    }

    Spacer(modifier = Modifier.height(16.dp))
  }
}

@Composable
private fun EndpointRow(path: String, description: String) {
  val colors = LinkGrabTheme.colors
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.spacedBy(10.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Surface(
      shape = RoundedCornerShape(8.dp),
      color = colors.pillBg,
      border = BorderStroke(1.dp, colors.pillBorder),
    ) {
      Text(
        text = path,
        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
        color = MaterialTheme.colorScheme.secondary,
        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
      )
    }
    Text(
      text = description,
      style = MaterialTheme.typography.bodySmall,
      color = colors.textSecondary,
      modifier = Modifier.weight(1f),
    )
  }
}

@Composable
fun ApiHealthDiagnosticCard(
  healthState: ApiHealthUiState,
  targetUrl: String,
  onRunHealthCheck: (String) -> Unit,
  modifier: Modifier = Modifier,
) {
  val colors = LinkGrabTheme.colors
  val isChecking = healthState is ApiHealthUiState.Checking
  val report = (healthState as? ApiHealthUiState.Result)?.report

  val (badgeText, badgeColor) =
    when (healthState) {
      ApiHealthUiState.Idle -> "READY" to colors.textMuted
      is ApiHealthUiState.Checking ->
        if (healthState.isColdStartLikely || healthState.isRetryingColdStart) {
          "COLD START" to colors.warningTint
        } else {
          "CHECKING" to MaterialTheme.colorScheme.secondary
        }
      is ApiHealthUiState.Result ->
        when {
          healthState.report.isHealthy && !healthState.report.hasExtractorTools ->
            "DEGRADED" to colors.warningTint
          healthState.report.isHealthy -> "ONLINE" to colors.successTint
          healthState.report.isTimedOut -> "TIMEOUT" to colors.warningTint
          else -> "OFFLINE" to colors.errorTint
        }
    }

  Surface(
    shape = RoundedCornerShape(20.dp),
    color = colors.glassCardBg,
    border = BorderStroke(1.dp, colors.glassCardBorder),
    modifier = modifier.fillMaxWidth().testTag("api_health_diagnostic_card"),
  ) {
    Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
      // Header row
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Row(
          modifier = Modifier.weight(1f),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Box(
            modifier =
              Modifier.size(42.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(colors.inputFieldBg)
                .border(1.2.dp, colors.logoBorderBrush, RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center,
          ) {
            Icon(
              imageVector =
                when {
                  report?.isHealthy == true -> Icons.Rounded.CloudDone
                  report?.isHealthy == false -> Icons.Rounded.CloudOff
                  else -> Icons.Rounded.MonitorHeart
                },
              contentDescription = null,
              tint = badgeColor,
              modifier = Modifier.size(22.dp),
            )
          }

          Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
              text = "Backend API Status",
              style = MaterialTheme.typography.titleMedium,
              color = colors.textPrimary,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
            Text(
              text = "GET ${targetUrl.ifBlank { UserSettings.DEFAULT_BACKEND_BASE_URL }}",
              style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
              color = colors.textSecondary,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }

        Spacer(modifier = Modifier.width(8.dp))

        Surface(
          shape = RoundedCornerShape(999.dp),
          color = badgeColor.copy(alpha = 0.14f),
          border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.45f)),
          modifier = Modifier.testTag("api_health_status_badge"),
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
          ) {
            Box(modifier = Modifier.size(7.dp).clip(CircleShape).background(badgeColor))
            Text(
              text = badgeText,
              style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
              color = badgeColor,
            )
          }
        }
      }

      // Loading & Cold-start State
      AnimatedVisibility(visible = healthState is ApiHealthUiState.Checking) {
        val checking = healthState as? ApiHealthUiState.Checking
        if (checking != null) {
          Surface(
            shape = RoundedCornerShape(14.dp),
            color =
              if (checking.isColdStartLikely) colors.warningTint.copy(alpha = 0.12f)
              else colors.inputFieldBg,
            border =
              BorderStroke(
                1.dp,
                if (checking.isColdStartLikely) colors.warningTint.copy(alpha = 0.4f)
                else colors.inputFieldBorder,
              ),
            modifier = Modifier.fillMaxWidth().testTag("api_health_loading_box"),
          ) {
            Column(
              modifier = Modifier.padding(14.dp),
              verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
              ) {
                Row(
                  modifier = Modifier.weight(1f),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                  CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.2.dp,
                    color =
                      if (checking.isColdStartLikely) colors.warningTint
                      else MaterialTheme.colorScheme.primary,
                  )
                  Text(
                    text = checking.statusNote,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textPrimary,
                  )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Surface(
                  shape = RoundedCornerShape(8.dp),
                  color = colors.pillBg,
                  border = BorderStroke(1.dp, colors.pillBorder),
                ) {
                  Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                  ) {
                    Icon(
                      imageVector = Icons.Rounded.Schedule,
                      contentDescription = null,
                      tint = colors.historyTint,
                      modifier = Modifier.size(12.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                      text = "${checking.elapsedSeconds}s",
                      style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                      color = colors.textPrimary,
                    )
                  }
                }
              }

              if (checking.isColdStartLikely) {
                val coldProgress = (checking.elapsedSeconds / 60f).coerceIn(0.08f, 0.96f)
                LinearProgressIndicator(
                  progress = { coldProgress },
                  modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(999.dp)),
                  color = colors.warningTint,
                  trackColor = colors.pillBg,
                )
                Text(
                  text =
                    "Render free-tier containers spin down after inactivity. Cold start wake-up and health verification run automatically.",
                  style = MaterialTheme.typography.labelSmall,
                  color = colors.textSecondary,
                )
              } else {
                LinearProgressIndicator(
                  modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(999.dp)),
                  color = MaterialTheme.colorScheme.primary,
                  trackColor = colors.pillBg,
                )
              }
            }
          }
        }
      }

      // Live Result Display
      if (report != null) {
        ApiHealthReportSection(report = report)
      }

      // Primary Check / Re-check Button
      Box(
        modifier =
          Modifier.fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (isChecking) colors.disabledActionBrush else colors.primaryActionBrush)
            .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(14.dp))
            .clickable(enabled = !isChecking) { onRunHealthCheck(targetUrl) }
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag("run_api_health_check_button"),
        contentAlignment = Alignment.Center,
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.Center,
        ) {
          if (isChecking) {
            CircularProgressIndicator(
              modifier = Modifier.size(18.dp),
              color = Color.White,
              strokeWidth = 2.dp,
            )
            Spacer(modifier = Modifier.width(8.dp))
            val sec = (healthState as? ApiHealthUiState.Checking)?.elapsedSeconds ?: 0
            Text(
              text = "Checking API (${sec}s)…",
              style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
              color = Color.White,
            )
          } else {
            Icon(
              imageVector = Icons.Rounded.Refresh,
              contentDescription = null,
              tint = Color.White,
              modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
              text =
                when {
                  report == null -> "Check Live API Status"
                  report.isTimedOut -> "Retry Cold Start Check"
                  else -> "Re-check API Health"
                },
              style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
              color = Color.White,
            )
          }
        }
      }
    }
  }
}

@Composable
private fun ApiHealthReportSection(report: ApiHealthReport) {
  val colors = LinkGrabTheme.colors
  val checkedTime =
    remember(report.checkedAtEpochMs) {
      SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(report.checkedAtEpochMs))
    }

  Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
    // 3 Metric Tiles: HTTP, Latency, Cold Start
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      MetricTile(
        label = "HTTP",
        value =
          when {
            report.httpStatusCode != null -> report.httpStatusCode.toString()
            report.isTimedOut -> "TIMEOUT"
            else -> "ERR"
          },
        accent =
          when {
            report.isHealthy -> colors.successTint
            report.isTimedOut -> colors.warningTint
            else -> colors.errorTint
          },
        modifier = Modifier.weight(1f),
      )
      MetricTile(
        label = "LATENCY",
        value = formatLatency(report.latencyMs),
        accent = MaterialTheme.colorScheme.secondary,
        modifier = Modifier.weight(1f),
      )
      MetricTile(
        label = "INSTANCE",
        value =
          when {
            report.isTimedOut -> "Timed Out"
            report.coldStartRetried && report.isHealthy -> "Recovered"
            report.latencyMs >= 4000L && report.isHealthy -> "Cold Wake"
            report.isHealthy -> "Warm"
            report.httpStatusCode != null -> "HTTP ${report.httpStatusCode}"
            else -> "Unreachable"
          },
        accent =
          when {
            report.isTimedOut || report.coldStartRetried || (report.isHealthy && report.latencyMs >= 4000L) ->
              colors.warningTint
            report.isHealthy -> colors.textPrimary
            else -> colors.errorTint
          },
        modifier = Modifier.weight(1f),
      )
    }

    if (report.ytDlpVersion != null || report.ffmpegAvailable != null) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        MetricTile(
          label = "YT-DLP",
          value = report.ytDlpVersion ?: "Unknown",
          accent =
            if (!report.ytDlpVersion.isNullOrBlank() && report.ytDlpVersion != "missing") {
              colors.successTint
            } else {
              colors.errorTint
            },
          modifier = Modifier.weight(1f),
        )
        MetricTile(
          label = "FFMPEG",
          value =
            when (report.ffmpegAvailable) {
              true -> "Installed"
              false -> "Missing"
              null -> "Unknown"
            },
          accent =
            when (report.ffmpegAvailable) {
              true -> colors.successTint
              false -> colors.errorTint
              null -> colors.textMuted
            },
          modifier = Modifier.weight(1f),
        )
        MetricTile(
          label = "JS RUNTIME",
          value = report.jsRuntime ?: "Node",
          accent = MaterialTheme.colorScheme.secondary,
          modifier = Modifier.weight(1f),
        )
      }

      if (!report.hasExtractorTools) {
        Surface(
          shape = RoundedCornerShape(14.dp),
          color = colors.warningTint.copy(alpha = 0.12f),
          border = BorderStroke(1.dp, colors.warningTint.copy(alpha = 0.45f)),
          modifier = Modifier.fillMaxWidth().testTag("api_health_missing_tools_warning"),
        ) {
          Text(
            text =
              "Server is reachable, but yt-dlp or FFmpeg is missing in this Render runtime. Push the updated package.json & scripts to auto-install them on Render Node, or deploy using Docker.",
            style = MaterialTheme.typography.bodySmall,
            color = colors.warningTint,
            modifier = Modifier.padding(12.dp),
          )
        }
      }
    }

    // Parsed live status & message banner
    if (!report.apiStatus.isNullOrBlank() || !report.apiMessage.isNullOrBlank()) {
      Surface(
        shape = RoundedCornerShape(14.dp),
        color =
          if (report.isHealthy) colors.successTint.copy(alpha = 0.10f)
          else colors.errorTint.copy(alpha = 0.10f),
        border =
          BorderStroke(
            1.dp,
            if (report.isHealthy) colors.successTint.copy(alpha = 0.35f)
            else colors.errorTint.copy(alpha = 0.35f),
          ),
        modifier = Modifier.fillMaxWidth().testTag("api_health_parsed_status"),
      ) {
        Row(
          modifier = Modifier.padding(12.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Icon(
            imageVector =
              if (report.isHealthy) Icons.Rounded.CheckCircle else Icons.Rounded.CloudOff,
            contentDescription = null,
            tint = if (report.isHealthy) colors.successTint else colors.errorTint,
            modifier = Modifier.size(20.dp),
          )
          Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (!report.apiStatus.isNullOrBlank()) {
              Text(
                text = "Status: ${report.apiStatus}",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                color = colors.textPrimary,
              )
            }
            if (!report.apiMessage.isNullOrBlank()) {
              Text(
                text = report.apiMessage,
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
              )
            }
          }
        }
      }
    }

    // Error details if failed
    if (!report.isHealthy && !report.errorMessage.isNullOrBlank()) {
      Surface(
        shape = RoundedCornerShape(14.dp),
        color = colors.errorTint.copy(alpha = 0.12f),
        border = BorderStroke(1.dp, colors.errorTint.copy(alpha = 0.4f)),
        modifier = Modifier.fillMaxWidth().testTag("api_health_error_box"),
      ) {
        Text(
          text = report.errorMessage,
          style = MaterialTheme.typography.bodySmall,
          color = colors.errorTint,
          modifier = Modifier.padding(12.dp),
        )
      }
    }

    // Raw Live JSON Response Box
    if (report.rawResponseBody.isNotBlank()) {
      Surface(
        shape = RoundedCornerShape(14.dp),
        color = colors.inputFieldBg,
        border = BorderStroke(1.dp, colors.inputFieldBorder),
        modifier = Modifier.fillMaxWidth().testTag("api_health_raw_response"),
      ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              text = "Live JSON Response",
              style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
              color = colors.textSecondary,
            )
            Text(
              text = "Checked at $checkedTime",
              style = MaterialTheme.typography.labelSmall,
              color = colors.textMuted,
            )
          }
          HorizontalDivider(color = colors.glassCardBorder)
          Text(
            text = report.rawResponseBody,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            color = colors.textPrimary,
          )
        }
      }
    }
  }
}

@Composable
private fun MetricTile(
  label: String,
  value: String,
  accent: Color,
  modifier: Modifier = Modifier,
) {
  val colors = LinkGrabTheme.colors
  Surface(
    shape = RoundedCornerShape(12.dp),
    color = colors.inputFieldBg,
    border = BorderStroke(1.dp, colors.inputFieldBorder),
    modifier = modifier,
  ) {
    Column(
      modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
      verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
      Text(
        text = label,
        style = MaterialTheme.typography.labelSmall,
        color = colors.textMuted,
      )
      Text(
        text = value,
        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
        color = accent,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    }
  }
}

private fun formatLatency(latencyMs: Long): String =
  if (latencyMs >= 1000L) String.format(Locale.US, "%.1f s", latencyMs / 1000.0)
  else "$latencyMs ms"
