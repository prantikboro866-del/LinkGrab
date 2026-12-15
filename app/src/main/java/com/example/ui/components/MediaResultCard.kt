package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.model.DownloadJob
import com.example.model.DownloadStatus
import com.example.model.FetchedMediaInfo
import com.example.model.MediaFormat
import com.example.model.MediaQuality
import com.example.ui.theme.LinkGrabTheme

@Composable
fun MediaResultSkeleton(modifier: Modifier = Modifier) {
  val colors = LinkGrabTheme.colors
  val transition = rememberInfiniteTransition(label = "skeleton")
  val alpha by
    transition.animateFloat(
      initialValue = 0.28f,
      targetValue = 0.65f,
      animationSpec = infiniteRepeatable(tween(800), RepeatMode.Reverse),
      label = "alpha",
    )

  Surface(
    modifier = modifier.fillMaxWidth(),
    shape = RoundedCornerShape(22.dp),
    color = colors.glassCardBg,
    border = BorderStroke(1.dp, colors.glassCardBorder),
  ) {
    Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
      Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(
          modifier =
            Modifier.size(width = 120.dp, height = 74.dp)
              .clip(RoundedCornerShape(12.dp))
              .background(colors.pillBg.copy(alpha = alpha))
        )
        Column(
          modifier = Modifier.weight(1f),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Box(
            modifier =
              Modifier.fillMaxWidth(0.9f)
                .height(18.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(colors.pillBg.copy(alpha = alpha))
          )
          Box(
            modifier =
              Modifier.fillMaxWidth(0.55f)
                .height(14.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(colors.pillBg.copy(alpha = alpha))
          )
          Box(
            modifier =
              Modifier.fillMaxWidth(0.35f)
                .height(14.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(colors.pillBg.copy(alpha = alpha))
          )
        }
      }
      Box(
        modifier =
          Modifier.fillMaxWidth()
            .height(48.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(colors.pillBg.copy(alpha = alpha))
      )
    }
  }
}

@Composable
fun MediaResultCard(
  media: FetchedMediaInfo,
  selectedFormat: MediaFormat,
  selectedQuality: MediaQuality,
  activeJob: DownloadJob?,
  hasCustomBackend: Boolean,
  onSelectFormat: (MediaFormat) -> Unit,
  onSelectQuality: (MediaQuality) -> Unit,
  onTogglePlaylistItem: (String) -> Unit,
  onSelectAllPlaylist: (Boolean) -> Unit,
  onStartDownload: () -> Unit,
  onOpenSavedFile: (String) -> Unit,
  onOpenSettings: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val colors = LinkGrabTheme.colors

  Surface(
    modifier = modifier.fillMaxWidth().testTag("media_result_card"),
    shape = RoundedCornerShape(22.dp),
    color = colors.glassCardBg,
    border = BorderStroke(1.dp, colors.glassCardBorder),
  ) {
    Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
      // Header: Thumbnail + Metadata
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Surface(
          modifier = Modifier.size(width = 116.dp, height = 74.dp),
          shape = RoundedCornerShape(14.dp),
          color = colors.inputFieldBg,
          border = BorderStroke(1.dp, colors.glassCardBorder),
        ) {
          if (!media.thumbnailUrl.isNullOrBlank()) {
            AsyncImage(
              model = media.thumbnailUrl,
              contentDescription = media.title,
              contentScale = ContentScale.Crop,
              modifier = Modifier.fillMaxWidth(),
            )
          } else {
            Box(contentAlignment = Alignment.Center) {
              Icon(
                imageVector =
                  if (selectedFormat.isAudioOnly) Icons.Rounded.AudioFile else Icons.Rounded.Movie,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(30.dp),
              )
            }
          }
        }

        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Text(
            text = media.title,
            style = MaterialTheme.typography.titleMedium,
            color = colors.textPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
          )
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
              Icon(
                imageVector = Icons.Rounded.Person,
                contentDescription = null,
                tint = colors.textMuted,
                modifier = Modifier.size(14.dp),
              )
              Spacer(modifier = Modifier.width(4.dp))
              Text(
                text = media.uploader,
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
            }
          }
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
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
                  modifier = Modifier.size(13.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                  text = media.durationText,
                  style = MaterialTheme.typography.labelSmall,
                  color = colors.textPrimary,
                )
              }
            }
            Surface(
              shape = RoundedCornerShape(8.dp),
              color = colors.pillBg,
              border = BorderStroke(1.dp, colors.pillBorder),
            ) {
              Text(
                text = media.sourceHost,
                style = MaterialTheme.typography.labelSmall,
                color = colors.textSecondary,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
            }
          }
        }
      }

      // Notice if platform link needs Cloud Run yt-dlp backend
      AnimatedVisibility(visible = media.requiresCloudBackend && !hasCustomBackend) {
        Surface(
          shape = RoundedCornerShape(14.dp),
          color = colors.warningTint.copy(alpha = 0.12f),
          border = BorderStroke(1.dp, colors.warningTint.copy(alpha = 0.35f)),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Text(
              text =
                "Metadata loaded! To transcode & download platform streams, set your yt-dlp Cloud Run endpoint in Settings (direct MP4/MP3/M4A links download natively).",
              style = MaterialTheme.typography.bodySmall,
              color = colors.textPrimary,
              modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onOpenSettings) {
              Text("Settings")
            }
          }
        }
      }

      // Playlist section if playlist items exist
      if (media.playlistItems.isNotEmpty()) {
        HorizontalDivider(color = colors.glassCardBorder)
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
              imageVector = Icons.AutoMirrored.Rounded.PlaylistPlay,
              contentDescription = null,
              tint = colors.historyTint,
              modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            val selectedCount = media.playlistItems.count { it.selected }
            Text(
              text = "Playlist ($selectedCount/${media.playlistItems.size} selected)",
              style = MaterialTheme.typography.titleMedium,
              color = colors.textPrimary,
            )
          }
          Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { onSelectAllPlaylist(true) }) { Text("Select all") }
            TextButton(onClick = { onSelectAllPlaylist(false) }) { Text("None") }
          }
        }

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
          media.playlistItems.forEach { entry ->
            Surface(
              onClick = { onTogglePlaylistItem(entry.id) },
              shape = RoundedCornerShape(12.dp),
              color = colors.inputFieldBg,
              border = BorderStroke(1.dp, colors.inputFieldBorder),
            ) {
              Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Checkbox(
                  checked = entry.selected,
                  onCheckedChange = { onTogglePlaylistItem(entry.id) },
                )
                Text(
                  text = entry.title,
                  style = MaterialTheme.typography.bodyMedium,
                  color = colors.textPrimary,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                  modifier = Modifier.weight(1f),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                  text = entry.durationText,
                  style = MaterialTheme.typography.labelSmall,
                  color = colors.textMuted,
                )
              }
            }
          }
        }
      }

      HorizontalDivider(color = colors.glassCardBorder)

      // FormatPicker
      FormatPicker(
        availableFormats = media.availableFormats,
        selectedFormat = selectedFormat,
        selectedQuality = selectedQuality,
        onSelectFormat = onSelectFormat,
        onSelectQuality = onSelectQuality,
      )

      // Active Firestore Job Real-Time Progress
      if (activeJob != null) {
        DownloadProgressBanner(
          job = activeJob,
          onOpenSavedFile = onOpenSavedFile,
        )
      }

      // Start Download CTA
      val isBusy =
        activeJob != null &&
          (activeJob.statusEnum == DownloadStatus.QUEUED ||
            activeJob.statusEnum == DownloadStatus.PROCESSING)
      val needsBackendSetup = media.requiresCloudBackend && !hasCustomBackend

      Box(
        modifier =
          Modifier.fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(if (isBusy) colors.disabledActionBrush else colors.primaryActionBrush)
            .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(16.dp))
            .clickable(enabled = !isBusy) {
              if (needsBackendSetup) onOpenSettings() else onStartDownload()
            }
            .padding(vertical = 14.dp, horizontal = 20.dp)
            .testTag("start_download_button"),
        contentAlignment = Alignment.Center,
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.Center,
        ) {
          if (isBusy) {
            CircularProgressIndicator(
              modifier = Modifier.size(18.dp),
              color = Color.White,
              strokeWidth = 2.dp,
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
              text = "Processing (${activeJob.progress}%)…",
              style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
              color = Color.White,
            )
          } else if (needsBackendSetup) {
            Icon(
              imageVector = Icons.Rounded.Settings,
              contentDescription = null,
              tint = Color.White,
              modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
              text = "Set yt-dlp Backend in Settings",
              style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
              color = Color.White,
            )
          } else {
            Icon(
              imageVector = Icons.Rounded.Download,
              contentDescription = null,
              tint = Color.White,
              modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
              text = "Download ${selectedFormat.name} • ${selectedQuality.label}",
              style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
              color = Color.White,
            )
          }
        }
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FormatPicker(
  availableFormats: List<com.example.model.FormatChoice>,
  selectedFormat: MediaFormat,
  selectedQuality: MediaQuality,
  onSelectFormat: (MediaFormat) -> Unit,
  onSelectQuality: (MediaQuality) -> Unit,
) {
  val colors = LinkGrabTheme.colors
  val distinctFormats = availableFormats.map { it.format }.distinct()
  val qualitiesForSelected =
    availableFormats.filter { it.format == selectedFormat }.map { it.quality }.distinct()

  Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
    Text(
      text = "Choose Format",
      style = MaterialTheme.typography.labelLarge,
      color = colors.textSecondary,
    )
    FlowRow(
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      distinctFormats.forEach { fmt ->
        val isSelected = fmt == selectedFormat
        Surface(
          onClick = { onSelectFormat(fmt) },
          shape = RoundedCornerShape(12.dp),
          color = if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.20f) else colors.inputFieldBg,
          border =
            BorderStroke(
              1.dp,
              if (isSelected) MaterialTheme.colorScheme.primary else colors.inputFieldBorder,
            ),
          modifier = Modifier.testTag("format_chip_${fmt.name.lowercase()}"),
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
          ) {
            Icon(
              imageVector = if (fmt.isAudioOnly) Icons.Rounded.AudioFile else Icons.Rounded.Movie,
              contentDescription = null,
              tint = if (isSelected) MaterialTheme.colorScheme.primary else colors.textSecondary,
              modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
              text = fmt.label,
              style = MaterialTheme.typography.labelLarge,
              color = colors.textPrimary,
            )
          }
        }
      }
    }

    if (qualitiesForSelected.isNotEmpty()) {
      Text(
        text = "Quality",
        style = MaterialTheme.typography.labelLarge,
        color = colors.textSecondary,
      )
      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        qualitiesForSelected.forEach { q ->
          val isSelected = q == selectedQuality
          val sizeText =
            availableFormats
              .firstOrNull { it.format == selectedFormat && it.quality == q }
              ?.sizeLabel
          Surface(
            onClick = { onSelectQuality(q) },
            shape = RoundedCornerShape(10.dp),
            color = if (isSelected) colors.pillBg else colors.inputFieldBg,
            border =
              BorderStroke(
                1.dp,
                if (isSelected) MaterialTheme.colorScheme.secondary else colors.inputFieldBorder,
              ),
            modifier = Modifier.testTag("quality_chip_${q.label}"),
          ) {
            Text(
              text = if (sizeText != null) "${q.label} ($sizeText)" else q.label,
              style = MaterialTheme.typography.labelMedium,
              color = if (isSelected) MaterialTheme.colorScheme.secondary else colors.textPrimary,
              modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            )
          }
        }
      }
    }
  }
}

@Composable
private fun DownloadProgressBanner(
  job: DownloadJob,
  onOpenSavedFile: (String) -> Unit,
) {
  val colors = LinkGrabTheme.colors
  val status = job.statusEnum
  val accentColor =
    when (status) {
      DownloadStatus.READY -> colors.successTint
      DownloadStatus.FAILED -> colors.errorTint
      else -> MaterialTheme.colorScheme.secondary
    }

  Surface(
    shape = RoundedCornerShape(14.dp),
    color = accentColor.copy(alpha = 0.12f),
    border = BorderStroke(1.dp, accentColor.copy(alpha = 0.38f)),
    modifier = Modifier.fillMaxWidth().testTag("download_progress_banner"),
  ) {
    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Icon(
            imageVector =
              when (status) {
                DownloadStatus.READY -> Icons.Rounded.CheckCircle
                DownloadStatus.FAILED -> Icons.Rounded.ErrorOutline
                else -> Icons.Rounded.Download
              },
            contentDescription = null,
            tint = accentColor,
            modifier = Modifier.size(18.dp),
          )
          Text(
            text =
              when (status) {
                DownloadStatus.QUEUED -> "Queued in Firestore…"
                DownloadStatus.PROCESSING -> "Downloading & saving (${job.progress}%)…"
                DownloadStatus.READY -> "Ready — Saved to Downloads/LinkGrab"
                DownloadStatus.FAILED -> job.error ?: "Download failed"
              },
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
            color = colors.textPrimary,
          )
        }
      }

      if (status == DownloadStatus.QUEUED || status == DownloadStatus.PROCESSING) {
        LinearProgressIndicator(
          progress = { (job.progress.coerceIn(0L, 100L) / 100f) },
          modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(999.dp)),
          color = accentColor,
          trackColor = colors.pillBg,
        )
      }

      if (status == DownloadStatus.READY && !job.localUri.isNullOrBlank()) {
        Surface(
          onClick = { onOpenSavedFile(job.localUri) },
          shape = RoundedCornerShape(10.dp),
          color = colors.successTint.copy(alpha = 0.18f),
          border = BorderStroke(1.dp, colors.successTint.copy(alpha = 0.4f)),
          modifier = Modifier.testTag("save_open_file_button"),
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
          ) {
            Icon(
              imageVector = Icons.Rounded.FolderOpen,
              contentDescription = null,
              tint = colors.successTint,
              modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
              text = "Save / Open File",
              style = MaterialTheme.typography.labelLarge,
              color = colors.textPrimary,
            )
          }
        }
      }
    }
  }
}
