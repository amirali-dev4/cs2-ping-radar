package com.example.shared

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.core.model.PingStatus
import com.example.core.util.NumberFormatter
import com.example.ui.theme.LocalRadarColors
import com.example.ui.theme.numericDisplayFont
import com.example.ui.theme.pingStatusColor
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private data class StarParticle(
  val xFraction: Float,
  val yFraction: Float,
  val radiusDp: Float,
  val speedMultiplier: Float,
  val isCyan: Boolean
)

/**
 * Full-screen living aurora mesh gradient canvas with slow organic breathing motion
 * in deep purple and dark cyan tones (hardware-accelerated draw phase, zero recompositions).
 */
@Composable
fun CyberBackground(
  modifier: Modifier = Modifier,
  showParticles: Boolean = true,
  showRadarSweep: Boolean = false,
  radarSweepActive: Boolean = false,
  content: @Composable BoxScope.() -> Unit
) {
  val colors = LocalRadarColors.current
  val particles = remember {
    listOf(
      StarParticle(0.12f, 0.14f, 1.8f, 0.7f, true),
      StarParticle(0.84f, 0.09f, 2.2f, 1.1f, false),
      StarParticle(0.28f, 0.36f, 1.4f, 0.9f, false),
      StarParticle(0.71f, 0.27f, 1.9f, 0.6f, true),
      StarParticle(0.91f, 0.48f, 1.6f, 1.2f, true),
      StarParticle(0.17f, 0.62f, 2.1f, 0.8f, false),
      StarParticle(0.56f, 0.73f, 1.5f, 1.0f, true),
      StarParticle(0.41f, 0.19f, 1.3f, 0.5f, true),
      StarParticle(0.79f, 0.83f, 2.0f, 0.9f, false),
      StarParticle(0.08f, 0.88f, 1.7f, 0.75f, true),
      StarParticle(0.64f, 0.52f, 1.3f, 1.15f, false),
      StarParticle(0.33f, 0.91f, 1.6f, 0.65f, true)
    )
  }

  Box(
    modifier = modifier
      .fillMaxSize()
      .background(Brush.verticalGradient(colors.bgGradient))
  ) {
    LivingMeshGradientLayer(isDark = colors.isDark)
    if (showRadarSweep) {
      TacticalRadarSweepOverlay(isScanning = radarSweepActive)
    }
    if (showParticles) {
      StarfieldParticlesOverlay(particles = particles)
    }
    content()
  }
}

@Composable
private fun TacticalRadarSweepOverlay(isScanning: Boolean) {
  val colors = LocalRadarColors.current
  val sweepTransition = rememberInfiniteTransition(label = "bgRadarSweep")
  val sweepAngle = sweepTransition.animateFloat(
    initialValue = 0f,
    targetValue = 360f,
    animationSpec = infiniteRepeatable(
      animation = tween(
        durationMillis = if (isScanning) 2600 else 5800,
        easing = LinearEasing
      ),
      repeatMode = RepeatMode.Restart
    ),
    label = "bgRadarAngle"
  )

  Canvas(modifier = Modifier.fillMaxSize()) {
    val center = Offset(size.width * 0.5f, size.height * 0.36f)
    val maxRadius = size.maxDimension * 0.58f
    val ringAlpha = if (isScanning) {
      if (colors.isDark) 0.14f else 0.10f
    } else {
      if (colors.isDark) 0.08f else 0.06f
    }

    // Concentric tactical range rings
    listOf(0.28f, 0.52f, 0.76f, 1.0f).forEachIndexed { idx, frac ->
      drawCircle(
        color = if (idx % 2 == 0) {
          colors.accentCyan.copy(alpha = ringAlpha)
        } else {
          colors.accentPurple.copy(alpha = ringAlpha * 0.85f)
        },
        radius = maxRadius * frac,
        center = center,
        style = Stroke(width = 1.dp.toPx())
      )
    }

    // Subtle rotating radar sweep cone + leading beam line
    rotate(degrees = sweepAngle.value, pivot = center) {
      val wedgePath = Path().apply {
        moveTo(center.x, center.y)
        lineTo(center.x + maxRadius, center.y)
        arcTo(
          rect = androidx.compose.ui.geometry.Rect(
            center.x - maxRadius,
            center.y - maxRadius,
            center.x + maxRadius,
            center.y + maxRadius
          ),
          startAngleDegrees = 0f,
          sweepAngleDegrees = -42f,
          forceMoveTo = false
        )
        close()
      }
      drawPath(
        path = wedgePath,
        brush = Brush.radialGradient(
          colors = listOf(
            colors.accentCyan.copy(alpha = if (isScanning) 0.16f else 0.08f),
            colors.accentPurple.copy(alpha = if (isScanning) 0.06f else 0.025f),
            Color.Transparent
          ),
          center = center,
          radius = maxRadius
        )
      )
      drawLine(
        brush = Brush.linearGradient(
          colors = listOf(
            colors.accentCyan.copy(alpha = if (isScanning) 0.42f else 0.22f),
            Color.Transparent
          ),
          start = center,
          end = Offset(center.x + maxRadius, center.y)
        ),
        start = center,
        end = Offset(center.x + maxRadius, center.y),
        strokeWidth = 1.8.dp.toPx(),
        cap = StrokeCap.Round
      )
    }
  }
}

@Composable
private fun LivingMeshGradientLayer(isDark: Boolean) {
  val transition = rememberInfiniteTransition(label = "livingMesh")
  val driftA = transition.animateFloat(
    initialValue = 0f,
    targetValue = (2 * PI).toFloat(),
    animationSpec = infiniteRepeatable(
      animation = tween(durationMillis = 16000, easing = LinearEasing),
      repeatMode = RepeatMode.Restart
    ),
    label = "meshDriftA"
  )
  val driftB = transition.animateFloat(
    initialValue = 0f,
    targetValue = (2 * PI).toFloat(),
    animationSpec = infiniteRepeatable(
      animation = tween(durationMillis = 22000, easing = LinearEasing),
      repeatMode = RepeatMode.Restart
    ),
    label = "meshDriftB"
  )

  val purpleCore = if (isDark) Color(0xFF4C0F8F) else Color(0xFFD9C2FF)
  val cyanCore = if (isDark) Color(0xFF005B73) else Color(0xFFB5ECFF)
  val violetCore = if (isDark) Color(0xFF2B0A5E) else Color(0xFFE3D5FF)
  val tealCore = if (isDark) Color(0xFF033852) else Color(0xFFC5F7F0)
  val blobAlpha = if (isDark) 0.42f else 0.55f

  Canvas(modifier = Modifier.fillMaxSize()) {
    val w = size.width
    val h = size.height
    val a = driftA.value
    val b = driftB.value

    val p1 = Offset(
      x = w * (0.22f + 0.14f * cos(a)),
      y = h * (0.18f + 0.10f * sin(a * 0.8f))
    )
    drawCircle(
      brush = Brush.radialGradient(
        colors = listOf(purpleCore.copy(alpha = blobAlpha), Color.Transparent),
        center = p1,
        radius = w * 0.85f
      ),
      radius = w * 0.85f,
      center = p1
    )

    val p2 = Offset(
      x = w * (0.80f - 0.16f * sin(b)),
      y = h * (0.38f + 0.12f * cos(b * 0.9f))
    )
    drawCircle(
      brush = Brush.radialGradient(
        colors = listOf(cyanCore.copy(alpha = blobAlpha * 0.9f), Color.Transparent),
        center = p2,
        radius = w * 0.90f
      ),
      radius = w * 0.90f,
      center = p2
    )

    val p3 = Offset(
      x = w * (0.35f + 0.18f * sin(a + 1.6f)),
      y = h * (0.76f - 0.11f * cos(b))
    )
    drawCircle(
      brush = Brush.radialGradient(
        colors = listOf(tealCore.copy(alpha = blobAlpha * 0.85f), Color.Transparent),
        center = p3,
        radius = w * 0.82f
      ),
      radius = w * 0.82f,
      center = p3
    )

    val p4 = Offset(
      x = w * (0.74f + 0.12f * cos(b + 2.2f)),
      y = h * (0.88f + 0.08f * sin(a))
    )
    drawCircle(
      brush = Brush.radialGradient(
        colors = listOf(violetCore.copy(alpha = blobAlpha * 0.95f), Color.Transparent),
        center = p4,
        radius = w * 0.78f
      ),
      radius = w * 0.78f,
      center = p4
    )
  }
}

@Composable
private fun StarfieldParticlesOverlay(particles: List<StarParticle>) {
  val colors = LocalRadarColors.current
  val infiniteTransition = rememberInfiniteTransition(label = "particles")
  val phaseState = infiniteTransition.animateFloat(
    initialValue = 0f,
    targetValue = (2 * PI).toFloat(),
    animationSpec = infiniteRepeatable(
      animation = tween(durationMillis = 9000, easing = LinearEasing),
      repeatMode = RepeatMode.Restart
    ),
    label = "particlePhase"
  )

  Canvas(modifier = Modifier.fillMaxSize()) {
    val phase = phaseState.value
    val alphaBase = if (colors.isDark) 0.34f else 0.16f
    particles.forEachIndexed { idx, p ->
      val driftX = cos(phase * p.speedMultiplier + idx) * 14.dp.toPx()
      val driftY = sin(phase * p.speedMultiplier + idx * 0.7f) * 18.dp.toPx()
      val cx = (p.xFraction * size.width) + driftX
      val cy = (p.yFraction * size.height) + driftY
      val particleColor = if (p.isCyan) colors.accentCyan else colors.accentPurple
      drawCircle(
        color = particleColor.copy(alpha = alphaBase),
        radius = p.radiusDp.dp.toPx(),
        center = Offset(cx, cy)
      )
    }
  }
}

/**
 * Glassmorphism card with 1dp neon gradient border, optional glow shadow, shimmer, and haptic ripple.
 */
@Composable
fun GlassCard(
  modifier: Modifier = Modifier,
  cornerRadius: Dp = 20.dp,
  glowColor: Color? = null,
  enableShimmer: Boolean = false,
  elevated: Boolean = false,
  onClick: (() -> Unit)? = null,
  clickContentDescription: String? = null,
  content: @Composable BoxScope.() -> Unit
) {
  val colors = LocalRadarColors.current
  val haptics = LocalHapticFeedback.current
  val shape = RoundedCornerShape(cornerRadius)

  val shimmerOffsetState = if (enableShimmer) {
    val shimmerTransition = rememberInfiniteTransition(label = "cardShimmer")
    shimmerTransition.animateFloat(
      initialValue = -0.5f,
      targetValue = 1.5f,
      animationSpec = infiniteRepeatable(
        animation = tween(durationMillis = 2600, easing = FastOutSlowInEasing),
        repeatMode = RepeatMode.Restart
      ),
      label = "shimmerOffset"
    )
  } else {
    null
  }

  val glowModifier = if (glowColor != null) {
    Modifier.drawBehind {
      val radiusPx = cornerRadius.toPx()
      drawRoundRect(
        color = glowColor.copy(alpha = if (colors.isDark) 0.22f else 0.12f),
        topLeft = Offset(-3.dp.toPx(), 2.dp.toPx()),
        size = androidx.compose.ui.geometry.Size(
          size.width + 6.dp.toPx(),
          size.height + 6.dp.toPx()
        ),
        cornerRadius = CornerRadius(radiusPx + 4.dp.toPx(), radiusPx + 4.dp.toPx())
      )
    }
  } else {
    Modifier
  }

  val clickModifier = if (onClick != null) {
    Modifier.clickable(
      interactionSource = remember { MutableInteractionSource() },
      indication = ripple(color = colors.accentCyan),
      role = Role.Button,
      onClick = {
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        onClick()
      }
    )
  } else {
    Modifier
  }

  val semanticsModifier = if (clickContentDescription != null) {
    Modifier.semantics { contentDescription = clickContentDescription }
  } else {
    Modifier
  }

  val shimmerModifier = if (shimmerOffsetState != null) {
    Modifier.drawWithContent {
      drawContent()
      val xStart = size.width * shimmerOffsetState.value
      drawRect(
        brush = Brush.linearGradient(
          colors = listOf(
            Color.Transparent,
            colors.accentCyan.copy(alpha = if (colors.isDark) 0.14f else 0.22f),
            Color.Transparent
          ),
          start = Offset(xStart - size.width * 0.35f, 0f),
          end = Offset(xStart + size.width * 0.35f, size.height)
        )
      )
    }
  } else {
    Modifier
  }

  val noiseBrush = rememberFrostedNoiseBrush(alpha = if (colors.isDark) 0.03f else 0.02f)

  val specularBorderBrush = Brush.linearGradient(
    colors = listOf(
      Color.White.copy(alpha = if (colors.isDark) 0.22f else 0.7f),
      colors.glassBorderStart,
      colors.glassBorderEnd,
      Color.White.copy(alpha = if (colors.isDark) 0.10f else 0.35f)
    )
  )

  Box(
    modifier = modifier
      .then(glowModifier)
      .clip(shape)
      .background(if (elevated) colors.glassSurfaceElevated else colors.glassSurface)
      .drawBehind {
        drawRect(brush = noiseBrush)
      }
      .border(
        width = 1.dp,
        brush = specularBorderBrush,
        shape = shape
      )
      .then(clickModifier)
      .then(semanticsModifier)
      .then(shimmerModifier),
    content = content
  )
}

/**
 * Odometer-style animated counter displaying ping ms over 1 second, with a status-color flash
 * and spring scale pop whenever the latency updates.
 */
@Composable
fun AnimatedPingDisplay(
  pingMs: Int?,
  status: PingStatus,
  usePersianDigits: Boolean,
  modifier: Modifier = Modifier,
  fontSize: TextUnit = 26.sp,
  showUnit: Boolean = true
) {
  val colors = LocalRadarColors.current
  val targetValue = pingMs ?: 0
  val animatedPing by animateIntAsState(
    targetValue = targetValue,
    animationSpec = tween(durationMillis = 1000, easing = FastOutSlowInEasing),
    label = "pingOdometerCounter"
  )
  val baseStatusColor = pingStatusColor(status, colors.isDark)
  val animatedBaseColor by animateColorAsState(
    targetValue = baseStatusColor,
    animationSpec = tween(durationMillis = 360, easing = FastOutSlowInEasing),
    label = "pingStatusColor"
  )

  var lastCommittedPing by remember { mutableStateOf(pingMs) }
  val popScale = remember { Animatable(1f) }
  val flashAlpha = remember { Animatable(0f) }

  LaunchedEffect(pingMs) {
    if (pingMs != null && pingMs != lastCommittedPing) {
      lastCommittedPing = pingMs
      flashAlpha.snapTo(1f)
      popScale.snapTo(1f)
      popScale.animateTo(
        targetValue = 1.22f,
        animationSpec = tween(durationMillis = 140, easing = FastOutSlowInEasing)
      )
      popScale.animateTo(
        targetValue = 1f,
        animationSpec = spring(
          dampingRatio = Spring.DampingRatioMediumBouncy,
          stiffness = Spring.StiffnessMediumLow
        )
      )
    } else if (pingMs == null) {
      lastCommittedPing = null
    }
  }

  LaunchedEffect(pingMs) {
    if (pingMs != null && flashAlpha.value > 0f) {
      flashAlpha.animateTo(
        targetValue = 0f,
        animationSpec = tween(durationMillis = 680, easing = FastOutSlowInEasing)
      )
    }
  }

  val flashHighlight = lerp(
    animatedBaseColor,
    if (colors.isDark) Color.White else baseStatusColor,
    flashAlpha.value * 0.55f
  )
  val displayFont = numericDisplayFont(usePersianDigits)

  val text = when {
    status == PingStatus.PROBING -> "…"
    status == PingStatus.UNTESTED -> stringResource(R.string.ping_untested)
    pingMs == null -> stringResource(R.string.ping_timeout)
    else -> NumberFormatter.formatInt(animatedPing, usePersianDigits)
  }

  Row(
    modifier = modifier
      .animateContentSize(
        animationSpec = spring(
          dampingRatio = Spring.DampingRatioLowBouncy,
          stiffness = Spring.StiffnessMedium
        )
      )
      .drawBehind {
        if (flashAlpha.value > 0.02f) {
          drawCircle(
            color = baseStatusColor.copy(alpha = flashAlpha.value * 0.34f),
            radius = size.maxDimension * 0.72f
          )
        }
      }
      .graphicsLayer {
        val s = popScale.value
        scaleX = s
        scaleY = s
      },
    verticalAlignment = Alignment.Bottom
  ) {
    Text(
      text = text,
      color = flashHighlight,
      fontFamily = displayFont,
      fontWeight = FontWeight.Bold,
      fontSize = fontSize
    )
    if (showUnit && pingMs != null && status != PingStatus.PROBING && status != PingStatus.UNTESTED) {
      Spacer(modifier = Modifier.width(3.dp))
      Text(
        text = stringResource(R.string.unit_ms),
        color = flashHighlight.copy(alpha = 0.85f),
        style = MaterialTheme.typography.labelSmall,
        modifier = Modifier.padding(bottom = 3.dp)
      )
    }
  }
}

@Composable
fun PingStatusChip(
  status: PingStatus,
  modifier: Modifier = Modifier
) {
  val colors = LocalRadarColors.current
  val chipColor = pingStatusColor(status, colors.isDark)
  val labelRes = when (status) {
    PingStatus.OPTIMAL -> R.string.status_optimal
    PingStatus.GOOD -> R.string.status_good
    PingStatus.FAIR -> R.string.status_fair
    PingStatus.HIGH -> R.string.status_high
    PingStatus.OFFLINE -> R.string.status_offline
    PingStatus.PROBING -> R.string.status_probing
    PingStatus.UNTESTED -> R.string.ping_untested
  }

  Box(
    modifier = modifier
      .clip(RoundedCornerShape(50))
      .background(chipColor.copy(alpha = if (colors.isDark) 0.16f else 0.12f))
      .border(1.dp, chipColor.copy(alpha = 0.55f), RoundedCornerShape(50))
      .padding(horizontal = 10.dp, vertical = 4.dp),
    contentAlignment = Alignment.Center
  ) {
    Text(
      text = stringResource(labelRes),
      color = chipColor,
      style = MaterialTheme.typography.labelSmall,
      fontWeight = FontWeight.SemiBold,
      maxLines = 1
    )
  }
}

/**
 * Reusable diagonal shimmer sweep brush for ghost skeleton placeholders.
 */
@Composable
fun rememberSkeletonShimmerBrush(accent: Color? = null): Brush {
  val colors = LocalRadarColors.current
  val baseColor = accent ?: if (colors.isDark) colors.textSecondary else colors.accentCyan
  val transition = rememberInfiniteTransition(label = "skeletonShimmer")
  val shift by transition.animateFloat(
    initialValue = -0.6f,
    targetValue = 1.6f,
    animationSpec = infiniteRepeatable(
      animation = tween(durationMillis = 1350, easing = LinearEasing),
      repeatMode = RepeatMode.Restart
    ),
    label = "skeletonShimmerShift"
  )
  val dim = baseColor.copy(alpha = if (colors.isDark) 0.14f else 0.12f)
  val bright = colors.accentCyan.copy(alpha = if (colors.isDark) 0.36f else 0.28f)
  return Brush.linearGradient(
    colors = listOf(dim, bright, dim),
    start = Offset(shift * 420f - 180f, 0f),
    end = Offset(shift * 420f + 180f, 180f)
  )
}

/**
 * Glass shimmer skeleton row shown while initial server list or probe is loading.
 */
@Composable
fun GlassSkeletonRow(modifier: Modifier = Modifier) {
  val colors = LocalRadarColors.current
  val shimmer = rememberSkeletonShimmerBrush()

  GlassCard(modifier = modifier.fillMaxWidth(), cornerRadius = 20.dp) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(16.dp),
      verticalAlignment = Alignment.CenterVertically
    ) {
      Box(
        modifier = Modifier
          .size(38.dp)
          .clip(CircleShape)
          .background(shimmer)
      )
      Spacer(modifier = Modifier.width(12.dp))
      Column(modifier = Modifier.weight(1f)) {
        Box(
          modifier = Modifier
            .fillMaxWidth(0.55f)
            .height(14.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(shimmer)
        )
        Spacer(modifier = Modifier.height(8.dp))
        Box(
          modifier = Modifier
            .fillMaxWidth(0.8f)
            .height(8.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(rememberSkeletonShimmerBrush(colors.accentPurple))
        )
      }
      Spacer(modifier = Modifier.width(12.dp))
      Box(
        modifier = Modifier
          .width(56.dp)
          .height(26.dp)
          .clip(RoundedCornerShape(12.dp))
          .background(shimmer)
      )
    }
  }
}

/**
 * Square Bento shimmer skeleton tile for 1-column Bento grid placeholders.
 */
@Composable
fun BentoSkeletonTile(modifier: Modifier = Modifier) {
  val colors = LocalRadarColors.current
  val shimmer = rememberSkeletonShimmerBrush()
  val purpleShimmer = rememberSkeletonShimmerBrush(colors.accentPurple)

  GlassCard(
    modifier = modifier
      .fillMaxWidth()
      .height(152.dp),
    cornerRadius = 20.dp
  ) {
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(14.dp),
      verticalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
      ) {
        Box(
          modifier = Modifier
            .size(30.dp)
            .clip(CircleShape)
            .background(shimmer)
        )
        Box(
          modifier = Modifier
            .width(52.dp)
            .height(20.dp)
            .clip(RoundedCornerShape(50))
            .background(purpleShimmer)
        )
      }
      Column {
        Box(
          modifier = Modifier
            .fillMaxWidth(0.72f)
            .height(13.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(shimmer)
        )
        Spacer(modifier = Modifier.height(6.dp))
        Box(
          modifier = Modifier
            .fillMaxWidth(0.4f)
            .height(10.dp)
            .clip(RoundedCornerShape(5.dp))
            .background(purpleShimmer)
        )
      }
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .height(6.dp)
          .clip(CircleShape)
          .background(shimmer)
      )
    }
  }
}

/**
 * Animated neon radar crosshair emblem used in Splash and TopBar.
 */
@Composable
fun RadarLogoEmblem(
  size: Dp = 40.dp,
  animated: Boolean = true,
  modifier: Modifier = Modifier
) {
  val colors = LocalRadarColors.current
  val sweepAngleState = if (animated) {
    val transition = rememberInfiniteTransition(label = "radarEmblem")
    transition.animateFloat(
      initialValue = 0f,
      targetValue = 360f,
      animationSpec = infiniteRepeatable(
        animation = tween(durationMillis = 3200, easing = LinearEasing),
        repeatMode = RepeatMode.Restart
      ),
      label = "radarSweep"
    )
  } else {
    null
  }

  val logoDesc = stringResource(R.string.cd_radar_logo)
  Canvas(
    modifier = modifier
      .size(size)
      .semantics { contentDescription = logoDesc }
  ) {
    val radius = this.size.minDimension / 2f
    val center = Offset(this.size.width / 2f, this.size.height / 2f)

    drawCircle(
      color = colors.accentPurple.copy(alpha = 0.22f),
      radius = radius
    )
    drawCircle(
      color = colors.accentCyan,
      radius = radius * 0.88f,
      style = Stroke(width = 2.dp.toPx())
    )
    drawCircle(
      color = colors.accentPurple.copy(alpha = 0.7f),
      radius = radius * 0.54f,
      style = Stroke(width = 1.5.dp.toPx())
    )

    // Crosshair lines
    drawLine(
      color = colors.accentCyan.copy(alpha = 0.7f),
      start = Offset(center.x - radius * 0.9f, center.y),
      end = Offset(center.x + radius * 0.9f, center.y),
      strokeWidth = 1.2.dp.toPx()
    )
    drawLine(
      color = colors.accentCyan.copy(alpha = 0.7f),
      start = Offset(center.x, center.y - radius * 0.9f),
      end = Offset(center.x, center.y + radius * 0.9f),
      strokeWidth = 1.2.dp.toPx()
    )

    if (sweepAngleState != null) {
      rotate(degrees = sweepAngleState.value, pivot = center) {
        val wedgePath = Path().apply {
          moveTo(center.x, center.y)
          lineTo(center.x + radius * 0.85f, center.y)
          arcTo(
            rect = androidx.compose.ui.geometry.Rect(
              center.x - radius * 0.85f,
              center.y - radius * 0.85f,
              center.x + radius * 0.85f,
              center.y + radius * 0.85f
            ),
            startAngleDegrees = 0f,
            sweepAngleDegrees = -50f,
            forceMoveTo = false
          )
          close()
        }
        drawPath(
          path = wedgePath,
          brush = Brush.radialGradient(
            colors = listOf(
              colors.accentCyan.copy(alpha = 0.45f),
              colors.accentCyan.copy(alpha = 0.05f)
            ),
            center = center,
            radius = radius * 0.85f
          )
        )
        drawLine(
          color = colors.accentGreen,
          start = center,
          end = Offset(center.x + radius * 0.85f, center.y),
          strokeWidth = 2.dp.toPx(),
          cap = StrokeCap.Round
        )
      }
    }

    drawCircle(
      color = colors.accentCyan,
      radius = radius * 0.14f,
      center = center
    )
  }
}
