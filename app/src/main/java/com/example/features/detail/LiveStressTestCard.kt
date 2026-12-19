package com.example.features.detail

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.model.MeasurementCapability
import com.example.core.model.MeasurementState
import com.example.core.model.StressTestUiState
import com.example.core.util.NumberFormatter
import com.example.shared.GlassCard
import com.example.ui.theme.LocalRadarColors

/**
 * Interactive 20-second stability & spike test card.
 * Only enabled when the active measurement provider explicitly advertises
 * [MeasurementCapability.supportsTimeSeriesSampling].
 */
@Composable
fun LiveStressTestCard(
  stressState: StressTestUiState,
  usePersianDigits: Boolean,
  onStart: () -> Unit,
  onStop: () -> Unit,
  measurementCapability: MeasurementCapability? = null,
  modifier: Modifier = Modifier
) {
  val colors = LocalRadarColors.current
  val samples = stressState.samples
  val timeSeriesUnsupported = measurementCapability != null &&
    measurementCapability.available &&
    !measurementCapability.supportsTimeSeriesSampling
  val providerUnavailable = measurementCapability != null && !measurementCapability.available
  val isUnavailable = (providerUnavailable || timeSeriesUnsupported ||
    stressState.availabilityState == MeasurementState.UNAVAILABLE) &&
    !stressState.isRunning &&
    samples.isEmpty()

  GlassCard(
    modifier = modifier
      .fillMaxWidth()
      .testTag("live_stress_test_card"),
    glowColor = if (stressState.isRunning) colors.accentCyan else null
  ) {
    Column(modifier = Modifier.padding(18.dp)) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
              modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(colors.accentPurple.copy(alpha = 0.22f))
                .padding(horizontal = 8.dp, vertical = 3.dp)
            ) {
              Text(
                text = stringResource(R.string.stress_badge),
                style = MaterialTheme.typography.labelSmall,
                color = colors.accentPurple,
                fontWeight = FontWeight.Bold
              )
            }
            if (stressState.isRunning || stressState.isCompleted) {
              Spacer(modifier = Modifier.width(8.dp))
              Text(
                text = "${
                  NumberFormatter.formatInt(stressState.elapsedSec, usePersianDigits)
                }/${
                  NumberFormatter.formatInt(stressState.totalSec, usePersianDigits)
                }${stringResource(R.string.stress_sec_suffix)}",
                style = MaterialTheme.typography.labelMedium,
                color = colors.accentCyan,
                fontWeight = FontWeight.Bold
              )
            }
          }
          Spacer(modifier = Modifier.height(6.dp))
          Text(
            text = stringResource(if (isUnavailable) R.string.stress_unavailable_title else R.string.stress_title),
            style = MaterialTheme.typography.titleMedium,
            color = colors.textPrimary
          )
          Text(
            text = stringResource(
              when {
                timeSeriesUnsupported -> R.string.stress_time_series_unsupported_body
                isUnavailable -> R.string.stress_unavailable_body
                else -> R.string.stress_subtitle
              }
            ),
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary
          )
        }

        Spacer(modifier = Modifier.width(10.dp))

        Button(
          onClick = { if (stressState.isRunning) onStop() else onStart() },
          enabled = !isUnavailable || stressState.isRunning,
          shape = RoundedCornerShape(14.dp),
          colors = ButtonDefaults.buttonColors(
            containerColor = if (stressState.isRunning) colors.accentRed else colors.accentCyan,
            contentColor = if (!stressState.isRunning && colors.isDark) Color(0xFF00141A) else Color.White
          ),
          modifier = Modifier.testTag("stress_test_toggle_button")
        ) {
          Icon(
            imageVector = if (stressState.isRunning) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
            contentDescription = null,
            modifier = Modifier.size(18.dp)
          )
          Spacer(modifier = Modifier.width(4.dp))
          Text(
            text = stringResource(
              if (stressState.isRunning) R.string.stress_stop else R.string.stress_start
            ),
            fontWeight = FontWeight.Bold
          )
        }
      }

      if (stressState.isRunning || samples.isNotEmpty()) {
        Spacer(modifier = Modifier.height(12.dp))
        LinearProgressIndicator(
          progress = { stressState.progressFraction },
          modifier = Modifier
            .fillMaxWidth()
            .height(5.dp)
            .clip(CircleShape),
          color = if ((stressState.spikeCount ?: 0) > 0) colors.accentYellow else colors.accentCyan,
          trackColor = colors.glassSurfaceElevated
        )
      }

      Spacer(modifier = Modifier.height(14.dp))

      if (samples.isEmpty()) {
        Box(
          modifier = Modifier
            .fillMaxWidth()
            .height(if (isUnavailable) 48.dp else 110.dp),
          contentAlignment = Alignment.Center
        ) {
          Text(
            text = if (isUnavailable) {
              stressState.statusMessage ?: stringResource(R.string.ping_unavailable)
            } else {
              stringResource(R.string.stress_empty_hint)
            },
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary
          )
        }
      } else {
        val validPings = samples.mapNotNull { it.pingMs }
        val yMin = ((validPings.minOrNull() ?: 0) - 10).coerceAtLeast(0)
        val yMax = ((validPings.maxOrNull() ?: 100) + 20).coerceAtLeast(yMin + 25)

        val chartModifier = remember(samples, stressState.totalSec, yMin, yMax, colors.isDark) {
          Modifier
            .fillMaxWidth()
            .height(130.dp)
            .drawWithCache {
              val w = size.width
              val h = size.height
              val span = (yMax - yMin).coerceAtLeast(1).toFloat()
              val totalSlots = (stressState.totalSec - 1).coerceAtLeast(1).toFloat()
              val gridColor = colors.textSecondary.copy(alpha = 0.18f)
              val gridStroke = 1.dp.toPx()
              val dashEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f))
              val lossColor = colors.accentRed.copy(alpha = 0.85f)
              val lossStrokeWidth = 2.5.dp.toPx()
              val lossTop = 6.dp.toPx()
              val lossBottom = h - 6.dp.toPx()
              val lossDotCenterY = 10.dp.toPx()
              val lossDotRadius = 4.dp.toPx()
              val padV = 9.dp.toPx()
              val usableH = (h - 18.dp.toPx()).coerceAtLeast(1f)
              val spikeDotRadius = 5.dp.toPx()
              val okDotRadius = 3.2.dp.toPx()

              val linePath = Path()
              val lostXs = ArrayList<Float>()
              val dotPoints = ArrayList<Pair<Offset, Boolean>>(samples.size)
              var hasMoved = false

              samples.forEach { sample ->
                val x = ((sample.secondIndex - 1).toFloat() / totalSlots) * w
                val ms = sample.pingMs
                if (ms == null) {
                  lostXs.add(x)
                  hasMoved = false
                } else {
                  val normY = (ms - yMin) / span
                  val y = h - (normY * usableH) - padV
                  if (!hasMoved) {
                    linePath.moveTo(x, y)
                    hasMoved = true
                  } else {
                    linePath.lineTo(x, y)
                  }
                  dotPoints.add(Offset(x, y) to sample.isSpike)
                }
              }

              val lineBrush = Brush.horizontalGradient(listOf(colors.accentCyan, colors.accentPurple))
              val lineStroke = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round)

              onDrawBehind {
                for (i in 0..2) {
                  val y = h * (i / 2f)
                  drawLine(
                    color = gridColor,
                    start = Offset(0f, y),
                    end = Offset(w, y),
                    strokeWidth = gridStroke,
                    pathEffect = dashEffect
                  )
                }

                for (x in lostXs) {
                  drawLine(
                    color = lossColor,
                    start = Offset(x, lossTop),
                    end = Offset(x, lossBottom),
                    strokeWidth = lossStrokeWidth,
                    cap = StrokeCap.Round
                  )
                  drawCircle(
                    color = colors.accentRed,
                    radius = lossDotRadius,
                    center = Offset(x, lossDotCenterY)
                  )
                }

                drawPath(path = linePath, brush = lineBrush, style = lineStroke)

                for ((pt, isSpike) in dotPoints) {
                  drawCircle(
                    color = if (isSpike) colors.accentYellow else colors.accentGreen,
                    radius = if (isSpike) spikeDotRadius else okDotRadius,
                    center = pt
                  )
                }
              }
            }
        }

        Box(modifier = chartModifier.testTag("stress_live_canvas"))

        Spacer(modifier = Modifier.height(12.dp))

        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween
        ) {
          StressMetricItem(
            label = stringResource(R.string.detail_chart_min),
            value = stressState.minPingMs?.let { "${NumberFormatter.formatInt(it, usePersianDigits)} ms" } ?: "--",
            color = colors.accentGreen
          )
          StressMetricItem(
            label = stringResource(R.string.detail_chart_avg),
            value = stressState.avgPingMs?.let { "${NumberFormatter.formatInt(it, usePersianDigits)} ms" } ?: "--",
            color = colors.accentCyan
          )
          StressMetricItem(
            label = stringResource(R.string.stress_p95),
            value = stressState.p95PingMs?.let { "${NumberFormatter.formatInt(it, usePersianDigits)} ms" } ?: "--",
            color = colors.accentPurple
          )
          StressMetricItem(
            label = stringResource(R.string.stress_spikes),
            value = stressState.spikeCount?.let { NumberFormatter.formatInt(it, usePersianDigits) } ?: "--",
            color = when {
              stressState.spikeCount == null -> colors.textSecondary
              stressState.spikeCount > 0 -> colors.accentYellow
              else -> colors.accentGreen
            }
          )
          StressMetricItem(
            label = stringResource(R.string.detail_packet_loss),
            value = stressState.packetLossPercent?.let { "${NumberFormatter.formatInt(it, usePersianDigits)}%" } ?: "--",
            color = when {
              stressState.packetLossPercent == null -> colors.textSecondary
              stressState.packetLossPercent > 0 -> colors.accentRed
              else -> colors.accentGreen
            }
          )
        }
      }
    }
  }
}

@Composable
private fun StressMetricItem(
  label: String,
  value: String,
  color: Color
) {
  val colors = LocalRadarColors.current
  Column(horizontalAlignment = Alignment.CenterHorizontally) {
    Text(
      text = value,
      style = MaterialTheme.typography.labelLarge,
      color = color,
      fontWeight = FontWeight.Bold
    )
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall,
      color = colors.textSecondary
    )
  }
}
