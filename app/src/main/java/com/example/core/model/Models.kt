package com.example.core.model

import androidx.annotation.StringRes
import com.example.R

enum class Continent(@StringRes val labelRes: Int) {
  ALL(R.string.continent_all),
  MIDDLE_EAST(R.string.continent_middle_east),
  EUROPE(R.string.continent_europe),
  NORTH_AMERICA(R.string.continent_north_america),
  ASIA(R.string.continent_asia),
  SOUTH_AMERICA(R.string.continent_south_america),
  OCEANIA(R.string.continent_oceania),
  AFRICA(R.string.continent_africa);

  companion object {
    fun fromKey(raw: String?): Continent {
      return entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: EUROPE
    }
  }
}

enum class PingStatus {
  UNTESTED,
  PROBING,
  OPTIMAL,   // 0..40ms
  GOOD,      // 41..80ms
  FAIR,      // 81..120ms
  HIGH,      // >120ms
  OFFLINE;   // Timeout / unreachable

  companion object {
    fun fromPingMs(pingMs: Int?): PingStatus {
      if (pingMs == null) return OFFLINE
      return when {
        pingMs <= 40 -> OPTIMAL
        pingMs <= 80 -> GOOD
        pingMs <= 120 -> FAIR
        else -> HIGH
      }
    }
  }
}

enum class SortMode(@StringRes val labelRes: Int) {
  LOWEST_PING(R.string.home_sort_lowest_ping),
  ALPHABETICAL(R.string.home_sort_alphabetical),
  CONTINENT(R.string.home_sort_continent)
}

enum class AppLanguage(val code: String) {
  SYSTEM("system"),
  EN("en"),
  FA("fa")
}

enum class AppThemeMode {
  DARK,
  LIGHT
}

data class SdrRelay(
  val ip: String,
  val port: Int
)

/**
 * Represents an official Valve Steam Datagram Relay (SDR) Point of Presence (POP).
 */
data class SdrPop(
  val id: String,
  val name: String,
  val region: String,
  val nameFa: String,
  val regionFa: String,
  val continent: Continent,
  val lat: Double,
  val lon: Double,
  val flag: String,
  val relays: List<SdrRelay>
) {
  val primaryRelay: SdrRelay?
    get() = relays.firstOrNull()

  fun localizedDisplayTitle(isPersian: Boolean): String {
    val popName = if (isPersian) nameFa.ifBlank { name } else name
    val popRegion = if (isPersian) regionFa.ifBlank { region } else region
    return if (popRegion.isBlank() || popRegion.equals(popName, ignoreCase = true)) {
      popName
    } else {
      "$popName ($popRegion)"
    }
  }

  fun localizedName(isPersian: Boolean): String =
    if (isPersian) nameFa.ifBlank { name } else name

  fun localizedRegion(isPersian: Boolean): String =
    if (isPersian) regionFa.ifBlank { region } else region
}

data class PingResult(
  val popId: String,
  val testedIp: String,
  val testedPort: Int,
  val avgPingMs: Int?,
  val jitterMs: Int,
  val packetLossPercent: Int,
  val status: PingStatus,
  val stabilityScore: Int,
  val lastTestedAt: Long
)

data class SdrPopWithPing(
  val pop: SdrPop,
  val pingResult: PingResult? = null,
  val isProbing: Boolean = false
) {
  val effectiveStatus: PingStatus
    get() = when {
      isProbing -> PingStatus.PROBING
      pingResult == null -> PingStatus.UNTESTED
      else -> pingResult.status
    }
}

data class PingHistoryPoint(
  val timestampMillis: Long,
  val pingMs: Int?,
  val jitterMs: Int,
  val packetLossPercent: Int
)

data class UserPreferences(
  val language: AppLanguage = AppLanguage.SYSTEM,
  val themeMode: AppThemeMode = AppThemeMode.DARK,
  val autoRefreshEnabled: Boolean = true,
  val autoRefreshIntervalSec: Int = 60,
  val usePersianDigits: Boolean = false,
  val onboardingCompleted: Boolean = false,
  val originPopId: String = "dxb"
)

data class ScanProgress(
  val isScanning: Boolean = false,
  val completedCount: Int = 0,
  val totalCount: Int = 0,
  val currentPopLabel: String = ""
) {
  val fraction: Float
    get() = if (totalCount <= 0) 0f else (completedCount.toFloat() / totalCount.toFloat()).coerceIn(0f, 1f)
}
