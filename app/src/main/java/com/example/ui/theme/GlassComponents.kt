package com.example.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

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
      isDark && emphasized -> 0.88f
      isDark -> 0.72f
      emphasized -> 0.90f
      else -> 0.78f
    }
  val bottomAlpha =
    when {
      isDark && emphasized -> 0.76f
      isDark -> 0.58f
      emphasized -> 0.74f
      else -> 0.60f
    }
  val topColor =
    if (tint != null) {
      tint.copy(alpha = if (isDark) 0.34f else 0.24f)
    } else if (isDark) {
      IceGlassFillTopDark.copy(alpha = topAlpha)
    } else {
      IceGlassFillTopLight.copy(alpha = topAlpha)
    }
  val bottomColor =
    if (tint != null) {
      tint.copy(alpha = if (isDark) 0.18f else 0.12f)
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
    accentTint?.copy(alpha = if (isDark) 0.58f else 0.55f)
      ?: if (isDark) Color.White.copy(alpha = 0.28f) else Color.White.copy(alpha = 0.95f)
  val mid =
    if (isDark) Color(0xFF9CA6B2).copy(alpha = 0.22f) else Color(0xFFC2CAD3).copy(alpha = 0.65f)
  val edge =
    if (isDark) Color.Black.copy(alpha = 0.34f) else Color(0xFF8C96A3).copy(alpha = 0.42f)
  return Brush.linearGradient(colors = listOf(highlight, mid, edge))
}

/** Frosted glassmorphism screen backdrop — deep gradient + subtle radial glow. */
@Composable
fun LiquidGlassBackdrop(
  modifier: Modifier = Modifier,
  content: @Composable BoxScope.() -> Unit,
) {
  val isDark = isLiquidGlassDarkTheme()
  val baseTop = MaterialTheme.colorScheme.background
  val glowColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = if (isDark) 0.22f else 0.28f)
  val contentColor = if (isDark) Color.White else MaterialTheme.colorScheme.onSurface

  CompositionLocalProvider(LocalContentColor provides contentColor) {
    Box(
      modifier =
        modifier
          .background(
            Brush.verticalGradient(
              colors =
                listOf(
                  baseTop,
                  MaterialTheme.colorScheme.primaryContainer.copy(alpha = if (isDark) 0.10f else 0.14f),
                  baseTop,
                )
            )
          )
          .drawBehind {
            drawCircle(
              brush =
                Brush.radialGradient(
                  colors = listOf(glowColor, Color.Transparent),
                  radius = size.maxDimension * 0.65f,
                  center = center.copy(y = size.height * 0.30f),
                )
            )
          },
      content = content,
    )
  }
}

/** Frosted glass card with gradient fill and specular border. */
@Composable
fun LiquidGlassCard(
  modifier: Modifier = Modifier,
  cornerRadius: Dp = 18.dp,
  contentPadding: PaddingValues = PaddingValues(16.dp),
  tint: Color? = null,
  emphasized: Boolean = false,
  elevation: Dp = 1.dp,
  content: @Composable ColumnScope.() -> Unit,
) {
  val isDark = isLiquidGlassDarkTheme()
  val shape = RoundedCornerShape(cornerRadius)
  val fillBrush = glassFillBrush(isDark = isDark, tint = tint, emphasized = emphasized)
  val borderBrush = glassSpecularBorderBrush(isDark = isDark, accentTint = tint)
  val sheenColor = if (isDark) Color.White.copy(alpha = 0.10f) else Color.White.copy(alpha = 0.60f)
  val contentColor = if (isDark) Color.White else MaterialTheme.colorScheme.onSurface

  Box(
    modifier =
      modifier
        .shadow(
          elevation = if (emphasized) 6.dp else elevation.coerceAtLeast(1.dp),
          shape = shape,
          ambientColor = Color.Black.copy(alpha = if (isDark) 0.40f else 0.08f),
          spotColor = Color.Black.copy(alpha = if (isDark) 0.40f else 0.06f),
        )
        .clip(shape)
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
        .border(width = if (emphasized) 1.25.dp else 1.dp, brush = borderBrush, shape = shape),
  ) {
    CompositionLocalProvider(LocalContentColor provides contentColor) {
      Column(
        modifier = Modifier.padding(contentPadding),
        content = content,
      )
    }
  }
}

/** Frosted glass surface card (Box layout) with gradient fill and specular border. */
@Composable
fun LiquidGlassSurfaceCard(
  modifier: Modifier = Modifier,
  shape: Shape = RoundedCornerShape(18.dp),
  tint: Color? = null,
  emphasized: Boolean = false,
  elevation: Dp = 1.dp,
  content: @Composable BoxScope.() -> Unit,
) {
  val isDark = isLiquidGlassDarkTheme()
  val fillBrush = glassFillBrush(isDark = isDark, tint = tint, emphasized = emphasized)
  val borderBrush = glassSpecularBorderBrush(isDark = isDark, accentTint = tint)
  val sheenColor = if (isDark) Color.White.copy(alpha = 0.10f) else Color.White.copy(alpha = 0.60f)
  val contentColor = if (isDark) Color.White else MaterialTheme.colorScheme.onSurface

  Box(
    modifier =
      modifier
        .shadow(
          elevation = if (emphasized) 6.dp else elevation.coerceAtLeast(1.dp),
          shape = shape,
          ambientColor = Color.Black.copy(alpha = if (isDark) 0.40f else 0.08f),
          spotColor = Color.Black.copy(alpha = if (isDark) 0.40f else 0.06f),
        )
        .clip(shape)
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
        .border(width = if (emphasized) 1.25.dp else 1.dp, brush = borderBrush, shape = shape),
  ) {
    CompositionLocalProvider(LocalContentColor provides contentColor) {
      Box(content = content)
    }
  }
}

/** Simple tonal Material 3 badge pill. */
@Composable
fun LiquidGlassPill(
  modifier: Modifier = Modifier,
  onClick: (() -> Unit)? = null,
  tint: Color? = null,
  shape: Shape = RoundedCornerShape(50),
  contentPadding: PaddingValues = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
  content: @Composable RowScope.() -> Unit,
) {
  val isDark = isLiquidGlassDarkTheme()
  val accent = tint ?: MaterialTheme.colorScheme.primary
  val containerColor = accent.copy(alpha = 0.12f)
  val borderColor = accent.copy(alpha = 0.25f)
  val contentColor = if (isDark) Color.White else MaterialTheme.colorScheme.onSurface

  val clickableModifier =
    if (onClick != null) {
      Modifier.clickable(onClick = onClick)
    } else {
      Modifier
    }

  CompositionLocalProvider(LocalContentColor provides contentColor) {
    Row(
      modifier =
        modifier
          .clip(shape)
          .background(containerColor)
          .border(1.dp, borderColor, shape)
          .then(clickableModifier)
          .padding(contentPadding),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.Center,
      content = content,
    )
  }
}

/**
 * Liquid Glass Toggle Switch with frosted refractive glass track, specular sheen,
 * and spring-animated glass droplet thumb.
 */
@Composable
fun LiquidGlassSwitch(
  checked: Boolean,
  onCheckedChange: ((Boolean) -> Unit)?,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  accentTint: Color = MaterialTheme.colorScheme.primary,
) {
  val isDark = isLiquidGlassDarkTheme()
  val trackWidth = 54.dp
  val trackHeight = 32.dp
  val thumbSize = 24.dp
  val thumbPadding = 4.dp

  val thumbOffset by
    animateDpAsState(
      targetValue = if (checked) trackWidth - thumbSize - thumbPadding else thumbPadding,
      animationSpec =
        spring(
          dampingRatio = Spring.DampingRatioMediumBouncy,
          stiffness = Spring.StiffnessMedium,
        ),
      label = "liquidGlassSwitchThumbOffset",
    )

  val trackTopColor by
    animateColorAsState(
      targetValue =
        when {
          checked && isDark -> accentTint.copy(alpha = 0.56f)
          checked -> accentTint.copy(alpha = 0.42f)
          isDark -> IceGlassFillTopDark.copy(alpha = 0.78f)
          else -> IceGlassFillTopLight.copy(alpha = 0.90f)
        },
      label = "liquidGlassSwitchTrackTop",
    )
  val trackBottomColor by
    animateColorAsState(
      targetValue =
        when {
          checked && isDark -> accentTint.copy(alpha = 0.30f)
          checked -> accentTint.copy(alpha = 0.22f)
          isDark -> IceGlassFillBottomDark.copy(alpha = 0.62f)
          else -> IceGlassFillBottomLight.copy(alpha = 0.72f)
        },
      label = "liquidGlassSwitchTrackBottom",
    )
  val borderHighlight by
    animateColorAsState(
      targetValue =
        if (checked) accentTint.copy(alpha = if (isDark) 0.72f else 0.60f)
        else if (isDark) Color.White.copy(alpha = 0.28f)
        else Color.White.copy(alpha = 0.95f),
      label = "liquidGlassSwitchBorder",
    )

  val interactionSource = remember { MutableInteractionSource() }
  val toggleModifier =
    if (onCheckedChange != null) {
      Modifier.toggleable(
        value = checked,
        enabled = enabled,
        role = Role.Switch,
        interactionSource = interactionSource,
        indication = ripple(bounded = false, radius = 26.dp),
        onValueChange = onCheckedChange,
      )
    } else {
      Modifier
    }

  val sheenColor = if (isDark) Color.White.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.68f)
  val thumbTop =
    if (isDark) Color(0xFFF8FAFC).copy(alpha = if (checked) 0.96f else 0.80f)
    else Color.White.copy(alpha = 0.98f)
  val thumbBottom =
    if (checked) accentTint.copy(alpha = if (isDark) 0.22f else 0.10f).compositeOnWhite(isDark)
    else if (isDark) Color(0xFF9CA6B2).copy(alpha = 0.55f)
    else Color(0xFFDDE2E8)

  Box(
    modifier =
      modifier
        .minimumInteractiveComponentSize()
        .then(toggleModifier)
        .alpha(if (enabled) 1f else 0.48f),
    contentAlignment = Alignment.Center,
  ) {
    Box(
      modifier =
        Modifier
          .size(width = trackWidth, height = trackHeight)
          .shadow(
            elevation = if (checked) 4.dp else 2.dp,
            shape = RoundedCornerShape(50),
            ambientColor = (if (checked) accentTint else Color.Black).copy(alpha = 0.20f),
            spotColor = (if (checked) accentTint else Color.Black).copy(alpha = 0.18f),
          )
          .clip(RoundedCornerShape(50))
          .background(Brush.verticalGradient(listOf(trackTopColor, trackBottomColor)))
          .drawBehind {
            drawRect(
              brush =
                Brush.verticalGradient(
                  colors = listOf(sheenColor, Color.Transparent),
                  endY = size.height * 0.50f,
                )
            )
          }
          .border(
            width = 1.dp,
            brush =
              Brush.linearGradient(
                listOf(
                  borderHighlight,
                  if (isDark) Color.White.copy(alpha = 0.14f) else Color(0xFF8C96A3).copy(alpha = 0.38f),
                )
              ),
            shape = RoundedCornerShape(50),
          ),
      contentAlignment = Alignment.CenterStart,
    ) {
      Box(
        modifier =
          Modifier
            .offset(x = thumbOffset)
            .size(thumbSize)
            .shadow(
              elevation = 4.dp,
              shape = CircleShape,
              ambientColor = Color.Black.copy(alpha = 0.25f),
              spotColor = Color.Black.copy(alpha = 0.22f),
            )
            .clip(CircleShape)
            .background(Brush.verticalGradient(listOf(thumbTop, thumbBottom)))
            .border(
              width = 1.dp,
              color =
                if (checked) accentTint.copy(alpha = if (isDark) 0.55f else 0.40f)
                else Color.White.copy(alpha = if (isDark) 0.45f else 0.90f),
              shape = CircleShape,
            ),
        contentAlignment = Alignment.Center,
      ) {
        if (checked) {
          Box(
            modifier =
              Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(accentTint.copy(alpha = 0.75f))
          )
        }
      }
    }
  }
}

private fun Color.compositeOnWhite(isDark: Boolean): Color =
  if (isDark) Color(0xFFDDE2E8) else Color(0xFFF1F4F7)

/**
 * Liquid Glass Pill Toggle Chip (replaces FilterChip for filters, modes, presets, and option toggles)
 * using the app's matching Inter/PlusJakartaSans typography.
 */
@Composable
fun LiquidGlassToggleChip(
  selected: Boolean,
  onClick: () -> Unit,
  label: @Composable () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  leadingIcon: (@Composable () -> Unit)? = null,
  accentTint: Color = MaterialTheme.colorScheme.primary,
) {
  val isDark = isLiquidGlassDarkTheme()
  val shape = RoundedCornerShape(50)

  val topFill by
    animateColorAsState(
      targetValue =
        when {
          selected && isDark -> accentTint.copy(alpha = 0.36f)
          selected -> accentTint.copy(alpha = 0.22f)
          isDark -> IceGlassFillTopDark.copy(alpha = 0.72f)
          else -> IceGlassFillTopLight.copy(alpha = 0.88f)
        },
      label = "liquidChipTopFill",
    )
  val bottomFill by
    animateColorAsState(
      targetValue =
        when {
          selected && isDark -> accentTint.copy(alpha = 0.18f)
          selected -> accentTint.copy(alpha = 0.10f)
          isDark -> IceGlassFillBottomDark.copy(alpha = 0.56f)
          else -> IceGlassFillBottomLight.copy(alpha = 0.72f)
        },
      label = "liquidChipBottomFill",
    )
  val contentColor by
    animateColorAsState(
      targetValue =
        if (selected) {
          if (isDark) Color.White else MaterialTheme.colorScheme.primary
        } else {
          MaterialTheme.colorScheme.onSurfaceVariant
        },
      label = "liquidChipContentColor",
    )

  val sheenColor = if (isDark) Color.White.copy(alpha = 0.12f) else Color.White.copy(alpha = 0.65f)
  val borderBrush =
    glassSpecularBorderBrush(
      isDark = isDark,
      accentTint = if (selected) accentTint else null,
    )

  Box(
    modifier =
      modifier
        .defaultMinSize(minHeight = 36.dp)
        .shadow(
          elevation = if (selected) 5.dp else 2.dp,
          shape = shape,
          ambientColor = (if (selected) accentTint else Color.Black).copy(alpha = 0.18f),
          spotColor = (if (selected) accentTint else Color.Black).copy(alpha = 0.15f),
        )
        .clip(shape)
        .background(Brush.verticalGradient(listOf(topFill, bottomFill)))
        .drawBehind {
          drawRect(
            brush =
              Brush.verticalGradient(
                colors = listOf(sheenColor, Color.Transparent),
                endY = size.height * 0.48f,
              )
          )
        }
        .border(width = if (selected) 1.25.dp else 1.dp, brush = borderBrush, shape = shape)
        .selectable(
          selected = selected,
          enabled = enabled,
          role = Role.Checkbox,
          onClick = onClick,
        )
        .alpha(if (enabled) 1f else 0.48f)
        .padding(horizontal = 14.dp, vertical = 8.dp),
    contentAlignment = Alignment.Center,
  ) {
    val labelStyle =
      MaterialTheme.typography.labelLarge.copy(
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
      )
    CompositionLocalProvider(
      LocalContentColor provides contentColor,
      androidx.compose.material3.LocalTextStyle provides labelStyle,
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
      ) {
        if (leadingIcon != null) {
          leadingIcon()
          Spacer(modifier = Modifier.width(6.dp))
        } else if (selected) {
          Icon(
            imageVector = Icons.Filled.Check,
            contentDescription = null,
            modifier = Modifier.size(15.dp),
          )
          Spacer(modifier = Modifier.width(6.dp))
        }
        label()
      }
    }
  }
}

data class LiquidSegmentedOption(
  val label: String,
  val icon: ImageVector? = null,
  val testTag: String? = null,
)

/**
 * Liquid Glass Segmented Toggle for switching between primary modes (e.g. Create Mess / Join via Code)
 * with matching PlusJakartaSans / Inter typography.
 */
@Composable
fun LiquidGlassSegmentedToggle(
  options: List<LiquidSegmentedOption>,
  selectedIndex: Int,
  onSelect: (Int) -> Unit,
  modifier: Modifier = Modifier,
  accentTint: Color = MaterialTheme.colorScheme.primary,
) {
  val isDark = isLiquidGlassDarkTheme()
  val outerShape = RoundedCornerShape(20.dp)
  val outerFill = glassFillBrush(isDark = isDark, emphasized = false)
  val outerBorder = glassSpecularBorderBrush(isDark = isDark)

  Row(
    modifier =
      modifier
        .fillMaxWidth()
        .shadow(
          elevation = 4.dp,
          shape = outerShape,
          ambientColor = Color.Black.copy(alpha = if (isDark) 0.45f else 0.10f),
          spotColor = Color.Black.copy(alpha = if (isDark) 0.45f else 0.08f),
        )
        .clip(outerShape)
        .background(outerFill)
        .border(1.dp, outerBorder, outerShape)
        .padding(4.dp),
    horizontalArrangement = Arrangement.spacedBy(4.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    options.forEachIndexed { index, option ->
      val selected = index == selectedIndex
      val pillShape = RoundedCornerShape(16.dp)
      val activeTop by
        animateColorAsState(
          targetValue =
            if (selected) accentTint.copy(alpha = if (isDark) 0.38f else 0.22f)
            else Color.Transparent,
          label = "segTop",
        )
      val activeBottom by
        animateColorAsState(
          targetValue =
            if (selected) accentTint.copy(alpha = if (isDark) 0.20f else 0.10f)
            else Color.Transparent,
          label = "segBottom",
        )
      val textColor by
        animateColorAsState(
          targetValue =
            if (selected) {
              if (isDark) Color.White else MaterialTheme.colorScheme.primary
            } else {
              MaterialTheme.colorScheme.onSurfaceVariant
            },
          label = "segTextColor",
        )
      val itemBorder =
        if (selected) {
          glassSpecularBorderBrush(isDark = isDark, accentTint = accentTint)
        } else {
          null
        }
      val sheenColor = if (isDark) Color.White.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.60f)

      val tagModifier = option.testTag?.let { Modifier.testTag(it) } ?: Modifier
      Row(
        modifier =
          Modifier
            .weight(1f)
            .then(tagModifier)
            .defaultMinSize(minHeight = 44.dp)
            .clip(pillShape)
            .let { base ->
              if (selected) {
                base
                  .background(Brush.verticalGradient(listOf(activeTop, activeBottom)))
                  .drawBehind {
                    drawRect(
                      brush =
                        Brush.verticalGradient(
                          colors = listOf(sheenColor, Color.Transparent),
                          endY = size.height * 0.48f,
                        )
                    )
                  }
                  .let { bordered ->
                    if (itemBorder != null) bordered.border(1.dp, itemBorder, pillShape) else bordered
                  }
              } else {
                base
              }
            }
            .selectable(
              selected = selected,
              role = Role.Tab,
              onClick = { onSelect(index) },
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        if (option.icon != null) {
          Icon(
            imageVector = option.icon,
            contentDescription = null,
            tint = textColor,
            modifier = Modifier.size(18.dp),
          )
          Spacer(modifier = Modifier.width(6.dp))
        }
        Text(
          text = option.label,
          style = MaterialTheme.typography.titleSmall,
          fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
          color = textColor,
          maxLines = 1,
          softWrap = false,
          overflow = TextOverflow.Ellipsis,
        )
      }
    }
  }
}

data class LiquidNavItem(
  val label: String,
  val icon: ImageVector,
  val selected: Boolean,
  val testTag: String,
  val onClick: () -> Unit,
)

/**
 * Clean simple bottom navigation bar whose tab switcher items are Liquid Glass toggles
 * using matching Plus Jakarta Sans typography.
 */
@Composable
fun LiquidGlassBottomNavBar(
  items: List<LiquidNavItem>,
  modifier: Modifier = Modifier,
  accentTint: Color = MaterialTheme.colorScheme.primary,
) {
  val isDark = isLiquidGlassDarkTheme()
  val sheenColor = if (isDark) Color.White.copy(alpha = 0.13f) else Color.White.copy(alpha = 0.65f)

  Surface(
    modifier = modifier.fillMaxWidth(),
    color = MaterialTheme.colorScheme.surface,
    tonalElevation = 1.dp,
  ) {
    Column(modifier = Modifier.fillMaxWidth()) {
      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))
      Row(
        modifier =
          Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        items.forEach { item ->
          val pillShape = RoundedCornerShape(16.dp)
          val topFill by
            animateColorAsState(
              targetValue =
                if (item.selected) accentTint.copy(alpha = if (isDark) 0.38f else 0.22f)
                else Color.Transparent,
              label = "navGlassTop",
            )
          val bottomFill by
            animateColorAsState(
              targetValue =
                if (item.selected) accentTint.copy(alpha = if (isDark) 0.20f else 0.10f)
                else Color.Transparent,
              label = "navGlassBottom",
            )
          val contentColor by
            animateColorAsState(
              targetValue =
                if (item.selected) {
                  if (isDark) Color.White else accentTint
                } else {
                  MaterialTheme.colorScheme.onSurfaceVariant
                },
              label = "navGlassContent",
            )
          val itemBorder =
            if (item.selected) {
              glassSpecularBorderBrush(isDark = isDark, accentTint = accentTint)
            } else {
              null
            }

          Column(
            modifier =
              Modifier
                .weight(1f)
                .testTag(item.testTag)
                .clip(pillShape)
                .let { base ->
                  if (item.selected) {
                    base
                      .shadow(
                        elevation = 3.dp,
                        shape = pillShape,
                        ambientColor = accentTint.copy(alpha = 0.18f),
                        spotColor = accentTint.copy(alpha = 0.16f),
                      )
                      .background(Brush.verticalGradient(listOf(topFill, bottomFill)))
                      .drawBehind {
                        drawRect(
                          brush =
                            Brush.verticalGradient(
                              colors = listOf(sheenColor, Color.Transparent),
                              endY = size.height * 0.45f,
                            )
                        )
                      }
                      .let { bordered ->
                        if (itemBorder != null) bordered.border(1.dp, itemBorder, pillShape) else bordered
                      }
                  } else {
                    base
                  }
                }
                .selectable(
                  selected = item.selected,
                  role = Role.Tab,
                  onClick = item.onClick,
                )
                .padding(vertical = 8.dp, horizontal = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp),
          ) {
            Icon(
              imageVector = item.icon,
              contentDescription = item.label,
              tint = contentColor,
              modifier = Modifier.size(20.dp),
            )
            Text(
              text = item.label,
              style = MaterialTheme.typography.labelSmall,
              fontWeight = if (item.selected) FontWeight.Bold else FontWeight.Medium,
              color = contentColor,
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

@Composable
fun glassIconButtonColors() =
  IconButtonDefaults.filledTonalIconButtonColors(
    containerColor = MaterialTheme.colorScheme.surfaceVariant,
    contentColor = if (isLiquidGlassDarkTheme()) Color.White else MaterialTheme.colorScheme.onSurface,
  )

@Composable
fun GlassDivider(modifier: Modifier = Modifier) {
  HorizontalDivider(
    modifier = modifier,
    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
  )
}
