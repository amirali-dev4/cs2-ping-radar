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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.ui.theme.LocalRadarColors
import kotlinx.coroutines.CancellationException
import kotlin.math.abs

/**
 * Generates a lightweight 64x64 tiled noise texture once for realistic frosted glass refraction.
 */
@Composable
fun rememberFrostedNoiseBrush(alpha: Float): Brush {
  val colors = LocalRadarColors.current
  val tileBitmap = remember(colors.isDark, alpha) {
    val size = 64
    val bitmap = ImageBitmap(size, size, ImageBitmapConfig.Argb8888)
    val canvas = androidx.compose.ui.graphics.Canvas(bitmap)
    val paint = androidx.compose.ui.graphics.Paint()
    var seed = 0x5F3759DF
    for (y in 0 until size step 2) {
      for (x in 0 until size step 2) {
        seed = (seed * 1664525 + 1013904223)
        val lum = (abs(seed) % 255) / 255f
        val tint = if (lum > 0.5f) Color.White else Color.Black
        paint.color = tint.copy(alpha = alpha * (0.35f + lum * 0.65f))
        canvas.drawRect(
          x.toFloat(),
          y.toFloat(),
          (x + 2).toFloat(),
          (y + 2).toFloat(),
          paint
        )
      }
    }
    bitmap
  }
  return remember(tileBitmap) {
    ShaderBrush(ImageShader(tileBitmap, TileMode.Repeated, TileMode.Repeated))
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

  val backdropColors = if (colors.isDark) {
    listOf(
      Color(0xD4121636),
      Color(0xBE0A0D22),
      Color(0xCC0D122C)
    )
  } else {
    listOf(
      Color(0xEAFFFFFF),
      Color(0xDCF2F7FF),
      Color(0xE8F7FAFF)
    )
  }

  val specularSheen = if (colors.isDark) {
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

  val borderBrush = Brush.linearGradient(
    colors = listOf(
      Color.White.copy(alpha = if (colors.isDark) 0.24f else 0.75f),
      (accentGlow ?: colors.accentCyan).copy(alpha = if (colors.isDark) 0.28f else 0.22f),
      Color.White.copy(alpha = if (colors.isDark) 0.10f else 0.35f)
    ),
    start = Offset.Zero,
    end = Offset(600f, 400f)
  )

  val glowMod = if (accentGlow != null) {
    Modifier.drawBehind {
      val r = cornerRadiusForGlow.toPx()
      drawRoundRect(
        color = accentGlow.copy(alpha = if (colors.isDark) 0.20f else 0.12f),
        topLeft = Offset(-3.dp.toPx(), 2.dp.toPx()),
        size = Size(size.width + 6.dp.toPx(), size.height + 6.dp.toPx()),
        cornerRadius = CornerRadius(r + 3.dp.toPx(), r + 3.dp.toPx())
      )
    }
  } else {
    Modifier
  }

  val clickMod = if (onClick != null) {
    Modifier.clickable(
      interactionSource = remember { MutableInteractionSource() },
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
      .then(glowMod)
      .clip(shape)
      .background(Brush.verticalGradient(backdropColors))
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
