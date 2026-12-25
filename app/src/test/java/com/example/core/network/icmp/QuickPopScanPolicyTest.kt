package com.example.core.network.icmp

import android.net.Network
import com.example.core.model.Continent
import com.example.core.model.SdrPop
import com.example.core.model.SdrRelay
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class QuickPopScanPolicyTest {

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

  private class SpyLastResponsiveStore(
    private val delegate: InMemoryLastResponsiveRelayStore = InMemoryLastResponsiveRelayStore()
  ) : LastResponsiveRelayStore {
    val recordCallCount = AtomicInteger(0)

    override fun preferredIpFor(popId: String, eligibleIps: Set<String>): String? =
      delegate.preferredIpFor(popId, eligibleIps)

    override fun recordCompletedFullScan(targetResults: List<RelayIcmpTargetResult>) {
      recordCallCount.incrementAndGet()
      delegate.recordCompletedFullScan(targetResults)
    }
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
  fun `selects one eligible Relay per POP using deterministic fallback independent of input ordering`() = runTest {
    val store = SpyLastResponsiveStore()
    val probedIps = mutableListOf<String>()
    val engine = RelayIcmpScanEngine(
      networkMonitor = FakeMonitor(onlineSnapshot()),
      probeTarget = { target, _, timeoutMs, seq, _ ->
        assertEquals(1_000L, timeoutMs)
        val ip = target.hostAddress!!
        synchronized(probedIps) { probedIps += ip }
        reply(ip, seq, 28.0)
      }
    )
    val policy = QuickPopScanPolicy(RelayTargetCatalog(), engine, store)

    val pops = listOf(
      pop(
        id = "fra",
        relays = listOf(
          SdrRelay("155.133.248.34", 27020),
          SdrRelay("146.66.155.34", 27018),
          SdrRelay("146.66.155.34", 27015),
          SdrRelay("10.0.0.1", 27015) // ineligible
        )
      ),
      pop(
        id = "vie",
        relays = listOf(
          SdrRelay("185.25.183.10", 27015),
          SdrRelay("185.25.183.2", 27016)
        )
      )
    )

    val report1 = policy.scan(pops).toList().filterIsInstance<RelayIcmpScanEvent.Completed>().single().report
    val firstProbed = probedIps.sorted()
    probedIps.clear()
    val report2 = policy.scan(
      pops.reversed().map { it.copy(relays = it.relays.reversed()) }
    ).toList().filterIsInstance<RelayIcmpScanEvent.Completed>().single().report

    assertEquals(RelayIcmpScanMode.QUICK_POP, report1.mode)
    assertNull(report1.popSummaries)
    assertEquals(listOf("146.66.155.34", "185.25.183.10"), firstProbed)
    assertEquals(firstProbed, probedIps.sorted())
    assertEquals(
      report1.quickPopSamples!!.map { Triple(it.popId, it.relayIp, it.relayPort) },
      report2.quickPopSamples!!.map { Triple(it.popId, it.relayIp, it.relayPort) }
    )
    assertEquals(27015, report1.quickPopSamples.first { it.popId == "fra" }.relayPort)
    assertEquals(0, store.recordCallCount.get())
  }

  @Test
  fun `prefers most recently responsive Full IP only if still eligible and belonging to that POP metadata`() = runTest {
    val store = SpyLastResponsiveStore()
    val probedIps = mutableListOf<String>()
    var clock = 1_000L

    val engine = RelayIcmpScanEngine(
      networkMonitor = FakeMonitor(onlineSnapshot()),
      probeTarget = { target, _, _, seq, _ ->
        val ip = target.hostAddress!!
        synchronized(probedIps) { probedIps += ip }
        clock += 100L
        reply(ip, seq, 33.0)
      },
      nowEpochMs = { clock }
    )

    val fullPolicy = FullRelayScanPolicy(RelayTargetCatalog(), engine, store)
    val quickPolicy = QuickPopScanPolicy(RelayTargetCatalog(), engine, store)

    val initialPops = listOf(
      pop(
        id = "fra",
        relays = listOf(
          SdrRelay("146.66.155.34", 27015), // lexicographically first
          SdrRelay("155.133.248.34", 27015) // will complete later -> more recent!
        )
      )
    )
    fullPolicy.scan(initialPops).toList()
    assertEquals(1, store.recordCallCount.get())

    // Quick MUST pick 155.133.248.34 (most recently responsive) and MUST NOT update the store!
    probedIps.clear()
    val quickReport1 = quickPolicy.scan(initialPops).toList().filterIsInstance<RelayIcmpScanEvent.Completed>().single().report
    assertEquals(listOf("155.133.248.34"), probedIps)
    assertEquals("155.133.248.34", quickReport1.quickPopSamples!!.single().relayIp)
    assertEquals(1, store.recordCallCount.get())

    // If 155.133.248.34 is removed from fra's current metadata, Quick falls back to 146.66.155.34.
    probedIps.clear()
    val updatedPops = listOf(
      pop(
        id = "fra",
        relays = listOf(
          SdrRelay("146.66.155.34", 27015),
          SdrRelay("185.25.183.1", 27015)
        )
      )
    )
    val quickReport2 = quickPolicy.scan(updatedPops).toList().filterIsInstance<RelayIcmpScanEvent.Completed>().single().report
    assertEquals(listOf("146.66.155.34"), probedIps)
    assertEquals("146.66.155.34", quickReport2.quickPopSamples!!.single().relayIp)
  }

  @Test
  fun `deduplicates shared selected IP globally and restricts associations to POPs that actually selected it`() = runTest {
    val store = SpyLastResponsiveStore()
    val attemptsByIp = ConcurrentHashMap<String, AtomicInteger>()

    val engine = RelayIcmpScanEngine(
      networkMonitor = FakeMonitor(onlineSnapshot()),
      probeTarget = { target, _, _, seq, _ ->
        val ip = target.hostAddress!!
        attemptsByIp.getOrPut(ip) { AtomicInteger(0) }.incrementAndGet()
        reply(ip, seq, 22.0)
      }
    )

    // Pre-record 185.25.183.1 for popC so popC does NOT select shared IP 155.133.248.34.
    store.recordCompletedFullScan(
      listOf(
        RelayIcmpTargetResult.fromAttempts(
          relayIp = "185.25.183.1",
          associations = listOf(RelayTargetAssociation("popC", 27015)),
          status = RelayIcmpTargetStatus.RESPONDED,
          attempts = listOf(reply("185.25.183.1", 1, 20.0)),
          startedAtEpochMs = 1_000L,
          completedAtEpochMs = 2_000L,
          isCycleComplete = true
        )
      )
    )

    val quickPolicy = QuickPopScanPolicy(RelayTargetCatalog(), engine, store)
    val pops = listOf(
      pop("popA", listOf(SdrRelay("155.133.248.34", 27015))),
      pop("popB", listOf(SdrRelay("155.133.248.34", 27018))),
      pop("popC", listOf(SdrRelay("155.133.248.34", 27015), SdrRelay("185.25.183.1", 27015)))
    )

    val report = quickPolicy.scan(pops).toList().filterIsInstance<RelayIcmpScanEvent.Completed>().single().report
    assertEquals(2, attemptsByIp.size)
    assertEquals(1, attemptsByIp["155.133.248.34"]!!.get())
    assertEquals(1, attemptsByIp["185.25.183.1"]!!.get())

    val sharedResult = report.targetResults.first { it.relayIp == "155.133.248.34" }
    // popC selected 185.25.183.1, so popC MUST NOT appear in sharedResult.associations!
    assertEquals(
      setOf("popA", "popB"),
      sharedResult.associations.map { it.popId }.toSet()
    )
    assertEquals(3, report.quickPopSamples!!.size)
    val samplesByPop = report.quickPopSamples.associateBy { it.popId }
    assertEquals("155.133.248.34", samplesByPop["popA"]!!.relayIp)
    assertEquals("155.133.248.34", samplesByPop["popB"]!!.relayIp)
    assertEquals("185.25.183.1", samplesByPop["popC"]!!.relayIp)
  }

  @Test
  fun `enforces max 6 concurrent targets and single attempt per unique selected IP with null RTT on timeout`() = runTest {
    val store = SpyLastResponsiveStore()
    val active = AtomicInteger(0)
    val maxActive = AtomicInteger(0)
    val calls = AtomicInteger(0)

    val engine = RelayIcmpScanEngine(
      networkMonitor = FakeMonitor(onlineSnapshot()),
      probeTarget = { target, _, _, seq, _ ->
        calls.incrementAndGet()
        val cur = active.incrementAndGet()
        maxActive.updateAndGet { maxOf(it, cur) }
        delay(50L)
        active.decrementAndGet()
        val ip = target.hostAddress!!
        if (ip == "155.133.248.1") {
          IcmpAttemptResult(sequence = seq, status = IcmpAttemptStatus.TIMEOUT, requestSent = true)
        } else {
          reply(ip, seq, 19.0)
        }
      }
    )

    val quickPolicy = QuickPopScanPolicy(RelayTargetCatalog(), engine, store)
    val pops = (1..10).map { i -> pop("pop$i", listOf(SdrRelay("155.133.248.$i", 27015))) }
    val report = quickPolicy.scan(pops).toList().filterIsInstance<RelayIcmpScanEvent.Completed>().single().report

    assertEquals(10, calls.get())
    assertEquals(6, maxActive.get())
    val timeoutSample = report.quickPopSamples!!.first { it.popId == "pop1" }
    assertEquals(RelayIcmpTargetStatus.NO_ECHO_REPLY, timeoutSample.status)
    assertNull(timeoutSample.rttMs)
  }

  @Test
  fun `Quick and Full sharing the same engine cannot overlap in either direction`() = runTest {
    val store = InMemoryLastResponsiveRelayStore()
    val gate = CompletableDeferred<Unit>()
    val entered = CompletableDeferred<Unit>()
    val engine = RelayIcmpScanEngine(
      networkMonitor = FakeMonitor(onlineSnapshot()),
      probeTarget = { target, _, _, seq, _ ->
        entered.complete(Unit)
        gate.await()
        reply(target.hostAddress!!, seq, 25.0)
      }
    )
    val fullPolicy = FullRelayScanPolicy(RelayTargetCatalog(), engine, store)
    val quickPolicy = QuickPopScanPolicy(RelayTargetCatalog(), engine, store)
    val pops = listOf(pop("fra", listOf(SdrRelay("155.133.248.34", 27015))))

    // Quick rejected while Full is active.
    val fullJob = async { fullPolicy.scan(pops).toList() }
    entered.await()
    val quickBusy = runCatching { quickPolicy.scan(pops).toList() }.exceptionOrNull()
    assertTrue(quickBusy is RelayIcmpScanBusyException)
    gate.complete(Unit)
    fullJob.await()

    // Full rejected while Quick is active.
    val gate2 = CompletableDeferred<Unit>()
    val entered2 = CompletableDeferred<Unit>()
    val engine2 = RelayIcmpScanEngine(
      networkMonitor = FakeMonitor(onlineSnapshot()),
      probeTarget = { target, _, _, seq, _ ->
        entered2.complete(Unit)
        gate2.await()
        reply(target.hostAddress!!, seq, 25.0)
      }
    )
    val fullPolicy2 = FullRelayScanPolicy(RelayTargetCatalog(), engine2, store)
    val quickPolicy2 = QuickPopScanPolicy(RelayTargetCatalog(), engine2, store)

    val quickJob = async { quickPolicy2.scan(pops).toList() }
    entered2.await()
    val fullBusy = runCatching { fullPolicy2.scan(pops).toList() }.exceptionOrNull()
    assertTrue(fullBusy is RelayIcmpScanBusyException)
    gate2.complete(Unit)
    quickJob.await()
  }
}
