package com.example

import android.os.Build
import android.os.Bundle
import android.view.Display
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Radar
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.core.model.AppThemeMode
import com.example.core.util.NumberFormatter
import com.example.features.compare.RouteCompareScreen
import com.example.features.detail.ServerDetailScreen
import com.example.features.diagnostics.icmp.IcmpDiagnosticsScreen
import com.example.features.diagnostics.icmp.IcmpDiagnosticsViewModel
import com.example.features.home.HomeScreen
import com.example.features.map.WorldMapScreen
import com.example.features.radar.RadarToast
import com.example.features.radar.RadarViewModel
import com.example.features.settings.SettingsScreen
import com.example.features.splash.OnboardingScreen
import com.example.features.splash.SplashScreen
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import com.example.shared.LiquidGlassSurface
import com.example.shared.LocalActiveLocale
import com.example.shared.ProvideAppLocale
import com.example.shared.RadarHaptics
import com.example.shared.applyWindowHighRefreshRateHint
import com.example.shared.preferredHighFrameRate
import com.example.ui.theme.CS2PingRadarTheme
import com.example.ui.theme.LocalRadarColors
import kotlinx.coroutines.launch

object RadarRoutes {
  const val SPLASH = "splash"
  const val ONBOARDING = "onboarding"
  const val HOME = "home"
  const val MAP = "map"
  const val SETTINGS = "settings"
  const val COMPARE = "compare"
  const val ICMP_DIAGNOSTICS = "icmp_diagnostics"
  const val DETAIL_PATTERN = "detail/{popId}"
  fun detail(popId: String) = "detail/$popId"
}

private data class TopLevelDestination(
  val route: String,
  val labelRes: Int,
  val selectedIcon: ImageVector,
  val unselectedIcon: ImageVector,
  val tag: String
)

private val TOP_DESTINATIONS = listOf(
  TopLevelDestination(
    route = RadarRoutes.HOME,
    labelRes = R.string.nav_radar,
    selectedIcon = Icons.Rounded.Radar,
    unselectedIcon = Icons.Outlined.Radar,
    tag = "nav_radar"
  ),
  TopLevelDestination(
    route = RadarRoutes.MAP,
    labelRes = R.string.nav_map,
    selectedIcon = Icons.Rounded.Public,
    unselectedIcon = Icons.Outlined.Public,
    tag = "nav_map"
  ),
  TopLevelDestination(
    route = RadarRoutes.SETTINGS,
    labelRes = R.string.nav_settings,
    selectedIcon = Icons.Rounded.Settings,
    unselectedIcon = Icons.Outlined.Settings,
    tag = "nav_settings"
  )
)

data class DisplayModeCandidate(
  val modeId: Int,
  val physicalWidth: Int,
  val physicalHeight: Int,
  val refreshRate: Float
)

object DisplayRefreshRateSelector {
  fun selectBestMode(
    activeMode: DisplayModeCandidate?,
    supportedModes: List<DisplayModeCandidate>
  ): DisplayModeCandidate? {
    if (supportedModes.isEmpty()) return activeMode
    val sameResolution = if (activeMode != null) {
      supportedModes.filter {
        it.physicalWidth == activeMode.physicalWidth &&
          it.physicalHeight == activeMode.physicalHeight
      }
    } else {
      emptyList()
    }
    val pool = sameResolution.ifEmpty { supportedModes }
    return pool.maxByOrNull { it.refreshRate }
  }
}

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    requestHighestRefreshRate()
    enableEdgeToEdge()
    setContent {
      CS2PingRadarApp()
    }
  }

  private fun requestHighestRefreshRate() {
    runCatching {
      val currentDisplay: Display? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        display ?: @Suppress("DEPRECATION") windowManager.defaultDisplay
      } else {
        @Suppress("DEPRECATION") windowManager.defaultDisplay
      }
      currentDisplay ?: return

      val params = window.attributes
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
        val active = currentDisplay.mode?.let {
          DisplayModeCandidate(it.modeId, it.physicalWidth, it.physicalHeight, it.refreshRate)
        }
        val candidates = currentDisplay.supportedModes?.map {
          DisplayModeCandidate(it.modeId, it.physicalWidth, it.physicalHeight, it.refreshRate)
        }.orEmpty()

        val bestMode = DisplayRefreshRateSelector.selectBestMode(active, candidates)
        if (bestMode != null) {
          params.preferredDisplayModeId = bestMode.modeId
          @Suppress("DEPRECATION")
          params.preferredRefreshRate = bestMode.refreshRate
        } else {
          @Suppress("DEPRECATION")
          params.preferredRefreshRate = currentDisplay.refreshRate
        }
      } else {
        @Suppress("DEPRECATION")
        params.preferredRefreshRate = currentDisplay.refreshRate
      }
      window.attributes = params
      applyWindowHighRefreshRateHint(window)
    }
  }
}

@Composable
fun CS2PingRadarApp(
  viewModel: RadarViewModel = viewModel()
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  val stressState by viewModel.stressTestState.collectAsStateWithLifecycle()
  val isDark = uiState.preferences.themeMode == AppThemeMode.DARK

  ProvideAppLocale(appLanguage = uiState.preferences.language) {
    val activeLocale = LocalActiveLocale.current
    CS2PingRadarTheme(
      darkTheme = isDark,
      isPersian = activeLocale.isPersian
    ) {
      val navController = rememberNavController()
      val snackbarHostState = remember { SnackbarHostState() }
      val scope = rememberCoroutineScope()
      val localizedContext = LocalContext.current
      val radarColors = LocalRadarColors.current

      LaunchedEffect(viewModel, localizedContext, activeLocale.isPersian, uiState.preferences.usePersianDigits) {
        viewModel.toastEvents.collect { toast ->
          val message = when (toast) {
            is RadarToast.MessageRes -> {
              if (toast.args.isEmpty()) {
                localizedContext.getString(toast.resId)
              } else {
                localizedContext.getString(toast.resId, *toast.args.toTypedArray())
              }
            }
            is RadarToast.ScanDone -> {
              val best = toast.bestPop
              val ping = best?.pingResult?.avgPingMs
              if (best != null && ping != null && best.pingResult.hasValidRtt) {
                RadarHaptics.performSuccessPattern(localizedContext)
                localizedContext.getString(
                  R.string.scan_completed_toast,
                  best.pop.localizedDisplayTitle(activeLocale.isPersian),
                  NumberFormatter.formatInt(ping, uiState.preferences.usePersianDigits)
                )
              } else {
                localizedContext.getString(R.string.scan_completed_none_toast)
              }
            }
          }
          snackbarHostState.showSnackbar(message)
        }
      }

      val navBackStackEntry by navController.currentBackStackEntryAsState()
      val currentRoute = navBackStackEntry?.destination?.route
      val showTopLevelNav = currentRoute in setOf(
        RadarRoutes.HOME,
        RadarRoutes.MAP,
        RadarRoutes.SETTINGS
      )

      BoxWithConstraints(
        modifier = Modifier
          .fillMaxSize()
          .preferredHighFrameRate()
      ) {
        val useNavRail = maxWidth >= 720.dp

        Scaffold(
          containerColor = Color.Transparent,
          contentWindowInsets = WindowInsets.navigationBars,
          snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
          bottomBar = {
            if (showTopLevelNav && !useNavRail) {
              LiquidGlassSurface(
                shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                cornerRadiusForGlow = 24.dp,
                accentGlow = radarColors.accentCyan.copy(alpha = 0.45f)
              ) {
                NavigationBar(
                  containerColor = Color.Transparent,
                  tonalElevation = 0.dp
                ) {
                  TOP_DESTINATIONS.forEach { dest ->
                    val selected = currentRoute == dest.route
                    NavigationBarItem(
                      selected = selected,
                      onClick = {
                        navController.navigate(dest.route) {
                          popUpTo(navController.graph.findStartDestination().id) {
                            saveState = true
                          }
                          launchSingleTop = true
                          restoreState = true
                        }
                      },
                      icon = {
                        Icon(
                          imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                          contentDescription = stringResource(dest.labelRes)
                        )
                      },
                      label = { Text(stringResource(dest.labelRes)) },
                      colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = radarColors.accentCyan,
                        selectedTextColor = radarColors.accentCyan,
                        indicatorColor = radarColors.accentCyan.copy(alpha = 0.18f),
                        unselectedIconColor = radarColors.textSecondary,
                        unselectedTextColor = radarColors.textSecondary
                      ),
                      modifier = Modifier.testTag(dest.tag)
                    )
                  }
                }
              }
            }
          }
        ) { innerPadding ->
          Row(
            modifier = Modifier
              .fillMaxSize()
              .padding(innerPadding)
          ) {
            if (showTopLevelNav && useNavRail) {
              LiquidGlassSurface(
                modifier = Modifier.fillMaxHeight(),
                shape = RoundedCornerShape(topEnd = 24.dp, bottomEnd = 24.dp),
                cornerRadiusForGlow = 24.dp,
                accentGlow = radarColors.accentCyan.copy(alpha = 0.35f)
              ) {
                NavigationRail(
                  containerColor = Color.Transparent
                ) {
                  TOP_DESTINATIONS.forEach { dest ->
                    val selected = currentRoute == dest.route
                    NavigationRailItem(
                      selected = selected,
                      onClick = {
                        navController.navigate(dest.route) {
                          popUpTo(navController.graph.findStartDestination().id) {
                            saveState = true
                          }
                          launchSingleTop = true
                          restoreState = true
                        }
                      },
                      icon = {
                        Icon(
                          imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                          contentDescription = stringResource(dest.labelRes)
                        )
                      },
                      label = { Text(stringResource(dest.labelRes)) },
                      colors = NavigationRailItemDefaults.colors(
                        selectedIconColor = radarColors.accentCyan,
                        selectedTextColor = radarColors.accentCyan,
                        indicatorColor = radarColors.accentCyan.copy(alpha = 0.18f),
                        unselectedIconColor = radarColors.textSecondary,
                        unselectedTextColor = radarColors.textSecondary
                      ),
                      modifier = Modifier.testTag(dest.tag)
                    )
                  }
                }
              }
            }

            @OptIn(ExperimentalSharedTransitionApi::class)
            SharedTransitionLayout(modifier = Modifier.weight(1f).fillMaxSize()) {
              NavHost(
                navController = navController,
                startDestination = RadarRoutes.SPLASH,
                enterTransition = { fadeIn() + scaleIn(initialScale = 0.96f) },
                exitTransition = { fadeOut() },
                popEnterTransition = { fadeIn() + scaleIn(initialScale = 0.94f) },
                popExitTransition = { fadeOut() + scaleOut(targetScale = 0.90f) }
              ) {
                composable(RadarRoutes.SPLASH) {
                  SplashScreen(
                    onboardingCompleted = uiState.preferences.onboardingCompleted,
                    isReady = !uiState.isInitialLoading,
                    onNavigateNext = { showOnboarding ->
                      val target = if (showOnboarding) RadarRoutes.ONBOARDING else RadarRoutes.HOME
                      navController.navigate(target) {
                        popUpTo(RadarRoutes.SPLASH) { inclusive = true }
                      }
                      if (!showOnboarding && uiState.lastScanTimeMillis == null) {
                        viewModel.startFullScan(silent = true)
                      }
                    }
                  )
                }

                composable(RadarRoutes.ONBOARDING) {
                  OnboardingScreen(
                    onFinishOnboarding = {
                      viewModel.completeOnboarding()
                      navController.navigate(RadarRoutes.HOME) {
                        popUpTo(RadarRoutes.ONBOARDING) { inclusive = true }
                      }
                    }
                  )
                }

                composable(RadarRoutes.HOME) {
                  HomeScreen(
                    uiState = uiState,
                    onStartScan = { viewModel.startFullScan(silent = false) },
                    onRefreshSdrList = { viewModel.refreshSdrList(showToast = true) },
                    onSelectContinent = viewModel::setContinentFilter,
                    onSelectSortMode = viewModel::setSortMode,
                    onSearchQueryChange = viewModel::setSearchQuery,
                    onPopClick = { popId ->
                      navController.navigate(RadarRoutes.detail(popId))
                    },
                    onOpenCompare = {
                      navController.navigate(RadarRoutes.COMPARE)
                    },
                    onOpenSettings = {
                      navController.navigate(RadarRoutes.SETTINGS) {
                        popUpTo(navController.graph.findStartDestination().id) {
                          saveState = true
                        }
                        launchSingleTop = true
                        restoreState = true
                      }
                    },
                    sharedTransitionScope = this@SharedTransitionLayout,
                    animatedVisibilityScope = this@composable
                  )
                }

                composable(RadarRoutes.COMPARE) {
                  RouteCompareScreen(
                    snapshots = uiState.routeSnapshots,
                    hasScannedPops = uiState.allPops.any { it.pingResult?.hasValidRtt == true },
                    usePersianDigits = uiState.preferences.usePersianDigits,
                    onSaveSnapshot = viewModel::saveRouteSnapshot,
                    onDeleteSnapshot = viewModel::deleteRouteSnapshot,
                    onBack = { navController.popBackStack() }
                  )
                }

                composable(RadarRoutes.MAP) {
                  WorldMapScreen(
                    uiState = uiState,
                    onSelectOriginPreset = viewModel::setOriginPreset,
                    onSaveCustomOrigin = viewModel::setCustomOrigin,
                    onRetestPop = viewModel::retestPop,
                    onOpenDetail = { popId ->
                      navController.navigate(RadarRoutes.detail(popId))
                    },
                    onBack = { navController.popBackStack() }
                  )
                }

                composable(RadarRoutes.SETTINGS) {
                  SettingsScreen(
                    uiState = uiState,
                    onSelectLanguage = viewModel::setLanguage,
                    onSelectTheme = viewModel::setThemeMode,
                    onTogglePersianDigits = viewModel::setUsePersianDigits,
                    onToggleAutoRefresh = viewModel::setAutoRefreshEnabled,
                    onSelectRefreshInterval = viewModel::setAutoRefreshInterval,
                    onSelectOriginPreset = viewModel::setOriginPreset,
                    onSaveCustomOrigin = viewModel::setCustomOrigin,
                    onRefreshSdrList = { viewModel.refreshSdrList(showToast = true) },
                    onClearCache = viewModel::clearHistoryAndCache,
                    onOpenIcmpDiagnostics = {
                      navController.navigate(RadarRoutes.ICMP_DIAGNOSTICS)
                    },
                    onBack = { navController.popBackStack() }
                  )
                }

                composable(RadarRoutes.ICMP_DIAGNOSTICS) {
                  val diagViewModel: IcmpDiagnosticsViewModel = viewModel(
                    factory = remember(localizedContext) {
                      IcmpDiagnosticsViewModel.factory(localizedContext)
                    }
                  )
                  IcmpDiagnosticsScreen(
                    pops = remember(uiState.allPops) { uiState.allPops.map { it.pop } },
                    viewModel = diagViewModel,
                    onBack = { navController.popBackStack() }
                  )
                }

                composable(
                  route = RadarRoutes.DETAIL_PATTERN,
                  arguments = listOf(navArgument("popId") { type = NavType.StringType })
                ) { backStackEntry ->
                  val popId = backStackEntry.arguments?.getString("popId") ?: ""
                  val item = uiState.allPops.firstOrNull { it.pop.id == popId }
                  if (item != null) {
                    val historyFlow = remember(popId) {
                      viewModel.observePopHistory(popId)
                    }
                    ServerDetailScreen(
                      popWithPing = item,
                      historyFlow = historyFlow,
                      stressState = stressState,
                      usePersianDigits = uiState.preferences.usePersianDigits,
                      onBack = { navController.popBackStack() },
                      onRetest = { viewModel.retestPop(popId) },
                      onStartStressTest = { viewModel.startStressTest(popId) },
                      onStopStressTest = viewModel::stopStressTest,
                      onShowCopiedToast = { endpoint ->
                        scope.launch {
                          snackbarHostState.showSnackbar(
                            localizedContext.getString(R.string.detail_copied_toast, endpoint)
                          )
                        }
                      },
                      measurementCapability = uiState.measurementCapability,
                      sharedTransitionScope = this@SharedTransitionLayout,
                      animatedVisibilityScope = this@composable
                    )
                  }
                }
              }
            }
          }
        }
      }
    }
  }
}
