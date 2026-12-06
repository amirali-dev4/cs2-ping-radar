package com.example.core.data.repository

import com.example.core.data.local.CachedPingEntity
import com.example.core.data.local.PingHistoryEntity
import com.example.core.data.local.RadarDao
import com.example.core.data.local.SdrPopEntity
import com.example.core.model.PingHistoryPoint
import com.example.core.model.PingResult
import com.example.core.model.SdrPop
import com.example.core.network.PingEngine
import com.example.core.network.ScanEvent
import com.example.core.network.SdrNetworkModule
import com.example.core.network.SdrPopMapper
import com.example.core.network.ValveSdrApi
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

  /**
   * Fetches official Valve SDR configuration from Steam API and caches POPs in Room.
   * When [forceRemote] is false, skips network fetch if Room already holds cached POPs.
   */
  suspend fun syncSdrConfigIfNeeded(forceRemote: Boolean): Result<Int> = withContext(Dispatchers.IO) {
    if (!forceRemote && dao.countSdrPops() > 0) {
      return@withContext Result.success(dao.countSdrPops())
    }
    return@withContext try {
      val response = api.getSdrConfig()
      val pops = SdrPopMapper.mapResponse(response)
      if (pops.isEmpty()) {
        Result.failure(IllegalStateException("Empty SDR POP list from Steam API"))
      } else {
        val now = System.currentTimeMillis()
        dao.replaceSdrPops(pops.map { SdrPopEntity.fromDomain(it, now) })
        Result.success(pops.size)
      }
    } catch (e: Exception) {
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

  suspend fun clearPingCacheAndHistory() {
    dao.clearCachedPings()
    dao.clearAllHistory()
  }

  companion object {
    const val TWENTY_FOUR_HOURS_MS = 24L * 60L * 60L * 1000L
  }
}
