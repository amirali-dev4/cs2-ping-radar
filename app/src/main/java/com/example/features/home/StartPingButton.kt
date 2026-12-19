package com.example.features.home

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.shared.rememberRadarHaptics
import com.example.ui.theme.LocalRadarColors
import kotlinx.coroutines.delay
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Rive-like 4-state tactile button state machine for triggering UDP SDR scans:
 * - IDLE: Elevated neon capsule with physical 3D depth lip.
 * - HOVER: Subtle levitation, intensified specular glow & border sheen.
 * - SCANNING: Pressed-in depth with continuous concentric neon radar pulse rings emanating outward.
 * - SUCCESS: Spring-bounced emerald-cyan confirmation state with animated check before settling to IDLE.
 */
enum class ScanButtonState {
  IDLE,
  HOVER,
  SCANNING,
  SUCCESS
}

@Composable
fun StartPingActionButton(
  isScanning: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier
) {
  val colors = LocalRadarColors.current
  val radarHaptics = rememberRadarHaptics()
  val interactionSource = remember { MutableInteractionSource() }
  val isPressed by interactionSource.collectIsPressedAsState()
  val isHovered by interactionSource.collectIsHoveredAsState()

  var wasScanning by remember { mutableStateOf(isScanning) }
  var showSuccessBurst by remember { mutableStateOf(false) }
  val burstScale = remember { Animatable(1f) }
  val successRipple = remember { Animatable(0f) }

  LaunchedEffect(isScanning) {
    if (isScanning) {
      wasScanning = true
      showSuccessBurst = false
      successRipple.snapTo(0f)
      burstScale.animateTo(
        targetValue = 0.94f,
        animationSpec = spring(
          dampingRatio = Spring.DampingRatioLowBouncy,
          stiffness = Spring.StiffnessMedium
        )
      )
      burstScale.animateTo(
        targetValue = 1.0f,
        animationSpec = spring(
          dampingRatio = Spring.DampingRatioLowBouncy,
          stiffness = Spring.StiffnessMedium
        )
      )
    } else if (wasScanning) {
      wasScanning = false
      showSuccessBurst = true
      radarHaptics.successPattern()
      burstScale.snapTo(1.13f)
      burstScale.animateTo(
        targetValue = 1f,
        animationSpec = spring(
          dampingRatio = Spring.DampingRatioLowBouncy,
          stiffness = Spring.StiffnessMedium
        )
      )
      successRipple.snapTo(0f)
      successRipple.animateTo(
        targetValue = 1f,
        animationSpec = spring(
          dampingRatio = Spring.DampingRatioNoBouncy,
          stiffness = Spring.StiffnessVeryLow
        )
      )
      delay(1500)
      showSuccessBurst = false
    }
  }

  val buttonState = when {
    isScanning -> ScanButtonState.SCANNING
    showSuccessBurst -> ScanButtonState.SUCCESS
    isHovered -> ScanButtonState.HOVER
    else -> ScanButtonState.IDLE
  }

  // Trigger tactile release pop when user releases finger from button
  var prevPressed by remember { mutableStateOf(false) }
  LaunchedEffect(isPressed) {
    if (prevPressed && !isPressed) {
      radarHaptics.releasePop()
    }
    prevPressed = isPressed
  }

  // Expressive M3 spring physics: medium stiffness, low damping for crisp bouncy feel
  val pressScaleX by animateFloatAsState(
    targetValue = when {
      isPressed -> 1.045f // physical squish outward on press
      buttonState == ScanButtonState.HOVER -> 1.035f
      else -> 1f
    },
    animationSpec = spring(
      dampingRatio = Spring.DampingRatioLowBouncy,
      stiffness = Spring.StiffnessMedium
    ),
    label = "btnSquishX"
  )
  val pressScaleY by animateFloatAsState(
    targetValue = when {
      isPressed -> 0.90f // physical squish down on press
      buttonState == ScanButtonState.HOVER -> 1.035f
      else -> 1f
    },
    animationSpec = spring(
      dampingRatio = Spring.DampingRatioLowBouncy,
      stiffness = Spring.StiffnessMedium
    ),
    label = "btnSquishY"
  )
  val depthOffsetDp by animateDpAsState(
    targetValue = when {
      isPressed -> 1.5.dp
      buttonState == ScanButtonState.SCANNING -> 2.5.dp
      buttonState == ScanButtonState.HOVER -> 7.dp
      else -> 5.5.dp
    },
    animationSpec = spring(
      dampingRatio = Spring.DampingRatioLowBouncy,
      stiffness = Spring.StiffnessMedium
    ),
    label = "btnPhysicalDepth"
  )
  val capTranslateYDdp by animateDpAsState(
    targetValue = when {
      isPressed -> 4.dp
      buttonState == ScanButtonState.SCANNING -> 2.5.dp
      buttonState == ScanButtonState.HOVER -> (-2).dp
      else -> 0.dp
    },
    animationSpec = spring(
      dampingRatio = Spring.DampingRatioLowBouncy,
      stiffness = Spring.StiffnessMedium
    ),
    label = "btnCapTravel"
  )

  val borderColor by animateColorAsState(
    targetValue = when (buttonState) {
      ScanButtonState.IDLE -> Color.White.copy(alpha = 0.34f)
      ScanButtonState.HOVER -> Color.White.copy(alpha = 0.68f)
      ScanButtonState.SCANNING -> colors.accentCyan.copy(alpha = 0.92f)
      ScanButtonState.SUCCESS -> colors.accentGreen.copy(alpha = 0.95f)
    },
    animationSpec = spring(
      dampingRatio = Spring.DampingRatioLowBouncy,
      stiffness = Spring.StiffnessMedium
    ),
    label = "btnBorderColor"
  )

  val lipColor by animateColorAsState(
    targetValue = when (buttonState) {
      ScanButtonState.IDLE -> Color(0xFF007D82)
      ScanButtonState.HOVER -> Color(0xFF00A8AD)
      ScanButtonState.SCANNING -> Color(0xFF04253B)
      ScanButtonState.SUCCESS -> Color(0xFF007D53)
    },
    animationSpec = spring(
      dampingRatio = Spring.DampingRatioLowBouncy,
      stiffness = Spring.StiffnessMedium
    ),
    label = "btnLipColor"
  )

  val contentTint by animateColorAsState(
    targetValue = when (buttonState) {
      ScanButtonState.SCANNING -> colors.accentCyan
      ScanButtonState.IDLE, ScanButtonState.HOVER, ScanButtonState.SUCCESS ->
        if (colors.isDark) Color(0xFF00141A) else Color.White
    },
    animationSpec = spring(
      dampingRatio = Spring.DampingRatioLowBouncy,
      stiffness = Spring.StiffnessMedium
    ),
    label = "btnContentTint"
  )

  val pulsePhaseState = if (buttonState == ScanButtonState.SCANNING) {
    val pulseTransition = rememberInfiniteTransition(label = "radarStartButtonPulse")
    pulseTransition.animateFloat(
      initialValue = 0f,
      targetValue = 1f,
      animationSpec = infiniteRepeatable(
        animation = tween(durationMillis = 1850, easing = LinearEasing),
        repeatMode = RepeatMode.Restart
      ),
      label = "radarPulsePhase"
    )
  } else {
    null
  }

  val idleFillBrush = remember(colors.accentCyan, colors.accentGreen) {
    Brush.horizontalGradient(
      listOf(colors.accentCyan, colors.accentGreen.copy(alpha = 0.92f))
    )
  }
  val hoverFillBrush = remember(colors.accentCyan, colors.accentGreen) {
    Brush.horizontalGradient(
      listOf(Color(0xFF3BF8FF), colors.accentGreen)
    )
  }
  val scanningFillBrush = remember(colors.isDark) {
    Brush.horizontalGradient(
      if (colors.isDark) {
        listOf(Color(0xFF081B2C), Color(0xFF102844))
      } else {
        listOf(Color(0xFF09314D), Color(0xFF0E4166))
      }
    )
  }
  val successFillBrush = remember(colors.accentGreen, colors.accentCyan) {
    Brush.horizontalGradient(
      listOf(colors.accentGreen, colors.accentCyan)
    )
  }

  val cyanNeon = colors.accentCyan
  val greenNeon = colors.accentGreen

  Box(
    modifier = modifier
      .graphicsLayer {
        val sx = burstScale.value * pressScaleX
        val sy = burstScale.value * pressScaleY
        scaleX = sx
        scaleY = sy
      },
    contentAlignment = Alignment.Center
  ) {
    // 1. Expanding continuous concentric radar pulse rings emanating from the button during SCANNING
    AnimatedVisibility(
      visible = buttonState == ScanButtonState.SCANNING,
      modifier = Modifier.matchParentSize(),
      enter = fadeIn(spring(stiffness = Spring.StiffnessMedium)) +
        scaleIn(
          initialScale = 0.7f,
          animationSpec = spring(
            dampingRatio = Spring.DampingRatioLowBouncy,
            stiffness = Spring.StiffnessMedium
          )
        ),
      exit = fadeOut(spring(stiffness = Spring.StiffnessMedium)) +
        scaleOut(
          targetScale = 0.8f,
          animationSpec = spring(stiffness = Spring.StiffnessMedium)
        )
    ) {
      Canvas(modifier = Modifier.matchParentSize()) {
        val phase = pulsePhaseState?.value ?: 0f
        val center = Offset(size.width * 0.5f, size.height * 0.5f)
        val minR = size.height * 0.48f
        val maxR = size.width * 0.88f
        val ringCount = 3
        for (i in 0 until ringCount) {
          val wave = (phase + i.toFloat() / ringCount) % 1f
          val eased = 1f - (1f - wave) * (1f - wave)
          val radius = minR + (maxR - minR) * eased
          val alpha = ((1f - wave).toDouble().pow(1.45)).toFloat() * 0.78f
          val strokePx = (2.8.dp.toPx() * (1f - wave * 0.55f)).coerceAtLeast(1.dp.toPx())
          val ringColor = if (i % 2 == 0) cyanNeon else greenNeon
          drawCircle(
            color = ringColor.copy(alpha = alpha),
            radius = radius,
            center = center,
            style = Stroke(width = strokePx)
          )
        }
      }
    }

    // 2. Celebratory outward shockwave ring on SUCCESS state
    AnimatedVisibility(
      visible = buttonState == ScanButtonState.SUCCESS,
      modifier = Modifier.matchParentSize(),
      enter = fadeIn(spring(stiffness = Spring.StiffnessMedium)),
      exit = fadeOut(spring(stiffness = Spring.StiffnessLow))
    ) {
      Canvas(modifier = Modifier.matchParentSize()) {
        val t = successRipple.value.coerceIn(0f, 1f)
        if (t > 0.01f && t < 0.99f) {
          val center = Offset(size.width * 0.5f, size.height * 0.5f)
          val radius = size.height * 0.48f + (size.width * 0.76f) * t
          drawCircle(
            color = greenNeon.copy(alpha = (1f - t) * 0.8f),
            radius = radius,
            center = center,
            style = Stroke(width = (3.2.dp.toPx() * (1f - t)).coerceAtLeast(1.dp.toPx()))
          )
        }
      }
    }

    // 3. Physical 3D depth lip & clickable button cap
    Box(
      modifier = Modifier
        .drawBehind {
          val depthPx = depthOffsetDp.toPx()
          val glowAlpha = when (buttonState) {
            ScanButtonState.HOVER -> 0.42f
            ScanButtonState.SCANNING -> 0.34f
            ScanButtonState.SUCCESS -> 0.46f
            ScanButtonState.IDLE -> 0.28f
          }
          val glowColor = if (buttonState == ScanButtonState.SUCCESS) greenNeon else cyanNeon
          // Soft ambient floor glow under the physical button
          drawRoundRect(
            color = glowColor.copy(alpha = glowAlpha),
            topLeft = Offset(-4.dp.toPx(), depthPx + 1.dp.toPx()),
            size = Size(size.width + 8.dp.toPx(), size.height + 6.dp.toPx()),
            cornerRadius = CornerRadius(size.height / 2f, size.height / 2f)
          )
          // Solid tactile 3D bottom lip slab
          drawRoundRect(
            color = lipColor,
            topLeft = Offset(0f, depthPx),
            size = Size(size.width, size.height),
            cornerRadius = CornerRadius(size.height / 2f, size.height / 2f)
          )
        }
    ) {
      val activeFill = when (buttonState) {
        ScanButtonState.IDLE -> idleFillBrush
        ScanButtonState.HOVER -> hoverFillBrush
        ScanButtonState.SCANNING -> scanningFillBrush
        ScanButtonState.SUCCESS -> successFillBrush
      }

      Box(
        modifier = Modifier
          .offset { IntOffset(0, capTranslateYDdp.toPx().roundToInt()) }
          .minimumInteractiveComponentSize()
          .clip(RoundedCornerShape(50))
          .background(activeFill)
          .drawBehind {
            // Subtle top glass bevel reflection inside the button cap
            drawRoundRect(
              brush = Brush.verticalGradient(
                colors = listOf(Color.White.copy(alpha = 0.28f), Color.Transparent),
                startY = 0f,
                endY = size.height * 0.48f
              ),
              cornerRadius = CornerRadius(size.height / 2f, size.height / 2f)
            )
          }
          .border(
            width = if (buttonState == ScanButtonState.SCANNING || buttonState == ScanButtonState.HOVER) 1.6.dp else 1.2.dp,
            color = borderColor,
            shape = RoundedCornerShape(50)
          )
          .clickable(
            interactionSource = interactionSource,
            indication = ripple(color = Color.White),
            role = Role.Button,
            onClick = {
              radarHaptics.heavyThud()
              onClick()
            }
          )
          .padding(horizontal = 24.dp, vertical = 14.dp)
          .testTag("start_ping_test_fab"),
        contentAlignment = Alignment.Center
      ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          AnimatedContent(
            targetState = buttonState,
            transitionSpec = {
              (fadeIn(spring(stiffness = Spring.StiffnessMedium)) +
                scaleIn(
                  initialScale = 0.65f,
                  animationSpec = spring(
                    dampingRatio = Spring.DampingRatioLowBouncy,
                    stiffness = Spring.StiffnessMedium
                  )
                )) togetherWith
                (fadeOut(spring(stiffness = Spring.StiffnessMedium)) +
                  scaleOut(targetScale = 0.65f))
            },
            label = "riveBtnIconState"
          ) { state ->
            when (state) {
              ScanButtonState.SCANNING -> Canvas(modifier = Modifier.size(20.dp)) {
                val c = Offset(size.width * 0.5f, size.height * 0.5f)
                val maxRadius = size.minDimension * 0.48f
                val w1 = pulsePhaseState?.value ?: 0f
                val w2 = (w1 + 0.5f) % 1f
                drawCircle(
                  color = cyanNeon.copy(alpha = (1f - w1) * 0.92f),
                  radius = maxRadius * w1,
                  center = c,
                  style = Stroke(width = 1.6.dp.toPx())
                )
                drawCircle(
                  color = greenNeon.copy(alpha = (1f - w2) * 0.88f),
                  radius = maxRadius * w2,
                  center = c,
                  style = Stroke(width = 1.6.dp.toPx())
                )
                drawCircle(
                  color = cyanNeon,
                  radius = 3.dp.toPx(),
                  center = c
                )
              }
              ScanButtonState.SUCCESS -> Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = null,
                tint = contentTint,
                modifier = Modifier.size(20.dp)
              )
              ScanButtonState.IDLE, ScanButtonState.HOVER -> Icon(
                imageVector = Icons.Rounded.Radar,
                contentDescription = null,
                tint = contentTint,
                modifier = Modifier.size(20.dp)
              )
            }
          }
          Spacer(modifier = Modifier.width(9.dp))
          AnimatedContent(
            targetState = buttonState,
            transitionSpec = {
              fadeIn(spring(stiffness = Spring.StiffnessMedium)) togetherWith
                fadeOut(spring(stiffness = Spring.StiffnessMedium))
            },
            label = "riveBtnLabelState"
          ) { state ->
            Text(
              text = stringResource(
                when (state) {
                  ScanButtonState.SCANNING -> R.string.home_scanning_button
                  ScanButtonState.SUCCESS -> R.string.home_scan_complete
                  ScanButtonState.IDLE, ScanButtonState.HOVER -> R.string.home_start_ping_test
                }
              ),
              color = contentTint,
              style = MaterialTheme.typography.labelLarge,
              fontWeight = FontWeight.Bold
            )
          }
        }
      }
    }
  }
}
