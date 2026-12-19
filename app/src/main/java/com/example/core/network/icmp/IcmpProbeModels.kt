package com.example.core.network.icmp

import androidx.compose.runtime.Immutable

/**
 * Validated fields parsed from an incoming ICMP Echo Reply datagram on a Linux/Android
 * `SOCK_DGRAM/IPPROTO_ICMP` socket. The datagram starts at the ICMP header (byte offset 0)
 * with no IPv4 header prefix.
 *
 * The sender IPv4 address is validated separately by the probe client against `recvfrom`'s
 * sender address.
 */
@Immutable
data class ParsedIcmpEchoReply(
  val type: Int,
  val code: Int,
  val kernelIdentifier: Int,
  val sequence: Int
)

/**
 * Outcome of a single ICMP Echo probe attempt.
 * Deliberately separated from `com.example.core.model.MeasurementState`.
 */
enum class IcmpAttemptStatus {
  RESPONDED,
  TIMEOUT,
  SOCKET_UNAVAILABLE,
  SOCKET_ERROR,
  NETWORK_CHANGED,
  CANCELLED
}

/**
 * Outcome of a single ICMP Echo attempt against a numeric IPv4 target.
 * RTT fields are populated ONLY when [status] is [IcmpAttemptStatus.RESPONDED]
 * from a validated Echo Reply measured with a monotonic clock (`System.nanoTime()`).
 */
@Immutable
data class IcmpAttemptResult(
  val sequence: Int,
  val status: IcmpAttemptStatus,
  val rttNanos: Long? = null,
  val rttMs: Double? = null,
  val senderIp: String? = null,
  val kernelIdentifier: Int? = null,
  val ignoredPackets: Int = 0,
  val failingOperation: String? = null,
  val errno: Int? = null,
  val errnoName: String? = null,
  val errorMessage: String? = null
) {
  val isSuccess: Boolean
    get() = status == IcmpAttemptStatus.RESPONDED && rttNanos != null && rttNanos >= 0L
}

/**
 * Raw diagnostic statistics for a single probed target IPv4 address.
 * Does not fabricate 0 ms values when no valid Echo Reply was received.
 */
@Immutable
data class IcmpTargetSummary(
  val attemptsSent: Int,
  val validReplies: Int,
  val timeoutCount: Int,
  val errorCount: Int,
  val minRttMs: Double?,
  val avgRttMs: Double?,
  val medianRttMs: Double?,
  val maxRttMs: Double?,
  /** Mean absolute diff between adjacent successful request indices only; null if none. */
  val adjacentJitterMs: Double?
) {
  companion object {
    fun fromAttempts(attempts: List<IcmpAttemptResult>): IcmpTargetSummary {
      val validRtts = attempts.mapNotNull { if (it.isSuccess) it.rttMs else null }
      val sorted = validRtts.sorted()
      val median = if (sorted.isEmpty()) {
        null
      } else {
        val mid = sorted.size / 2
        if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2.0
      }

      val adjacentDiffs = ArrayList<Double>()
      for (i in 1 until attempts.size) {
        val prev = attempts[i - 1]
        val curr = attempts[i]
        if (prev.isSuccess && curr.isSuccess && prev.rttMs != null && curr.rttMs != null) {
          adjacentDiffs.add(kotlin.math.abs(curr.rttMs - prev.rttMs))
        }
      }

      val attemptsSent = attempts.count { it.failingOperation != "socket" && it.failingOperation != "bind" }
      val timeoutCount = attempts.count { it.status == IcmpAttemptStatus.TIMEOUT }
      val errorCount = attempts.count {
        it.status == IcmpAttemptStatus.SOCKET_ERROR || it.status == IcmpAttemptStatus.SOCKET_UNAVAILABLE
      }

      return IcmpTargetSummary(
        attemptsSent = attemptsSent,
        validReplies = validRtts.size,
        timeoutCount = timeoutCount,
        errorCount = errorCount,
        minRttMs = sorted.firstOrNull(),
        avgRttMs = if (validRtts.isEmpty()) null else validRtts.average(),
        medianRttMs = median,
        maxRttMs = sorted.lastOrNull(),
        adjacentJitterMs = if (adjacentDiffs.isEmpty()) null else adjacentDiffs.average()
      )
    }
  }
}
