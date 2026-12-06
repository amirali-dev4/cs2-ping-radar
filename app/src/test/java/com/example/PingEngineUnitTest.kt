package com.example

import com.example.core.model.Continent
import com.example.core.model.PingStatus
import com.example.core.model.SdrPop
import com.example.core.model.SdrRelay
import com.example.core.network.PingEngine
import com.example.core.network.ScanEvent
import com.example.core.network.SdrConfigResponseDto
import com.example.core.network.SdrNetworkModule
import com.example.core.network.SdrPopMapper
import com.example.core.network.UdpProber
import com.example.core.util.NumberFormatter
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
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
  fun `SdrPopMapper parses Steam GetSDRConfig JSON and filters partner-only POPs without relays`() {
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
}
