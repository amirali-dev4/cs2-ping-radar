package com.example.features.home

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material3.Icon
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.withTransform
import com.example.R
import com.example.core.model.MeasurementCapability
import com.example.core.model.MeasurementState
import com.example.core.model.MeasurementType
import com.example.core.model.RecommendationBasis
import com.example.core.model.RecommendationOutcome
import com.example.core.model.SdrPopWithPing
import com.example.core.util.NumberFormatter
import com.example.shared.AnimatedPingDisplay
import com.example.shared.GlassCard
import com.example.shared.PingStatusChip
import com.example.ui.theme.LocalRadarColors
import com.example.ui.theme.pingStatusColor
import kotlin.math.PI
import kotlin.math.sin

@Composable
fun BestPopHeroCard(
  bestPop: SdrPopWithPing?,
  measurementCapability: MeasurementCapability,
  recommendationOutcome: RecommendationOutcome,
  isPersian: Boolean,
  usePersianDigits: Boolean,
  onClick: (SdrPopWithPing) -> Unit
) {
  val colors = LocalRadarColors.current

  GlassCard(
    modifier = Modifier
      .fillMaxWidth()
      .testTag("best_pop_card"),
    cornerRadius = 24.dp,
    glowColor = if (bestPop == null && !measurementCapability.available) colors.accentPurple else colors.accentCyan,
    enableShimmer = bestPop != null,
    elevated = true,
    onClick = bestPop?.let { item -> { onClick(item) } }
  ) {
    if (bestPop == null) {
      val isUnavailable = !measurementCapability.available
      val badgeColor = if (isUnavailable) colors.accentPurple else colors.accentCyan
      Column(modifier = Modifier.padding(20.dp)) {
        Box(
          modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(badgeColor.copy(alpha = 0.16f))
            .padding(horizontal = 10.dp, vertical = 4.dp)
        ) {
          Text(
            text = stringResource(
              if (isUnavailable) R.string.measurement_type_unavailable else R.string.home_best_pop_badge
            ),
            style = MaterialTheme.typography.labelSmall,
            color = badgeColor,
            fontWeight = FontWeight.Bold
          )
        }
        Spacer(modifier = Modifier.height(10.dp))
        Text(
          text = stringResource(
            if (isUnavailable) R.string.home_best_pop_unavailable_title else R.string.home_best_pop_empty_title
          ),
          style = MaterialTheme.typography.titleLarge,
          color = colors.textPrimary
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
          text = stringResource(
            if (isUnavailable) R.string.home_best_pop_unavailable_subtitle else R.string.home_best_pop_empty_subtitle
          ),
          style = MaterialTheme.typography.bodyMedium,
          color = colors.textSecondary
        )
      }
    } else {
      val ping = bestPop.pingResult
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(20.dp),
        verticalAlignment = Alignment.CenterVertically
      ) {
        Column(modifier = Modifier.weight(1f)) {
          val badgeBrush = remember(colors.accentCyan, colors.accentPurple) {
            Brush.horizontalGradient(
              listOf(
                colors.accentCyan.copy(alpha = 0.22f),
                colors.accentPurple.copy(alpha = 0.22f)
              )
            )
          }
          Box(
            modifier = Modifier
              .clip(RoundedCornerShape(50))
              .background(badgeBrush)
              .padding(horizontal = 10.dp, vertical = 4.dp)
          ) {
            Text(
              text = stringResource(R.string.home_best_pop_badge),
              style = MaterialTheme.typography.labelSmall,
              color = colors.accentCyan,
              fontWeight = FontWeight.Bold
            )
          }
          if (recommendationOutcome is RecommendationOutcome.Available) {
            Spacer(modifier = Modifier.height(8.dp))
            AiRouteOptimizerBadge()
            Spacer(modifier = Modifier.height(5.dp))
            RecommendationBasisPill(
              basis = recommendationOutcome.basis,
              historicalCount = recommendationOutcome.recommendation.historicalObservationCount,
              usePersianDigits = usePersianDigits
            )
          }
          if (ping != null) {
            Spacer(modifier = Modifier.height(6.dp))
            MeasurementTypePill(
              type = ping.measurementType,
              viaRelayPopId = ping.viaRelayPopId,
              isLegacy = ping.isLegacy
            )
          }
          Spacer(modifier = Modifier.height(10.dp))
          Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
              text = bestPop.pop.flag,
              fontSize = 32.sp
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column {
              Text(
                text = bestPop.pop.localizedDisplayTitle(isPersian),
                style = MaterialTheme.typography.titleLarge,
                color = colors.textPrimary,
                fontWeight = FontWeight.Bold
              )
              Text(
                text = "${bestPop.pop.id.uppercase()} • ${bestPop.pop.primaryRelay?.ip ?: "--"}",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textSecondary
              )
            }
          }
        }

        Column(horizontalAlignment = Alignment.End) {
          AnimatedPingDisplay(
            pingMs = if (ping?.hasValidRtt == true) ping.avgPingMs else null,
            status = bestPop.effectiveStatus,
            usePersianDigits = usePersianDigits,
            fontSize = 42.sp
          )
          Spacer(modifier = Modifier.height(6.dp))
          PingStatusChip(status = bestPop.effectiveStatus)
        }
      }
    }
  }
}

@Composable
fun MeasurementTypePill(
  type: MeasurementType,
  viaRelayPopId: String?,
  isLegacy: Boolean,
  modifier: Modifier = Modifier
) {
  val colors = LocalRadarColors.current
  val label = when {
    isLegacy || type == MeasurementType.LEGACY_EXPERIMENTAL_A2S ->
      stringResource(R.string.measurement_type_legacy_a2s)
    type == MeasurementType.RELAYED_DATACENTER_RTT && !viaRelayPopId.isNullOrBlank() ->
      stringResource(R.string.measurement_type_relayed_via, viaRelayPopId.uppercase())
    type == MeasurementType.RELAYED_DATACENTER_RTT ->
      stringResource(R.string.measurement_type_relayed_dc)
    type == MeasurementType.DIRECT_POP_RTT ->
      stringResource(R.string.measurement_type_direct_pop)
    type == MeasurementType.GAME_SERVER_RTT ->
      stringResource(R.string.measurement_type_game_server)
    else -> stringResource(R.string.measurement_type_unavailable)
  }
  val tint = when {
    isLegacy || type == MeasurementType.LEGACY_EXPERIMENTAL_A2S -> colors.accentOrange
    type == MeasurementType.DIRECT_POP_RTT -> colors.accentCyan
    type == MeasurementType.RELAYED_DATACENTER_RTT -> colors.accentPurple
    type == MeasurementType.GAME_SERVER_RTT -> colors.accentGreen
    else -> colors.textSecondary
  }
  Box(
    modifier = modifier
      .clip(RoundedCornerShape(50))
      .background(tint.copy(alpha = 0.14f))
      .padding(horizontal = 8.dp, vertical = 2.dp)
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall,
      color = tint,
      fontWeight = FontWeight.SemiBold,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis
    )
  }
}

@Composable
fun RecommendationBasisPill(
  basis: RecommendationBasis,
  historicalCount: Int,
  usePersianDigits: Boolean,
  modifier: Modifier = Modifier
) {
  val colors = LocalRadarColors.current
  val formattedCount = NumberFormatter.formatInt(historicalCount, usePersianDigits)
  val label = when (basis) {
    RecommendationBasis.LIVE_MEASUREMENT -> stringResource(R.string.advisor_basis_live)
    RecommendationBasis.LIVE_AND_HISTORY -> stringResource(R.string.advisor_basis_live_history, formattedCount)
    RecommendationBasis.HISTORICAL_PATTERN -> stringResource(R.string.advisor_basis_history_only, formattedCount)
  }
  val tint = when (basis) {
    RecommendationBasis.LIVE_MEASUREMENT -> colors.accentGreen
    RecommendationBasis.LIVE_AND_HISTORY -> colors.accentCyan
    RecommendationBasis.HISTORICAL_PATTERN -> colors.accentYellow
  }
  Box(
    modifier = modifier
      .clip(RoundedCornerShape(50))
      .background(tint.copy(alpha = 0.14f))
      .padding(horizontal = 8.dp, vertical = 2.dp)
      .testTag("recommendation_basis_pill")
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall,
      color = tint,
      fontWeight = FontWeight.SemiBold,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis
    )
  }
}

/**
 * Compact Cyberpunk Glassmorphism "AI Route Optimizer • Smart Pick" badge featuring
 * a subtle glowing gradient border and twinkling micro-sparkles rendered on Canvas.
 */
@Composable
fun AiRouteOptimizerBadge(modifier: Modifier = Modifier) {
  val colors = LocalRadarColors.current
  val sparkleTransition = rememberInfiniteTransition(label = "aiSparkleBadge")
  val twinkleState = sparkleTransition.animateFloat(
    initialValue = 0f,
    targetValue = (2f * PI).toFloat(),
    animationSpec = infiniteRepeatable(
      animation = tween(durationMillis = 2800, easing = LinearEasing),
      repeatMode = RepeatMode.Restart
    ),
    label = "sparklePhase"
  )

  val pillBrush = remember(colors.accentPurple, colors.accentCyan) {
    Brush.horizontalGradient(
      colors = listOf(
        colors.accentPurple.copy(alpha = if (colors.isDark) 0.28f else 0.16f),
        colors.accentCyan.copy(alpha = if (colors.isDark) 0.20f else 0.12f)
      )
    )
  }
  val borderBrush = remember(colors.accentPurple, colors.accentCyan) {
    Brush.horizontalGradient(
      colors = listOf(
        colors.accentPurple.copy(alpha = 0.85f),
        colors.accentCyan.copy(alpha = 0.80f),
        colors.accentPurple.copy(alpha = 0.65f)
      )
    )
  }

  Row(
    modifier = modifier
      .clip(RoundedCornerShape(50))
      .background(pillBrush)
      .border(width = 1.dp, brush = borderBrush, shape = RoundedCornerShape(50))
      .padding(horizontal = 9.dp, vertical = 4.dp)
      .testTag("ai_route_optimizer_badge"),
    verticalAlignment = Alignment.CenterVertically
  ) {
    Icon(
      imageVector = Icons.Rounded.AutoAwesome,
      contentDescription = null,
      tint = colors.accentCyan,
      modifier = Modifier.size(12.dp)
    )
    Spacer(modifier = Modifier.width(5.dp))
    Text(
      text = stringResource(R.string.ai_optimizer_badge),
      style = MaterialTheme.typography.labelSmall,
      color = colors.textPrimary,
      fontWeight = FontWeight.SemiBold,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier.weight(1f, fill = false)
    )
    Spacer(modifier = Modifier.width(5.dp))
    Canvas(modifier = Modifier.size(width = 18.dp, height = 12.dp)) {
      val twinkle = twinkleState.value
      val s1 = 0.45f + 0.55f * ((sin(twinkle) + 1f) * 0.5f)
      val s2 = 0.35f + 0.65f * ((sin(twinkle + 2.2f) + 1f) * 0.5f)
      drawMicroSparkle(
        center = Offset(size.width * 0.28f, size.height * 0.42f),
        radius = 3.8.dp.toPx() * s1,
        color = colors.accentCyan.copy(alpha = 0.4f + 0.6f * s1)
      )
      drawMicroSparkle(
        center = Offset(size.width * 0.78f, size.height * 0.62f),
        radius = 2.6.dp.toPx() * s2,
        color = colors.accentPurple.copy(alpha = 0.45f + 0.55f * s2)
      )
    }
  }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawMicroSparkle(
  center: Offset,
  radius: Float,
  color: Color
) {
  val inner = radius * 0.28f
  val path = Path().apply {
    moveTo(center.x, center.y - radius)
    lineTo(center.x + inner, center.y - inner)
    lineTo(center.x + radius, center.y)
    lineTo(center.x + inner, center.y + inner)
    lineTo(center.x, center.y + radius)
    lineTo(center.x - inner, center.y + inner)
    lineTo(center.x - radius, center.y)
    lineTo(center.x - inner, center.y - inner)
    close()
  }
  withTransform({}) {
    drawPath(path = path, color = color)
  }
}

/**
 * Wide 2-column Bento server card with shared-element keys for Flag, Name, and Ping.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun SdrPopPingRow(
  item: SdrPopWithPing,
  isPersian: Boolean,
  usePersianDigits: Boolean,
  onClick: () -> Unit,
  sharedTransitionScope: SharedTransitionScope? = null,
  animatedVisibilityScope: AnimatedVisibilityScope? = null
) {
  val colors = LocalRadarColors.current
  val status = item.effectiveStatus
  val statusColor = pingStatusColor(status, colors.isDark)
  val pingResult = item.pingResult
  val pingMs = if (pingResult?.hasValidRtt == true) pingResult.avgPingMs else null
  val barFraction = when {
    pingMs == null -> 0.08f
    else -> (1f - (pingMs.toFloat() / 240f)).coerceIn(0.12f, 1f)
  }

  val title = item.pop.localizedDisplayTitle(isPersian)
  val relayLabel = item.pop.primaryRelay?.let { "${it.ip}:${it.port}" } ?: item.pop.id.uppercase()
  val pingDesc = pingMs?.let { "$it ms" } ?: stringResource(R.string.ping_untested)
  val rowDesc = stringResource(R.string.cd_pop_row, title, relayLabel, pingDesc)

  val flagSharedMod = sharedModifier(
    sharedTransitionScope,
    animatedVisibilityScope,
    key = "pop_flag_${item.pop.id}",
    useBounds = false
  )
  val nameSharedMod = sharedModifier(
    sharedTransitionScope,
    animatedVisibilityScope,
    key = "pop_name_${item.pop.id}",
    useBounds = true
  )
  val pingSharedMod = sharedModifier(
    sharedTransitionScope,
    animatedVisibilityScope,
    key = "pop_ping_${item.pop.id}",
    useBounds = true
  )

  GlassCard(
    modifier = Modifier
      .fillMaxWidth()
      .testTag("pop_row_${item.pop.id}"),
    cornerRadius = 20.dp,
    onClick = onClick,
    clickContentDescription = rowDesc
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 16.dp, vertical = 14.dp),
      verticalAlignment = Alignment.CenterVertically
    ) {
      Text(
        text = item.pop.flag,
        fontSize = 28.sp,
        modifier = flagSharedMod
      )
      Spacer(modifier = Modifier.width(12.dp))
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = title,
          style = MaterialTheme.typography.titleMedium,
          color = colors.textPrimary,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = nameSharedMod
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
          text = "${item.pop.id.uppercase()} • $relayLabel",
          style = MaterialTheme.typography.bodyMedium,
          color = colors.textSecondary,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis
        )
        if (pingResult != null && pingResult.measurementState != MeasurementState.UNAVAILABLE) {
          Spacer(modifier = Modifier.height(4.dp))
          MeasurementTypePill(
            type = pingResult.measurementType,
            viaRelayPopId = pingResult.viaRelayPopId,
            isLegacy = pingResult.isLegacy
          )
        }
        Spacer(modifier = Modifier.height(8.dp))
        LatencyBarTrack(barFraction = barFraction, statusColor = statusColor)
      }
      Spacer(modifier = Modifier.width(14.dp))
      Column(horizontalAlignment = Alignment.End) {
        AnimatedPingDisplay(
          pingMs = pingMs,
          status = status,
          usePersianDigits = usePersianDigits,
          fontSize = 24.sp,
          modifier = pingSharedMod
        )
        Spacer(modifier = Modifier.height(4.dp))
        PingStatusChip(status = status)
      }
    }
  }
}

/**
 * Compact vertical/square 1-column Bento server card for asymmetric grid rhythm.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun SdrPopBentoTile(
  item: SdrPopWithPing,
  isPersian: Boolean,
  usePersianDigits: Boolean,
  onClick: () -> Unit,
  sharedTransitionScope: SharedTransitionScope? = null,
  animatedVisibilityScope: AnimatedVisibilityScope? = null
) {
  val colors = LocalRadarColors.current
  val status = item.effectiveStatus
  val statusColor = pingStatusColor(status, colors.isDark)
  val pingResult = item.pingResult
  val pingMs = if (pingResult?.hasValidRtt == true) pingResult.avgPingMs else null
  val barFraction = when {
    pingMs == null -> 0.08f
    else -> (1f - (pingMs.toFloat() / 240f)).coerceIn(0.12f, 1f)
  }

  val title = item.pop.localizedDisplayTitle(isPersian)
  val relayLabel = item.pop.primaryRelay?.let { "${it.ip}:${it.port}" } ?: item.pop.id.uppercase()
  val pingDesc = pingMs?.let { "$it ms" } ?: stringResource(R.string.ping_untested)
  val rowDesc = stringResource(R.string.cd_pop_row, title, relayLabel, pingDesc)

  val flagSharedMod = sharedModifier(
    sharedTransitionScope,
    animatedVisibilityScope,
    key = "pop_flag_${item.pop.id}",
    useBounds = false
  )
  val nameSharedMod = sharedModifier(
    sharedTransitionScope,
    animatedVisibilityScope,
    key = "pop_name_${item.pop.id}",
    useBounds = true
  )
  val pingSharedMod = sharedModifier(
    sharedTransitionScope,
    animatedVisibilityScope,
    key = "pop_ping_${item.pop.id}",
    useBounds = true
  )

  GlassCard(
    modifier = Modifier
      .fillMaxWidth()
      .height(152.dp)
      .testTag("pop_row_${item.pop.id}"),
    cornerRadius = 20.dp,
    onClick = onClick,
    clickContentDescription = rowDesc
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .fillMaxHeight()
        .padding(14.dp),
      verticalArrangement = Arrangement.SpaceBetween
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
      ) {
        Text(
          text = item.pop.flag,
          fontSize = 26.sp,
          modifier = flagSharedMod
        )
        PingStatusChip(status = status)
      }

      Column {
        Text(
          text = title,
          style = MaterialTheme.typography.titleSmall,
          fontWeight = FontWeight.Bold,
          color = colors.textPrimary,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = nameSharedMod
        )
        Text(
          text = item.pop.id.uppercase(),
          style = MaterialTheme.typography.labelSmall,
          color = colors.textSecondary,
          maxLines = 1
        )
      }

      Column {
        AnimatedPingDisplay(
          pingMs = pingMs,
          status = status,
          usePersianDigits = usePersianDigits,
          fontSize = 22.sp,
          modifier = pingSharedMod
        )
        Spacer(modifier = Modifier.height(6.dp))
        LatencyBarTrack(barFraction = barFraction, statusColor = statusColor)
      }
    }
  }
}

@Composable
private fun LatencyBarTrack(barFraction: Float, statusColor: Color) {
  val colors = LocalRadarColors.current
  val barBrush = remember(statusColor) {
    Brush.horizontalGradient(
      listOf(statusColor.copy(alpha = 0.7f), statusColor)
    )
  }
  Box(
    modifier = Modifier
      .fillMaxWidth()
      .height(5.dp)
      .clip(CircleShape)
      .background(colors.glassSurfaceElevated)
  ) {
    Box(
      modifier = Modifier
        .fillMaxWidth(barFraction)
        .fillMaxHeight()
        .clip(CircleShape)
        .background(barBrush)
    )
  }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun sharedModifier(
  sharedTransitionScope: SharedTransitionScope?,
  animatedVisibilityScope: AnimatedVisibilityScope?,
  key: String,
  useBounds: Boolean
): Modifier {
  if (sharedTransitionScope == null || animatedVisibilityScope == null) {
    return Modifier
  }
  return with(sharedTransitionScope) {
    val state = rememberSharedContentState(key = key)
    if (useBounds) {
      Modifier.sharedBounds(
        sharedContentState = state,
        animatedVisibilityScope = animatedVisibilityScope,
        resizeMode = SharedTransitionScope.ResizeMode.ScaleToBounds()
      )
    } else {
      Modifier.sharedElement(
        state = state,
        animatedVisibilityScope = animatedVisibilityScope
      )
    }
  }
}

@Composable
fun EmptySdrCacheState(onFetchNow: () -> Unit) {
  val colors = LocalRadarColors.current
  GlassCard(modifier = Modifier.fillMaxWidth()) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(24.dp),
      horizontalAlignment = Alignment.CenterHorizontally
    ) {
      Text(
        text = stringResource(R.string.home_empty_sdr_cache),
        style = MaterialTheme.typography.bodyLarge,
        color = colors.textSecondary
      )
      Spacer(modifier = Modifier.height(12.dp))
      Button(
        onClick = onFetchNow,
        colors = ButtonDefaults.buttonColors(
          containerColor = colors.accentCyan,
          contentColor = if (colors.isDark) Color(0xFF00141A) else Color.White
        ),
        shape = RoundedCornerShape(14.dp)
      ) {
        Text(
          text = stringResource(R.string.home_fetch_sdr_now),
          fontWeight = FontWeight.Bold
        )
      }
    }
  }
}

@Composable
fun EmptyFilteredState(onClearFilters: () -> Unit) {
  val colors = LocalRadarColors.current
  GlassCard(modifier = Modifier.fillMaxWidth()) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(24.dp),
      horizontalAlignment = Alignment.CenterHorizontally
    ) {
      Text(
        text = stringResource(R.string.home_no_pops_match),
        style = MaterialTheme.typography.bodyLarge,
        color = colors.textSecondary
      )
      Spacer(modifier = Modifier.height(10.dp))
      TextButton(onClick = onClearFilters) {
        Text(
          text = stringResource(R.string.home_clear_filters),
          color = colors.accentCyan,
          fontWeight = FontWeight.Bold
        )
      }
    }
  }
}
