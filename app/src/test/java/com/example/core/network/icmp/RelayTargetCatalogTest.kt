package com.example.core.network.icmp

import com.example.core.model.Continent
import com.example.core.model.SdrPop
import com.example.core.model.SdrRelay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RelayTargetCatalogTest {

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

  @Test
  fun `rejects non-numeric hostnames, IPv6, leading zeros, and non-globally-reachable IPv4 ranges without DNS`() {
    val snapshot = RelayTargetCatalog.build(
      listOf(
        pop(
          id = "mix",
          relays = listOf(
            SdrRelay("relay.valvesoftware.com", 27015), // hostname (must NOT trigger DNS)
            SdrRelay("::1", 27015),                     // IPv6
            SdrRelay("010.0.0.1", 27015),               // leading zero
            SdrRelay("999.1.2.3", 27015),               // invalid octet
            SdrRelay("0.1.2.3", 27015),                 // "this host"
            SdrRelay("10.0.0.5", 27015),                // RFC1918
            SdrRelay("172.16.4.2", 27015),              // RFC1918
            SdrRelay("192.168.1.10", 27015),            // RFC1918
            SdrRelay("100.64.0.1", 27015),              // CGNAT
            SdrRelay("127.0.0.1", 27015),               // loopback
            SdrRelay("169.254.1.1", 27015),             // link-local
            SdrRelay("192.0.2.1", 27015),               // TEST-NET-1
            SdrRelay("198.51.100.1", 27015),            // TEST-NET-2
            SdrRelay("203.0.113.1", 27015),             // TEST-NET-3
            SdrRelay("198.18.0.1", 27015),              // benchmarking
            SdrRelay("224.0.0.1", 27015),               // multicast
            SdrRelay("240.0.0.1", 27015),               // reserved
            SdrRelay("255.255.255.255", 27015),         // broadcast
            SdrRelay("192.0.0.9", 27015),               // IANA globally reachable /32 exception
            SdrRelay("155.133.248.34", 27015)           // eligible Valve Relay
          )
        )
      )
    )

    assertEquals(
      listOf("155.133.248.34", "192.0.0.9"),
      snapshot.eligibleTargets.map { it.relayIp }
    )
    assertEquals(18, snapshot.rejectedEntries.size)
    // Syntactically valid numeric IPv4 entries (16 total) MUST count in denominator;
    // the 4 non-numeric / malformed strings MUST NOT count.
    assertEquals(16, snapshot.metadataDistinctIpCountByPop["mix"])
    assertEquals(16, snapshot.totalDistinctMetadataIpCount)
  }

  @Test
  fun `deduplicates globally by canonical IP while retaining all POP and port associations`() {
    val snapshot = RelayTargetCatalog.build(
      listOf(
        pop(
          id = "fra",
          relays = listOf(
            SdrRelay("155.133.248.34", 27020),
            SdrRelay(" 155.133.248.34 ", 27015),
            SdrRelay("155.133.248.34", 27015) // exact duplicate
          )
        ),
        pop(
          id = "vie",
          relays = listOf(
            SdrRelay("155.133.248.34", 27018),
            SdrRelay("146.66.155.34", 27015)
          )
        )
      )
    )

    assertEquals(2, snapshot.eligibleTargets.size)
    val shared = snapshot.eligibleTargets.first { it.relayIp == "155.133.248.34" }
    assertEquals(
      listOf(
        RelayTargetAssociation(popId = "fra", relayPort = 27015),
        RelayTargetAssociation(popId = "fra", relayPort = 27020),
        RelayTargetAssociation(popId = "vie", relayPort = 27018)
      ),
      shared.associations
    )
    // Repeated IP within "fra" counts only once in "fra"'s metadata denominator.
    assertEquals(1, snapshot.metadataDistinctIpCountByPop["fra"])
    assertEquals(2, snapshot.metadataDistinctIpCountByPop["vie"])
    assertEquals(2, snapshot.totalDistinctMetadataIpCount)
  }

  @Test
  fun `output ordering is deterministic regardless of input POP and Relay order`() {
    val popA = pop(
      id = "fra",
      relays = listOf(
        SdrRelay("155.133.248.34", 27020),
        SdrRelay("146.66.155.34", 27016),
        SdrRelay("10.0.0.1", 27015)
      )
    )
    val popB = pop(
      id = "dxb",
      relays = listOf(
        SdrRelay("185.25.183.1", 27015),
        SdrRelay("155.133.248.34", 27015)
      )
    )

    val first = RelayTargetCatalog.build(listOf(popA, popB))
    val reversed = RelayTargetCatalog.build(
      listOf(
        popB.copy(relays = popB.relays.reversed()),
        popA.copy(relays = popA.relays.reversed())
      )
    )

    assertEquals(first.eligibleTargets.map { it.relayIp }, reversed.eligibleTargets.map { it.relayIp })
    assertEquals(first.eligibleTargets.map { it.associations }, reversed.eligibleTargets.map { it.associations })
    assertEquals(first.rejectedEntries, reversed.rejectedEntries)
    assertEquals(first.metadataDistinctIpCountByPop, reversed.metadataDistinctIpCountByPop)
    assertTrue(first.eligibleTargets.all { it.address.hostAddress == it.relayIp })
  }

  @Test
  fun `metadataDistinctIpCountByPop keeps zero entry for POP with no valid numeric IPs`() {
    val snapshot = RelayTargetCatalog.build(
      listOf(
        pop(id = "empty", relays = listOf(SdrRelay("invalid.host", 27015))),
        pop(id = "privateOnly", relays = listOf(SdrRelay("192.168.1.5", 27015), SdrRelay("192.168.1.5", 27016)))
      )
    )

    assertTrue(snapshot.eligibleTargets.isEmpty())
    assertEquals(0, snapshot.metadataDistinctIpCountByPop["empty"])
    assertEquals(1, snapshot.metadataDistinctIpCountByPop["privateOnly"])
    assertEquals(1, snapshot.totalDistinctMetadataIpCount)
    assertEquals(3, snapshot.rejectedEntries.size)
  }
}
