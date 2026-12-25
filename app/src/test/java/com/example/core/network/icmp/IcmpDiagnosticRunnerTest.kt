package com.example.core.network.icmp

import android.net.Network
import com.example.core.model.Continent
import com.example.core.model.SdrPop
import com.example.core.model.SdrRelay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.Inet4Address
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class IcmpDiagnosticRunnerTest {

  private class FakeMonitor(
    private val snapshot: IcmpNetworkSnapshot
  ) : IcmpNetworkMonitor {
    val closed = AtomicBoolean(false)
    val closeCount = AtomicInteger(0)
    val observeCount = AtomicInteger(0)
    private var changeListener: (() -> Unit)? = null

    override fun captureDefaultNetwork(): IcmpNetworkSnapshot = snapshot

    override fun observeDefaultNetworkChanges(
      captured: IcmpNetworkSnapshot,
      onChanged: () -> Unit
    ): AutoCloseable {
      observeCount.incrementAndGet()
      changeListener = onChanged
      return AutoCloseable {
        closed.set(true)
        closeCount.incrementAndGet()
      }
    }

    fun triggerNetworkChange() {
      changeListener?.invoke()
    }
  }

  private fun samplePop(
    id: String = "fra",
    relays: List<SdrRelay> = listOf(SdrRelay("155.133.248.34", 27015))
  ) = SdrPop(
    id = id,
    name = "Frankfurt",
    region = "Germany",
    nameFa = "فرانکفورت",
    regionFa = "آلمان",
    continent = Continent.EUROPE,
    lat = 50.11,
    lon = 8.68,
    flag = "🇩🇪",
    relays = relays
  )

  private fun fakeNetwork(): Network = org.robolectric.shadow.api.Shadow.newInstanceOf(Network::class.java)

  private val sampleDeviceMetadata = IcmpDeviceMetadata(
    appVersionName = "1.0",
    appVersionCode = 1,
    androidApiLevel = 36,
    manufacturer = "Google",
    model = "Pixel 9"
  )

  @Test
  fun `runner probes loopback directly bypassing Relay validator, then external control, then eligible Valve relay with 10 attempts each`() = runTest {
    val probedTargets = mutableListOf<String>()
    val monitor = FakeMonitor(
      IcmpNetworkSnapshot(
        network = fakeNetwork(),
        transports = listOf("WIFI"),
        hasInternetCapability = true,
        isValidated = true,
        isVpn = false
      )
    )

    val runner = IcmpDiagnosticRunner(
      networkMonitor = monitor,
      probeTarget = { target: Inet4Address, _, _, sequence, _ ->
        val ip = target.hostAddress!!
        probedTargets += ip
        val rtt = when (ip) {
          "127.0.0.1" -> 0.4
          "1.1.1.1" -> 28.0 + (sequence % 3)
          else -> 62.0 + (sequence % 4)
        }
        IcmpAttemptResult(
          sequence = sequence,
          status = IcmpAttemptStatus.RESPONDED,
          rttNanos = (rtt * 1_000_000.0).toLong(),
          rttMs = rtt,
          senderIp = ip,
          kernelIdentifier = 0x1234
        )
      },
      deviceMetadata = sampleDeviceMetadata,
      scanIdGenerator = { "scan-stage0-test" },
      attemptsPerPhase = 10,
      attemptSpacingMs = 0L
    )

    val pops = listOf(
      samplePop(
        id = "private",
        relays = listOf(SdrRelay("10.0.0.5", 27015), SdrRelay("127.0.0.1", 27015))
      ),
      samplePop(
        id = "fra",
        relays = listOf(SdrRelay("192.168.1.1", 27015), SdrRelay("155.133.248.34", 27015))
      )
    )

    val events = runner.run(pops).toList()
    val completed = events.filterIsInstance<IcmpDiagnosticEvent.Completed>().single()
    val report = completed.report

    assertEquals("scan-stage0-test", report.scanId)
    assertEquals(30, probedTargets.size)
    assertEquals(10, probedTargets.count { it == "127.0.0.1" })
    assertEquals(10, probedTargets.count { it == "1.1.1.1" })
    // Must pick eligible global IPv4 155.133.248.34, skipping 10.0.0.5, 127.0.0.1, 192.168.1.1
    assertEquals(10, probedTargets.count { it == "155.133.248.34" })
    assertTrue(monitor.closed.get())

    assertEquals(IcmpPhaseStatus.RESPONDED, report.phases[0].status)
    assertEquals(IcmpPhaseStatus.RESPONDED, report.phases[1].status)
    assertEquals(IcmpPhaseStatus.RESPONDED, report.phases[2].status)
    assertEquals("fra", report.phases[2].popId)
    assertEquals(27015, report.phases[2].relayPort)
    assertEquals(10, report.phases[1].summary.validReplies)
  }

  @Test
  fun `loopback still runs without INTERNET capability while external and Valve phases skip honestly`() = runTest {
    val probedTargets = mutableListOf<String>()
    val monitor = FakeMonitor(
      IcmpNetworkSnapshot(
        network = null,
        transports = emptyList(),
        hasInternetCapability = false,
        isValidated = false,
        isVpn = false
      )
    )

    val runner = IcmpDiagnosticRunner(
      networkMonitor = monitor,
      probeTarget = { target, _, _, sequence, _ ->
        probedTargets += target.hostAddress!!
        IcmpAttemptResult(
          sequence = sequence,
          status = IcmpAttemptStatus.RESPONDED,
          rttNanos = 500_000L,
          rttMs = 0.5,
          senderIp = target.hostAddress
        )
      },
      deviceMetadata = sampleDeviceMetadata,
      scanIdGenerator = { "scan-offline" },
      attemptsPerPhase = 3,
      attemptSpacingMs = 0L
    )

    val events = runner.run(listOf(samplePop())).toList()
    val report = events.filterIsInstance<IcmpDiagnosticEvent.Completed>().single().report

    assertEquals(listOf("127.0.0.1", "127.0.0.1", "127.0.0.1"), probedTargets)
    assertEquals(IcmpPhaseStatus.RESPONDED, report.phases[0].status)
    assertEquals(IcmpPhaseStatus.SKIPPED_NO_INTERNET, report.phases[1].status)
    assertEquals(IcmpPhaseStatus.SKIPPED_NO_INTERNET, report.phases[2].status)
  }

  @Test
  fun `missing eligible Valve Relay is disclosed clearly without failing earlier phases`() = runTest {
    val monitor = FakeMonitor(
      IcmpNetworkSnapshot(
        network = fakeNetwork(),
        transports = listOf("WIFI"),
        hasInternetCapability = true,
        isValidated = true,
        isVpn = false
      )
    )

    val runner = IcmpDiagnosticRunner(
      networkMonitor = monitor,
      probeTarget = { target, _, _, sequence, _ ->
        IcmpAttemptResult(
          sequence = sequence,
          status = IcmpAttemptStatus.TIMEOUT
        )
      },
      deviceMetadata = sampleDeviceMetadata,
      attemptsPerPhase = 2,
      attemptSpacingMs = 0L
    )

    val onlyPrivate = listOf(samplePop(id = "bad", relays = listOf(SdrRelay("192.168.10.2", 27015))))
    val report = runner.run(onlyPrivate).toList().filterIsInstance<IcmpDiagnosticEvent.Completed>().single().report

    assertEquals(IcmpPhaseStatus.NO_ECHO_REPLY, report.phases[0].status)
    assertEquals(IcmpPhaseStatus.NO_ECHO_REPLY, report.phases[1].status)
    assertEquals(IcmpPhaseStatus.NO_ELIGIBLE_TARGET, report.phases[2].status)
    assertNull(report.phases[1].summary.avgRttMs)
  }

  @Test
  fun `network change mid-run terminates unfinished attempts as NETWORK_CHANGED not NO_ECHO_REPLY`() = runTest {
    val monitor = FakeMonitor(
      IcmpNetworkSnapshot(
        network = fakeNetwork(),
        transports = listOf("WIFI"),
        hasInternetCapability = true,
        isValidated = false,
        isVpn = true
      )
    )
    var callCount = 0

    val runner = IcmpDiagnosticRunner(
      networkMonitor = monitor,
      probeTarget = { target, _, _, sequence, isNetworkChanged ->
        callCount++
        if (callCount == 2) {
          monitor.triggerNetworkChange()
        }
        if (isNetworkChanged()) {
          IcmpAttemptResult(sequence = sequence, status = IcmpAttemptStatus.NETWORK_CHANGED)
        } else {
          IcmpAttemptResult(
            sequence = sequence,
            status = IcmpAttemptStatus.RESPONDED,
            rttNanos = 1_000_000L,
            rttMs = 1.0,
            senderIp = target.hostAddress
          )
        }
      },
      deviceMetadata = sampleDeviceMetadata,
      attemptsPerPhase = 3,
      attemptSpacingMs = 0L
    )

    val report = runner.run(listOf(samplePop())).toList().filterIsInstance<IcmpDiagnosticEvent.Completed>().single().report

    assertTrue(report.networkChangedDuringRun)
    assertEquals(IcmpPhaseStatus.NETWORK_CHANGED, report.phases[0].status)
    assertEquals(IcmpPhaseStatus.NETWORK_CHANGED, report.phases[1].status)
    assertEquals(IcmpPhaseStatus.NETWORK_CHANGED, report.phases[2].status)
    assertFalse(report.phases.any { it.status == IcmpPhaseStatus.NO_ECHO_REPLY })
    assertTrue(monitor.closed.get())
  }

  @Test
  fun `socket unavailability stops subsequent phases and records exact operation and errno without fallback`() = runTest {
    val monitor = FakeMonitor(
      IcmpNetworkSnapshot(
        network = fakeNetwork(),
        transports = listOf("CELLULAR"),
        hasInternetCapability = true,
        isValidated = true,
        isVpn = false
      )
    )
    var calls = 0

    val runner = IcmpDiagnosticRunner(
      networkMonitor = monitor,
      probeTarget = { _, _, _, sequence, _ ->
        calls++
        IcmpAttemptResult(
          sequence = sequence,
          status = IcmpAttemptStatus.SOCKET_UNAVAILABLE,
          failingOperation = "socket",
          errno = 13,
          errnoName = "EACCES",
          errorMessage = "Permission denied"
        )
      },
      deviceMetadata = sampleDeviceMetadata,
      attemptsPerPhase = 5,
      attemptSpacingMs = 0L
    )

    val report = runner.run(listOf(samplePop())).toList().filterIsInstance<IcmpDiagnosticEvent.Completed>().single().report

    assertEquals(1, calls)
    assertEquals(IcmpPhaseStatus.SOCKET_UNAVAILABLE, report.phases[0].status)
    assertEquals(IcmpPhaseStatus.SOCKET_UNAVAILABLE, report.phases[1].status)
    assertEquals(IcmpPhaseStatus.SOCKET_UNAVAILABLE, report.phases[2].status)
    val text = report.toCopyableText()
    assertTrue(text.contains("socket"))
    assertTrue(text.contains("13"))
    assertTrue(text.contains("EACCES"))
  }

  @Test
  fun `copyable report includes all required diagnostic fields and excludes personal network identifiers`() {
    val snapshot = IcmpNetworkSnapshot(
      network = null,
      transports = listOf("WIFI", "VPN"),
      hasInternetCapability = true,
      isValidated = false,
      isVpn = true
    )
    val phase = IcmpDiagnosticPhaseResult(
      phase = IcmpDiagnosticPhase.EXTERNAL_CONTROL,
      targetIp = "1.1.1.1",
      status = IcmpPhaseStatus.RESPONDED,
      attempts = listOf(
        IcmpAttemptResult(
          sequence = 1,
          status = IcmpAttemptStatus.RESPONDED,
          rttNanos = 25_200_000L,
          rttMs = 25.2,
          senderIp = "1.1.1.1",
          kernelIdentifier = 0x1010
        ),
        IcmpAttemptResult(
          sequence = 2,
          status = IcmpAttemptStatus.TIMEOUT
        ),
        IcmpAttemptResult(
          sequence = 3,
          status = IcmpAttemptStatus.SOCKET_ERROR,
          failingOperation = "sendto",
          errno = 101,
          errnoName = "ENETUNREACH",
          errorMessage = "Network is unreachable"
        )
      ),
      summary = IcmpTargetSummary.fromAttempts(
        listOf(
          IcmpAttemptResult(sequence = 1, status = IcmpAttemptStatus.RESPONDED, rttNanos = 25_200_000L, rttMs = 25.2),
          IcmpAttemptResult(sequence = 2, status = IcmpAttemptStatus.TIMEOUT),
          IcmpAttemptResult(
            sequence = 3,
            status = IcmpAttemptStatus.SOCKET_ERROR,
            failingOperation = "sendto",
            errno = 101,
            errnoName = "ENETUNREACH"
          )
        )
      )
    )
    val report = IcmpDiagnosticReport(
      scanId = "scan-abc-123",
      generatedAtEpochMs = 1_766_200_000_000L,
      deviceMetadata = sampleDeviceMetadata,
      networkSnapshot = snapshot,
      networkChangedDuringRun = false,
      pollSliceMs = 100,
      attemptTimeoutMs = 1_000L,
      attemptSpacingMs = 200L,
      attemptsPerPhase = 3,
      phases = listOf(phase)
    )

    val text = report.toCopyableText()

    assertNotNull(text)
    assertTrue(text.contains("1.0 (1)"))
    assertTrue(text.contains("API: 36"))
    assertTrue(text.contains("Google"))
    assertTrue(text.contains("Pixel 9"))
    assertTrue(text.contains("scan-abc-123"))
    assertTrue(text.contains("1.1.1.1"))
    assertTrue(text.contains("WIFI, VPN"))
    assertTrue(text.contains("VPN: true"))
    assertTrue(text.contains("INTERNET: true"))
    assertTrue(text.contains("VALIDATED: false"))
    assertTrue(text.contains("poll_slice_ms: 100"))
    assertTrue(text.contains("attempt_timeout_ms: 1000"))
    assertTrue(text.contains("seq=1"))
    assertTrue(text.contains("25.2"))
    assertTrue(text.contains("sendto"))
    assertTrue(text.contains("101"))
    assertTrue(text.contains("ENETUNREACH"))

    // Ensure privacy-sensitive field labels/values are never emitted
    val lower = text.lowercase()
    assertFalse(lower.contains("ssid"))
    assertFalse(lower.contains("bssid"))
    assertFalse(lower.contains("mac"))
    assertFalse(lower.contains("imsi"))
    assertFalse(lower.contains("imei"))
    assertFalse(lower.contains("subscriber"))
    assertFalse(lower.contains("public_client_ip"))
  }

  @Test(expected = CancellationException::class)
  fun `runner cleans up network monitor and rethrows CancellationException when cancelled`() = runTest {
    val monitor = FakeMonitor(
      IcmpNetworkSnapshot(
        network = fakeNetwork(),
        transports = listOf("WIFI"),
        hasInternetCapability = true,
        isValidated = true,
        isVpn = false
      )
    )
    val runner = IcmpDiagnosticRunner(
      networkMonitor = monitor,
      probeTarget = { _, _, _, _, _ -> throw CancellationException("stopped") },
      deviceMetadata = sampleDeviceMetadata,
      attemptsPerPhase = 5,
      attemptSpacingMs = 0L
    )

    try {
      runner.run(listOf(samplePop())).toList()
    } finally {
      assertTrue(monitor.closed.get())
    }
  }

  @Test
  fun `runner does not probe any target when network callback registration fails`() = runTest {
    val rootCause = IllegalStateException("Too many network requests")
    val failingMonitor = object : IcmpNetworkMonitor {
      override fun captureDefaultNetwork(): IcmpNetworkSnapshot = IcmpNetworkSnapshot(
        network = fakeNetwork(),
        transports = listOf("WIFI"),
        hasInternetCapability = true,
        isValidated = true,
        isVpn = false
      )

      override fun observeDefaultNetworkChanges(
        captured: IcmpNetworkSnapshot,
        onChanged: () -> Unit
      ): AutoCloseable {
        throw IcmpNetworkMonitorException(
          operation = "registerDefaultNetworkCallback",
          message = "registerDefaultNetworkCallback failed: ${rootCause.message}",
          cause = rootCause
        )
      }
    }
    val probeCount = AtomicInteger(0)
    val runner = IcmpDiagnosticRunner(
      networkMonitor = failingMonitor,
      probeTarget = { _, _, _, seq, _ ->
        probeCount.incrementAndGet()
        IcmpAttemptResult(sequence = seq, status = IcmpAttemptStatus.TIMEOUT)
      },
      deviceMetadata = sampleDeviceMetadata,
      attemptsPerPhase = 3,
      attemptSpacingMs = 0L
    )

    val thrown = runCatching {
      runner.run(listOf(samplePop())).toList()
    }.exceptionOrNull()

    assertEquals(0, probeCount.get())
    assertTrue(thrown is IcmpNetworkMonitorException)
    val error = thrown as IcmpNetworkMonitorException
    assertEquals("registerDefaultNetworkCallback", error.operation)
    assertEquals(rootCause, error.cause)
  }

  @Test
  fun `target summary and copyable report count only attempts with requestSent true`() {
    val attempts = listOf(
      IcmpAttemptResult(sequence = 1, status = IcmpAttemptStatus.SOCKET_UNAVAILABLE, failingOperation = "socket", requestSent = false),
      IcmpAttemptResult(sequence = 2, status = IcmpAttemptStatus.SOCKET_ERROR, failingOperation = "bind", requestSent = false),
      IcmpAttemptResult(sequence = 3, status = IcmpAttemptStatus.SOCKET_ERROR, failingOperation = "sendto", errno = 101, errnoName = "ENETUNREACH", requestSent = false),
      IcmpAttemptResult(sequence = 4, status = IcmpAttemptStatus.SOCKET_ERROR, failingOperation = "sendto", errorMessage = "Short send", requestSent = false),
      IcmpAttemptResult(sequence = 5, status = IcmpAttemptStatus.RESPONDED, rttNanos = 20_000_000L, rttMs = 20.0, senderIp = "1.1.1.1", requestSent = true),
      IcmpAttemptResult(sequence = 6, status = IcmpAttemptStatus.TIMEOUT, requestSent = true),
      IcmpAttemptResult(sequence = 7, status = IcmpAttemptStatus.CANCELLED, requestSent = true),
      IcmpAttemptResult(sequence = 8, status = IcmpAttemptStatus.NETWORK_CHANGED, requestSent = true)
    )

    val summary = IcmpTargetSummary.fromAttempts(attempts)

    assertEquals(4, summary.attemptsSent)
    assertEquals(1, summary.validReplies)
    assertEquals(1, summary.timeoutCount)
    assertEquals(4, summary.errorCount)

    val report = IcmpDiagnosticReport(
      scanId = "scan-attempts-sent",
      generatedAtEpochMs = 1_766_200_000_000L,
      deviceMetadata = sampleDeviceMetadata,
      networkSnapshot = IcmpNetworkSnapshot.NONE,
      networkChangedDuringRun = false,
      pollSliceMs = 100,
      attemptTimeoutMs = 1_000L,
      attemptSpacingMs = 200L,
      attemptsPerPhase = 8,
      phases = listOf(
        IcmpDiagnosticPhaseResult(
          phase = IcmpDiagnosticPhase.EXTERNAL_CONTROL,
          targetIp = "1.1.1.1",
          status = IcmpPhaseStatus.RESPONDED,
          attempts = attempts,
          summary = summary
        )
      )
    )

    assertTrue(report.toCopyableText().contains("attempts_sent: 4, valid_replies: 1, timeouts: 1, errors: 4"))
  }

  @Test
  fun `runner closes network monitor subscription once when collector cancels during Started event`() = runTest {
    val monitor = FakeMonitor(
      IcmpNetworkSnapshot(
        network = fakeNetwork(),
        transports = listOf("WIFI"),
        hasInternetCapability = true,
        isValidated = true,
        isVpn = false
      )
    )
    val probeCount = AtomicInteger(0)
    val cancelReason = CancellationException("cancelled during Started emission")

    val runner = IcmpDiagnosticRunner(
      networkMonitor = monitor,
      probeTarget = { _, _, _, seq, _ ->
        probeCount.incrementAndGet()
        IcmpAttemptResult(sequence = seq, status = IcmpAttemptStatus.TIMEOUT)
      },
      deviceMetadata = sampleDeviceMetadata,
      attemptsPerPhase = 3,
      attemptSpacingMs = 0L
    )

    val thrown = runCatching {
      runner.run(listOf(samplePop())).collect { event ->
        if (event is IcmpDiagnosticEvent.Started) {
          throw cancelReason
        }
      }
    }.exceptionOrNull()

    assertTrue(thrown is CancellationException)
    assertEquals(cancelReason, thrown)
    assertEquals(1, monitor.observeCount.get())
    assertEquals(1, monitor.closeCount.get())
    assertEquals(0, probeCount.get())
  }
}
