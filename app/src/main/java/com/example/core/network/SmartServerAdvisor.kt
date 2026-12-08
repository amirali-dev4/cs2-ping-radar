package com.example.core.network

import com.example.core.data.local.PingHistoryEntity
import com.example.core.model.ComparisonWinner
import com.example.core.model.PopRouteDelta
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
 * Analyzes 24-hour Room telemetry across time-of-day windows to recommend the best
 * CS2 SDR POP for the user's current hour.
 */
object SmartServerAdvisor {

  fun recommend(
    allPops: List<SdrPopWithPing>,
    history24h: List<PingHistoryEntity>,
    nowMillis: Long = System.currentTimeMillis()
  ): SmartRecommendation? {
    if (allPops.isEmpty()) return null
    val cal = Calendar.getInstance().apply { timeInMillis = nowMillis }
    val currentHour = cal.get(Calendar.HOUR_OF_DAY)
    val historyByPop = history24h.groupBy { it.popId }
    val anyLiveReachable = allPops.any { it.pingResult?.avgPingMs != null }

    var bestRec: SmartRecommendation? = null
    var bestScore = Double.MAX_VALUE

    allPops.forEach { item ->
      val livePing = item.pingResult
      // Never recommend a currently offline POP when at least one reachable POP exists
      if (anyLiveReachable && livePing != null && livePing.avgPingMs == null) {
        return@forEach
      }

      val popHistory = historyByPop[item.pop.id].orEmpty()
        .sortedByDescending { it.timestampMillis }
      val validHistory = popHistory.filter { it.pingMs != null }

      val hourWindowSamples = popHistory.filter { sample ->
        cal.timeInMillis = sample.timestampMillis
        hourDistance(cal.get(Calendar.HOUR_OF_DAY), currentHour) <= 2
      }
      val validWindowSamples = hourWindowSamples.filter { it.pingMs != null }

      val usedHourWindow = validWindowSamples.size >= 2
      val activeSamples = (if (usedHourWindow) hourWindowSamples else popHistory).take(8)
      val validActive = activeSamples.filter { it.pingMs != null }

      val sampleCount = validActive.size + if (livePing?.avgPingMs != null && validActive.isEmpty()) 1 else 0
      if (validActive.isEmpty() && livePing?.avgPingMs == null) return@forEach

      val historyPingAvg = if (validActive.isNotEmpty()) {
        validActive.mapNotNull { it.pingMs }.average()
      } else {
        null
      }
      val livePingMs = livePing?.avgPingMs?.toDouble()
      val expectedPingMs = when {
        livePingMs != null && historyPingAvg != null -> (livePingMs * 0.65 + historyPingAvg * 0.35).roundToInt()
        livePingMs != null -> livePingMs.roundToInt()
        historyPingAvg != null -> historyPingAvg.roundToInt()
        else -> return@forEach
      }

      val historyJitterAvg = if (validActive.isNotEmpty()) validActive.map { it.jitterMs }.average() else null
      val avgJitter = when {
        livePing?.avgPingMs != null && historyJitterAvg != null ->
          (livePing.jitterMs * 0.65 + historyJitterAvg * 0.35).roundToInt()
        livePing?.avgPingMs != null -> livePing.jitterMs
        historyJitterAvg != null -> historyJitterAvg.roundToInt()
        else -> 0
      }

      val historyLossAvg = if (activeSamples.isNotEmpty()) activeSamples.map { it.packetLossPercent }.average() else null
      val avgLoss = when {
        livePing?.avgPingMs != null && historyLossAvg != null ->
          (livePing.packetLossPercent * 0.65 + historyLossAvg * 0.35).roundToInt()
        livePing?.avgPingMs != null -> livePing.packetLossPercent
        historyLossAvg != null -> historyLossAvg.roundToInt()
        else -> 0
      }

      val stability = PingEngine.calculateStabilityScore(expectedPingMs, avgJitter, avgLoss)
      val avg24hPing = if (validHistory.isNotEmpty()) {
        validHistory.mapNotNull { it.pingMs }.average().roundToInt()
      } else {
        expectedPingMs
      }

      val deltaFrom24h = expectedPingMs - avg24hPing
      // Weighted composite score: lowest latency primary, bounded stability & packet-loss penalties
      val composite = expectedPingMs + (100 - stability) * 0.55 + avgLoss * 1.5

      if (composite < bestScore) {
        bestScore = composite
        bestRec = SmartRecommendation(
          pop = item,
          expectedPingMs = expectedPingMs,
          hourlyStabilityScore = stability,
          sampleCount = sampleCount.coerceAtLeast(1),
          targetHour = currentHour,
          usedHourWindow = usedHourWindow,
          deltaFrom24hMs = deltaFrom24h
        )
      }
    }

    return bestRec
  }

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
 */
object RouteComparisonCalculator {

  fun compare(baseline: RouteSnapshot, candidate: RouteSnapshot): RouteComparisonSummary {
    val baseMap = baseline.metrics.associateBy { it.popId }
    val candMap = candidate.metrics.associateBy { it.popId }
    val allIds = (baseMap.keys + candMap.keys).distinct()

    val popDeltas = allIds.mapNotNull { popId ->
      val b = baseMap[popId]
      val c = candMap[popId]
      val ref = c ?: b ?: return@mapNotNull null
      val pingDelta = if (b?.avgPingMs != null && c?.avgPingMs != null) {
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

    val primaryDelta = top5Delta ?: bestDelta ?: 0
    val winner = when {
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
