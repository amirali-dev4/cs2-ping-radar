package com.example.features.splash

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.shared.CyberBackground
import com.example.shared.GlassCard
import com.example.shared.RadarLogoEmblem
import com.example.ui.theme.LocalRadarColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.sin

@Composable
fun SplashScreen(
  onboardingCompleted: Boolean,
  isReady: Boolean,
  onNavigateNext: (showOnboarding: Boolean) -> Unit
) {
  val colors = LocalRadarColors.current
  val pulseTransition = rememberInfiniteTransition(label = "splashPulse")
  val scale by pulseTransition.animateFloat(
    initialValue = 0.94f,
    targetValue = 1.07f,
    animationSpec = infiniteRepeatable(
      animation = tween(900, easing = FastOutSlowInEasing),
      repeatMode = RepeatMode.Reverse
    ),
    label = "logoScale"
  )

  LaunchedEffect(isReady, onboardingCompleted) {
    if (isReady) {
      delay(1350L)
      onNavigateNext(!onboardingCompleted)
    }
  }

  CyberBackground {
    Column(
      modifier = Modifier
        .fillMaxSize()
        .safeDrawingPadding()
        .padding(32.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.Center
    ) {
      Box(
        modifier = Modifier
          .size(160.dp)
          .scale(scale),
        contentAlignment = Alignment.Center
      ) {
        RadarLogoEmblem(size = 136.dp, animated = true)
      }

      Spacer(modifier = Modifier.height(28.dp))

      Text(
        text = stringResource(R.string.app_name),
        style = MaterialTheme.typography.headlineMedium,
        fontWeight = FontWeight.Bold,
        color = colors.textPrimary,
        textAlign = TextAlign.Center
      )

      Spacer(modifier = Modifier.height(8.dp))

      Text(
        text = stringResource(R.string.splash_initializing),
        style = MaterialTheme.typography.bodyMedium,
        color = colors.accentCyan,
        textAlign = TextAlign.Center
      )
    }
  }
}

@Composable
fun OnboardingScreen(
  onFinishOnboarding: () -> Unit
) {
  val colors = LocalRadarColors.current
  val pagerState = rememberPagerState(pageCount = { 3 })
  val scope = rememberCoroutineScope()

  val titles = listOf(
    R.string.onboarding_title_1,
    R.string.onboarding_title_2,
    R.string.onboarding_title_3
  )
  val descriptions = listOf(
    R.string.onboarding_desc_1,
    R.string.onboarding_desc_2,
    R.string.onboarding_desc_3
  )

  CyberBackground {
    Column(
      modifier = Modifier
        .fillMaxSize()
        .safeDrawingPadding()
        .widthIn(max = 600.dp)
        .align(Alignment.Center)
        .padding(horizontal = 24.dp, vertical = 16.dp),
      horizontalAlignment = Alignment.CenterHorizontally
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End
      ) {
        TextButton(
          onClick = onFinishOnboarding,
          modifier = Modifier.testTag("onboarding_skip_button")
        ) {
          Text(
            text = stringResource(R.string.onboarding_skip),
            color = colors.textSecondary,
            style = MaterialTheme.typography.labelLarge
          )
        }
      }

      HorizontalPager(
        state = pagerState,
        modifier = Modifier
          .weight(1f)
          .fillMaxWidth()
      ) { page ->
        Column(
          modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 8.dp),
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.Center
        ) {
          GlassCard(
            modifier = Modifier
              .fillMaxWidth()
              .height(250.dp),
            glowColor = if (page % 2 == 0) colors.accentCyan else colors.accentPurple,
            elevated = true
          ) {
            OnboardingVectorStage(page = page)
          }

          Spacer(modifier = Modifier.height(32.dp))

          Text(
            text = stringResource(titles[page]),
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            color = colors.textPrimary,
            textAlign = TextAlign.Center
          )

          Spacer(modifier = Modifier.height(14.dp))

          Text(
            text = stringResource(descriptions[page]),
            style = MaterialTheme.typography.bodyLarge,
            color = colors.textSecondary,
            textAlign = TextAlign.Center
          )
        }
      }

      // Page indicator dots
      Row(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(vertical = 20.dp)
      ) {
        repeat(3) { index ->
          val active = pagerState.currentPage == index
          Box(
            modifier = Modifier
              .height(8.dp)
              .width(if (active) 28.dp else 8.dp)
              .clip(CircleShape)
              .background(
                if (active) colors.accentCyan else colors.textSecondary.copy(alpha = 0.35f)
              )
          )
        }
      }

      val isLastPage = pagerState.currentPage == 2
      Button(
        onClick = {
          if (isLastPage) {
            onFinishOnboarding()
          } else {
            scope.launch {
              pagerState.animateScrollToPage(pagerState.currentPage + 1)
            }
          }
        },
        modifier = Modifier
          .fillMaxWidth()
          .height(54.dp)
          .testTag("onboarding_next_button"),
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(
          containerColor = colors.accentCyan,
          contentColor = if (colors.isDark) androidx.compose.ui.graphics.Color(0xFF00141A) else androidx.compose.ui.graphics.Color.White
        )
      ) {
        Text(
          text = stringResource(
            if (isLastPage) R.string.onboarding_get_started else R.string.onboarding_next
          ),
          style = MaterialTheme.typography.titleMedium,
          fontWeight = FontWeight.Bold
        )
      }
      Spacer(modifier = Modifier.height(12.dp))
    }
  }
}

@Composable
private fun OnboardingVectorStage(page: Int) {
  val colors = LocalRadarColors.current
  val transition = rememberInfiniteTransition(label = "onboardingArt")
  val phase by transition.animateFloat(
    initialValue = 0f,
    targetValue = 1f,
    animationSpec = infiniteRepeatable(
      animation = tween(durationMillis = 3000, easing = LinearEasing),
      repeatMode = RepeatMode.Restart
    ),
    label = "onboardingPhase"
  )

  Canvas(modifier = Modifier.fillMaxSize().padding(24.dp)) {
    val cx = size.width / 2f
    val cy = size.height / 2f
    val minDim = size.minDimension

    when (page) {
      0 -> {
        // Rotating neon globe & radar rings
        listOf(0.42f, 0.30f, 0.18f).forEachIndexed { i, factor ->
          drawCircle(
            color = if (i == 0) colors.accentCyan else colors.accentPurple.copy(alpha = 0.7f),
            radius = minDim * factor,
            center = Offset(cx, cy),
            style = Stroke(width = 2.dp.toPx())
          )
        }
        rotate(degrees = phase * 360f, pivot = Offset(cx, cy)) {
          drawLine(
            color = colors.accentGreen,
            start = Offset(cx, cy),
            end = Offset(cx + minDim * 0.42f, cy),
            strokeWidth = 3.dp.toPx(),
            cap = StrokeCap.Round
          )
          drawCircle(
            color = colors.accentGreen,
            radius = 6.dp.toPx(),
            center = Offset(cx + minDim * 0.30f, cy - minDim * 0.12f)
          )
        }
        drawCircle(
          color = colors.accentCyan,
          radius = 7.dp.toPx(),
          center = Offset(cx - minDim * 0.22f, cy + minDim * 0.16f)
        )
      }
      1 -> {
        // Multi-probe latency waveform
        val wavePath = Path()
        val steps = 40
        for (i in 0..steps) {
          val x = (i.toFloat() / steps) * size.width
          val angle = (i.toFloat() / steps) * 4f * PI.toFloat() + phase * 2f * PI.toFloat()
          val amp = sin(angle) * (size.height * 0.22f)
          val y = cy + amp
          if (i == 0) wavePath.moveTo(x, y) else wavePath.lineTo(x, y)
        }
        drawPath(
          path = wavePath,
          brush = Brush.horizontalGradient(listOf(colors.accentCyan, colors.accentPurple, colors.accentGreen)),
          style = Stroke(width = 3.5.dp.toPx(), cap = StrokeCap.Round)
        )
        // Server node pulses
        listOf(0.2f, 0.5f, 0.8f).forEachIndexed { idx, xFrac ->
          val nodeX = size.width * xFrac
          val pulseR = 10.dp.toPx() + ((phase + idx * 0.3f) % 1f) * 14.dp.toPx()
          drawCircle(
            color = colors.accentCyan.copy(alpha = 0.45f),
            radius = pulseR,
            center = Offset(nodeX, cy),
            style = Stroke(width = 1.5.dp.toPx())
          )
          drawCircle(
            color = colors.accentGreen,
            radius = 5.dp.toPx(),
            center = Offset(nodeX, cy)
          )
        }
      }
      else -> {
        // Live world arc & 24h telemetry curve
        val origin = Offset(size.width * 0.2f, size.height * 0.72f)
        val dest = Offset(size.width * 0.82f, size.height * 0.26f)
        val ctrl = Offset(size.width * 0.48f, size.height * 0.08f)
        val arcPath = Path().apply {
          moveTo(origin.x, origin.y)
          quadraticTo(ctrl.x, ctrl.y, dest.x, dest.y)
        }
        drawPath(
          path = arcPath,
          brush = Brush.linearGradient(listOf(colors.accentPurple, colors.accentCyan, colors.accentGreen)),
          style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
        )
        // Moving packet dot along quadratic curve
        val t = phase
        val omt = 1f - t
        val dotX = omt * omt * origin.x + 2 * omt * t * ctrl.x + t * t * dest.x
        val dotY = omt * omt * origin.y + 2 * omt * t * ctrl.y + t * t * dest.y
        drawCircle(color = colors.accentCyan, radius = 6.dp.toPx(), center = Offset(dotX, dotY))
        drawCircle(color = colors.accentPurple, radius = 8.dp.toPx(), center = origin)
        drawCircle(color = colors.accentGreen, radius = 9.dp.toPx(), center = dest)
      }
    }
  }
}
