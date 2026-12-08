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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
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
import com.example.R
import com.example.core.model.SdrPopWithPing
import com.example.core.model.SmartRecommendation
import com.example.core.util.NumberFormatter
import com.example.shared.AnimatedPingDisplay
import com.example.shared.GlassCard
import com.example.shared.PingStatusChip
import com.example.ui.theme.LocalRadarColors
import com.example.ui.theme.numericDisplayFont
import com.example.ui.theme.pingStatusColor
import kotlinx.collections.immutable.ImmutableList
import kotlin.math.abs

@Composable
fun BentoQuickStatCard(
  title: String,
  value: String,
  subtitle: String,
  icon: ImageVector,
  accent: Color,
  usePersianDigits: Boolean,
  modifier: Modifier = Modifier
) {
  val colors = LocalRadarColors.current
  GlassCard(
    modifier = modifier
      .fillMaxWidth()
      .height(126.dp),
    cornerRadius = 22.dp,
    glowColor = accent.copy(alpha = 0.55f)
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
          text = title,
          style = MaterialTheme.typography.labelMedium,
          color = colors.textSecondary,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f)
        )
        Box(
          modifier = Modifier
            .size(28.dp)
            .clip(CircleShape)
            .background(accent.copy(alpha = 0.16f)),
          contentAlignment = Alignment.Center
        ) {
          Icon(
            imageVector = icon,
            contentDescription = null,
            tint = accent,
            modifier = Modifier.size(16.dp)
          )
        }
      }

      Text(
        text = value,
        fontFamily = numericDisplayFont(usePersianDigits),
        fontSize = 26.sp,
        fontWeight = FontWeight.Bold,
        color = colors.textPrimary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
      )

      Text(
        text = subtitle,
        style = MaterialTheme.typography.labelSmall,
        color = accent,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
      )
    }
  }
}

@Composable
fun BentoQuickStatsRow(
  allPops: ImmutableList<SdrPopWithPing>,
  usePersianDigits: Boolean,
  modifier: Modifier = Modifier
) {
  val colors = LocalRadarColors.current
  val scannedPops = remember(allPops) { allPops.mapNotNull { it.pingResult } }
  val optimalCount = remember(scannedPops) {
    scannedPops.count { (it.avgPingMs ?: Int.MAX_VALUE) <= 60 }
  }
  val avgPingValue = remember(scannedPops) {
    val reachable = scannedPops.mapNotNull { it.avgPingMs }
    if (reachable.isNotEmpty()) reachable.average().toInt() else null
  }
  val avgStability = remember(scannedPops) {
    if (scannedPops.isNotEmpty()) scannedPops.map { it.stabilityScore }.average().toInt() else null
  }
  val unitMs = stringResource(R.string.unit_ms)
  val untestedLabel = stringResource(R.string.ping_untested)
  val avgPingText = remember(avgPingValue, usePersianDigits, unitMs, untestedLabel) {
    if (avgPingValue != null) {
      "${NumberFormatter.formatInt(avgPingValue, usePersianDigits)} $unitMs"
    } else {
      untestedLabel
    }
  }
  val coverageValue = remember(scannedPops.size, allPops.size, usePersianDigits) {
    "${NumberFormatter.formatInt(scannedPops.size, usePersianDigits)}/${
      NumberFormatter.formatInt(allPops.size, usePersianDigits)
    }"
  }

  Row(
    modifier = modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.spacedBy(10.dp)
  ) {
    BentoQuickStatCard(
      title = stringResource(R.string.bento_coverage_title),
      value = coverageValue,
      subtitle = stringResource(
        R.string.bento_optimal_sub,
        NumberFormatter.formatInt(optimalCount, usePersianDigits)
      ),
      icon = Icons.Rounded.Radar,
      accent = colors.accentCyan,
      usePersianDigits = usePersianDigits,
      modifier = Modifier
        .weight(1f)
        .testTag("bento_stat_coverage")
    )
    BentoQuickStatCard(
      title = stringResource(R.string.bento_avg_ping_title),
      value = avgPingText,
      subtitle = if (avgStability != null) {
        stringResource(
          R.string.bento_stability_sub,
          NumberFormatter.formatInt(avgStability, usePersianDigits)
        )
      } else {
        stringResource(R.string.bento_ready_sub)
      },
      icon = Icons.Rounded.Speed,
      accent = colors.accentGreen,
      usePersianDigits = usePersianDigits,
      modifier = Modifier
        .weight(1f)
        .testTag("bento_stat_avg_ping")
    )
  }
}

@Composable
fun SmartRecommendationCard(
  recommendation: SmartRecommendation,
  isPersian: Boolean,
  usePersianDigits: Boolean,
  onClick: () -> Unit
) {
  val colors = LocalRadarColors.current
  val pop = recommendation.pop.pop
  val formattedHour = "${NumberFormatter.formatInt(recommendation.targetHour, usePersianDigits).padStart(2, '0')}:00"
  val samplesStr = NumberFormatter.formatInt(recommendation.sampleCount, usePersianDigits)
  val expectedPingStr = NumberFormatter.formatInt(recommendation.expectedPingMs, usePersianDigits)
  val stabilityStr = NumberFormatter.formatInt(recommendation.hourlyStabilityScore, usePersianDigits)

  GlassCard(
    modifier = Modifier
      .fillMaxWidth()
      .testTag("smart_recommendation_card"),
    cornerRadius = 20.dp,
    glowColor = colors.accentPurple,
    onClick = onClick
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 14.dp, vertical = 12.dp),
      verticalAlignment = Alignment.CenterVertically
    ) {
      Icon(
        imageVector = Icons.Rounded.AutoAwesome,
        contentDescription = null,
        tint = colors.accentPurple,
        modifier = Modifier.size(22.dp)
      )
      Spacer(modifier = Modifier.width(10.dp))
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = stringResource(R.string.advisor_badge),
          style = MaterialTheme.typography.labelSmall,
          color = colors.accentPurple,
          fontWeight = FontWeight.Bold
        )
        Text(
          text = "${pop.flag} ${pop.localizedDisplayTitle(isPersian)}",
          style = MaterialTheme.typography.titleMedium,
          color = colors.textPrimary,
          fontWeight = FontWeight.Bold,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis
        )
        Text(
          text = if (recommendation.usedHourWindow) {
            stringResource(R.string.advisor_window_insight, samplesStr, formattedHour, stabilityStr)
          } else {
            stringResource(R.string.advisor_24h_insight, samplesStr, stabilityStr)
          },
          style = MaterialTheme.typography.labelSmall,
          color = colors.textSecondary
        )
      }
      Spacer(modifier = Modifier.width(8.dp))
      Column(horizontalAlignment = Alignment.End) {
        Text(
          text = "$expectedPingStr ${stringResource(R.string.unit_ms)}",
          style = MaterialTheme.typography.titleMedium,
          color = colors.accentCyan,
          fontWeight = FontWeight.Bold
        )
        if (recommendation.deltaFrom24hMs != 0) {
          val sign = if (recommendation.deltaFrom24hMs > 0) "+" else "-"
          val deltaVal = NumberFormatter.formatInt(abs(recommendation.deltaFrom24hMs), usePersianDigits)
          Text(
            text = "$sign$deltaVal ms vs 24h",
            style = MaterialTheme.typography.labelSmall,
            color = if (recommendation.deltaFrom24hMs <= 0) colors.accentGreen else colors.accentYellow
          )
        }
      }
    }
  }
}

@Composable
fun BestPopHeroCard(
  bestPop: SdrPopWithPing?,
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
    glowColor = colors.accentCyan,
    enableShimmer = bestPop != null,
    elevated = true,
    onClick = bestPop?.let { item -> { onClick(item) } }
  ) {
    if (bestPop == null) {
      Column(modifier = Modifier.padding(20.dp)) {
        Box(
          modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(colors.accentCyan.copy(alpha = 0.16f))
            .padding(horizontal = 10.dp, vertical = 4.dp)
        ) {
          Text(
            text = stringResource(R.string.home_best_pop_badge),
            style = MaterialTheme.typography.labelSmall,
            color = colors.accentCyan,
            fontWeight = FontWeight.Bold
          )
        }
        Spacer(modifier = Modifier.height(10.dp))
        Text(
          text = stringResource(R.string.home_best_pop_empty_title),
          style = MaterialTheme.typography.titleLarge,
          color = colors.textPrimary
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
          text = stringResource(R.string.home_best_pop_empty_subtitle),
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
          Spacer(modifier = Modifier.height(12.dp))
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
          Spacer(modifier = Modifier.height(10.dp))
          if (ping != null) {
            val lossPart = if (ping.packetLossPercent > 0) {
              "  •  ${stringResource(R.string.detail_packet_loss)}: ${
                NumberFormatter.formatInt(ping.packetLossPercent, usePersianDigits)
              }${stringResource(R.string.unit_percent)}"
            } else {
              ""
            }
            Text(
              text = "${stringResource(R.string.detail_jitter)}: ${
                NumberFormatter.formatInt(ping.jitterMs, usePersianDigits)
              } ${stringResource(R.string.unit_ms)}$lossPart  •  ${stringResource(R.string.detail_stability_score)}: ${
                NumberFormatter.formatInt(ping.stabilityScore, usePersianDigits)
              }${stringResource(R.string.unit_percent)}",
              style = MaterialTheme.typography.labelMedium,
              color = colors.textSecondary
            )
          }
        }

        Column(horizontalAlignment = Alignment.End) {
          AnimatedPingDisplay(
            pingMs = ping?.avgPingMs,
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
  val pingMs = item.pingResult?.avgPingMs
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
  val pingMs = item.pingResult?.avgPingMs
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
