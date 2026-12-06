package com.example.core.data.local

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import com.example.core.model.Continent
import com.example.core.model.PingHistoryPoint
import com.example.core.model.PingResult
import com.example.core.model.PingStatus
import com.example.core.model.SdrPop
import com.example.core.model.SdrRelay
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "sdr_pops")
data class SdrPopEntity(
  @PrimaryKey val id: String,
  val name: String,
  val region: String,
  val nameFa: String,
  val regionFa: String,
  val continentName: String,
  val lat: Double,
  val lon: Double,
  val flag: String,
  val relaysEncoded: String,
  val updatedAtMillis: Long
) {
  fun toDomain(): SdrPop = SdrPop(
    id = id,
    name = name,
    region = region,
    nameFa = nameFa,
    regionFa = regionFa,
    continent = Continent.fromKey(continentName),
    lat = lat,
    lon = lon,
    flag = flag,
    relays = decodeRelays(relaysEncoded)
  )

  companion object {
    fun fromDomain(pop: SdrPop, updatedAtMillis: Long): SdrPopEntity = SdrPopEntity(
      id = pop.id,
      name = pop.name,
      region = pop.region,
      nameFa = pop.nameFa,
      regionFa = pop.regionFa,
      continentName = pop.continent.name,
      lat = pop.lat,
      lon = pop.lon,
      flag = pop.flag,
      relaysEncoded = encodeRelays(pop.relays),
      updatedAtMillis = updatedAtMillis
    )

    private fun encodeRelays(relays: List<SdrRelay>): String =
      relays.joinToString(separator = ";") { "${it.ip}:${it.port}" }

    private fun decodeRelays(encoded: String): List<SdrRelay> {
      if (encoded.isBlank()) return emptyList()
      return encoded.split(";").mapNotNull { entry ->
        val parts = entry.split(":")
        val ip = parts.getOrNull(0)?.trim().orEmpty()
        val port = parts.getOrNull(1)?.trim()?.toIntOrNull()
        if (ip.isNotEmpty() && port != null && port in 1..65535) {
          SdrRelay(ip = ip, port = port)
        } else {
          null
        }
      }
    }
  }
}

@Entity(tableName = "cached_pings")
data class CachedPingEntity(
  @PrimaryKey val popId: String,
  val testedIp: String,
  val testedPort: Int,
  val avgPingMs: Int?,
  val jitterMs: Int,
  val packetLossPercent: Int,
  val statusName: String,
  val stabilityScore: Int,
  val lastTestedAt: Long
) {
  fun toDomain(): PingResult = PingResult(
    popId = popId,
    testedIp = testedIp,
    testedPort = testedPort,
    avgPingMs = avgPingMs,
    jitterMs = jitterMs,
    packetLossPercent = packetLossPercent,
    status = runCatching { PingStatus.valueOf(statusName) }.getOrDefault(PingStatus.OFFLINE),
    stabilityScore = stabilityScore,
    lastTestedAt = lastTestedAt
  )

  companion object {
    fun fromDomain(result: PingResult): CachedPingEntity = CachedPingEntity(
      popId = result.popId,
      testedIp = result.testedIp,
      testedPort = result.testedPort,
      avgPingMs = result.avgPingMs,
      jitterMs = result.jitterMs,
      packetLossPercent = result.packetLossPercent,
      statusName = result.status.name,
      stabilityScore = result.stabilityScore,
      lastTestedAt = result.lastTestedAt
    )
  }
}

@Entity(tableName = "ping_history")
data class PingHistoryEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  val popId: String,
  val timestampMillis: Long,
  val pingMs: Int?,
  val jitterMs: Int,
  val packetLossPercent: Int
) {
  fun toDomain(): PingHistoryPoint = PingHistoryPoint(
    timestampMillis = timestampMillis,
    pingMs = pingMs,
    jitterMs = jitterMs,
    packetLossPercent = packetLossPercent
  )
}

@Dao
interface RadarDao {
  @Query("SELECT * FROM sdr_pops ORDER BY name ASC")
  fun observeSdrPops(): Flow<List<SdrPopEntity>>

  @Query("SELECT COUNT(*) FROM sdr_pops")
  suspend fun countSdrPops(): Int

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun insertSdrPops(pops: List<SdrPopEntity>)

  @Query("DELETE FROM sdr_pops")
  suspend fun clearSdrPops()

  @Transaction
  suspend fun replaceSdrPops(pops: List<SdrPopEntity>) {
    clearSdrPops()
    insertSdrPops(pops)
  }

  @Query("SELECT * FROM cached_pings")
  fun observeCachedPings(): Flow<List<CachedPingEntity>>

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertCachedPing(entity: CachedPingEntity)

  @Query("DELETE FROM cached_pings")
  suspend fun clearCachedPings()

  @Query(
    "SELECT * FROM ping_history WHERE popId = :popId AND timestampMillis >= :minTimestamp ORDER BY timestampMillis ASC"
  )
  fun observeHistoryForPop(popId: String, minTimestamp: Long): Flow<List<PingHistoryEntity>>

  @Insert
  suspend fun insertHistoryPoint(point: PingHistoryEntity)

  @Query("DELETE FROM ping_history WHERE timestampMillis < :cutoffMillis")
  suspend fun pruneHistoryOlderThan(cutoffMillis: Long)

  @Query("DELETE FROM ping_history")
  suspend fun clearAllHistory()
}

@Database(
  entities = [SdrPopEntity::class, CachedPingEntity::class, PingHistoryEntity::class],
  version = 2,
  exportSchema = false
)
abstract class RadarDatabase : RoomDatabase() {
  abstract fun radarDao(): RadarDao

  companion object {
    @Volatile private var instance: RadarDatabase? = null

    fun getInstance(context: Context): RadarDatabase {
      return instance ?: synchronized(this) {
        instance ?: Room.databaseBuilder(
          context.applicationContext,
          RadarDatabase::class.java,
          "cs2_ping_radar.db"
        )
          .fallbackToDestructiveMigration(dropAllTables = true)
          .build()
          .also { instance = it }
      }
    }
  }
}
