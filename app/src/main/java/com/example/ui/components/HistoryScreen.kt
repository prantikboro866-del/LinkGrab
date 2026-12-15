package com.example.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.model.DownloadJob
import com.example.model.DownloadStatus
import com.example.model.UiState
import com.example.ui.theme.LinkGrabTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun HistoryScreen(
  downloadsState: UiState<List<DownloadJob>>,
  onBack: () -> Unit,
  onRedownload: (DownloadJob) -> Unit,
  onDeleteJob: (String) -> Unit,
  onOpenSavedFile: (String) -> Unit,
  onClearAll: () -> Unit,
  modifier: Modifier = Modifier,
) {
  BackHandler(onBack = onBack)
  val colors = LinkGrabTheme.colors

  Column(modifier = modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack, modifier = Modifier.size(48.dp).testTag("history_back_button")) {
          Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = "Back",
            tint = colors.textPrimary,
          )
        }
        Spacer(modifier = Modifier.width(4.dp))
        Text(
          text = "Download History",
          style = MaterialTheme.typography.headlineMedium,
          color = colors.textPrimary,
        )
      }

      if (downloadsState is UiState.Success && downloadsState.data.isNotEmpty()) {
        TextButton(onClick = onClearAll, modifier = Modifier.testTag("clear_history_button")) {
          Text("Clear all", color = colors.errorTint)
        }
      }
    }

    Spacer(modifier = Modifier.height(12.dp))

    when (downloadsState) {
      is UiState.Loading -> {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
          CircularProgressIndicator()
        }
      }
      is UiState.Error -> {
        Surface(
          shape = RoundedCornerShape(16.dp),
          color = colors.errorTint.copy(alpha = 0.12f),
          border = BorderStroke(1.dp, colors.errorTint.copy(alpha = 0.35f)),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Text(
            text = downloadsState.message,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.textPrimary,
            modifier = Modifier.padding(16.dp),
          )
        }
      }
      is UiState.Success -> {
        val items = downloadsState.data
        if (items.isEmpty()) {
          Surface(
            shape = RoundedCornerShape(22.dp),
            color = colors.glassCardBg,
            border = BorderStroke(1.dp, colors.glassCardBorder),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Column(
              modifier = Modifier.padding(32.dp),
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              Icon(
                imageVector = Icons.Rounded.History,
                contentDescription = null,
                tint = colors.historyTint,
                modifier = Modifier.size(40.dp),
              )
              Text(
                text = "No downloads yet",
                style = MaterialTheme.typography.titleMedium,
                color = colors.textPrimary,
              )
              Text(
                text = "Paste a supported media link on the home screen to start saving files.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
              )
            }
          }
        } else {
          LazyColumn(
            contentPadding = PaddingValues(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.testTag("history_list"),
          ) {
            items(items, key = { it.id }) { job ->
              HistoryJobCard(
                job = job,
                onRedownload = { onRedownload(job) },
                onDelete = { onDeleteJob(job.id) },
                onOpenFile = { uri -> onOpenSavedFile(uri) },
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun HistoryJobCard(
  job: DownloadJob,
  onRedownload: () -> Unit,
  onDelete: () -> Unit,
  onOpenFile: (String) -> Unit,
) {
  val colors = LinkGrabTheme.colors
  val status = job.statusEnum
  val statusColor =
    when (status) {
      DownloadStatus.READY -> colors.successTint
      DownloadStatus.FAILED -> colors.errorTint
      DownloadStatus.PROCESSING -> MaterialTheme.colorScheme.secondary
      DownloadStatus.QUEUED -> colors.warningTint
    }
  val dateStr =
    job.createdAt?.toDate()?.let { date ->
      SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(date)
    } ?: SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(Date())

  Surface(
    shape = RoundedCornerShape(18.dp),
    color = colors.glassCardBg,
    border = BorderStroke(1.dp, colors.glassCardBorder),
    modifier = Modifier.fillMaxWidth().testTag("history_item_${job.id}"),
  ) {
    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Surface(
          modifier = Modifier.size(width = 86.dp, height = 56.dp),
          shape = RoundedCornerShape(10.dp),
          color = colors.inputFieldBg,
          border = BorderStroke(1.dp, colors.glassCardBorder),
        ) {
          if (!job.thumbnail.isNullOrBlank()) {
            AsyncImage(
              model = job.thumbnail,
              contentDescription = job.title,
              contentScale = ContentScale.Crop,
              modifier = Modifier.fillMaxSize(),
            )
          } else {
            Box(contentAlignment = Alignment.Center) {
              Icon(
                imageVector =
                  if (job.formatEnum.isAudioOnly) Icons.Rounded.AudioFile else Icons.Rounded.Movie,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp),
              )
            }
          }
        }

        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
          Text(
            text = job.title,
            style = MaterialTheme.typography.titleMedium,
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            Surface(
              shape = RoundedCornerShape(6.dp),
              color = colors.pillBg,
              border = BorderStroke(1.dp, colors.pillBorder),
            ) {
              Text(
                text = "${job.format} • ${job.quality}",
                style = MaterialTheme.typography.labelSmall,
                color = colors.textPrimary,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
              )
            }
            Text(
              text = dateStr,
              style = MaterialTheme.typography.bodySmall,
              color = colors.textMuted,
            )
          }
        }

        Surface(
          shape = RoundedCornerShape(999.dp),
          color = statusColor.copy(alpha = 0.14f),
          border = BorderStroke(1.dp, statusColor.copy(alpha = 0.4f)),
        ) {
          Text(
            text = status.wireValue.replaceFirstChar { it.uppercase() },
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
            color = statusColor,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
          )
        }
      }

      if (!job.error.isNullOrBlank() && status == DownloadStatus.FAILED) {
        Text(
          text = job.error,
          style = MaterialTheme.typography.bodySmall,
          color = colors.errorTint,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        if (status == DownloadStatus.READY && !job.localUri.isNullOrBlank()) {
          TextButton(onClick = { onOpenFile(job.localUri) }) {
            Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(4.dp))
            Text("Open")
          }
        }
        TextButton(onClick = onRedownload) {
          Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
          Spacer(modifier = Modifier.width(4.dp))
          Text("Re-download")
        }
        IconButton(onClick = onDelete, modifier = Modifier.size(44.dp)) {
          Icon(
            imageVector = Icons.Rounded.DeleteOutline,
            contentDescription = "Delete download record",
            tint = colors.errorTint,
          )
        }
      }
    }
  }
}
