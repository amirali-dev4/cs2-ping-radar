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
import com.example.core.model.MeasurementConfidence
import com.example.core.model.MeasurementSource
import com.example.core.model.MeasurementState
import com.example.core.model.MeasurementType
import kotlinx.coroutines.flow.first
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
  fun `Room runtime migrates genuine v4 database to v5 preserving legacy data and isolating official queries`() = runTest {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val dbName = "migration_4_5_room_runtime_test.db"
    context.deleteDatabase(dbName)

    // 1. Create a genuine v4 SQLite database using the original v4 schema.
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
    // Materialize DB at version 4 and close before reopening via Room.
    val writableV4 = v4Helper.writableDatabase
    assertEquals(4, writableV4.version)
    v4Helper.close()

    // 2. Reopen the SAME SQLite file through actual Room v5 runtime with MIGRATION_4_5 (no destructive fallback).
    val roomDb = Room.databaseBuilder(context, RadarDatabase::class.java, dbName)
      .addMigrations(RadarDatabase.MIGRATION_4_5)
      .allowMainThreadQueries()
      .build()

    try {
      val dao = roomDb.radarDao()

      // Force Room to open, run MIGRATION_4_5, and perform strict schema validation.
      val pops = dao.observeSdrPops().first()
      assertEquals(1, pops.size)
      assertEquals("fra", pops.first().id)

      val cached = dao.observeCachedPings().first()
      assertEquals(1, cached.size)
      val fraCached = cached.first()
      assertEquals("fra", fraCached.popId)
      assertEquals(86, fraCached.avgPingMs)
      assertEquals(MeasurementType.LEGACY_EXPERIMENTAL_A2S.name, fraCached.measurementType)
      assertEquals(MeasurementSource.LEGACY_A2S_EXPERIMENTAL.name, fraCached.measurementSource)
      assertEquals(MeasurementState.STALE.name, fraCached.measurementState)
      assertEquals(MeasurementConfidence.NONE.name, fraCached.confidence)
      assertTrue(fraCached.isLegacy)
      assertEquals("STALE", fraCached.statusName)
      assertNull(fraCached.viaRelayPopId)
      assertNull(fraCached.sampleCount)

      val allHistory = dao.observeAll24hHistory(0L).first()
      assertEquals(1, allHistory.size)
      val legacyHist = allHistory.first()
      assertEquals("fra", legacyHist.popId)
      assertEquals(86, legacyHist.pingMs)
      assertEquals(MeasurementType.LEGACY_EXPERIMENTAL_A2S.name, legacyHist.measurementType)
      assertEquals(MeasurementSource.LEGACY_A2S_EXPERIMENTAL.name, legacyHist.measurementSource)
      assertEquals(MeasurementState.STALE.name, legacyHist.measurementState)
      assertEquals(MeasurementConfidence.NONE.name, legacyHist.confidence)
      assertTrue(legacyHist.isLegacy)

      // Official recommendation queries must exclude migrated legacy rows.
      val officialAll = dao.observeOfficial24hHistory(0L).first()
      assertTrue(officialAll.isEmpty())
      val officialPop = dao.observeOfficialHistoryForPop("fra", 0L).first()
      assertTrue(officialPop.isEmpty())

      // Saved route snapshots remain intact and decode pre-v5 8-column metrics as legacy.
      val snapshots = dao.observeRouteSnapshots().first()
      assertEquals(1, snapshots.size)
      val snap = snapshots.first()
      assertEquals("Old Wifi", snap.tagName)
      assertEquals(MeasurementType.LEGACY_EXPERIMENTAL_A2S.name, snap.measurementType)
      assertTrue(snap.isLegacy)
      val decodedMetrics = RouteSnapshotEntity.decodeMetrics(snap.metricsEncoded)
      assertEquals(1, decodedMetrics.size)
      assertTrue(decodedMetrics.first().isLegacy)
      assertEquals(MeasurementType.LEGACY_EXPERIMENTAL_A2S, decodedMetrics.first().measurementType)

      // Verify post-migration writes work seamlessly with nullable jitter/loss/stability/sampleCount.
      dao.insertHistoryPoint(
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
          isLegacy = false
        )
      )
      val officialAfterInsert = dao.observeOfficial24hHistory(0L).first()
      assertEquals(1, officialAfterInsert.size)
      assertEquals(44, officialAfterInsert.first().pingMs)
      assertNull(officialAfterInsert.first().jitterMs)
      assertNull(officialAfterInsert.first().packetLossPercent)
      assertEquals(2, dao.observeAll24hHistory(0L).first().size)
    } finally {
      roomDb.close()
      context.deleteDatabase(dbName)
    }
  }

  @Test
  fun `fresh v5 Room database creation supports nullable metrics and excludes legacy rows from official queries`() = runTest {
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
          errorMessage = null
        )
      )

      dao.insertHistoryPoint(
        PingHistoryEntity(
          popId = "fra",
          timestampMillis = now - 60_000L,
          pingMs = 50,
          jitterMs = 2,
          packetLossPercent = 0,
          measurementType = MeasurementType.LEGACY_EXPERIMENTAL_A2S.name,
          measurementSource = MeasurementSource.LEGACY_A2S_EXPERIMENTAL.name,
          measurementState = MeasurementState.STALE.name,
          confidence = MeasurementConfidence.NONE.name,
          isLegacy = true
        )
      )

      dao.insertHistoryPoint(
        PingHistoryEntity(
          popId = "fra",
          timestampMillis = now - 30_000L,
          pingMs = 42,
          jitterMs = null,
          packetLossPercent = null,
          measurementType = MeasurementType.DIRECT_POP_RTT.name,
          measurementSource = MeasurementSource.VALVE_SDR_NATIVE.name,
          measurementState = MeasurementState.SUCCESS.name,
          confidence = MeasurementConfidence.MEDIUM.name,
          isLegacy = false
        )
      )

      val cached = dao.observeCachedPings().first().single()
      assertEquals(42, cached.avgPingMs)
      assertNull(cached.jitterMs)
      assertNull(cached.packetLossPercent)
      assertNull(cached.stabilityScore)
      assertNull(cached.sampleCount)
      assertEquals(MeasurementConfidence.MEDIUM.name, cached.confidence)

      val official = dao.observeOfficial24hHistory(now - 100_000L).first()
      assertEquals(1, official.size)
      assertEquals(42, official.first().pingMs)
      assertFalse(official.first().isLegacy)
      assertNull(official.first().jitterMs)
      assertNull(official.first().packetLossPercent)

      val all = dao.observeAll24hHistory(now - 100_000L).first()
      assertEquals(2, all.size)
    } finally {
      roomDb.close()
    }
  }
}
