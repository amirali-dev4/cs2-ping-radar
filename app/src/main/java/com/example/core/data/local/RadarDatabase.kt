package com.example.core.data.local

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.core.model.Continent
import com.example.core.model.MeasurementConfidence
import com.example.core.model.MeasurementProvenance
import com.example.core.model.MeasurementSource
import com.example.core.model.MeasurementState
import com.example.core.model.MeasurementType
import com.example.core.model.PingHistoryPoint
import com.example.core.model.PingResult
import com.example.core.model.PingStatus
import com.example.core.model.RoutePopMetric
import com.example.core.model.RouteSnapshot
import com.example.core.model.RouteTagPreset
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
  val jitterMs: Int?,
  val packetLossPercent: Int?,
  val statusName: String,
  val stabilityScore: Int?,
  val lastTestedAt: Long,
  val measurementType: String = MeasurementType.UNAVAILABLE.name,
  val measurementSource: String = MeasurementSource.NONE.name,
  val measurementState: String = MeasurementState.UNAVAILABLE.name,
  val viaRelayPopId: String? = null,
  val sampleCount: Int? = null,
  val confidence: String = MeasurementConfidence.NONE.name,
  val isLegacy: Boolean = false,
  val errorMessage: String? = null,
  val readAtMs: Long? = null,
  val freshnessVerifiedAtMs: Long? = null,
  val refreshCompletedAtMs: Long? = null,
  val measurementGenerationId: String? = null,
  val provenance: String = MeasurementProvenance.UNKNOWN.name
) {
  fun toDomain(): PingResult {
    val parsedType = runCatching { MeasurementType.valueOf(measurementType) }
      .getOrDefault(if (isLegacy) MeasurementType.LEGACY_EXPERIMENTAL_A2S else MeasurementType.UNAVAILABLE)
    val parsedSource = runCatching { MeasurementSource.valueOf(measurementSource) }
      .getOrDefault(if (isLegacy) MeasurementSource.LEGACY_A2S_EXPERIMENTAL else MeasurementSource.NONE)
    val parsedState = runCatching { MeasurementState.valueOf(measurementState) }
      .getOrDefault(if (isLegacy) MeasurementState.STALE else MeasurementState.UNAVAILABLE)
    val parsedConfidence = runCatching { MeasurementConfidence.valueOf(confidence) }
      .getOrDefault(MeasurementConfidence.NONE)
    val parsedProvenance = runCatching { MeasurementProvenance.valueOf(provenance) }
      .getOrDefault(MeasurementProvenance.UNKNOWN)
    val parsedStatus = if (isLegacy) {
      PingStatus.STALE
    } else {
      runCatching { PingStatus.valueOf(statusName) }
        .getOrDefault(PingStatus.fromMeasurementState(parsedState, avgPingMs, isLegacy))
    }

    return PingResult(
      popId = popId,
      testedIp = testedIp,
      testedPort = testedPort,
      avgPingMs = avgPingMs,
      jitterMs = jitterMs,
      packetLossPercent = packetLossPercent,
      status = parsedStatus,
      stabilityScore = stabilityScore,
      lastTestedAt = lastTestedAt,
      measurementType = parsedType,
      measurementSource = parsedSource,
      measurementState = parsedState,
      viaRelayPopId = viaRelayPopId,
      sampleCount = sampleCount,
      confidence = parsedConfidence,
      isLegacy = isLegacy,
      errorMessage = errorMessage,
      readAtMs = readAtMs ?: lastTestedAt,
      freshnessVerifiedAtMs = freshnessVerifiedAtMs,
      refreshCompletedAtMs = refreshCompletedAtMs,
      measurementGenerationId = measurementGenerationId,
      provenance = parsedProvenance
    )
  }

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
      lastTestedAt = result.lastTestedAt,
      measurementType = result.measurementType.name,
      measurementSource = result.measurementSource.name,
      measurementState = result.measurementState.name,
      viaRelayPopId = result.viaRelayPopId,
      sampleCount = result.sampleCount,
      confidence = result.confidence.name,
      isLegacy = result.isLegacy,
      errorMessage = result.errorMessage,
      readAtMs = result.readAtMs,
      freshnessVerifiedAtMs = result.freshnessVerifiedAtMs,
      refreshCompletedAtMs = result.refreshCompletedAtMs,
      measurementGenerationId = result.measurementGenerationId,
      provenance = result.provenance.name
    )
  }
}

@Entity(
  tableName = "ping_history",
  indices = [
    Index(value = ["popId", "measurementGenerationId"], unique = true)
  ]
)
data class PingHistoryEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  val popId: String,
  val timestampMillis: Long,
  val pingMs: Int?,
  val jitterMs: Int?,
  val packetLossPercent: Int?,
  val measurementType: String = MeasurementType.UNAVAILABLE.name,
  val measurementSource: String = MeasurementSource.NONE.name,
  val measurementState: String = MeasurementState.UNAVAILABLE.name,
  val viaRelayPopId: String? = null,
  val confidence: String = MeasurementConfidence.NONE.name,
  val isLegacy: Boolean = false,
  val readAtMs: Long? = null,
  val freshnessVerifiedAtMs: Long? = null,
  val refreshCompletedAtMs: Long? = null,
  val measurementGenerationId: String? = null,
  val provenance: String = MeasurementProvenance.UNKNOWN.name
) {
  fun toDomain(): PingHistoryPoint = PingHistoryPoint(
    timestampMillis = timestampMillis,
    pingMs = pingMs,
    jitterMs = jitterMs,
    packetLossPercent = packetLossPercent,
    measurementType = runCatching { MeasurementType.valueOf(measurementType) }
      .getOrDefault(if (isLegacy) MeasurementType.LEGACY_EXPERIMENTAL_A2S else MeasurementType.UNAVAILABLE),
    measurementState = runCatching { MeasurementState.valueOf(measurementState) }
      .getOrDefault(if (isLegacy) MeasurementState.STALE else MeasurementState.UNAVAILABLE),
    viaRelayPopId = viaRelayPopId,
    confidence = runCatching { MeasurementConfidence.valueOf(confidence) }
      .getOrDefault(MeasurementConfidence.NONE),
    isLegacy = isLegacy,
    readAtMs = readAtMs,
    freshnessVerifiedAtMs = freshnessVerifiedAtMs,
    refreshCompletedAtMs = refreshCompletedAtMs,
    measurementGenerationId = measurementGenerationId,
    provenance = runCatching { MeasurementProvenance.valueOf(provenance) }
      .getOrDefault(MeasurementProvenance.UNKNOWN)
  )
}

@Entity(tableName = "route_snapshots")
data class RouteSnapshotEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  val tagName: String,
  val presetCode: String,
  val createdAtMillis: Long,
  val bestPopId: String,
  val bestPopTitle: String,
  val bestPopTitleFa: String,
  val bestPopFlag: String,
  val bestPingMs: Int?,
  val avgTop5PingMs: Int?,
  val reachableCount: Int,
  val metricsEncoded: String,
  val measurementType: String = MeasurementType.UNAVAILABLE.name,
  val isLegacy: Boolean = false
) {
  fun toDomain(): RouteSnapshot = RouteSnapshot(
    id = id,
    tagName = tagName,
    preset = RouteTagPreset.fromCode(presetCode),
    createdAtMillis = createdAtMillis,
    bestPopId = bestPopId,
    bestPopTitle = bestPopTitle,
    bestPopTitleFa = bestPopTitleFa,
    bestPopFlag = bestPopFlag,
    bestPingMs = bestPingMs,
    avgTop5PingMs = avgTop5PingMs,
    reachableCount = reachableCount,
    metrics = decodeMetrics(metricsEncoded),
    measurementType = runCatching { MeasurementType.valueOf(measurementType) }
      .getOrDefault(if (isLegacy) MeasurementType.LEGACY_EXPERIMENTAL_A2S else MeasurementType.UNAVAILABLE),
    isLegacy = isLegacy
  )

  companion object {
    fun encodeMetrics(metrics: List<RoutePopMetric>): String {
      return metrics.joinToString(separator = "\n") { m ->
        val safeEn = m.titleEn.replace("|", " ").replace("\n", " ")
        val safeFa = m.titleFa.replace("|", " ").replace("\n", " ")
        val safeVia = m.viaRelayPopId?.replace("|", "").orEmpty()
        listOf(
          m.popId,
          safeEn,
          safeFa,
          m.flag,
          m.avgPingMs?.toString() ?: "",
          m.jitterMs?.toString() ?: "",
          m.packetLossPercent?.toString() ?: "",
          m.stabilityScore?.toString() ?: "",
          m.measurementType.name,
          safeVia,
          if (m.isLegacy) "1" else "0"
        ).joinToString(separator = "|")
      }
    }

    fun decodeMetrics(encoded: String): List<RoutePopMetric> {
      if (encoded.isBlank()) return emptyList()
      return encoded.lineSequence().mapNotNull { line ->
        val parts = line.split("|")
        if (parts.size < 8) return@mapNotNull null
        // Backward compatibility: pre-v5 8-column rows are strictly legacy A2S records.
        val isLegacyRow = if (parts.size >= 11) parts[10] == "1" else true
        val parsedType = if (parts.size >= 9) {
          runCatching { MeasurementType.valueOf(parts[8]) }
            .getOrDefault(if (isLegacyRow) MeasurementType.LEGACY_EXPERIMENTAL_A2S else MeasurementType.UNAVAILABLE)
        } else {
          MeasurementType.LEGACY_EXPERIMENTAL_A2S
        }
        val viaRelay = parts.getOrNull(9)?.takeIf { it.isNotBlank() }

        RoutePopMetric(
          popId = parts[0],
          titleEn = parts[1],
          titleFa = parts[2],
          flag = parts[3],
          avgPingMs = parts[4].toIntOrNull(),
          jitterMs = parts[5].toIntOrNull(),
          packetLossPercent = parts[6].toIntOrNull(),
          stabilityScore = parts[7].toIntOrNull(),
          measurementType = parsedType,
          viaRelayPopId = viaRelay,
          isLegacy = isLegacyRow
        )
      }.toList()
    }
  }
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
    """
    SELECT * FROM ping_history
    WHERE popId = :popId AND timestampMillis >= :minTimestamp
    ORDER BY timestampMillis ASC
    """
  )
  fun observeHistoryForPop(popId: String, minTimestamp: Long): Flow<List<PingHistoryEntity>>

  @Query(
    """
    SELECT * FROM ping_history
    WHERE popId = :popId
      AND timestampMillis >= :minTimestamp
      AND isLegacy = 0
      AND measurementState = 'SUCCESS'
      AND measurementType IN ('DIRECT_POP_RTT', 'RELAYED_DATACENTER_RTT', 'GAME_SERVER_RTT')
      AND provenance = 'VERIFIED_REFRESH_GENERATION'
      AND measurementGenerationId IS NOT NULL
    ORDER BY timestampMillis ASC
    """
  )
  fun observeOfficialHistoryForPop(popId: String, minTimestamp: Long): Flow<List<PingHistoryEntity>>

  @Query(
    """
    SELECT * FROM ping_history
    WHERE timestampMillis >= :minTimestamp
      AND isLegacy = 0
      AND measurementState = 'SUCCESS'
      AND measurementType IN ('DIRECT_POP_RTT', 'RELAYED_DATACENTER_RTT', 'GAME_SERVER_RTT')
      AND provenance = 'VERIFIED_REFRESH_GENERATION'
      AND measurementGenerationId IS NOT NULL
    ORDER BY timestampMillis ASC
    """
  )
  fun observeOfficial24hHistory(minTimestamp: Long): Flow<List<PingHistoryEntity>>

  @Query(
    "SELECT * FROM ping_history WHERE timestampMillis >= :minTimestamp ORDER BY timestampMillis ASC"
  )
  fun observeAll24hHistory(minTimestamp: Long): Flow<List<PingHistoryEntity>>

  /**
   * Uses [OnConflictStrategy.IGNORE] with the unique index on `(popId, measurementGenerationId)`
   * so repeated reads of the same refresh generation never create duplicate history entries.
   * Returns `-1L` when ignored as a duplicate.
   */
  @Insert(onConflict = OnConflictStrategy.IGNORE)
  suspend fun insertHistoryPoint(point: PingHistoryEntity): Long

  @Query("DELETE FROM ping_history WHERE timestampMillis < :cutoffMillis")
  suspend fun pruneHistoryOlderThan(cutoffMillis: Long)

  @Query("DELETE FROM ping_history")
  suspend fun clearAllHistory()

  @Query("SELECT * FROM route_snapshots ORDER BY createdAtMillis DESC")
  fun observeRouteSnapshots(): Flow<List<RouteSnapshotEntity>>

  @Insert
  suspend fun insertRouteSnapshot(snapshot: RouteSnapshotEntity): Long

  @Query("DELETE FROM route_snapshots WHERE id = :id")
  suspend fun deleteRouteSnapshotById(id: Long)
}

@Database(
  entities = [
    SdrPopEntity::class,
    CachedPingEntity::class,
    PingHistoryEntity::class,
    RouteSnapshotEntity::class
  ],
  version = 6,
  exportSchema = false
)
abstract class RadarDatabase : RoomDatabase() {
  abstract fun radarDao(): RadarDao

  companion object {
    /**
     * Explicit non-destructive migration from v4 (pre-refactor A2S probes) to v5.
     *
     * Preserves all compatible historical rows and tags pre-refactor records strictly as
     * `LEGACY_EXPERIMENTAL_A2S` with `isLegacy = 1` and `confidence = 'NONE'`.
     * Existing rows are NEVER relabeled as official Valve SDR measurements.
     */
    val MIGRATION_4_5: Migration = object : Migration(4, 5) {
      override fun migrate(db: SupportSQLiteDatabase) {
        // 1. Rebuild cached_pings with nullable jitter/loss/stability + typed measurement metadata.
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS cached_pings_new (
            popId TEXT NOT NULL PRIMARY KEY,
            testedIp TEXT NOT NULL,
            testedPort INTEGER NOT NULL,
            avgPingMs INTEGER,
            jitterMs INTEGER,
            packetLossPercent INTEGER,
            statusName TEXT NOT NULL,
            stabilityScore INTEGER,
            lastTestedAt INTEGER NOT NULL,
            measurementType TEXT NOT NULL DEFAULT 'LEGACY_EXPERIMENTAL_A2S',
            measurementSource TEXT NOT NULL DEFAULT 'LEGACY_A2S_EXPERIMENTAL',
            measurementState TEXT NOT NULL DEFAULT 'STALE',
            viaRelayPopId TEXT,
            sampleCount INTEGER,
            confidence TEXT NOT NULL DEFAULT 'NONE',
            isLegacy INTEGER NOT NULL DEFAULT 1,
            errorMessage TEXT
          )
          """.trimIndent()
        )
        db.execSQL(
          """
          INSERT INTO cached_pings_new (
            popId, testedIp, testedPort, avgPingMs, jitterMs, packetLossPercent,
            statusName, stabilityScore, lastTestedAt,
            measurementType, measurementSource, measurementState,
            viaRelayPopId, sampleCount, confidence, isLegacy, errorMessage
          )
          SELECT
            popId, testedIp, testedPort, avgPingMs, jitterMs, packetLossPercent,
            'STALE', stabilityScore, lastTestedAt,
            'LEGACY_EXPERIMENTAL_A2S', 'LEGACY_A2S_EXPERIMENTAL', 'STALE',
            NULL, NULL, 'NONE', 1, 'Migrated legacy pre-refactor A2S measurement'
          FROM cached_pings
          """.trimIndent()
        )
        db.execSQL("DROP TABLE cached_pings")
        db.execSQL("ALTER TABLE cached_pings_new RENAME TO cached_pings")

        // 2. Rebuild ping_history with nullable jitter/loss + typed measurement metadata.
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS ping_history_new (
            id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
            popId TEXT NOT NULL,
            timestampMillis INTEGER NOT NULL,
            pingMs INTEGER,
            jitterMs INTEGER,
            packetLossPercent INTEGER,
            measurementType TEXT NOT NULL DEFAULT 'LEGACY_EXPERIMENTAL_A2S',
            measurementSource TEXT NOT NULL DEFAULT 'LEGACY_A2S_EXPERIMENTAL',
            measurementState TEXT NOT NULL DEFAULT 'STALE',
            viaRelayPopId TEXT,
            confidence TEXT NOT NULL DEFAULT 'NONE',
            isLegacy INTEGER NOT NULL DEFAULT 1
          )
          """.trimIndent()
        )
        db.execSQL(
          """
          INSERT INTO ping_history_new (
            id, popId, timestampMillis, pingMs, jitterMs, packetLossPercent,
            measurementType, measurementSource, measurementState,
            viaRelayPopId, confidence, isLegacy
          )
          SELECT
            id, popId, timestampMillis, pingMs, jitterMs, packetLossPercent,
            'LEGACY_EXPERIMENTAL_A2S', 'LEGACY_A2S_EXPERIMENTAL', 'STALE',
            NULL, 'NONE', 1
          FROM ping_history
          """.trimIndent()
        )
        db.execSQL("DROP TABLE ping_history")
        db.execSQL("ALTER TABLE ping_history_new RENAME TO ping_history")

        // 3. Tag existing route_snapshots as legacy A2S records without losing saved profiles.
        db.execSQL(
          "ALTER TABLE route_snapshots ADD COLUMN measurementType TEXT NOT NULL DEFAULT 'LEGACY_EXPERIMENTAL_A2S'"
        )
        db.execSQL(
          "ALTER TABLE route_snapshots ADD COLUMN isLegacy INTEGER NOT NULL DEFAULT 1"
        )
      }
    }

    /**
     * Explicit non-destructive migration from v5 to v6 adding measurement provenance metadata
     * and a unique `(popId, measurementGenerationId)` index on `ping_history`.
     *
     * All existing v5 rows are preserved intact with `provenance = 'UNKNOWN'` and
     * `measurementGenerationId = NULL` so historical records are never deleted or
     * misclassified as newly verified independent refresh generations.
     * SQLite treats distinct `NULL` generation IDs as non-conflicting in UNIQUE indexes.
     */
    val MIGRATION_5_6: Migration = object : Migration(5, 6) {
      override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE cached_pings ADD COLUMN readAtMs INTEGER")
        db.execSQL("ALTER TABLE cached_pings ADD COLUMN freshnessVerifiedAtMs INTEGER")
        db.execSQL("ALTER TABLE cached_pings ADD COLUMN refreshCompletedAtMs INTEGER")
        db.execSQL("ALTER TABLE cached_pings ADD COLUMN measurementGenerationId TEXT")
        db.execSQL("ALTER TABLE cached_pings ADD COLUMN provenance TEXT NOT NULL DEFAULT 'UNKNOWN'")

        db.execSQL("ALTER TABLE ping_history ADD COLUMN readAtMs INTEGER")
        db.execSQL("ALTER TABLE ping_history ADD COLUMN freshnessVerifiedAtMs INTEGER")
        db.execSQL("ALTER TABLE ping_history ADD COLUMN refreshCompletedAtMs INTEGER")
        db.execSQL("ALTER TABLE ping_history ADD COLUMN measurementGenerationId TEXT")
        db.execSQL("ALTER TABLE ping_history ADD COLUMN provenance TEXT NOT NULL DEFAULT 'UNKNOWN'")

        db.execSQL(
          "CREATE UNIQUE INDEX IF NOT EXISTS `index_ping_history_popId_measurementGenerationId` ON `ping_history` (`popId`, `measurementGenerationId`)"
        )
      }
    }

    @Volatile private var instance: RadarDatabase? = null

    fun getInstance(context: Context): RadarDatabase {
      return instance ?: synchronized(this) {
        instance ?: Room.databaseBuilder(
          context.applicationContext,
          RadarDatabase::class.java,
          "cs2_ping_radar.db"
        )
          .addMigrations(MIGRATION_4_5, MIGRATION_5_6)
          .build()
          .also { instance = it }
      }
    }
  }
}
