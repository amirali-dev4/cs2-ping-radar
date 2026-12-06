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
    if (popRegion.isBlank() || popRegion.equals(popName, ignoreCase = true)) {
      return popName
    }
    if (containsRegionAlready(popName, popRegion)) {
      return popName
    }
    // If localized Persian name fell back to English desc, check English region too.
    if (isPersian && popName.equals(name, ignoreCase = true) && region.isNotBlank() &&
      containsRegionAlready(popName, region)
    ) {
      return popName
    }
    // Never append fallback "(Global)" / "(جهانی)" if POP name already includes a parenthetical tag.
    if ((region.equals("Global", ignoreCase = true) || popRegion == "جهانی") &&
      popName.contains('(') && popName.contains(')')
    ) {
      return popName
    }
    return "$popName ($popRegion)"
  }

  fun localizedName(isPersian: Boolean): String =
    if (isPersian) nameFa.ifBlank { name } else name

  fun localizedRegion(isPersian: Boolean): String =
    if (isPersian) regionFa.ifBlank { region } else region

  companion object {
    private val REGION_ALIASES: List<Set<String>> = listOf(
      setOf("uk", "united kingdom", "great britain", "england"),
      setOf("usa", "us", "united states", "united states of america"),
      setOf("uae", "united arab emirates"),
      setOf("south korea", "korea", "republic of korea"),
      setOf("czechia", "czech republic"),
      setOf("hong kong", "hong kong sar"),
      setOf("netherlands", "the netherlands", "holland")
    )

    private fun containsRegionAlready(popName: String, regionText: String): Boolean {
      val trimmedRegion = regionText.trim()
      if (trimmedRegion.isEmpty()) return false
      val wordOrParenRegex = Regex(
        pattern = "(?:\\(|\\b)${Regex.escape(trimmedRegion)}(?:\\)|\\b)",
        option = RegexOption.IGNORE_CASE
      )
      if (wordOrParenRegex.containsMatchIn(popName)) return true

      val lowerRegion = trimmedRegion.lowercase()
      val aliases = REGION_ALIASES.firstOrNull { lowerRegion in it } ?: return false
      return aliases.any { alias ->
        Regex(
          pattern = "(?:\\(|\\b)${Regex.escape(alias)}(?:\\)|\\b)",
          option = RegexOption.IGNORE_CASE
        ).containsMatchIn(popName)
      }
    }
  }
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

enum class OriginPreset(
  val code: String,
  @StringRes val labelRes: Int,
  val lat: Double,
  val lon: Double
) {
  IRAN_CENTER("iran", R.string.origin_iran, 32.000, 53.000),
  TEHRAN("tehran", R.string.origin_tehran, 35.6892, 51.3890),
  TABRIZ("tabriz", R.string.origin_tabriz, 38.0962, 46.2738),
  ISFAHAN("isfahan", R.string.origin_isfahan, 32.6539, 51.6660),
  MASHHAD("mashhad", R.string.origin_mashhad, 36.2605, 59.6168),
  SHIRAZ("shiraz", R.string.origin_shiraz, 29.5926, 52.5836),
  CUSTOM("custom", R.string.origin_custom, 32.000, 53.000);

  companion object {
    fun fromCode(code: String?): OriginPreset {
      return entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: IRAN_CENTER
    }
  }
}

data class UserPreferences(
  val language: AppLanguage = AppLanguage.SYSTEM,
  val themeMode: AppThemeMode = AppThemeMode.DARK,
  val autoRefreshEnabled: Boolean = true,
  val autoRefreshIntervalSec: Int = 60,
  val usePersianDigits: Boolean = false,
  val onboardingCompleted: Boolean = false,
  val originPopId: String = "iran",
  val originPreset: OriginPreset = OriginPreset.IRAN_CENTER,
  val originLat: Double = OriginPreset.IRAN_CENTER.lat,
  val originLon: Double = OriginPreset.IRAN_CENTER.lon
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
