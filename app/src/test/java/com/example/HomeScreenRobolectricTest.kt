package com.example

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.LayoutDirection
import com.example.core.model.AppLanguage
import com.example.core.model.AppThemeMode
import com.example.core.model.Continent
import com.example.core.model.MeasurementCapability
import com.example.core.model.MeasurementConfidence
import com.example.core.model.MeasurementSource
import com.example.core.model.MeasurementState
import com.example.core.model.MeasurementType
import com.example.core.model.PingResult
import com.example.core.model.PingStatus
import com.example.core.model.RecommendationBasis
import com.example.core.model.RecommendationOutcome
import com.example.core.model.ScanProgress
import com.example.core.model.SdrPop
import com.example.core.model.SdrPopWithPing
import com.example.core.model.SdrRelay
import com.example.core.model.SmartRecommendation
import com.example.core.model.UserPreferences
import com.example.features.home.HomeScreen
import com.example.features.radar.RadarUiState
import com.example.shared.ProvideAppLocale
import com.example.ui.theme.CS2PingRadarTheme
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HomeScreenRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private val samplePops = listOf(
    SdrPopWithPing(
      pop = SdrPop(
        id = "dxb",
        name = "Dubai",
        region = "UAE",
        nameFa = "دبی",
        regionFa = "امارات",
        continent = Continent.MIDDLE_EAST,
        lat = 25.2048,
        lon = 55.2708,
        flag = "🇦🇪",
        relays = listOf(SdrRelay("185.25.183.10", 27015))
      ),
      pingResult = PingResult(
        popId = "dxb",
        testedIp = "185.25.183.10",
        testedPort = 27015,
        avgPingMs = 28,
        jitterMs = 3,
        packetLossPercent = 0,
        status = PingStatus.OPTIMAL,
        stabilityScore = 95,
        lastTestedAt = 1_700_000_000_000L,
        measurementType = MeasurementType.DIRECT_POP_RTT,
        measurementSource = MeasurementSource.VALVE_SDR_NATIVE,
        measurementState = MeasurementState.SUCCESS,
        sampleCount = 3,
        confidence = MeasurementConfidence.HIGH,
        isLegacy = false
      )
    ),
    SdrPopWithPing(
      pop = SdrPop(
        id = "fra",
        name = "Frankfurt",
        region = "Germany",
        nameFa = "فرانکفورت",
        regionFa = "آلمان",
        continent = Continent.EUROPE,
        lat = 50.1109,
        lon = 8.6821,
        flag = "🇩🇪",
        relays = listOf(SdrRelay("155.133.248.34", 27015))
      ),
      pingResult = PingResult(
        popId = "fra",
        testedIp = "155.133.248.34",
        testedPort = 27015,
        avgPingMs = 64,
        jitterMs = 5,
        packetLossPercent = 0,
        status = PingStatus.GOOD,
        stabilityScore = 88,
        lastTestedAt = 1_700_000_000_000L,
        measurementType = MeasurementType.DIRECT_POP_RTT,
        measurementSource = MeasurementSource.VALVE_SDR_NATIVE,
        measurementState = MeasurementState.SUCCESS,
        sampleCount = 3,
        confidence = MeasurementConfidence.HIGH,
        isLegacy = false
      )
    )
  )

  @OptIn(androidx.compose.animation.ExperimentalSharedTransitionApi::class)
  @Test
  fun `home screen renders Valve SDR POPs in English LTR and switches at runtime to Persian RTL`() {
    var activeLanguage by mutableStateOf(AppLanguage.EN)
    var isScanning by mutableStateOf(false)
    var observedDirection: LayoutDirection? = null
    var scanClicked = false

    val recommendation = SmartRecommendation(
      pop = samplePops.first(),
      expectedPingMs = 28,
      hourlyStabilityScore = 95,
      sampleCount = 3,
      targetHour = 14,
      usedHourWindow = true,
      deltaFrom24hMs = 0,
      measurementType = MeasurementType.DIRECT_POP_RTT,
      confidence = MeasurementConfidence.HIGH,
      basis = RecommendationBasis.LIVE_AND_HISTORY,
      historicalObservationCount = 2
    )

    composeTestRule.setContent {
      ProvideAppLocale(appLanguage = activeLanguage) {
        observedDirection = LocalLayoutDirection.current
        CS2PingRadarTheme(
          darkTheme = true,
          isPersian = activeLanguage == AppLanguage.FA
        ) {
          HomeScreen(
            uiState = RadarUiState(
              preferences = UserPreferences(
                language = activeLanguage,
                themeMode = AppThemeMode.DARK,
                onboardingCompleted = true
              ),
              allPops = persistentListOf(samplePops[0], samplePops[1]),
              filteredPops = persistentListOf(samplePops[0], samplePops[1]),
              bestPop = samplePops.first(),
              scanProgress = ScanProgress(isScanning = isScanning),
              isInitialLoading = false,
              smartRecommendation = recommendation,
              recommendationOutcome = RecommendationOutcome.Available(recommendation),
              measurementCapability = MeasurementCapability(
                available = true,
                supportedTypes = setOf(MeasurementType.DIRECT_POP_RTT),
                status = MeasurementState.SUCCESS,
                reason = "Test provider ready"
              )
            ),
            onStartScan = {
              scanClicked = true
              isScanning = true
            },
            onRefreshSdrList = {},
            onSelectContinent = {},
            onSelectSortMode = {},
            onSearchQueryChange = {},
            onPopClick = {},
            onOpenCompare = {},
            onOpenSettings = {}
          )
        }
      }
    }

    composeTestRule.waitForIdle()
    assertEquals(LayoutDirection.Ltr, observedDirection)
    composeTestRule.onNodeWithText("BEST SDR POP FOR YOU").assertIsDisplayed()
    composeTestRule.onNodeWithTag("ai_route_optimizer_badge", useUnmergedTree = true).assertIsDisplayed()
    composeTestRule.onNodeWithTag("recommendation_basis_pill", useUnmergedTree = true).assertIsDisplayed()
    composeTestRule.onNodeWithText("Live + History (2)", useUnmergedTree = true).assertIsDisplayed()
    composeTestRule.onNodeWithText("Start Ping Test").assertIsDisplayed()
    composeTestRule.onNodeWithTag("bento_stat_coverage").assertDoesNotExist()
    composeTestRule.onNodeWithTag("bento_stat_avg_ping").assertDoesNotExist()
    composeTestRule.onNodeWithTag("smart_recommendation_card").assertDoesNotExist()
    composeTestRule.onNodeWithTag("sdr_info_banner").assertIsDisplayed()
    composeTestRule.onNodeWithTag("home_lazy_column")
      .performScrollToNode(hasTestTag("pop_row_dxb"))
    composeTestRule.onNodeWithTag("pop_row_dxb").assertIsDisplayed()

    composeTestRule.onNodeWithTag("start_ping_test_fab").performClick()
    composeTestRule.waitForIdle()
    assertEquals(true, scanClicked)
    composeTestRule.onNodeWithText("Scanning...").assertIsDisplayed()

    composeTestRule.runOnUiThread {
      isScanning = false
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("Scan Complete").assertIsDisplayed()

    composeTestRule.mainClock.advanceTimeBy(1650L)
    composeTestRule.runOnUiThread {
      activeLanguage = AppLanguage.FA
    }
    composeTestRule.waitForIdle()

    assertEquals(LayoutDirection.Rtl, observedDirection)
    composeTestRule.onNodeWithTag("home_lazy_column")
      .performScrollToNode(hasTestTag("best_pop_card"))
    composeTestRule.onNodeWithText("بهترین نقطه حضور (POP) برای شما").assertIsDisplayed()
    composeTestRule.onNodeWithText("شروع تست پینگ").assertIsDisplayed()
  }

  @OptIn(androidx.compose.animation.ExperimentalSharedTransitionApi::class)
  @Test
  fun `home screen renders honest UNAVAILABLE state without optimizer badge or fabricated pings`() {
    val unmeasuredPop = SdrPopWithPing(
      pop = samplePops.first().pop,
      pingResult = null
    )

    composeTestRule.setContent {
      ProvideAppLocale(appLanguage = AppLanguage.EN) {
        CS2PingRadarTheme(darkTheme = true, isPersian = false) {
          HomeScreen(
            uiState = RadarUiState(
              preferences = UserPreferences(
                language = AppLanguage.EN,
                themeMode = AppThemeMode.DARK,
                onboardingCompleted = true
              ),
              allPops = persistentListOf(unmeasuredPop),
              filteredPops = persistentListOf(unmeasuredPop),
              bestPop = null,
              isInitialLoading = false,
              smartRecommendation = null,
              recommendationOutcome = RecommendationOutcome.Unavailable("No provider"),
              measurementCapability = MeasurementCapability(
                available = false,
                supportedTypes = emptySet(),
                status = MeasurementState.UNAVAILABLE,
                reason = "Steamworks SDK runtime required"
              )
            ),
            onStartScan = {},
            onRefreshSdrList = {},
            onSelectContinent = {},
            onSelectSortMode = {},
            onSearchQueryChange = {},
            onPopClick = {},
            onOpenCompare = {},
            onOpenSettings = {}
          )
        }
      }
    }

    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("Official SDR RTT Unavailable").assertIsDisplayed()
    composeTestRule.onNodeWithTag("ai_route_optimizer_badge", useUnmergedTree = true).assertDoesNotExist()
  }
}
