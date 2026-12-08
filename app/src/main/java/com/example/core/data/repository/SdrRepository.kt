package com.example.core.data.repository

import android.util.Log
import com.example.core.data.local.CachedPingEntity
import com.example.core.data.local.PingHistoryEntity
import com.example.core.data.local.RadarDao
import com.example.core.data.local.RouteSnapshotEntity
import com.example.core.data.local.SdrPopEntity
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
 * Single source of truth for official Valve Steam Datagram Relay (SDR) POPs,
 * Room-cached POP configurations, UDP ping results, and 24-hour ping history.
 */
class SdrRepository(
  private val dao: RadarDao,
  private val api: ValveSdrApi = SdrNetworkModule.api,
  private val pingEngine: PingEngine = PingEngine()
) {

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

  fun observeAll24hHistoryEntities(): Flow<List<PingHistoryEntity>> {
    val cutoff = System.currentTimeMillis() - TWENTY_FOUR_HOURS_MS
    return dao.observeAll24hHistory(cutoff)
  }

  fun observeRouteSnapshots(): Flow<List<RouteSnapshot>> =
    dao.observeRouteSnapshots().map { list -> list.map { it.toDomain() } }

  /**
   * Fetches official Valve SDR configuration from Steam API and caches POPs in Room.
   * When [forceRemote] is false, skips network fetch if Room already holds cached POPs.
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

      runCatching {
        Log.d(TAG, "GetSDRConfig rawJson length=${rawJson.length}, preview=${rawJson.take(1500)}")
      }

      val pops = try {
        SdrPopMapper.mapRawJson(rawJson)
      } catch (e: Exception) {
        runCatching { Log.e(TAG, "SdrPopMapper.mapRawJson failed", e) }
        return@withContext Result.failure(e)
      }

      if (pops.isEmpty()) {
        runCatching {
          Log.e(TAG, "GetSDRConfig parsed 0 POPs. Raw preview: ${rawJson.take(1000)}")
        }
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

  suspend fun probeSinglePop(pop: SdrPop): PingResult {
    val result = pingEngine.probePop(pop)
    persistResult(result)
    return result
  }

  fun scanPops(pops: List<SdrPop>): Flow<ScanEvent> {
    return pingEngine.scanAll(pops).onEach { event ->
      if (event is ScanEvent.PopCompleted) {
        persistResult(event.result)
      }
    }
  }

  private suspend fun persistResult(result: PingResult) {
    dao.upsertCachedPing(CachedPingEntity.fromDomain(result))
    dao.insertHistoryPoint(
      PingHistoryEntity(
        popId = result.popId,
        timestampMillis = result.lastTestedAt,
        pingMs = result.avgPingMs,
        jitterMs = result.jitterMs,
        packetLossPercent = result.packetLossPercent
      )
    )
    dao.pruneHistoryOlderThan(System.currentTimeMillis() - TWENTY_FOUR_HOURS_MS)
  }

  fun runLiveStressTest(pop: SdrPop): Flow<StressTestUiState> =
    pingEngine.runLiveStressTest(pop)

  suspend fun saveRouteSnapshot(
    tagName: String,
    preset: RouteTagPreset,
    pops: List<SdrPopWithPing>
  ): Long? = withContext(Dispatchers.IO) {
    val tested = pops.filter { it.pingResult != null }
    if (tested.isEmpty()) return@withContext null

    val metrics = tested.map { item ->
      val ping = item.pingResult!!
      RoutePopMetric(
        popId = item.pop.id,
        titleEn = item.pop.localizedDisplayTitle(isPersian = false),
        titleFa = item.pop.localizedDisplayTitle(isPersian = true),
        flag = item.pop.flag,
        avgPingMs = ping.avgPingMs,
        jitterMs = ping.jitterMs,
        packetLossPercent = ping.packetLossPercent,
        stabilityScore = ping.stabilityScore
      )
    }

    val reachable = metrics.filter { it.avgPingMs != null }.sortedBy { it.avgPingMs }
    val best = reachable.firstOrNull() ?: metrics.first()
    val top5Avg = if (reachable.isNotEmpty()) {
      reachable.take(5).mapNotNull { it.avgPingMs }.average().roundToInt()
    } else {
      null
    }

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
      metricsEncoded = RouteSnapshotEntity.encodeMetrics(metrics)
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
