package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.model.DownloadJob
import com.example.model.DownloadStatus
import com.example.model.FirebaseSyncProgress
import com.example.model.SyncTaskStatus
import com.example.ui.theme.LinkGrabTheme

@Composable
fun DownloadProgressIndicatorCard(
  job: DownloadJob,
  onOpenSavedFile: (String) -> Unit,
  onRetry: ((DownloadJob) -> Unit)? = null,
  onDismiss: (() -> Unit)? = null,
  showJobHeaderTitle: Boolean = false,
  liveProgressOverride: Int? = null,
  modifier: Modifier = Modifier,
) {
  val colors = LinkGrabTheme.colors
  val status = job.statusEnum
  val effectivePct =
    maxOf(job.progress.toInt(), liveProgressOverride ?: 0).coerceIn(0, 100)

  val accentColor by
    animateColorAsState(
      targetValue =
        when (status) {
          DownloadStatus.READY -> colors.successTint
          DownloadStatus.FAILED -> colors.errorTint
          DownloadStatus.QUEUED -> colors.warningTint
          DownloadStatus.PROCESSING -> MaterialTheme.colorScheme.secondary
        },
      animationSpec = tween(250),
      label = "progress_accent",
    )

  val rawProgress =
    when (status) {
      DownloadStatus.READY -> 1f
      DownloadStatus.QUEUED -> (effectivePct / 100f).coerceAtLeast(0.06f)
      DownloadStatus.PROCESSING -> (effectivePct / 100f).coerceAtLeast(0.08f)
      DownloadStatus.FAILED -> (effectivePct / 100f)
    }

  val animatedProgress by
    animateFloatAsState(
      targetValue = rawProgress,
      animationSpec = tween(durationMillis = 360, easing = FastOutSlowInEasing),
      label = "animated_job_progress",
    )

  val pulseTransition = rememberInfiniteTransition(label = "live_sync_pulse")
  val pulseAlpha by
    pulseTransition.animateFloat(
      initialValue = 0.35f,
      targetValue = 1f,
      animationSpec = infiniteRepeatable(tween(750), RepeatMode.Reverse),
      label = "pulse_alpha",
    )

  val isActive = status == DownloadStatus.QUEUED || status == DownloadStatus.PROCESSING

  Surface(
    shape = RoundedCornerShape(16.dp),
    color = accentColor.copy(alpha = 0.11f),
    border = BorderStroke(1.dp, accentColor.copy(alpha = 0.38f)),
    modifier = modifier.fillMaxWidth().testTag("download_progress_banner"),
  ) {
    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
      // Top Status Row + Live % Badge + Optional Dismiss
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
              Modifier.size(34.dp)
                .clip(CircleShape)
                .background(accentColor.copy(alpha = 0.18f))
                .border(1.dp, accentColor.copy(alpha = 0.45f), CircleShape),
            contentAlignment = Alignment.Center,
          ) {
            when (status) {
              DownloadStatus.PROCESSING -> {
                CircularProgressIndicator(
                  modifier = Modifier.size(18.dp),
                  color = accentColor,
                  strokeWidth = 2.2.dp,
                )
              }
              DownloadStatus.QUEUED -> {
                Icon(
                  imageVector = Icons.Rounded.HourglassTop,
                  contentDescription = null,
                  tint = accentColor,
                  modifier = Modifier.size(18.dp).alpha(pulseAlpha),
                )
              }
              DownloadStatus.READY -> {
                Icon(
                  imageVector = Icons.Rounded.CheckCircle,
                  contentDescription = null,
                  tint = accentColor,
                  modifier = Modifier.size(18.dp),
                )
              }
              DownloadStatus.FAILED -> {
                Icon(
                  imageVector = Icons.Rounded.ErrorOutline,
                  contentDescription = null,
                  tint = accentColor,
                  modifier = Modifier.size(18.dp),
                )
              }
            }
          }

          Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (showJobHeaderTitle && job.title.isNotBlank()) {
              Text(
                text = job.title,
                style = MaterialTheme.typography.labelLarge,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
            }
            Text(
              text =
                when (status) {
                  DownloadStatus.QUEUED -> "Queued in Firestore…"
                  DownloadStatus.PROCESSING -> "Downloading & saving…"
                  DownloadStatus.READY -> "Ready — Saved to Downloads/LinkGrab"
                  DownloadStatus.FAILED -> "Download failed"
                },
              style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
              color = colors.textPrimary,
            )
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              Box(
                modifier =
                  Modifier.size(6.dp)
                    .clip(CircleShape)
                    .background(accentColor)
                    .alpha(if (isActive) pulseAlpha else 1f)
              )
              Text(
                text = "${job.format} • ${job.quality} • Live Firestore sync",
                style = MaterialTheme.typography.labelSmall,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
            }
          }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
          Surface(
            shape = RoundedCornerShape(999.dp),
            color = colors.pillBg,
            border = BorderStroke(1.dp, accentColor.copy(alpha = 0.4f)),
            modifier = Modifier.testTag("progress_percent_badge"),
          ) {
            Text(
              text =
                when (status) {
                  DownloadStatus.READY -> "100%"
                  DownloadStatus.FAILED -> "ERR"
                  else -> "$effectivePct%"
                },
              style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
              color = accentColor,
              modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
            )
          }

          if (onDismiss != null && !isActive) {
            IconButton(
              onClick = onDismiss,
              modifier = Modifier.size(48.dp).testTag("dismiss_progress_button"),
            ) {
              Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "Dismiss download status",
                tint = colors.textSecondary,
                modifier = Modifier.size(18.dp),
              )
            }
          }
        }
      }

      // 3-Stage Pipeline Stepper: Queued -> Processing -> Ready / Failed
      PipelineStageStepper(status = status, accentColor = accentColor)

      // Visual Linear Progress Indicator + Percentage Readout
      if (status != DownloadStatus.FAILED) {
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              text =
                when {
                  status == DownloadStatus.READY -> "Transfer complete"
                  status == DownloadStatus.QUEUED -> "Waiting to start…"
                  effectivePct in 15..34 -> "Preparing media stream…"
                  else -> "Saving to Downloads/LinkGrab…"
                },
              style = MaterialTheme.typography.labelSmall,
              color = colors.textSecondary,
            )
            Text(
              text = if (status == DownloadStatus.READY) "100%" else "$effectivePct%",
              style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
              color = accentColor,
            )
          }
          LinearProgressIndicator(
            progress = { animatedProgress.coerceIn(0.02f, 1f) },
            modifier =
              Modifier.fillMaxWidth()
                .height(8.dp)
                .clip(RoundedCornerShape(999.dp))
                .testTag("download_linear_progress"),
            color = accentColor,
            trackColor = colors.pillBg,
            strokeCap = StrokeCap.Round,
          )
        }
      }

      // Error Message Box when Failed
      AnimatedVisibility(visible = status == DownloadStatus.FAILED && !job.error.isNullOrBlank()) {
        Surface(
          shape = RoundedCornerShape(10.dp),
          color = colors.errorTint.copy(alpha = 0.12f),
          border = BorderStroke(1.dp, colors.errorTint.copy(alpha = 0.35f)),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Text(
            text = job.error.orEmpty(),
            style = MaterialTheme.typography.bodySmall,
            color = colors.textPrimary,
            modifier = Modifier.padding(10.dp),
          )
        }
      }

      // Footer Actions: Save/Open File or Retry
      if ((status == DownloadStatus.READY && !job.localUri.isNullOrBlank()) ||
        (status == DownloadStatus.FAILED && onRetry != null)
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(10.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          if (status == DownloadStatus.READY && !job.localUri.isNullOrBlank()) {
            Surface(
              onClick = { onOpenSavedFile(job.localUri) },
              shape = RoundedCornerShape(12.dp),
              color = colors.successTint.copy(alpha = 0.18f),
              border = BorderStroke(1.dp, colors.successTint.copy(alpha = 0.45f)),
              modifier = Modifier.heightIn(min = 48.dp).testTag("save_open_file_button"),
            ) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
              ) {
                Icon(
                  imageVector = Icons.Rounded.FolderOpen,
                  contentDescription = null,
                  tint = colors.successTint,
                  modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                  text = "Save / Open File",
                  style = MaterialTheme.typography.labelLarge,
                  color = colors.textPrimary,
                )
              }
            }
          }

          if (status == DownloadStatus.FAILED && onRetry != null) {
            Surface(
              onClick = { onRetry(job) },
              shape = RoundedCornerShape(12.dp),
              color = colors.pillBg,
              border = BorderStroke(1.dp, colors.pillBorder),
              modifier = Modifier.heightIn(min = 48.dp).testTag("retry_download_button"),
            ) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
              ) {
                Icon(
                  imageVector = Icons.Rounded.Refresh,
                  contentDescription = null,
                  tint = colors.historyTint,
                  modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                  text = "Retry Download",
                  style = MaterialTheme.typography.labelLarge,
                  color = colors.textPrimary,
                )
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun PipelineStageStepper(
  status: DownloadStatus,
  accentColor: Color,
) {
  val colors = LinkGrabTheme.colors
  val queuedReached = true
  val processingReached =
    status == DownloadStatus.PROCESSING || status == DownloadStatus.READY || status == DownloadStatus.FAILED
  val terminalReached = status == DownloadStatus.READY || status == DownloadStatus.FAILED
  val terminalLabel = if (status == DownloadStatus.FAILED) "Failed" else "Ready"

  Row(
    modifier = Modifier.fillMaxWidth().testTag("progress_stage_stepper"),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    StagePill(
      label = "Queued",
      reached = queuedReached,
      active = status == DownloadStatus.QUEUED,
      color = if (status == DownloadStatus.QUEUED) accentColor else colors.historyTint,
    )
    StageConnector(active = processingReached, color = accentColor, modifier = Modifier.weight(1f))
    StagePill(
      label = "Processing",
      reached = processingReached,
      active = status == DownloadStatus.PROCESSING,
      color = if (status == DownloadStatus.FAILED) colors.textMuted else accentColor,
    )
    StageConnector(active = terminalReached, color = accentColor, modifier = Modifier.weight(1f))
    StagePill(
      label = terminalLabel,
      reached = terminalReached,
      active = terminalReached,
      color = accentColor,
    )
  }
}

@Composable
private fun StagePill(
  label: String,
  reached: Boolean,
  active: Boolean,
  color: Color,
) {
  val colors = LinkGrabTheme.colors
  Surface(
    shape = RoundedCornerShape(999.dp),
    color =
      when {
        active -> color.copy(alpha = 0.22f)
        reached -> color.copy(alpha = 0.12f)
        else -> colors.inputFieldBg
      },
    border =
      BorderStroke(
        1.dp,
        if (reached) color.copy(alpha = if (active) 0.7f else 0.35f) else colors.inputFieldBorder,
      ),
  ) {
    Text(
      text = label,
      style =
        MaterialTheme.typography.labelSmall.copy(
          fontWeight = if (active) FontWeight.Bold else FontWeight.Medium
        ),
      color = if (reached) colors.textPrimary else colors.textMuted,
      modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
      maxLines = 1,
    )
  }
}

@Composable
private fun StageConnector(
  active: Boolean,
  color: Color,
  modifier: Modifier = Modifier,
) {
  val colors = LinkGrabTheme.colors
  Box(
    modifier =
      modifier
        .padding(horizontal = 4.dp)
        .height(2.dp)
        .clip(RoundedCornerShape(999.dp))
        .background(if (active) color.copy(alpha = 0.65f) else colors.pillBorder)
  )
}

@Composable
fun CompactJobProgressStrip(
  job: DownloadJob,
  liveProgressOverride: Int? = null,
  modifier: Modifier = Modifier,
) {
  val colors = LinkGrabTheme.colors
  val status = job.statusEnum
  val effectivePct = maxOf(job.progress.toInt(), liveProgressOverride ?: 0).coerceIn(0, 100)
  val accentColor =
    if (status == DownloadStatus.QUEUED) colors.warningTint else MaterialTheme.colorScheme.secondary
  val animatedProgress by
    animateFloatAsState(
      targetValue = (effectivePct / 100f).coerceAtLeast(0.06f),
      animationSpec = tween(260, easing = FastOutSlowInEasing),
      label = "compact_job_progress",
    )

  Column(
    modifier = modifier.fillMaxWidth().testTag("compact_job_progress_${job.id}"),
    verticalArrangement = Arrangement.spacedBy(5.dp),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Icon(
          imageVector = Icons.Rounded.CloudSync,
          contentDescription = null,
          tint = accentColor,
          modifier = Modifier.size(14.dp),
        )
        Text(
          text =
            if (status == DownloadStatus.QUEUED) "Queued in Firestore…"
            else "Downloading & syncing…",
          style = MaterialTheme.typography.labelSmall,
          color = colors.textSecondary,
        )
      }
      Text(
        text = "$effectivePct%",
        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
        color = accentColor,
        modifier = Modifier.testTag("compact_job_percent"),
      )
    }
    LinearProgressIndicator(
      progress = { animatedProgress.coerceIn(0.04f, 1f) },
      modifier =
        Modifier.fillMaxWidth()
          .height(6.dp)
          .clip(RoundedCornerShape(999.dp))
          .testTag("compact_job_linear_progress"),
      color = accentColor,
      trackColor = colors.pillBg,
      strokeCap = StrokeCap.Round,
    )
  }
}

@Composable
fun FirebaseSyncProgressCard(
  sync: FirebaseSyncProgress,
  onDismiss: (() -> Unit)? = null,
  modifier: Modifier = Modifier,
) {
  val colors = LinkGrabTheme.colors
  AnimatedVisibility(visible = sync.status != SyncTaskStatus.IDLE) {
    val accentColor by
      animateColorAsState(
        targetValue =
          when (sync.status) {
            SyncTaskStatus.SYNCING -> MaterialTheme.colorScheme.secondary
            SyncTaskStatus.COMPLETED -> colors.successTint
            SyncTaskStatus.FAILED -> colors.errorTint
            SyncTaskStatus.IDLE -> colors.textMuted
          },
        animationSpec = tween(220),
        label = "firebase_sync_accent",
      )
    val clampedPct = sync.progress.coerceIn(0, 100)
    val animatedProgress by
      animateFloatAsState(
        targetValue =
          if (sync.status == SyncTaskStatus.COMPLETED) 1f
          else (clampedPct / 100f).coerceAtLeast(0.06f),
        animationSpec = tween(durationMillis = 280, easing = FastOutSlowInEasing),
        label = "firebase_sync_progress",
      )

    Surface(
      shape = RoundedCornerShape(16.dp),
      color = colors.glassCardBg,
      border = BorderStroke(1.dp, accentColor.copy(alpha = 0.42f)),
      modifier = modifier.fillMaxWidth().testTag("firebase_sync_card"),
    ) {
      Column(
        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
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
            Box(
              modifier =
                Modifier.size(30.dp)
                  .clip(CircleShape)
                  .background(accentColor.copy(alpha = 0.16f)),
              contentAlignment = Alignment.Center,
            ) {
              when (sync.status) {
                SyncTaskStatus.SYNCING ->
                  Icon(
                    imageVector = Icons.Rounded.CloudSync,
                    contentDescription = "Firebase syncing",
                    tint = accentColor,
                    modifier = Modifier.size(16.dp),
                  )
                SyncTaskStatus.COMPLETED ->
                  Icon(
                    imageVector = Icons.Rounded.CloudDone,
                    contentDescription = "Firebase sync completed",
                    tint = accentColor,
                    modifier = Modifier.size(16.dp),
                  )
                SyncTaskStatus.FAILED ->
                  Icon(
                    imageVector = Icons.Rounded.ErrorOutline,
                    contentDescription = "Firebase sync failed",
                    tint = accentColor,
                    modifier = Modifier.size(16.dp),
                  )
                SyncTaskStatus.IDLE -> Unit
              }
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
              Text(
                text = sync.label.ifBlank { "Syncing with Cloud Firestore" },
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
              if (sync.detail.isNotBlank()) {
                Text(
                  text = sync.detail,
                  style = MaterialTheme.typography.labelSmall,
                  color = colors.textSecondary,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
              }
            }
          }

          Spacer(modifier = Modifier.width(8.dp))

          Row(verticalAlignment = Alignment.CenterVertically) {
            Surface(
              shape = RoundedCornerShape(999.dp),
              color = accentColor.copy(alpha = 0.14f),
              border = BorderStroke(1.dp, accentColor.copy(alpha = 0.4f)),
              modifier = Modifier.testTag("firebase_sync_percent"),
            ) {
              Text(
                text = if (sync.status == SyncTaskStatus.COMPLETED) "100%" else "$clampedPct%",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                color = accentColor,
                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
              )
            }
            if (sync.status == SyncTaskStatus.FAILED && onDismiss != null) {
              IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(48.dp).testTag("dismiss_firebase_sync_button"),
              ) {
                Icon(
                  imageVector = Icons.Rounded.Close,
                  contentDescription = "Dismiss sync status",
                  tint = colors.textSecondary,
                  modifier = Modifier.size(16.dp),
                )
              }
            }
          }
        }

        LinearProgressIndicator(
          progress = { animatedProgress.coerceIn(0.02f, 1f) },
          modifier =
            Modifier.fillMaxWidth()
              .height(6.dp)
              .clip(RoundedCornerShape(999.dp))
              .testTag("firebase_sync_linear_progress"),
          color = accentColor,
          trackColor = colors.pillBg,
          strokeCap = StrokeCap.Round,
        )
      }
    }
  }
}
