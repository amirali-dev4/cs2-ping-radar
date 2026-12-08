package com.example.features.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CompareArrows
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Sort
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.core.model.Continent
import com.example.core.model.SdrPopWithPing
import com.example.core.model.SortMode
import com.example.core.util.NumberFormatter
import com.example.features.radar.RadarUiState
import com.example.shared.AnimatedPingDisplay
import com.example.shared.CyberBackground
import com.example.shared.GlassCard
import com.example.shared.GlassSkeletonRow
import com.example.shared.LocalActiveLocale
import com.example.shared.PingStatusChip
import com.example.shared.RadarLogoEmblem
import com.example.ui.theme.LocalRadarColors
import com.example.ui.theme.pingStatusColor
import kotlinx.coroutines.delay

@Composable
fun HomeScreen(
  uiState: RadarUiState,
  onStartScan: () -> Unit,
  onRefreshSdrList: () -> Unit,
  onSelectContinent: (Continent) -> Unit,
  onSelectSortMode: (SortMode) -> Unit,
  onSearchQueryChange: (String) -> Unit,
  onPopClick: (String) -> Unit,
  onOpenCompare: () -> Unit,
  onOpenSettings: () -> Unit,
  modifier: Modifier = Modifier
) {
  val colors = LocalRadarColors.current
  val localeInfo = LocalActiveLocale.current
  val haptics = LocalHapticFeedback.current
  var showSearchBar by remember { mutableStateOf(false) }

  CyberBackground(modifier = modifier) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
      val isWide = maxWidth >= 720.dp

      Column(
        modifier = Modifier
          .fillMaxSize()
          .statusBarsPadding()
      ) {
        HomeHeader(
          uiState = uiState,
          showSearchBar = showSearchBar,
          onToggleSearch = {
            showSearchBar = !showSearchBar
            if (!showSearchBar) onSearchQueryChange("")
          },
          onOpenCompare = onOpenCompare,
          onOpenSettings = onOpenSettings
        )

        AnimatedVisibility(visible = showSearchBar) {
          OutlinedTextField(
            value = uiState.searchQuery,
            onValueChange = onSearchQueryChange,
            placeholder = {
              Text(
                text = stringResource(R.string.home_search_hint),
                style = MaterialTheme.typography.bodyMedium
              )
            },
            leadingIcon = {
              Icon(Icons.Rounded.Search, contentDescription = null)
            },
            trailingIcon = {
              if (uiState.searchQuery.isNotEmpty()) {
                IconButton(onClick = { onSearchQueryChange("") }) {
                  Icon(
                    Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.cd_clear_search)
                  )
                }
              }
            },
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            colors = OutlinedTextFieldDefaults.colors(
              focusedBorderColor = colors.accentCyan,
              unfocusedBorderColor = colors.glassBorderStart,
              focusedTextColor = colors.textPrimary,
              unfocusedTextColor = colors.textPrimary,
              focusedContainerColor = colors.glassSurface,
              unfocusedContainerColor = colors.glassSurface
            ),
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 16.dp, vertical = 4.dp)
              .testTag("home_search_input")
          )
        }

        if (uiState.scanProgress.isScanning) {
          Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically
            ) {
              Text(
                text = stringResource(
                  R.string.home_scanning,
                  uiState.scanProgress.currentPopLabel.ifBlank { "..." }
                ),
                style = MaterialTheme.typography.labelMedium,
                color = colors.accentCyan,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
              )
              Spacer(modifier = Modifier.width(8.dp))
              Text(
                text = "${
                  NumberFormatter.formatInt(
                    uiState.scanProgress.completedCount,
                    uiState.preferences.usePersianDigits
                  )
                }/${
                  NumberFormatter.formatInt(
                    uiState.scanProgress.totalCount,
                    uiState.preferences.usePersianDigits
                  )
                }",
                style = MaterialTheme.typography.labelMedium,
                color = colors.textSecondary
              )
            }
            Spacer(modifier = Modifier.height(6.dp))
            LinearProgressIndicator(
              progress = { uiState.scanProgress.fraction },
              modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(CircleShape),
              color = colors.accentCyan,
              trackColor = colors.glassSurfaceElevated
            )
          }
        }

        if (isWide) {
          Row(
            modifier = Modifier
              .fillMaxSize()
              .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp)
          ) {
            Column(
              modifier = Modifier
                .weight(0.42f)
                .fillMaxHeight()
                .padding(top = 8.dp),
              verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
              BestPopHeroCard(
                bestPop = uiState.bestPop,
                isPersian = localeInfo.isPersian,
                usePersianDigits = uiState.preferences.usePersianDigits,
                onClick = { item -> onPopClick(item.pop.id) }
              )
              uiState.smartRecommendation?.let { rec ->
                SmartRecommendationCard(
                  recommendation = rec,
                  isPersian = localeInfo.isPersian,
                  usePersianDigits = uiState.preferences.usePersianDigits,
                  onClick = { onPopClick(rec.pop.pop.id) }
                )
              }
              ValveSdrInfoBanner()
              SortAndRegionSection(
                selectedContinent = uiState.selectedContinent,
                sortMode = uiState.sortMode,
                onSelectContinent = onSelectContinent,
                onSelectSortMode = onSelectSortMode
              )
            }
            Box(
              modifier = Modifier
                .weight(0.58f)
                .fillMaxHeight()
            ) {
              PopListContent(
                uiState = uiState,
                isPersian = localeInfo.isPersian,
                onPopClick = onPopClick,
                onRefreshSdrList = onRefreshSdrList,
                onClearFilters = {
                  onSelectContinent(Continent.ALL)
                  onSearchQueryChange("")
                }
              )
            }
          }
        } else {
          LazyColumn(
            modifier = Modifier
              .fillMaxSize()
              .testTag("home_lazy_column"),
            contentPadding = PaddingValues(
              start = 16.dp,
              end = 16.dp,
              top = 8.dp,
              bottom = 100.dp
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp)
          ) {
            item(key = "best_hero") {
              BestPopHeroCard(
                bestPop = uiState.bestPop,
                isPersian = localeInfo.isPersian,
                usePersianDigits = uiState.preferences.usePersianDigits,
                onClick = { item -> onPopClick(item.pop.id) }
              )
            }

            if (uiState.smartRecommendation != null) {
              item(key = "smart_advisor") {
                SmartRecommendationCard(
                  recommendation = uiState.smartRecommendation,
                  isPersian = localeInfo.isPersian,
                  usePersianDigits = uiState.preferences.usePersianDigits,
                  onClick = { onPopClick(uiState.smartRecommendation.pop.pop.id) }
                )
              }
            }

            item(key = "sdr_info_banner") {
              ValveSdrInfoBanner()
            }

            item(key = "controls") {
              SortAndRegionSection(
                selectedContinent = uiState.selectedContinent,
                sortMode = uiState.sortMode,
                onSelectContinent = onSelectContinent,
                onSelectSortMode = onSelectSortMode
              )
            }

            if (uiState.isInitialLoading || uiState.isRefreshingSdrList) {
              items(5) {
                GlassSkeletonRow()
              }
            } else if (uiState.allPops.isEmpty()) {
              item(key = "empty_sdr") {
                EmptySdrCacheState(onFetchNow = onRefreshSdrList)
              }
            } else if (uiState.filteredPops.isEmpty()) {
              item(key = "empty_filtered") {
                EmptyFilteredState(
                  onClearFilters = {
                    onSelectContinent(Continent.ALL)
                    onSearchQueryChange("")
                  }
                )
              }
            } else {
              itemsIndexed(
                items = uiState.filteredPops,
                key = { _, item -> item.pop.id }
              ) { index, item ->
                StaggeredPopItem(index = index) {
                  SdrPopPingRow(
                    item = item,
                    isPersian = localeInfo.isPersian,
                    usePersianDigits = uiState.preferences.usePersianDigits,
                    onClick = { onPopClick(item.pop.id) }
                  )
                }
              }
            }
          }
        }
      }

      val pulseTransition = rememberInfiniteTransition(label = "fabPulse")
      val fabScale by pulseTransition.animateFloat(
        initialValue = 1f,
        targetValue = if (uiState.scanProgress.isScanning) 1.0f else 1.045f,
        animationSpec = infiniteRepeatable(
          animation = tween(950, easing = FastOutSlowInEasing),
          repeatMode = RepeatMode.Reverse
        ),
        label = "fabScale"
      )

      FloatingActionButton(
        onClick = {
          haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
          onStartScan()
        },
        containerColor = if (uiState.scanProgress.isScanning) colors.accentPurple else colors.accentCyan,
        contentColor = if (colors.isDark && !uiState.scanProgress.isScanning) Color(0xFF00141A) else Color.White,
        elevation = FloatingActionButtonDefaults.elevation(defaultElevation = 8.dp),
        shape = RoundedCornerShape(50),
        modifier = Modifier
          .align(Alignment.BottomEnd)
          .padding(end = 16.dp, bottom = 16.dp)
          .scale(fabScale)
          .testTag("start_ping_test_fab")
      ) {
        Row(
          modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
          verticalAlignment = Alignment.CenterVertically
        ) {
          Icon(
            imageVector = if (uiState.scanProgress.isScanning) Icons.Rounded.Radar else Icons.Rounded.Bolt,
            contentDescription = null,
            modifier = Modifier.size(20.dp)
          )
          Spacer(modifier = Modifier.width(8.dp))
          Text(
            text = stringResource(
              if (uiState.scanProgress.isScanning) R.string.status_probing else R.string.home_start_ping_test
            ),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold
          )
        }
      }
    }
  }
}

@Composable
private fun ValveSdrInfoBanner() {
  val colors = LocalRadarColors.current
  GlassCard(
    modifier = Modifier
      .fillMaxWidth()
      .testTag("sdr_info_banner"),
    cornerRadius = 16.dp
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 14.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically
    ) {
      Icon(
        imageVector = Icons.Rounded.Info,
        contentDescription = null,
        tint = colors.accentCyan,
        modifier = Modifier.size(18.dp)
      )
      Spacer(modifier = Modifier.width(10.dp))
      Text(
        text = stringResource(R.string.home_sdr_info_banner),
        style = MaterialTheme.typography.bodyMedium,
        color = colors.textSecondary
      )
    }
  }
}

@Composable
private fun HomeHeader(
  uiState: RadarUiState,
  showSearchBar: Boolean,
  onToggleSearch: () -> Unit,
  onOpenCompare: () -> Unit,
  onOpenSettings: () -> Unit
) {
  val colors = LocalRadarColors.current
  val localeInfo = LocalActiveLocale.current

  Row(
    modifier = Modifier
      .fillMaxWidth()
      .padding(horizontal = 16.dp, vertical = 10.dp),
    verticalAlignment = Alignment.CenterVertically
  ) {
    RadarLogoEmblem(
      size = 38.dp,
      animated = uiState.scanProgress.isScanning || uiState.isRefreshingSdrList
    )
    Spacer(modifier = Modifier.width(10.dp))
    Column(modifier = Modifier.weight(1f)) {
      Text(
        text = stringResource(R.string.app_name),
        style = MaterialTheme.typography.titleLarge,
        color = colors.textPrimary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
      )
      val subtitleText = if (uiState.lastScanTimeMillis != null) {
        stringResource(
          R.string.home_last_scan,
          NumberFormatter.formatTime(
            uiState.lastScanTimeMillis,
            localeInfo.locale,
            uiState.preferences.usePersianDigits
          )
        )
      } else {
        stringResource(
          R.string.home_pops_count,
          NumberFormatter.formatInt(
            uiState.allPops.size,
            uiState.preferences.usePersianDigits
          )
        )
      }
      Text(
        text = subtitleText,
        style = MaterialTheme.typography.labelSmall,
        color = colors.textSecondary
      )
    }

    IconButton(
      onClick = onOpenCompare,
      modifier = Modifier
        .minimumInteractiveComponentSize()
        .testTag("home_compare_button")
    ) {
      Icon(
        imageVector = Icons.Rounded.CompareArrows,
        contentDescription = stringResource(R.string.cd_compare_routes),
        tint = colors.accentPurple
      )
    }

    IconButton(
      onClick = onToggleSearch,
      modifier = Modifier
        .minimumInteractiveComponentSize()
        .testTag("home_search_button")
    ) {
      Icon(
        imageVector = if (showSearchBar) Icons.Rounded.Close else Icons.Rounded.Search,
        contentDescription = stringResource(R.string.cd_search),
        tint = colors.accentCyan
      )
    }

    IconButton(
      onClick = onOpenSettings,
      modifier = Modifier
        .minimumInteractiveComponentSize()
        .testTag("home_settings_button")
    ) {
      Icon(
        imageVector = Icons.Rounded.Settings,
        contentDescription = stringResource(R.string.cd_settings),
        tint = colors.textPrimary
      )
    }
  }
}

@Composable
private fun SmartRecommendationCard(
  recommendation: com.example.core.model.SmartRecommendation,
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
    cornerRadius = 18.dp,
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
          val deltaVal = NumberFormatter.formatInt(kotlin.math.abs(recommendation.deltaFrom24hMs), usePersianDigits)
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
private fun BestPopHeroCard(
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
          Box(
            modifier = Modifier
              .clip(RoundedCornerShape(50))
              .background(
                Brush.horizontalGradient(
                  listOf(
                    colors.accentCyan.copy(alpha = 0.22f),
                    colors.accentPurple.copy(alpha = 0.22f)
                  )
                )
              )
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
            Text(
              text = "${stringResource(R.string.detail_jitter)}: ${
                NumberFormatter.formatInt(ping.jitterMs, usePersianDigits)
              } ${stringResource(R.string.unit_ms)}  •  ${stringResource(R.string.detail_stability_score)}: ${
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

@Composable
private fun SortAndRegionSection(
  selectedContinent: Continent,
  sortMode: SortMode,
  onSelectContinent: (Continent) -> Unit,
  onSelectSortMode: (SortMode) -> Unit
) {
  val colors = LocalRadarColors.current
  val haptics = LocalHapticFeedback.current

  Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
      Icon(
        imageVector = Icons.Rounded.Sort,
        contentDescription = null,
        tint = colors.accentCyan,
        modifier = Modifier.size(18.dp)
      )
      Text(
        text = stringResource(R.string.home_sort_label),
        style = MaterialTheme.typography.labelMedium,
        color = colors.textSecondary
      )
      LazyRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.weight(1f)
      ) {
        items(SortMode.entries) { mode ->
          val selected = sortMode == mode
          Box(
            modifier = Modifier
              .clip(RoundedCornerShape(50))
              .background(
                if (selected) colors.accentPurple.copy(alpha = 0.25f) else colors.glassSurface
              )
              .border(
                width = 1.dp,
                color = if (selected) colors.accentPurple else colors.glassBorderStart.copy(alpha = 0.35f),
                shape = RoundedCornerShape(50)
              )
              .clickable {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onSelectSortMode(mode)
              }
              .padding(horizontal = 12.dp, vertical = 6.dp)
              .testTag("sort_${mode.name.lowercase()}")
          ) {
            Text(
              text = stringResource(mode.labelRes),
              style = MaterialTheme.typography.labelMedium,
              color = if (selected) colors.textPrimary else colors.textSecondary,
              fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
            )
          }
        }
      }
    }

    LazyRow(
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      modifier = Modifier.fillMaxWidth()
    ) {
      items(Continent.entries) { continent ->
        val selected = selectedContinent == continent
        Box(
          modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(
              if (selected) colors.accentCyan.copy(alpha = 0.20f) else colors.glassSurface
            )
            .border(
              width = 1.dp,
              color = if (selected) colors.accentCyan else colors.glassBorderStart.copy(alpha = 0.4f),
              shape = RoundedCornerShape(14.dp)
            )
            .clickable {
              haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
              onSelectContinent(continent)
            }
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .testTag("continent_${continent.name.lowercase()}")
        ) {
          Text(
            text = stringResource(continent.labelRes),
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) colors.accentCyan else colors.textSecondary,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
          )
        }
      }
    }
  }
}

@Composable
private fun PopListContent(
  uiState: RadarUiState,
  isPersian: Boolean,
  onPopClick: (String) -> Unit,
  onRefreshSdrList: () -> Unit,
  onClearFilters: () -> Unit
) {
  LazyColumn(
    modifier = Modifier.fillMaxSize(),
    contentPadding = PaddingValues(top = 8.dp, bottom = 100.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp)
  ) {
    if (uiState.isInitialLoading || uiState.isRefreshingSdrList) {
      items(5) { GlassSkeletonRow() }
    } else if (uiState.allPops.isEmpty()) {
      item { EmptySdrCacheState(onFetchNow = onRefreshSdrList) }
    } else if (uiState.filteredPops.isEmpty()) {
      item { EmptyFilteredState(onClearFilters = onClearFilters) }
    } else {
      itemsIndexed(
        items = uiState.filteredPops,
        key = { _, item -> item.pop.id }
      ) { index, item ->
        StaggeredPopItem(index = index) {
          SdrPopPingRow(
            item = item,
            isPersian = isPersian,
            usePersianDigits = uiState.preferences.usePersianDigits,
            onClick = { onPopClick(item.pop.id) }
          )
        }
      }
    }
  }
}

@Composable
private fun StaggeredPopItem(
  index: Int,
  content: @Composable () -> Unit
) {
  var visible by remember { mutableStateOf(index > 10) }
  LaunchedEffect(Unit) {
    if (!visible) {
      delay((index.coerceAtMost(10) * 50L))
      visible = true
    }
  }
  val progress by animateFloatAsState(
    targetValue = if (visible) 1f else 0f,
    animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing),
    label = "staggerAlpha"
  )
  Box(
    modifier = Modifier.graphicsLayer {
      alpha = progress
      translationY = (1f - progress) * 18.dp.toPx()
    }
  ) {
    content()
  }
}

@Composable
fun SdrPopPingRow(
  item: SdrPopWithPing,
  isPersian: Boolean,
  usePersianDigits: Boolean,
  onClick: () -> Unit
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

  GlassCard(
    modifier = Modifier
      .fillMaxWidth()
      .testTag("pop_row_${item.pop.id}"),
    cornerRadius = 18.dp,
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
        fontSize = 28.sp
      )
      Spacer(modifier = Modifier.width(12.dp))
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = title,
          style = MaterialTheme.typography.titleMedium,
          color = colors.textPrimary,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis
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
        Box(
          modifier = Modifier
            .fillMaxWidth()
            .height(6.dp)
            .clip(CircleShape)
            .background(colors.glassSurfaceElevated)
        ) {
          Box(
            modifier = Modifier
              .fillMaxWidth(barFraction)
              .fillMaxHeight()
              .clip(CircleShape)
              .background(
                Brush.horizontalGradient(
                  listOf(statusColor.copy(alpha = 0.7f), statusColor)
                )
              )
          )
        }
      }
      Spacer(modifier = Modifier.width(14.dp))
      Column(horizontalAlignment = Alignment.End) {
        AnimatedPingDisplay(
          pingMs = pingMs,
          status = status,
          usePersianDigits = usePersianDigits,
          fontSize = 24.sp
        )
        Spacer(modifier = Modifier.height(4.dp))
        PingStatusChip(status = status)
      }
    }
  }
}

@Composable
private fun EmptySdrCacheState(onFetchNow: () -> Unit) {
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
private fun EmptyFilteredState(onClearFilters: () -> Unit) {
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
