package com.example

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.core.data.local.CachedPingEntity
import com.example.core.data.local.PingHistoryEntity
import com.example.core.data.local.RadarDatabase
import com.example.core.data.local.RouteSnapshotEntity
import com.example.core.data.local.SdrPopEntity
import com.example.core.data.repository.SdrRepository
import com.example.core.model.Continent
import com.example.core.model.MeasurementConfidence
import com.example.core.model.MeasurementProvenance
import com.example.core.model.MeasurementSource
import com.example.core.model.MeasurementState
import com.example.core.model.MeasurementType
import com.example.core.model.RelayNetworkAvailability
import com.example.core.model.SdrPop
import com.example.core.model.SdrRelay
import com.example.core.network.PingEngine
import com.example.core.network.RelayedPingSample
import com.example.core.network.ValveSdrConstants
import com.example.core.network.ValveSdrMeasurementProvider
import com.example.core.network.ValveSdrNativeBridge
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RadarDatabaseMigrationTest {

  @Test
  fun `Room runtime migrates genuine v4 database through v5 to v6 preserving legacy data and isolating official queries`() = runTest {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val dbName = "migration_4_5_6_room_runtime_test.db"
    context.deleteDatabase(dbName)

    val v4Callback = object : SupportSQLiteOpenHelper.Callback(4) {
      override fun onCreate(db: SupportSQLiteDatabase) {
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS sdr_pops (
            id TEXT NOT NULL PRIMARY KEY,
            name TEXT NOT NULL,
            region TEXT NOT NULL,
            nameFa TEXT NOT NULL,
            regionFa TEXT NOT NULL,
            continentName TEXT NOT NULL,
            lat REAL NOT NULL,
            lon REAL NOT NULL,
            flag TEXT NOT NULL,
            relaysEncoded TEXT NOT NULL,
            updatedAtMillis INTEGER NOT NULL
          )
          """.trimIndent()
        )
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS cached_pings (
            popId TEXT NOT NULL PRIMARY KEY,
            testedIp TEXT NOT NULL,
            testedPort INTEGER NOT NULL,
            avgPingMs INTEGER,
            jitterMs INTEGER NOT NULL,
            packetLossPercent INTEGER NOT NULL,
            statusName TEXT NOT NULL,
            stabilityScore INTEGER NOT NULL,
            lastTestedAt INTEGER NOT NULL
          )
          """.trimIndent()
        )
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS ping_history (
            id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
            popId TEXT NOT NULL,
            timestampMillis INTEGER NOT NULL,
            pingMs INTEGER,
            jitterMs INTEGER NOT NULL,
            packetLossPercent INTEGER NOT NULL
          )
          """.trimIndent()
        )
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS route_snapshots (
            id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
            tagName TEXT NOT NULL,
            presetCode TEXT NOT NULL,
            createdAtMillis INTEGER NOT NULL,
            bestPopId TEXT NOT NULL,
            bestPopTitle TEXT NOT NULL,
            bestPopTitleFa TEXT NOT NULL,
            bestPopFlag TEXT NOT NULL,
            bestPingMs INTEGER,
            avgTop5PingMs INTEGER,
            reachableCount INTEGER NOT NULL,
            metricsEncoded TEXT NOT NULL
          )
          """.trimIndent()
        )

        db.execSQL(
          "INSERT INTO sdr_pops VALUES ('fra', 'Frankfurt', 'Germany', 'فرانکفورت', 'آلمان', 'EUROPE', 50.1109, 8.6821, '🇩🇪', '155.133.248.34:27015', 1700000000000)"
        )
        db.execSQL(
          "INSERT INTO cached_pings VALUES ('fra', '155.133.248.34', 27015, 86, 3, 0, 'FAIR', 96, 1700000000000)"
        )
        db.execSQL(
          "INSERT INTO ping_history (popId, timestampMillis, pingMs, jitterMs, packetLossPercent) VALUES ('fra', 1700000000000, 86, 3, 0)"
        )
        db.execSQL(
          "INSERT INTO route_snapshots (tagName, presetCode, createdAtMillis, bestPopId, bestPopTitle, bestPopTitleFa, bestPopFlag, bestPingMs, avgTop5PingMs, reachableCount, metricsEncoded) " +
            "VALUES ('Old Wifi', 'wifi', 1700000000000, 'fra', 'Frankfurt', 'فرانکفورت', '🇩🇪', 86, 86, 1, 'fra|Frankfurt|فرانکفورت|🇩🇪|86|3|0|96')"
        )
      }

      override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }

    val v4Helper = FrameworkSQLiteOpenHelperFactory().create(
      SupportSQLiteOpenHelper.Configuration.builder(context)
        .name(dbName)
        .callback(v4Callback)
        .build()
    )
    assertEquals(4, v4Helper.writableDatabase.version)
    v4Helper.close()

    val roomDb = Room.databaseBuilder(context, RadarDatabase::class.java, dbName)
      .addMigrations(RadarDatabase.MIGRATION_4_5, RadarDatabase.MIGRATION_5_6)
      .allowMainThreadQueries()
      .build()

    try {
      val dao = roomDb.radarDao()

      val pops = dao.observeSdrPops().first()
      assertEquals(1, pops.size)
      assertEquals("fra", pops.first().id)

      val fraCached = dao.observeCachedPings().first().single()
      assertEquals(MeasurementType.LEGACY_EXPERIMENTAL_A2S.name, fraCached.measurementType)
      assertEquals(MeasurementProvenance.UNKNOWN.name, fraCached.provenance)
      assertNull(fraCached.measurementGenerationId)
      assertNull(fraCached.readAtMs)
      assertNull(fraCached.freshnessVerifiedAtMs)
      assertNull(fraCached.refreshCompletedAtMs)
      assertTrue(fraCached.isLegacy)

      val legacyHist = dao.observeAll24hHistory(0L).first().single()
      assertEquals(86, legacyHist.pingMs)
      assertEquals(MeasurementProvenance.UNKNOWN.name, legacyHist.provenance)
      assertNull(legacyHist.measurementGenerationId)
      assertTrue(legacyHist.isLegacy)

      assertTrue(dao.observeOfficial24hHistory(0L).first().isEmpty())
      assertTrue(dao.observeOfficialHistoryForPop("fra", 0L).first().isEmpty())

      val snap = dao.observeRouteSnapshots().first().single()
      assertTrue(snap.isLegacy)
      assertTrue(RouteSnapshotEntity.decodeMetrics(snap.metricsEncoded).single().isLegacy)
    } finally {
      roomDb.close()
      context.deleteDatabase(dbName)
    }
  }

  @Test
  fun `Room runtime migrates genuine v5 database to v6 preserving all rows as UNKNOWN provenance and enforcing unique generation index`() = runTest {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val dbName = "migration_5_6_room_runtime_test.db"
    context.deleteDatabase(dbName)

    val v5Callback = object : SupportSQLiteOpenHelper.Callback(5) {
      override fun onCreate(db: SupportSQLiteDatabase) {
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS sdr_pops (
            id TEXT NOT NULL PRIMARY KEY,
            name TEXT NOT NULL,
            region TEXT NOT NULL,
            nameFa TEXT NOT NULL,
            regionFa TEXT NOT NULL,
            continentName TEXT NOT NULL,
            lat REAL NOT NULL,
            lon REAL NOT NULL,
            flag TEXT NOT NULL,
            relaysEncoded TEXT NOT NULL,
            updatedAtMillis INTEGER NOT NULL
          )
          """.trimIndent()
        )
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS cached_pings (
            popId TEXT NOT NULL PRIMARY KEY,
            testedIp TEXT NOT NULL,
            testedPort INTEGER NOT NULL,
            avgPingMs INTEGER,
            jitterMs INTEGER,
            packetLossPercent INTEGER,
            statusName TEXT NOT NULL,
            stabilityScore INTEGER,
            lastTestedAt INTEGER NOT NULL,
            measurementType TEXT NOT NULL,
            measurementSource TEXT NOT NULL,
            measurementState TEXT NOT NULL,
            viaRelayPopId TEXT,
            sampleCount INTEGER,
            confidence TEXT NOT NULL,
            isLegacy INTEGER NOT NULL,
            errorMessage TEXT
          )
          """.trimIndent()
        )
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS ping_history (
            id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
            popId TEXT NOT NULL,
            timestampMillis INTEGER NOT NULL,
            pingMs INTEGER,
            jitterMs INTEGER,
            packetLossPercent INTEGER,
            measurementType TEXT NOT NULL,
            measurementSource TEXT NOT NULL,
            measurementState TEXT NOT NULL,
            viaRelayPopId TEXT,
            confidence TEXT NOT NULL,
            isLegacy INTEGER NOT NULL
          )
          """.trimIndent()
        )
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS route_snapshots (
            id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
            tagName TEXT NOT NULL,
            presetCode TEXT NOT NULL,
            createdAtMillis INTEGER NOT NULL,
            bestPopId TEXT NOT NULL,
            bestPopTitle TEXT NOT NULL,
            bestPopTitleFa TEXT NOT NULL,
            bestPopFlag TEXT NOT NULL,
            bestPingMs INTEGER,
            avgTop5PingMs INTEGER,
            reachableCount INTEGER NOT NULL,
            metricsEncoded TEXT NOT NULL,
            measurementType TEXT NOT NULL,
            isLegacy INTEGER NOT NULL
          )
          """.trimIndent()
        )

        db.execSQL(
          "INSERT INTO cached_pings VALUES ('fra', '155.133.248.34', 27015, 48, NULL, NULL, 'GOOD', NULL, 1700000000000, 'DIRECT_POP_RTT', 'VALVE_SDR_NATIVE', 'SUCCESS', NULL, NULL, 'MEDIUM', 0, NULL)"
        )
        // Two pre-v6 official-looking rows: BOTH must survive migration without conflict as UNKNOWN provenance.
        db.execSQL(
          "INSERT INTO ping_history (popId, timestampMillis, pingMs, jitterMs, packetLossPercent, measurementType, measurementSource, measurementState, viaRelayPopId, confidence, isLegacy) " +
            "VALUES ('fra', 1700000001000, 48, NULL, NULL, 'DIRECT_POP_RTT', 'VALVE_SDR_NATIVE', 'SUCCESS', NULL, 'MEDIUM', 0)"
        )
        db.execSQL(
          "INSERT INTO ping_history (popId, timestampMillis, pingMs, jitterMs, packetLossPercent, measurementType, measurementSource, measurementState, viaRelayPopId, confidence, isLegacy) " +
            "VALUES ('fra', 1700000002000, 49, NULL, NULL, 'DIRECT_POP_RTT', 'VALVE_SDR_NATIVE', 'SUCCESS', NULL, 'MEDIUM', 0)"
        )
      }

      override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }

    val v5Helper = FrameworkSQLiteOpenHelperFactory().create(
      SupportSQLiteOpenHelper.Configuration.builder(context)
        .name(dbName)
        .callback(v5Callback)
        .build()
    )
    assertEquals(5, v5Helper.writableDatabase.version)
    v5Helper.close()

    val roomDb = Room.databaseBuilder(context, RadarDatabase::class.java, dbName)
      .addMigrations(RadarDatabase.MIGRATION_5_6)
      .allowMainThreadQueries()
      .build()

    try {
      val dao = roomDb.radarDao()

      // All v5 rows preserved intact and marked UNKNOWN provenance (never misclassified as verified new generations).
      val cached = dao.observeCachedPings().first().single()
      assertEquals(48, cached.avgPingMs)
      assertEquals(MeasurementProvenance.UNKNOWN.name, cached.provenance)
      assertNull(cached.measurementGenerationId)

      val allHistory = dao.observeAll24hHistory(0L).first()
      assertEquals(2, allHistory.size)
      assertTrue(allHistory.all { it.provenance == MeasurementProvenance.UNKNOWN.name && it.measurementGenerationId == null })

      // Official recommendation queries must exclude migrated UNKNOWN-provenance rows.
      assertTrue(dao.observeOfficial24hHistory(0L).first().isEmpty())
      assertTrue(dao.observeOfficialHistoryForPop("fra", 0L).first().isEmpty())

      // Post-migration verified refresh generation writes succeed AND deduplicate on (popId, measurementGenerationId).
      val firstInsert = dao.insertHistoryPoint(
        PingHistoryEntity(
          popId = "fra",
          timestampMillis = 1700000050000L,
          pingMs = 44,
          jitterMs = null,
          packetLossPercent = null,
          measurementType = MeasurementType.DIRECT_POP_RTT.name,
          measurementSource = MeasurementSource.VALVE_SDR_NATIVE.name,
          measurementState = MeasurementState.SUCCESS.name,
          confidence = MeasurementConfidence.MEDIUM.name,
          isLegacy = false,
          readAtMs = 1700000050000L,
          freshnessVerifiedAtMs = 1700000049000L,
          refreshCompletedAtMs = 1700000049000L,
          measurementGenerationId = "sess-g1",
          provenance = MeasurementProvenance.VERIFIED_REFRESH_GENERATION.name
        )
      )
      assertTrue(firstInsert > 0L)

      val duplicateInsert = dao.insertHistoryPoint(
        PingHistoryEntity(
          popId = "fra",
          timestampMillis = 1700000055000L,
          pingMs = 44,
          jitterMs = null,
          packetLossPercent = null,
          measurementType = MeasurementType.DIRECT_POP_RTT.name,
          measurementSource = MeasurementSource.VALVE_SDR_NATIVE.name,
          measurementState = MeasurementState.SUCCESS.name,
          confidence = MeasurementConfidence.MEDIUM.name,
          isLegacy = false,
          readAtMs = 1700000055000L,
          freshnessVerifiedAtMs = 1700000049000L,
          refreshCompletedAtMs = 1700000049000L,
          measurementGenerationId = "sess-g1",
          provenance = MeasurementProvenance.VERIFIED_REFRESH_GENERATION.name
        )
      )
      assertEquals(-1L, duplicateInsert)

      // Cache-only row must NOT appear in official recommendation queries even if inserted manually.
      dao.insertHistoryPoint(
        PingHistoryEntity(
          popId = "fra",
          timestampMillis = 1700000060000L,
          pingMs = 44,
          jitterMs = null,
          packetLossPercent = null,
          measurementType = MeasurementType.DIRECT_POP_RTT.name,
          measurementSource = MeasurementSource.VALVE_SDR_NATIVE.name,
          measurementState = MeasurementState.SUCCESS.name,
          confidence = MeasurementConfidence.MEDIUM.name,
          isLegacy = false,
          readAtMs = 1700000060000L,
          freshnessVerifiedAtMs = 1700000060000L,
          refreshCompletedAtMs = null,
          measurementGenerationId = null,
          provenance = MeasurementProvenance.CACHE_FRESHNESS_VERIFIED.name
        )
      )

      val official = dao.observeOfficial24hHistory(0L).first()
      assertEquals(1, official.size)
      assertEquals("sess-g1", official.single().measurementGenerationId)
      assertEquals(4, dao.observeAll24hHistory(0L).first().size)
    } finally {
      roomDb.close()
      context.deleteDatabase(dbName)
    }
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun `SdrRepository prevents duplicate history entries across repeated reads of the same generation and cache-only checks`() = runTest {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val roomDb = Room.inMemoryDatabaseBuilder(context, RadarDatabase::class.java)
      .allowMainThreadQueries()
      .build()

    try {
      val nowRef = longArrayOf(System.currentTimeMillis())
      var refreshInProgress = false
      var polls = 0
      var cacheHitMode = false
      val bridge = object : ValveSdrNativeBridge {
        override val isAvailable = true
        override val unavailableReason = ""
        override fun initRelayNetworkAccess() = Unit
        override fun getRelayNetworkStatus() = RelayNetworkAvailability.CURRENT
        override fun checkPingDataUpToDate(maxAgeSeconds: Float): Boolean {
          if (cacheHitMode) return true
          refreshInProgress = true
          polls = 0
          return false
        }

        override fun isPingMeasurementInProgress(): Boolean {
          if (!refreshInProgress) return false
          polls++
          if (polls >= 2) {
            refreshInProgress = false
            return false
          }
          return true
        }

        override fun getPopCount() = 1
        override fun getPopList() = listOf("fra")
        override fun getDirectPingToPop(popId: String) = 45
        override fun getPingToDataCenter(popId: String) = RelayedPingSample(ValveSdrConstants.PING_UNKNOWN, null)
        override fun shutdown() = Unit
      }

      val provider = ValveSdrMeasurementProvider(
        bridge = bridge,
        clockMs = { nowRef[0] },
        sessionPrefix = "repo-test"
      )
      val engine = PingEngine(
        measurementProvider = provider,
        ioDispatcher = StandardTestDispatcher(testScheduler)
      )
      val repo = SdrRepository(dao = roomDb.radarDao(), pingEngine = engine)
      val fraPop = SdrPop(
        id = "fra",
        name = "Frankfurt",
        region = "Germany",
        nameFa = "فرانکفورت",
        regionFa = "آلمان",
        continent = Continent.EUROPE,
        lat = 50.1109,
        lon = 8.6821,
        flag = "🇩🇪",
        relays = listOf(SdrRelay("155.133.248.34", 27015))
      )

      // 1. Real refresh cycle -> inserts exactly 1 history row with generation repo-test-g1.
      repo.scanPops(listOf(fraPop)).toList()
      assertEquals(1, roomDb.radarDao().observeOfficialHistoryForPop("fra", 0L).first().size)

      // 2. Repeated read of SAME generation (no new refresh) -> MUST NOT insert a second row.
      nowRef[0] += 5_000L
      repo.probeSinglePop(fraPop, refreshIfNeeded = false)
      assertEquals(1, roomDb.radarDao().observeOfficialHistoryForPop("fra", 0L).first().size)

      // 3. Subsequent cache-only scan (CheckPingDataUpToDate == true) -> MUST NOT insert a second row.
      nowRef[0] += 10_000L
      cacheHitMode = true
      repo.scanPops(listOf(fraPop)).toList()
      assertEquals(1, roomDb.radarDao().observeOfficialHistoryForPop("fra", 0L).first().size)
      val cachedAfterCacheHit = roomDb.radarDao().observeCachedPings().first().single()
      assertEquals(MeasurementProvenance.CACHE_FRESHNESS_VERIFIED.name, cachedAfterCacheHit.provenance)
      assertEquals("repo-test-g1", cachedAfterCacheHit.measurementGenerationId)

      // 4. Genuine second refresh cycle -> inserts generation repo-test-g2 (total 2 rows).
      nowRef[0] += 60_000L
      cacheHitMode = false
      repo.scanPops(listOf(fraPop)).toList()
      val officialAfterSecondRefresh = roomDb.radarDao().observeOfficialHistoryForPop("fra", 0L).first()
      assertEquals(2, officialAfterSecondRefresh.size)
      assertEquals(
        listOf("repo-test-g1", "repo-test-g2"),
        officialAfterSecondRefresh.map { it.measurementGenerationId }
      )
    } finally {
      roomDb.close()
    }
  }

  @Test
  fun `fresh v6 Room database creation supports nullable metrics and provenance fields`() = runTest {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val roomDb = Room.inMemoryDatabaseBuilder(context, RadarDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    try {
      val dao = roomDb.radarDao()
      val now = 1_700_000_000_000L

      dao.insertSdrPops(
        listOf(
          SdrPopEntity(
            id = "fra",
            name = "Frankfurt",
            region = "Germany",
            nameFa = "فرانکفورت",
            regionFa = "آلمان",
            continentName = "EUROPE",
            lat = 50.1109,
            lon = 8.6821,
            flag = "🇩🇪",
            relaysEncoded = "155.133.248.34:27015",
            updatedAtMillis = now
          )
        )
      )

      dao.upsertCachedPing(
        CachedPingEntity(
          popId = "fra",
          testedIp = "155.133.248.34",
          testedPort = 27015,
          avgPingMs = 42,
          jitterMs = null,
          packetLossPercent = null,
          statusName = "GOOD",
          stabilityScore = null,
          lastTestedAt = now,
          measurementType = MeasurementType.DIRECT_POP_RTT.name,
          measurementSource = MeasurementSource.VALVE_SDR_NATIVE.name,
          measurementState = MeasurementState.SUCCESS.name,
          viaRelayPopId = null,
          sampleCount = null,
          confidence = MeasurementConfidence.MEDIUM.name,
          isLegacy = false,
          errorMessage = null,
          readAtMs = now,
          freshnessVerifiedAtMs = now,
          refreshCompletedAtMs = null,
          measurementGenerationId = null,
          provenance = MeasurementProvenance.CACHE_FRESHNESS_VERIFIED.name
        )
      )

      val cached = dao.observeCachedPings().first().single()
      assertEquals(MeasurementProvenance.CACHE_FRESHNESS_VERIFIED.name, cached.provenance)
      assertNull(cached.refreshCompletedAtMs)
      assertNull(cached.measurementGenerationId)
      assertFalse(cached.isLegacy)
    } finally {
      roomDb.close()
    }
  }
}
