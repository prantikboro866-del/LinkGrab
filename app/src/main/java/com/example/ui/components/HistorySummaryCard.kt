package com.example.ui.components

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.model.DownloadJob
import com.example.model.DownloadStatus
import com.example.model.MediaFormat
import com.example.ui.theme.BrandBlue
import com.example.ui.theme.BrandCyan
import com.example.ui.theme.BrandPink
import com.example.ui.theme.LinkGrabTheme
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class FormatStorageStat(
  val format: MediaFormat,
  val count: Int = 0,
  val bytes: Long = 0L,
)

data class HistoryStorageSummary(
  val totalBytes: Long = 0L,
  val totalCompletedCount: Int = 0,
  val onDeviceCount: Int = 0,
  val formatStats: List<FormatStorageStat> =
    MediaFormat.entries.map { FormatStorageStat(format = it) },
)

suspend fun computeCompletedStorageSummary(
  context: Context,
  jobs: List<DownloadJob>,
): HistoryStorageSummary =
  withContext(Dispatchers.IO) {
    val completed = jobs.filter { it.statusEnum == DownloadStatus.READY }
    val counts = mutableMapOf<MediaFormat, Int>()
    val bytesByFormat = mutableMapOf<MediaFormat, Long>()
    var onDevice = 0

    for (job in completed) {
      val fmt = job.formatEnum
      counts[fmt] = (counts[fmt] ?: 0) + 1
      val fileBytes = resolveLocalUriByteSize(context, job.localUri)
      if (fileBytes != null) {
        onDevice++
        bytesByFormat[fmt] = (bytesByFormat[fmt] ?: 0L) + fileBytes
      }
    }

    val stats =
      MediaFormat.entries.map { fmt ->
        FormatStorageStat(
          format = fmt,
          count = counts[fmt] ?: 0,
          bytes = bytesByFormat[fmt] ?: 0L,
        )
      }

    HistoryStorageSummary(
      totalBytes = stats.sumOf { it.bytes },
      totalCompletedCount = completed.size,
      onDeviceCount = onDevice,
      formatStats = stats,
    )
  }

private fun resolveLocalUriByteSize(context: Context, localUri: String?): Long? {
  if (localUri.isNullOrBlank()) return null
  return runCatching {
    val uri = Uri.parse(localUri)
    when (uri.scheme?.lowercase(Locale.US)) {
      "content" -> {
        var resolved: Long? = null
        context.contentResolver
          .query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
          ?.use { cursor ->
            if (cursor.moveToFirst()) {
              val idx = cursor.getColumnIndex(OpenableColumns.SIZE)
              if (idx >= 0 && !cursor.isNull(idx)) {
                val sz = cursor.getLong(idx)
                if (sz > 0L) resolved = sz
              }
            }
          }
        if (resolved == null) {
          context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
            val len = afd.length
            if (len > 0L) resolved = len
          }
        }
        resolved
      }
      "file" -> {
        uri.path?.let { File(it) }?.takeIf { it.exists() }?.length()?.takeIf { it >= 0L }
      }
      else -> null
    }
  }.getOrNull()
}

fun formatStorageBytes(bytes: Long): String {
  if (bytes <= 0L) return "0 B"
  val kb = bytes / 1024.0
  val mb = kb / 1024.0
  val gb = mb / 1024.0
  return when {
    gb >= 1.0 -> String.format(Locale.US, "%.2f GB", gb)
    mb >= 1.0 -> String.format(Locale.US, "%.1f MB", mb)
    kb >= 1.0 -> String.format(Locale.US, "%.0f KB", kb)
    else -> "$bytes B"
  }
}

private fun colorForFormat(format: MediaFormat): Color =
  when (format) {
    MediaFormat.MP4 -> BrandBlue
    MediaFormat.MP3 -> BrandPink
    MediaFormat.M4A -> BrandCyan
  }

@Composable
fun HistoryStorageSummaryCard(
  summary: HistoryStorageSummary,
  modifier: Modifier = Modifier,
) {
  val colors = LinkGrabTheme.colors

  Surface(
    shape = RoundedCornerShape(20.dp),
    color = colors.glassCardBg,
    border = BorderStroke(1.dp, colors.glassCardBorder),
    modifier = modifier.fillMaxWidth().testTag("history_storage_summary_card"),
  ) {
    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
      // Header: Storage icon + label + Total Storage Consumed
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
              Modifier.size(40.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(colors.inputFieldBg)
                .border(1.2.dp, colors.logoBorderBrush, RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center,
          ) {
            Icon(
              imageVector = Icons.Rounded.Storage,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.primary,
              modifier = Modifier.size(20.dp),
            )
          }
          Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
              text = "Completed Storage",
              style = MaterialTheme.typography.titleMedium,
              color = colors.textPrimary,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
            val completedLabel =
              if (summary.totalCompletedCount == 1) "1 completed download"
              else "${summary.totalCompletedCount} completed downloads"
            val subtitle =
              if (summary.totalCompletedCount > 0 && summary.onDeviceCount < summary.totalCompletedCount) {
                "$completedLabel (${summary.onDeviceCount} on device)"
              } else {
                completedLabel
              }
            Text(
              text = subtitle,
              style = MaterialTheme.typography.bodySmall,
              color = colors.textSecondary,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }

        Spacer(modifier = Modifier.width(8.dp))

        Text(
          text = formatStorageBytes(summary.totalBytes),
          style =
            MaterialTheme.typography.headlineMedium.copy(
              brush = colors.heroTextBrush,
              fontWeight = FontWeight.ExtraBold,
            ),
          modifier = Modifier.testTag("history_total_storage_text"),
        )
      }

      // Proportional Segmented Storage Bar by Format
      val useByteProportions = summary.totalBytes > 0L
      val totalDenominator =
        if (useByteProportions) summary.totalBytes.toFloat()
        else summary.totalCompletedCount.toFloat()

      Box(
        modifier =
          Modifier.fillMaxWidth()
            .height(10.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(colors.pillBg)
            .border(0.5.dp, colors.pillBorder, RoundedCornerShape(999.dp))
            .testTag("history_storage_breakdown_bar"),
      ) {
        if (totalDenominator > 0f) {
          Row(
            modifier = Modifier.fillMaxWidth().fillMaxHeight(),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
          ) {
            summary.formatStats.forEach { stat ->
              val rawShare =
                if (useByteProportions) stat.bytes / totalDenominator
                else stat.count / totalDenominator
              val animatedShare by
                animateFloatAsState(
                  targetValue = rawShare.coerceIn(0f, 1f),
                  animationSpec = tween(durationMillis = 360, easing = FastOutSlowInEasing),
                  label = "format_share_${stat.format.name}",
                )
              if (animatedShare > 0.005f) {
                Box(
                  modifier =
                    Modifier.weight(animatedShare)
                      .fillMaxHeight()
                      .clip(RoundedCornerShape(999.dp))
                      .background(colorForFormat(stat.format))
                )
              }
            }
          }
        }
      }

      // Format Breakdown Tiles (MP4, MP3, M4A)
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        summary.formatStats.forEach { stat ->
          val accent = colorForFormat(stat.format)
          val sharePct =
            if (totalDenominator > 0f) {
              val value = if (useByteProportions) stat.bytes.toFloat() else stat.count.toFloat()
              ((value / totalDenominator) * 100f).toInt()
            } else {
              0
            }

          Surface(
            shape = RoundedCornerShape(12.dp),
            color = colors.inputFieldBg,
            border = BorderStroke(1.dp, colors.inputFieldBorder),
            modifier =
              Modifier.weight(1f).testTag("history_format_stat_${stat.format.name.lowercase()}"),
          ) {
            Column(
              modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
              verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
              ) {
                Row(
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                  Box(
                    modifier = Modifier.size(8.dp).clip(CircleShape).background(accent)
                  )
                  Text(
                    text = stat.format.name,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                    color = colors.textPrimary,
                  )
                }
                Text(
                  text = "$sharePct%",
                  style = MaterialTheme.typography.labelSmall,
                  color = accent,
                )
              }

              Text(
                text = formatStorageBytes(stat.bytes),
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )

              Text(
                text = if (stat.count == 1) "1 file" else "${stat.count} files",
                style = MaterialTheme.typography.labelSmall,
                color = colors.textMuted,
                maxLines = 1,
              )
            }
          }
        }
      }
    }
  }
}
