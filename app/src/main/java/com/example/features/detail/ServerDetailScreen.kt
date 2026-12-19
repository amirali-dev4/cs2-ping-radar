package com.example.features.detail

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.core.model.MeasurementCapability
import com.example.core.model.MeasurementConfidence
import com.example.core.model.MeasurementProvenance
import com.example.core.model.MeasurementState
import com.example.core.model.MeasurementType
import com.example.core.model.PingHistoryPoint
import com.example.core.model.SdrPopWithPing
import com.example.core.model.StressTestUiState
import com.example.core.util.NumberFormatter
import com.example.shared.AnimatedPingDisplay
import com.example.shared.CyberBackground
import com.example.shared.GlassCard
import com.example.shared.LocalActiveLocale
import com.example.shared.PingStatusChip
import com.example.ui.theme.LocalRadarColors
import com.example.ui.theme.numericDisplayFont
import com.example.ui.theme.pingMsColor
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.runtime.LaunchedEffect
import com.example.features.home.sharedModifier
import com.example.shared.PredictiveBackScaleContainer
import com.example.shared.rememberRadarHaptics
import kotlinx.coroutines.flow.Flow
import kotlin.math.roundToInt

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun ServerDetailScreen(
  popWithPing: SdrPopWithPing,
  historyFlow: Flow<List<PingHistoryPoint>>,
  stressState: StressTestUiState,
  usePersianDigits: Boolean,
  onBack: () -> Unit,
  onRetest: () -> Unit,
  onStartStressTest: () -> Unit,
  onStopStressTest: () -> Unit,
  onShowCopiedToast: (String) -> Unit,
  measurementCapability: MeasurementCapability? = null,
  sharedTransitionScope: SharedTransitionScope? = null,
  animatedVisibilityScope: AnimatedVisibilityScope? = null
) {
  val colors = LocalRadarColors.current
  val localeInfo = LocalActiveLocale.current
  val clipboardManager = LocalClipboardManager.current
  val haptics = LocalHapticFeedback.current
  val radarHaptics = rememberRadarHaptics()
  val history by historyFlow.collectAsStateWithLifecycle(initialValue = emptyList())

  val pop = popWithPing.pop
  val ping = popWithPing.pingResult
  val relayMetadataIp = ping?.relayMetadataIp?.takeIf { it.isNotBlank() } ?: pop.primaryRelay?.ip ?: "--"
  val relayMetadataPort = ping?.relayMetadataPort?.takeIf { it > 0 } ?: pop.primaryRelay?.port ?: 27015
  val relayEndpoint = "$relayMetadataIp:$relayMetadataPort"

  val activeStressForThisPop = if (stressState.popId == pop.id) stressState else StressTestUiState(popId = pop.id)

  LaunchedEffect(activeStressForThisPop.isCompleted) {
    if (activeStressForThisPop.isCompleted) {
      radarHaptics.successPattern()
    }
  }

  DisposableEffect(pop.id) {
    onDispose {
      onStopStressTest()
    }
  }

  val flagSharedMod = sharedModifier(
    sharedTransitionScope,
    animatedVisibilityScope,
    key = "pop_flag_${pop.id}",
    useBounds = false
  )
  val nameSharedMod = sharedModifier(
    sharedTransitionScope,
    animatedVisibilityScope,
    key = "pop_name_${pop.id}",
    useBounds = true
  )
  val pingSharedMod = sharedModifier(
    sharedTransitionScope,
    animatedVisibilityScope,
    key = "pop_ping_${pop.id}",
    useBounds = true
  )

  PredictiveBackScaleContainer(
    enabled = true,
    onBack = onBack
  ) {
  CyberBackground {
    Column(
      modifier = Modifier
        .fillMaxSize()
        .statusBarsPadding()
        .navigationBarsPadding()
    ) {
      // Top Bar
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
      ) {
        IconButton(
          onClick = onBack,
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("detail_back_button")
        ) {
          Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = stringResource(R.string.cd_back),
            tint = colors.textPrimary
          )
        }
        Spacer(modifier = Modifier.width(4.dp))
        Text(
          text = pop.flag,
          fontSize = 26.sp,
          modifier = flagSharedMod
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = pop.localizedDisplayTitle(localeInfo.isPersian),
            style = MaterialTheme.typography.titleLarge,
            color = colors.textPrimary,
            modifier = nameSharedMod
          )
          Text(
            text = "Valve SDR • ${pop.id.uppercase()}",
            style = MaterialTheme.typography.bodyMedium,
            color = colors.textSecondary
          )
        }
        PingStatusChip(status = popWithPing.effectiveStatus)
      }

      Column(
        modifier = Modifier
          .weight(1f)
          .verticalScroll(rememberScrollState())
          .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
      ) {
        // Hero Latency + Tested Relay Info Card
        GlassCard(
          modifier = Modifier.fillMaxWidth(),
          glowColor = pingMsColor(if (ping?.hasValidRtt == true) ping.avgPingMs else null, colors.isDark),
          elevated = true
        ) {
          Column(modifier = Modifier.padding(20.dp)) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically
            ) {
              Column {
                val rttLabel = if (ping != null && (ping.sampleCount ?: 0) >= 2) {
                  stringResource(
                    R.string.detail_rtt_avg_label,
                    NumberFormatter.formatInt(ping.sampleCount!!, usePersianDigits)
                  )
                } else {
                  stringResource(R.string.detail_rtt_estimate_label)
                }
                Text(
                  text = rttLabel,
                  style = MaterialTheme.typography.labelLarge,
                  color = colors.accentCyan
                )
                Spacer(modifier = Modifier.height(6.dp))
                AnimatedPingDisplay(
                  pingMs = if (ping?.hasValidRtt == true) ping.avgPingMs else null,
                  status = popWithPing.effectiveStatus,
                  usePersianDigits = usePersianDigits,
                  fontSize = 46.sp,
                  modifier = pingSharedMod
                )
              }
              StabilityRingGauge(
                score = ping?.stabilityScore,
                usePersianDigits = usePersianDigits
              )
            }

            Spacer(modifier = Modifier.height(16.dp))

            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
              InfoMetricBox(
                label = stringResource(R.string.detail_tested_relay),
                value = relayEndpoint,
                modifier = Modifier
                  .weight(1.4f)
                  .testTag("detail_relay_metadata_box")
              )
              InfoMetricBox(
                label = stringResource(R.string.detail_pop_code),
                value = pop.id.uppercase(),
                modifier = Modifier.weight(0.7f)
              )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
              text = stringResource(R.string.detail_relay_metadata_note),
              style = MaterialTheme.typography.labelSmall,
              color = colors.textSecondary
            )

            Spacer(modifier = Modifier.height(10.dp))

            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
              InfoMetricBox(
                label = stringResource(R.string.detail_pop_region),
                value = "${pop.localizedDisplayTitle(localeInfo.isPersian)} • ${stringResource(pop.continent.labelRes)}",
                modifier = Modifier.weight(1.2f)
              )
              InfoMetricBox(
                label = stringResource(R.string.detail_relay_count),
                value = NumberFormatter.formatInt(pop.relays.size, usePersianDigits),
                modifier = Modifier.weight(0.6f)
              )
            }

            Spacer(modifier = Modifier.height(10.dp))

            val methodLabel = when {
              ping == null || ping.measurementType == MeasurementType.UNAVAILABLE ->
                stringResource(R.string.detail_protocol_udp_value)
              ping.isLegacy || ping.measurementType == MeasurementType.LEGACY_EXPERIMENTAL_A2S ->
                stringResource(R.string.measurement_type_legacy_a2s)
              ping.measurementType == MeasurementType.DIRECT_POP_RTT ->
                stringResource(R.string.measurement_type_direct_pop)
              ping.measurementType == MeasurementType.RELAYED_DATACENTER_RTT ->
                stringResource(R.string.measurement_type_relayed_dc)
              ping.measurementType == MeasurementType.GAME_SERVER_RTT ->
                stringResource(R.string.measurement_type_game_server)
              else -> stringResource(R.string.measurement_type_unavailable)
            }
            val confidenceLabel = when (ping?.confidence ?: MeasurementConfidence.NONE) {
              MeasurementConfidence.HIGH -> stringResource(R.string.confidence_high)
              MeasurementConfidence.MEDIUM -> stringResource(R.string.confidence_medium)
              MeasurementConfidence.LOW -> stringResource(R.string.confidence_low)
              MeasurementConfidence.NONE -> stringResource(R.string.confidence_none)
            }

            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
              InfoMetricBox(
                label = stringResource(R.string.detail_protocol),
                value = methodLabel,
                modifier = Modifier.weight(1.2f)
              )
              InfoMetricBox(
                label = stringResource(R.string.confidence_label),
                value = confidenceLabel,
                modifier = Modifier.weight(0.6f)
              )
            }

            if (ping != null) {
              Spacer(modifier = Modifier.height(10.dp))
              val provenanceLabel = when (ping.provenance) {
                MeasurementProvenance.VERIFIED_REFRESH_GENERATION ->
                  stringResource(R.string.provenance_verified_refresh)
                MeasurementProvenance.CACHE_FRESHNESS_VERIFIED ->
                  stringResource(R.string.provenance_cache_verified)
                MeasurementProvenance.UNKNOWN ->
                  stringResource(R.string.provenance_unknown)
              }
              InfoMetricBox(
                label = stringResource(R.string.provenance_label),
                value = provenanceLabel,
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("detail_provenance_box")
              )
            }

            if (ping?.measurementType == MeasurementType.RELAYED_DATACENTER_RTT &&
              !ping.viaRelayPopId.isNullOrBlank()
            ) {
              Spacer(modifier = Modifier.height(10.dp))
              InfoMetricBox(
                label = stringResource(R.string.detail_via_relay),
                value = ping.viaRelayPopId.uppercase(),
                modifier = Modifier.fillMaxWidth()
              )
            }

            if (ping == null || ping.measurementState == MeasurementState.UNAVAILABLE) {
              Spacer(modifier = Modifier.height(10.dp))
              Text(
                text = stringResource(R.string.detail_unavailable_reason),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary
              )
            }
          }
        }

        // Stability Metrics Row (Jitter + Packet Loss + Custom Heuristic Stability)
        GlassCard(modifier = Modifier.fillMaxWidth()) {
          Column(modifier = Modifier.padding(18.dp)) {
            Text(
              text = stringResource(R.string.detail_stability_title),
              style = MaterialTheme.typography.titleMedium,
              color = colors.textPrimary
            )
            Spacer(modifier = Modifier.height(12.dp))
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween
            ) {
              StatColumn(
                label = stringResource(R.string.detail_jitter),
                value = ping?.jitterMs?.let {
                  "${NumberFormatter.formatInt(it, usePersianDigits)} ${stringResource(R.string.unit_ms)}"
                } ?: stringResource(R.string.ping_untested),
                accent = if (ping?.jitterMs != null) colors.accentCyan else colors.textSecondary
              )
              StatColumn(
                label = stringResource(R.string.detail_packet_loss),
                value = ping?.packetLossPercent?.let {
                  "${NumberFormatter.formatInt(it, usePersianDigits)}${stringResource(R.string.unit_percent)}"
                } ?: stringResource(R.string.ping_untested),
                accent = when {
                  ping?.packetLossPercent == null -> colors.textSecondary
                  ping.packetLossPercent > 0 -> colors.accentRed
                  else -> colors.accentGreen
                }
              )
              StatColumn(
                label = stringResource(R.string.detail_stability_score),
                value = ping?.stabilityScore?.let {
                  "${NumberFormatter.formatInt(it, usePersianDigits)}${stringResource(R.string.unit_percent)}"
                } ?: stringResource(R.string.ping_untested),
                accent = if (ping?.stabilityScore != null) colors.accentPurple else colors.textSecondary
              )
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(
              text = stringResource(R.string.detail_heuristic_note),
              style = MaterialTheme.typography.labelSmall,
              color = colors.textSecondary
            )
          }
        }

        // Live 20s Match Stress Test (disabled when provider lacks time-series sampling)
        LiveStressTestCard(
          stressState = activeStressForThisPop,
          usePersianDigits = usePersianDigits,
          onStart = onStartStressTest,
          onStop = onStopStressTest,
          measurementCapability = measurementCapability
        )

        // 24h Ping History Chart
        PingHistoryChartCard(
          history = history,
          usePersianDigits = usePersianDigits
        )
      }

      // Action Buttons Row
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
      ) {
        OutlinedButton(
          onClick = {
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            clipboardManager.setText(AnnotatedString(relayEndpoint))
            onShowCopiedToast(relayEndpoint)
          },
          modifier = Modifier
            .weight(1f)
            .height(52.dp)
            .testTag("detail_copy_ip_button"),
          shape = RoundedCornerShape(16.dp)
        ) {
          Icon(
            imageVector = Icons.Rounded.ContentCopy,
            contentDescription = stringResource(R.string.cd_copy_ip),
            modifier = Modifier.size(18.dp)
          )
          Spacer(modifier = Modifier.width(8.dp))
          Text(
            text = stringResource(R.string.detail_copy_ip),
            fontWeight = FontWeight.SemiBold
          )
        }

        Button(
          onClick = {
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onRetest()
          },
          modifier = Modifier
            .weight(1f)
            .height(52.dp)
            .testTag("detail_retest_button"),
          shape = RoundedCornerShape(16.dp),
          colors = ButtonDefaults.buttonColors(
            containerColor = colors.accentCyan,
            contentColor = if (colors.isDark) Color(0xFF00141A) else Color.White
          )
        ) {
          Icon(
            imageVector = Icons.Rounded.Refresh,
            contentDescription = stringResource(R.string.cd_retest_pop),
            modifier = Modifier.size(18.dp)
          )
          Spacer(modifier = Modifier.width(8.dp))
          Text(
            text = stringResource(R.string.detail_retest),
            fontWeight = FontWeight.Bold
          )
        }
      }
    }
  }
  }
}

@Composable
private fun InfoMetricBox(
  label: String,
  value: String,
  modifier: Modifier = Modifier
) {
  val colors = LocalRadarColors.current
  Column(modifier = modifier) {
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall,
      color = colors.textSecondary
    )
    Spacer(modifier = Modifier.height(2.dp))
    Text(
      text = value,
      style = MaterialTheme.typography.bodyLarge,
      color = colors.textPrimary,
      fontWeight = FontWeight.SemiBold
    )
  }
}

@Composable
private fun StatColumn(
  label: String,
  value: String,
  accent: Color
) {
  val colors = LocalRadarColors.current
  Column(horizontalAlignment = Alignment.CenterHorizontally) {
    Text(
      text = value,
      style = MaterialTheme.typography.titleLarge,
      color = accent,
      fontWeight = FontWeight.Bold
    )
    Spacer(modifier = Modifier.height(2.dp))
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall,
      color = colors.textSecondary
    )
  }
}

@Composable
private fun StabilityRingGauge(
  score: Int?,
  usePersianDigits: Boolean
) {
  val colors = LocalRadarColors.current
  val sweep = if (score != null) (score.coerceIn(0, 100) / 100f) * 360f else 0f
  val ringColor = when {
    score == null -> colors.textSecondary.copy(alpha = 0.35f)
    score >= 80 -> colors.accentGreen
    score >= 55 -> colors.accentYellow
    else -> colors.accentRed
  }

  Box(
    modifier = Modifier.size(86.dp),
    contentAlignment = Alignment.Center
  ) {
    Canvas(modifier = Modifier.fillMaxSize()) {
      val stroke = 7.dp.toPx()
      drawArc(
        color = colors.glassSurfaceElevated,
        startAngle = 0f,
        sweepAngle = 360f,
        useCenter = false,
        style = Stroke(width = stroke, cap = StrokeCap.Round),
        size = Size(size.width - stroke, size.height - stroke),
        topLeft = Offset(stroke / 2f, stroke / 2f)
      )
      if (sweep > 0f) {
        drawArc(
          color = ringColor,
          startAngle = -90f,
          sweepAngle = sweep,
          useCenter = false,
          style = Stroke(width = stroke, cap = StrokeCap.Round),
          size = Size(size.width - stroke, size.height - stroke),
          topLeft = Offset(stroke / 2f, stroke / 2f)
        )
      }
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
      Text(
        text = score?.let { "${NumberFormatter.formatInt(it, usePersianDigits)}%" }
          ?: stringResource(R.string.ping_untested),
        fontFamily = numericDisplayFont(usePersianDigits),
        fontWeight = FontWeight.Bold,
        fontSize = 20.sp,
        color = if (score != null) colors.textPrimary else colors.textSecondary
      )
      Text(
        text = stringResource(R.string.detail_stability_score),
        style = MaterialTheme.typography.labelSmall,
        color = colors.textSecondary,
        fontSize = 9.sp
      )
    }
  }
}

@Composable
private fun PingHistoryChartCard(
  history: List<PingHistoryPoint>,
  usePersianDigits: Boolean
) {
  val colors = LocalRadarColors.current
  val localeInfo = LocalActiveLocale.current
  val hasLegacyHistory = remember(history) { history.any { it.isLegacy } }
  // Never mix official SDR points and legacy pre-refactor A2S points on the same curve.
  val validPoints = remember(history) {
    val official = history.filter { !it.isLegacy && it.measurementState == MeasurementState.SUCCESS && it.pingMs != null }
    if (official.isNotEmpty()) official else history.filter { it.pingMs != null }
  }
  var selectedIdx by remember(validPoints) { mutableStateOf<Int?>(null) }

  GlassCard(modifier = Modifier.fillMaxWidth()) {
    Column(modifier = Modifier.padding(18.dp)) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
      ) {
        Text(
          text = stringResource(R.string.detail_chart_title),
          style = MaterialTheme.typography.titleMedium,
          color = colors.textPrimary
        )
        val inspected = selectedIdx?.let { validPoints.getOrNull(it) } ?: validPoints.lastOrNull()
        if (inspected?.pingMs != null) {
          Text(
            text = "${
              NumberFormatter.formatInt(inspected.pingMs, usePersianDigits)
            } ${stringResource(R.string.unit_ms)} • ${
              NumberFormatter.formatShortTime(inspected.timestampMillis, localeInfo.locale, usePersianDigits)
            }",
            style = MaterialTheme.typography.labelMedium,
            color = if (inspected.isLegacy) colors.accentOrange else colors.accentCyan
          )
        }
      }

      if (hasLegacyHistory) {
        Spacer(modifier = Modifier.height(6.dp))
        Text(
          text = stringResource(R.string.detail_legacy_history_notice),
          style = MaterialTheme.typography.labelSmall,
          color = colors.accentOrange
        )
      }

      Spacer(modifier = Modifier.height(14.dp))

      if (validPoints.size < 2) {
        Box(
          modifier = Modifier
            .fillMaxWidth()
            .height(140.dp),
          contentAlignment = Alignment.Center
        ) {
          Text(
            text = stringResource(R.string.detail_chart_empty),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.textSecondary
          )
        }
      } else {
        val pings = validPoints.mapNotNull { it.pingMs }
        val minPing = pings.minOrNull() ?: 0
        val maxPing = pings.maxOrNull() ?: 100
        val avgPing = pings.average().roundToInt()
        val yMin = (minPing - 10).coerceAtLeast(0)
        val yMax = (maxPing + 15).coerceAtLeast(yMin + 20)

        val chartCacheModifier = remember(validPoints, yMin, yMax, colors.isDark) {
          Modifier
            .fillMaxWidth()
            .height(170.dp)
            .drawWithCache {
              val w = size.width
              val h = size.height
              val span = (yMax - yMin).coerceAtLeast(1).toFloat()
              val gridColor = colors.textSecondary.copy(alpha = 0.2f)
              val gridStrokeWidth = 1.dp.toPx()
              val dashEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f))
              val padV = 8.dp.toPx()
              val usableH = (h - 16.dp.toPx()).coerceAtLeast(1f)

              val coords = validPoints.mapIndexed { index, pt ->
                val x = (index.toFloat() / (validPoints.size - 1).coerceAtLeast(1)) * w
                val normY = ((pt.pingMs ?: yMin) - yMin) / span
                val y = h - (normY * usableH) - padV
                Offset(x, y)
              }

              val linePath = Path().apply {
                coords.forEachIndexed { idx, pt ->
                  if (idx == 0) {
                    moveTo(pt.x, pt.y)
                  } else {
                    val prev = coords[idx - 1]
                    val midX = (prev.x + pt.x) / 2f
                    cubicTo(midX, prev.y, midX, pt.y, pt.x, pt.y)
                  }
                }
              }

              val fillPath = Path().apply {
                addPath(linePath)
                lineTo(coords.last().x, h)
                lineTo(coords.first().x, h)
                close()
              }

              val fillBrush = Brush.verticalGradient(
                listOf(colors.accentCyan.copy(alpha = 0.34f), Color.Transparent)
              )
              val lineBrush = Brush.horizontalGradient(
                listOf(colors.accentCyan, colors.accentPurple)
              )
              val lineStroke = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
              val highlightedRadius = 6.dp.toPx()
              val defaultRadius = 3.5.dp.toPx()

              onDrawBehind {
                for (i in 0..3) {
                  val y = h * (i / 3f)
                  drawLine(
                    color = gridColor,
                    start = Offset(0f, y),
                    end = Offset(w, y),
                    strokeWidth = gridStrokeWidth,
                    pathEffect = dashEffect
                  )
                }

                drawPath(path = fillPath, brush = fillBrush)
                drawPath(path = linePath, brush = lineBrush, style = lineStroke)

                val currentSelected = selectedIdx
                coords.forEachIndexed { idx, pt ->
                  val isHighlighted = currentSelected == idx
                  drawCircle(
                    color = if (isHighlighted) colors.accentGreen else colors.accentCyan,
                    radius = if (isHighlighted) highlightedRadius else defaultRadius,
                    center = pt
                  )
                }
              }
            }
        }

        Box(
          modifier = chartCacheModifier
            .pointerInput(validPoints) {
              detectTapGestures { offset ->
                val idx = ((offset.x / size.width.toFloat()) * (validPoints.size - 1))
                  .roundToInt()
                  .coerceIn(0, validPoints.lastIndex)
                selectedIdx = idx
              }
            }
            .pointerInput(validPoints) {
              detectHorizontalDragGestures { change, _ ->
                val idx = ((change.position.x / size.width.toFloat()) * (validPoints.size - 1))
                  .roundToInt()
                  .coerceIn(0, validPoints.lastIndex)
                selectedIdx = idx
              }
            }
            .testTag("detail_24h_chart")
        )

        Spacer(modifier = Modifier.height(12.dp))

        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceEvenly
        ) {
          StatColumn(
            label = stringResource(R.string.detail_chart_min),
            value = "${NumberFormatter.formatInt(minPing, usePersianDigits)} ${stringResource(R.string.unit_ms)}",
            accent = colors.accentGreen
          )
          StatColumn(
            label = stringResource(R.string.detail_chart_avg),
            value = "${NumberFormatter.formatInt(avgPing, usePersianDigits)} ${stringResource(R.string.unit_ms)}",
            accent = colors.accentCyan
          )
          StatColumn(
            label = stringResource(R.string.detail_chart_max),
            value = "${NumberFormatter.formatInt(maxPing, usePersianDigits)} ${stringResource(R.string.unit_ms)}",
            accent = colors.accentOrange
          )
        }
      }
    }
  }
}
