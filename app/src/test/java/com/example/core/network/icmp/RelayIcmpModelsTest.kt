package com.example.core.network.icmp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RelayIcmpModelsTest {

  private val association = RelayTargetAssociation(popId = "fra", relayPort = 27015)

  @Test
  fun `target result returns null RTT statistics when no valid Echo Reply exists`() {
    val attempts = listOf(
      IcmpAttemptResult(sequence = 1, status = IcmpAttemptStatus.TIMEOUT, requestSent = true),
      IcmpAttemptResult(sequence = 2, status = IcmpAttemptStatus.TIMEOUT, requestSent = true),
      IcmpAttemptResult(sequence = 3, status = IcmpAttemptStatus.TIMEOUT, requestSent = true)
    )

    val result = RelayIcmpTargetResult.fromAttempts(
      relayIp = "155.133.248.34",
      associations = listOf(association),
      status = RelayIcmpTargetStatus.NO_ECHO_REPLY,
      attempts = attempts,
      startedAtEpochMs = 1_000L,
      completedAtEpochMs = 4_500L
    )

    assertEquals(3, result.attemptsSent)
    assertEquals(3, result.attemptsCompleted)
    assertEquals(0, result.validReplies)
    assertEquals(3, result.timeoutCount)
    assertEquals(0, result.errorCount)
    assertNull(result.minRttMs)
    assertNull(result.avgRttMs)
    assertNull(result.maxRttMs)
    assertNull(result.adjacentJitterMs)
    assertEquals(1_000L, result.startedAtEpochMs)
    assertEquals(4_500L, result.completedAtEpochMs)
  }

  @Test
  fun `attemptsSent counts only requestSent while attemptsCompleted counts returned outcomes`() {
    val attempts = listOf(
      IcmpAttemptResult(
        sequence = 1,
        status = IcmpAttemptStatus.SOCKET_ERROR,
        failingOperation = "sendto",
        errno = 101,
        errnoName = "ENETUNREACH",
        requestSent = false
      ),
      IcmpAttemptResult(
        sequence = 2,
        status = IcmpAttemptStatus.SOCKET_ERROR,
        failingOperation = "sendto",
        errorMessage = "Short ICMP send",
        requestSent = false
      ),
      IcmpAttemptResult(
        sequence = 3,
        status = IcmpAttemptStatus.RESPONDED,
        rttNanos = 42_000_000L,
        rttMs = 42.0,
        senderIp = "155.133.248.34",
        requestSent = true
      )
    )

    val result = RelayIcmpTargetResult.fromAttempts(
      relayIp = "155.133.248.34",
      associations = listOf(association),
      status = RelayIcmpTargetStatus.RESPONDED,
      attempts = attempts,
      startedAtEpochMs = 100L,
      completedAtEpochMs = 500L
    )

    assertEquals(1, result.attemptsSent)
    assertEquals(3, result.attemptsCompleted)
    assertEquals(1, result.validReplies)
    assertEquals(0, result.timeoutCount)
    assertEquals(2, result.errorCount)
    assertEquals(42.0, result.minRttMs!!, 0.001)
    assertEquals(42.0, result.avgRttMs!!, 0.001)
    assertEquals(42.0, result.maxRttMs!!, 0.001)
    assertNull(result.adjacentJitterMs)
  }

  @Test
  fun `adjacentJitterMs uses only adjacent successful request indices and never bridges a timeout`() {
    val bridgedAttempts = listOf(
      IcmpAttemptResult(sequence = 1, status = IcmpAttemptStatus.RESPONDED, rttNanos = 20_000_000L, rttMs = 20.0, requestSent = true),
      IcmpAttemptResult(sequence = 2, status = IcmpAttemptStatus.TIMEOUT, requestSent = true),
      IcmpAttemptResult(sequence = 3, status = IcmpAttemptStatus.RESPONDED, rttNanos = 80_000_000L, rttMs = 80.0, requestSent = true)
    )
    val bridgedResult = RelayIcmpTargetResult.fromAttempts(
      relayIp = "155.133.248.34",
      associations = listOf(association),
      status = RelayIcmpTargetStatus.RESPONDED,
      attempts = bridgedAttempts,
      startedAtEpochMs = 0L,
      completedAtEpochMs = 1_000L
    )
    assertNull(bridgedResult.adjacentJitterMs)
    assertEquals(50.0, bridgedResult.avgRttMs!!, 0.001)

    val adjacentAttempts = listOf(
      IcmpAttemptResult(sequence = 1, status = IcmpAttemptStatus.RESPONDED, rttNanos = 20_000_000L, rttMs = 20.0, requestSent = true),
      IcmpAttemptResult(sequence = 2, status = IcmpAttemptStatus.RESPONDED, rttNanos = 32_000_000L, rttMs = 32.0, requestSent = true),
      IcmpAttemptResult(sequence = 3, status = IcmpAttemptStatus.RESPONDED, rttNanos = 24_000_000L, rttMs = 24.0, requestSent = true)
    )
    val adjacentResult = RelayIcmpTargetResult.fromAttempts(
      relayIp = "155.133.248.34",
      associations = listOf(association),
      status = RelayIcmpTargetStatus.RESPONDED,
      attempts = adjacentAttempts,
      startedAtEpochMs = 0L,
      completedAtEpochMs = 1_000L
    )
    // (|32 - 20| + |24 - 32|) / 2 = (12 + 8) / 2 = 10.0
    assertEquals(10.0, adjacentResult.adjacentJitterMs!!, 0.001)
    assertEquals(20.0, adjacentResult.minRttMs!!, 0.001)
    assertEquals(32.0, adjacentResult.maxRttMs!!, 0.001)
  }

  @Test
  fun `distinct target statuses and scan modes match approved Stage 1 contract`() {
    val statuses = RelayIcmpTargetStatus.entries.map { it.name }.toSet()
    assertEquals(
      setOf(
        "RESPONDED",
        "NO_ECHO_REPLY",
        "INVALID_TARGET",
        "NETWORK_UNAVAILABLE",
        "SOCKET_UNAVAILABLE",
        "SOCKET_ERROR",
        "NETWORK_CHANGED",
        "DEADLINE_EXCEEDED",
        "SKIPPED_DEADLINE",
        "CANCELLED"
      ),
      statuses
    )
    assertEquals(setOf(RelayIcmpScanMode.QUICK_POP, RelayIcmpScanMode.FULL_RELAY), RelayIcmpScanMode.entries.toSet())
  }

  @Test
  fun `QuickPopSample exposes only single-sample metadata and deliberately omits statistical fields`() {
    val sample = QuickPopSample(
      popId = "vie",
      relayIp = "146.66.155.34",
      relayPort = 27015,
      status = RelayIcmpTargetStatus.RESPONDED,
      rttMs = 31.5,
      measuredAtEpochMs = 1_766_200_000_000L
    )
    assertEquals("vie", sample.popId)
    assertEquals("146.66.155.34", sample.relayIp)
    assertEquals(27015, sample.relayPort)
    assertEquals(RelayIcmpTargetStatus.RESPONDED, sample.status)
    assertEquals(31.5, sample.rttMs!!, 0.001)
    assertEquals(1_766_200_000_000L, sample.measuredAtEpochMs)

    val fieldNames = QuickPopSample::class.java.declaredFields.map { it.name.lowercase() }
    assertFalse(fieldNames.any { it.contains("jitter") })
    assertFalse(fieldNames.any { it.contains("loss") })
    assertFalse(fieldNames.any { it.contains("median") })
    assertFalse(fieldNames.any { it.contains("confidence") })
    assertFalse(fieldNames.any { it.contains("stability") })
    assertTrue(fieldNames.contains("rttms"))
  }
}
