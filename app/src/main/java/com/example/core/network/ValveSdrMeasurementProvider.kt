package com.example.core.network

import com.example.core.model.MeasurementCapability
import com.example.core.model.MeasurementConfidence
import com.example.core.model.MeasurementResult
import com.example.core.model.MeasurementSource
import com.example.core.model.MeasurementState
import com.example.core.model.MeasurementType
import com.example.core.model.RelayNetworkAvailability
import com.example.core.model.SdrPop
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Result returned by `ISteamNetworkingUtils::GetPingToDataCenter` equivalent.
 * [rttMs] is raw Steamworks integer (may be negative sentinel -1 / -2).
 */
data class RelayedPingSample(
  val rttMs: Int,
  val viaRelayPopId: String?
)

/**
 * Abstraction over the subset of Valve `ISteamNetworkingUtils` calls required for official
 * Steam Datagram Relay (SDR) latency measurements.
 *
 * Production standalone Android builds do NOT have access to Valve's proprietary Steamworks
 * SDR backbone via open-source `GameNetworkingSockets` alone; therefore the default bridge
 * is [UnavailableValveSdrNativeBridge]. Tests and any future authorized Steamworks runtime
 * can supply a real implementation.
 */
interface ValveSdrNativeBridge {
  val isAvailable: Boolean
  val unavailableReason: String

  fun initRelayNetworkAccess()
  fun getRelayNetworkStatus(): RelayNetworkAvailability
  fun checkPingDataUpToDate(maxAgeSeconds: Float): Boolean
  fun isPingMeasurementInProgress(): Boolean
  fun getPopCount(): Int
  fun getPopList(): List<String>
  fun getDirectPingToPop(popId: String): Int
  fun getPingToDataCenter(popId: String): RelayedPingSample
  fun shutdown()
}

/**
 * Honest default bridge for standalone Android builds without Steamworks SDK / partner access.
 */
class UnavailableValveSdrNativeBridge(
  override val unavailableReason: String = DEFAULT_REASON
) : ValveSdrNativeBridge {
  override val isAvailable: Boolean = false

  override fun initRelayNetworkAccess() = Unit
  override fun getRelayNetworkStatus(): RelayNetworkAvailability = RelayNetworkAvailability.CANNOT_TRY
  override fun checkPingDataUpToDate(maxAgeSeconds: Float): Boolean = false
  override fun isPingMeasurementInProgress(): Boolean = false
  override fun getPopCount(): Int = 0
  override fun getPopList(): List<String> = emptyList()
  override fun getDirectPingToPop(popId: String): Int = ValveSdrConstants.PING_UNKNOWN
  override fun getPingToDataCenter(popId: String): RelayedPingSample =
    RelayedPingSample(rttMs = ValveSdrConstants.PING_UNKNOWN, viaRelayPopId = null)

  override fun shutdown() = Unit

  companion object {
    const val DEFAULT_REASON =
      "Official Valve SDR RTT requires Steamworks SDK ISteamNetworkingUtils and Valve partner access. Standalone open-source GameNetworkingSockets on Android cannot measure Valve's production SDR relay network."
  }
}

/**
 * Production measurement provider for Valve Steam Datagram Relay (SDR) POPs.
 *
 * Enforces:
 * - Single-flight initialization via [Mutex] (never calls `InitRelayNetworkAccess()` redundantly).
 * - Explicit validation of POP ID format and membership in `GetPOPList()` (when available).
 * - Strict sentinel handling (`-1` Failed, `-2` Unknown, other negatives invalid).
 * - Strict separation between [MeasurementType.DIRECT_POP_RTT] and [MeasurementType.RELAYED_DATACENTER_RTT].
 * - Zero fabrication of jitter, packet loss, or stability score (left `null` when native API provides scalar RTT only).
 */
class ValveSdrMeasurementProvider(
  private val bridge: ValveSdrNativeBridge = UnavailableValveSdrNativeBridge(),
  private val maxPingAgeSeconds: Float = ValveSdrConstants.DEFAULT_MAX_PING_AGE_SECONDS
) : PopMeasurementProvider {

  private val initMutex = Mutex()
  @Volatile private var initCalled: Boolean = false
  @Volatile private var isShutDown: Boolean = false

  override val capability: MeasurementCapability
    get() = if (bridge.isAvailable && !isShutDown) {
      MeasurementCapability(
        available = true,
        supportedTypes = setOf(
          MeasurementType.DIRECT_POP_RTT,
          MeasurementType.RELAYED_DATACENTER_RTT
        ),
        status = mapAvailabilityToState(runCatching { bridge.getRelayNetworkStatus() }.getOrDefault(RelayNetworkAvailability.UNKNOWN)),
        reason = "Valve SDR native bridge ready"
      )
    } else {
      MeasurementCapability(
        available = false,
        supportedTypes = emptySet(),
        status = MeasurementState.UNAVAILABLE,
        reason = if (isShutDown) "Provider shut down" else bridge.unavailableReason
      )
    }

  override suspend fun initialize(): MeasurementState {
    currentCoroutineContext().ensureActive()
    if (!bridge.isAvailable || isShutDown) {
      return MeasurementState.UNAVAILABLE
    }
    return initMutex.withLock {
      currentCoroutineContext().ensureActive()
      try {
        if (!initCalled) {
          bridge.initRelayNetworkAccess()
          initCalled = true
        }
        mapAvailabilityToState(bridge.getRelayNetworkStatus())
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        MeasurementState.FAILED
      }
    }
  }

  override suspend fun getRelayNetworkStatus(): RelayNetworkAvailability {
    currentCoroutineContext().ensureActive()
    if (!bridge.isAvailable || isShutDown) return RelayNetworkAvailability.CANNOT_TRY
    return try {
      bridge.getRelayNetworkStatus()
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      RelayNetworkAvailability.FAILED
    }
  }

  override suspend fun isPingDataUpToDate(maxAgeSeconds: Float): Boolean {
    currentCoroutineContext().ensureActive()
    if (!bridge.isAvailable || isShutDown) return false
    return try {
      bridge.checkPingDataUpToDate(maxAgeSeconds)
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      false
    }
  }

  override suspend fun isMeasurementInProgress(): Boolean {
    currentCoroutineContext().ensureActive()
    if (!bridge.isAvailable || isShutDown) return false
    return try {
      bridge.isPingMeasurementInProgress()
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      false
    }
  }

  override suspend fun measureDirectPopRtt(
    popId: String,
    nowMillis: Long
  ): MeasurementResult = measureInternal(
    popId = popId,
    type = MeasurementType.DIRECT_POP_RTT,
    nowMillis = nowMillis
  )

  override suspend fun measureRelayedDataCenterRtt(
    popId: String,
    nowMillis: Long
  ): MeasurementResult = measureInternal(
    popId = popId,
    type = MeasurementType.RELAYED_DATACENTER_RTT,
    nowMillis = nowMillis
  )

  override suspend fun measurePop(
    pop: SdrPop,
    nowMillis: Long
  ): MeasurementResult = measureDirectPopRtt(popId = pop.id, nowMillis = nowMillis)

  override fun shutdown() {
    isShutDown = true
    if (bridge.isAvailable) {
      runCatching { bridge.shutdown() }
    }
  }

  private suspend fun measureInternal(
    popId: String,
    type: MeasurementType,
    nowMillis: Long
  ): MeasurementResult {
    currentCoroutineContext().ensureActive()
    val normalizedPopId = popId.trim().lowercase()

    if (!bridge.isAvailable || isShutDown) {
      return unavailableResult(
        popId = normalizedPopId,
        type = MeasurementType.UNAVAILABLE,
        nowMillis = nowMillis,
        reason = if (isShutDown) "Provider shut down" else bridge.unavailableReason
      )
    }

    if (!ValveSdrConstants.isValidPopId(normalizedPopId)) {
      return MeasurementResult(
        popId = normalizedPopId,
        type = type,
        source = MeasurementSource.VALVE_SDR_NATIVE,
        state = MeasurementState.INVALID_POP,
        rttMs = null,
        confidence = MeasurementConfidence.NONE,
        timestampMillis = nowMillis,
        errorMessage = "Invalid POP identifier format: '$popId'"
      )
    }

    val initState = initialize()
    currentCoroutineContext().ensureActive()

    if (initState == MeasurementState.UNAVAILABLE) {
      return unavailableResult(normalizedPopId, MeasurementType.UNAVAILABLE, nowMillis, bridge.unavailableReason)
    }

    if (initState == MeasurementState.INITIALIZING || isMeasurementInProgress()) {
      return MeasurementResult(
        popId = normalizedPopId,
        type = type,
        source = MeasurementSource.VALVE_SDR_NATIVE,
        state = MeasurementState.INITIALIZING,
        rttMs = null,
        confidence = MeasurementConfidence.NONE,
        timestampMillis = nowMillis,
        errorMessage = "Valve SDR relay network measurement is still in progress."
      )
    }

    if (initState == MeasurementState.FAILED) {
      return MeasurementResult(
        popId = normalizedPopId,
        type = type,
        source = MeasurementSource.VALVE_SDR_NATIVE,
        state = MeasurementState.FAILED,
        rttMs = null,
        confidence = MeasurementConfidence.NONE,
        timestampMillis = nowMillis,
        errorMessage = "Valve SDR relay network initialization failed."
      )
    }

    // Validate against known POP list if bridge reports one
    val knownPops = try {
      if (bridge.getPopCount() > 0) bridge.getPopList().map { it.trim().lowercase() }.toSet() else emptySet()
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      emptySet()
    }

    if (knownPops.isNotEmpty() && normalizedPopId !in knownPops) {
      return MeasurementResult(
        popId = normalizedPopId,
        type = type,
        source = MeasurementSource.VALVE_SDR_NATIVE,
        state = MeasurementState.UNKNOWN_POP,
        rttMs = null,
        confidence = MeasurementConfidence.NONE,
        timestampMillis = nowMillis,
        errorMessage = "POP '$normalizedPopId' is not present in the active SDR POP list."
      )
    }

    val upToDate = isPingDataUpToDate(maxPingAgeSeconds)
    if (!upToDate) {
      val stillInProgress = isMeasurementInProgress()
      return MeasurementResult(
        popId = normalizedPopId,
        type = type,
        source = MeasurementSource.VALVE_SDR_NATIVE,
        state = if (stillInProgress) MeasurementState.INITIALIZING else MeasurementState.STALE,
        rttMs = null,
        confidence = MeasurementConfidence.NONE,
        timestampMillis = nowMillis,
        errorMessage = if (stillInProgress) {
          "Refreshing stale SDR ping data."
        } else {
          "SDR ping data exceeded freshness window (${maxPingAgeSeconds.toInt()}s)."
        }
      )
    }

    return try {
      currentCoroutineContext().ensureActive()
      val (rawMs, viaRelay) = when (type) {
        MeasurementType.DIRECT_POP_RTT -> bridge.getDirectPingToPop(normalizedPopId) to null
        MeasurementType.RELAYED_DATACENTER_RTT -> {
          val sample = bridge.getPingToDataCenter(normalizedPopId)
          sample.rttMs to sample.viaRelayPopId?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        }
        else -> return unavailableResult(normalizedPopId, MeasurementType.UNAVAILABLE, nowMillis, "Unsupported measurement type: $type")
      }

      when (val decoded = ValveSdrConstants.decodePingSentinel(rawMs)) {
        is ValveSdrConstants.DecodedPing.Valid -> MeasurementResult(
          popId = normalizedPopId,
          type = type,
          source = MeasurementSource.VALVE_SDR_NATIVE,
          state = MeasurementState.SUCCESS,
          rttMs = decoded.rttMs,
          viaRelayPopId = viaRelay,
          // Scalar ISteamNetworkingUtils getters do not return jitter or packet loss.
          // Keep them null instead of fabricating 0.
          jitterMs = null,
          packetLossPercent = null,
          stabilityScore = null,
          sampleCount = 1,
          confidence = MeasurementConfidence.HIGH,
          timestampMillis = nowMillis
        )
        ValveSdrConstants.DecodedPing.Failed -> MeasurementResult(
          popId = normalizedPopId,
          type = type,
          source = MeasurementSource.VALVE_SDR_NATIVE,
          state = MeasurementState.FAILED,
          rttMs = null,
          viaRelayPopId = viaRelay,
          confidence = MeasurementConfidence.NONE,
          timestampMillis = nowMillis,
          errorMessage = "Valve SDR returned k_nSteamNetworkingPing_Failed (-1)."
        )
        ValveSdrConstants.DecodedPing.Unknown -> MeasurementResult(
          popId = normalizedPopId,
          type = type,
          source = MeasurementSource.VALVE_SDR_NATIVE,
          state = MeasurementState.INITIALIZING,
          rttMs = null,
          viaRelayPopId = viaRelay,
          confidence = MeasurementConfidence.NONE,
          timestampMillis = nowMillis,
          errorMessage = "Valve SDR returned k_nSteamNetworkingPing_Unknown (-2)."
        )
        is ValveSdrConstants.DecodedPing.InvalidNegative -> MeasurementResult(
          popId = normalizedPopId,
          type = type,
          source = MeasurementSource.VALVE_SDR_NATIVE,
          state = MeasurementState.FAILED,
          rttMs = null,
          viaRelayPopId = viaRelay,
          confidence = MeasurementConfidence.NONE,
          timestampMillis = nowMillis,
          errorMessage = "Valve SDR returned unexpected negative RTT value: ${decoded.rawValue}."
        )
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      MeasurementResult(
        popId = normalizedPopId,
        type = type,
        source = MeasurementSource.VALVE_SDR_NATIVE,
        state = MeasurementState.FAILED,
        rttMs = null,
        confidence = MeasurementConfidence.NONE,
        timestampMillis = nowMillis,
        errorMessage = e.message ?: "Unexpected native SDR measurement error."
      )
    }
  }

  private fun unavailableResult(
    popId: String,
    type: MeasurementType,
    nowMillis: Long,
    reason: String
  ): MeasurementResult = MeasurementResult(
    popId = popId,
    type = type,
    source = MeasurementSource.NONE,
    state = MeasurementState.UNAVAILABLE,
    rttMs = null,
    jitterMs = null,
    packetLossPercent = null,
    stabilityScore = null,
    confidence = MeasurementConfidence.NONE,
    timestampMillis = nowMillis,
    errorMessage = reason
  )

  private fun mapAvailabilityToState(availability: RelayNetworkAvailability): MeasurementState =
    when (availability) {
      RelayNetworkAvailability.CURRENT -> MeasurementState.SUCCESS
      RelayNetworkAvailability.ATTEMPTING,
      RelayNetworkAvailability.WAITING,
      RelayNetworkAvailability.RETRYING,
      RelayNetworkAvailability.NEVER_TRIED -> MeasurementState.INITIALIZING
      RelayNetworkAvailability.PREVIOUSLY -> MeasurementState.STALE
      RelayNetworkAvailability.FAILED -> MeasurementState.FAILED
      RelayNetworkAvailability.CANNOT_TRY,
      RelayNetworkAvailability.UNKNOWN -> MeasurementState.UNAVAILABLE
    }
}
