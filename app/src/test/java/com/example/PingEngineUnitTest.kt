package com.example

import androidx.compose.ui.geometry.Offset
import com.example.core.data.local.PingHistoryEntity
import com.example.core.model.ComparisonWinner
import com.example.core.model.Continent
import com.example.core.model.MeasurementCapability
import com.example.core.model.MeasurementConfidence
import com.example.core.model.MeasurementProvenance
import com.example.core.model.MeasurementResult
import com.example.core.model.MeasurementSource
import com.example.core.model.MeasurementState
import com.example.core.model.MeasurementType
import com.example.core.model.OriginPreset
import com.example.core.model.PingResult
import com.example.core.model.PingStatus
import com.example.core.model.RecommendationOutcome
import com.example.core.model.RelayNetworkAvailability
import com.example.core.model.RoutePopMetric
import com.example.core.model.RouteSnapshot
import com.example.core.model.RouteTagPreset
import com.example.core.model.SdrPop
import com.example.core.model.SdrPopWithPing
import com.example.core.model.SdrRelay
import com.example.core.model.UserPreferences
import com.example.core.network.LegacyExperimentalUdpProber
import com.example.core.network.PingEngine
import com.example.core.network.PopMeasurementProvider
import com.example.core.network.RelayedPingSample
import com.example.core.network.RouteComparisonCalculator
import com.example.core.network.ScanEvent
import com.example.core.network.SdrConfigResponseDto
import com.example.core.network.SdrNetworkModule
import com.example.core.network.SdrPopMapper
import com.example.core.network.SmartServerAdvisor
import com.example.core.network.ValveSdrConstants
import com.example.core.network.ValveSdrMeasurementProvider
import com.example.core.network.ValveSdrNativeBridge
import com.example.core.util.NumberFormatter
import com.example.features.map.EqualEarthProjection
import com.example.features.map.MapPerfTracker
import com.example.features.map.MapPopNode
import com.example.features.map.MapViewModel
import com.example.features.map.PopCoordinateQuality
import com.example.features.map.WorldAtlasData
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PingEngineUnitTest {

  private fun samplePop(id: String = "fra") = SdrPop(
    id = id,
    name = "Frankfurt",
    region = "Germany",
    nameFa = "فرانکفورت",
    regionFa = "آلمان",
    continent = Continent.EUROPE,
    lat = 50.1109,
    lon = 8.6821,
    flag = "🇩🇪",
    relays = listOf(SdrRelay(ip = "155.133.248.34", port = 27015))
  )

  private class FakeValveSdrBridge(
    override val isAvailable: Boolean = true,
    override val unavailableReason: String = "Fake unavailable",
    var status: RelayNetworkAvailability = RelayNetworkAvailability.CURRENT,
    var upToDate: Boolean = true,
    var inProgress: Boolean = false,
    var pops: List<String> = listOf("dxb", "fra", "iad", "mad"),
    var directPings: Map<String, Int> = emptyMap(),
    var relayedPings: Map<String, RelayedPingSample> = emptyMap(),
    var throwOnInit: Throwable? = null,
    var throwOnDirectPing: Throwable? = null,
    var onCheckUpToDate: ((Float) -> Boolean)? = null,
    var onIsInProgress: (() -> Boolean)? = null
  ) : ValveSdrNativeBridge {
    val initCalls = AtomicInteger(0)
    val checkUpToDateCalls = AtomicInteger(0)
    val inProgressCalls = AtomicInteger(0)
    val directPingCalls = AtomicInteger(0)
    var shutdownCalled = false

    override fun initRelayNetworkAccess() {
      initCalls.incrementAndGet()
      throwOnInit?.let { throw it }
    }

    override fun getRelayNetworkStatus(): RelayNetworkAvailability = status
    override fun checkPingDataUpToDate(maxAgeSeconds: Float): Boolean {
      checkUpToDateCalls.incrementAndGet()
      return onCheckUpToDate?.invoke(maxAgeSeconds) ?: upToDate
    }

    override fun isPingMeasurementInProgress(): Boolean {
      inProgressCalls.incrementAndGet()
      return onIsInProgress?.invoke() ?: inProgress
    }

    override fun getPopCount(): Int = pops.size
    override fun getPopList(): List<String> = pops
    override fun getDirectPingToPop(popId: String): Int {
      directPingCalls.incrementAndGet()
      throwOnDirectPing?.let { throw it }
      return directPings[popId] ?: ValveSdrConstants.PING_UNKNOWN
    }

    override fun getPingToDataCenter(popId: String): RelayedPingSample =
      relayedPings[popId] ?: RelayedPingSample(ValveSdrConstants.PING_UNKNOWN, null)

    override fun shutdown() {
      shutdownCalled = true
    }
  }

  private fun fakeProvider(
    available: Boolean = true,
    supportedTypes: Set<MeasurementType> = setOf(MeasurementType.DIRECT_POP_RTT),
    supportsTimeSeriesSampling: Boolean = false,
    onMeasure: suspend (SdrPop, Long) -> MeasurementResult
  ): PopMeasurementProvider = object : PopMeasurementProvider {
    override val capability = MeasurementCapability(
      available = available,
      supportedTypes = if (available) supportedTypes else emptySet(),
      status = if (available) MeasurementState.SUCCESS else MeasurementState.UNAVAILABLE,
      reason = if (available) "Fake ready" else "Fake unavailable",
      supportsTimeSeriesSampling = available && supportsTimeSeriesSampling
    )

    override suspend fun initialize(): MeasurementState =
      if (available) MeasurementState.SUCCESS else MeasurementState.UNAVAILABLE

    override suspend fun getRelayNetworkStatus(): RelayNetworkAvailability =
      if (available) RelayNetworkAvailability.CURRENT else RelayNetworkAvailability.CANNOT_TRY

    override suspend fun isPingDataUpToDate(maxAgeSeconds: Float): Boolean = available
    override suspend fun isMeasurementInProgress(): Boolean = false

    override suspend fun ensurePingDataFresh(
      maxAgeSeconds: Float,
      timeoutMs: Long,
      pollIntervalMs: Long
    ): MeasurementState = if (available) MeasurementState.SUCCESS else MeasurementState.UNAVAILABLE

    override suspend fun measureDirectPopRtt(popId: String, nowMillis: Long): MeasurementResult =
      onMeasure(samplePop(popId), nowMillis)

    override suspend fun measureRelayedDataCenterRtt(popId: String, nowMillis: Long): MeasurementResult =
      onMeasure(samplePop(popId), nowMillis)

    override suspend fun measurePop(pop: SdrPop, nowMillis: Long): MeasurementResult =
      onMeasure(pop, nowMillis)

    override fun shutdown() = Unit
  }

  @Test
  fun `SdrPopMapper parses Steam GetSDRConfig JSON and excludes partner POPs like Alibaba Cloud Beijing`() {
    val rawJson = """
      {
        "revision": 123456,
        "pops": {
          "dxb": {
            "desc": "Dubai",
            "geo": [55.2708, 25.2048],
            "relays": [
              { "ipv4": "185.25.183.10", "port_range": [27015, 27068] }
            ]
          },
          "fra": {
            "desc": "Frankfurt",
            "geo": [8.6821, 50.1109],
            "relays": [
              { "ipv4": "155.133.248.34", "port_range": [27020, 27050] }
            ]
          },
          "bjs": {
            "desc": "Alibaba Cloud Beijing",
            "geo": [116.4074, 39.9042],
            "partners": 2,
            "relays": [
              { "ipv4": "39.156.182.1", "port_range": [27015, 27068] }
            ]
          },
          "pwt": {
            "desc": "Tianjin",
            "geo": [117.3616, 39.3434],
            "relays": [
              { "ipv4": "111.11.11.11", "port_range": [27015, 27068] }
            ]
          },
          "empty_pop": {
            "desc": "PartnerOnly",
            "partners": 1,
            "relays": []
          }
        }
      }
    """.trimIndent()

    val adapter = SdrNetworkModule.moshi.adapter(SdrConfigResponseDto::class.java)
    val dto = adapter.fromJson(rawJson)
    assertNotNull(dto)

    val pops = SdrPopMapper.mapResponse(dto!!)
    assertEquals(2, pops.size)
    assertFalse(pops.any { it.id == "bjs" || it.id == "pwt" || it.name.contains("Alibaba", ignoreCase = true) })

    val dubai = pops.first { it.id == "dxb" }
    assertEquals("Dubai (UAE)", dubai.localizedDisplayTitle(isPersian = false))
    assertEquals("دبی (امارات)", dubai.localizedDisplayTitle(isPersian = true))
    assertEquals("185.25.183.10", dubai.primaryRelay?.ip)
    assertEquals(27015, dubai.primaryRelay?.port)
    assertEquals(25.2048, dubai.lat, 0.001)
    assertEquals(55.2708, dubai.lon, 0.001)

    val fra = pops.first { it.id == "fra" }
    assertEquals(27020, fra.primaryRelay?.port)
  }

  @Test
  fun `SdrPopMapper mapRawJson keeps Valve POPs with partners=1 or 3 and tolerates malformed entries`() {
    val rawJson = """
      {
        "revision": 998877,
        "pops": {
          "fra": {
            "desc": "Frankfurt",
            "geo": [8.6821, 50.1109],
            "partners": 1,
            "relays": [
              { "ipv4": "155.133.248.34", "port_range": [27015, 27068] }
            ]
          },
          "hkg": {
            "desc": "Hong Kong",
            "geo": [114.1694, 22.3193],
            "partners": 3,
            "relays": [
              { "ipv4": "153.254.86.10" }
            ]
          },
          "bjs": {
            "desc": "Alibaba Cloud Beijing",
            "geo": [116.4074, 39.9042],
            "partners": 2,
            "relays": [
              { "ipv4": "39.156.182.1", "port_range": [27015, 27068] }
            ]
          },
          "broken_pop": {
            "desc": 12345,
            "partners": { "unexpected": true },
            "relays": "not_an_array"
          }
        }
      }
    """.trimIndent()

    val pops = SdrPopMapper.mapRawJson(rawJson)
    assertEquals(2, pops.size)
    assertTrue(pops.any { it.id == "fra" })
    assertTrue(pops.any { it.id == "hkg" && it.primaryRelay?.port == 27015 })
    assertFalse(pops.any { it.id == "bjs" || it.id == "broken_pop" })
  }

  @Suppress("DEPRECATION")
  @Test
  fun `LegacyExperimentalUdpProber retains valid A2S_INFO query payload isolated from SDR pipeline`() {
    val expected = byteArrayOf(
      0xFF.toByte(),
      0xFF.toByte(),
      0xFF.toByte(),
      0xFF.toByte(),
      0x54.toByte()
    ) + "Source Engine Query\u0000".toByteArray(Charsets.US_ASCII)

    assertArrayEquals(expected, LegacyExperimentalUdpProber.A2S_INFO_PAYLOAD)
    assertEquals(25, LegacyExperimentalUdpProber.A2S_INFO_PAYLOAD.size)
  }

  @Test
  fun `default ValveSdrMeasurementProvider reports honest UNAVAILABLE without fabricated metrics`() = runTest {
    val provider = ValveSdrMeasurementProvider()
    assertFalse(provider.capability.available)
    assertEquals(MeasurementState.UNAVAILABLE, provider.capability.status)

    val result = provider.measureDirectPopRtt("fra", nowMillis = 1234L)
    assertEquals(MeasurementType.UNAVAILABLE, result.type)
    assertEquals(MeasurementSource.NONE, result.source)
    assertEquals(MeasurementState.UNAVAILABLE, result.state)
    assertNull(result.rttMs)
    assertNull(result.jitterMs)
    assertNull(result.packetLossPercent)
    assertNull(result.stabilityScore)
    assertEquals(MeasurementConfidence.NONE, result.confidence)
  }

  @Test
  fun `ValveSdrMeasurementProvider initializes single-flight and distinguishes direct vs relayed RTT with scalar confidence`() = runTest {
    val bridge = FakeValveSdrBridge(
      directPings = mapOf("fra" to 48, "dxb" to 22),
      relayedPings = mapOf("iad" to RelayedPingSample(rttMs = 112, viaRelayPopId = "lhr"))
    )
    var nowMs = 5_000L
    val provider = ValveSdrMeasurementProvider(bridge = bridge, clockMs = { nowMs })

    assertFalse(provider.capability.supportsTimeSeriesSampling)

    val initResults = List(6) { async { provider.initialize() } }.awaitAll()
    assertTrue(initResults.all { it == MeasurementState.SUCCESS })
    assertEquals(1, bridge.initCalls.get())

    // Verify scan-level freshness once before reading multiple POPs
    assertEquals(MeasurementState.SUCCESS, provider.ensurePingDataFresh())
    assertEquals(1, bridge.checkUpToDateCalls.get())

    val direct = provider.measureDirectPopRtt("FRA", nowMillis = nowMs)
    assertEquals("fra", direct.popId)
    assertEquals(MeasurementType.DIRECT_POP_RTT, direct.type)
    assertEquals(MeasurementState.SUCCESS, direct.state)
    assertEquals(48, direct.rttMs)
    assertNull(direct.viaRelayPopId)
    assertNull(direct.jitterMs)
    assertNull(direct.packetLossPercent)
    assertNull(direct.stabilityScore)
    assertNull(direct.sampleCount)
    assertEquals(MeasurementConfidence.MEDIUM, direct.confidence)
    assertEquals(MeasurementProvenance.CACHE_FRESHNESS_VERIFIED, direct.provenance)
    assertNull(direct.measurementGenerationId)
    assertNull(direct.refreshCompletedAtMs)
    assertEquals(nowMs, direct.freshnessVerifiedAtMs)
    assertEquals(nowMs, direct.readAtMs)

    // Move into upper half of freshness window (200s out of 300s) -> confidence drops to LOW
    nowMs += 200_000L
    val relayed = provider.measureRelayedDataCenterRtt("iad", nowMillis = nowMs)
    assertEquals(MeasurementType.RELAYED_DATACENTER_RTT, relayed.type)
    assertEquals(MeasurementState.SUCCESS, relayed.state)
    assertEquals(112, relayed.rttMs)
    assertEquals("lhr", relayed.viaRelayPopId)
    assertNull(relayed.jitterMs)
    assertNull(relayed.packetLossPercent)
    assertNull(relayed.stabilityScore)
    assertNull(relayed.sampleCount)
    assertEquals(MeasurementConfidence.LOW, relayed.confidence)
    assertEquals(MeasurementProvenance.CACHE_FRESHNESS_VERIFIED, relayed.provenance)
    assertNull(relayed.measurementGenerationId)

    // Per-POP reads must NEVER call CheckPingDataUpToDate() again.
    assertEquals(1, bridge.checkUpToDateCalls.get())
  }

  @Test
  fun `ValveSdrMeasurementProvider distinguishes cache-hit verification from genuinely observed refresh generations`() = runTest {
    var nowMs = 1_000_000L
    var refreshRunning = false
    var polls = 0
    var upToDateResponse = true
    val bridge = FakeValveSdrBridge(
      directPings = mapOf("fra" to 44, "dxb" to 21),
      onCheckUpToDate = {
        if (!upToDateResponse) {
          refreshRunning = true
          polls = 0
        }
        upToDateResponse
      },
      onIsInProgress = {
        if (!refreshRunning) {
          false
        } else {
          polls++
          if (polls >= 2) {
            refreshRunning = false
            false
          } else {
            true
          }
        }
      }
    )

    val provider = ValveSdrMeasurementProvider(
      bridge = bridge,
      maxPingAgeSeconds = 300f,
      clockMs = { nowMs },
      sessionPrefix = "prov"
    )

    // 1. CheckPingDataUpToDate() == true with no prior observed refresh -> CACHE_FRESHNESS_VERIFIED, null generationId/completedAt.
    assertEquals(MeasurementState.SUCCESS, provider.ensurePingDataFresh(timeoutMs = 2_000L, pollIntervalMs = 20L))
    val cacheRead1 = provider.measureDirectPopRtt("fra", nowMillis = nowMs)
    assertEquals(MeasurementProvenance.CACHE_FRESHNESS_VERIFIED, cacheRead1.provenance)
    assertNull(cacheRead1.measurementGenerationId)
    assertNull(cacheRead1.refreshCompletedAtMs)
    assertEquals(nowMs, cacheRead1.freshnessVerifiedAtMs)

    // 2. Repeated CheckPingDataUpToDate() == true still does NOT mint a generationId.
    nowMs += 30_000L
    assertEquals(MeasurementState.SUCCESS, provider.ensurePingDataFresh(timeoutMs = 2_000L, pollIntervalMs = 20L))
    val cacheRead2 = provider.measureDirectPopRtt("fra", nowMillis = nowMs)
    assertEquals(MeasurementProvenance.CACHE_FRESHNESS_VERIFIED, cacheRead2.provenance)
    assertNull(cacheRead2.measurementGenerationId)
    assertNull(cacheRead2.refreshCompletedAtMs)

    // 3. Real refresh cycle (false -> inProgress true -> false with CURRENT) mints EXACTLY one generation ID shared across POP reads.
    nowMs += 10_000L
    upToDateResponse = false
    assertEquals(MeasurementState.SUCCESS, provider.ensurePingDataFresh(timeoutMs = 2_000L, pollIntervalMs = 20L))
    val verifiedAt = nowMs
    val gen1Fra = provider.measureDirectPopRtt("fra", nowMillis = nowMs)
    nowMs += 2_000L
    val gen1Dxb = provider.measureDirectPopRtt("dxb", nowMillis = nowMs)
    assertEquals(MeasurementProvenance.VERIFIED_REFRESH_GENERATION, gen1Fra.provenance)
    assertEquals("prov-g1", gen1Fra.measurementGenerationId)
    assertEquals(verifiedAt, gen1Fra.refreshCompletedAtMs)
    assertEquals("prov-g1", gen1Dxb.measurementGenerationId)
    assertEquals(verifiedAt + 2_000L, gen1Dxb.readAtMs)

    // 4. Subsequent cache-hit within window preserves previous generationId (never mints g2) and marks CACHE_FRESHNESS_VERIFIED.
    nowMs += 60_000L
    upToDateResponse = true
    assertEquals(MeasurementState.SUCCESS, provider.ensurePingDataFresh(timeoutMs = 2_000L, pollIntervalMs = 20L))
    val cacheAfterRefresh = provider.measureDirectPopRtt("fra", nowMillis = nowMs)
    assertEquals(MeasurementProvenance.CACHE_FRESHNESS_VERIFIED, cacheAfterRefresh.provenance)
    assertEquals("prov-g1", cacheAfterRefresh.measurementGenerationId)
    assertEquals(verifiedAt, cacheAfterRefresh.refreshCompletedAtMs)
    assertEquals(nowMs, cacheAfterRefresh.freshnessVerifiedAtMs)

    // 5. Cache-hit AFTER previous generation expires (> 300s) clears generationId instead of attributing unseen Steam refresh to g1.
    nowMs = verifiedAt + 301_000L
    assertEquals(MeasurementState.SUCCESS, provider.ensurePingDataFresh(timeoutMs = 2_000L, pollIntervalMs = 20L))
    val cacheAfterExpiry = provider.measureDirectPopRtt("fra", nowMillis = nowMs)
    assertEquals(MeasurementProvenance.CACHE_FRESHNESS_VERIFIED, cacheAfterExpiry.provenance)
    assertNull(cacheAfterExpiry.measurementGenerationId)
    assertNull(cacheAfterExpiry.refreshCompletedAtMs)
  }

  @Test
  fun `ValveSdrMeasurementProvider handles sentinels, init states, stale data, unknown POP, and invalid POP ID`() = runTest {
    // 1. Sentinel -1, -2, and unexpected negative -99
    val sentinelBridge = FakeValveSdrBridge(
      directPings = mapOf("fra" to -1, "dxb" to -2, "iad" to -99)
    )
    val sentinelProvider = ValveSdrMeasurementProvider(sentinelBridge)
    assertEquals(MeasurementState.SUCCESS, sentinelProvider.ensurePingDataFresh())
    assertEquals(MeasurementState.FAILED, sentinelProvider.measureDirectPopRtt("fra").state)
    assertNull(sentinelProvider.measureDirectPopRtt("fra").rttMs)
    assertEquals(MeasurementState.INITIALIZING, sentinelProvider.measureDirectPopRtt("dxb").state)
    assertNull(sentinelProvider.measureDirectPopRtt("dxb").rttMs)
    assertEquals(MeasurementState.FAILED, sentinelProvider.measureDirectPopRtt("iad").state)
    assertNull(sentinelProvider.measureDirectPopRtt("iad").rttMs)

    // 2. Invalid POP format and unknown POP
    assertEquals(MeasurementState.INVALID_POP, sentinelProvider.measureDirectPopRtt("bad!pop").state)
    assertEquals(MeasurementState.UNKNOWN_POP, sentinelProvider.measureDirectPopRtt("xyz").state)

    // 3. Init failure
    val failedBridge = FakeValveSdrBridge(throwOnInit = IllegalStateException("SDK init boom"))
    assertEquals(MeasurementState.FAILED, ValveSdrMeasurementProvider(failedBridge).ensurePingDataFresh())
    assertEquals(MeasurementState.FAILED, ValveSdrMeasurementProvider(failedBridge).measureDirectPopRtt("fra").state)

    // 4. Measurement in progress
    val busyBridge = FakeValveSdrBridge(status = RelayNetworkAvailability.ATTEMPTING, inProgress = true)
    assertEquals(MeasurementState.INITIALIZING, ValveSdrMeasurementProvider(busyBridge).measureDirectPopRtt("fra").state)

    // 5. Stale ping data stays STALE and per-POP reads never trigger CheckPingDataUpToDate()
    val staleBridge = FakeValveSdrBridge(upToDate = false, inProgress = false)
    val staleProvider = ValveSdrMeasurementProvider(staleBridge)
    assertEquals(MeasurementState.STALE, staleProvider.ensurePingDataFresh())
    assertEquals(1, staleBridge.checkUpToDateCalls.get())
    val staleResult = staleProvider.measureDirectPopRtt("fra")
    assertEquals(MeasurementState.STALE, staleResult.state)
    assertNull(staleResult.rttMs)
    assertEquals(1, staleBridge.checkUpToDateCalls.get())
  }

  @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
  @Test
  fun `ValveSdrMeasurementProvider refresh lifecycle enforces one refresh per scan, waits on in-progress, handles timeout and cancellation`() = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)

    // Case A: Scan over 3 POPs invokes CheckPingDataUpToDate() exactly once (no repeated refresh per POP).
    val scanBridge = FakeValveSdrBridge(
      directPings = mapOf("dxb" to 25, "fra" to 60, "iad" to 110)
    )
    val scanEngine = PingEngine(
      measurementProvider = ValveSdrMeasurementProvider(scanBridge),
      ioDispatcher = dispatcher
    )
    val scanEvents = scanEngine.scanAll(listOf(samplePop("dxb"), samplePop("fra"), samplePop("iad"))).toList()
    assertEquals(3, scanEvents.filterIsInstance<ScanEvent.PopCompleted>().size)
    assertEquals(1, scanBridge.checkUpToDateCalls.get())

    // Case B: Existing fresh data returns SUCCESS immediately without polling.
    val freshBridge = FakeValveSdrBridge(upToDate = true, inProgress = false, directPings = mapOf("fra" to 40))
    val freshProvider = ValveSdrMeasurementProvider(freshBridge)
    assertEquals(MeasurementState.SUCCESS, freshProvider.ensurePingDataFresh(timeoutMs = 5_000L, pollIntervalMs = 100L))
    assertEquals(1, freshBridge.checkUpToDateCalls.get())
    assertEquals(40, freshProvider.measureDirectPopRtt("fra").rttMs)

    // Case C: Refresh already in progress -> waits for completion WITHOUT calling CheckPingDataUpToDate().
    var busyPolls = 0
    val alreadyRunningBridge = FakeValveSdrBridge(
      status = RelayNetworkAvailability.CURRENT,
      upToDate = false,
      directPings = mapOf("fra" to 52),
      onIsInProgress = {
        busyPolls++
        busyPolls <= 2 // true on entry and first poll, false on second poll
      }
    )
    val alreadyRunningProvider = ValveSdrMeasurementProvider(alreadyRunningBridge)
    val busyResult = alreadyRunningProvider.ensurePingDataFresh(timeoutMs = 2_000L, pollIntervalMs = 50L)
    assertEquals(MeasurementState.SUCCESS, busyResult)
    assertEquals(0, alreadyRunningBridge.checkUpToDateCalls.get())
    assertEquals(52, alreadyRunningProvider.measureDirectPopRtt("fra").rttMs)

    // Case D: Stale data triggers refresh via CheckPingDataUpToDate() and waits until completion.
    var refreshStarted = false
    var refreshPolls = 0
    val refreshBridge = FakeValveSdrBridge(
      status = RelayNetworkAvailability.CURRENT,
      directPings = mapOf("fra" to 47),
      onCheckUpToDate = {
        refreshStarted = true
        false
      },
      onIsInProgress = {
        if (!refreshStarted) {
          false
        } else {
          refreshPolls++
          refreshPolls <= 2 // true right after checkPingDataUpToDate, completes on 2nd poll
        }
      }
    )
    val refreshProvider = ValveSdrMeasurementProvider(refreshBridge)
    assertEquals(MeasurementState.SUCCESS, refreshProvider.ensurePingDataFresh(timeoutMs = 2_000L, pollIntervalMs = 50L))
    assertEquals(1, refreshBridge.checkUpToDateCalls.get())
    assertEquals(47, refreshProvider.measureDirectPopRtt("fra").rttMs)

    // Case E: Refresh timeout never returns SUCCESS with old data.
    val timeoutBridge = FakeValveSdrBridge(
      status = RelayNetworkAvailability.ATTEMPTING,
      upToDate = false,
      inProgress = true,
      directPings = mapOf("fra" to 33)
    )
    val timeoutProvider = ValveSdrMeasurementProvider(timeoutBridge)
    val timeoutState = timeoutProvider.ensurePingDataFresh(timeoutMs = 200L, pollIntervalMs = 50L)
    assertEquals(MeasurementState.INITIALIZING, timeoutState)
    val readAfterTimeout = timeoutProvider.measureDirectPopRtt("fra")
    assertEquals(MeasurementState.INITIALIZING, readAfterTimeout.state)
    assertNull(readAfterTimeout.rttMs)

    // Case F: Cancellation during refresh wait propagates CancellationException.
    val cancelBridge = FakeValveSdrBridge(
      status = RelayNetworkAvailability.ATTEMPTING,
      upToDate = false,
      inProgress = true
    )
    val cancelProvider = ValveSdrMeasurementProvider(cancelBridge)
    val job = async {
      cancelProvider.ensurePingDataFresh(timeoutMs = 10_000L, pollIntervalMs = 100L)
    }
    testScheduler.advanceTimeBy(150L)
    job.cancel(CancellationException("user cancelled"))
    var caughtCancel = false
    try {
      job.await()
    } catch (_: CancellationException) {
      caughtCancel = true
    }
    assertTrue("Expected CancellationException during refresh wait", caughtCancel)

    // Case G: Stale data stays unavailable until refreshed (never returns SUCCESS on old data).
    val unrefreshedBridge = FakeValveSdrBridge(
      status = RelayNetworkAvailability.CURRENT,
      upToDate = false,
      inProgress = false,
      directPings = mapOf("fra" to 29)
    )
    val unrefreshedEngine = PingEngine(
      measurementProvider = ValveSdrMeasurementProvider(unrefreshedBridge),
      ioDispatcher = dispatcher
    )
    val staleEvents = unrefreshedEngine.scanAll(listOf(samplePop("fra"))).toList()
    assertEquals(1, staleEvents.size)
    assertTrue(staleEvents.single() is ScanEvent.RefreshIncomplete)
    assertEquals(MeasurementState.STALE, (staleEvents.single() as ScanEvent.RefreshIncomplete).state)
    assertEquals(0, unrefreshedBridge.directPingCalls.get())
  }

  @Test
  fun `ValveSdrMeasurementProvider propagates CancellationException`() = runTest {
    val bridge = FakeValveSdrBridge(throwOnDirectPing = CancellationException("cancelled"))
    val provider = ValveSdrMeasurementProvider(bridge)
    assertEquals(MeasurementState.SUCCESS, provider.ensurePingDataFresh())
    var caught = false
    try {
      provider.measureDirectPopRtt("fra")
    } catch (_: CancellationException) {
      caught = true
    }
    assertTrue("Expected CancellationException to propagate", caught)
  }

  @Test
  fun `scanAll emits ProviderUnavailable when no valid measurement provider is available`() = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    val engine = PingEngine(
      measurementProvider = ValveSdrMeasurementProvider(),
      ioDispatcher = dispatcher
    )
    val events = engine.scanAll(listOf(samplePop("dxb"), samplePop("fra"))).toList()
    assertEquals(1, events.size)
    assertTrue(events.first() is ScanEvent.ProviderUnavailable)
  }

  @Test
  fun `scanAll emits completed events for every SDR POP when provider is available`() = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    val bridge = FakeValveSdrBridge(
      directPings = mapOf("dxb" to 28, "fra" to 64, "iad" to 120)
    )
    val engine = PingEngine(
      measurementProvider = ValveSdrMeasurementProvider(bridge),
      ioDispatcher = dispatcher
    )
    val pops = listOf(samplePop("dxb"), samplePop("fra"), samplePop("iad"))
    val events = engine.scanAll(pops).toList()

    val completedEvents = events.filterIsInstance<ScanEvent.PopCompleted>()
    assertEquals(3, completedEvents.size)
    assertEquals(setOf("dxb", "fra", "iad"), completedEvents.map { it.pop.id }.toSet())
    assertEquals(3, completedEvents.maxOf { it.completedCount })
    assertTrue(completedEvents.all { it.result.hasValidRtt })
    assertTrue(completedEvents.all {
      it.result.jitterMs == null &&
        it.result.packetLossPercent == null &&
        it.result.stabilityScore == null &&
        it.result.sampleCount == null &&
        it.result.confidence == MeasurementConfidence.MEDIUM
    })
    assertEquals(1, bridge.checkUpToDateCalls.get())
  }

  @Test
  fun `runLiveStressTest returns honest UNAVAILABLE with null metrics when provider unavailable or lacks time-series sampling`() = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)

    // 1. Unavailable provider
    val unavailableEngine = PingEngine(
      measurementProvider = ValveSdrMeasurementProvider(),
      ioDispatcher = dispatcher
    )
    val unavailableStates = unavailableEngine.runLiveStressTest(samplePop(), durationSeconds = 5, intervalMs = 10L).toList()
    assertEquals(1, unavailableStates.size)
    val only = unavailableStates.single()
    assertFalse(only.isRunning)
    assertFalse(only.isCompleted)
    assertEquals(MeasurementState.UNAVAILABLE, only.availabilityState)
    assertNull(only.avgPingMs)
    assertNull(only.jitterMs)
    assertNull(only.packetLossPercent)
    assertNull(only.spikeCount)
    assertNull(only.stabilityScore)

    // 2. Available scalar-only provider (supportsTimeSeriesSampling = false) must NOT be polled to fake stress metrics.
    var scalarMeasureCalls = 0
    val scalarProvider = fakeProvider(
      available = true,
      supportsTimeSeriesSampling = false
    ) { pop, now ->
      scalarMeasureCalls++
      MeasurementResult(
        popId = pop.id,
        type = MeasurementType.DIRECT_POP_RTT,
        source = MeasurementSource.VALVE_SDR_NATIVE,
        state = MeasurementState.SUCCESS,
        rttMs = 45,
        sampleCount = null,
        confidence = MeasurementConfidence.MEDIUM,
        timestampMillis = now
      )
    }
    val scalarEngine = PingEngine(measurementProvider = scalarProvider, ioDispatcher = dispatcher)
    val scalarStates = scalarEngine.runLiveStressTest(samplePop(), durationSeconds = 5, intervalMs = 10L).toList()
    assertEquals(1, scalarStates.size)
    assertEquals(MeasurementState.UNAVAILABLE, scalarStates.single().availabilityState)
    assertNull(scalarStates.single().jitterMs)
    assertNull(scalarStates.single().packetLossPercent)
    assertNull(scalarStates.single().p95PingMs)
    assertEquals(0, scalarMeasureCalls)
  }

  @Test
  fun `runLiveStressTest detects latency spikes, packet loss, and P95 latency only when provider supports time-series sampling`() = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    val responses = ArrayDeque<Int?>(listOf(40, 42, 110, null, 41))
    val provider = fakeProvider(
      available = true,
      supportsTimeSeriesSampling = true
    ) { pop, now ->
      val rtt = responses.removeFirstOrNull()
      if (rtt != null) {
        MeasurementResult(
          popId = pop.id,
          type = MeasurementType.DIRECT_POP_RTT,
          source = MeasurementSource.DIRECT_GAME_SERVER,
          state = MeasurementState.SUCCESS,
          rttMs = rtt,
          sampleCount = 1,
          confidence = MeasurementConfidence.LOW,
          timestampMillis = now
        )
      } else {
        MeasurementResult(
          popId = pop.id,
          type = MeasurementType.DIRECT_POP_RTT,
          source = MeasurementSource.DIRECT_GAME_SERVER,
          state = MeasurementState.FAILED,
          rttMs = null,
          confidence = MeasurementConfidence.NONE,
          timestampMillis = now
        )
      }
    }
    val engine = PingEngine(measurementProvider = provider, ioDispatcher = dispatcher)
    val states = engine.runLiveStressTest(samplePop(), durationSeconds = 5, intervalMs = 10L).toList()

    val finalState = states.last()
    assertTrue(finalState.isCompleted)
    assertFalse(finalState.isRunning)
    assertEquals(5, finalState.samples.size)
    assertEquals(40, finalState.minPingMs)
    assertEquals(110, finalState.maxPingMs)
    assertEquals(110, finalState.p95PingMs)
    assertEquals(20, finalState.packetLossPercent)
    assertEquals(1, finalState.spikeCount)
  }

  @Test
  fun `computeConfidence enforces exact P0_2_4 boundaries across age, sample count, legacy, and unavailable states`() {
    val maxAge = 300_000L
    val halfAge = maxAge / 2L

    // Invalid, unavailable, non-SUCCESS, legacy, negative age, zero/negative sample count -> NONE
    assertEquals(
      MeasurementConfidence.NONE,
      PingEngine.computeConfidence(MeasurementType.LEGACY_EXPERIMENTAL_A2S, MeasurementState.SUCCESS, 5, 0L, maxAge)
    )
    assertEquals(
      MeasurementConfidence.NONE,
      PingEngine.computeConfidence(MeasurementType.UNAVAILABLE, MeasurementState.SUCCESS, 5, 0L, maxAge)
    )
    assertEquals(
      MeasurementConfidence.NONE,
      PingEngine.computeConfidence(MeasurementType.DIRECT_POP_RTT, MeasurementState.STALE, 5, 0L, maxAge)
    )
    assertEquals(
      MeasurementConfidence.NONE,
      PingEngine.computeConfidence(MeasurementType.DIRECT_POP_RTT, MeasurementState.SUCCESS, 5, 0L, maxAge, isLegacy = true)
    )
    assertEquals(
      MeasurementConfidence.NONE,
      PingEngine.computeConfidence(MeasurementType.DIRECT_POP_RTT, MeasurementState.SUCCESS, 3, -1L, maxAge)
    )
    assertEquals(
      MeasurementConfidence.NONE,
      PingEngine.computeConfidence(MeasurementType.DIRECT_POP_RTT, MeasurementState.SUCCESS, 0, 10_000L, maxAge)
    )
    assertEquals(
      MeasurementConfidence.NONE,
      PingEngine.computeConfidence(MeasurementType.DIRECT_POP_RTT, MeasurementState.SUCCESS, -2, 10_000L, maxAge)
    )

    // Scalar official SDR (sampleCount == null): <= half -> MEDIUM, half+1..max -> LOW, max+1 -> NONE
    assertEquals(
      MeasurementConfidence.MEDIUM,
      PingEngine.computeConfidence(MeasurementType.DIRECT_POP_RTT, MeasurementState.SUCCESS, null, halfAge, maxAge)
    )
    assertEquals(
      MeasurementConfidence.LOW,
      PingEngine.computeConfidence(MeasurementType.DIRECT_POP_RTT, MeasurementState.SUCCESS, null, halfAge + 1L, maxAge)
    )
    assertEquals(
      MeasurementConfidence.LOW,
      PingEngine.computeConfidence(MeasurementType.DIRECT_POP_RTT, MeasurementState.SUCCESS, null, maxAge, maxAge)
    )
    assertEquals(
      MeasurementConfidence.NONE,
      PingEngine.computeConfidence(MeasurementType.DIRECT_POP_RTT, MeasurementState.SUCCESS, null, maxAge + 1L, maxAge)
    )

    // Non-official scalar (GAME_SERVER_RTT, sampleCount == null) -> LOW within window
    assertEquals(
      MeasurementConfidence.LOW,
      PingEngine.computeConfidence(MeasurementType.GAME_SERVER_RTT, MeasurementState.SUCCESS, null, 1_000L, maxAge)
    )

    // Independent sample counts: 1 -> LOW, 2 -> MEDIUM, 3 -> HIGH; exactly maxAge stays valid; maxAge+1 -> NONE
    assertEquals(
      MeasurementConfidence.LOW,
      PingEngine.computeConfidence(MeasurementType.DIRECT_POP_RTT, MeasurementState.SUCCESS, 1, maxAge, maxAge)
    )
    assertEquals(
      MeasurementConfidence.MEDIUM,
      PingEngine.computeConfidence(MeasurementType.DIRECT_POP_RTT, MeasurementState.SUCCESS, 2, maxAge, maxAge)
    )
    assertEquals(
      MeasurementConfidence.HIGH,
      PingEngine.computeConfidence(MeasurementType.DIRECT_POP_RTT, MeasurementState.SUCCESS, 3, maxAge, maxAge)
    )
    assertEquals(
      MeasurementConfidence.NONE,
      PingEngine.computeConfidence(MeasurementType.DIRECT_POP_RTT, MeasurementState.SUCCESS, 3, maxAge + 1L, maxAge)
    )
  }

  @Test
  fun `calculateJitter returns null for fewer than 2 samples`() {
    assertNull(PingEngine.calculateJitter(emptyList()))
    assertNull(PingEngine.calculateJitter(listOf(42)))
    assertEquals(9, PingEngine.calculateJitter(listOf(30, 42, 36)))
  }

  @Test
  fun `calculateStabilityScore returns null when jitter or loss missing and 100 for zero jitter and loss`() {
    assertNull(PingEngine.calculateStabilityScore(jitterMs = null, packetLossPercent = 0))
    assertNull(PingEngine.calculateStabilityScore(jitterMs = 3, packetLossPercent = null))
    assertNull(PingEngine.calculateStabilityScore(jitterMs = null, packetLossPercent = null))

    val zeroJitter = PingEngine.calculateStabilityScore(jitterMs = 0, packetLossPercent = 0)!!
    val lowJitter = PingEngine.calculateStabilityScore(jitterMs = 1, packetLossPercent = 0)!!
    val mildJitter = PingEngine.calculateStabilityScore(jitterMs = 8, packetLossPercent = 0)!!
    val moderate13ms = PingEngine.calculateStabilityScore(jitterMs = 13, packetLossPercent = 0)!!
    val high25ms = PingEngine.calculateStabilityScore(jitterMs = 25, packetLossPercent = 0)!!
    val extreme35ms = PingEngine.calculateStabilityScore(jitterMs = 35, packetLossPercent = 0)!!
    val withLoss = PingEngine.calculateStabilityScore(jitterMs = 2, packetLossPercent = 33)!!

    assertEquals(100, zeroJitter)
    assertTrue("Expected 95+ for 1ms jitter, got $lowJitter", lowJitter >= 95)
    assertTrue("Expected mild drop for 8ms jitter, got $mildJitter", mildJitter in 82..94)
    assertTrue("Expected 70-80 for 13ms jitter, got $moderate13ms", moderate13ms in 70..80)
    assertTrue("Expected >= 50 for 25ms jitter, got $high25ms", high25ms in 50..68)
    assertTrue("Expected < 50 for 35ms extreme jitter, got $extreme35ms", extreme35ms < 50)
    assertTrue("Expected <= 50 for 33% packet loss, got $withLoss", withLoss <= 50)
  }

  @Test
  fun `RouteComparisonCalculator rejects incompatible types and legacy snapshots`() {
    val directSnap = RouteSnapshot(
      id = 1L,
      tagName = "Wi-Fi",
      preset = RouteTagPreset.WIFI,
      createdAtMillis = 1000L,
      bestPopId = "dxb",
      bestPopTitle = "Dubai",
      bestPopTitleFa = "دبی",
      bestPopFlag = "🇦🇪",
      bestPingMs = 45,
      avgTop5PingMs = 60,
      reachableCount = 1,
      metrics = listOf(
        RoutePopMetric("dxb", "Dubai", "دبی", "🇦🇪", 45, null, null, null, MeasurementType.DIRECT_POP_RTT, null, false)
      ),
      measurementType = MeasurementType.DIRECT_POP_RTT,
      isLegacy = false
    )
    val relayedSnap = directSnap.copy(
      id = 2L,
      tagName = "VPN",
      measurementType = MeasurementType.RELAYED_DATACENTER_RTT,
      metrics = listOf(
        RoutePopMetric("dxb", "Dubai", "دبی", "🇦🇪", 60, null, null, null, MeasurementType.RELAYED_DATACENTER_RTT, "fra", false)
      )
    )
    val legacySnap = directSnap.copy(
      id = 3L,
      tagName = "Old Scan",
      measurementType = MeasurementType.LEGACY_EXPERIMENTAL_A2S,
      isLegacy = true
    )

    assertEquals(ComparisonWinner.INCOMPATIBLE, RouteComparisonCalculator.compare(directSnap, relayedSnap).winner)
    assertEquals(ComparisonWinner.INCOMPATIBLE, RouteComparisonCalculator.compare(directSnap, legacySnap).winner)
    val emptyPingSnap = directSnap.copy(id = 4L, bestPingMs = null, avgTop5PingMs = null)
    assertEquals(ComparisonWinner.INSUFFICIENT_DATA, RouteComparisonCalculator.compare(directSnap, emptyPingSnap).winner)
  }

  @Test
  fun `RouteComparisonCalculator identifies faster route for compatible non-legacy snapshots`() {
    val baseline = RouteSnapshot(
      id = 1L,
      tagName = "Irancell",
      preset = RouteTagPreset.IRANCELL,
      createdAtMillis = 1000L,
      bestPopId = "dxb",
      bestPopTitle = "Dubai (UAE)",
      bestPopTitleFa = "دبی",
      bestPopFlag = "🇦🇪",
      bestPingMs = 80,
      avgTop5PingMs = 95,
      reachableCount = 2,
      metrics = listOf(
        RoutePopMetric("dxb", "Dubai", "دبی", "🇦🇪", 80, 4, 0, 94, MeasurementType.DIRECT_POP_RTT),
        RoutePopMetric("fra", "Frankfurt", "فرانکفورت", "🇩🇪", 110, 8, 0, 88, MeasurementType.DIRECT_POP_RTT)
      ),
      measurementType = MeasurementType.DIRECT_POP_RTT,
      isLegacy = false
    )
    val candidate = RouteSnapshot(
      id = 2L,
      tagName = "Wi-Fi Fiber",
      preset = RouteTagPreset.WIFI,
      createdAtMillis = 2000L,
      bestPopId = "dxb",
      bestPopTitle = "Dubai (UAE)",
      bestPopTitleFa = "دبی",
      bestPopFlag = "🇦🇪",
      bestPingMs = 45,
      avgTop5PingMs = 62,
      reachableCount = 2,
      metrics = listOf(
        RoutePopMetric("dxb", "Dubai", "دبی", "🇦🇪", 45, 2, 0, 98, MeasurementType.DIRECT_POP_RTT),
        RoutePopMetric("fra", "Frankfurt", "فرانکفورت", "🇩🇪", 79, 3, 0, 96, MeasurementType.DIRECT_POP_RTT)
      ),
      measurementType = MeasurementType.DIRECT_POP_RTT,
      isLegacy = false
    )

    val summary = RouteComparisonCalculator.compare(baseline, candidate)
    assertEquals(ComparisonWinner.CANDIDATE, summary.winner)
    assertEquals(-35, summary.bestPingDeltaMs)
    assertEquals(-33, summary.top5DeltaMs)
    val dxbDelta = summary.popDeltas.first { it.popId == "dxb" }
    assertEquals(-35, dxbDelta.pingDeltaMs)
  }

  @Test
  fun `SmartServerAdvisor prefers stable POP in matching hour window and respects null metrics`() {
    val now = 1_700_000_000_000L
    val fra = SdrPopWithPing(
      pop = samplePop("fra"),
      pingResult = PingResult(
        popId = "fra", testedIp = "1.1.1.1", testedPort = 27015, avgPingMs = 75,
        jitterMs = 2, packetLossPercent = 0, status = PingStatus.GOOD, stabilityScore = 98,
        lastTestedAt = now,
        measurementType = MeasurementType.DIRECT_POP_RTT,
        measurementSource = MeasurementSource.VALVE_SDR_NATIVE,
        measurementState = MeasurementState.SUCCESS,
        sampleCount = 3,
        confidence = MeasurementConfidence.HIGH,
        isLegacy = false,
        measurementGenerationId = "fra-g3",
        provenance = MeasurementProvenance.VERIFIED_REFRESH_GENERATION
      )
    )
    val dxb = SdrPopWithPing(
      pop = samplePop("dxb"),
      pingResult = PingResult(
        popId = "dxb", testedIp = "2.2.2.2", testedPort = 27015, avgPingMs = 55,
        jitterMs = 25, packetLossPercent = 33, status = PingStatus.GOOD, stabilityScore = 35,
        lastTestedAt = now,
        measurementType = MeasurementType.DIRECT_POP_RTT,
        measurementSource = MeasurementSource.VALVE_SDR_NATIVE,
        measurementState = MeasurementState.SUCCESS,
        sampleCount = 3,
        confidence = MeasurementConfidence.HIGH,
        isLegacy = false,
        measurementGenerationId = "dxb-g3",
        provenance = MeasurementProvenance.VERIFIED_REFRESH_GENERATION
      )
    )

    val history = listOf(
      PingHistoryEntity(
        popId = "fra", timestampMillis = now - 60_000L, pingMs = 74, jitterMs = 2, packetLossPercent = 0,
        measurementType = MeasurementType.DIRECT_POP_RTT.name,
        measurementSource = MeasurementSource.VALVE_SDR_NATIVE.name,
        measurementState = MeasurementState.SUCCESS.name,
        confidence = MeasurementConfidence.HIGH.name,
        isLegacy = false,
        measurementGenerationId = "fra-g2",
        provenance = MeasurementProvenance.VERIFIED_REFRESH_GENERATION.name
      ),
      PingHistoryEntity(
        popId = "fra", timestampMillis = now - 120_000L, pingMs = 76, jitterMs = 3, packetLossPercent = 0,
        measurementType = MeasurementType.DIRECT_POP_RTT.name,
        measurementSource = MeasurementSource.VALVE_SDR_NATIVE.name,
        measurementState = MeasurementState.SUCCESS.name,
        confidence = MeasurementConfidence.HIGH.name,
        isLegacy = false,
        measurementGenerationId = "fra-g1",
        provenance = MeasurementProvenance.VERIFIED_REFRESH_GENERATION.name
      ),
      PingHistoryEntity(
        popId = "dxb", timestampMillis = now - 60_000L, pingMs = 55, jitterMs = 26, packetLossPercent = 33,
        measurementType = MeasurementType.DIRECT_POP_RTT.name,
        measurementSource = MeasurementSource.VALVE_SDR_NATIVE.name,
        measurementState = MeasurementState.SUCCESS.name,
        confidence = MeasurementConfidence.HIGH.name,
        isLegacy = false,
        measurementGenerationId = "dxb-g2",
        provenance = MeasurementProvenance.VERIFIED_REFRESH_GENERATION.name
      ),
      PingHistoryEntity(
        popId = "dxb", timestampMillis = now - 120_000L, pingMs = 60, jitterMs = 24, packetLossPercent = 33,
        measurementType = MeasurementType.DIRECT_POP_RTT.name,
        measurementSource = MeasurementSource.VALVE_SDR_NATIVE.name,
        measurementState = MeasurementState.SUCCESS.name,
        confidence = MeasurementConfidence.HIGH.name,
        isLegacy = false,
        measurementGenerationId = "dxb-g1",
        provenance = MeasurementProvenance.VERIFIED_REFRESH_GENERATION.name
      )
    )

    val outcome = SmartServerAdvisor.recommendOutcome(listOf(dxb, fra), history, nowMillis = now)
    assertTrue(outcome is RecommendationOutcome.Available)
    val rec = (outcome as RecommendationOutcome.Available).recommendation
    assertEquals("fra", rec.pop.pop.id)
    assertTrue(rec.usedHourWindow)
    assertEquals(3, rec.sampleCount)
  }

  @Test
  fun `SmartServerAdvisor enforces legacy exclusion, freshness, minimum samples, and type compatibility`() {
    val now = 1_700_000_000_000L
    val legacyPop = SdrPopWithPing(
      pop = samplePop("fra"),
      pingResult = PingResult(
        popId = "fra", testedIp = "1.1.1.1", testedPort = 27015, avgPingMs = 30,
        jitterMs = 1, packetLossPercent = 0, status = PingStatus.STALE, stabilityScore = 99,
        lastTestedAt = now,
        measurementType = MeasurementType.LEGACY_EXPERIMENTAL_A2S,
        measurementSource = MeasurementSource.LEGACY_A2S_EXPERIMENTAL,
        measurementState = MeasurementState.STALE,
        confidence = MeasurementConfidence.NONE,
        isLegacy = true
      )
    )
    assertTrue(SmartServerAdvisor.recommendOutcome(listOf(legacyPop), emptyList(), nowMillis = now) is RecommendationOutcome.Unavailable)

    val stalePop = legacyPop.copy(
      pingResult = legacyPop.pingResult!!.copy(
        status = PingStatus.OPTIMAL,
        measurementType = MeasurementType.DIRECT_POP_RTT,
        measurementSource = MeasurementSource.VALVE_SDR_NATIVE,
        measurementState = MeasurementState.SUCCESS,
        confidence = MeasurementConfidence.HIGH,
        isLegacy = false,
        lastTestedAt = now - 60L * 60L * 1000L
      )
    )
    assertTrue(SmartServerAdvisor.recommendOutcome(listOf(stalePop), emptyList(), nowMillis = now) is RecommendationOutcome.Unavailable)

    val directPop = SdrPopWithPing(
      pop = samplePop("fra"),
      pingResult = PingResult(
        popId = "fra", testedIp = "1.1.1.1", testedPort = 27015, avgPingMs = 45,
        jitterMs = null, packetLossPercent = null, status = PingStatus.GOOD, stabilityScore = null,
        lastTestedAt = now,
        measurementType = MeasurementType.DIRECT_POP_RTT,
        measurementSource = MeasurementSource.VALVE_SDR_NATIVE,
        measurementState = MeasurementState.SUCCESS,
        confidence = MeasurementConfidence.HIGH,
        isLegacy = false
      )
    )
    val relayedPop = SdrPopWithPing(
      pop = samplePop("iad"),
      pingResult = PingResult(
        popId = "iad", testedIp = "2.2.2.2", testedPort = 27015, avgPingMs = 110,
        jitterMs = null, packetLossPercent = null, status = PingStatus.FAIR, stabilityScore = null,
        lastTestedAt = now,
        measurementType = MeasurementType.RELAYED_DATACENTER_RTT,
        measurementSource = MeasurementSource.VALVE_SDR_NATIVE,
        measurementState = MeasurementState.SUCCESS,
        viaRelayPopId = "lhr",
        confidence = MeasurementConfidence.HIGH,
        isLegacy = false
      )
    )

    // Incompatible mixed live types
    assertTrue(
      SmartServerAdvisor.recommendOutcome(listOf(directPop, relayedPop), emptyList(), nowMillis = now)
        is RecommendationOutcome.IncompatibleData
    )

    // Insufficient samples (only 1 sample)
    assertTrue(
      SmartServerAdvisor.recommendOutcome(listOf(directPop), emptyList(), nowMillis = now)
        is RecommendationOutcome.InsufficientData
    )

    // Valid relayed recommendation keeps null stability score
    val relayedHistory = listOf(
      PingHistoryEntity(
        popId = "iad", timestampMillis = now - 60_000L, pingMs = 112,
        jitterMs = null, packetLossPercent = null,
        measurementType = MeasurementType.RELAYED_DATACENTER_RTT.name,
        measurementSource = MeasurementSource.VALVE_SDR_NATIVE.name,
        measurementState = MeasurementState.SUCCESS.name,
        viaRelayPopId = "lhr",
        confidence = MeasurementConfidence.MEDIUM.name,
        isLegacy = false,
        measurementGenerationId = "iad-g1",
        provenance = MeasurementProvenance.VERIFIED_REFRESH_GENERATION.name
      )
    )
    val relPopWithProvenance = relayedPop.copy(
      pingResult = relayedPop.pingResult!!.copy(
        measurementGenerationId = "iad-g2",
        provenance = MeasurementProvenance.VERIFIED_REFRESH_GENERATION
      )
    )
    val relOutcome = SmartServerAdvisor.recommendOutcome(listOf(relPopWithProvenance), relayedHistory, nowMillis = now)
    assertTrue(relOutcome is RecommendationOutcome.Available)
    val relRec = (relOutcome as RecommendationOutcome.Available).recommendation
    assertEquals(MeasurementType.RELAYED_DATACENTER_RTT, relRec.measurementType)
    assertEquals("lhr", relRec.viaRelayPopId)
    assertNull(relRec.hourlyStabilityScore)
    assertEquals(com.example.core.model.RecommendationBasis.LIVE_AND_HISTORY, relOutcome.basis)
  }

  @Test
  fun `SmartServerAdvisor distinguishes live-only, live-and-history, historical-only, old history, time-of-day, insufficient, and incompatible history`() {
    val now = 1_700_000_000_000L
    val hourMs = 60L * 60L * 1000L
    val unmeasuredFra = SdrPopWithPing(pop = samplePop("fra"), pingResult = null)
    val freshLiveFra = SdrPopWithPing(
      pop = samplePop("fra"),
      pingResult = PingResult(
        popId = "fra", testedIp = "1.1.1.1", testedPort = 27015, avgPingMs = 52,
        jitterMs = null, packetLossPercent = null, status = PingStatus.GOOD, stabilityScore = null,
        lastTestedAt = now - 60_000L,
        measurementType = MeasurementType.DIRECT_POP_RTT,
        measurementSource = MeasurementSource.VALVE_SDR_NATIVE,
        measurementState = MeasurementState.SUCCESS,
        sampleCount = null,
        confidence = MeasurementConfidence.MEDIUM,
        isLegacy = false,
        provenance = MeasurementProvenance.CACHE_FRESHNESS_VERIFIED
      )
    )

    // 1. Recent live only (minSamples = 1) -> LIVE_MEASUREMENT basis, MEDIUM confidence (not HIGH)
    val liveOnly = SmartServerAdvisor.recommendOutcome(
      allPops = listOf(freshLiveFra),
      history24h = emptyList(),
      nowMillis = now,
      minSamples = 1
    ) as RecommendationOutcome.Available
    assertEquals(com.example.core.model.RecommendationBasis.LIVE_MEASUREMENT, liveOnly.basis)
    assertEquals(0, liveOnly.recommendation.historicalObservationCount)
    assertEquals(60_000L, liveOnly.recommendation.liveAgeMs)
    assertEquals(MeasurementConfidence.MEDIUM, liveOnly.recommendation.confidence)

    // 2. Historical-only (no live reading, 2 verified distinct generations within 24h) -> HISTORICAL_PATTERN, LOW confidence
    val recentHistory = listOf(
      PingHistoryEntity(
        popId = "fra", timestampMillis = now - 2 * hourMs, pingMs = 58, jitterMs = null, packetLossPercent = null,
        measurementType = MeasurementType.DIRECT_POP_RTT.name,
        measurementSource = MeasurementSource.VALVE_SDR_NATIVE.name,
        measurementState = MeasurementState.SUCCESS.name,
        confidence = MeasurementConfidence.MEDIUM.name,
        isLegacy = false,
        measurementGenerationId = "hist-g1",
        provenance = MeasurementProvenance.VERIFIED_REFRESH_GENERATION.name
      ),
      PingHistoryEntity(
        popId = "fra", timestampMillis = now - 1 * hourMs, pingMs = 62, jitterMs = null, packetLossPercent = null,
        measurementType = MeasurementType.DIRECT_POP_RTT.name,
        measurementSource = MeasurementSource.VALVE_SDR_NATIVE.name,
        measurementState = MeasurementState.SUCCESS.name,
        confidence = MeasurementConfidence.MEDIUM.name,
        isLegacy = false,
        measurementGenerationId = "hist-g2",
        provenance = MeasurementProvenance.VERIFIED_REFRESH_GENERATION.name
      )
    )
    val histOnly = SmartServerAdvisor.recommendOutcome(
      allPops = listOf(unmeasuredFra),
      history24h = recentHistory,
      nowMillis = now
    ) as RecommendationOutcome.Available
    assertEquals(com.example.core.model.RecommendationBasis.HISTORICAL_PATTERN, histOnly.basis)
    assertEquals(MeasurementConfidence.LOW, histOnly.recommendation.confidence)
    assertNull(histOnly.recommendation.liveAgeMs)
    assertEquals(2, histOnly.recommendation.historicalObservationCount)
    assertEquals(60, histOnly.recommendation.expectedPingMs)
    assertTrue(histOnly.recommendation.usedHourWindow)

    // 3. Old history beyond historyMaxAgeMs -> Unavailable
    val oldHistory = listOf(
      recentHistory[0].copy(timestampMillis = now - 30 * hourMs),
      recentHistory[1].copy(timestampMillis = now - 28 * hourMs)
    )
    assertTrue(
      SmartServerAdvisor.recommendOutcome(
        allPops = listOf(unmeasuredFra),
        history24h = oldHistory,
        nowMillis = now,
        liveMaxAgeMs = 10 * 60_000L,
        historyMaxAgeMs = 24 * hourMs
      ) is RecommendationOutcome.Unavailable
    )

    // 4. Insufficient history (only 1 verified historical observation, no live) -> InsufficientData
    assertTrue(
      SmartServerAdvisor.recommendOutcome(
        allPops = listOf(unmeasuredFra),
        history24h = listOf(recentHistory.first()),
        nowMillis = now,
        minSamples = 2
      ) is RecommendationOutcome.InsufficientData
    )

    // 5. Incompatible history-only measurement types -> IncompatibleData
    val mixedHistory = listOf(
      recentHistory[0],
      recentHistory[1].copy(measurementType = MeasurementType.RELAYED_DATACENTER_RTT.name, viaRelayPopId = "lhr")
    )
    assertTrue(
      SmartServerAdvisor.recommendOutcome(
        allPops = listOf(unmeasuredFra),
        history24h = mixedHistory,
        nowMillis = now
      ) is RecommendationOutcome.IncompatibleData
    )
  }

  @Test
  fun `SmartServerAdvisor never inflates counts or confidence from duplicate generations, cache reads, or unknown provenance`() {
    val now = 1_700_000_000_000L
    val unmeasuredFra = SdrPopWithPing(pop = samplePop("fra"), pingResult = null)

    // 1. Multiple UNKNOWN provenance rows -> Unavailable (never counted as verified observations)
    val unknownRows = listOf(
      PingHistoryEntity(
        popId = "fra", timestampMillis = now - 60_000L, pingMs = 45, jitterMs = null, packetLossPercent = null,
        measurementType = MeasurementType.DIRECT_POP_RTT.name,
        measurementSource = MeasurementSource.VALVE_SDR_NATIVE.name,
        measurementState = MeasurementState.SUCCESS.name,
        confidence = MeasurementConfidence.MEDIUM.name,
        isLegacy = false,
        measurementGenerationId = null,
        provenance = MeasurementProvenance.UNKNOWN.name
      ),
      PingHistoryEntity(
        popId = "fra", timestampMillis = now - 120_000L, pingMs = 46, jitterMs = null, packetLossPercent = null,
        measurementType = MeasurementType.DIRECT_POP_RTT.name,
        measurementSource = MeasurementSource.VALVE_SDR_NATIVE.name,
        measurementState = MeasurementState.SUCCESS.name,
        confidence = MeasurementConfidence.MEDIUM.name,
        isLegacy = false,
        measurementGenerationId = null,
        provenance = MeasurementProvenance.UNKNOWN.name
      )
    )
    assertTrue(
      SmartServerAdvisor.recommendOutcome(listOf(unmeasuredFra), unknownRows, nowMillis = now)
        is RecommendationOutcome.Unavailable
    )

    // 2. Multiple CACHE_FRESHNESS_VERIFIED rows -> Unavailable
    val cacheRows = unknownRows.map { it.copy(provenance = MeasurementProvenance.CACHE_FRESHNESS_VERIFIED.name) }
    assertTrue(
      SmartServerAdvisor.recommendOutcome(listOf(unmeasuredFra), cacheRows, nowMillis = now)
        is RecommendationOutcome.Unavailable
    )

    // 3. Duplicate rows sharing the SAME measurementGenerationId count as only 1 -> InsufficientData when minSamples = 2
    val dupGenRows = listOf(
      PingHistoryEntity(
        popId = "fra", timestampMillis = now - 60_000L, pingMs = 45, jitterMs = null, packetLossPercent = null,
        measurementType = MeasurementType.DIRECT_POP_RTT.name,
        measurementSource = MeasurementSource.VALVE_SDR_NATIVE.name,
        measurementState = MeasurementState.SUCCESS.name,
        confidence = MeasurementConfidence.MEDIUM.name,
        isLegacy = false,
        measurementGenerationId = "same-gen",
        provenance = MeasurementProvenance.VERIFIED_REFRESH_GENERATION.name
      ),
      PingHistoryEntity(
        popId = "fra", timestampMillis = now - 10_000L, pingMs = 45, jitterMs = null, packetLossPercent = null,
        measurementType = MeasurementType.DIRECT_POP_RTT.name,
        measurementSource = MeasurementSource.VALVE_SDR_NATIVE.name,
        measurementState = MeasurementState.SUCCESS.name,
        confidence = MeasurementConfidence.MEDIUM.name,
        isLegacy = false,
        measurementGenerationId = "same-gen",
        provenance = MeasurementProvenance.VERIFIED_REFRESH_GENERATION.name
      )
    )
    val dupOutcome = SmartServerAdvisor.recommendOutcome(listOf(unmeasuredFra), dupGenRows, nowMillis = now, minSamples = 2)
    assertTrue(dupOutcome is RecommendationOutcome.InsufficientData)
    assertEquals(1, (dupOutcome as RecommendationOutcome.InsufficientData).availableSamples)

    // 4. Scalar live reading sharing the same generation as history does NOT double-count or reach HIGH confidence
    val sameGenLive = SdrPopWithPing(
      pop = samplePop("fra"),
      pingResult = PingResult(
        popId = "fra", testedIp = "1.1.1.1", testedPort = 27015, avgPingMs = 45,
        jitterMs = null, packetLossPercent = null, status = PingStatus.GOOD, stabilityScore = null,
        lastTestedAt = now,
        measurementType = MeasurementType.DIRECT_POP_RTT,
        measurementSource = MeasurementSource.VALVE_SDR_NATIVE,
        measurementState = MeasurementState.SUCCESS,
        sampleCount = null,
        confidence = MeasurementConfidence.MEDIUM,
        isLegacy = false,
        measurementGenerationId = "same-gen",
        provenance = MeasurementProvenance.CACHE_FRESHNESS_VERIFIED
      )
    )
    val sameGenOutcome = SmartServerAdvisor.recommendOutcome(listOf(sameGenLive), listOf(dupGenRows.first()), nowMillis = now, minSamples = 2)
    assertTrue(sameGenOutcome is RecommendationOutcome.InsufficientData)

    // 5. Even with 3 distinct verified scalar generations, scalar Valve getter (sampleCount == null) NEVER earns HIGH confidence.
    val threeScalarGens = listOf("g1", "g2", "g3").mapIndexed { idx, gid ->
      PingHistoryEntity(
        popId = "fra", timestampMillis = now - (idx + 1) * 60_000L, pingMs = 45 + idx,
        jitterMs = null, packetLossPercent = null,
        measurementType = MeasurementType.DIRECT_POP_RTT.name,
        measurementSource = MeasurementSource.VALVE_SDR_NATIVE.name,
        measurementState = MeasurementState.SUCCESS.name,
        confidence = MeasurementConfidence.MEDIUM.name,
        isLegacy = false,
        measurementGenerationId = gid,
        provenance = MeasurementProvenance.VERIFIED_REFRESH_GENERATION.name
      )
    }
    val scalarLiveGen4 = sameGenLive.copy(
      pingResult = sameGenLive.pingResult!!.copy(
        measurementGenerationId = "g4",
        provenance = MeasurementProvenance.VERIFIED_REFRESH_GENERATION
      )
    )
    val scalarRec = (SmartServerAdvisor.recommendOutcome(listOf(scalarLiveGen4), threeScalarGens, nowMillis = now)
      as RecommendationOutcome.Available).recommendation
    assertEquals(4, scalarRec.sampleCount)
    assertEquals(MeasurementConfidence.MEDIUM, scalarRec.confidence)

    // 6. Unknown provenance on live reading keeps confidence conservative (LOW)
    val unknownLive = sameGenLive.copy(
      pingResult = sameGenLive.pingResult.copy(
        measurementGenerationId = null,
        provenance = MeasurementProvenance.UNKNOWN
      )
    )
    val unknownLiveRec = (SmartServerAdvisor.recommendOutcome(listOf(unknownLive), emptyList(), nowMillis = now, minSamples = 1)
      as RecommendationOutcome.Available).recommendation
    assertEquals(MeasurementConfidence.LOW, unknownLiveRec.confidence)
  }

  @Test
  fun `NumberFormatter converts Latin digits to Persian digits when enabled`() {
    assertEquals("42", NumberFormatter.formatInt(42, usePersianDigits = false))
    assertEquals("۴۲", NumberFormatter.formatInt(42, usePersianDigits = true))
    assertEquals("۱۰۸ ms", NumberFormatter.formatText("108 ms", usePersianDigits = true))
  }

  @Test
  fun `WorldAtlasData polygons contain valid detailed geographic coordinates`() {
    assertTrue(WorldAtlasData.LANDMASS_POLYGONS.size >= 25)
    assertTrue(WorldAtlasData.INLAND_SEA_CUTOUTS.size >= 2)
    val totalPoints = WorldAtlasData.LANDMASS_POLYGONS.sumOf { it.size }
    assertTrue(totalPoints >= 300)
    (WorldAtlasData.LANDMASS_POLYGONS + WorldAtlasData.INLAND_SEA_CUTOUTS).forEach { polygon ->
      assertTrue(polygon.size >= 4)
      polygon.forEach { (lat, lon) ->
        assertTrue("Invalid lat $lat", lat in -90.0..90.0)
        assertTrue("Invalid lon $lon", lon in -180.0..180.0)
      }
    }
  }

  @Test
  fun `SdrPop localizedDisplayTitle never duplicates country name`() {
    val stockholm = samplePop("sto2").copy(
      name = "Stockholm - Bromma (Sweden)",
      region = "Sweden",
      nameFa = "استکهلم (بروما)",
      regionFa = "سوئد"
    )
    val frankfurt = samplePop("fra").copy(
      name = "Frankfurt (Germany)",
      region = "Germany",
      nameFa = "فرانکفورت",
      regionFa = "آلمان"
    )
    val london = samplePop("lhr").copy(
      name = "London (United Kingdom)",
      region = "UK",
      nameFa = "لندن",
      regionFa = "بریتانیا"
    )
    val uncatalogued = samplePop("mil").copy(
      name = "Milan (Italy)",
      region = "Global",
      nameFa = "Milan (Italy)",
      regionFa = "جهانی"
    )

    assertEquals("Stockholm - Bromma (Sweden)", stockholm.localizedDisplayTitle(isPersian = false))
    assertEquals("استکهلم (بروما) (سوئد)", stockholm.localizedDisplayTitle(isPersian = true))
    assertEquals("Frankfurt (Germany)", frankfurt.localizedDisplayTitle(isPersian = false))
    assertEquals("فرانکفورت (آلمان)", frankfurt.localizedDisplayTitle(isPersian = true))
    assertEquals("London (United Kingdom)", london.localizedDisplayTitle(isPersian = false))
    assertEquals("Milan (Italy)", uncatalogued.localizedDisplayTitle(isPersian = false))
    assertEquals("Milan (Italy)", uncatalogued.localizedDisplayTitle(isPersian = true))
  }

  @Test
  fun `EqualEarthProjection projects origin symmetry and valid normalized bounds`() {
    val (rx0, ry0) = EqualEarthProjection.projectRaw(0.0, 0.0)
    assertEquals(0.0, rx0, 1e-9)
    assertEquals(0.0, ry0, 1e-9)

    val (nx0, ny0) = EqualEarthProjection.projectNormalized(0.0, 0.0)
    assertEquals(0.5f, nx0, 1e-4f)
    assertEquals(0.5f, ny0, 1e-4f)

    val (nxPos, nyPos) = EqualEarthProjection.projectRaw(32.0, 53.0)
    val (nxNeg, nyNeg) = EqualEarthProjection.projectRaw(-32.0, -53.0)
    assertEquals(nxPos, -nxNeg, 1e-9)
    assertEquals(nyPos, -nyNeg, 1e-9)

    listOf(-90.0 to -180.0, 90.0 to 180.0, 32.0 to 53.0, -33.86 to 151.2).forEach { (lat, lon) ->
      val (nx, ny) = EqualEarthProjection.projectNormalized(lat, lon)
      assertTrue(nx in 0f..1f)
      assertTrue(ny in 0f..1f)
    }
  }

  @Test
  fun `PopCoordinateQuality fixes DFRA DVIE DLHR and hides DSTO`() {
    val brokenDfra = SdrPopWithPing(samplePop("dfra").copy(lat = 0.0, lon = 0.0))
    val brokenDvie = SdrPopWithPing(samplePop("dvie").copy(lat = -10.0, lon = 170.0))
    val brokenDlhr = SdrPopWithPing(samplePop("dlhr").copy(lat = 0.0, lon = 0.0))
    val hiddenDsto = SdrPopWithPing(samplePop("dsto").copy(lat = 59.3, lon = 18.0))

    val sanitized = PopCoordinateQuality.applyToMapPops(
      listOf(brokenDfra, brokenDvie, brokenDlhr, hiddenDsto)
    )

    assertEquals(3, sanitized.size)
    assertFalse(sanitized.any { it.pop.id == "dsto" })

    val dfra = sanitized.first { it.pop.id == "dfra" }.pop
    val dvie = sanitized.first { it.pop.id == "dvie" }.pop
    val dlhr = sanitized.first { it.pop.id == "dlhr" }.pop

    assertEquals(50.1109, dfra.lat, 0.001)
    assertEquals(8.6821, dfra.lon, 0.001)
    assertEquals(48.2082, dvie.lat, 0.001)
    assertEquals(16.3738, dvie.lon, 0.001)
    assertEquals(51.5074, dlhr.lat, 0.001)
    assertEquals(-0.1278, dlhr.lon, 0.001)
  }

  @Test
  fun `MapViewModel clusters nearby POPs at 1x zoom and separates when zoomed in`() {
    val fra = samplePop("fra").copy(lat = 50.1109, lon = 8.6821)
    val lux = samplePop("lux").copy(lat = 49.6116, lon = 6.1319)
    val nodes = listOf(fra, lux).map { pop ->
      val (nx, ny) = EqualEarthProjection.projectNormalized(pop.lat, pop.lon)
      MapPopNode(SdrPopWithPing(pop), nx, ny)
    }

    val zoomedOutClusters = MapViewModel.clusterNodes(
      nodes = nodes,
      width = 1000f,
      height = 500f,
      zoom = 1.0f,
      pan = Offset.Zero,
      baseClusterRadiusPx = 40f,
      selectedPopId = null
    )
    assertEquals(1, zoomedOutClusters.size)
    assertEquals(2, zoomedOutClusters.first().members.size)

    val zoomedInClusters = MapViewModel.clusterNodes(
      nodes = nodes,
      width = 1000f,
      height = 500f,
      zoom = 2.8f,
      pan = Offset.Zero,
      baseClusterRadiusPx = 40f,
      selectedPopId = null
    )
    assertEquals(2, zoomedInClusters.size)
  }

  @Test
  fun `MapViewModel computes distinct deterministic Bezier control points per POP ID`() {
    val start = Offset(600f, 300f)
    val end = Offset(450f, 220f)
    val ctrlFra = MapViewModel.computeArcControlPoint(start, end, "fra", 600f)
    val ctrlVie = MapViewModel.computeArcControlPoint(start, end, "vie", 600f)
    val ctrlFraRepeat = MapViewModel.computeArcControlPoint(start, end, "fra", 600f)

    assertEquals(ctrlFra, ctrlFraRepeat)
    assertFalse(ctrlFra == ctrlVie)
  }

  @Test
  fun `Default user preferences set Iran 32_000 53_000 as map origin`() {
    val prefs = UserPreferences()
    assertEquals(OriginPreset.IRAN_CENTER, prefs.originPreset)
    assertEquals(32.000, prefs.originLat, 0.0001)
    assertEquals(53.000, prefs.originLon, 0.0001)
  }

  @Test
  fun `MapPerfTracker measures ms precision and zeros projection and glow cost on cache hits`() {
    assertEquals(2.5, MapPerfTracker.nsToMs(2_500_000L), 0.0001)

    MapPerfTracker.recordStaticCacheRebuild(
      projectionPathMs = 4.2,
      staticContinentDrawMs = 3.1,
      glowShadowDrawMs = 5.4
    )

    val cachedSnapshot = MapPerfTracker.recordOverlayFrame(
      particlesAndOverlayMs = 0.8,
      staticBlitMs = 0.12,
      usedStaticCache = true
    )
    assertTrue(cachedSnapshot.staticCacheHit)
    assertEquals(0.0, cachedSnapshot.projectionPathMs, 0.0001)
    assertEquals(0.0, cachedSnapshot.glowShadowDrawMs, 0.0001)
    assertEquals(0.12, cachedSnapshot.staticContinentDrawMs, 0.0001)
    assertEquals(0.8, cachedSnapshot.particlesAndOverlayMs, 0.0001)
    assertEquals(0.92, cachedSnapshot.totalFrameMs, 0.0001)

    val uncachedSnapshot = MapPerfTracker.recordOverlayFrame(
      particlesAndOverlayMs = 1.1,
      staticBlitMs = 0.2,
      usedStaticCache = false
    )
    assertFalse(uncachedSnapshot.staticCacheHit)
    assertEquals(4.2, uncachedSnapshot.projectionPathMs, 0.0001)
    assertEquals(5.4, uncachedSnapshot.glowShadowDrawMs, 0.0001)
    assertEquals(3.1, uncachedSnapshot.staticContinentDrawMs, 0.0001)
  }

  @Test
  fun `DisplayRefreshRateSelector picks highest refresh rate matching native resolution`() {
    val active = DisplayModeCandidate(modeId = 1, physicalWidth = 1440, physicalHeight = 3200, refreshRate = 60f)
    val supported = listOf(
      active,
      DisplayModeCandidate(modeId = 2, physicalWidth = 1440, physicalHeight = 3200, refreshRate = 90f),
      DisplayModeCandidate(modeId = 3, physicalWidth = 1440, physicalHeight = 3200, refreshRate = 120f),
      DisplayModeCandidate(modeId = 4, physicalWidth = 1080, physicalHeight = 2400, refreshRate = 144f)
    )

    val selected = DisplayRefreshRateSelector.selectBestMode(active, supported)
    assertEquals(3, selected?.modeId)
    assertEquals(120f, selected?.refreshRate ?: 0f, 0.01f)
  }

  @Test
  fun `RadarHaptics success waveform defines valid matching timing and amplitude arrays`() {
    val spec = com.example.shared.RadarHaptics.SUCCESS_WAVEFORM
    assertEquals(spec.timingsMs.size, spec.amplitudes.size)
    assertTrue(spec.timingsMs.size >= 4)
    assertTrue(spec.amplitudes.all { it in 0..255 })
    assertTrue(spec.amplitudes.any { it > 0 })
  }
}
