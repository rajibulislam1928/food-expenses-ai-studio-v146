package com.example.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun isLiquidGlassDarkTheme(): Boolean =
  LocalLiquidGlassDark.current || isSystemInDarkTheme()

@Composable
fun glassFillBrush(
  isDark: Boolean = isLiquidGlassDarkTheme(),
  tint: Color? = null,
  emphasized: Boolean = false,
): Brush {
  val topAlpha =
    when {
      isDark && emphasized -> 0.86f
      isDark -> 0.72f
      emphasized -> 0.88f
      else -> 0.76f
    }
  val bottomAlpha =
    when {
      isDark && emphasized -> 0.74f
      isDark -> 0.58f
      emphasized -> 0.72f
      else -> 0.58f
    }
  val topColor =
    if (tint != null) {
      tint.copy(alpha = if (isDark) 0.22f else 0.16f)
    } else if (isDark) {
      IceGlassFillTopDark.copy(alpha = topAlpha)
    } else {
      IceGlassFillTopLight.copy(alpha = topAlpha)
    }
  val bottomColor =
    if (tint != null) {
      (if (isDark) IceGlassFillBottomDark else IceGlassFillBottomLight).copy(alpha = bottomAlpha)
    } else if (isDark) {
      IceGlassFillBottomDark.copy(alpha = bottomAlpha)
    } else {
      IceGlassFillBottomLight.copy(alpha = bottomAlpha)
    }
  return Brush.verticalGradient(colors = listOf(topColor, bottomColor))
}

@Composable
fun glassSpecularBorderBrush(
  isDark: Boolean = isLiquidGlassDarkTheme(),
  accentTint: Color? = null,
): Brush {
  val highlight =
    accentTint?.copy(alpha = if (isDark) 0.42f else 0.45f)
      ?: if (isDark) Color.White.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.92f)
  val mid =
    if (isDark) Color(0xFF94A3B8).copy(alpha = 0.14f) else Color(0xFFB7C9DC).copy(alpha = 0.55f)
  val edge =
    if (isDark) Color.Black.copy(alpha = 0.28f) else Color(0xFFA2B8CF).copy(alpha = 0.45f)
  return Brush.linearGradient(colors = listOf(highlight, mid, edge))
}

/** Ambient multi-layered glacier frost canvas that gives Liquid Glass surfaces real depth. */
@Composable
fun LiquidGlassBackdrop(
  modifier: Modifier = Modifier,
  content: @Composable BoxScope.() -> Unit,
) {
  val isDark = isLiquidGlassDarkTheme()
  val bgColors =
    if (isDark) {
      listOf(IceBackdropTopDark, IceBackdropMidDark, IceBackdropBottomDark)
    } else {
      listOf(IceBackdropTopLight, IceBackdropMidLight, IceBackdropBottomLight)
    }

  Box(modifier = modifier.background(Brush.verticalGradient(bgColors))) {
    Canvas(modifier = Modifier.fillMaxSize()) {
      val topLeftRadius = size.maxDimension * 0.62f
      drawCircle(
        brush =
          Brush.radialGradient(
            colors =
              listOf(
                if (isDark) IceGlowPrimaryDark.copy(alpha = 0.14f) else IceGlowPrimaryLight.copy(alpha = 0.46f),
                Color.Transparent,
              ),
            center = Offset(size.width * 0.14f, size.height * 0.08f),
            radius = topLeftRadius,
          ),
        radius = topLeftRadius,
        center = Offset(size.width * 0.14f, size.height * 0.08f),
      )

      val midRightRadius = size.maxDimension * 0.54f
      drawCircle(
        brush =
          Brush.radialGradient(
            colors =
              listOf(
                if (isDark) IceGlowSecondaryDark.copy(alpha = 0.11f) else Color.White.copy(alpha = 0.65f),
                Color.Transparent,
              ),
            center = Offset(size.width * 0.92f, size.height * 0.34f),
            radius = midRightRadius,
          ),
        radius = midRightRadius,
        center = Offset(size.width * 0.92f, size.height * 0.34f),
      )

      val bottomRadius = size.maxDimension * 0.60f
      drawCircle(
        brush =
          Brush.radialGradient(
            colors =
              listOf(
                if (isDark) IceGlowPrimaryDark.copy(alpha = 0.10f) else IceGlowSecondaryLight.copy(alpha = 0.55f),
                Color.Transparent,
              ),
            center = Offset(size.width * 0.45f, size.height * 0.92f),
            radius = bottomRadius,
          ),
        radius = bottomRadius,
        center = Offset(size.width * 0.45f, size.height * 0.92f),
      )
    }
    content()
  }
}

@Composable
fun LiquidGlassCard(
  modifier: Modifier = Modifier,
  cornerRadius: Dp = 24.dp,
  contentPadding: PaddingValues = PaddingValues(16.dp),
  tint: Color? = null,
  emphasized: Boolean = false,
  elevation: Dp = 10.dp,
  content: @Composable ColumnScope.() -> Unit,
) {
  val isDark = isLiquidGlassDarkTheme()
  val shape = RoundedCornerShape(cornerRadius)
  val borderBrush = glassSpecularBorderBrush(isDark = isDark, accentTint = tint)
  val fillBrush = glassFillBrush(isDark = isDark, tint = tint, emphasized = emphasized)
  val sheenColor = if (isDark) Color.White.copy(alpha = 0.08f) else Color.White.copy(alpha = 0.50f)

  Surface(
    modifier =
      modifier
        .shadow(
          elevation = elevation,
          shape = shape,
          ambientColor = if (isDark) Color.Black.copy(alpha = 0.55f) else Color(0xFF0F172A).copy(alpha = 0.14f),
          spotColor = if (isDark) Color.Black.copy(alpha = 0.55f) else Color(0xFF0F172A).copy(alpha = 0.12f),
        )
        .clip(shape)
        .border(width = 1.dp, brush = borderBrush, shape = shape),
    shape = shape,
    color = Color.Transparent,
  ) {
    Column(
      modifier =
        Modifier
          .background(fillBrush)
          .drawBehind {
            drawRect(
              brush =
                Brush.verticalGradient(
                  colors = listOf(sheenColor, Color.Transparent),
                  endY = size.height * 0.42f,
                )
            )
          }
          .padding(contentPadding),
      content = content,
    )
  }
}

@Composable
fun LiquidGlassSurfaceCard(
  modifier: Modifier = Modifier,
  shape: Shape = RoundedCornerShape(22.dp),
  tint: Color? = null,
  emphasized: Boolean = false,
  elevation: Dp = 8.dp,
  content: @Composable BoxScope.() -> Unit,
) {
  val isDark = isLiquidGlassDarkTheme()
  val borderBrush = glassSpecularBorderBrush(isDark = isDark, accentTint = tint)
  val fillBrush = glassFillBrush(isDark = isDark, tint = tint, emphasized = emphasized)
  val sheenColor = if (isDark) Color.White.copy(alpha = 0.08f) else Color.White.copy(alpha = 0.48f)

  Surface(
    modifier =
      modifier
        .shadow(
          elevation = elevation,
          shape = shape,
          ambientColor = if (isDark) Color.Black.copy(alpha = 0.50f) else Color(0xFF0F172A).copy(alpha = 0.12f),
          spotColor = if (isDark) Color.Black.copy(alpha = 0.50f) else Color(0xFF0F172A).copy(alpha = 0.10f),
        )
        .clip(shape)
        .border(width = 1.dp, brush = borderBrush, shape = shape),
    shape = shape,
    color = Color.Transparent,
  ) {
    Box(
      modifier =
        Modifier
          .background(fillBrush)
          .drawBehind {
            drawRect(
              brush =
                Brush.verticalGradient(
                  colors = listOf(sheenColor, Color.Transparent),
                  endY = size.height * 0.38f,
                )
            )
          },
      content = content,
    )
  }
}

@Composable
fun LiquidGlassPill(
  modifier: Modifier = Modifier,
  onClick: (() -> Unit)? = null,
  tint: Color? = null,
  shape: Shape = RoundedCornerShape(50),
  contentPadding: PaddingValues = PaddingValues(horizontal = 12.dp, vertical = 7.dp),
  content: @Composable RowScope.() -> Unit,
) {
  val isDark = isLiquidGlassDarkTheme()
  val borderBrush = glassSpecularBorderBrush(isDark = isDark, accentTint = tint)
  val fillBrush = glassFillBrush(isDark = isDark, tint = tint, emphasized = false)

  val clickableModifier =
    if (onClick != null) {
      Modifier.clickable(onClick = onClick)
    } else {
      Modifier
    }

  CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
    Row(
      modifier =
        modifier
          .clip(shape)
          .background(fillBrush)
          .border(1.dp, borderBrush, shape)
          .then(clickableModifier)
          .padding(contentPadding),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.Center,
      content = content,
    )
  }
}

data class LiquidNavItem(
  val label: String,
  val icon: ImageVector,
  val selected: Boolean,
  val testTag: String,
  val onClick: () -> Unit,
)

@Composable
fun LiquidGlassFloatingNavBar(
  items: List<LiquidNavItem>,
  modifier: Modifier = Modifier,
) {
  val isDark = isLiquidGlassDarkTheme()
  val capsuleShape = RoundedCornerShape(32.dp)
  val borderBrush = glassSpecularBorderBrush(isDark = isDark)
  val fillBrush = glassFillBrush(isDark = isDark, emphasized = true)

  Box(
    modifier =
      modifier
        .fillMaxWidth()
        .navigationBarsPadding()
        .padding(horizontal = 16.dp, vertical = 10.dp),
    contentAlignment = Alignment.Center,
  ) {
    Surface(
      modifier =
        Modifier
          .widthIn(max = 520.dp)
          .fillMaxWidth()
          .shadow(
            elevation = 16.dp,
            shape = capsuleShape,
            ambientColor = if (isDark) Color.Black.copy(alpha = 0.65f) else Color(0xFF0F172A).copy(alpha = 0.16f),
            spotColor = if (isDark) Color.Black.copy(alpha = 0.65f) else Color(0xFF0F172A).copy(alpha = 0.14f),
          )
          .clip(capsuleShape)
          .border(1.dp, borderBrush, capsuleShape),
      shape = capsuleShape,
      color = Color.Transparent,
    ) {
      Row(
        modifier =
          Modifier
            .background(fillBrush)
            .padding(horizontal = 6.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        items.forEach { item ->
          val activeContainer by
            animateColorAsState(
              targetValue =
                if (item.selected) {
                  MaterialTheme.colorScheme.primaryContainer.copy(alpha = if (isDark) 0.72f else 0.85f)
                } else {
                  Color.Transparent
                },
              label = "navPillContainer",
            )
          val activeContent by
            animateColorAsState(
              targetValue =
                if (item.selected) {
                  MaterialTheme.colorScheme.primary
                } else {
                  MaterialTheme.colorScheme.onSurfaceVariant
                },
              label = "navPillContent",
            )
          val itemBorder =
            if (item.selected) {
              BorderStroke(
                width = 0.8.dp,
                color = MaterialTheme.colorScheme.primary.copy(alpha = if (isDark) 0.35f else 0.25f),
              )
            } else {
              null
            }

          Surface(
            modifier =
              Modifier
                .weight(1f)
                .testTag(item.testTag)
                .clip(RoundedCornerShape(24.dp))
                .clickable(onClick = item.onClick),
            shape = RoundedCornerShape(24.dp),
            color = activeContainer,
            border = itemBorder,
          ) {
            Column(
              modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
              Icon(
                imageVector = item.icon,
                contentDescription = item.label,
                tint = activeContent,
                modifier = Modifier.size(20.dp),
              )
              Text(
                text = item.label,
                style = MaterialTheme.typography.labelSmall,
                fontSize = 11.sp,
                fontWeight = if (item.selected) FontWeight.SemiBold else FontWeight.Medium,
                color = activeContent,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
              )
            }
          }
        }
      }
    }
  }
}

@Composable
fun glassIconButtonColors() =
  androidx.compose.material3.IconButtonDefaults.filledTonalIconButtonColors(
    containerColor =
      if (isLiquidGlassDarkTheme()) {
        Color.White.copy(alpha = 0.09f)
      } else {
        Color.White.copy(alpha = 0.72f)
      },
    contentColor = MaterialTheme.colorScheme.onSurface,
  )

@Composable
fun GlassDivider(modifier: Modifier = Modifier) {
  val isDark = isLiquidGlassDarkTheme()
  Box(
    modifier =
      modifier
        .fillMaxWidth()
        .padding(vertical = 2.dp)
        .height(1.dp)
        .background(
          if (isDark) Color.White.copy(alpha = 0.08f) else Color(0xFF94A3B8).copy(alpha = 0.22f)
        )
  )
}
