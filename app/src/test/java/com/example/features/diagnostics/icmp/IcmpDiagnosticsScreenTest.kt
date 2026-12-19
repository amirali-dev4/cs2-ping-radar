package com.example.features.diagnostics.icmp

import android.net.Network
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.example.core.model.AppLanguage
import com.example.core.model.Continent
import com.example.core.model.SdrPop
import com.example.core.model.SdrRelay
import com.example.core.network.icmp.IcmpAttemptResult
import com.example.core.network.icmp.IcmpAttemptStatus
import com.example.core.network.icmp.IcmpDeviceMetadata
import com.example.core.network.icmp.IcmpDiagnosticRunner
import com.example.core.network.icmp.IcmpNetworkMonitor
import com.example.core.network.icmp.IcmpNetworkSnapshot
import com.example.shared.ProvideAppLocale
import com.example.ui.theme.CS2PingRadarTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class IcmpDiagnosticsScreenTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private val testDispatcher = StandardTestDispatcher()

  @Before
  fun setUp() {
    Dispatchers.setMain(testDispatcher)
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  private fun fakeSnapshot(
    transports: List<String> = listOf("WIFI"),
    hasInternet: Boolean = true,
    isValidated: Boolean = true,
    isVpn: Boolean = false
  ): IcmpNetworkSnapshot {
    val net = org.robolectric.shadow.api.Shadow.newInstanceOf(Network::class.java)
    return IcmpNetworkSnapshot(
      network = net,
      transports = transports,
      hasInternetCapability = hasInternet,
      isValidated = isValidated,
      isVpn = isVpn
    )
  }

  private fun fakeMonitor(snapshot: IcmpNetworkSnapshot = fakeSnapshot()) = object : IcmpNetworkMonitor {
    override fun captureDefaultNetwork(): IcmpNetworkSnapshot = snapshot
    override fun observeDefaultNetworkChanges(
      captured: IcmpNetworkSnapshot,
      onChanged: () -> Unit
    ): AutoCloseable = AutoCloseable { }
  }

  private val sampleMeta = IcmpDeviceMetadata("1.0", 1, 36, "Google", "Pixel")

  private val samplePops = listOf(
    SdrPop(
      id = "fra",
      name = "Frankfurt",
      region = "Germany",
      nameFa = "فرانکفورت",
      regionFa = "آلمان",
      continent = Continent.EUROPE,
      lat = 50.11,
      lon = 8.68,
      flag = "🇩🇪",
      relays = listOf(SdrRelay("155.133.248.34", 27015))
    )
  )

  @Test
  fun `viewModel transitions through idle, running, and completed states`() = runTest(testDispatcher) {
    val gate = CompletableDeferred<Unit>()
    val runner = IcmpDiagnosticRunner(
      networkMonitor = fakeMonitor(),
      probeTarget = { target, _, _, seq, _ ->
        gate.await()
        IcmpAttemptResult(
          sequence = seq,
          status = IcmpAttemptStatus.RESPONDED,
          rttNanos = 12_000_000L,
          rttMs = 12.0,
          senderIp = target.hostAddress
        )
      },
      deviceMetadata = sampleMeta,
      scanIdGenerator = { "vm-test-1" },
      attemptsPerPhase = 2,
      attemptSpacingMs = 0L
    )

    val viewModel = IcmpDiagnosticsViewModel(runner = runner)
    assertEquals(IcmpDiagnosticRunState.IDLE, viewModel.uiState.value.runState)

    viewModel.startDiagnostic(samplePops)
    testScheduler.runCurrent()
    assertEquals(IcmpDiagnosticRunState.RUNNING, viewModel.uiState.value.runState)

    // Duplicate start while running must be ignored.
    viewModel.startDiagnostic(samplePops)
    assertEquals(IcmpDiagnosticRunState.RUNNING, viewModel.uiState.value.runState)

    gate.complete(Unit)
    advanceUntilIdle()
    assertEquals(IcmpDiagnosticRunState.COMPLETED, viewModel.uiState.value.runState)
    assertNotNull(viewModel.uiState.value.report)
    assertEquals(3, viewModel.uiState.value.phases.size)
  }

  @Test
  fun `viewModel reports failed state when socket is unavailable and preserves errno in report`() = runTest(testDispatcher) {
    val runner = IcmpDiagnosticRunner(
      networkMonitor = fakeMonitor(),
      probeTarget = { _, _, _, seq, _ ->
        IcmpAttemptResult(
          sequence = seq,
          status = IcmpAttemptStatus.SOCKET_UNAVAILABLE,
          failingOperation = "socket",
          errno = 13,
          errnoName = "EACCES",
          errorMessage = "Permission denied"
        )
      },
      deviceMetadata = sampleMeta,
      scanIdGenerator = { "vm-fail-1" },
      attemptsPerPhase = 2,
      attemptSpacingMs = 0L
    )

    val viewModel = IcmpDiagnosticsViewModel(runner = runner)
    viewModel.startDiagnostic(samplePops)
    advanceUntilIdle()

    assertEquals(IcmpDiagnosticRunState.FAILED, viewModel.uiState.value.runState)
    val text = viewModel.uiState.value.report?.toCopyableText().orEmpty()
    assertTrue(text.contains("EACCES"))
  }

  @Test
  fun `viewModel transitions to cancelled state when stopped mid-run`() = runTest(testDispatcher) {
    val never = CompletableDeferred<Unit>()
    val runner = IcmpDiagnosticRunner(
      networkMonitor = fakeMonitor(),
      probeTarget = { _, _, _, seq, _ ->
        never.await()
        IcmpAttemptResult(sequence = seq, status = IcmpAttemptStatus.TIMEOUT)
      },
      deviceMetadata = sampleMeta,
      attemptsPerPhase = 3,
      attemptSpacingMs = 0L
    )

    val viewModel = IcmpDiagnosticsViewModel(runner = runner)
    viewModel.startDiagnostic(samplePops)
    testScheduler.runCurrent()
    assertEquals(IcmpDiagnosticRunState.RUNNING, viewModel.uiState.value.runState)

    viewModel.stopDiagnostic()
    advanceUntilIdle()
    assertEquals(IcmpDiagnosticRunState.CANCELLED, viewModel.uiState.value.runState)
  }

  @Test
  fun `diagnostics screen shows experimental warning, run button, and triggers run action`() {
    var ran = false
    val runner = IcmpDiagnosticRunner(
      networkMonitor = fakeMonitor(fakeSnapshot(transports = listOf("WIFI"), hasInternet = true, isValidated = false)),
      probeTarget = { target, _, _, seq, _ ->
        ran = true
        IcmpAttemptResult(
          sequence = seq,
          status = IcmpAttemptStatus.RESPONDED,
          rttNanos = 20_000_000L,
          rttMs = 20.0,
          senderIp = target.hostAddress
        )
      },
      deviceMetadata = sampleMeta,
      attemptsPerPhase = 1,
      attemptSpacingMs = 0L
    )
    val viewModel = IcmpDiagnosticsViewModel(runner = runner)

    composeTestRule.setContent {
      ProvideAppLocale(appLanguage = AppLanguage.EN) {
        CS2PingRadarTheme(darkTheme = true, isPersian = false) {
          IcmpDiagnosticsScreen(
            pops = samplePops,
            viewModel = viewModel,
            onBack = {}
          )
        }
      }
    }

    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("STAGE 0 • EXPERIMENTAL", useUnmergedTree = true).assertIsDisplayed()
    composeTestRule.onNodeWithTag("icmp_diag_run_button").assertIsDisplayed()
    composeTestRule.onNodeWithTag("icmp_diag_run_button").performClick()
    testDispatcher.scheduler.advanceUntilIdle()
    composeTestRule.waitForIdle()

    assertTrue(ran)
    composeTestRule.onNodeWithTag("icmp_diag_copy_report_button").assertIsDisplayed()
  }
}
