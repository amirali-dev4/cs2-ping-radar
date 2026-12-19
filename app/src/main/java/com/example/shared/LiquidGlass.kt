package com.example.shared

import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.ui.theme.LocalRadarColors
import kotlinx.coroutines.CancellationException
import kotlin.math.abs

private object FrostedNoiseCache {
  private val cache = java.util.concurrent.ConcurrentHashMap<Int, ShaderBrush>()

  fun getBrush(isDark: Boolean, alpha: Float): ShaderBrush {
    val alphaByte = (alpha.coerceIn(0f, 1f) * 255f).toInt()
    val key = (if (isDark) 1 else 0) shl 8 or alphaByte
    return cache.getOrPut(key) {
      val size = 64
      val pixels = IntArray(size * size)
      var seed = 0x5F3759DF
      for (y in 0 until size step 2) {
        for (x in 0 until size step 2) {
          seed = (seed * 1664525 + 1013904223)
          val lum = (abs(seed) % 255) / 255f
          val pixelAlpha = (alpha * (0.35f + lum * 0.65f) * 255f).toInt().coerceIn(0, 255)
          val rgb = if (lum > 0.5f) 0xFFFFFF else 0x000000
          val argb = (pixelAlpha shl 24) or rgb
          val row0 = y * size + x
          val row1 = (y + 1) * size + x
          pixels[row0] = argb
          pixels[row0 + 1] = argb
          pixels[row1] = argb
          pixels[row1 + 1] = argb
        }
      }
      val nativeBitmap = android.graphics.Bitmap.createBitmap(
        pixels,
        size,
        size,
        android.graphics.Bitmap.Config.ARGB_8888
      )
      ShaderBrush(ImageShader(nativeBitmap.asImageBitmap(), TileMode.Repeated, TileMode.Repeated))
    }
  }
}

/**
 * Returns a shared, pre-computed 64x64 tiled noise ShaderBrush for realistic frosted glass refraction
 * with zero per-card allocations.
 */
@Composable
fun rememberFrostedNoiseBrush(alpha: Float): Brush {
  val isDark = LocalRadarColors.current.isDark
  return remember(isDark, alpha) {
    FrostedNoiseCache.getBrush(isDark = isDark, alpha = alpha)
  }
}

/**
 * True Liquid Glass / Frosted Glassmorphism container featuring layered refraction tints,
 * subtle cached micro-noise grain, and crisp 1px (20% opacity white) specular border.
 */
@Composable
fun LiquidGlassSurface(
  modifier: Modifier = Modifier,
  shape: Shape = RoundedCornerShape(24.dp),
  cornerRadiusForGlow: Dp = 24.dp,
  accentGlow: Color? = null,
  onClick: (() -> Unit)? = null,
  content: @Composable BoxScope.() -> Unit
) {
  val colors = LocalRadarColors.current
  val haptics = LocalHapticFeedback.current
  val noiseBrush = rememberFrostedNoiseBrush(alpha = if (colors.isDark) 0.045f else 0.03f)

  val backdropBrush = remember(colors.isDark) {
    val backdropColors = if (colors.isDark) {
      listOf(
        Color(0xA8141A3D),
        Color(0x8F0B1028),
        Color(0x9E0F1634)
      )
    } else {
      listOf(
        Color(0xE0FFFFFF),
        Color(0xD0F2F7FF),
        Color(0xDCF7FAFF)
      )
    }
    Brush.verticalGradient(backdropColors)
  }

  val specularSheen = remember(colors.isDark) {
    if (colors.isDark) {
      listOf(
        Color.White.copy(alpha = 0.14f),
        Color.White.copy(alpha = 0.04f),
        Color.Transparent
      )
    } else {
      listOf(
        Color.White.copy(alpha = 0.65f),
        Color.White.copy(alpha = 0.18f),
        Color.Transparent
      )
    }
  }

  val borderBrush = remember(colors.isDark, accentGlow, colors.accentCyan) {
    Brush.linearGradient(
      colors = listOf(
        Color.White.copy(alpha = if (colors.isDark) 0.24f else 0.75f),
        (accentGlow ?: colors.accentCyan).copy(alpha = if (colors.isDark) 0.28f else 0.22f),
        Color.White.copy(alpha = if (colors.isDark) 0.10f else 0.35f)
      ),
      start = Offset.Zero,
      end = Offset(600f, 400f)
    )
  }

  val glowMod = if (accentGlow != null) {
    Modifier.drawWithCache {
      val r = cornerRadiusForGlow.toPx()
      val glowColor = accentGlow.copy(alpha = if (colors.isDark) 0.20f else 0.12f)
      val offsetPx = Offset(-3.dp.toPx(), 2.dp.toPx())
      val glowSize = Size(size.width + 6.dp.toPx(), size.height + 6.dp.toPx())
      val glowCorner = CornerRadius(r + 3.dp.toPx(), r + 3.dp.toPx())
      onDrawBehind {
        drawRoundRect(
          color = glowColor,
          topLeft = offsetPx,
          size = glowSize,
          cornerRadius = glowCorner
        )
      }
    }
  } else {
    Modifier
  }

  val interactionSource = remember { MutableInteractionSource() }
  val isPressed by interactionSource.collectIsPressedAsState()
  val isHovered by interactionSource.collectIsHoveredAsState()

  val pressScale by animateFloatAsState(
    targetValue = when {
      onClick != null && isPressed -> 0.962f
      onClick != null && isHovered -> 1.015f
      else -> 1f
    },
    animationSpec = spring(
      dampingRatio = Spring.DampingRatioLowBouncy,
      stiffness = Spring.StiffnessMedium
    ),
    label = "liquidGlassSpringScale"
  )

  val clickMod = if (onClick != null) {
    Modifier.clickable(
      interactionSource = interactionSource,
      indication = ripple(color = colors.accentCyan),
      role = Role.Button,
      onClick = {
        RadarHaptics.performSelectionTick(haptics)
        onClick()
      }
    )
  } else {
    Modifier
  }

  Box(
    modifier = modifier
      .graphicsLayer {
        if (onClick != null) {
          scaleX = pressScale
          scaleY = pressScale
        }
      }
      .then(glowMod)
      .clip(shape)
      .background(backdropBrush)
      .drawWithCache {
        val sheenBrush = Brush.linearGradient(
          colors = specularSheen,
          start = Offset.Zero,
          end = Offset(size.width * 0.7f, size.height * 0.85f)
        )
        onDrawBehind {
          drawRect(brush = sheenBrush)
          drawRect(brush = noiseBrush)
        }
      }
      .border(width = 1.dp, brush = borderBrush, shape = shape)
      .then(clickMod),
    content = content
  )
}

/**
 * Android 14+ Predictive Back container that smoothly scales down and rounds corners
 * on the GPU layer as the user drags the system back gesture.
 */
@Composable
fun PredictiveBackScaleContainer(
  enabled: Boolean,
  onBack: () -> Unit,
  modifier: Modifier = Modifier,
  content: @Composable BoxScope.() -> Unit
) {
  var rawProgress by remember { mutableFloatStateOf(0f) }
  var swipeEdge by remember { mutableIntStateOf(BackEventCompat.EDGE_LEFT) }

  PredictiveBackHandler(enabled = enabled) { progressFlow ->
    try {
      progressFlow.collect { backEvent ->
        rawProgress = backEvent.progress.coerceIn(0f, 1f)
        swipeEdge = backEvent.swipeEdge
      }
      rawProgress = 0f
      onBack()
    } catch (e: CancellationException) {
      rawProgress = 0f
      throw e
    }
  }

  val animatedProgress by animateFloatAsState(
    targetValue = rawProgress,
    animationSpec = spring(stiffness = Spring.StiffnessHigh),
    label = "predictiveBackProgress"
  )

  val cornerRadiusDp = (animatedProgress * 28f).dp
  Box(
    modifier = modifier
      .graphicsLayer {
        val scale = 1f - (animatedProgress * 0.12f)
        scaleX = scale
        scaleY = scale
        val shiftDir = if (swipeEdge == BackEventCompat.EDGE_LEFT) 1f else -1f
        translationX = shiftDir * animatedProgress * 18.dp.toPx()
        if (animatedProgress > 0.005f) {
          shape = RoundedCornerShape(cornerRadiusDp)
          clip = true
        }
      },
    content = content
  )
}
