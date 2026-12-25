package com.example.core.network.icmp

import com.example.core.model.SdrPop
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.net.Inet4Address
import java.util.TreeMap

/**
 * Quick POP Scan policy built on the shared [RelayTargetCatalog], [RelayIcmpScanEngine], and
 * [LastResponsiveRelayStore].
 *
 * Guarantees:
 * - Selects at most one eligible Relay per POP.
 * - Prefers the most recently responsive Relay from a prior completed Full scan only when it is
 *   still eligible and belongs to that POP's current metadata.
 * - Deterministic fallback: canonical IPv4 first, then lowest relay port.
 * - Deduplicates selected IPs globally while restricting each target's associations strictly to
 *   the POPs that actually selected that IP.
 * - One Echo attempt per unique selected IP, 1,000 ms timeout, 0 ms spacing, max 6 concurrent
 *   target IPs, and 15,000 ms scan-wide monotonic deadline.
 * - Never updates [LastResponsiveRelayStore] and never computes jitter, loss, median, or confidence.
 */
class QuickPopScanPolicy(
  private val catalog: RelayTargetCatalog,
  private val engine: RelayIcmpScanEngine,
  private val lastResponsiveStore: LastResponsiveRelayStore
) {

  private data class PopCandidate(
    val relayIp: String,
    val address: Inet4Address,
    val minPort: Int
  )

  private data class SelectedTarget(
    val popId: String,
    val relayIp: String,
    val address: Inet4Address,
    val relayPort: Int
  )

  fun scan(pops: List<SdrPop>): Flow<RelayIcmpScanEvent> {
    val snapshot = catalog.build(pops)

    val candidatesByPop = TreeMap<String, MutableMap<String, PopCandidate>>()
    for (target in snapshot.eligibleTargets) {
      val portsByPop = target.associations
        .groupBy({ it.popId }, { it.relayPort })
      for ((popId, ports) in portsByPop) {
        val minPort = ports.minOrNull() ?: continue
        val popCandidates = candidatesByPop.getOrPut(popId) { LinkedHashMap() }
        val existing = popCandidates[target.relayIp]
        if (existing == null || minPort < existing.minPort) {
          popCandidates[target.relayIp] = PopCandidate(
            relayIp = target.relayIp,
            address = target.address,
            minPort = minPort
          )
        }
      }
    }

    val selections = ArrayList<SelectedTarget>()
    for ((popId, candidateMap) in candidatesByPop) {
      if (candidateMap.isEmpty()) continue
      val preferredIp = lastResponsiveStore.preferredIpFor(popId, candidateMap.keys)
      val chosen = (preferredIp?.let { candidateMap[it] })
        ?: candidateMap.values
          .sortedWith(compareBy<PopCandidate>({ it.relayIp }, { it.minPort }))
          .first()
      selections += SelectedTarget(
        popId = popId,
        relayIp = chosen.relayIp,
        address = chosen.address,
        relayPort = chosen.minPort
      )
    }

    val groupedByIp = selections.groupBy { it.relayIp }
    val requestTargets = groupedByIp.entries
      .sortedBy { it.key }
      .map { (relayIp, selectedForIp) ->
        val sortedAssociations = selectedForIp
          .map { RelayTargetAssociation(popId = it.popId, relayPort = it.relayPort) }
          .sortedWith(compareBy<RelayTargetAssociation>({ it.popId }, { it.relayPort }))
        RelayProbeTarget(
          relayIp = relayIp,
          address = selectedForIp.first().address,
          associations = sortedAssociations
        )
      }

    val request = RelayIcmpScanRequest(
      scanId = engine.nextScanId(),
      mode = RelayIcmpScanMode.QUICK_POP,
      targets = requestTargets,
      config = DEFAULT_CONFIG,
      rejectedEntries = snapshot.rejectedEntries,
      metadataDistinctIpCountByPop = snapshot.metadataDistinctIpCountByPop,
      totalDistinctMetadataIpCount = snapshot.totalDistinctMetadataIpCount
    )

    val sortedSelections = selections.sortedBy { it.popId }
    return engine.scan(request).map { event ->
      when (event) {
        is RelayIcmpScanEvent.Completed -> {
          val resultsByIp = event.report.targetResults.associateBy { it.relayIp }
          val samples = sortedSelections.map { selection ->
            val targetResult = resultsByIp[selection.relayIp]
            val status = targetResult?.status ?: RelayIcmpTargetStatus.SKIPPED_DEADLINE
            QuickPopSample(
              popId = selection.popId,
              relayIp = selection.relayIp,
              relayPort = selection.relayPort,
              status = status,
              rttMs = if (status == RelayIcmpTargetStatus.RESPONDED) targetResult?.avgRttMs else null,
              measuredAtEpochMs = targetResult?.completedAtEpochMs
            )
          }
          RelayIcmpScanEvent.Completed(
            report = event.report.copy(
              popSummaries = null,
              quickPopSamples = samples
            )
          )
        }
        else -> event
      }
    }
  }

  companion object {
    const val ATTEMPTS_PER_TARGET = 1
    const val ATTEMPT_TIMEOUT_MS = 1_000L
    const val ATTEMPT_SPACING_MS = 0L
    const val MAX_CONCURRENT_TARGETS = 6
    const val SCAN_DEADLINE_MS = 15_000L

    val DEFAULT_CONFIG = RelayIcmpScanConfig(
      attemptsPerTarget = ATTEMPTS_PER_TARGET,
      attemptTimeoutMs = ATTEMPT_TIMEOUT_MS,
      attemptSpacingMs = ATTEMPT_SPACING_MS,
      maxConcurrentTargets = MAX_CONCURRENT_TARGETS,
      scanDeadlineMs = SCAN_DEADLINE_MS
    )
  }
}
