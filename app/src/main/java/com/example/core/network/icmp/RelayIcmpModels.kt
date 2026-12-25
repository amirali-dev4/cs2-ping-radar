package com.example.core.network.icmp

import androidx.compose.runtime.Immutable
import java.net.Inet4Address

/**
 * Metadata association linking a canonical Relay IPv4 probe target back to a Valve POP and port.
 * Relay port is metadata only — ICMP Echo has no TCP/UDP port.
 */
@Immutable
data class RelayTargetAssociation(
  val popId: String,
  val relayPort: Int
)

/**
 * Deduplicated, globally reachable numeric IPv4 probe target built by [RelayTargetCatalog].
 */
@Immutable
data class RelayProbeTarget(
  val relayIp: String,
  val address: Inet4Address,
  val associations: List<RelayTargetAssociation>
)

/**
 * Metadata entry rejected by [RelayTargetCatalog] before any socket creation.
 */
@Immutable
data class RejectedRelayTarget(
  val popId: String,
  val rawIp: String,
  val relayPort: Int,
  val reason: String
)

/**
 * Deterministic catalog output generated from `List<SdrPop>` without DNS lookups.
 */
@Immutable
data class RelayTargetCatalogSnapshot(
  val eligibleTargets: List<RelayProbeTarget>,
  val rejectedEntries: List<RejectedRelayTarget>,
  /**
   * Count of distinct syntactically valid numeric IPv4 addresses per POP BEFORE global-address
   * filtering. Used as the coverage denominator for Full Relay POP summaries.
   */
  val metadataDistinctIpCountByPop: Map<String, Int>,
  /**
   * Total count of distinct syntactically valid numeric IPv4 addresses across the entire catalog.
   */
  val totalDistinctMetadataIpCount: Int
)

enum class RelayIcmpScanMode {
  QUICK_POP,
  FULL_RELAY
}

/**
 * Distinct Stage 1 per-target statuses.
 * Deliberately separated from production `com.example.core.model.MeasurementState`.
 */
enum class RelayIcmpTargetStatus {
  RESPONDED,
  NO_ECHO_REPLY,
  INVALID_TARGET,
  NETWORK_UNAVAILABLE,
  SOCKET_UNAVAILABLE,
  SOCKET_ERROR,
  NETWORK_CHANGED,
  DEADLINE_EXCEEDED,
  SKIPPED_DEADLINE,
  CANCELLED
}

/**
 * Per-IP target outcome produced by the shared [RelayIcmpScanEngine].
 */
@Immutable
data class RelayIcmpTargetResult(
  val relayIp: String,
  val associations: List<RelayTargetAssociation>,
  val status: RelayIcmpTargetStatus,
  val attempts: List<IcmpAttemptResult>,
  val attemptsSent: Int,
  val attemptsCompleted: Int,
  val validReplies: Int,
  val timeoutCount: Int,
  val errorCount: Int,
  val minRttMs: Double?,
  val avgRttMs: Double?,
  val maxRttMs: Double?,
  /** Mean absolute diff between adjacent successful attempt indices only; null if none. */
  val adjacentJitterMs: Double?,
  val startedAtEpochMs: Long?,
  val completedAtEpochMs: Long?,
  val isCycleComplete: Boolean = false
) {
  companion object {
    fun fromAttempts(
      relayIp: String,
      associations: List<RelayTargetAssociation>,
      status: RelayIcmpTargetStatus,
      attempts: List<IcmpAttemptResult>,
      startedAtEpochMs: Long?,
      completedAtEpochMs: Long?,
      isCycleComplete: Boolean = false
    ): RelayIcmpTargetResult {
      val summary = IcmpTargetSummary.fromAttempts(attempts)
      return RelayIcmpTargetResult(
        relayIp = relayIp,
        associations = associations,
        status = status,
        attempts = attempts,
        attemptsSent = summary.attemptsSent,
        attemptsCompleted = attempts.size,
        validReplies = summary.validReplies,
        timeoutCount = summary.timeoutCount,
        errorCount = summary.errorCount,
        minRttMs = summary.minRttMs,
        avgRttMs = summary.avgRttMs,
        maxRttMs = summary.maxRttMs,
        adjacentJitterMs = summary.adjacentJitterMs,
        startedAtEpochMs = startedAtEpochMs,
        completedAtEpochMs = completedAtEpochMs,
        isCycleComplete = isCycleComplete
      )
    }
  }
}

/**
 * Full Relay Scan POP aggregation summary.
 * Only IPs with a completed 3-attempt cycle and at least 2 valid Echo Replies qualify for the median.
 */
@Immutable
data class RelayIcmpPopSummary(
  val popId: String,
  val medianRelayRttMs: Double?,
  val qualifiedIpCount: Int,
  val respondingIpCount: Int,
  val completedIpCycleCount: Int,
  val metadataDistinctIpCount: Int,
  val replyCoverage: Double,
  val probeCompletionCoverage: Double
)

/**
 * Indicative single-sample Quick POP Scan outcome.
 * Deliberately excludes jitter, packet loss, median, confidence, and stability fields.
 */
@Immutable
data class QuickPopSample(
  val popId: String,
  val relayIp: String,
  val relayPort: Int,
  val status: RelayIcmpTargetStatus,
  val rttMs: Double?,
  val measuredAtEpochMs: Long?
)

/**
 * Scan scheduling configuration passed into [RelayIcmpScanEngine].
 */
@Immutable
data class RelayIcmpScanConfig(
  val attemptsPerTarget: Int,
  val attemptTimeoutMs: Long,
  val attemptSpacingMs: Long,
  val maxConcurrentTargets: Int,
  val scanDeadlineMs: Long
) {
  init {
    require(attemptsPerTarget >= 1) { "attemptsPerTarget must be >= 1" }
    require(attemptTimeoutMs >= 1L) { "attemptTimeoutMs must be >= 1" }
    require(attemptSpacingMs >= 0L) { "attemptSpacingMs must be >= 0" }
    require(maxConcurrentTargets >= 1) { "maxConcurrentTargets must be >= 1" }
    require(scanDeadlineMs >= 1L) { "scanDeadlineMs must be >= 1" }
  }
}

/**
 * Complete scan request for one execution of [RelayIcmpScanEngine].
 */
@Immutable
data class RelayIcmpScanRequest(
  val scanId: String,
  val mode: RelayIcmpScanMode,
  val targets: List<RelayProbeTarget>,
  val config: RelayIcmpScanConfig,
  val rejectedEntries: List<RejectedRelayTarget>,
  val metadataDistinctIpCountByPop: Map<String, Int>,
  val totalDistinctMetadataIpCount: Int
)

/**
 * Completed scan report emitted by [RelayIcmpScanEngine] and enriched by the active scan policy.
 */
@Immutable
data class RelayIcmpScanReport(
  val scanId: String,
  val mode: RelayIcmpScanMode,
  val startedAtEpochMs: Long,
  val completedAtEpochMs: Long,
  val networkSnapshot: IcmpNetworkSnapshot,
  val targetResults: List<RelayIcmpTargetResult>,
  val rejectedEntries: List<RejectedRelayTarget>,
  val metadataDistinctIpCountByPop: Map<String, Int>,
  val totalDistinctMetadataIpCount: Int,
  val deadlineExceeded: Boolean,
  val networkChangedDuringRun: Boolean,
  val stoppedByUser: Boolean,
  val popSummaries: List<RelayIcmpPopSummary>? = null,
  val quickPopSamples: List<QuickPopSample>? = null
)

/**
 * Shared immutable event vocabulary emitted by both Quick POP and Full Relay scans.
 */
sealed interface RelayIcmpScanEvent {
  @Immutable
  data class Started(
    val scanId: String,
    val mode: RelayIcmpScanMode,
    val startedAtEpochMs: Long,
    val networkSnapshot: IcmpNetworkSnapshot,
    val totalTargetCount: Int
  ) : RelayIcmpScanEvent

  @Immutable
  data class TargetUpdated(
    val scanId: String,
    val mode: RelayIcmpScanMode,
    val targetResult: RelayIcmpTargetResult,
    val completedTargetCount: Int,
    val totalTargetCount: Int
  ) : RelayIcmpScanEvent

  @Immutable
  data class Completed(
    val report: RelayIcmpScanReport
  ) : RelayIcmpScanEvent
}
