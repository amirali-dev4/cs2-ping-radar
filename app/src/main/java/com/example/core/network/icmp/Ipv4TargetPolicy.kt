package com.example.core.network.icmp

import java.net.Inet4Address
import java.net.InetAddress

/**
 * Strict numeric IPv4 parser and production Relay destination validator.
 *
 * Guarantees:
 * - Zero DNS lookups: parses strictly from four canonical decimal octets (`0..255`, no leading zeros)
 *   and constructs [Inet4Address] via [InetAddress.getByAddress].
 * - Production Relay destinations must be globally reachable unicast IPv4 addresses according to
 *   the explicit denylist and the IANA IPv4 Special-Purpose Address Registry (using longest-prefix
 *   matching so globally reachable sub-allocations such as `192.0.0.9/32` and `192.0.0.10/32` are
 *   not blindly rejected).
 * - Stage 0 loopback (`127.0.0.1`) deliberately bypasses [isEligibleRelayTarget] and uses
 *   [parseNumericIpv4] directly.
 */
object Ipv4TargetPolicy {

  private data class CidrRule(
    val network: Long,
    val prefixLength: Int,
    val globallyReachable: Boolean
  ) {
    private val mask: Long = if (prefixLength == 0) 0L else (0xFFFFFFFFL shl (32 - prefixLength)) and 0xFFFFFFFFL
    private val maskedNetwork: Long = network and mask

    fun matches(ipv4Unsigned: Long): Boolean = (ipv4Unsigned and mask) == maskedNetwork
  }

  // Ordered strictly from most-specific to least-specific prefix inside overlapping blocks
  // (RFC 6890 / IANA IPv4 Special-Purpose Address Registry).
  private val IANA_SPECIAL_PURPOSE_RULES: List<CidrRule> = listOf(
    // More-specific globally reachable exceptions inside 192.0.0.0/24:
    cidr("192.0.0.9", 32, globallyReachable = true),   // Port Control Protocol Anycast (RFC 7723)
    cidr("192.0.0.10", 32, globallyReachable = true),  // TURN Anycast (RFC 8155)
    // Explicitly non-globally-reachable special-purpose ranges:
    cidr("255.255.255.255", 32, globallyReachable = false), // Limited Broadcast (RFC 919)
    cidr("192.0.0.0", 24, globallyReachable = false),       // IETF Protocol Assignments (RFC 6890)
    cidr("192.0.2.0", 24, globallyReachable = false),       // Documentation TEST-NET-1 (RFC 5737)
    cidr("192.88.99.0", 24, globallyReachable = false),     // 6to4 Relay Anycast deprecated (RFC 7526)
    cidr("198.51.100.0", 24, globallyReachable = false),    // Documentation TEST-NET-2 (RFC 5737)
    cidr("203.0.113.0", 24, globallyReachable = false),     // Documentation TEST-NET-3 (RFC 5737)
    cidr("192.168.0.0", 16, globallyReachable = false),     // Private-Use (RFC 1918)
    cidr("169.254.0.0", 16, globallyReachable = false),     // Link-Local (RFC 3927)
    cidr("198.18.0.0", 15, globallyReachable = false),      // Benchmarking (RFC 2544)
    cidr("172.16.0.0", 12, globallyReachable = false),      // Private-Use (RFC 1918)
    cidr("100.64.0.0", 10, globallyReachable = false),      // Shared/CGNAT (RFC 6598)
    cidr("0.0.0.0", 8, globallyReachable = false),          // "This host on this network" (RFC 1122)
    cidr("10.0.0.0", 8, globallyReachable = false),         // Private-Use (RFC 1918)
    cidr("127.0.0.0", 8, globallyReachable = false),        // Loopback (RFC 1122)
    cidr("224.0.0.0", 4, globallyReachable = false),        // Multicast (RFC 5771)
    cidr("240.0.0.0", 4, globallyReachable = false)         // Reserved for Future Use (RFC 1112)
  ).sortedByDescending { it.prefixLength }

  fun parseNumericIpv4(value: String): Inet4Address? {
    if (value.isEmpty()) return null
    val parts = value.split('.')
    if (parts.size != 4) return null

    val octets = ByteArray(4)
    for (i in 0..3) {
      val part = parts[i]
      if (part.isEmpty() || part.length > 3) return null
      // Disallow leading zeros (e.g. "01", "001") to prevent octal ambiguity.
      if (part.length > 1 && part[0] == '0') return null
      var octet = 0
      for (ch in part) {
        if (ch !in '0'..'9') return null
        octet = octet * 10 + (ch - '0')
      }
      if (octet !in 0..255) return null
      octets[i] = octet.toByte()
    }

    return InetAddress.getByAddress(octets) as Inet4Address
  }

  fun isEligibleRelayTarget(value: String): Boolean {
    val address = parseNumericIpv4(value) ?: return false
    return isEligibleRelayTarget(address)
  }

  fun isEligibleRelayTarget(address: Inet4Address): Boolean {
    val unsigned = ipv4ToUnsignedLong(address.address)
    val matchingRule = IANA_SPECIAL_PURPOSE_RULES.firstOrNull { it.matches(unsigned) }
    return matchingRule?.globallyReachable ?: true
  }

  private fun cidr(ip: String, prefixLength: Int, globallyReachable: Boolean): CidrRule {
    val bytes = ip.split('.').map { it.toInt().toByte() }.toByteArray()
    return CidrRule(
      network = ipv4ToUnsignedLong(bytes),
      prefixLength = prefixLength,
      globallyReachable = globallyReachable
    )
  }

  private fun ipv4ToUnsignedLong(bytes: ByteArray): Long {
    require(bytes.size == 4) { "Expected 4-byte IPv4 address" }
    return ((bytes[0].toLong() and 0xFFL) shl 24) or
      ((bytes[1].toLong() and 0xFFL) shl 16) or
      ((bytes[2].toLong() and 0xFFL) shl 8) or
      (bytes[3].toLong() and 0xFFL)
  }
}
