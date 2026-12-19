package com.example.core.data.repository

import android.util.Log
import com.example.core.data.local.CachedPingEntity
import com.example.core.data.local.PingHistoryEntity
import com.example.core.data.local.RadarDao
import com.example.core.data.local.RouteSnapshotEntity
import com.example.core.data.local.SdrPopEntity
import com.example.core.model.MeasurementCapability
import com.example.core.model.MeasurementProvenance
import com.example.core.model.MeasurementState
import com.example.core.model.MeasurementType
import com.example.core.model.PingHistoryPoint
import com.example.core.model.PingResult
import com.example.core.model.RoutePopMetric
import com.example.core.model.RouteSnapshot
import com.example.core.model.RouteTagPreset
import com.example.core.model.SdrPop
import com.example.core.model.SdrPopWithPing
import com.example.core.model.StressTestUiState
import com.example.core.network.PingEngine
import com.example.core.network.ScanEvent
import com.example.core.network.SdrNetworkModule
import com.example.core.network.SdrPopMapper
import com.example.core.network.ValveSdrApi
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.withContext

/**
 * Single source of truth for official Valve Steam Datagram Relay (SDR) POP metadata
 * (`GetSDRConfig`), typed measurement results, and Room-cached history.
 *
 * Legacy pre-refactor A2S rows remain clearly tagged (`isLegacy = true`) and are strictly
 * excluded from official SDR history queries consumed by `SmartServerAdvisor`.
 */
class SdrRepository(
  private val dao: RadarDao,
  private val api: ValveSdrApi = SdrNetworkModule.api,
  private val pingEngine: PingEngine = PingEngine()
) {

  val measurementCapability: MeasurementCapability
    get() = pingEngine.capability

  fun observeSdrPops(): Flow<List<SdrPop>> =
    dao.observeSdrPops().map { entities -> entities.map { it.toDomain() } }

  fun observeCachedPings(): Flow<Map<String, PingResult>> =
    dao.observeCachedPings().map { list ->
      list.associate { it.popId to it.toDomain() }
    }

  fun observe24hHistory(popId: String): Flow<List<PingHistoryPoint>> {
    val cutoff = System.currentTimeMillis() - TWENTY_FOUR_HOURS_MS
    return dao.observeHistoryForPop(popId, cutoff).map { list ->
      list.map { it.toDomain() }
    }
  }

  fun observeOfficial24hHistoryEntities(): Flow<List<PingHistoryEntity>> {
    val cutoff = System.currentTimeMillis() - TWENTY_FOUR_HOURS_MS
    return dao.observeOfficial24hHistory(cutoff)
  }

  fun observeAll24hHistoryEntities(): Flow<List<PingHistoryEntity>> {
    val cutoff = System.currentTimeMillis() - TWENTY_FOUR_HOURS_MS
    return dao.observeAll24hHistory(cutoff)
  }

  fun observeRouteSnapshots(): Flow<List<RouteSnapshot>> =
    dao.observeRouteSnapshots().map { list -> list.map { it.toDomain() } }

  /**
   * Fetches official Valve SDR configuration metadata from Steam API and caches POPs in Room.
   * Note: `GetSDRConfig` provides POP metadata and relay lists — it does NOT measure RTT.
   */
  suspend fun syncSdrConfigIfNeeded(forceRemote: Boolean): Result<Int> = withContext(Dispatchers.IO) {
    if (!forceRemote && dao.countSdrPops() > 0) {
      return@withContext Result.success(dao.countSdrPops())
    }
    return@withContext try {
      val response = api.getSdrConfigRaw()
      val httpCode = response.code()
      runCatching { Log.d(TAG, "GetSDRConfig HTTP status=$httpCode successful=${response.isSuccessful}") }

      if (!response.isSuccessful) {
        val errBody = runCatching { response.errorBody()?.string() }.getOrNull().orEmpty()
        runCatching {
          Log.e(TAG, "GetSDRConfig HTTP error $httpCode: ${errBody.take(1500)}")
        }
        return@withContext Result.failure(
          IllegalStateException("Steam API returned HTTP $httpCode")
        )
      }

      val rawJson = try {
        response.body()?.string().orEmpty()
      } catch (e: Exception) {
        runCatching { Log.e(TAG, "Failed reading GetSDRConfig response body", e) }
        return@withContext Result.failure(e)
      }

      val pops = try {
        SdrPopMapper.mapRawJson(rawJson)
      } catch (e: Exception) {
        runCatching { Log.e(TAG, "SdrPopMapper.mapRawJson failed", e) }
        return@withContext Result.failure(e)
      }

      if (pops.isEmpty()) {
        Result.failure(IllegalStateException("Empty SDR POP list from Steam API"))
      } else {
        val now = System.currentTimeMillis()
        dao.replaceSdrPops(pops.map { SdrPopEntity.fromDomain(it, now) })
        runCatching { Log.d(TAG, "Cached ${pops.size} Valve SDR POPs into Room") }
        Result.success(pops.size)
      }
    } catch (e: Exception) {
      runCatching { Log.e(TAG, "GetSDRConfig network/parse exception", e) }
      Result.failure(e)
    }
  }

  suspend fun probeSinglePop(pop: SdrPop, refreshIfNeeded: Boolean = false): PingResult {
    val result = pingEngine.probePop(pop, refreshIfNeeded = refreshIfNeeded)
    persistResultIfMeasured(result)
    return result
  }

  fun scanPops(pops: List<SdrPop>): Flow<ScanEvent> {
    return pingEngine.scanAll(pops).onEach { event ->
      if (event is ScanEvent.PopCompleted) {
        persistResultIfMeasured(event.result)
      }
    }
  }

  /**
   * Never pollutes Room cache or history with UNAVAILABLE or INITIALIZING placeholder results.
   *
   * History rows are appended ONLY for genuinely observed refresh generations
   * ([MeasurementProvenance.VERIFIED_REFRESH_GENERATION] with a non-blank `measurementGenerationId`).
   * Cache-only verifications (`CheckPingDataUpToDate() == true`) and unknown provenance update
   * `cached_pings` metadata without creating duplicate or inflated history rows.
   */
  private suspend fun persistResultIfMeasured(result: PingResult) {
    if (result.measurementState == MeasurementState.UNAVAILABLE ||
      result.measurementState == MeasurementState.INITIALIZING
    ) {
      return
    }
    dao.upsertCachedPing(CachedPingEntity.fromDomain(result))
    val generationId = result.measurementGenerationId?.takeIf { it.isNotBlank() }
    if (result.measurementState == MeasurementState.SUCCESS &&
      !result.isLegacy &&
      result.provenance == MeasurementProvenance.VERIFIED_REFRESH_GENERATION &&
      generationId != null
    ) {
      val insertedRowId = dao.insertHistoryPoint(
        PingHistoryEntity(
          popId = result.popId,
          timestampMillis = result.lastTestedAt,
          pingMs = result.avgPingMs,
          jitterMs = result.jitterMs,
          packetLossPercent = result.packetLossPercent,
          measurementType = result.measurementType.name,
          measurementSource = result.measurementSource.name,
          measurementState = result.measurementState.name,
          viaRelayPopId = result.viaRelayPopId,
          confidence = result.confidence.name,
          isLegacy = result.isLegacy,
          readAtMs = result.readAtMs,
          freshnessVerifiedAtMs = result.freshnessVerifiedAtMs,
          refreshCompletedAtMs = result.refreshCompletedAtMs,
          measurementGenerationId = generationId,
          provenance = result.provenance.name
        )
      )
      if (insertedRowId != -1L) {
        dao.pruneHistoryOlderThan(System.currentTimeMillis() - TWENTY_FOUR_HOURS_MS)
      }
    }
  }

  fun runLiveStressTest(pop: SdrPop): Flow<StressTestUiState> =
    pingEngine.runLiveStressTest(pop)

  /**
   * Saves a route snapshot ONLY from valid, non-legacy, compatible measurement results.
   */
  suspend fun saveRouteSnapshot(
    tagName: String,
    preset: RouteTagPreset,
    pops: List<SdrPopWithPing>
  ): Long? = withContext(Dispatchers.IO) {
    val validTested = pops.filter { it.pingResult?.hasValidRtt == true }
    if (validTested.isEmpty()) return@withContext null

    val dominantType = validTested
      .groupingBy { it.pingResult!!.measurementType }
      .eachCount()
      .maxByOrNull { it.value }
      ?.key ?: MeasurementType.UNAVAILABLE

    val compatibleTested = validTested.filter { it.pingResult!!.measurementType == dominantType }
    if (compatibleTested.isEmpty()) return@withContext null

    val metrics = compatibleTested.map { item ->
      val ping = item.pingResult!!
      RoutePopMetric(
        popId = item.pop.id,
        titleEn = item.pop.localizedDisplayTitle(isPersian = false),
        titleFa = item.pop.localizedDisplayTitle(isPersian = true),
        flag = item.pop.flag,
        avgPingMs = ping.avgPingMs,
        jitterMs = ping.jitterMs,
        packetLossPercent = ping.packetLossPercent,
        stabilityScore = ping.stabilityScore,
        measurementType = ping.measurementType,
        viaRelayPopId = ping.viaRelayPopId,
        isLegacy = false
      )
    }

    val reachable = metrics.filter { it.avgPingMs != null }.sortedBy { it.avgPingMs }
    val best = reachable.firstOrNull() ?: return@withContext null
    val top5Avg = reachable.take(5).mapNotNull { it.avgPingMs }.average().roundToInt()

    val entity = RouteSnapshotEntity(
      tagName = tagName.trim(),
      presetCode = preset.code,
      createdAtMillis = System.currentTimeMillis(),
      bestPopId = best.popId,
      bestPopTitle = best.titleEn,
      bestPopTitleFa = best.titleFa,
      bestPopFlag = best.flag,
      bestPingMs = best.avgPingMs,
      avgTop5PingMs = top5Avg,
      reachableCount = reachable.size,
      metricsEncoded = RouteSnapshotEntity.encodeMetrics(metrics),
      measurementType = dominantType.name,
      isLegacy = false
    )
    dao.insertRouteSnapshot(entity)
  }

  suspend fun deleteRouteSnapshot(id: Long) = withContext(Dispatchers.IO) {
    dao.deleteRouteSnapshotById(id)
  }

  suspend fun clearPingCacheAndHistory() {
    dao.clearCachedPings()
    dao.clearAllHistory()
  }

  companion object {
    private const val TAG = "SdrRepository"
    const val TWENTY_FOUR_HOURS_MS = 24L * 60L * 60L * 1000L
  }
}
