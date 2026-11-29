package com.example.ui.screens

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.example.ui.theme.LiquidGlassCard
import com.example.ui.theme.glassSpecularBorderBrush

internal fun decodeAvatarImageBitmap(photoBase64: String): ImageBitmap? =
  photoBase64
    .takeIf { it.isNotBlank() && it.length <= 90_000 }
    ?.let { encoded ->
      runCatching {
        val bytes = Base64.decode(encoded, Base64.DEFAULT)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth in 1..2048 && bounds.outHeight in 1..2048) {
          BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
        } else {
          null
        }
      }.getOrNull()
    }

@Composable
internal fun EnlargedPhotoDialog(
  label: String,
  bitmap: ImageBitmap,
  onDismiss: () -> Unit,
) {
  Dialog(onDismissRequest = onDismiss) {
    LiquidGlassCard(
      modifier = Modifier.fillMaxWidth(),
      cornerRadius = 28.dp,
      contentPadding = PaddingValues(20.dp),
      emphasized = true,
    ) {
      Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxWidth(),
      ) {
        Text("$label’s profile photo", style = MaterialTheme.typography.titleMedium)
        Image(
          bitmap = bitmap,
          contentDescription = "$label profile photo, enlarged",
          contentScale = ContentScale.Fit,
          modifier =
            Modifier
              .fillMaxWidth()
              .heightIn(max = 560.dp)
              .clip(MaterialTheme.shapes.large)
              .testTag("profile_photo_preview_image"),
        )
        TextButton(
          onClick = onDismiss,
          modifier = Modifier.testTag("profile_photo_preview_close"),
        ) {
          Text("Close")
        }
      }
    }
  }
}

@Composable
internal fun MemberAvatar(
  name: String,
  photoBase64: String,
  size: Dp = 40.dp,
  modifier: Modifier = Modifier,
  openPhotoOnTap: Boolean = true,
) {
  val bitmap = remember(photoBase64) { decodeAvatarImageBitmap(photoBase64) }
  val label = name.ifBlank { "Member" }
  var showPhoto by remember { mutableStateOf(false) }
  val rimBrush = glassSpecularBorderBrush()

  if (bitmap != null) {
    val tapModifier =
      if (openPhotoOnTap) {
        Modifier
          .semantics {
            role = Role.Button
            contentDescription = "View $label profile photo"
          }
          .clickable { showPhoto = true }
      } else {
        Modifier.semantics { contentDescription = "$label profile photo" }
      }
    Image(
      bitmap = bitmap,
      contentDescription = if (openPhotoOnTap) "View $label profile photo" else "$label profile photo",
      contentScale = ContentScale.Crop,
      modifier =
        modifier
          .size(size)
          .clip(CircleShape)
          .border(1.2.dp, rimBrush, CircleShape)
          .then(tapModifier),
    )
    if (showPhoto) {
      EnlargedPhotoDialog(
        label = label,
        bitmap = bitmap,
        onDismiss = { showPhoto = false },
      )
    }
  } else {
    Box(
      modifier =
        modifier
          .size(size)
          .clip(CircleShape)
          .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f))
          .border(1.dp, rimBrush, CircleShape)
          .semantics { contentDescription = "$label profile" },
      contentAlignment = Alignment.Center,
    ) {
      Text(
        text = label.take(1).uppercase(),
        style = if (size >= 72.dp) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onPrimaryContainer,
      )
    }
  }
}
