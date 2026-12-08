package com.example.features.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CompareArrows
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Sort
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.model.Continent
import com.example.core.model.SortMode
import com.example.core.util.NumberFormatter
import com.example.features.radar.RadarUiState
import com.example.shared.CyberBackground
import com.example.shared.GlassCard
import com.example.shared.GlassSkeletonRow
import com.example.shared.LocalActiveLocale
import com.example.shared.RadarHaptics
import com.example.shared.RadarLogoEmblem
import com.example.shared.rememberRadarHaptics
import com.example.ui.theme.LocalRadarColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop

@OptIn(ExperimentalSharedTransitionApi::class)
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
  sharedTransitionScope: SharedTransitionScope? = null,
  animatedVisibilityScope: AnimatedVisibilityScope? = null,
  modifier: Modifier = Modifier
) {
  val colors = LocalRadarColors.current
  val localeInfo = LocalActiveLocale.current
  val radarHaptics = rememberRadarHaptics()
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
            radarHaptics.selectionTick()
            showSearchBar = !showSearchBar
            if (!showSearchBar) onSearchQueryChange("")
          },
          onOpenCompare = {
            radarHaptics.selectionTick()
            onOpenCompare()
          },
          onOpenSettings = {
            radarHaptics.selectionTick()
            onOpenSettings()
          }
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
              BentoQuickStatsRow(
                allPops = uiState.allPops,
                usePersianDigits = uiState.preferences.usePersianDigits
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
              PopBentoGridContent(
                uiState = uiState,
                isPersian = localeInfo.isPersian,
                onPopClick = onPopClick,
                onRefreshSdrList = onRefreshSdrList,
                onClearFilters = {
                  onSelectContinent(Continent.ALL)
                  onSearchQueryChange("")
                },
                sharedTransitionScope = sharedTransitionScope,
                animatedVisibilityScope = animatedVisibilityScope
              )
            }
          }
        } else {
          val gridState = rememberLazyGridState()
          AttachScrollHaptics(gridState = gridState)

          val scannedPops = remember(uiState.allPops) {
            uiState.allPops.mapNotNull { it.pingResult }
          }
          val reachablePings = remember(scannedPops) {
            scannedPops.mapNotNull { it.avgPingMs }
          }
          val optimalCount = remember(scannedPops) {
            scannedPops.count { (it.avgPingMs ?: Int.MAX_VALUE) <= 60 }
          }
          val avgPingText = if (reachablePings.isNotEmpty()) {
            "${NumberFormatter.formatInt(reachablePings.average().toInt(), uiState.preferences.usePersianDigits)} ${stringResource(R.string.unit_ms)}"
          } else {
            stringResource(R.string.ping_untested)
          }
          val avgStability = if (scannedPops.isNotEmpty()) {
            scannedPops.map { it.stabilityScore }.average().toInt()
          } else {
            null
          }
          val coverageValue = "${NumberFormatter.formatInt(scannedPops.size, uiState.preferences.usePersianDigits)}/${
            NumberFormatter.formatInt(uiState.allPops.size, uiState.preferences.usePersianDigits)
          }"

          LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            state = gridState,
            modifier = Modifier
              .fillMaxSize()
              .testTag("home_lazy_column"),
            contentPadding = PaddingValues(
              start = 16.dp,
              end = 16.dp,
              top = 8.dp,
              bottom = 104.dp
            ),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
          ) {
            item(key = "best_hero", span = { GridItemSpan(2) }) {
              BestPopHeroCard(
                bestPop = uiState.bestPop,
                isPersian = localeInfo.isPersian,
                usePersianDigits = uiState.preferences.usePersianDigits,
                onClick = { item -> onPopClick(item.pop.id) }
              )
            }

            item(key = "bento_coverage", span = { GridItemSpan(1) }) {
              BentoQuickStatCard(
                title = stringResource(R.string.bento_coverage_title),
                value = coverageValue,
                subtitle = stringResource(
                  R.string.bento_optimal_sub,
                  NumberFormatter.formatInt(optimalCount, uiState.preferences.usePersianDigits)
                ),
                icon = Icons.Rounded.Radar,
                accent = colors.accentCyan,
                usePersianDigits = uiState.preferences.usePersianDigits,
                modifier = Modifier.testTag("bento_stat_coverage")
              )
            }

            item(key = "bento_avg_ping", span = { GridItemSpan(1) }) {
              BentoQuickStatCard(
                title = stringResource(R.string.bento_avg_ping_title),
                value = avgPingText,
                subtitle = if (avgStability != null) {
                  stringResource(
                    R.string.bento_stability_sub,
                    NumberFormatter.formatInt(avgStability, uiState.preferences.usePersianDigits)
                  )
                } else {
                  stringResource(R.string.bento_ready_sub)
                },
                icon = Icons.Rounded.Speed,
                accent = colors.accentGreen,
                usePersianDigits = uiState.preferences.usePersianDigits,
                modifier = Modifier.testTag("bento_stat_avg_ping")
              )
            }

            if (uiState.smartRecommendation != null) {
              item(key = "smart_advisor", span = { GridItemSpan(2) }) {
                SmartRecommendationCard(
                  recommendation = uiState.smartRecommendation,
                  isPersian = localeInfo.isPersian,
                  usePersianDigits = uiState.preferences.usePersianDigits,
                  onClick = { onPopClick(uiState.smartRecommendation.pop.pop.id) }
                )
              }
            }

            item(key = "sdr_info_banner", span = { GridItemSpan(2) }) {
              ValveSdrInfoBanner()
            }

            item(key = "controls", span = { GridItemSpan(2) }) {
              SortAndRegionSection(
                selectedContinent = uiState.selectedContinent,
                sortMode = uiState.sortMode,
                onSelectContinent = onSelectContinent,
                onSelectSortMode = onSelectSortMode
              )
            }

            if (uiState.isInitialLoading || uiState.isRefreshingSdrList) {
              items(5, span = { GridItemSpan(2) }) {
                GlassSkeletonRow()
              }
            } else if (uiState.allPops.isEmpty()) {
              item(key = "empty_sdr", span = { GridItemSpan(2) }) {
                EmptySdrCacheState(onFetchNow = onRefreshSdrList)
              }
            } else if (uiState.filteredPops.isEmpty()) {
              item(key = "empty_filtered", span = { GridItemSpan(2) }) {
                EmptyFilteredState(
                  onClearFilters = {
                    onSelectContinent(Continent.ALL)
                    onSearchQueryChange("")
                  }
                )
              }
            } else {
              val lastIdx = uiState.filteredPops.lastIndex
              itemsIndexed(
                items = uiState.filteredPops,
                key = { _, item -> item.pop.id },
                span = { index, _ ->
                  val isWideBento = index % 3 == 0 || (index == lastIdx && index % 3 == 1)
                  GridItemSpan(if (isWideBento) 2 else 1)
                }
              ) { index, item ->
                val isWideBento = index % 3 == 0 || (index == lastIdx && index % 3 == 1)
                StaggeredPopItem(index = index) {
                  if (isWideBento) {
                    SdrPopPingRow(
                      item = item,
                      isPersian = localeInfo.isPersian,
                      usePersianDigits = uiState.preferences.usePersianDigits,
                      onClick = { onPopClick(item.pop.id) },
                      sharedTransitionScope = sharedTransitionScope,
                      animatedVisibilityScope = animatedVisibilityScope
                    )
                  } else {
                    SdrPopBentoTile(
                      item = item,
                      isPersian = localeInfo.isPersian,
                      usePersianDigits = uiState.preferences.usePersianDigits,
                      onClick = { onPopClick(item.pop.id) },
                      sharedTransitionScope = sharedTransitionScope,
                      animatedVisibilityScope = animatedVisibilityScope
                    )
                  }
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
          radarHaptics.heavyThud()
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
private fun AttachScrollHaptics(gridState: LazyGridState) {
  val radarHaptics = rememberRadarHaptics()
  LaunchedEffect(gridState) {
    snapshotFlow { gridState.firstVisibleItemIndex }
      .distinctUntilChanged()
      .drop(1)
      .collect {
        if (gridState.isScrollInProgress) {
          radarHaptics.scrollTick()
        }
      }
  }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun PopBentoGridContent(
  uiState: RadarUiState,
  isPersian: Boolean,
  onPopClick: (String) -> Unit,
  onRefreshSdrList: () -> Unit,
  onClearFilters: () -> Unit,
  sharedTransitionScope: SharedTransitionScope?,
  animatedVisibilityScope: AnimatedVisibilityScope?
) {
  val gridState = rememberLazyGridState()
  AttachScrollHaptics(gridState = gridState)

  LazyVerticalGrid(
    columns = GridCells.Fixed(2),
    state = gridState,
    modifier = Modifier.fillMaxSize(),
    contentPadding = PaddingValues(top = 8.dp, bottom = 100.dp),
    horizontalArrangement = Arrangement.spacedBy(10.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp)
  ) {
    if (uiState.isInitialLoading || uiState.isRefreshingSdrList) {
      items(5, span = { GridItemSpan(2) }) { GlassSkeletonRow() }
    } else if (uiState.allPops.isEmpty()) {
      item(span = { GridItemSpan(2) }) { EmptySdrCacheState(onFetchNow = onRefreshSdrList) }
    } else if (uiState.filteredPops.isEmpty()) {
      item(span = { GridItemSpan(2) }) { EmptyFilteredState(onClearFilters = onClearFilters) }
    } else {
      val lastIdx = uiState.filteredPops.lastIndex
      itemsIndexed(
        items = uiState.filteredPops,
        key = { _, item -> item.pop.id },
        span = { index, _ ->
          val isWideBento = index % 3 == 0 || (index == lastIdx && index % 3 == 1)
          GridItemSpan(if (isWideBento) 2 else 1)
        }
      ) { index, item ->
        val isWideBento = index % 3 == 0 || (index == lastIdx && index % 3 == 1)
        StaggeredPopItem(index = index) {
          if (isWideBento) {
            SdrPopPingRow(
              item = item,
              isPersian = isPersian,
              usePersianDigits = uiState.preferences.usePersianDigits,
              onClick = { onPopClick(item.pop.id) },
              sharedTransitionScope = sharedTransitionScope,
              animatedVisibilityScope = animatedVisibilityScope
            )
          } else {
            SdrPopBentoTile(
              item = item,
              isPersian = isPersian,
              usePersianDigits = uiState.preferences.usePersianDigits,
              onClick = { onPopClick(item.pop.id) },
              sharedTransitionScope = sharedTransitionScope,
              animatedVisibilityScope = animatedVisibilityScope
            )
          }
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
    cornerRadius = 18.dp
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
private fun SortAndRegionSection(
  selectedContinent: Continent,
  sortMode: SortMode,
  onSelectContinent: (Continent) -> Unit,
  onSelectSortMode: (SortMode) -> Unit
) {
  val colors = LocalRadarColors.current
  val radarHaptics = rememberRadarHaptics()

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
                radarHaptics.selectionTick()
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
              radarHaptics.selectionTick()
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
private fun StaggeredPopItem(
  index: Int,
  content: @Composable () -> Unit
) {
  var visible by remember { mutableStateOf(index > 10) }
  LaunchedEffect(Unit) {
    if (!visible) {
      delay((index.coerceAtMost(10) * 45L))
      visible = true
    }
  }
  val progress by animateFloatAsState(
    targetValue = if (visible) 1f else 0f,
    animationSpec = tween(durationMillis = 250, easing = FastOutSlowInEasing),
    label = "staggerAlpha"
  )
  Box(
    modifier = Modifier.graphicsLayer {
      alpha = progress
      translationY = (1f - progress) * 16.dp.toPx()
    }
  ) {
    content()
  }
}
