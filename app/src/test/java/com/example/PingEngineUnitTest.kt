package com.example

import com.example.core.model.Continent
import com.example.core.model.PingStatus
import com.example.core.model.SdrPop
import com.example.core.model.SdrRelay
import com.example.core.network.PingEngine
import com.example.core.network.RealUdpProber
import com.example.core.network.ScanEvent
import com.example.core.network.SdrConfigResponseDto
import com.example.core.network.SdrNetworkModule
import com.example.core.network.SdrPopMapper
import com.example.core.network.UdpProber
import com.example.core.util.NumberFormatter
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
  fun `calculateStabilityScore gives 90 plus for 1 to 2ms jitter and drops on loss or high jitter`() {
    val lowJitterLowPing = PingEngine.calculateStabilityScore(avgPingMs = 35, jitterMs = 1, packetLossPercent = 0)
    val lowJitterHighPing = PingEngine.calculateStabilityScore(avgPingMs = 280, jitterMs = 2, packetLossPercent = 0)
    val mildJitter = PingEngine.calculateStabilityScore(avgPingMs = 120, jitterMs = 8, packetLossPercent = 0)
    val highJitter = PingEngine.calculateStabilityScore(avgPingMs = 80, jitterMs = 25, packetLossPercent = 0)
    val withLoss = PingEngine.calculateStabilityScore(avgPingMs = 50, jitterMs = 2, packetLossPercent = 33)

    assertTrue("Expected 90+ for 1ms jitter, got $lowJitterLowPing", lowJitterLowPing >= 95)
    assertTrue("Expected 90+ for 2ms jitter even at 280ms ping, got $lowJitterHighPing", lowJitterHighPing >= 90)
    assertTrue("Expected mild drop for 8ms jitter, got $mildJitter", mildJitter in 80..92)
    assertTrue("Expected significant drop for 25ms jitter, got $highJitter", highJitter <= 55)
    assertTrue("Expected significant drop for 33% packet loss, got $withLoss", withLoss <= 50)
  }
}
