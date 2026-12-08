package com.example.core.network

import com.example.core.model.PingResult
import com.example.core.model.PingStatus
import com.example.core.model.SdrPop
import com.example.core.model.StressSample
import com.example.core.model.StressTestUiState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

sealed interface ScanEvent {
  data class PopStarted(val pop: SdrPop) : ScanEvent
  data class PopCompleted(
    val pop: SdrPop,
    val result: PingResult,
    val completedCount: Int,
    val totalCount: Int
  ) : ScanEvent
}

/**
 * Executes 3-sample UDP probes (2,000ms timeout) targeting Valve SDR relay IP:Port endpoints
 * off the main thread and computes average RTT, jitter, packet loss, and stability score.
 */
class PingEngine(
  private val prober: UdpProber = RealUdpProber(),
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val samplesPerPop: Int = DEFAULT_SAMPLES,
  private val timeoutMs: Int = DEFAULT_TIMEOUT_MS,
  private val maxConcurrency: Int = DEFAULT_CONCURRENCY,
  private val sampleSpacingMs: Long = DEFAULT_SAMPLE_SPACING_MS
) {

  suspend fun probePop(
    pop: SdrPop,
    nowMillis: Long = System.currentTimeMillis()
  ): PingResult = withContext(ioDispatcher) {
    val relays = pop.relays
    if (relays.isEmpty()) {
      return@withContext PingResult(
        popId = pop.id,
        testedIp = "",
        testedPort = 0,
        avgPingMs = null,
        jitterMs = 0,
        packetLossPercent = 100,
        status = PingStatus.OFFLINE,
        stabilityScore = 0,
        lastTestedAt = nowMillis
      )
    }

    val samples = ArrayList<Int>(samplesPerPop)
    var failures = 0
    var activeRelay = relays.first()

    val firstRtt = prober.probeUdpOnce(
      ip = activeRelay.ip,
      port = activeRelay.port,
      timeoutMs = timeoutMs
    )
    if (firstRtt != null) {
      samples.add(firstRtt)
    } else if (relays.size > 1) {
      var fallbackRtt: Int? = null
      for (candidate in relays.drop(1).take(MAX_RELAY_FALLBACKS)) {
        val rtt = prober.probeUdpOnce(
          ip = candidate.ip,
          port = candidate.port,
          timeoutMs = timeoutMs
        )
        if (rtt != null) {
          activeRelay = candidate
          fallbackRtt = rtt
          break
        }
      }
      if (fallbackRtt != null) {
        samples.add(fallbackRtt)
      } else {
        failures++
      }
    } else {
      failures++
    }

    repeat((samplesPerPop - 1).coerceAtLeast(0)) {
      if (sampleSpacingMs > 0L) {
        delay(sampleSpacingMs)
      }
      val rtt = prober.probeUdpOnce(
        ip = activeRelay.ip,
        port = activeRelay.port,
        timeoutMs = timeoutMs
      )
      if (rtt != null) {
        samples.add(rtt)
      } else {
        failures++
      }
    }

    computeResult(
      popId = pop.id,
      testedIp = activeRelay.ip,
      testedPort = activeRelay.port,
      samples = samples,
      totalSamples = samplesPerPop,
      failureCount = failures,
      timestampMillis = nowMillis
    )
  }

  /**
   * Scans all SDR [pops] concurrently (bounded by [maxConcurrency]) and streams progress events.
   */
  fun scanAll(pops: List<SdrPop>): Flow<ScanEvent> = channelFlow {
    if (pops.isEmpty()) return@channelFlow
    val semaphore = Semaphore(maxConcurrency)
    val total = pops.size
    var completed = 0
    val counterLock = Any()

    coroutineScope {
      val jobs = pops.map { pop ->
        async(ioDispatcher) {
          semaphore.withPermit {
            send(ScanEvent.PopStarted(pop))
            val result = probePop(pop)
            val currentCompleted = synchronized(counterLock) {
              completed += 1
              completed
            }
            send(
              ScanEvent.PopCompleted(
                pop = pop,
                result = result,
                completedCount = currentCompleted,
                totalCount = total
              )
            )
          }
        }
      }
      jobs.awaitAll()
    }
  }

  /**
   * Simulates a continuous 20-second CS2 match connection against [pop] by sending
   * one UDP probe every [intervalMs] and streaming rolling latency, spikes, P95, and packet loss.
   */
  fun runLiveStressTest(
    pop: SdrPop,
    durationSeconds: Int = DEFAULT_STRESS_DURATION_SEC,
    intervalMs: Long = DEFAULT_STRESS_INTERVAL_MS
  ): Flow<StressTestUiState> = flow {
    val totalSec = durationSeconds.coerceAtLeast(1)
    val relays = pop.relays
    if (relays.isEmpty()) {
      emit(
        StressTestUiState(
          popId = pop.id,
          isRunning = false,
          elapsedSec = totalSec,
          totalSec = totalSec,
          packetLossPercent = 100,
          stabilityScore = 0,
          isCompleted = true
        )
      )
      return@flow
    }

    var activeRelay = relays.first()
    val samples = ArrayList<StressSample>(totalSec)
    val validPings = ArrayList<Int>(totalSec)
    var failures = 0
    var spikes = 0

    emit(
      StressTestUiState(
        popId = pop.id,
        isRunning = true,
        elapsedSec = 0,
        totalSec = totalSec
      )
    )

    for (sec in 1..totalSec) {
      val iterStartNs = System.nanoTime()
      var rtt = prober.probeUdpOnce(activeRelay.ip, activeRelay.port, timeoutMs = timeoutMs)
      if (sec == 1 && rtt == null && relays.size > 1) {
        for (candidate in relays.drop(1).take(MAX_RELAY_FALLBACKS)) {
          val fallbackRtt = prober.probeUdpOnce(candidate.ip, candidate.port, timeoutMs = timeoutMs)
          if (fallbackRtt != null) {
            activeRelay = candidate
            rtt = fallbackRtt
            break
          }
        }
      }

      val baselineAvg = if (validPings.isNotEmpty()) validPings.average() else null
      val isSpike = when {
        rtt == null -> true
        baselineAvg != null && (rtt - baselineAvg) >= 25.0 -> true
        rtt >= 135 -> true
        else -> false
      }
      if (isSpike) spikes++
      if (rtt != null) {
        validPings.add(rtt)
      } else {
        failures++
      }

      samples.add(StressSample(secondIndex = sec, pingMs = rtt, isSpike = isSpike))

      val avg = if (validPings.isNotEmpty()) validPings.average().roundToInt().coerceAtLeast(1) else null
      val min = validPings.minOrNull()
      val max = validPings.maxOrNull()
      val p95 = computeP95(validPings)
      val jitter = calculateJitter(validPings)
      val lossPct = ((failures.toDouble() / sec.toDouble()) * 100.0).roundToInt().coerceIn(0, 100)
      val stability = if (avg != null) calculateStabilityScore(avg, jitter, lossPct) else 0
      val finished = sec == totalSec

      emit(
        StressTestUiState(
          popId = pop.id,
          isRunning = !finished,
          elapsedSec = sec,
          totalSec = totalSec,
          samples = samples.toImmutableList(),
          minPingMs = min,
          avgPingMs = avg,
          maxPingMs = max,
          p95PingMs = p95,
          jitterMs = jitter,
          packetLossPercent = lossPct,
          spikeCount = spikes,
          stabilityScore = stability,
          isCompleted = finished
        )
      )

      if (!finished) {
        val elapsedMs = (System.nanoTime() - iterStartNs) / 1_000_000L
        val remainingDelay = (intervalMs - elapsedMs).coerceAtLeast(120L)
        delay(remainingDelay)
      }
    }
  }.flowOn(ioDispatcher)

  companion object {
    const val DEFAULT_SAMPLES = 3
    const val DEFAULT_TIMEOUT_MS = 2000
    const val DEFAULT_CONCURRENCY = 4
    const val DEFAULT_SAMPLE_SPACING_MS = 100L
    const val MAX_RELAY_FALLBACKS = 2
    const val DEFAULT_STRESS_DURATION_SEC = 20
    const val DEFAULT_STRESS_INTERVAL_MS = 1000L

    fun computeP95(values: List<Int>): Int? {
      if (values.isEmpty()) return null
      val sorted = values.sorted()
      val idx = (ceil(sorted.size * 0.95).toInt() - 1).coerceIn(0, sorted.lastIndex)
      return sorted[idx]
    }

    fun computeResult(
      popId: String,
      testedIp: String,
      testedPort: Int,
      samples: List<Int>,
      totalSamples: Int,
      failureCount: Int,
      timestampMillis: Long
    ): PingResult {
      val packetLossPercent = if (totalSamples <= 0) {
        100
      } else {
        ((failureCount.toDouble() / totalSamples.toDouble()) * 100.0).roundToInt().coerceIn(0, 100)
      }

      if (samples.isEmpty()) {
        return PingResult(
          popId = popId,
          testedIp = testedIp,
          testedPort = testedPort,
          avgPingMs = null,
          jitterMs = 0,
          packetLossPercent = 100,
          status = PingStatus.OFFLINE,
          stabilityScore = 0,
          lastTestedAt = timestampMillis
        )
      }

      val avgPing = samples.average().roundToInt().coerceAtLeast(1)
      val jitter = calculateJitter(samples)
      val status = PingStatus.fromPingMs(avgPing)
      val stability = calculateStabilityScore(avgPing, jitter, packetLossPercent)

      return PingResult(
        popId = popId,
        testedIp = testedIp,
        testedPort = testedPort,
        avgPingMs = avgPing,
        jitterMs = jitter,
        packetLossPercent = packetLossPercent,
        status = status,
        stabilityScore = stability,
        lastTestedAt = timestampMillis
      )
    }

    fun calculateJitter(samples: List<Int>): Int {
      if (samples.size < 2) return 0
      var totalDiff = 0
      for (i in 1 until samples.size) {
        totalDiff += abs(samples[i] - samples[i - 1])
      }
      return (totalDiff.toDouble() / (samples.size - 1).toDouble()).roundToInt()
    }

    fun calculateStabilityScore(avgPingMs: Int, jitterMs: Int, packetLossPercent: Int): Int {
      val safeLoss = packetLossPercent.coerceIn(0, 100)
      val safeJitter = jitterMs.coerceAtLeast(0)
      val lossPenalty = safeLoss * 1.55
      val jitterPenalty = when {
        safeJitter <= 5 -> safeJitter * 1.2
        safeJitter <= 15 -> 6.0 + (safeJitter - 5) * 2.0
        safeJitter <= 30 -> 26.0 + (safeJitter - 15) * 1.6
        else -> 50.0 + (safeJitter - 30) * 1.5
      }
      return (100.0 - lossPenalty - jitterPenalty).roundToInt().coerceIn(5, 100)
    }
  }
}
