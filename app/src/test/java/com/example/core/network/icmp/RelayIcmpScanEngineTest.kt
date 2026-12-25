package com.example.core.network.icmp

import android.net.Network
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.Inet4Address
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RelayIcmpScanEngineTest {

  private class FakeMonitor(
    private val snapshot: IcmpNetworkSnapshot,
    private val registrationError: Exception? = null
  ) : IcmpNetworkMonitor {
    val captureCount = AtomicInteger(0)
    val observeCount = AtomicInteger(0)
    val closeCount = AtomicInteger(0)
    @Volatile private var listener: (() -> Unit)? = null

    override fun captureDefaultNetwork(): IcmpNetworkSnapshot {
      captureCount.incrementAndGet()
      return snapshot
    }

    override fun observeDefaultNetworkChanges(
      captured: IcmpNetworkSnapshot,
      onChanged: () -> Unit
    ): AutoCloseable {
      observeCount.incrementAndGet()
      registrationError?.let {
        throw IcmpNetworkMonitorException(
          operation = "registerDefaultNetworkCallback",
          message = "registerDefaultNetworkCallback failed: ${it.message}",
          cause = it
        )
      }
      listener = onChanged
      return AutoCloseable { closeCount.incrementAndGet() }
    }

    fun triggerNetworkChange() {
      listener?.invoke()
    }
  }

  private fun fakeNetwork(): Network = org.robolectric.shadow.api.Shadow.newInstanceOf(Network::class.java)

  private fun onlineSnapshot(network: Network = fakeNetwork(), isVpn: Boolean = false) = IcmpNetworkSnapshot(
    network = network,
    transports = if (isVpn) listOf("WIFI", "VPN") else listOf("WIFI"),
    hasInternetCapability = true,
    isValidated = true,
    isVpn = isVpn
  )

  private fun target(ip: String, popId: String = "fra", port: Int = 27015) = RelayProbeTarget(
    relayIp = ip,
    address = Ipv4TargetPolicy.parseNumericIpv4(ip)!!,
    associations = listOf(RelayTargetAssociation(popId = popId, relayPort = port))
  )

  private fun request(
    targets: List<RelayProbeTarget>,
    mode: RelayIcmpScanMode = RelayIcmpScanMode.FULL_RELAY,
    config: RelayIcmpScanConfig = RelayIcmpScanConfig(
      attemptsPerTarget = 3,
      attemptTimeoutMs = 1_000L,
      attemptSpacingMs = 250L,
      maxConcurrentTargets = 4,
      scanDeadlineMs = 30_000L
    )
  ) = RelayIcmpScanRequest(
    scanId = "scan-engine-test",
    mode = mode,
    targets = targets,
    config = config,
    rejectedEntries = emptyList(),
    metadataDistinctIpCountByPop = targets.flatMap { t -> t.associations.map { it.popId to t.relayIp } }
      .groupBy({ it.first }, { it.second })
      .mapValues { it.value.distinct().size },
    totalDistinctMetadataIpCount = targets.size
  )

  @Test
  fun `emits Started, TargetUpdated, Completed in order and binds every probe to the single captured Network`() = runTest {
    val capturedNetwork = fakeNetwork()
    val monitor = FakeMonitor(onlineSnapshot(network = capturedNetwork, isVpn = true))
    val seenNetworks = mutableListOf<Network?>()

    val engine = RelayIcmpScanEngine(
      networkMonitor = monitor,
      probeTarget = { target, network, _, sequence, _ ->
        seenNetworks += network
        IcmpAttemptResult(
          sequence = sequence,
          status = IcmpAttemptStatus.RESPONDED,
          rttNanos = 25_000_000L,
          rttMs = 25.0,
          senderIp = target.hostAddress,
          requestSent = true
        )
      },
      scanIdGenerator = { "scan-1" }
    )

    val events = engine.scan(
      request(
        targets = listOf(target("155.133.248.34"), target("146.66.155.34")),
        mode = RelayIcmpScanMode.QUICK_POP,
        config = RelayIcmpScanConfig(
          attemptsPerTarget = 1,
          attemptTimeoutMs = 1_000L,
          attemptSpacingMs = 0L,
          maxConcurrentTargets = 6,
          scanDeadlineMs = 15_000L
        )
      )
    ).toList()

    assertTrue(events.first() is RelayIcmpScanEvent.Started)
    assertTrue(events.last() is RelayIcmpScanEvent.Completed)
    val updates = events.filterIsInstance<RelayIcmpScanEvent.TargetUpdated>()
    assertEquals(2, updates.size)
    assertEquals(1, monitor.captureCount.get())
    assertEquals(1, monitor.observeCount.get())
    assertEquals(1, monitor.closeCount.get())
    assertEquals(2, seenNetworks.size)
    assertTrue(seenNetworks.all { it === capturedNetwork })
    val completed = events.last() as RelayIcmpScanEvent.Completed
    assertTrue(completed.report.networkSnapshot.isVpn)
    assertTrue(completed.report.targetResults.all { it.status == RelayIcmpTargetStatus.RESPONDED })
  }

  @Test
  fun `enforces maxConcurrentTargets bound and sequential per-target attempts with spacing`() = runTest {
    val monitor = FakeMonitor(onlineSnapshot())
    val activeCount = AtomicInteger(0)
    val maxActiveObserved = AtomicInteger(0)
    val activePerTarget = ConcurrentHashMap<String, AtomicInteger>()
    val concurrentSameTarget = AtomicBoolean(false)
    val attemptTimesByTarget = ConcurrentHashMap<String, MutableList<Long>>()
    val startTime = testScheduler.currentTime

    val engine = RelayIcmpScanEngine(
      networkMonitor = monitor,
      probeTarget = { target, _, _, seq, _ ->
        val ip = target.hostAddress!!
        val perTargetActive = activePerTarget.getOrPut(ip) { AtomicInteger(0) }.incrementAndGet()
        if (perTargetActive > 1) concurrentSameTarget.set(true)

        val currentActive = activeCount.incrementAndGet()
        maxActiveObserved.updateAndGet { maxOf(it, currentActive) }
        attemptTimesByTarget.getOrPut(ip) { mutableListOf() }.add(testScheduler.currentTime - startTime)

        delay(100L)
        activeCount.decrementAndGet()
        activePerTarget[ip]!!.decrementAndGet()

        IcmpAttemptResult(
          sequence = seq,
          status = IcmpAttemptStatus.RESPONDED,
          rttNanos = 20_000_000L,
          rttMs = 20.0,
          senderIp = ip,
          requestSent = true
        )
      }
    )

    val targets = (1..8).map { target("155.133.248.$it") }
    val events = engine.scan(
      request(
        targets = targets,
        config = RelayIcmpScanConfig(
          attemptsPerTarget = 3,
          attemptTimeoutMs = 1_000L,
          attemptSpacingMs = 250L,
          maxConcurrentTargets = 4,
          scanDeadlineMs = 30_000L
        )
      )
    ).toList()

    val completed = events.filterIsInstance<RelayIcmpScanEvent.Completed>().single()
    assertEquals(8, completed.report.targetResults.size)
    assertTrue("Expected max concurrency <= 4, saw ${maxActiveObserved.get()}", maxActiveObserved.get() <= 4)
    assertEquals(4, maxActiveObserved.get())
    assertFalse("Attempts for the same IP must remain sequential", concurrentSameTarget.get())
    attemptTimesByTarget.values.forEach { times ->
      assertEquals(3, times.size)
      // 100ms attempt + 250ms spacing = >= 350ms gap
      assertTrue(times[1] - times[0] >= 350L)
      assertTrue(times[2] - times[1] >= 350L)
    }
  }

  @Test
  fun `enforces one scan-wide monotonic deadline marking active incomplete as DEADLINE_EXCEEDED and never-started as SKIPPED_DEADLINE`() = runTest {
    val monitor = FakeMonitor(onlineSnapshot())
    val fakeNano = AtomicLong(0L)
    val observedTimeouts = mutableListOf<Long>()

    val engine = RelayIcmpScanEngine(
      networkMonitor = monitor,
      probeTarget = { target, _, timeoutMs, seq, _ ->
        synchronized(observedTimeouts) { observedTimeouts += timeoutMs }
        // Advance monotonic clock by 400 ms per attempt; deadline is 1,000 ms total.
        fakeNano.addAndGet(400_000_000L)
        IcmpAttemptResult(
          sequence = seq,
          status = IcmpAttemptStatus.RESPONDED,
          rttNanos = 30_000_000L,
          rttMs = 30.0,
          senderIp = target.hostAddress,
          requestSent = true
        )
      },
      nanoTime = { fakeNano.get() }
    )

    val targets = listOf(
      target("155.133.248.1"),
      target("155.133.248.2"),
      target("155.133.248.3")
    )
    val events = engine.scan(
      request(
        targets = targets,
        config = RelayIcmpScanConfig(
          attemptsPerTarget = 3,
          attemptTimeoutMs = 1_000L,
          attemptSpacingMs = 0L,
          maxConcurrentTargets = 1,
          scanDeadlineMs = 1_000L
        )
      )
    ).toList()

    val report = events.filterIsInstance<RelayIcmpScanEvent.Completed>().single().report
    assertTrue(report.deadlineExceeded)
    val byIp = report.targetResults.associateBy { it.relayIp }
    // Target 1 ran attempts 1 (400ms), 2 (800ms), 3 (1200ms -> completed, timeout bounded to 200ms!).
    // Target 2 & 3 never started before 1,000 ms deadline expired.
    assertEquals(RelayIcmpTargetStatus.RESPONDED, byIp["155.133.248.1"]!!.status)
    assertEquals(RelayIcmpTargetStatus.SKIPPED_DEADLINE, byIp["155.133.248.2"]!!.status)
    assertEquals(RelayIcmpTargetStatus.SKIPPED_DEADLINE, byIp["155.133.248.3"]!!.status)
    assertTrue("Last attempt timeout must be bounded by remaining scan budget", observedTimeouts.last() <= 200L)
    assertEquals(1, monitor.closeCount.get())
  }

  @Test
  fun `marks active target whose 3-attempt cycle cannot finish before deadline as DEADLINE_EXCEEDED retaining completed attempts`() = runTest {
    val monitor = FakeMonitor(onlineSnapshot())
    val fakeNano = AtomicLong(0L)

    val engine = RelayIcmpScanEngine(
      networkMonitor = monitor,
      probeTarget = { target, _, _, seq, _ ->
        fakeNano.addAndGet(600_000_000L)
        if (seq == 1) {
          IcmpAttemptResult(
            sequence = seq,
            status = IcmpAttemptStatus.RESPONDED,
            rttNanos = 20_000_000L,
            rttMs = 20.0,
            senderIp = target.hostAddress,
            requestSent = true
          )
        } else {
          // Second attempt exceeds deadline while incomplete (seq 3 never runs)
          fakeNano.addAndGet(600_000_000L)
          throw CancellationException("deadline")
        }
      },
      nanoTime = { fakeNano.get() }
    )

    val events = engine.scan(
      request(
        targets = listOf(target("155.133.248.1"), target("155.133.248.2")),
        config = RelayIcmpScanConfig(
          attemptsPerTarget = 3,
          attemptTimeoutMs = 1_000L,
          attemptSpacingMs = 0L,
          maxConcurrentTargets = 1,
          scanDeadlineMs = 1_000L
        )
      )
    ).toList()

    val report = events.filterIsInstance<RelayIcmpScanEvent.Completed>().single().report
    assertTrue(report.deadlineExceeded)
    val byIp = report.targetResults.associateBy { it.relayIp }
    assertEquals(RelayIcmpTargetStatus.DEADLINE_EXCEEDED, byIp["155.133.248.1"]!!.status)
    assertEquals(1, byIp["155.133.248.1"]!!.attemptsCompleted)
    assertFalse(byIp["155.133.248.1"]!!.isCycleComplete)
    assertEquals(RelayIcmpTargetStatus.SKIPPED_DEADLINE, byIp["155.133.248.2"]!!.status)
    assertEquals(1, monitor.closeCount.get())
  }

  @Test
  fun `default network change aborts in-flight and queued targets as NETWORK_CHANGED without probing replacement network`() = runTest {
    val monitor = FakeMonitor(onlineSnapshot())
    val calls = AtomicInteger(0)

    val engine = RelayIcmpScanEngine(
      networkMonitor = monitor,
      probeTarget = { target, _, _, seq, _ ->
        calls.incrementAndGet()
        if (calls.get() == 1) {
          monitor.triggerNetworkChange()
        }
        IcmpAttemptResult(
          sequence = seq,
          status = IcmpAttemptStatus.RESPONDED,
          rttNanos = 15_000_000L,
          rttMs = 15.0,
          senderIp = target.hostAddress,
          requestSent = true
        )
      }
    )

    val events = engine.scan(
      request(
        targets = listOf(target("155.133.248.1"), target("155.133.248.2")),
        config = RelayIcmpScanConfig(
          attemptsPerTarget = 3,
          attemptTimeoutMs = 1_000L,
          attemptSpacingMs = 0L,
          maxConcurrentTargets = 1,
          scanDeadlineMs = 30_000L
        )
      )
    ).toList()

    val report = events.filterIsInstance<RelayIcmpScanEvent.Completed>().single().report
    assertTrue(report.networkChangedDuringRun)
    assertEquals(1, calls.get())
    assertTrue(report.targetResults.all { it.status == RelayIcmpTargetStatus.NETWORK_CHANGED })
    assertEquals(1, monitor.closeCount.get())
  }

  @Test
  fun `no active INTERNET-capable network returns NETWORK_UNAVAILABLE for every target without invoking probes`() = runTest {
    val monitor = FakeMonitor(IcmpNetworkSnapshot.NONE)
    val calls = AtomicInteger(0)

    val engine = RelayIcmpScanEngine(
      networkMonitor = monitor,
      probeTarget = { _, _, _, seq, _ ->
        calls.incrementAndGet()
        IcmpAttemptResult(sequence = seq, status = IcmpAttemptStatus.TIMEOUT, requestSent = true)
      }
    )

    val events = engine.scan(request(listOf(target("155.133.248.1"), target("155.133.248.2")))).toList()
    val report = events.filterIsInstance<RelayIcmpScanEvent.Completed>().single().report

    assertEquals(0, calls.get())
    assertEquals(0, monitor.observeCount.get())
    assertEquals(0, monitor.closeCount.get())
    assertTrue(report.targetResults.all { it.status == RelayIcmpTargetStatus.NETWORK_UNAVAILABLE })
  }

  @Test
  fun `callback registration failure surfaces explicit exception without probing any target`() = runTest {
    val cause = SecurityException("Network callback denied")
    val monitor = FakeMonitor(onlineSnapshot(), registrationError = cause)
    val calls = AtomicInteger(0)

    val engine = RelayIcmpScanEngine(
      networkMonitor = monitor,
      probeTarget = { _, _, _, seq, _ ->
        calls.incrementAndGet()
        IcmpAttemptResult(sequence = seq, status = IcmpAttemptStatus.TIMEOUT, requestSent = true)
      }
    )

    val thrown = runCatching {
      engine.scan(request(listOf(target("155.133.248.1")))).toList()
    }.exceptionOrNull()

    assertEquals(0, calls.get())
    assertTrue(thrown is IcmpNetworkMonitorException)
    assertEquals(cause, thrown!!.cause)
  }

  @Test
  fun `controlled stopActiveScan converts active and queued targets to CANCELLED, emits Completed, closes subscription once, and allows subsequent scan`() = runTest {
    val monitor = FakeMonitor(onlineSnapshot())
    val probeEntered = CompletableDeferred<Unit>()
    val firstRun = AtomicBoolean(true)

    val engine = RelayIcmpScanEngine(
      networkMonitor = monitor,
      probeTarget = { target, _, _, seq, _ ->
        if (firstRun.get()) {
          probeEntered.complete(Unit)
          CompletableDeferred<Unit>().await()
        }
        IcmpAttemptResult(
          sequence = seq,
          status = IcmpAttemptStatus.RESPONDED,
          rttNanos = 10_000_000L,
          rttMs = 10.0,
          senderIp = target.hostAddress,
          requestSent = true
        )
      }
    )

    val firstDeferred = async {
      engine.scan(
        request(
          targets = listOf(target("155.133.248.1"), target("155.133.248.2")),
          config = RelayIcmpScanConfig(
            attemptsPerTarget = 3,
            attemptTimeoutMs = 1_000L,
            attemptSpacingMs = 0L,
            maxConcurrentTargets = 1,
            scanDeadlineMs = 30_000L
          )
        )
      ).toList()
    }

    probeEntered.await()
    assertTrue(engine.stopActiveScan())
    val firstEvents = firstDeferred.await()
    val firstReport = firstEvents.filterIsInstance<RelayIcmpScanEvent.Completed>().single().report
    assertTrue(firstReport.stoppedByUser)
    assertTrue(firstReport.targetResults.all { it.status == RelayIcmpTargetStatus.CANCELLED })
    assertEquals(1, monitor.closeCount.get())

    // Next scan must be able to run immediately after stop finishes cleanup.
    firstRun.set(false)
    val secondEvents = engine.scan(request(listOf(target("155.133.248.1")))).toList()
    val secondReport = secondEvents.filterIsInstance<RelayIcmpScanEvent.Completed>().single().report
    assertFalse(secondReport.stoppedByUser)
    assertEquals(RelayIcmpTargetStatus.RESPONDED, secondReport.targetResults.single().status)
    assertEquals(2, monitor.closeCount.get())
  }

  @Test
  fun `external collector cancellation propagates CancellationException, waits for child cleanup, closes subscription once, and releases gate`() = runTest {
    val monitor = FakeMonitor(onlineSnapshot())
    val probeStarted = CompletableDeferred<Unit>()
    val cleanupEntered = CompletableDeferred<Unit>()
    val releaseCleanup = CompletableDeferred<Unit>()
    val firstRun = AtomicBoolean(true)

    val engine = RelayIcmpScanEngine(
      networkMonitor = monitor,
      probeTarget = { target, _, _, seq, _ ->
        if (firstRun.get()) {
          probeStarted.complete(Unit)
          try {
            CompletableDeferred<Unit>().await()
          } finally {
            cleanupEntered.complete(Unit)
            withContext(NonCancellable) {
              releaseCleanup.await()
            }
          }
        }
        IcmpAttemptResult(
          sequence = seq,
          status = IcmpAttemptStatus.RESPONDED,
          rttNanos = 12_000_000L,
          rttMs = 12.0,
          senderIp = target.hostAddress,
          requestSent = true
        )
      }
    )

    var propagated: Throwable? = null
    val job = launch {
      try {
        engine.scan(request(listOf(target("155.133.248.1")))).toList()
      } catch (t: Throwable) {
        propagated = t
        throw t
      }
    }

    probeStarted.await()
    job.cancel(CancellationException("collector cancelled"))
    cleanupEntered.await()

    // While child cleanup is still running, single-flight gate MUST still be held.
    val busyError = runCatching {
      engine.scan(request(listOf(target("155.133.248.2")), mode = RelayIcmpScanMode.QUICK_POP)).toList()
    }.exceptionOrNull()
    assertTrue(busyError is RelayIcmpScanBusyException)

    releaseCleanup.complete(Unit)
    job.join()

    assertTrue(propagated is CancellationException)
    assertEquals(1, monitor.closeCount.get())

    // After cleanup completes, a new scan succeeds.
    firstRun.set(false)
    val nextEvents = engine.scan(request(listOf(target("155.133.248.1")))).toList()
    assertEquals(
      RelayIcmpTargetStatus.RESPONDED,
      nextEvents.filterIsInstance<RelayIcmpScanEvent.Completed>().single().report.targetResults.single().status
    )
    assertEquals(2, monitor.closeCount.get())
  }

  @Test
  fun `concurrent second scan receives RelayIcmpScanBusyException without queueing or overlapping`() = runTest {
    val monitor = FakeMonitor(onlineSnapshot())
    val gate = CompletableDeferred<Unit>()
    val entered = CompletableDeferred<Unit>()

    val engine = RelayIcmpScanEngine(
      networkMonitor = monitor,
      probeTarget = { target, _, _, seq, _ ->
        entered.complete(Unit)
        gate.await()
        IcmpAttemptResult(
          sequence = seq,
          status = IcmpAttemptStatus.RESPONDED,
          rttNanos = 10_000_000L,
          rttMs = 10.0,
          senderIp = target.hostAddress,
          requestSent = true
        )
      }
    )

    val first = async {
      engine.scan(request(listOf(target("155.133.248.1")), mode = RelayIcmpScanMode.FULL_RELAY)).toList()
    }
    entered.await()

    val secondError = runCatching {
      engine.scan(request(listOf(target("155.133.248.2")), mode = RelayIcmpScanMode.QUICK_POP)).toList()
    }.exceptionOrNull()
    assertTrue(secondError is RelayIcmpScanBusyException)

    gate.complete(Unit)
    val events = first.await()
    assertEquals(
      RelayIcmpTargetStatus.RESPONDED,
      events.filterIsInstance<RelayIcmpScanEvent.Completed>().single().report.targetResults.single().status
    )
  }

  @Test
  fun `watchdog triggers global deadline in real-time virtual clock when probe hangs`() = runTest {
    val monitor = FakeMonitor(onlineSnapshot())
    val fakeNano = AtomicLong(0L)

    val engine = RelayIcmpScanEngine(
      networkMonitor = monitor,
      probeTarget = { _, _, _, _, _ ->
        delay(5_000L)
        IcmpAttemptResult(sequence = 1, status = IcmpAttemptStatus.TIMEOUT, requestSent = true)
      },
      nanoTime = { testScheduler.currentTime * 1_000_000L + fakeNano.get() }
    )

    val deferred = async {
      engine.scan(
        request(
          targets = listOf(target("155.133.248.1"), target("155.133.248.2")),
          config = RelayIcmpScanConfig(
            attemptsPerTarget = 1,
            attemptTimeoutMs = 1_000L,
            attemptSpacingMs = 0L,
            maxConcurrentTargets = 1,
            scanDeadlineMs = 1_500L
          )
        )
      ).toList()
    }

    advanceTimeBy(1_600L)
    advanceUntilIdle()
    val report = deferred.await().filterIsInstance<RelayIcmpScanEvent.Completed>().single().report

    assertTrue(report.deadlineExceeded)
    val byIp = report.targetResults.associateBy { it.relayIp }
    assertEquals(RelayIcmpTargetStatus.DEADLINE_EXCEEDED, byIp["155.133.248.1"]!!.status)
    assertEquals(RelayIcmpTargetStatus.SKIPPED_DEADLINE, byIp["155.133.248.2"]!!.status)
    assertEquals(1, monitor.closeCount.get())
  }

  private class FakeProbeHandle(val id: Int) : IcmpSocketHandle

  private class CooperativeFakeSocketPlatform(
    private val onPoll: (pollIndex: Int) -> Boolean
  ) : IcmpSocketPlatform {
    val openCount = AtomicInteger(0)
    val sendCount = AtomicInteger(0)
    val closeCount = AtomicInteger(0)
    private val pollIndex = AtomicInteger(0)

    override fun openIcmpDatagramSocket(): IcmpSocketHandle =
      FakeProbeHandle(openCount.incrementAndGet())

    override fun bindToNetwork(handle: IcmpSocketHandle, network: Network) = Unit

    override fun sendTo(handle: IcmpSocketHandle, target: Inet4Address, payload: ByteArray): Int {
      sendCount.incrementAndGet()
      return payload.size
    }

    override fun pollReadable(handle: IcmpSocketHandle, timeoutMs: Int): Boolean =
      onPoll(pollIndex.getAndIncrement())

    override fun receiveFrom(handle: IcmpSocketHandle, buffer: ByteArray): ReceivedIcmpDatagram? = null

    override fun close(handle: IcmpSocketHandle) {
      closeCount.incrementAndGet()
    }
  }

  @Test
  fun `controlled Stop during in-flight probe after send preserves returned attempt with attemptsSent 1 and attemptsCompleted 1`() = runTest {
    val monitor = FakeMonitor(onlineSnapshot())
    lateinit var engine: RelayIcmpScanEngine
    val platform = CooperativeFakeSocketPlatform(
      onPoll = { idx ->
        if (idx == 0) {
          assertTrue(engine.stopActiveScan())
        }
        false
      }
    )
    val client = AndroidIcmpEchoClient(
      platform = platform,
      probeDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler)
    )
    engine = RelayIcmpScanEngine(
      networkMonitor = monitor,
      client = client
    )

    val events = engine.scan(
      request(
        targets = listOf(target("155.133.248.1")),
        config = RelayIcmpScanConfig(
          attemptsPerTarget = 3,
          attemptTimeoutMs = 1_000L,
          attemptSpacingMs = 0L,
          maxConcurrentTargets = 1,
          scanDeadlineMs = 30_000L
        )
      )
    ).toList()

    val report = events.filterIsInstance<RelayIcmpScanEvent.Completed>().single().report
    val result = report.targetResults.single()
    assertTrue(report.stoppedByUser)
    assertEquals(RelayIcmpTargetStatus.CANCELLED, result.status)
    assertEquals(1, result.attemptsSent)
    assertEquals(1, result.attemptsCompleted)
    assertEquals(1, result.attempts.size)
    assertTrue(result.attempts.single().requestSent)
    assertEquals(IcmpAttemptStatus.CANCELLED, result.attempts.single().status)
    assertFalse(result.isCycleComplete)
    assertEquals(1, platform.sendCount.get())
    assertEquals(1, platform.closeCount.get())
    assertEquals(1, monitor.closeCount.get())
  }

  @Test
  fun `network change during in-flight probe after send retains returned attempt with requestSent true and never starts another attempt`() = runTest {
    val monitor = FakeMonitor(onlineSnapshot())
    val platform = CooperativeFakeSocketPlatform(
      onPoll = { idx ->
        if (idx == 0) {
          monitor.triggerNetworkChange()
        }
        false
      }
    )
    val client = AndroidIcmpEchoClient(
      platform = platform,
      probeDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler)
    )
    val engine = RelayIcmpScanEngine(
      networkMonitor = monitor,
      client = client
    )

    val events = engine.scan(
      request(
        targets = listOf(target("155.133.248.1"), target("155.133.248.2")),
        config = RelayIcmpScanConfig(
          attemptsPerTarget = 3,
          attemptTimeoutMs = 1_000L,
          attemptSpacingMs = 0L,
          maxConcurrentTargets = 1,
          scanDeadlineMs = 30_000L
        )
      )
    ).toList()

    val report = events.filterIsInstance<RelayIcmpScanEvent.Completed>().single().report
    assertTrue(report.networkChangedDuringRun)
    val byIp = report.targetResults.associateBy { it.relayIp }
    val first = byIp["155.133.248.1"]!!
    val second = byIp["155.133.248.2"]!!
    assertEquals(RelayIcmpTargetStatus.NETWORK_CHANGED, first.status)
    assertEquals(1, first.attemptsSent)
    assertEquals(1, first.attemptsCompleted)
    assertTrue(first.attempts.single().requestSent)
    assertEquals(IcmpAttemptStatus.NETWORK_CHANGED, first.attempts.single().status)
    assertEquals(RelayIcmpTargetStatus.NETWORK_CHANGED, second.status)
    assertEquals(0, second.attemptsSent)
    assertEquals(0, second.attemptsCompleted)
    assertEquals(1, platform.sendCount.get())
    assertEquals(1, platform.closeCount.get())
    assertEquals(1, monitor.closeCount.get())
  }

  @Test
  fun `deadline interruption preserves completed attempts without fabricating unreturned attempt and keeps DEADLINE_EXCEEDED distinct`() = runTest {
    val monitor = FakeMonitor(onlineSnapshot())
    val fakeNano = AtomicLong(0L)
    val engine = RelayIcmpScanEngine(
      networkMonitor = monitor,
      probeTarget = { target, _, _, seq, _ ->
        if (seq == 1) {
          fakeNano.addAndGet(400_000_000L)
          IcmpAttemptResult(
            sequence = seq,
            status = IcmpAttemptStatus.RESPONDED,
            rttNanos = 25_000_000L,
            rttMs = 25.0,
            senderIp = target.hostAddress,
            requestSent = true
          )
        } else {
          // Never returns an outcome; deadline fires mid-flight.
          fakeNano.addAndGet(1_000_000_000L)
          throw CancellationException("in-flight deadline")
        }
      },
      nanoTime = { fakeNano.get() }
    )

    val events = engine.scan(
      request(
        targets = listOf(target("155.133.248.1")),
        config = RelayIcmpScanConfig(
          attemptsPerTarget = 3,
          attemptTimeoutMs = 1_000L,
          attemptSpacingMs = 0L,
          maxConcurrentTargets = 1,
          scanDeadlineMs = 1_000L
        )
      )
    ).toList()

    val report = events.filterIsInstance<RelayIcmpScanEvent.Completed>().single().report
    assertTrue(report.deadlineExceeded)
    assertFalse(report.stoppedByUser)
    assertFalse(report.networkChangedDuringRun)
    val result = report.targetResults.single()
    assertEquals(RelayIcmpTargetStatus.DEADLINE_EXCEEDED, result.status)
    assertEquals(1, result.attemptsSent)
    assertEquals(1, result.attemptsCompleted)
    assertEquals(IcmpAttemptStatus.RESPONDED, result.attempts.single().status)
    assertFalse(result.isCycleComplete)
    assertEquals(1, monitor.closeCount.get())
  }

  @Test
  fun `external collector cancellation still propagates CancellationException and never emits Completed`() = runTest {
    val monitor = FakeMonitor(onlineSnapshot())
    val pollEntered = CompletableDeferred<Unit>()
    val platform = CooperativeFakeSocketPlatform(
      onPoll = {
        pollEntered.complete(Unit)
        false
      }
    )
    val client = AndroidIcmpEchoClient(
      platform = platform,
      probeDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler)
    )
    val engine = RelayIcmpScanEngine(
      networkMonitor = monitor,
      client = client
    )

    val emitted = mutableListOf<RelayIcmpScanEvent>()
    var propagated: Throwable? = null
    val job = launch {
      try {
        engine.scan(request(listOf(target("155.133.248.1")))).collect { emitted += it }
      } catch (t: Throwable) {
        propagated = t
        throw t
      }
    }

    pollEntered.await()
    job.cancel(CancellationException("external cancel"))
    job.join()

    assertTrue(propagated is CancellationException)
    assertFalse(emitted.any { it is RelayIcmpScanEvent.Completed })
    assertEquals(1, platform.closeCount.get())
    assertEquals(1, monitor.closeCount.get())
  }
}
