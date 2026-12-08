package com.example

import androidx.compose.ui.geometry.Offset
import com.example.core.data.local.PingHistoryEntity
import com.example.core.model.ComparisonWinner
import com.example.core.model.Continent
import com.example.core.model.OriginPreset
import com.example.core.model.PingResult
import com.example.core.model.PingStatus
import com.example.core.model.RoutePopMetric
import com.example.core.model.RouteSnapshot
import com.example.core.model.RouteTagPreset
import com.example.core.model.SdrPop
import com.example.core.model.SdrPopWithPing
import com.example.core.model.SdrRelay
import com.example.core.model.UserPreferences
import com.example.core.network.PingEngine
import com.example.core.network.RealUdpProber
import com.example.core.network.RouteComparisonCalculator
import com.example.core.network.ScanEvent
import com.example.core.network.SdrConfigResponseDto
import com.example.core.network.SdrNetworkModule
import com.example.core.network.SdrPopMapper
import com.example.core.network.SmartServerAdvisor
import com.example.core.network.UdpProber
import com.example.core.util.NumberFormatter
import com.example.features.map.EqualEarthProjection
import com.example.features.map.MapPerfTracker
import com.example.features.map.MapPopNode
import com.example.features.map.MapViewModel
import com.example.features.map.PopCoordinateQuality
import com.example.features.map.WorldAtlasData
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

  @Test
  fun `RealUdpProber sends valid Source Engine A2S_INFO payload`() {
    val expected = byteArrayOf(
      0xFF.toByte(),
      0xFF.toByte(),
      0xFF.toByte(),
      0xFF.toByte(),
      0x54.toByte()
    ) + "Source Engine Query\u0000".toByteArray(Charsets.US_ASCII)

    assertArrayEquals(expected, RealUdpProber.A2S_INFO_PAYLOAD)
    assertEquals(25, RealUdpProber.A2S_INFO_PAYLOAD.size)
  }

  @Test
  fun `probePop averages 3 UDP samples and calculates jitter`() = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    val responses = ArrayDeque(listOf(30, 42, 36))
    val fakeProber = object : UdpProber {
      override suspend fun probeUdpOnce(ip: String, port: Int, timeoutMs: Int): Int? =
        responses.removeFirstOrNull()
    }

    val engine = PingEngine(
      prober = fakeProber,
      ioDispatcher = dispatcher,
      samplesPerPop = 3
    )

    val result = engine.probePop(samplePop(), nowMillis = 1000L)
    assertEquals("155.133.248.34", result.testedIp)
    assertEquals(27015, result.testedPort)
    assertEquals(36, result.avgPingMs)
    assertEquals(9, result.jitterMs)
    assertEquals(0, result.packetLossPercent)
    assertEquals(PingStatus.OPTIMAL, result.status)
    assertTrue(result.stabilityScore in 70..100)
  }

  @Test
  fun `probePop falls back to backup relay when primary relay times out`() = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    val popWithBackup = samplePop().copy(
      relays = listOf(
        SdrRelay("155.133.248.34", 27015),
        SdrRelay("155.133.248.35", 27020)
      )
    )
    val fakeProber = object : UdpProber {
      override suspend fun probeUdpOnce(ip: String, port: Int, timeoutMs: Int): Int? =
        if (ip == "155.133.248.35") 45 else null
    }

    val engine = PingEngine(prober = fakeProber, ioDispatcher = dispatcher)
    val result = engine.probePop(popWithBackup, nowMillis = 1000L)

    assertEquals("155.133.248.35", result.testedIp)
    assertEquals(27020, result.testedPort)
    assertEquals(45, result.avgPingMs)
    assertEquals(0, result.packetLossPercent)
    assertEquals(PingStatus.GOOD, result.status)
  }

  @Test
  fun `probePop handles partial packet loss`() = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    val responses = ArrayDeque(listOf(100, null, 140))
    val fakeProber = object : UdpProber {
      override suspend fun probeUdpOnce(ip: String, port: Int, timeoutMs: Int): Int? =
        responses.removeFirstOrNull()
    }

    val engine = PingEngine(prober = fakeProber, ioDispatcher = dispatcher)
    val result = engine.probePop(samplePop())

    assertEquals(120, result.avgPingMs)
    assertEquals(33, result.packetLossPercent)
    assertEquals(PingStatus.FAIR, result.status)
  }

  @Test
  fun `probePop returns OFFLINE when all 3 UDP samples time out`() = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    val fakeProber = object : UdpProber {
      override suspend fun probeUdpOnce(ip: String, port: Int, timeoutMs: Int): Int? = null
    }

    val engine = PingEngine(prober = fakeProber, ioDispatcher = dispatcher)
    val result = engine.probePop(samplePop())

    assertNull(result.avgPingMs)
    assertEquals(100, result.packetLossPercent)
    assertEquals(PingStatus.OFFLINE, result.status)
    assertEquals(0, result.stabilityScore)
  }

  @Test
  fun `scanAll emits completed events for every SDR POP`() = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    val fakeProber = object : UdpProber {
      override suspend fun probeUdpOnce(ip: String, port: Int, timeoutMs: Int): Int = 52
    }

    val engine = PingEngine(prober = fakeProber, ioDispatcher = dispatcher)
    val pops = listOf(samplePop("dxb"), samplePop("fra"), samplePop("iad"))
    val events = engine.scanAll(pops).toList()

    val completedEvents = events.filterIsInstance<ScanEvent.PopCompleted>()
    assertEquals(3, completedEvents.size)
    assertEquals(setOf("dxb", "fra", "iad"), completedEvents.map { it.pop.id }.toSet())
    assertEquals(3, completedEvents.maxOf { it.completedCount })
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
  fun `calculateStabilityScore gives 100 for 0ms jitter, 70-80 for 13ms jitter and only drops below 50 on loss or extreme jitter`() {
    val zeroJitter = PingEngine.calculateStabilityScore(avgPingMs = 90, jitterMs = 0, packetLossPercent = 0)
    val lowJitterLowPing = PingEngine.calculateStabilityScore(avgPingMs = 35, jitterMs = 1, packetLossPercent = 0)
    val lowJitterHighPing = PingEngine.calculateStabilityScore(avgPingMs = 280, jitterMs = 2, packetLossPercent = 0)
    val mildJitter = PingEngine.calculateStabilityScore(avgPingMs = 120, jitterMs = 8, packetLossPercent = 0)
    val moderate13ms = PingEngine.calculateStabilityScore(avgPingMs = 89, jitterMs = 13, packetLossPercent = 0)
    val high25ms = PingEngine.calculateStabilityScore(avgPingMs = 80, jitterMs = 25, packetLossPercent = 0)
    val extreme35ms = PingEngine.calculateStabilityScore(avgPingMs = 80, jitterMs = 35, packetLossPercent = 0)
    val withLoss = PingEngine.calculateStabilityScore(avgPingMs = 50, jitterMs = 2, packetLossPercent = 33)

    assertEquals(100, zeroJitter)
    assertTrue("Expected 95+ for 1ms jitter, got $lowJitterLowPing", lowJitterLowPing >= 95)
    assertTrue("Expected 90+ for 2ms jitter even at 280ms ping, got $lowJitterHighPing", lowJitterHighPing >= 90)
    assertTrue("Expected mild drop for 8ms jitter, got $mildJitter", mildJitter in 82..94)
    assertTrue("Expected 70-80 for 13ms jitter, got $moderate13ms", moderate13ms in 70..80)
    assertTrue("Expected >= 50 for 25ms jitter, got $high25ms", high25ms in 50..68)
    assertTrue("Expected < 50 for 35ms extreme jitter, got $extreme35ms", extreme35ms < 50)
    assertTrue("Expected <= 50 for 33% packet loss, got $withLoss", withLoss <= 50)
  }

  @Test
  fun `EqualEarthProjection projects origin symmetry and valid normalized bounds`() {
    val (rx0, ry0) = EqualEarthProjection.projectRaw(0.0, 0.0)
    assertEquals(0.0, rx0, 1e-9)
    assertEquals(0.0, ry0, 1e-9)

    val (nx0, ny0) = EqualEarthProjection.projectNormalized(0.0, 0.0)
    assertEquals(0.5f, nx0, 1e-4f)
    assertEquals(0.5f, ny0, 1e-4f)

    // Antisymmetry check
    val (nxPos, nyPos) = EqualEarthProjection.projectRaw(32.0, 53.0)
    val (nxNeg, nyNeg) = EqualEarthProjection.projectRaw(-32.0, -53.0)
    assertEquals(nxPos, -nxNeg, 1e-9)
    assertEquals(nyPos, -nyNeg, 1e-9)

    // Extreme poles and antimeridian stay inside [0, 1]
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
  fun `runLiveStressTest detects latency spikes, packet loss, and P95 latency`() = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    val responses = ArrayDeque(listOf(40, 42, 110, null, 41))
    val fakeProber = object : UdpProber {
      override suspend fun probeUdpOnce(ip: String, port: Int, timeoutMs: Int): Int? =
        responses.removeFirstOrNull()
    }
    val engine = PingEngine(prober = fakeProber, ioDispatcher = dispatcher)
    val states = engine.runLiveStressTest(samplePop(), durationSeconds = 5, intervalMs = 10L).toList()

    val finalState = states.last()
    assertTrue(finalState.isCompleted)
    assertFalse(finalState.isRunning)
    assertEquals(5, finalState.samples.size)
    assertEquals(40, finalState.minPingMs)
    assertEquals(110, finalState.maxPingMs)
    assertEquals(110, finalState.p95PingMs)
    assertEquals(20, finalState.packetLossPercent)
    assertEquals(2, finalState.spikeCount)
  }

  @Test
  fun `RouteComparisonCalculator identifies faster route and computes per-POP deltas`() {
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
        RoutePopMetric("dxb", "Dubai", "دبی", "🇦🇪", 80, 4, 0, 94),
        RoutePopMetric("fra", "Frankfurt", "فرانکفورت", "🇩🇪", 110, 8, 0, 88)
      )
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
        RoutePopMetric("dxb", "Dubai", "دبی", "🇦🇪", 45, 2, 0, 98),
        RoutePopMetric("fra", "Frankfurt", "فرانکفورت", "🇩🇪", 79, 3, 0, 96)
      )
    )

    val summary = RouteComparisonCalculator.compare(baseline, candidate)
    assertEquals(ComparisonWinner.CANDIDATE, summary.winner)
    assertEquals(-35, summary.bestPingDeltaMs)
    assertEquals(-33, summary.top5DeltaMs)
    val dxbDelta = summary.popDeltas.first { it.popId == "dxb" }
    assertEquals(-35, dxbDelta.pingDeltaMs)
  }

  @Test
  fun `SmartServerAdvisor prefers stable POP in matching hour window over unstable POP`() {
    val now = 1_700_000_000_000L
    val fra = SdrPopWithPing(
      pop = samplePop("fra"),
      pingResult = PingResult("fra", "1.1.1.1", 27015, 75, 2, 0, PingStatus.GOOD, 98, now)
    )
    val dxb = SdrPopWithPing(
      pop = samplePop("dxb"),
      pingResult = PingResult("dxb", "2.2.2.2", 27015, 55, 25, 33, PingStatus.GOOD, 35, now)
    )

    val history = listOf(
      PingHistoryEntity(popId = "fra", timestampMillis = now - 60_000L, pingMs = 74, jitterMs = 2, packetLossPercent = 0),
      PingHistoryEntity(popId = "fra", timestampMillis = now - 120_000L, pingMs = 76, jitterMs = 3, packetLossPercent = 0),
      PingHistoryEntity(popId = "dxb", timestampMillis = now - 60_000L, pingMs = 55, jitterMs = 26, packetLossPercent = 33),
      PingHistoryEntity(popId = "dxb", timestampMillis = now - 120_000L, pingMs = 60, jitterMs = 24, packetLossPercent = 33)
    )

    val rec = SmartServerAdvisor.recommend(listOf(dxb, fra), history, nowMillis = now)
    assertNotNull(rec)
    assertEquals("fra", rec!!.pop.pop.id)
    assertTrue(rec.usedHourWindow)
    assertEquals(2, rec.sampleCount)
  }

  @Test
  fun `SmartServerAdvisor prefers fast live POP over slower unstable POP despite older history noise`() {
    val now = 1_700_000_000_000L
    val fra = SdrPopWithPing(
      pop = samplePop("fra"),
      pingResult = PingResult("fra", "1.1.1.1", 27015, 86, 3, 0, PingStatus.FAIR, 96, now)
    )
    val mad = SdrPopWithPing(
      pop = samplePop("mad"),
      pingResult = PingResult("mad", "2.2.2.2", 27015, 129, 22, 33, PingStatus.HIGH, 18, now)
    )

    val history = listOf(
      PingHistoryEntity(popId = "fra", timestampMillis = now - 120_000L, pingMs = 118, jitterMs = 59, packetLossPercent = 67),
      PingHistoryEntity(popId = "fra", timestampMillis = now - 30_000L, pingMs = 86, jitterMs = 3, packetLossPercent = 0),
      PingHistoryEntity(popId = "mad", timestampMillis = now - 120_000L, pingMs = 130, jitterMs = 20, packetLossPercent = 33),
      PingHistoryEntity(popId = "mad", timestampMillis = now - 60_000L, pingMs = 128, jitterMs = 22, packetLossPercent = 33),
      PingHistoryEntity(popId = "mad", timestampMillis = now - 30_000L, pingMs = 129, jitterMs = 22, packetLossPercent = 33)
    )

    val rec = SmartServerAdvisor.recommend(listOf(mad, fra), history, nowMillis = now)
    assertNotNull(rec)
    assertEquals("fra", rec!!.pop.pop.id)
    assertTrue(rec.expectedPingMs < 105)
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
