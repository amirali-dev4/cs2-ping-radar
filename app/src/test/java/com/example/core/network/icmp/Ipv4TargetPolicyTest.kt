package com.example.core.network.icmp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Ipv4TargetPolicyTest {

  @Test
  fun `parseNumericIpv4 accepts strict four-octet numeric IPv4 literals`() {
    val parsed = Ipv4TargetPolicy.parseNumericIpv4("1.1.1.1")
    assertNotNull(parsed)
    assertEquals("1.1.1.1", parsed?.hostAddress)

    val loopback = Ipv4TargetPolicy.parseNumericIpv4("127.0.0.1")
    assertNotNull(loopback)
    assertEquals("127.0.0.1", loopback?.hostAddress)

    val zeroEdge = Ipv4TargetPolicy.parseNumericIpv4("0.0.0.0")
    assertNotNull(zeroEdge)
    assertEquals("0.0.0.0", zeroEdge?.hostAddress)

    val broadcast = Ipv4TargetPolicy.parseNumericIpv4("255.255.255.255")
    assertNotNull(broadcast)
    assertEquals("255.255.255.255", broadcast?.hostAddress)
  }

  @Test
  fun `parseNumericIpv4 rejects hostnames, IPv6, leading zeros, whitespace padding ambiguity, and out-of-range octets`() {
    val invalid = listOf(
      "",
      "   ",
      "localhost",
      "example.com",
      "1.1.1",
      "1.1.1.1.1",
      "256.1.1.1",
      "1.256.1.1",
      "-1.1.1.1",
      "01.1.1.1",
      "1.02.3.4",
      "001.001.001.001",
      "1.1.1.1:27015",
      "1.1.1.1/24",
      "::1",
      "::ffff:1.1.1.1",
      "1.1.1.1a",
      " 1.1.1.1 "
    )
    invalid.forEach { candidate ->
      assertNull("Expected reject for '$candidate'", Ipv4TargetPolicy.parseNumericIpv4(candidate))
    }
  }

  @Test
  fun `loopback parses as IPv4 but is rejected by production Relay target policy`() {
    assertNotNull(Ipv4TargetPolicy.parseNumericIpv4("127.0.0.1"))
    assertFalse(Ipv4TargetPolicy.isEligibleRelayTarget("127.0.0.1"))
    assertFalse(Ipv4TargetPolicy.isEligibleRelayTarget("127.255.255.254"))
  }

  @Test
  fun `production Relay target policy rejects all explicit special-purpose non-global ranges`() {
    val disallowed = listOf(
      "0.0.0.0",
      "0.255.255.255",
      "10.0.0.1",
      "10.255.255.255",
      "100.64.0.1",
      "100.127.255.254",
      "127.0.0.1",
      "169.254.0.1",
      "169.254.255.254",
      "172.16.0.1",
      "172.31.255.254",
      "192.0.0.1",
      "192.0.0.170",
      "192.0.0.171",
      "192.0.2.1",
      "192.88.99.1",
      "192.168.0.1",
      "192.168.255.254",
      "198.18.0.1",
      "198.19.255.254",
      "198.51.100.1",
      "203.0.113.1",
      "224.0.0.1",
      "239.255.255.255",
      "240.0.0.1",
      "255.255.255.255"
    )
    disallowed.forEach { ip ->
      assertFalse("Expected Relay policy to reject $ip", Ipv4TargetPolicy.isEligibleRelayTarget(ip))
    }
  }

  @Test
  fun `production Relay target policy respects IANA globally-reachable exceptions and normal unicast ranges`() {
    val allowed = listOf(
      "1.1.1.1",
      "8.8.8.8",
      "100.63.255.255",
      "100.128.0.0",
      "155.133.248.34",
      "172.15.255.255",
      "172.32.0.0",
      "185.25.182.18",
      // IANA globally-reachable exceptions inside 192.0.0.0/24:
      "192.0.0.9",
      "192.0.0.10",
      // IANA globally-reachable special-purpose allocations:
      "192.31.196.1",
      "192.52.193.1",
      "192.175.48.1",
      "198.17.255.255",
      "198.20.0.0",
      "223.255.255.254"
    )
    allowed.forEach { ip ->
      assertTrue("Expected Relay policy to allow $ip", Ipv4TargetPolicy.isEligibleRelayTarget(ip))
    }
  }
}
