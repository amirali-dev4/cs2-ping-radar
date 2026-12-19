package com.example.core.network

import com.example.core.model.MeasurementCapability
import com.example.core.model.MeasurementConfidence
import com.example.core.model.MeasurementProvenance
import com.example.core.model.MeasurementResult
import com.example.core.model.MeasurementSource
import com.example.core.model.MeasurementState
import com.example.core.model.MeasurementType
import com.example.core.model.RelayNetworkAvailability
import com.example.core.model.SdrPop
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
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
 * Lifecycle & integrity guarantees (aligned with Valve `ISteamNetworkingUtils` docs):
 * - Single-flight initialization via [Mutex] (`InitRelayNetworkAccess()` called at most once).
 * - Scan-level ping freshness via [ensurePingDataFresh]: invokes `CheckPingDataUpToDate()` at most
 *   once per user-triggered scan, skips calling it if a measurement is already running, and waits
 *   with a bounded timeout (~10s documented duration) while respecting coroutine cancellation.
 * - Ordinary per-POP reads ([measureDirectPopRtt] / [measureRelayedDataCenterRtt]) NEVER call
 *   `CheckPingDataUpToDate()` and NEVER return [MeasurementState.SUCCESS] on stale/refreshing data.
 * - Advertises `supportsTimeSeriesSampling = false` because scalar SDR getters do not emit
 *   independent packet samples suitable for deriving jitter, P95, packet loss, or stability score.
 * - Reports `sampleCount = null` and freshness-based [MeasurementConfidence] (`MEDIUM` / `LOW`,
 *   never `HIGH`) for scalar API readings.
 */
class ValveSdrMeasurementProvider(
  private val bridge: ValveSdrNativeBridge = UnavailableValveSdrNativeBridge(),
  private val maxPingAgeSeconds: Float = ValveSdrConstants.DEFAULT_MAX_PING_AGE_SECONDS,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
  private val sessionPrefix: String = UUID.randomUUID().toString().replace("-", "").take(12)
) : PopMeasurementProvider {

  private val initMutex = Mutex()
  private val refreshMutex = Mutex()
  private val generationSequence = AtomicLong(0L)

  @Volatile private var initCalled: Boolean = false
  @Volatile private var isShutDown: Boolean = false
  @Volatile private var pingDataVerifiedFresh: Boolean = false
  @Volatile private var verifiedFreshAtMs: Long? = null
  @Volatile private var refreshCompletedAtMs: Long? = null
  @Volatile private var currentGenerationId: String? = null
  @Volatile private var currentProvenance: MeasurementProvenance = MeasurementProvenance.UNKNOWN
  @Volatile private var verifiedMaxAgeMs: Long = (maxPingAgeSeconds * 1000f).toLong().coerceAtLeast(1L)

  override val capability: MeasurementCapability
    get() = if (bridge.isAvailable && !isShutDown) {
      MeasurementCapability(
        available = true,
        supportedTypes = setOf(
          MeasurementType.DIRECT_POP_RTT,
          MeasurementType.RELAYED_DATACENTER_RTT
        ),
        status = mapAvailabilityToState(
          runCatching { bridge.getRelayNetworkStatus() }.getOrDefault(RelayNetworkAvailability.UNKNOWN)
        ),
        reason = "Valve SDR native bridge ready (scalar RTT getters; no independent time-series sampling)",
        supportsTimeSeriesSampling = false
      )
    } else {
      MeasurementCapability(
        available = false,
        supportedTypes = emptySet(),
        status = MeasurementState.UNAVAILABLE,
        reason = if (isShutDown) "Provider shut down" else bridge.unavailableReason,
        supportsTimeSeriesSampling = false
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

  override suspend fun ensurePingDataFresh(
    maxAgeSeconds: Float,
    timeoutMs: Long,
    pollIntervalMs: Long
  ): MeasurementState {
    currentCoroutineContext().ensureActive()
    if (!bridge.isAvailable || isShutDown) {
      markNotFresh()
      return MeasurementState.UNAVAILABLE
    }

    val safeMaxAgeMs = (maxAgeSeconds * 1000f).toLong().coerceAtLeast(1L)
    val safePollMs = pollIntervalMs.coerceAtLeast(1L)
    val safeTimeoutMs = timeoutMs.coerceAtLeast(0L)

    return refreshMutex.withLock {
      currentCoroutineContext().ensureActive()
      val initState = initialize()
      currentCoroutineContext().ensureActive()

      when (initState) {
        MeasurementState.UNAVAILABLE -> {
          markNotFresh()
          return@withLock MeasurementState.UNAVAILABLE
        }
        MeasurementState.FAILED -> {
          markNotFresh()
          return@withLock MeasurementState.FAILED
        }
        else -> Unit
      }

      // If a measurement cycle is already running, wait for it without calling
      // CheckPingDataUpToDate() unnecessarily (Valve recommends avoiding redundant calls).
      val alreadyRunning = isMeasurementInProgress()
      if (alreadyRunning) {
        markNotFresh()
        return@withLock awaitMeasurementCompletion(safeMaxAgeMs, safeTimeoutMs, safePollMs)
      }

      // Otherwise perform at most ONE explicit CheckPingDataUpToDate() call for this scan.
      val upToDate = try {
        bridge.checkPingDataUpToDate(maxAgeSeconds)
      } catch (e: CancellationException) {
        markNotFresh()
        throw e
      } catch (_: Exception) {
        markNotFresh()
        return@withLock MeasurementState.FAILED
      }

      if (upToDate) {
        val status = getRelayNetworkStatus()
        return@withLock when (status) {
          RelayNetworkAvailability.CURRENT -> {
            // CheckPingDataUpToDate() == true verifies existing cached data met maxAgeSeconds.
            // It does NOT prove a new measurement occurred, so never mint a new generation ID.
            markCacheVerifiedFresh(safeMaxAgeMs)
            MeasurementState.SUCCESS
          }
          RelayNetworkAvailability.FAILED -> {
            markNotFresh()
            MeasurementState.FAILED
          }
          RelayNetworkAvailability.CANNOT_TRY,
          RelayNetworkAvailability.UNKNOWN -> {
            markNotFresh()
            MeasurementState.UNAVAILABLE
          }
          else -> {
            markNotFresh()
            MeasurementState.INITIALIZING
          }
        }
      }

      // CheckPingDataUpToDate() returned false: if Valve started a refresh, wait with bounded timeout.
      markNotFresh()
      if (!isMeasurementInProgress()) {
        return@withLock MeasurementState.STALE
      }
      awaitMeasurementCompletion(safeMaxAgeMs, safeTimeoutMs, safePollMs)
    }
  }

  private suspend fun awaitMeasurementCompletion(
    maxAgeMs: Long,
    timeoutMs: Long,
    pollIntervalMs: Long
  ): MeasurementState {
    val startClock = clockMs()
    var waitedMs = 0L

    while (waitedMs < timeoutMs && (clockMs() - startClock) < timeoutMs) {
      currentCoroutineContext().ensureActive()
      delay(pollIntervalMs)
      waitedMs += pollIntervalMs
      currentCoroutineContext().ensureActive()

      if (!isMeasurementInProgress()) {
        val status = getRelayNetworkStatus()
        return when (status) {
          RelayNetworkAvailability.CURRENT -> {
            // Observed an active refresh cycle transition from in-progress to completed.
            markVerifiedRefreshCompleted(maxAgeMs)
            MeasurementState.SUCCESS
          }
          RelayNetworkAvailability.FAILED -> {
            markNotFresh()
            MeasurementState.FAILED
          }
          RelayNetworkAvailability.CANNOT_TRY,
          RelayNetworkAvailability.UNKNOWN -> {
            markNotFresh()
            MeasurementState.UNAVAILABLE
          }
          else -> {
            markNotFresh()
            MeasurementState.STALE
          }
        }
      }
    }

    // Timeout elapsed while measurement is still running — never return SUCCESS with old data.
    markNotFresh()
    return MeasurementState.INITIALIZING
  }

  private fun markVerifiedRefreshCompleted(maxAgeMs: Long) {
    val now = clockMs()
    val nextId = "${sessionPrefix}-g${generationSequence.incrementAndGet()}"
    pingDataVerifiedFresh = true
    verifiedFreshAtMs = now
    refreshCompletedAtMs = now
    currentGenerationId = nextId
    currentProvenance = MeasurementProvenance.VERIFIED_REFRESH_GENERATION
    verifiedMaxAgeMs = maxAgeMs
  }

  private fun markCacheVerifiedFresh(maxAgeMs: Long) {
    val now = clockMs()
    val prevCompletedAt = refreshCompletedAtMs
    val prevGenerationStillWithinWindow = prevCompletedAt != null &&
      currentGenerationId != null &&
      (now - prevCompletedAt) in 0L..maxAgeMs
    if (!prevGenerationStillWithinWindow) {
      // Cannot establish whether cached data came from an earlier observed refresh or an unseen
      // background refresh by Steam; clear generation metadata instead of fabricating one.
      refreshCompletedAtMs = null
      currentGenerationId = null
    }
    pingDataVerifiedFresh = true
    verifiedFreshAtMs = now
    currentProvenance = MeasurementProvenance.CACHE_FRESHNESS_VERIFIED
    verifiedMaxAgeMs = maxAgeMs
  }

  private fun markNotFresh() {
    pingDataVerifiedFresh = false
    verifiedFreshAtMs = null
    refreshCompletedAtMs = null
    currentGenerationId = null
    currentProvenance = MeasurementProvenance.UNKNOWN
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
    markNotFresh()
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

    // Per-POP reads NEVER call CheckPingDataUpToDate().
    // Freshness must be verified once per scan via ensurePingDataFresh().
    val freshAt = verifiedFreshAtMs
    val readNow = clockMs()
    val rawAgeMs = if (freshAt != null) readNow - freshAt else Long.MAX_VALUE
    if (!pingDataVerifiedFresh || freshAt == null || rawAgeMs < 0L || rawAgeMs > verifiedMaxAgeMs) {
      if (rawAgeMs > verifiedMaxAgeMs || rawAgeMs < 0L) {
        markNotFresh()
      }
      val stillInProgress = isMeasurementInProgress()
      return MeasurementResult(
        popId = normalizedPopId,
        type = type,
        source = MeasurementSource.VALVE_SDR_NATIVE,
        state = if (stillInProgress) MeasurementState.INITIALIZING else MeasurementState.STALE,
        rttMs = null,
        confidence = MeasurementConfidence.NONE,
        timestampMillis = nowMillis,
        readAtMs = readNow,
        freshnessVerifiedAtMs = null,
        refreshCompletedAtMs = null,
        measurementGenerationId = null,
        provenance = MeasurementProvenance.UNKNOWN,
        errorMessage = if (stillInProgress) {
          "Refreshing stale SDR ping data."
        } else {
          "SDR ping data freshness has not been verified within ${(verifiedMaxAgeMs / 1000L)}s. Call ensurePingDataFresh() once per scan."
        }
      )
    }
    val ageMs = rawAgeMs
    val capturedFreshAt = freshAt
    val capturedCompletedAt = refreshCompletedAtMs
    val capturedGenerationId = currentGenerationId
    val capturedProvenance = currentProvenance

    return try {
      currentCoroutineContext().ensureActive()
      val (rawMs, viaRelay) = when (type) {
        MeasurementType.DIRECT_POP_RTT -> bridge.getDirectPingToPop(normalizedPopId) to null
        MeasurementType.RELAYED_DATACENTER_RTT -> {
          val sample = bridge.getPingToDataCenter(normalizedPopId)
          sample.rttMs to sample.viaRelayPopId?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        }
        else -> return unavailableResult(
          normalizedPopId,
          MeasurementType.UNAVAILABLE,
          nowMillis,
          "Unsupported measurement type: $type"
        )
      }

      when (val decoded = ValveSdrConstants.decodePingSentinel(rawMs)) {
        is ValveSdrConstants.DecodedPing.Valid -> MeasurementResult(
          popId = normalizedPopId,
          type = type,
          source = MeasurementSource.VALVE_SDR_NATIVE,
          state = MeasurementState.SUCCESS,
          rttMs = decoded.rttMs,
          viaRelayPopId = viaRelay,
          // Scalar ISteamNetworkingUtils getters do not return jitter, packet loss, or sample counts.
          // Keep them null instead of fabricating 0 or 1.
          jitterMs = null,
          packetLossPercent = null,
          stabilityScore = null,
          sampleCount = null,
          confidence = PingEngine.computeConfidence(
            type = type,
            state = MeasurementState.SUCCESS,
            sampleCount = null,
            ageMillis = ageMs,
            maxFreshAgeMillis = verifiedMaxAgeMs,
            isLegacy = false
          ),
          timestampMillis = nowMillis,
          readAtMs = readNow,
          freshnessVerifiedAtMs = capturedFreshAt,
          refreshCompletedAtMs = capturedCompletedAt,
          measurementGenerationId = capturedGenerationId,
          provenance = capturedProvenance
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
    sampleCount = null,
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
