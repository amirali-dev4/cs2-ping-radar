package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.example.core.model.AppLanguage
import com.example.core.model.Continent
import com.example.core.model.MeasurementCapability
import com.example.core.model.MeasurementConfidence
import com.example.core.model.MeasurementProvenance
import com.example.core.model.MeasurementSource
import com.example.core.model.MeasurementState
import com.example.core.model.MeasurementType
import com.example.core.model.PingResult
import com.example.core.model.PingStatus
import com.example.core.model.SdrPop
import com.example.core.model.SdrPopWithPing
import com.example.core.model.SdrRelay
import com.example.core.model.StressTestUiState
import com.example.features.detail.ServerDetailScreen
import com.example.shared.ProvideAppLocale
import com.example.ui.theme.CS2PingRadarTheme
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class ServerDetailRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  @OptIn(androidx.compose.animation.ExperimentalSharedTransitionApi::class)
  @Test
  fun `detail screen labels relay IP port as metadata rather than exact tested destination and shows provenance`() {
    var copiedEndpoint: String? = null
    val popWithPing = SdrPopWithPing(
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
        avgPingMs = 48,
        jitterMs = null,
        packetLossPercent = null,
        status = PingStatus.GOOD,
        stabilityScore = null,
        lastTestedAt = 1_700_000_000_000L,
        measurementType = MeasurementType.DIRECT_POP_RTT,
        measurementSource = MeasurementSource.VALVE_SDR_NATIVE,
        measurementState = MeasurementState.SUCCESS,
        sampleCount = null,
        confidence = MeasurementConfidence.MEDIUM,
        isLegacy = false,
        readAtMs = 1_700_000_000_000L,
        freshnessVerifiedAtMs = 1_700_000_000_000L,
        refreshCompletedAtMs = null,
        measurementGenerationId = null,
        provenance = MeasurementProvenance.CACHE_FRESHNESS_VERIFIED
      )
    )

    composeTestRule.setContent {
      ProvideAppLocale(appLanguage = AppLanguage.EN) {
        CS2PingRadarTheme(darkTheme = true, isPersian = false) {
          ServerDetailScreen(
            popWithPing = popWithPing,
            historyFlow = emptyFlow(),
            stressState = StressTestUiState(popId = "fra"),
            usePersianDigits = false,
            onBack = {},
            onRetest = {},
            onStartStressTest = {},
            onStopStressTest = {},
            onShowCopiedToast = { copiedEndpoint = it },
            measurementCapability = MeasurementCapability(
              available = true,
              supportedTypes = setOf(MeasurementType.DIRECT_POP_RTT),
              status = MeasurementState.SUCCESS,
              reason = "Scalar only",
              supportsTimeSeriesSampling = false
            )
          )
        }
      }
    }

    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("Relay Endpoint Metadata", useUnmergedTree = true).assertIsDisplayed()
    composeTestRule.onNodeWithText("Tested Relay (IP:Port)", useUnmergedTree = true).assertDoesNotExist()
    composeTestRule.onNodeWithText("155.133.248.34:27015", useUnmergedTree = true).assertIsDisplayed()
    composeTestRule.onNodeWithTag("detail_provenance_box", useUnmergedTree = true).assertIsDisplayed()
    composeTestRule.onNodeWithText("Cache Verified (Age Only)", useUnmergedTree = true).assertIsDisplayed()
    composeTestRule.onNodeWithTag("detail_copy_ip_button").assertIsDisplayed()
    composeTestRule.onNodeWithText("Copy IP:Port", useUnmergedTree = true).assertIsDisplayed()
    composeTestRule.onNodeWithTag("detail_copy_ip_button").performClick()
    composeTestRule.waitForIdle()
    assertEquals("155.133.248.34:27015", copiedEndpoint)
  }
}
