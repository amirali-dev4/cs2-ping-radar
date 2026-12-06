package com.example.features.map

import com.example.core.model.SdrPop
import com.example.core.model.SdrPopWithPing

/**
 * Coordinate quality and sanitization layer for Valve SDR POPs (GetSDRConfig).
 * Fixes known inaccurate/missing geographic coordinates for DFRA, DVIE, and DLHR,
 * and hides DSTO due to coordinate ambiguity on the world map.
 */
object PopCoordinateQuality {

  private val COORDINATE_OVERRIDES: Map<String, Pair<Double, Double>> = mapOf(
    "dfra" to (50.1109 to 8.6821),   // Frankfurt, Germany
    "dvie" to (48.2082 to 16.3738),  // Vienna, Austria
    "dlhr" to (51.5074 to -0.1278)   // London, United Kingdom
  )

  private val FALLBACK_VALID_COORDINATES: Map<String, Pair<Double, Double>> = mapOf(
    "fra" to (50.1109 to 8.6821),
    "vie" to (48.2082 to 16.3738),
    "lhr" to (51.5074 to -0.1278)
  )

  private val HIDDEN_MAP_POP_IDS: Set<String> = setOf("dsto")

  fun shouldHideOnMap(popId: String): Boolean {
    return popId.trim().lowercase() in HIDDEN_MAP_POP_IDS
  }

  /**
   * Resolves validated (lat, lon) coordinates for [popId].
   * Always enforces overrides for DFRA, DVIE, and DLHR, and repairs invalid (0, 0) coordinates.
   */
  fun resolveCoordinates(popId: String, rawLat: Double, rawLon: Double): Pair<Double, Double> {
    val cleanId = popId.trim().lowercase()
    COORDINATE_OVERRIDES[cleanId]?.let { return it }

    val isValid = rawLat in -90.0..90.0 &&
      rawLon in -180.0..180.0 &&
      !(rawLat == 0.0 && rawLon == 0.0)

    if (isValid) return rawLat to rawLon
    return FALLBACK_VALID_COORDINATES[cleanId] ?: (rawLat.coerceIn(-90.0, 90.0) to rawLon.coerceIn(-180.0, 180.0))
  }

  fun sanitizePop(pop: SdrPop): SdrPop {
    val (fixedLat, fixedLon) = resolveCoordinates(pop.id, pop.lat, pop.lon)
    return if (fixedLat == pop.lat && fixedLon == pop.lon) {
      pop
    } else {
      pop.copy(lat = fixedLat, lon = fixedLon)
    }
  }

  /**
   * Filters hidden ambiguous POPs (e.g. DSTO) and applies coordinate fixes for map rendering.
   */
  fun applyToMapPops(pops: List<SdrPopWithPing>): List<SdrPopWithPing> {
    return pops.mapNotNull { item ->
      if (shouldHideOnMap(item.pop.id)) {
        null
      } else {
        val sanitized = sanitizePop(item.pop)
        if (sanitized === item.pop) item else item.copy(pop = sanitized)
      }
    }
  }
}
