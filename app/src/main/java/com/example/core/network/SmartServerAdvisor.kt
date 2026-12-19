package com.example.core.network

import com.example.core.data.local.PingHistoryEntity
import com.example.core.model.ComparisonWinner
import com.example.core.model.MeasurementConfidence
import com.example.core.model.MeasurementProvenance
import com.example.core.model.MeasurementState
import com.example.core.model.MeasurementType
import com.example.core.model.PopRouteDelta
import com.example.core.model.RecommendationBasis
import com.example.core.model.RecommendationOutcome
import com.example.core.model.RouteComparisonSummary
import com.example.core.model.RouteSnapshot
import com.example.core.model.SdrPopWithPing
import com.example.core.model.SmartRecommendation
import java.util.Calendar
import kotlinx.collections.immutable.toImmutableList
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Analyzes valid, compatible, age-bounded live and 24-hour historical telemetry to recommend
 * the best CS2 POP.
 *
 * Strict integrity rules:
 * - Excludes legacy A2S records (`isLegacy == true` or `LEGACY_EXPERIMENTAL_A2S`).
 * - Excludes `UNAVAILABLE`, `INITIALIZING`, `STALE`, `FAILED`, `UNKNOWN_POP`, `INVALID_POP`.
 * - Enforces SEPARATE age policies:
 *   - [liveMaxAgeMs] (default 10 minutes) for current live readings.
 *   - [historyMaxAgeMs] (default 24 hours) for historical observations & time-of-day patterns.
 * - Explicitly separates recommendation bases via [com.example.core.model.RecommendationBasis]:
 *   1. `LIVE_MEASUREMENT` — fresh live reading only (no qualifying history).
 *   2. `LIVE_AND_HISTORY` — fresh live reading combined with compatible historical observations.
 *   3. `HISTORICAL_PATTERN` — historical-only estimate when no fresh live reading exists
 *      (never presented as a current live ping; confidence capped at `LOW`).
 * - Enforces measurement-type compatibility: NEVER mixes `DIRECT_POP_RTT` and
 *   `RELAYED_DATACENTER_RTT` (or `GAME_SERVER_RTT`) in the same ranking pool.
 * - Requires at least [minSamples] compatible observations before recommending.
 * - Preserves historical observation counts and live age.
 * - NEVER defaults missing jitter, packet loss, or stability score to `0`.
 */
object SmartServerAdvisor {

  const val DEFAULT_LIVE_MAX_AGE_MS: Long = 10L * 60L * 1000L // 10 minutes
  const val DEFAULT_HISTORY_MAX_AGE_MS: Long = 24L * 60L * 60L * 1000L // 24 hours
  const val DEFAULT_MAX_AGE_MS: Long = DEFAULT_LIVE_MAX_AGE_MS
  const val DEFAULT_MIN_SAMPLES: Int = 2

  fun recommend(
    allPops: List<SdrPopWithPing>,
    history24h: List<PingHistoryEntity>,
    nowMillis: Long = System.currentTimeMillis(),
    liveMaxAgeMs: Long = DEFAULT_LIVE_MAX_AGE_MS,
    historyMaxAgeMs: Long = DEFAULT_HISTORY_MAX_AGE_MS,
    minSamples: Int = DEFAULT_MIN_SAMPLES
  ): SmartRecommendation? =
    (recommendOutcome(allPops, history24h, nowMillis, liveMaxAgeMs, historyMaxAgeMs, minSamples) as? RecommendationOutcome.Available)
      ?.recommendation

  fun recommendOutcome(
    allPops: List<SdrPopWithPing>,
    history24h: List<PingHistoryEntity>,
    nowMillis: Long = System.currentTimeMillis(),
    liveMaxAgeMs: Long = DEFAULT_LIVE_MAX_AGE_MS,
    historyMaxAgeMs: Long = DEFAULT_HISTORY_MAX_AGE_MS,
    minSamples: Int = DEFAULT_MIN_SAMPLES
  ): RecommendationOutcome {
    if (allPops.isEmpty()) {
      return RecommendationOutcome.Unavailable("No SDR POP metadata loaded.")
    }

    val safeLiveMaxAgeMs = liveMaxAgeMs.coerceAtLeast(0L)
    val safeHistoryMaxAgeMs = historyMaxAgeMs.coerceAtLeast(0L)

    val liveValidPops = allPops.filter { item ->
      val ping = item.pingResult ?: return@filter false
      ping.hasValidRtt && (nowMillis - ping.lastTestedAt) in 0L..safeLiveMaxAgeMs
    }

    val officialHistory = history24h.filter { entity ->
      if (entity.isLegacy) return@filter false
      val type = parseMeasurementType(entity.measurementType)
      val state = parseMeasurementState(entity.measurementState)
      val provenance = parseProvenance(entity.provenance)
      val ageMs = nowMillis - entity.timestampMillis
      type.isValidForRecommendations &&
        state == MeasurementState.SUCCESS &&
        provenance == MeasurementProvenance.VERIFIED_REFRESH_GENERATION &&
        !entity.measurementGenerationId.isNullOrBlank() &&
        entity.pingMs != null &&
        entity.pingMs >= 0 &&
        ageMs in 0L..safeHistoryMaxAgeMs
    }

    val typesFound = buildSet {
      liveValidPops.forEach { add(it.pingResult!!.measurementType) }
      officialHistory.forEach { add(parseMeasurementType(it.measurementType)) }
    }

    if (typesFound.isEmpty()) {
      val hasAnyLegacyOrStale = allPops.any { it.pingResult?.isLegacy == true || it.pingResult?.hasValidRtt == true } ||
        history24h.isNotEmpty()
      return RecommendationOutcome.Unavailable(
        if (hasAnyLegacyOrStale) {
          "Only legacy or expired measurements exist outside configured age windows."
        } else {
          "No valid, fresh POP latency measurements are available."
        }
      )
    }

    // Refuse silent mixing of incompatible measurement types.
    val selectedType = chooseCompatibleType(liveValidPops, officialHistory)
      ?: return RecommendationOutcome.IncompatibleData(
        reason = "Cannot mix incompatible measurement types: ${typesFound.joinToString { it.name }}.",
        typesFound = typesFound
      )

    val cal = Calendar.getInstance().apply { timeInMillis = nowMillis }
    val currentHour = cal.get(Calendar.HOUR_OF_DAY)
    val historyByPop = officialHistory
      .filter { parseMeasurementType(it.measurementType) == selectedType }
      .groupBy { it.popId }

    val compatibleLiveByPop = liveValidPops
      .filter { it.pingResult!!.measurementType == selectedType }
      .associateBy { it.pop.id }

    var bestRec: SmartRecommendation? = null
    var bestScore = Double.MAX_VALUE
    var maxSamplesObserved = 0

    allPops.forEach { item ->
      val livePing = compatibleLiveByPop[item.pop.id]?.pingResult
      // Deduplicate by verified measurementGenerationId so repeated reads of the same generation
      // NEVER inflate observation count, sample count, or confidence.
      val popHistory = historyByPop[item.pop.id].orEmpty()
        .sortedByDescending { it.timestampMillis }
        .distinctBy { it.measurementGenerationId }

      val hourWindowSamples = popHistory.filter { sample ->
        cal.timeInMillis = sample.timestampMillis
        hourDistance(cal.get(Calendar.HOUR_OF_DAY), currentHour) <= 2
      }

      val usedHourWindow = hourWindowSamples.size >= minSamples
      val activeSamples = (if (usedHourWindow) hourWindowSamples else popHistory).take(8)
      val liveGenId = livePing?.measurementGenerationId?.takeIf { it.isNotBlank() }
      val historyMatchesLive = livePing != null && activeSamples.any { sample ->
        (liveGenId != null && sample.measurementGenerationId == liveGenId) ||
          abs(sample.timestampMillis - livePing.lastTestedAt) < 1_000L
      }
      // Only a fresh live reading with verified provenance distinct from active history counts as
      // an additional independent observation. Re-reading cached RTT or unknown provenance never
      // inflates independent observation counts.
      val countsAsAdditionalLive = livePing != null &&
        !historyMatchesLive &&
        livePing.provenance == MeasurementProvenance.VERIFIED_REFRESH_GENERATION &&
        liveGenId != null
      val totalObservationsForPop = activeSamples.size + if (countsAsAdditionalLive) 1 else 0

      if (totalObservationsForPop > maxSamplesObserved) {
        maxSamplesObserved = totalObservationsForPop
      }

      // Single fresh live reading allowed only when minSamples <= 1 (handled with conservative confidence).
      val effectiveObservationCount = if (totalObservationsForPop == 0 && livePing != null) {
        1
      } else {
        totalObservationsForPop
      }
      if (effectiveObservationCount < minSamples) return@forEach

      val basis = when {
        livePing != null && activeSamples.isNotEmpty() -> RecommendationBasis.LIVE_AND_HISTORY
        livePing != null -> RecommendationBasis.LIVE_MEASUREMENT
        activeSamples.isNotEmpty() -> RecommendationBasis.HISTORICAL_PATTERN
        else -> return@forEach
      }

      val historyPingAvg = if (activeSamples.isNotEmpty()) {
        activeSamples.mapNotNull { it.pingMs }.average()
      } else {
        null
      }
      val livePingMs = livePing?.avgPingMs?.toDouble()
      val expectedPingMs = when (basis) {
        com.example.core.model.RecommendationBasis.LIVE_AND_HISTORY ->
          (livePingMs!! * 0.65 + historyPingAvg!! * 0.35).roundToInt()
        com.example.core.model.RecommendationBasis.LIVE_MEASUREMENT ->
          livePingMs!!.roundToInt()
        com.example.core.model.RecommendationBasis.HISTORICAL_PATTERN ->
          historyPingAvg!!.roundToInt()
      }

      // Never default missing jitter or packet loss to 0.
      val histJitters = activeSamples.mapNotNull { it.jitterMs }
      val historyJitterAvg = if (histJitters.isNotEmpty()) histJitters.average() else null
      val avgJitter: Int? = when {
        livePing?.jitterMs != null && historyJitterAvg != null ->
          (livePing.jitterMs * 0.65 + historyJitterAvg * 0.35).roundToInt()
        livePing?.jitterMs != null -> livePing.jitterMs
        historyJitterAvg != null -> historyJitterAvg.roundToInt()
        else -> null
      }

      val histLosses = activeSamples.mapNotNull { it.packetLossPercent }
      val historyLossAvg = if (histLosses.isNotEmpty()) histLosses.average() else null
      val avgLoss: Int? = when {
        livePing?.packetLossPercent != null && historyLossAvg != null ->
          (livePing.packetLossPercent * 0.65 + historyLossAvg * 0.35).roundToInt()
        livePing?.packetLossPercent != null -> livePing.packetLossPercent
        historyLossAvg != null -> historyLossAvg.roundToInt()
        else -> null
      }

      // Custom app heuristic — null when jitter or packet loss is unavailable.
      val stability = PingEngine.calculateStabilityScore(avgJitter, avgLoss)

      val avg24hPing = if (popHistory.isNotEmpty()) {
        popHistory.mapNotNull { it.pingMs }.average().roundToInt()
      } else {
        expectedPingMs
      }

      val deltaFrom24h = expectedPingMs - avg24hPing
      val penalty = (stability?.let { (100 - it) * 0.55 } ?: 0.0) +
        (avgLoss?.let { it * 1.5 } ?: 0.0)
      val composite = expectedPingMs + penalty

      // Unified P0.2.4 confidence rules:
      // - HISTORICAL_PATTERN is capped at LOW.
      // - UNKNOWN live provenance is capped at LOW.
      // - Scalar Valve getters (sampleCount == null) NEVER earn HIGH confidence.
      // - HIGH requires >= 3 valid, fresh, independently observed samples with verified provenance.
      val confidence = when (basis) {
        RecommendationBasis.HISTORICAL_PATTERN -> MeasurementConfidence.LOW
        RecommendationBasis.LIVE_MEASUREMENT -> {
          if (livePing?.provenance == MeasurementProvenance.UNKNOWN) {
            MeasurementConfidence.LOW
          } else {
            PingEngine.computeConfidence(
              type = livePing!!.measurementType,
              state = livePing.measurementState,
              sampleCount = livePing.sampleCount,
              ageMillis = (nowMillis - livePing.lastTestedAt).coerceAtLeast(0L),
              maxFreshAgeMillis = safeLiveMaxAgeMs,
              isLegacy = livePing.isLegacy
            )
          }
        }
        RecommendationBasis.LIVE_AND_HISTORY -> when {
          livePing?.provenance == MeasurementProvenance.VERIFIED_REFRESH_GENERATION &&
            (livePing.sampleCount ?: 0) >= 2 &&
            effectiveObservationCount >= 3 -> MeasurementConfidence.HIGH
          livePing?.provenance == MeasurementProvenance.UNKNOWN -> MeasurementConfidence.LOW
          livePing?.sampleCount == null && livePing?.typeIsOfficialSdr() == true &&
            (nowMillis - livePing.lastTestedAt) <= safeLiveMaxAgeMs / 2L -> MeasurementConfidence.MEDIUM
          effectiveObservationCount >= 2 && livePing?.provenance == MeasurementProvenance.VERIFIED_REFRESH_GENERATION ->
            MeasurementConfidence.MEDIUM
          else -> MeasurementConfidence.LOW
        }
      }

      if (composite < bestScore) {
        bestScore = composite
        bestRec = SmartRecommendation(
          pop = item,
          expectedPingMs = expectedPingMs,
          hourlyStabilityScore = stability,
          sampleCount = effectiveObservationCount,
          targetHour = currentHour,
          usedHourWindow = usedHourWindow,
          deltaFrom24hMs = deltaFrom24h,
          measurementType = selectedType,
          confidence = confidence,
          viaRelayPopId = livePing?.viaRelayPopId,
          basis = basis,
          historicalObservationCount = activeSamples.size,
          liveAgeMs = livePing?.let { (nowMillis - it.lastTestedAt).coerceAtLeast(0L) }
        )
      }
    }

    return bestRec?.let { RecommendationOutcome.Available(recommendation = it, basis = it.basis) }
      ?: RecommendationOutcome.InsufficientData(
        reason = "At least $minSamples compatible observations are required for a recommendation.",
        requiredSamples = minSamples,
        availableSamples = maxSamplesObserved
      )
  }

  /**
   * Refuses to silently mix incompatible live types (or incompatible history types when no live
   * result is present). When exactly one valid live type exists, historical comparisons are
   * strictly restricted to that same type.
   */
  private fun chooseCompatibleType(
    liveValidPops: List<SdrPopWithPing>,
    officialHistory: List<PingHistoryEntity>
  ): MeasurementType? {
    val liveTypes = liveValidPops.map { it.pingResult!!.measurementType }.toSet()
    if (liveTypes.size > 1) return null
    if (liveTypes.size == 1) return liveTypes.first()

    val historyTypes = officialHistory.map { parseMeasurementType(it.measurementType) }.toSet()
    if (historyTypes.size > 1) return null
    return historyTypes.firstOrNull()
  }

  private fun parseMeasurementType(raw: String): MeasurementType =
    runCatching { MeasurementType.valueOf(raw) }.getOrDefault(MeasurementType.UNAVAILABLE)

  private fun parseMeasurementState(raw: String): MeasurementState =
    runCatching { MeasurementState.valueOf(raw) }.getOrDefault(MeasurementState.UNAVAILABLE)

  private fun parseProvenance(raw: String): MeasurementProvenance =
    runCatching { MeasurementProvenance.valueOf(raw) }.getOrDefault(MeasurementProvenance.UNKNOWN)

  private fun com.example.core.model.PingResult.typeIsOfficialSdr(): Boolean =
    measurementType.isOfficialSdr

  fun hourOfDay(timestampMillis: Long): Int {
    val cal = Calendar.getInstance().apply { timeInMillis = timestampMillis }
    return cal.get(Calendar.HOUR_OF_DAY)
  }

  fun hourDistance(h1: Int, h2: Int): Int {
    val diff = abs(h1 - h2)
    return min(diff, 24 - diff)
  }
}

/**
 * Pure comparison calculator between two saved ISP/Route snapshots.
 * Refuses to declare a winner when comparing incompatible or legacy measurement types.
 */
object RouteComparisonCalculator {

  fun compare(baseline: RouteSnapshot, candidate: RouteSnapshot): RouteComparisonSummary {
    val compatible = !baseline.isLegacy &&
      !candidate.isLegacy &&
      baseline.measurementType.isValidForRecommendations &&
      baseline.measurementType == candidate.measurementType

    val baseMap = baseline.metrics.associateBy { it.popId }
    val candMap = candidate.metrics.associateBy { it.popId }
    val allIds = (baseMap.keys + candMap.keys).distinct()

    val popDeltas = allIds.mapNotNull { popId ->
      val b = baseMap[popId]
      val c = candMap[popId]
      val ref = c ?: b ?: return@mapNotNull null
      val pingDelta = if (compatible && b?.avgPingMs != null && c?.avgPingMs != null) {
        c.avgPingMs - b.avgPingMs
      } else {
        null
      }
      PopRouteDelta(
        popId = popId,
        titleEn = ref.titleEn,
        titleFa = ref.titleFa,
        flag = ref.flag,
        baselinePingMs = b?.avgPingMs,
        candidatePingMs = c?.avgPingMs,
        pingDeltaMs = pingDelta,
        baselineStability = b?.stabilityScore,
        candidateStability = c?.stabilityScore
      )
    }.sortedWith(
      compareBy<PopRouteDelta>(
        { it.pingDeltaMs == null },
        { min(it.candidatePingMs ?: Int.MAX_VALUE, it.baselinePingMs ?: Int.MAX_VALUE) }
      )
    )

    if (!compatible) {
      return RouteComparisonSummary(
        baseline = baseline,
        candidate = candidate,
        bestPingDeltaMs = null,
        top5DeltaMs = null,
        winner = ComparisonWinner.INCOMPATIBLE,
        popDeltas = popDeltas.toImmutableList()
      )
    }

    val bestDelta = if (baseline.bestPingMs != null && candidate.bestPingMs != null) {
      candidate.bestPingMs - baseline.bestPingMs
    } else {
      null
    }
    val top5Delta = if (baseline.avgTop5PingMs != null && candidate.avgTop5PingMs != null) {
      candidate.avgTop5PingMs - baseline.avgTop5PingMs
    } else {
      null
    }

    val primaryDelta = top5Delta ?: bestDelta
    val winner = when {
      primaryDelta == null -> ComparisonWinner.INSUFFICIENT_DATA
      primaryDelta < -2 -> ComparisonWinner.CANDIDATE
      primaryDelta > 2 -> ComparisonWinner.BASELINE
      else -> ComparisonWinner.TIE
    }

    return RouteComparisonSummary(
      baseline = baseline,
      candidate = candidate,
      bestPingDeltaMs = bestDelta,
      top5DeltaMs = top5Delta,
      winner = winner,
      popDeltas = popDeltas.toImmutableList()
    )
  }
}
