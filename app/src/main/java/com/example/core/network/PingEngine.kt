package com.example.core.network

import com.example.core.model.MeasurementCapability
import com.example.core.model.MeasurementConfidence
import com.example.core.model.MeasurementProvenance
import com.example.core.model.MeasurementResult
import com.example.core.model.MeasurementState
import com.example.core.model.MeasurementType
import com.example.core.model.PingResult
import com.example.core.model.PingStatus
import com.example.core.model.SdrPop
import com.example.core.model.StressSample
import com.example.core.model.StressTestUiState
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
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
  data class ProviderUnavailable(
    val capability: MeasurementCapability
  ) : ScanEvent

  data class RefreshIncomplete(
    val state: MeasurementState
  ) : ScanEvent

  data class PopStarted(val pop: SdrPop) : ScanEvent

  data class PopCompleted(
    val pop: SdrPop,
    val result: PingResult,
    val completedCount: Int,
    val totalCount: Int
  ) : ScanEvent
}

/**
 * Coordinates POP latency measurements strictly through an explicit [PopMeasurementProvider].
 *
 * Architectural guarantees:
 * - Never sends `A2S_INFO` packets to Valve SDR relays.
 * - Never treats ICMP errors as valid RTT.
 * - Calls [PopMeasurementProvider.ensurePingDataFresh] at most once per user-triggered scan,
 *   never inside per-POP reads.
 * - Refuses to derive jitter, P95, packet loss, spikes, or stability from repeated scalar RTT
 *   getter reads in [runLiveStressTest] unless `capability.supportsTimeSeriesSampling == true`.
 * - Never fabricates jitter, packet loss, sample count, or stability score as `0`/`1`.
 * - Separates latency quality tier ([PingStatus]), stability heuristic ([calculateStabilityScore]),
 *   packet loss, and [MeasurementConfidence].
 *
 * Custom metric formulas (app-defined heuristics — NOT official Valve metrics):
 * - **Latency quality tier** (`PingStatus.fromPingMs`):
 *   `<= 40ms` OPTIMAL, `41..80ms` GOOD, `81..120ms` FAIR, `> 120ms` HIGH.
 * - **Jitter** (`calculateJitter`): mean absolute difference between consecutive valid RTT samples.
 *   Returns `null` when fewer than 2 valid samples are present.
 * - **Custom Stability Score** (`calculateStabilityScore`):
 *   Requires BOTH non-null `jitterMs` AND non-null `packetLossPercent`; returns `null` otherwise.
 *   Formula: `clamp(round(100 - lossPenalty - jitterPenalty), 5, 100)`, where
 *   `lossPenalty = packetLossPercent * 1.55`, and
 *   `jitterPenalty` is piecewise: `0..5ms -> j * 1.2`, `6..15ms -> 6 + (j-5) * 2.0`,
 *   `16..30ms -> 26 + (j-15) * 1.6`, `>30ms -> 50 + (j-30) * 1.5`.
 *   (`0ms` jitter and `0%` loss yields `100`.)
 */
class PingEngine(
  private val measurementProvider: PopMeasurementProvider = ValveSdrMeasurementProvider(),
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val maxConcurrency: Int = DEFAULT_CONCURRENCY
) {

  val capability: MeasurementCapability
    get() = measurementProvider.capability

  suspend fun probePop(
    pop: SdrPop,
    nowMillis: Long = System.currentTimeMillis(),
    refreshIfNeeded: Boolean = false
  ): PingResult = withContext(ioDispatcher) {
    if (refreshIfNeeded) {
      val freshnessState = measurementProvider.ensurePingDataFresh()
      if (freshnessState != MeasurementState.SUCCESS) {
        val cap = measurementProvider.capability
        return@withContext PingResult(
          popId = pop.id,
          testedIp = pop.primaryRelay?.ip.orEmpty(),
          testedPort = pop.primaryRelay?.port ?: 0,
          avgPingMs = null,
          jitterMs = null,
          packetLossPercent = null,
          status = PingStatus.fromMeasurementState(freshnessState, null),
          stabilityScore = null,
          lastTestedAt = nowMillis,
          measurementType = cap.supportedTypes.firstOrNull() ?: MeasurementType.UNAVAILABLE,
          measurementSource = com.example.core.model.MeasurementSource.NONE,
          measurementState = freshnessState,
          sampleCount = null,
          confidence = MeasurementConfidence.NONE,
          isLegacy = false,
          readAtMs = nowMillis,
          freshnessVerifiedAtMs = null,
          refreshCompletedAtMs = null,
          measurementGenerationId = null,
          provenance = MeasurementProvenance.UNKNOWN,
          errorMessage = when (freshnessState) {
            MeasurementState.INITIALIZING -> "SDR ping data refresh is still in progress."
            MeasurementState.STALE -> "SDR ping data is stale and has not been refreshed."
            else -> cap.reason
          }
        )
      }
    }
    val measurement = measurementProvider.measurePop(pop, nowMillis)
    toPingResult(pop, measurement)
  }

  /**
   * Scans all SDR [pops] using [measurementProvider].
   * - If the provider reports `available == false`, immediately emits [ScanEvent.ProviderUnavailable].
   * - Performs a single scan-level [PopMeasurementProvider.ensurePingDataFresh] check before reading POPs.
   * - If global ping data is refreshing, stale, or failed, emits [ScanEvent.RefreshIncomplete] without
   *   returning fabricated or stale RTT values as [MeasurementState.SUCCESS].
   */
  fun scanAll(pops: List<SdrPop>): Flow<ScanEvent> = channelFlow {
    if (pops.isEmpty()) return@channelFlow

    val cap = measurementProvider.capability
    if (!cap.available) {
      send(ScanEvent.ProviderUnavailable(cap))
      return@channelFlow
    }

    val freshnessState = measurementProvider.ensurePingDataFresh()
    if (freshnessState == MeasurementState.UNAVAILABLE) {
      send(ScanEvent.ProviderUnavailable(measurementProvider.capability))
      return@channelFlow
    }
    if (freshnessState != MeasurementState.SUCCESS) {
      send(ScanEvent.RefreshIncomplete(freshnessState))
      return@channelFlow
    }

    val semaphore = Semaphore(maxConcurrency)
    val total = pops.size
    var completed = 0
    val counterLock = Any()

    coroutineScope {
      val jobs = pops.map { pop ->
        async(ioDispatcher) {
          semaphore.withPermit {
            send(ScanEvent.PopStarted(pop))
            val result = probePop(pop, refreshIfNeeded = false)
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
   * Runs a live time-series sampling test ONLY when [measurementProvider] is available AND
   * explicitly advertises [MeasurementCapability.supportsTimeSeriesSampling].
   *
   * Scalar cached-RTT APIs (such as `ISteamNetworkingUtils::GetDirectPingToPOP`) MUST NOT be
   * polled every second to fabricate jitter, P95, packet loss, spikes, or stability scores.
   */
  fun runLiveStressTest(
    pop: SdrPop,
    durationSeconds: Int = DEFAULT_STRESS_DURATION_SEC,
    intervalMs: Long = DEFAULT_STRESS_INTERVAL_MS
  ): Flow<StressTestUiState> = flow {
    val cap = measurementProvider.capability
    if (!cap.available || !cap.supportsTimeSeriesSampling) {
      val reason = if (!cap.available) {
        cap.reason
      } else {
        "Active measurement provider exposes scalar RTT readings only and does not support independent time-series sampling required for jitter, P95, packet loss, or spike detection."
      }
      emit(
        StressTestUiState(
          popId = pop.id,
          isRunning = false,
          elapsedSec = 0,
          totalSec = durationSeconds.coerceAtLeast(1),
          availabilityState = MeasurementState.UNAVAILABLE,
          measurementType = MeasurementType.UNAVAILABLE,
          statusMessage = reason,
          isCompleted = false
        )
      )
      return@flow
    }

    val totalSec = durationSeconds.coerceAtLeast(1)
    val samples = ArrayList<StressSample>(totalSec)
    val validPings = ArrayList<Int>(totalSec)
    var failures = 0
    var spikes = 0
    var observedType = MeasurementType.UNAVAILABLE
    var lastState = MeasurementState.INITIALIZING

    emit(
      StressTestUiState(
        popId = pop.id,
        isRunning = true,
        elapsedSec = 0,
        totalSec = totalSec,
        availabilityState = MeasurementState.INITIALIZING,
        measurementType = cap.supportedTypes.firstOrNull() ?: MeasurementType.UNAVAILABLE
      )
    )

    for (sec in 1..totalSec) {
      val iterStartNs = System.nanoTime()
      val measurement = measurementProvider.measurePop(pop)
      lastState = measurement.state
      if (measurement.type != MeasurementType.UNAVAILABLE) {
        observedType = measurement.type
      }

      val rtt = if (measurement.isUsableRtt) measurement.rttMs else null
      val baselineAvg = if (validPings.isNotEmpty()) validPings.average() else null
      val isSpike = when {
        rtt == null -> false
        baselineAvg != null && (rtt - baselineAvg) >= 25.0 -> true
        rtt >= 135 -> true
        else -> false
      }
      if (isSpike) spikes++
      if (rtt != null) {
        validPings.add(rtt)
      } else if (measurement.state == MeasurementState.FAILED) {
        failures++
      }

      samples.add(StressSample(secondIndex = sec, pingMs = rtt, isSpike = isSpike))

      val avg = if (validPings.isNotEmpty()) validPings.average().roundToInt() else null
      val min = validPings.minOrNull()
      val max = validPings.maxOrNull()
      val p95 = computeP95(validPings)
      val jitter = calculateJitter(validPings)
      val countedAttempts = validPings.size + failures
      val lossPct = if (countedAttempts > 0) {
        ((failures.toDouble() / countedAttempts.toDouble()) * 100.0).roundToInt().coerceIn(0, 100)
      } else {
        null
      }
      val stability = calculateStabilityScore(jitter, lossPct)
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
          spikeCount = if (validPings.isNotEmpty()) spikes else null,
          stabilityScore = stability,
          isCompleted = finished,
          availabilityState = if (validPings.isNotEmpty()) MeasurementState.SUCCESS else lastState,
          measurementType = observedType,
          statusMessage = measurement.errorMessage
        )
      )

      if (!finished) {
        val elapsedMs = (System.nanoTime() - iterStartNs) / 1_000_000L
        val remainingDelay = (intervalMs - elapsedMs).coerceAtLeast(10L)
        delay(remainingDelay)
      }
    }
  }.flowOn(ioDispatcher)

  fun shutdown() {
    measurementProvider.shutdown()
  }

  companion object {
    const val DEFAULT_CONCURRENCY = 4
    const val DEFAULT_STRESS_DURATION_SEC = 20
    const val DEFAULT_STRESS_INTERVAL_MS = 1000L

    fun toPingResult(pop: SdrPop, measurement: MeasurementResult): PingResult {
      val status = PingStatus.fromMeasurementState(
        state = measurement.state,
        rttMs = measurement.rttMs,
        isLegacy = measurement.isLegacy
      )
      val relay = pop.primaryRelay
      val computedStability = measurement.stabilityScore
        ?: calculateStabilityScore(measurement.jitterMs, measurement.packetLossPercent)

      return PingResult(
        popId = pop.id,
        // Metadata from GetSDRConfig; GetDirectPingToPOP() measures by POP ID, not this IP:Port.
        testedIp = relay?.ip.orEmpty(),
        testedPort = relay?.port ?: 0,
        avgPingMs = if (measurement.state == MeasurementState.SUCCESS && measurement.rttMs != null && measurement.rttMs >= 0) {
          measurement.rttMs
        } else {
          null
        },
        jitterMs = measurement.jitterMs,
        packetLossPercent = measurement.packetLossPercent,
        status = status,
        stabilityScore = computedStability,
        lastTestedAt = measurement.timestampMillis,
        measurementType = measurement.type,
        measurementSource = measurement.source,
        measurementState = measurement.state,
        viaRelayPopId = measurement.viaRelayPopId,
        sampleCount = measurement.sampleCount,
        confidence = measurement.confidence,
        isLegacy = measurement.isLegacy,
        errorMessage = measurement.errorMessage,
        readAtMs = measurement.readAtMs,
        freshnessVerifiedAtMs = measurement.freshnessVerifiedAtMs,
        refreshCompletedAtMs = measurement.refreshCompletedAtMs,
        measurementGenerationId = measurement.measurementGenerationId,
        provenance = measurement.provenance
      )
    }

    fun computeP95(values: List<Int>): Int? {
      if (values.isEmpty()) return null
      val sorted = values.sorted()
      val idx = (ceil(sorted.size * 0.95).toInt() - 1).coerceIn(0, sorted.lastIndex)
      return sorted[idx]
    }

    /**
     * Mean absolute consecutive sample delta in ms.
     * Returns `null` when fewer than 2 valid samples exist (never fabricates `0`).
     */
    fun calculateJitter(samples: List<Int>): Int? {
      if (samples.size < 2) return null
      var totalDiff = 0
      for (i in 1 until samples.size) {
        totalDiff += abs(samples[i] - samples[i - 1])
      }
      return (totalDiff.toDouble() / (samples.size - 1).toDouble()).roundToInt()
    }

    /**
     * App-defined custom stability heuristic (0..100). NOT an official Valve metric.
     * Requires BOTH measured [jitterMs] and [packetLossPercent]; returns `null` if either is missing.
     *
     * Formula:
     * - `lossPenalty = packetLossPercent * 1.55`
     * - `jitterPenalty`:
     *   - `0..5 ms`: `jitter * 1.2`
     *   - `6..15 ms`: `6.0 + (jitter - 5) * 2.0`
     *   - `16..30 ms`: `26.0 + (jitter - 15) * 1.6`
     *   - `> 30 ms`: `50.0 + (jitter - 30) * 1.5`
     * - `score = clamp(round(100 - lossPenalty - jitterPenalty), 5, 100)`
     */
    fun calculateStabilityScore(jitterMs: Int?, packetLossPercent: Int?): Int? {
      if (jitterMs == null || packetLossPercent == null) return null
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

    /**
     * Classifies [MeasurementConfidence] under one unified policy across code, UI, and tests:
     *
     * - [MeasurementConfidence.HIGH]: Only when >= 3 valid, fresh, independently observed samples
     *   are genuinely available (`sampleCount >= 3`, `0 <= ageMillis <= maxFreshAgeMillis`).
     * - [MeasurementConfidence.MEDIUM]: 2 valid fresh independent samples, OR a sufficiently fresh
     *   scalar official SDR estimate (`sampleCount == null`, `type.isOfficialSdr`,
     *   `0 <= ageMillis <= maxFreshAgeMillis / 2`).
     * - [MeasurementConfidence.LOW]: Valid reading within the freshness window with weaker evidence
     *   (`sampleCount == 1`, aged scalar official SDR estimate in upper half of freshness window,
     *   or non-official scalar reading).
     * - [MeasurementConfidence.NONE]: Unavailable, initializing, failed, stale/expired
     *   (`ageMillis > maxFreshAgeMillis`), negative age (`ageMillis < 0`), legacy, invalid type,
     *   or unverifiable sample count (`sampleCount <= 0`).
     */
    fun computeConfidence(
      type: MeasurementType,
      state: MeasurementState,
      sampleCount: Int?,
      ageMillis: Long,
      maxFreshAgeMillis: Long = (ValveSdrConstants.DEFAULT_MAX_PING_AGE_SECONDS * 1000f).toLong(),
      isLegacy: Boolean = false
    ): MeasurementConfidence {
      if (isLegacy ||
        state != MeasurementState.SUCCESS ||
        !type.isValidForRecommendations ||
        maxFreshAgeMillis < 0L ||
        ageMillis < 0L ||
        ageMillis > maxFreshAgeMillis ||
        (sampleCount != null && sampleCount <= 0)
      ) {
        return MeasurementConfidence.NONE
      }
      return when {
        sampleCount != null && sampleCount >= 3 -> MeasurementConfidence.HIGH
        sampleCount != null && sampleCount == 2 -> MeasurementConfidence.MEDIUM
        sampleCount == null && type.isOfficialSdr && ageMillis <= maxFreshAgeMillis / 2L ->
          MeasurementConfidence.MEDIUM
        else -> MeasurementConfidence.LOW
      }
    }
  }
}
