package com.example.core.model

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import com.example.R
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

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
  INITIALIZING,
  OPTIMAL,     // App heuristic: 0..40ms
  GOOD,        // App heuristic: 41..80ms
  FAIR,        // App heuristic: 81..120ms
  HIGH,        // App heuristic: >120ms
  STALE,       // Cached measurement exceeded freshness threshold
  FAILED,      // Valid provider attempted measurement and failed
  UNAVAILABLE, // No valid measurement provider available
  OFFLINE;     // Explicitly unreachable endpoint (only when validly measured)

  companion object {
    /**
     * Maps a valid non-negative RTT to an app-defined latency quality tier.
     * Note: These thresholds are UI heuristics, NOT official Valve classifications.
     * Never use this to represent provider unavailability or initialization.
     */
    fun fromPingMs(pingMs: Int?): PingStatus {
      if (pingMs == null || pingMs < 0) return FAILED
      return when {
        pingMs <= 40 -> OPTIMAL
        pingMs <= 80 -> GOOD
        pingMs <= 120 -> FAIR
        else -> HIGH
      }
    }

    fun fromMeasurementState(
      state: MeasurementState,
      rttMs: Int?,
      isLegacy: Boolean = false
    ): PingStatus {
      if (isLegacy) return STALE
      return when (state) {
        MeasurementState.INITIALIZING -> INITIALIZING
        MeasurementState.STALE -> STALE
        MeasurementState.UNAVAILABLE,
        MeasurementState.UNKNOWN_POP,
        MeasurementState.INVALID_POP -> UNAVAILABLE
        MeasurementState.FAILED -> FAILED
        MeasurementState.SUCCESS -> if (rttMs != null && rttMs >= 0) fromPingMs(rttMs) else FAILED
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

@Immutable
data class SdrRelay(
  val ip: String,
  val port: Int
)

/**
 * Represents an official Valve Steam Datagram Relay (SDR) Point of Presence (POP).
 */
@Immutable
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

@Immutable
data class PingResult(
  val popId: String,
  /**
   * Relay endpoint metadata IP from Valve `GetSDRConfig` (legacy field name retained for Room
   * compatibility). `GetDirectPingToPOP()` measures by POP identifier, not this specific IP.
   */
  val testedIp: String,
  /**
   * Relay endpoint metadata port from Valve `GetSDRConfig` (legacy field name retained for Room
   * compatibility). `GetDirectPingToPOP()` measures by POP identifier, not this specific port.
   */
  val testedPort: Int,
  val avgPingMs: Int?,
  val jitterMs: Int?,
  val packetLossPercent: Int?,
  val status: PingStatus,
  val stabilityScore: Int?,
  val lastTestedAt: Long,
  val measurementType: MeasurementType = MeasurementType.UNAVAILABLE,
  val measurementSource: MeasurementSource = MeasurementSource.NONE,
  val measurementState: MeasurementState = MeasurementState.UNAVAILABLE,
  val viaRelayPopId: String? = null,
  val sampleCount: Int? = null,
  val confidence: MeasurementConfidence = MeasurementConfidence.NONE,
  val isLegacy: Boolean = false,
  val errorMessage: String? = null,
  /** When this application read the scalar RTT getter. */
  val readAtMs: Long = lastTestedAt,
  /** When freshness was verified via `CheckPingDataUpToDate()` or completed refresh. */
  val freshnessVerifiedAtMs: Long? = null,
  /** When a refresh cycle was reliably observed to complete, if established. */
  val refreshCompletedAtMs: Long? = null,
  /** Identifier for a genuinely observed refresh generation, or `null` if unverified/cache-only. */
  val measurementGenerationId: String? = null,
  val provenance: MeasurementProvenance = MeasurementProvenance.UNKNOWN
) {
  val relayMetadataIp: String
    get() = testedIp

  val relayMetadataPort: Int
    get() = testedPort

  val hasValidRtt: Boolean
    get() = !isLegacy &&
      measurementState == MeasurementState.SUCCESS &&
      measurementType.isValidForRecommendations &&
      avgPingMs != null &&
      avgPingMs >= 0
}

@Immutable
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

@Immutable
data class PingHistoryPoint(
  val timestampMillis: Long,
  val pingMs: Int?,
  val jitterMs: Int?,
  val packetLossPercent: Int?,
  val measurementType: MeasurementType = MeasurementType.UNAVAILABLE,
  val measurementState: MeasurementState = MeasurementState.UNAVAILABLE,
  val viaRelayPopId: String? = null,
  val confidence: MeasurementConfidence = MeasurementConfidence.NONE,
  val isLegacy: Boolean = false,
  val readAtMs: Long? = null,
  val freshnessVerifiedAtMs: Long? = null,
  val refreshCompletedAtMs: Long? = null,
  val measurementGenerationId: String? = null,
  val provenance: MeasurementProvenance = MeasurementProvenance.UNKNOWN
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

@Immutable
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

@Immutable
data class ScanProgress(
  val isScanning: Boolean = false,
  val completedCount: Int = 0,
  val totalCount: Int = 0,
  val currentPopLabel: String = ""
) {
  val fraction: Float
    get() = if (totalCount <= 0) 0f else (completedCount.toFloat() / totalCount.toFloat()).coerceIn(0f, 1f)
}

@Immutable
data class StressSample(
  val secondIndex: Int,
  val pingMs: Int?,
  val isSpike: Boolean
)

@Immutable
data class StressTestUiState(
  val popId: String? = null,
  val isRunning: Boolean = false,
  val elapsedSec: Int = 0,
  val totalSec: Int = 20,
  val samples: ImmutableList<StressSample> = persistentListOf(),
  val minPingMs: Int? = null,
  val avgPingMs: Int? = null,
  val maxPingMs: Int? = null,
  val p95PingMs: Int? = null,
  val jitterMs: Int? = null,
  val packetLossPercent: Int? = null,
  val spikeCount: Int? = null,
  val stabilityScore: Int? = null,
  val isCompleted: Boolean = false,
  val availabilityState: MeasurementState = MeasurementState.UNAVAILABLE,
  val measurementType: MeasurementType = MeasurementType.UNAVAILABLE,
  val statusMessage: String? = null
) {
  val progressFraction: Float
    get() = if (totalSec <= 0) 0f else (elapsedSec.toFloat() / totalSec.toFloat()).coerceIn(0f, 1f)
}

enum class RouteTagPreset(
  val code: String,
  @StringRes val labelRes: Int
) {
  WIFI("wifi", R.string.compare_preset_wifi),
  IRANCELL("irancell", R.string.compare_preset_irancell),
  HAMRAH_AVAL("mci", R.string.compare_preset_mci),
  GAMING_VPN("vpn", R.string.compare_preset_vpn),
  CUSTOM_DNS("dns", R.string.compare_preset_dns),
  CUSTOM("custom", R.string.compare_preset_custom);

  companion object {
    fun fromCode(code: String?): RouteTagPreset =
      entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: WIFI
  }
}

@Immutable
data class RoutePopMetric(
  val popId: String,
  val titleEn: String,
  val titleFa: String,
  val flag: String,
  val avgPingMs: Int?,
  val jitterMs: Int?,
  val packetLossPercent: Int?,
  val stabilityScore: Int?,
  val measurementType: MeasurementType = MeasurementType.UNAVAILABLE,
  val viaRelayPopId: String? = null,
  val isLegacy: Boolean = false
)

@Immutable
data class RouteSnapshot(
  val id: Long,
  val tagName: String,
  val preset: RouteTagPreset,
  val createdAtMillis: Long,
  val bestPopId: String,
  val bestPopTitle: String,
  val bestPopTitleFa: String,
  val bestPopFlag: String,
  val bestPingMs: Int?,
  val avgTop5PingMs: Int?,
  val reachableCount: Int,
  val metrics: List<RoutePopMetric>,
  val measurementType: MeasurementType = MeasurementType.UNAVAILABLE,
  val isLegacy: Boolean = false
)

@Immutable
data class PopRouteDelta(
  val popId: String,
  val titleEn: String,
  val titleFa: String,
  val flag: String,
  val baselinePingMs: Int?,
  val candidatePingMs: Int?,
  val pingDeltaMs: Int?,
  val baselineStability: Int?,
  val candidateStability: Int?
)

enum class ComparisonWinner {
  BASELINE,
  CANDIDATE,
  TIE,
  INCOMPATIBLE,
  INSUFFICIENT_DATA
}

@Immutable
data class RouteComparisonSummary(
  val baseline: RouteSnapshot,
  val candidate: RouteSnapshot,
  val bestPingDeltaMs: Int?,
  val top5DeltaMs: Int?,
  val winner: ComparisonWinner,
  val popDeltas: ImmutableList<PopRouteDelta>
)

@Immutable
data class SmartRecommendation(
  val pop: SdrPopWithPing,
  val expectedPingMs: Int,
  /** App-defined heuristic stability score (0..100). Null when jitter or packet loss is unavailable. NOT an official Valve metric. */
  val hourlyStabilityScore: Int?,
  val sampleCount: Int,
  val targetHour: Int,
  val usedHourWindow: Boolean,
  val deltaFrom24hMs: Int,
  val measurementType: MeasurementType,
  val confidence: MeasurementConfidence,
  val viaRelayPopId: String? = null,
  val basis: RecommendationBasis = RecommendationBasis.LIVE_AND_HISTORY,
  val historicalObservationCount: Int = 0,
  val liveAgeMs: Long? = null
)

