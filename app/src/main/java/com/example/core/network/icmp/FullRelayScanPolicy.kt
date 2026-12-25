package com.example.core.network.icmp

import com.example.core.model.SdrPop
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.concurrent.ConcurrentHashMap

/**
 * In-memory preference store tracking the most recently responsive Relay IP per POP observed by
 * completed Full Relay scans only.
 *
 * Stage 1 constraint: process memory only — never persists to Room, DataStore, files, or preferences.
 */
interface LastResponsiveRelayStore {
  /**
   * Returns the most recently responsive Relay IP for [popId] constrained to [eligibleIps], or
   * `null` if no usable Full-scan observation exists.
   */
  fun preferredIpFor(popId: String, eligibleIps: Set<String>): String?

  /**
   * Records targets with at least one validated Echo Reply from a completed Full Relay scan.
   */
  fun recordCompletedFullScan(targetResults: List<RelayIcmpTargetResult>)
}

/**
 * Default thread-safe process-memory implementation of [LastResponsiveRelayStore].
 */
class InMemoryLastResponsiveRelayStore : LastResponsiveRelayStore {

  private val responsiveByPop = ConcurrentHashMap<String, ConcurrentHashMap<String, Long>>()

  override fun preferredIpFor(popId: String, eligibleIps: Set<String>): String? {
    if (eligibleIps.isEmpty()) return null
    val known = responsiveByPop[popId] ?: return null
    return known.entries
      .asSequence()
      .filter { it.key in eligibleIps }
      .sortedWith(compareByDescending<Map.Entry<String, Long>> { it.value }.thenBy { it.key })
      .firstOrNull()
      ?.key
  }

  override fun recordCompletedFullScan(targetResults: List<RelayIcmpTargetResult>) {
    for (result in targetResults) {
      if (result.validReplies < 1) continue
      val completedAt = result.completedAtEpochMs ?: continue
      val popIds = result.associations.asSequence().map { it.popId }.distinct()
      for (popId in popIds) {
        val popMap = responsiveByPop.getOrPut(popId) { ConcurrentHashMap() }
        popMap.merge(result.relayIp, completedAt) { existing, candidate -> maxOf(existing, candidate) }
      }
    }
  }
}

/**
 * Full Relay Scan policy built on the shared [RelayTargetCatalog] and [RelayIcmpScanEngine].
 *
 * Schedules every distinct globally eligible metadata IPv4 once with:
 * - 3 sequential Echo attempts per IP
 * - 1,000 ms attempt timeout
 * - 250 ms inter-attempt spacing
 * - max 4 concurrent target IPs
 * - 30,000 ms scan-wide monotonic deadline
 */
class FullRelayScanPolicy(
  private val catalog: RelayTargetCatalog,
  private val engine: RelayIcmpScanEngine,
  private val lastResponsiveStore: LastResponsiveRelayStore
) {

  fun scan(pops: List<SdrPop>): Flow<RelayIcmpScanEvent> {
    val snapshot = catalog.build(pops)
    val request = RelayIcmpScanRequest(
      scanId = engine.nextScanId(),
      mode = RelayIcmpScanMode.FULL_RELAY,
      targets = snapshot.eligibleTargets,
      config = DEFAULT_CONFIG,
      rejectedEntries = snapshot.rejectedEntries,
      metadataDistinctIpCountByPop = snapshot.metadataDistinctIpCountByPop,
      totalDistinctMetadataIpCount = snapshot.totalDistinctMetadataIpCount
    )

    return engine.scan(request).map { event ->
      when (event) {
        is RelayIcmpScanEvent.Completed -> {
          val summaries = computePopSummaries(
            targetResults = event.report.targetResults,
            metadataDistinctIpCountByPop = event.report.metadataDistinctIpCountByPop
          )
          if (!event.report.stoppedByUser && !event.report.networkChangedDuringRun) {
            lastResponsiveStore.recordCompletedFullScan(event.report.targetResults)
          }
          RelayIcmpScanEvent.Completed(
            report = event.report.copy(popSummaries = summaries)
          )
        }
        else -> event
      }
    }
  }

  private fun computePopSummaries(
    targetResults: List<RelayIcmpTargetResult>,
    metadataDistinctIpCountByPop: Map<String, Int>
  ): List<RelayIcmpPopSummary> {
    val resultsByPop = LinkedHashMap<String, MutableMap<String, RelayIcmpTargetResult>>()
    metadataDistinctIpCountByPop.keys.sorted().forEach { popId ->
      resultsByPop[popId] = LinkedHashMap()
    }

    for (result in targetResults) {
      val distinctPopIds = result.associations.asSequence().map { it.popId }.distinct()
      for (popId in distinctPopIds) {
        val map = resultsByPop.getOrPut(popId) { LinkedHashMap() }
        // Deduplicate by canonical relayIp per POP so a shared IP contributes at most once.
        map.putIfAbsent(result.relayIp, result)
      }
    }

    return resultsByPop.entries
      .sortedBy { it.key }
      .map { (popId, popMap) ->
        val popResults = popMap.values
        val denominator = metadataDistinctIpCountByPop[popId] ?: popResults.size
        val respondingCount = popResults.count { it.validReplies >= 1 }
        val completedCycleCount = popResults.count { it.isCycleComplete }
        val qualifiedAverages = popResults
          .asSequence()
          .filter { it.isCycleComplete && it.validReplies >= MIN_QUALIFIED_REPLIES && it.avgRttMs != null }
          .map { it.avgRttMs!! }
          .sorted()
          .toList()

        val median = if (qualifiedAverages.isEmpty()) {
          null
        } else {
          val mid = qualifiedAverages.size / 2
          if (qualifiedAverages.size % 2 == 1) {
            qualifiedAverages[mid]
          } else {
            (qualifiedAverages[mid - 1] + qualifiedAverages[mid]) / 2.0
          }
        }

        val replyCoverage = if (denominator == 0) 0.0 else respondingCount.toDouble() / denominator.toDouble()
        val completionCoverage = if (denominator == 0) 0.0 else completedCycleCount.toDouble() / denominator.toDouble()

        RelayIcmpPopSummary(
          popId = popId,
          medianRelayRttMs = median,
          qualifiedIpCount = qualifiedAverages.size,
          respondingIpCount = respondingCount,
          completedIpCycleCount = completedCycleCount,
          metadataDistinctIpCount = denominator,
          replyCoverage = replyCoverage,
          probeCompletionCoverage = completionCoverage
        )
      }
  }

  companion object {
    const val ATTEMPTS_PER_TARGET = 3
    const val ATTEMPT_TIMEOUT_MS = 1_000L
    const val ATTEMPT_SPACING_MS = 250L
    const val MAX_CONCURRENT_TARGETS = 4
    const val SCAN_DEADLINE_MS = 30_000L
    const val MIN_QUALIFIED_REPLIES = 2

    val DEFAULT_CONFIG = RelayIcmpScanConfig(
      attemptsPerTarget = ATTEMPTS_PER_TARGET,
      attemptTimeoutMs = ATTEMPT_TIMEOUT_MS,
      attemptSpacingMs = ATTEMPT_SPACING_MS,
      maxConcurrentTargets = MAX_CONCURRENT_TARGETS,
      scanDeadlineMs = SCAN_DEADLINE_MS
    )
  }
}
