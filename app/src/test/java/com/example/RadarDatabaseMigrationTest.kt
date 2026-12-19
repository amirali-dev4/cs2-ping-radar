package com.example

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.core.data.local.PingHistoryEntity
import com.example.core.data.local.RadarDatabase
import com.example.core.data.local.RouteSnapshotEntity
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
  fun `MIGRATION_4_5 preserves legacy rows strictly tagged as LEGACY_EXPERIMENTAL_A2S`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val dbName = "migration_4_5_test.db"
    context.deleteDatabase(dbName)

    val callback = object : SupportSQLiteOpenHelper.Callback(4) {
      override fun onCreate(db: SupportSQLiteDatabase) {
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

    val helper = FrameworkSQLiteOpenHelperFactory().create(
      SupportSQLiteOpenHelper.Configuration.builder(context)
        .name(dbName)
        .callback(callback)
        .build()
    )

    val db = helper.writableDatabase
    RadarDatabase.MIGRATION_4_5.migrate(db)

    // Verify cached_pings row preserved and strictly tagged legacy
    db.query("SELECT popId, avgPingMs, measurementType, measurementSource, measurementState, confidence, isLegacy, statusName FROM cached_pings").use { cursor ->
      assertTrue(cursor.moveToFirst())
      assertEquals("fra", cursor.getString(0))
      assertEquals(86, cursor.getInt(1))
      assertEquals("LEGACY_EXPERIMENTAL_A2S", cursor.getString(2))
      assertEquals("LEGACY_A2S_EXPERIMENTAL", cursor.getString(3))
      assertEquals("STALE", cursor.getString(4))
      assertEquals("NONE", cursor.getString(5))
      assertEquals(1, cursor.getInt(6))
      assertEquals("STALE", cursor.getString(7))
    }

    // Verify ping_history row preserved and strictly tagged legacy
    db.query("SELECT popId, pingMs, measurementType, confidence, isLegacy FROM ping_history").use { cursor ->
      assertTrue(cursor.moveToFirst())
      assertEquals("fra", cursor.getString(0))
      assertEquals(86, cursor.getInt(1))
      assertEquals("LEGACY_EXPERIMENTAL_A2S", cursor.getString(2))
      assertEquals("NONE", cursor.getString(3))
      assertEquals(1, cursor.getInt(4))
    }

    // Verify route_snapshots row preserved, tagged legacy, and 8-col metrics decode as legacy
    db.query("SELECT tagName, measurementType, isLegacy, metricsEncoded FROM route_snapshots").use { cursor ->
      assertTrue(cursor.moveToFirst())
      assertEquals("Old Wifi", cursor.getString(0))
      assertEquals("LEGACY_EXPERIMENTAL_A2S", cursor.getString(1))
      assertEquals(1, cursor.getInt(2))
      val decoded = RouteSnapshotEntity.decodeMetrics(cursor.getString(3))
      assertEquals(1, decoded.size)
      assertTrue(decoded.first().isLegacy)
      assertEquals(MeasurementType.LEGACY_EXPERIMENTAL_A2S, decoded.first().measurementType)
    }

    helper.close()
    context.deleteDatabase(dbName)
  }

  @Test
  fun `observeOfficial24hHistory excludes legacy rows and preserves null jitter and loss`() = runTest {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val roomDb = Room.inMemoryDatabaseBuilder(context, RadarDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    try {
      val dao = roomDb.radarDao()
      val now = 1_700_000_000_000L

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
          confidence = MeasurementConfidence.HIGH.name,
          isLegacy = false
        )
      )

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
