package com.example.core.network.icmp

import android.net.Network
import com.example.core.model.Continent
import com.example.core.model.SdrPop
import com.example.core.model.SdrRelay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FullRelayScanPolicyTest {

  private class FakeMonitor(
    private val snapshot: IcmpNetworkSnapshot
  ) : IcmpNetworkMonitor {
    val closeCount = AtomicInteger(0)
    override fun captureDefaultNetwork(): IcmpNetworkSnapshot = snapshot
    override fun observeDefaultNetworkChanges(
      captured: IcmpNetworkSnapshot,
      onChanged: () -> Unit
    ): AutoCloseable = AutoCloseable { closeCount.incrementAndGet() }
  }

  private fun onlineSnapshot(): IcmpNetworkSnapshot = IcmpNetworkSnapshot(
    network = org.robolectric.shadow.api.Shadow.newInstanceOf(Network::class.java),
    transports = listOf("WIFI"),
    hasInternetCapability = true,
    isValidated = true,
    isVpn = false
  )

  private fun pop(id: String, relays: List<SdrRelay>) = SdrPop(
    id = id,
    name = id.uppercase(),
    region = "Region",
    nameFa = id,
    regionFa = "منطقه",
    continent = Continent.EUROPE,
    lat = 50.0,
    lon = 8.0,
    flag = "🇪🇺",
    relays = relays
  )

  private fun reply(ip: String, seq: Int, rttMs: Double) = IcmpAttemptResult(
    sequence = seq,
    status = IcmpAttemptStatus.RESPONDED,
    rttNanos = (rttMs * 1_000_000.0).toLong(),
    rttMs = rttMs,
    senderIp = ip,
    requestSent = true
  )

  @Test
  fun `schedules every distinct eligible IP once independent of input order and applies shared IP once per associated POP`() = runTest {
    val attemptsByIp = ConcurrentHashMap<String, AtomicInteger>()
    val active = AtomicInteger(0)
    val maxActive = AtomicInteger(0)
    val store = InMemoryLastResponsiveRelayStore()

    val engine = RelayIcmpScanEngine(
      networkMonitor = FakeMonitor(onlineSnapshot()),
      probeTarget = { target, _, timeoutMs, seq, _ ->
        assertEquals(1_000L, timeoutMs)
        val ip = target.hostAddress!!
        attemptsByIp.getOrPut(ip) { AtomicInteger(0) }.incrementAndGet()
        val cur = active.incrementAndGet()
        maxActive.updateAndGet { maxOf(it, cur) }
        delay(50L)
        active.decrementAndGet()
        reply(ip, seq, 30.0)
      }
    )

    val policy = FullRelayScanPolicy(
      catalog = RelayTargetCatalog(),
      engine = engine,
      lastResponsiveStore = store
    )

    val pops = listOf(
      pop(
        id = "vie",
        relays = listOf(
          SdrRelay("155.133.248.34", 27018),
          SdrRelay("10.0.0.1", 27015) // rejected private, kept in denominator!
        )
      ),
      pop(
        id = "fra",
        relays = listOf(
          SdrRelay("155.133.248.34", 27015),
          SdrRelay("155.133.248.34", 27020),
          SdrRelay("146.66.155.34", 27015)
        )
      )
    )

    val events = policy.scan(pops).toList()
    val report = events.filterIsInstance<RelayIcmpScanEvent.Completed>().single().report

    assertEquals(RelayIcmpScanMode.FULL_RELAY, report.mode)
    assertEquals(2, attemptsByIp.size)
    assertEquals(3, attemptsByIp["155.133.248.34"]!!.get())
    assertEquals(3, attemptsByIp["146.66.155.34"]!!.get())
    assertTrue(maxActive.get() <= 4)
    assertEquals(1, report.rejectedEntries.size)

    val summaries = report.popSummaries!!.associateBy { it.popId }
    // "fra": 2 distinct eligible IPs (shared IP counted once, not twice), denominator = 2
    assertEquals(2, summaries["fra"]!!.metadataDistinctIpCount)
    assertEquals(2, summaries["fra"]!!.respondingIpCount)
    assertEquals(2, summaries["fra"]!!.completedIpCycleCount)
    assertEquals(2, summaries["fra"]!!.qualifiedIpCount)
    assertEquals(1.0, summaries["fra"]!!.replyCoverage, 0.0001)
    assertEquals(1.0, summaries["fra"]!!.probeCompletionCoverage, 0.0001)

    // "vie": 1 eligible + 1 rejected private numeric IP -> denominator = 2
    assertEquals(2, summaries["vie"]!!.metadataDistinctIpCount)
    assertEquals(1, summaries["vie"]!!.respondingIpCount)
    assertEquals(1, summaries["vie"]!!.completedIpCycleCount)
    assertEquals(1, summaries["vie"]!!.qualifiedIpCount)
    assertEquals(0.5, summaries["vie"]!!.replyCoverage, 0.0001)
    assertEquals(0.5, summaries["vie"]!!.probeCompletionCoverage, 0.0001)
  }

  @Test
  fun `computes POP median from equal-weight per-IP averages of fully completed cycles with at least 2 of 3 replies only`() = runTest {
    val store = InMemoryLastResponsiveRelayStore()
    val callsByIp = ConcurrentHashMap<String, AtomicInteger>()

    val engine = RelayIcmpScanEngine(
      networkMonitor = FakeMonitor(onlineSnapshot()),
      probeTarget = { target, _, _, seq, _ ->
        val ip = target.hostAddress!!
        val attempt = callsByIp.getOrPut(ip) { AtomicInteger(0) }.incrementAndGet()
        when (ip) {
          // 3/3 replies: [10, 10, 10] -> avg = 10.0 (QUALIFIES, weight 1)
          "155.133.248.1" -> reply(ip, seq, 10.0)
          // 2/3 replies: [40, timeout, 60] -> avg = 50.0 (QUALIFIES, weight 1)
          "155.133.248.2" -> when (attempt) {
            1 -> reply(ip, seq, 40.0)
            2 -> IcmpAttemptResult(sequence = seq, status = IcmpAttemptStatus.TIMEOUT, requestSent = true)
            else -> reply(ip, seq, 60.0)
          }
          // 1/3 reply: [1, timeout, timeout] -> responding, completed, NOT qualified!
          "155.133.248.3" -> if (attempt == 1) {
            reply(ip, seq, 1.0)
          } else {
            IcmpAttemptResult(sequence = seq, status = IcmpAttemptStatus.TIMEOUT, requestSent = true)
          }
          // 0/3 replies -> NO_ECHO_REPLY, completed, NOT qualified!
          else -> IcmpAttemptResult(sequence = seq, status = IcmpAttemptStatus.TIMEOUT, requestSent = true)
        }
      },
      nowEpochMs = { 5_000L }
    )

    val policy = FullRelayScanPolicy(RelayTargetCatalog(), engine, store)
    val pops = listOf(
      pop(
        id = "fra",
        relays = listOf(
          SdrRelay("155.133.248.1", 27015),
          SdrRelay("155.133.248.2", 27015),
          SdrRelay("155.133.248.3", 27015),
          SdrRelay("155.133.248.4", 27015),
          SdrRelay("192.168.1.10", 27015) // rejected private, stays in denominator (total 5)
        )
      )
    )

    val report = policy.scan(pops).toList().filterIsInstance<RelayIcmpScanEvent.Completed>().single().report
    val byIp = report.targetResults.associateBy { it.relayIp }
    assertEquals(RelayIcmpTargetStatus.RESPONDED, byIp["155.133.248.1"]!!.status)
    assertEquals(RelayIcmpTargetStatus.RESPONDED, byIp["155.133.248.2"]!!.status)
    assertEquals(RelayIcmpTargetStatus.RESPONDED, byIp["155.133.248.3"]!!.status)
    assertEquals(RelayIcmpTargetStatus.NO_ECHO_REPLY, byIp["155.133.248.4"]!!.status)
    assertNull(byIp["155.133.248.2"]!!.adjacentJitterMs)

    val summary = report.popSummaries!!.single()
    // Qualified per-IP averages = [10.0, 50.0] -> equal-weight median = 30.0
    // (Must NOT be min=1.0, must NOT pool packets [10,10,10,40,60] -> 10.0!)
    assertNotNull(summary.medianRelayRttMs)
    assertEquals(30.0, summary.medianRelayRttMs!!, 0.001)
    assertEquals(2, summary.qualifiedIpCount)
    assertEquals(3, summary.respondingIpCount)
    assertEquals(4, summary.completedIpCycleCount)
    assertEquals(5, summary.metadataDistinctIpCount)
    assertEquals(3.0 / 5.0, summary.replyCoverage, 0.0001)
    assertEquals(4.0 / 5.0, summary.probeCompletionCoverage, 0.0001)
  }

  @Test
  fun `returns null POP median when no IP qualifies and keeps deadline-skipped targets in denominator`() = runTest {
    val store = InMemoryLastResponsiveRelayStore()
    val fakeNano = AtomicLong(0L)
    val engine = RelayIcmpScanEngine(
      networkMonitor = FakeMonitor(onlineSnapshot()),
      probeTarget = { target, _, _, seq, _ ->
        // Advance past 30s deadline right after first attempt.
        fakeNano.addAndGet(31_000_000_000L)
        reply(target.hostAddress!!, seq, 25.0)
      },
      nanoTime = { fakeNano.get() },
      nowEpochMs = { 9_000L }
    )

    val policy = FullRelayScanPolicy(RelayTargetCatalog(), engine, store)
    val pops = listOf(
      pop(
        id = "fra",
        relays = listOf(
          SdrRelay("155.133.248.1", 27015),
          SdrRelay("155.133.248.2", 27015),
          SdrRelay("155.133.248.3", 27015)
        )
      )
    )

    val report = policy.scan(pops).toList().filterIsInstance<RelayIcmpScanEvent.Completed>().single().report
    assertTrue(report.deadlineExceeded)
    val summary = report.popSummaries!!.single()
    assertNull(summary.medianRelayRttMs)
    assertEquals(0, summary.qualifiedIpCount)
    assertEquals(1, summary.respondingIpCount)
    assertEquals(0, summary.completedIpCycleCount)
    assertEquals(3, summary.metadataDistinctIpCount)
    assertEquals(1.0 / 3.0, summary.replyCoverage, 0.0001)
    assertEquals(0.0, summary.probeCompletionCoverage, 0.0001)
  }

  @Test
  fun `updates LastResponsiveRelayStore only with targets that had at least one validated reply after Completed`() = runTest {
    val store = InMemoryLastResponsiveRelayStore()
    var clock = 1_000L
    val engine = RelayIcmpScanEngine(
      networkMonitor = FakeMonitor(onlineSnapshot()),
      probeTarget = { target, _, _, seq, _ ->
        val ip = target.hostAddress!!
        when (ip) {
          "155.133.248.1" -> IcmpAttemptResult(sequence = seq, status = IcmpAttemptStatus.TIMEOUT, requestSent = true)
          "155.133.248.2" -> {
            clock = 2_000L
            reply(ip, seq, 30.0)
          }
          else -> {
            clock = 4_000L
            reply(ip, seq, 50.0)
          }
        }
      },
      nowEpochMs = { clock }
    )

    val policy = FullRelayScanPolicy(RelayTargetCatalog(), engine, store)
    val pops = listOf(
      pop(
        id = "fra",
        relays = listOf(
          SdrRelay("155.133.248.1", 27015), // timeout only -> must NOT be stored
          SdrRelay("155.133.248.2", 27015), // responded at t=2000
          SdrRelay("155.133.248.3", 27015)  // responded at t=4000 (most recent!)
        )
      )
    )

    val report = policy.scan(pops).toList().filterIsInstance<RelayIcmpScanEvent.Completed>().single().report
    assertFalse(report.stoppedByUser)

    assertEquals(
      "155.133.248.3",
      store.preferredIpFor("fra", setOf("155.133.248.1", "155.133.248.2", "155.133.248.3"))
    )
    // If .3 disappears from metadata, falls back to next most recent responsive (.2).
    assertEquals(
      "155.133.248.2",
      store.preferredIpFor("fra", setOf("155.133.248.1", "155.133.248.2"))
    )
    // Timeout-only .1 must never be returned.
    assertNull(store.preferredIpFor("fra", setOf("155.133.248.1")))
  }
}
