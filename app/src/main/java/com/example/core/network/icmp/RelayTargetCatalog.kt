package com.example.core.network.icmp

import com.example.core.model.SdrPop
import java.net.Inet4Address
import java.util.TreeMap

/**
 * Deterministic builder for globally deduplicated numeric IPv4 Relay probe targets.
 *
 * Guarantees:
 * - Zero DNS lookups: reuses [Ipv4TargetPolicy.parseNumericIpv4] and [Ipv4TargetPolicy.isEligibleRelayTarget].
 * - Deduplicates globally by canonical IPv4 string, never by IP:port.
 * - Retains every POP and relay-port association in deterministic order.
 * - Counts distinct syntactically valid numeric metadata IPs per POP BEFORE global-reachability filtering.
 */
class RelayTargetCatalog {

  fun build(pops: List<SdrPop>): RelayTargetCatalogSnapshot {
    val numericIpsByPop = TreeMap<String, MutableSet<String>>()
    val allNumericIps = LinkedHashSet<String>()
    val eligibleAddresses = LinkedHashMap<String, Inet4Address>()
    val associationsByIp = LinkedHashMap<String, MutableSet<RelayTargetAssociation>>()
    val rejected = ArrayList<RejectedRelayTarget>()

    val sortedPops = pops.sortedBy { it.id }
    for (pop in sortedPops) {
      val popNumericIps = numericIpsByPop.getOrPut(pop.id) { LinkedHashSet() }
      for (relay in pop.relays) {
        val trimmed = relay.ip.trim()
        val parsed = Ipv4TargetPolicy.parseNumericIpv4(trimmed)
        if (parsed == null) {
          rejected += RejectedRelayTarget(
            popId = pop.id,
            rawIp = relay.ip,
            relayPort = relay.port,
            reason = REASON_INVALID_NUMERIC_IPV4
          )
          continue
        }

        val canonicalIp = parsed.hostAddress ?: continue
        popNumericIps += canonicalIp
        allNumericIps += canonicalIp

        if (!Ipv4TargetPolicy.isEligibleRelayTarget(parsed)) {
          rejected += RejectedRelayTarget(
            popId = pop.id,
            rawIp = canonicalIp,
            relayPort = relay.port,
            reason = REASON_NON_GLOBALLY_REACHABLE
          )
          continue
        }

        eligibleAddresses.putIfAbsent(canonicalIp, parsed)
        val associations = associationsByIp.getOrPut(canonicalIp) { LinkedHashSet() }
        associations += RelayTargetAssociation(popId = pop.id, relayPort = relay.port)
      }
    }

    val eligibleTargets = eligibleAddresses.entries
      .sortedBy { it.key }
      .map { (canonicalIp, address) ->
        val sortedAssociations = associationsByIp[canonicalIp]
          .orEmpty()
          .sortedWith(compareBy<RelayTargetAssociation>({ it.popId }, { it.relayPort }))
        RelayProbeTarget(
          relayIp = canonicalIp,
          address = address,
          associations = sortedAssociations
        )
      }

    val sortedRejected = rejected.sortedWith(
      compareBy<RejectedRelayTarget>({ it.popId }, { it.rawIp }, { it.relayPort }, { it.reason })
    )

    val countsByPop = TreeMap<String, Int>()
    for ((popId, ips) in numericIpsByPop) {
      countsByPop[popId] = ips.size
    }

    return RelayTargetCatalogSnapshot(
      eligibleTargets = eligibleTargets,
      rejectedEntries = sortedRejected,
      metadataDistinctIpCountByPop = countsByPop.toMap(),
      totalDistinctMetadataIpCount = allNumericIps.size
    )
  }

  companion object {
    const val REASON_INVALID_NUMERIC_IPV4 = "INVALID_NUMERIC_IPV4"
    const val REASON_NON_GLOBALLY_REACHABLE = "NON_GLOBALLY_REACHABLE"

    fun build(pops: List<SdrPop>): RelayTargetCatalogSnapshot = RelayTargetCatalog().build(pops)
  }
}
