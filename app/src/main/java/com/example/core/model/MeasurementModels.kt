package com.example.core.model

import androidx.compose.runtime.Immutable

/**
 * Explicitly distinguishes how a latency measurement was obtained.
 * Different measurement types MUST NOT be mixed in rankings, history charts,
 * route comparisons, or recommendations.
 */
enum class MeasurementType {
  /** Direct RTT from client to a Valve SDR POP (`ISteamNetworkingUtils::GetDirectPingToPOP`). */
  DIRECT_POP_RTT,

  /** Best relayed end-to-end RTT to a datacenter (`ISteamNetworkingUtils::GetPingToDataCenter`). */
  RELAYED_DATACENTER_RTT,

  /** True game-server application-layer RTT to an explicitly configured game server endpoint. */
  GAME_SERVER_RTT,

  /** Legacy pre-refactor Source Engine A2S_INFO probe. Invalid for SDR relays; never mix with official data. */
  LEGACY_EXPERIMENTAL_A2S,

  /** No technically valid measurement provider is available in the current runtime. */
  UNAVAILABLE;

  val isOfficialSdr: Boolean
    get() = this == DIRECT_POP_RTT || this == RELAYED_DATACENTER_RTT

  val isValidForRecommendations: Boolean
    get() = this == DIRECT_POP_RTT || this == RELAYED_DATACENTER_RTT || this == GAME_SERVER_RTT
}

/**
 * Identifies the underlying runtime source that produced a measurement.
 */
enum class MeasurementSource {
  VALVE_SDR_NATIVE,
  DIRECT_GAME_SERVER,
  LEGACY_A2S_EXPERIMENTAL,
  NONE
}

/**
 * Operational lifecycle/validity state for a measurement or provider.
 * Distinct from latency quality tiers (Optimal / Good / Fair / High) and from "Offline".
 */
enum class MeasurementState {
  INITIALIZING,
  SUCCESS,
  STALE,
  FAILED,
  UNAVAILABLE,
  UNKNOWN_POP,
  INVALID_POP
}

/**
 * Data confidence level, intentionally separated from latency quality and stability.
 */
enum class MeasurementConfidence {
  HIGH,
  MEDIUM,
  LOW,
  NONE
}

/**
 * Mirrors Valve's `ESteamNetworkingAvailability` conceptual states without requiring
 * native Steamworks headers at compile time.
 */
enum class RelayNetworkAvailability {
  UNKNOWN,
  CANNOT_TRY,
  FAILED,
  PREVIOUSLY,
  RETRYING,
  NEVER_TRIED,
  WAITING,
  ATTEMPTING,
  CURRENT
}

/**
 * Describes what the active [com.example.core.network.PopMeasurementProvider] can actually measure.
 */
@Immutable
data class MeasurementCapability(
  val available: Boolean,
  val supportedTypes: Set<MeasurementType>,
  val status: MeasurementState,
  val reason: String
)

/**
 * Canonical typed measurement record produced by a measurement provider.
 * Missing or unavailable metrics are always `null` — never fabricated as `0`.
 */
@Immutable
data class MeasurementResult(
  val popId: String,
  val type: MeasurementType,
  val source: MeasurementSource,
  val state: MeasurementState,
  val rttMs: Int?,
  val viaRelayPopId: String? = null,
  val jitterMs: Int? = null,
  val packetLossPercent: Int? = null,
  val stabilityScore: Int? = null,
  val sampleCount: Int? = null,
  val confidence: MeasurementConfidence = MeasurementConfidence.NONE,
  val timestampMillis: Long,
  val errorMessage: String? = null,
  val isLegacy: Boolean = false
) {
  val isUsableRtt: Boolean
    get() = state == MeasurementState.SUCCESS &&
      !isLegacy &&
      type.isValidForRecommendations &&
      rttMs != null &&
      rttMs >= 0
}

/**
 * Explicit outcome returned by [com.example.core.network.SmartServerAdvisor.recommendOutcome].
 */
sealed interface RecommendationOutcome {
  data class Available(val recommendation: SmartRecommendation) : RecommendationOutcome

  data class InsufficientData(
    val reason: String,
    val requiredSamples: Int,
    val availableSamples: Int
  ) : RecommendationOutcome

  data class IncompatibleData(
    val reason: String,
    val typesFound: Set<MeasurementType>
  ) : RecommendationOutcome

  data class Unavailable(val reason: String) : RecommendationOutcome
}
