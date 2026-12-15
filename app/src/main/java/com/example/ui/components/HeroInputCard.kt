package com.example.ui.components

import android.content.ClipDescription
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.mimeTypes
import androidx.compose.ui.draganddrop.toAndroidDragEvent
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.theme.LinkGrabTheme

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HeroInputCard(
  urlInput: String,
  isUrlValid: Boolean,
  validationError: String?,
  isFetching: Boolean,
  compactLayout: Boolean,
  onUrlChange: (String) -> Unit,
  onFetchClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val colors = LinkGrabTheme.colors
  val clipboardManager = LocalClipboardManager.current
  var isDraggingOver by remember { mutableStateOf(false) }

  val dropTarget =
    remember(onUrlChange) {
      object : DragAndDropTarget {
        override fun onEntered(event: DragAndDropEvent) {
          isDraggingOver = true
        }

        override fun onExited(event: DragAndDropEvent) {
          isDraggingOver = false
        }

        override fun onEnded(event: DragAndDropEvent) {
          isDraggingOver = false
        }

        override fun onDrop(event: DragAndDropEvent): Boolean {
          isDraggingOver = false
          val clip = event.toAndroidDragEvent().clipData ?: return false
          if (clip.itemCount > 0) {
            val dropped = clip.getItemAt(0).text?.toString()?.trim()
            if (!dropped.isNullOrBlank()) {
              onUrlChange(dropped)
              return true
            }
          }
          return false
        }
      }
    }

  Column(
    modifier = modifier.fillMaxWidth(),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Surface(
      modifier =
        Modifier.fillMaxWidth()
          .dragAndDropTarget(
            shouldStartDragAndDrop = { event ->
              event.mimeTypes().any {
                it == ClipDescription.MIMETYPE_TEXT_PLAIN ||
                  it == ClipDescription.MIMETYPE_TEXT_HTML
              }
            },
            target = dropTarget,
          ),
      shape = RoundedCornerShape(22.dp),
      color = colors.glassCardBg,
      border =
        BorderStroke(
          width = if (isDraggingOver) 1.5.dp else 1.dp,
          color = if (isDraggingOver) MaterialTheme.colorScheme.primary else colors.glassCardBorder,
        ),
    ) {
      Column(modifier = Modifier.padding(16.dp)) {
        if (compactLayout) {
          UrlInputField(
            urlInput = urlInput,
            onUrlChange = onUrlChange,
            onPasteClick = {
              clipboardManager.getText()?.text?.let { onUrlChange(it.trim()) }
            },
            onSubmit = { if (isUrlValid && !isFetching) onFetchClick() },
            modifier = Modifier.fillMaxWidth(),
          )
          Spacer(modifier = Modifier.height(12.dp))
          FetchMediaButton(
            enabled = isUrlValid && !isFetching,
            isFetching = isFetching,
            onClick = onFetchClick,
            modifier = Modifier.fillMaxWidth(),
          )
        } else {
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            UrlInputField(
              urlInput = urlInput,
              onUrlChange = onUrlChange,
              onPasteClick = {
                clipboardManager.getText()?.text?.let { onUrlChange(it.trim()) }
              },
              onSubmit = { if (isUrlValid && !isFetching) onFetchClick() },
              modifier = Modifier.weight(1f),
            )
            FetchMediaButton(
              enabled = isUrlValid && !isFetching,
              isFetching = isFetching,
              onClick = onFetchClick,
            )
          }
        }

        AnimatedVisibility(visible = !validationError.isNullOrBlank()) {
          Text(
            text = validationError.orEmpty(),
            style = MaterialTheme.typography.bodySmall,
            color = colors.errorTint,
            modifier = Modifier.padding(top = 10.dp, start = 4.dp),
          )
        }
      }
    }

    Spacer(modifier = Modifier.height(12.dp))
    Text(
      text = stringResource(R.string.tip_drag_drop),
      style = MaterialTheme.typography.bodySmall,
      color = colors.textMuted,
      textAlign = TextAlign.Center,
    )
  }
}

@Composable
private fun UrlInputField(
  urlInput: String,
  onUrlChange: (String) -> Unit,
  onPasteClick: () -> Unit,
  onSubmit: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val colors = LinkGrabTheme.colors
  var isFocused by remember { mutableStateOf(false) }

  Surface(
    modifier = modifier.heightIn(min = 56.dp),
    shape = RoundedCornerShape(16.dp),
    color = colors.inputFieldBg,
    border =
      BorderStroke(
        width = if (isFocused) 1.5.dp else 1.dp,
        color = if (isFocused) MaterialTheme.colorScheme.primary else colors.inputFieldBorder,
      ),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Icon(
        imageVector = Icons.Rounded.Link,
        contentDescription = null,
        tint = if (isFocused) MaterialTheme.colorScheme.primary else colors.textMuted,
        modifier = Modifier.size(20.dp),
      )
      Spacer(modifier = Modifier.width(10.dp))
      Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
        if (urlInput.isEmpty()) {
          Text(
            text = stringResource(R.string.input_placeholder),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.textMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
        BasicTextField(
          value = urlInput,
          onValueChange = onUrlChange,
          singleLine = true,
          textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.textPrimary),
          cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
          keyboardOptions =
            KeyboardOptions(
              keyboardType = KeyboardType.Uri,
              imeAction = ImeAction.Go,
            ),
          keyboardActions = KeyboardActions(onGo = { onSubmit() }),
          modifier =
            Modifier.fillMaxWidth()
              .onFocusChanged { isFocused = it.isFocused }
              .testTag("url_input_field"),
        )
      }
      if (urlInput.isNotEmpty()) {
        IconButton(
          onClick = { onUrlChange("") },
          modifier = Modifier.size(48.dp).testTag("clear_url_button"),
        ) {
          Icon(
            imageVector = Icons.Rounded.Clear,
            contentDescription = "Clear URL",
            tint = colors.textMuted,
            modifier = Modifier.size(16.dp),
          )
        }
      }
      Spacer(modifier = Modifier.width(4.dp))
      Surface(
        onClick = onPasteClick,
        shape = RoundedCornerShape(10.dp),
        color = colors.pillBg,
        border = BorderStroke(1.dp, colors.pillBorder),
        modifier = Modifier.heightIn(min = 40.dp).testTag("paste_url_button"),
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
          Icon(
            imageVector = Icons.Rounded.ContentPaste,
            contentDescription = stringResource(R.string.paste_label),
            tint = colors.textSecondary,
            modifier = Modifier.size(15.dp),
          )
          Spacer(modifier = Modifier.width(6.dp))
          Text(
            text = stringResource(R.string.paste_label),
            style = MaterialTheme.typography.labelLarge,
            color = colors.textPrimary,
          )
        }
      }
    }
  }
}

@Composable
private fun FetchMediaButton(
  enabled: Boolean,
  isFetching: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val colors = LinkGrabTheme.colors
  val brush = if (enabled) colors.primaryActionBrush else colors.disabledActionBrush
  val shape = RoundedCornerShape(16.dp)

  Box(
    modifier =
      modifier
        .heightIn(min = 54.dp)
        .clip(shape)
        .background(brush)
        .border(1.dp, Color.White.copy(alpha = if (enabled) 0.16f else 0.06f), shape)
        .clickable(enabled = enabled, onClick = onClick)
        .alpha(if (enabled || isFetching) 1f else 0.65f)
        .padding(horizontal = 20.dp, vertical = 14.dp)
        .testTag("fetch_media_button"),
    contentAlignment = Alignment.Center,
  ) {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.Center,
    ) {
      if (isFetching) {
        CircularProgressIndicator(
          modifier = Modifier.size(18.dp),
          color = Color.White,
          strokeWidth = 2.dp,
        )
        Spacer(modifier = Modifier.width(10.dp))
        Text(
          text = "Fetching…",
          style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
          color = Color.White,
        )
      } else {
        Icon(
          imageVector = Icons.Rounded.AutoAwesome,
          contentDescription = null,
          tint = Color.White,
          modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
          text = stringResource(R.string.fetch_media_cta),
          style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
          color = Color.White,
        )
        Spacer(modifier = Modifier.width(6.dp))
        Icon(
          imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
          contentDescription = null,
          tint = Color.White,
          modifier = Modifier.size(17.dp),
        )
      }
    }
  }
}
