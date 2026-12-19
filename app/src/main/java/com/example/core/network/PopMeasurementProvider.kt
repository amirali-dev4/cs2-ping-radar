package com.example.core.network

import com.example.core.model.MeasurementCapability
import com.example.core.model.MeasurementResult
import com.example.core.model.MeasurementState
import com.example.core.model.RelayNetworkAvailability
import com.example.core.model.SdrPop

/**
 * Constants aligned with Valve's Steamworks SDK (`steamnetworkingtypes.h` / `isteamnetworkingutils.h`).
 */
object ValveSdrConstants {
  /** `k_nSteamNetworkingPing_Failed`: ping measurement failed due to a networking error/timeout. */
  const val PING_FAILED = -1

  /** `k_nSteamNetworkingPing_Unknown`: ping could not be determined (not yet initialized, unknown route, etc.). */
  const val PING_UNKNOWN = -2

  /** Recommended cache freshness window when checking ping data age (5 minutes). */
  const val DEFAULT_MAX_PING_AGE_SECONDS = 300f

  /** Documented Valve ISteamNetworkingUtils ping measurement duration (~10 seconds). */
  const val DEFAULT_REFRESH_TIMEOUT_MS = 10_000L

  /** Polling interval while waiting for an active ping measurement to complete. */
  const val DEFAULT_REFRESH_POLL_INTERVAL_MS = 250L

  /** Maximum time to wait for relay initialization when explicitly triggered. */
  const val DEFAULT_INIT_TIMEOUT_MS = 12_000L

  /** Valve POP ID codes are short lowercase alphanumeric identifiers (e.g. `fra`, `dxb`, `sto2`, `iad`). */
  private val POP_ID_REGEX = Regex("^[a-z0-9]{2,8}$")

  fun isValidPopId(popId: String): Boolean = POP_ID_REGEX.matches(popId.trim().lowercase())

  sealed interface DecodedPing {
    data class Valid(val rttMs: Int) : DecodedPing
    data object Failed : DecodedPing
    data object Unknown : DecodedPing
    data class InvalidNegative(val rawValue: Int) : DecodedPing
  }

  /**
   * Decodes raw millisecond values returned by `ISteamNetworkingUtils::GetDirectPingToPOP`
   * and `ISteamNetworkingUtils::GetPingToDataCenter`. Never converts sentinels to `0`.
   */
  fun decodePingSentinel(rawMs: Int): DecodedPing = when {
    rawMs >= 0 -> DecodedPing.Valid(rawMs)
    rawMs == PING_FAILED -> DecodedPing.Failed
    rawMs == PING_UNKNOWN -> DecodedPing.Unknown
    else -> DecodedPing.InvalidNegative(rawMs)
  }
}

/**
 * Clean abstraction for POP latency measurement providers.
 *
 * Implementations MUST:
 * - Clearly advertise their real [capability] (never claim availability or time-series sampling when unsupported).
 * - Manage ping-data freshness at scan level via [ensurePingDataFresh] (calling `CheckPingDataUpToDate()`
 *   at most once per scan) rather than inside ordinary per-POP reads.
 * - Explicitly tag returned [MeasurementResult]s with their exact [com.example.core.model.MeasurementType].
 * - Never fabricate RTT, sample count, jitter, packet loss, or stability score as `0`/`1` when unavailable.
 * - Handle cancellation cleanly without leaking resources.
 */
interface PopMeasurementProvider {
  val capability: MeasurementCapability

  suspend fun initialize(): MeasurementState

  suspend fun getRelayNetworkStatus(): RelayNetworkAvailability

  suspend fun isPingDataUpToDate(
    maxAgeSeconds: Float = ValveSdrConstants.DEFAULT_MAX_PING_AGE_SECONDS
  ): Boolean

  suspend fun isMeasurementInProgress(): Boolean

  /**
   * Scan-level freshness management.
   *
   * Must be invoked at most once per user-triggered scan before calling per-POP reads.
   * Returns [MeasurementState.SUCCESS] ONLY when ping data is confirmed fresh or an active refresh
   * completed with [RelayNetworkAvailability.CURRENT]. Never returns [MeasurementState.SUCCESS]
   * using stale, refreshing, timed-out, or unavailable data.
   */
  suspend fun ensurePingDataFresh(
    maxAgeSeconds: Float = ValveSdrConstants.DEFAULT_MAX_PING_AGE_SECONDS,
    timeoutMs: Long = ValveSdrConstants.DEFAULT_REFRESH_TIMEOUT_MS,
    pollIntervalMs: Long = ValveSdrConstants.DEFAULT_REFRESH_POLL_INTERVAL_MS
  ): MeasurementState

  /**
   * Direct client-to-POP RTT read (e.g., `ISteamNetworkingUtils::GetDirectPingToPOP`).
   * MUST NOT call `CheckPingDataUpToDate()`.
   */
  suspend fun measureDirectPopRtt(
    popId: String,
    nowMillis: Long = System.currentTimeMillis()
  ): MeasurementResult

  /**
   * Relayed end-to-end datacenter RTT read (e.g., `ISteamNetworkingUtils::GetPingToDataCenter`).
   * MUST NOT call `CheckPingDataUpToDate()`.
   */
  suspend fun measureRelayedDataCenterRtt(
    popId: String,
    nowMillis: Long = System.currentTimeMillis()
  ): MeasurementResult

  /**
   * Reads the specified [pop] using the provider's best supported valid method.
   * MUST NOT trigger an implicit scan-wide refresh.
   */
  suspend fun measurePop(
    pop: SdrPop,
    nowMillis: Long = System.currentTimeMillis()
  ): MeasurementResult

  fun shutdown()
}
