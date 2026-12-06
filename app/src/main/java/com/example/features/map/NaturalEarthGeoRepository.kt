package com.example.features.map

import android.content.Context
import androidx.compose.ui.geometry.Offset
import com.example.R
import com.squareup.moshi.JsonReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.buffer
import okio.source

data class GeoProjectedFeature(
  val adminName: String,
  val continent: String,
  val rings: List<List<Offset>>
)

/**
 * Loads the simplified Natural Earth 1:110m Admin 0 Countries GeoJSON from res/raw
 * off the main thread and pre-projects vertices into normalized Equal Earth coordinates
 * so Compose Canvas rendering stays lock-free at 60/120fps.
 */
class NaturalEarthGeoRepository(private val context: Context) {

  suspend fun loadProjectedFeatures(): List<GeoProjectedFeature> = withContext(Dispatchers.IO) {
    try {
      context.resources.openRawResource(R.raw.ne_110m_countries).use { inputStream ->
        val bufferedSource = inputStream.source().buffer()
        val reader = JsonReader.of(bufferedSource)
        reader.isLenient = true
        parseFeatureCollection(reader)
      }
    } catch (_: Exception) {
      fallbackProjectedFeatures()
    }
  }

  private fun parseFeatureCollection(reader: JsonReader): List<GeoProjectedFeature> {
    val features = ArrayList<GeoProjectedFeature>(64)
    if (reader.peek() != JsonReader.Token.BEGIN_OBJECT) return features
    reader.beginObject()
    while (reader.hasNext()) {
      if (reader.nextName() == "features" && reader.peek() == JsonReader.Token.BEGIN_ARRAY) {
        reader.beginArray()
        while (reader.hasNext()) {
          parseFeature(reader)?.let { features.add(it) }
        }
        reader.endArray()
      } else {
        reader.skipValue()
      }
    }
    reader.endObject()
    return features
  }

  private fun parseFeature(reader: JsonReader): GeoProjectedFeature? {
    if (reader.peek() != JsonReader.Token.BEGIN_OBJECT) {
      reader.skipValue()
      return null
    }
    var adminName = ""
    var continent = ""
    var rings: List<List<Offset>> = emptyList()

    reader.beginObject()
    while (reader.hasNext()) {
      when (reader.nextName()) {
        "properties" -> {
          if (reader.peek() == JsonReader.Token.BEGIN_OBJECT) {
            reader.beginObject()
            while (reader.hasNext()) {
              when (reader.nextName()) {
                "ADMIN" -> adminName = readStringSafely(reader)
                "CONTINENT" -> continent = readStringSafely(reader)
                else -> reader.skipValue()
              }
            }
            reader.endObject()
          } else {
            reader.skipValue()
          }
        }
        "geometry" -> rings = parseGeometry(reader)
        else -> reader.skipValue()
      }
    }
    reader.endObject()

    if (rings.isEmpty()) return null
    return GeoProjectedFeature(
      adminName = adminName,
      continent = continent,
      rings = rings
    )
  }

  private fun parseGeometry(reader: JsonReader): List<List<Offset>> {
    if (reader.peek() != JsonReader.Token.BEGIN_OBJECT) {
      reader.skipValue()
      return emptyList()
    }
    var geomType = ""
    val projectedRings = ArrayList<List<Offset>>()

    reader.beginObject()
    while (reader.hasNext()) {
      when (reader.nextName()) {
        "type" -> geomType = readStringSafely(reader)
        "coordinates" -> {
          when (geomType) {
            "Polygon" -> readPolygonRings(reader, projectedRings)
            "MultiPolygon" -> readMultiPolygonRings(reader, projectedRings)
            else -> reader.skipValue()
          }
        }
        else -> reader.skipValue()
      }
    }
    reader.endObject()
    return projectedRings
  }

  private fun readMultiPolygonRings(
    reader: JsonReader,
    out: MutableList<List<Offset>>
  ) {
    if (reader.peek() != JsonReader.Token.BEGIN_ARRAY) {
      reader.skipValue()
      return
    }
    reader.beginArray()
    while (reader.hasNext()) {
      readPolygonRings(reader, out)
    }
    reader.endArray()
  }

  private fun readPolygonRings(
    reader: JsonReader,
    out: MutableList<List<Offset>>
  ) {
    if (reader.peek() != JsonReader.Token.BEGIN_ARRAY) {
      reader.skipValue()
      return
    }
    reader.beginArray()
    var ringIndex = 0
    while (reader.hasNext()) {
      val ring = readRingCoordinates(reader)
      // Exterior ring (index 0) defines country landmass outline
      if (ringIndex == 0 && ring.size >= 3) {
        out.add(ring)
      }
      ringIndex++
    }
    reader.endArray()
  }

  private fun readRingCoordinates(reader: JsonReader): List<Offset> {
    if (reader.peek() != JsonReader.Token.BEGIN_ARRAY) {
      reader.skipValue()
      return emptyList()
    }
    val pts = ArrayList<Offset>()
    reader.beginArray()
    while (reader.hasNext()) {
      if (reader.peek() == JsonReader.Token.BEGIN_ARRAY) {
        reader.beginArray()
        val lon = readDoubleSafely(reader)
        val lat = readDoubleSafely(reader)
        while (reader.hasNext()) reader.skipValue()
        reader.endArray()
        if (lon != null && lat != null) {
          val (nx, ny) = EqualEarthProjection.projectNormalized(lat, lon)
          pts.add(Offset(nx, ny))
        }
      } else {
        reader.skipValue()
      }
    }
    reader.endArray()
    return pts
  }

  private fun readStringSafely(reader: JsonReader): String {
    return if (reader.peek() == JsonReader.Token.STRING) reader.nextString() else {
      reader.skipValue()
      ""
    }
  }

  private fun readDoubleSafely(reader: JsonReader): Double? {
    return when (reader.peek()) {
      JsonReader.Token.NUMBER -> runCatching { reader.nextDouble() }.getOrNull()
      JsonReader.Token.STRING -> reader.nextString().toDoubleOrNull()
      else -> {
        reader.skipValue()
        null
      }
    }
  }

  companion object {
    fun fallbackProjectedFeatures(): List<GeoProjectedFeature> {
      return WorldAtlasData.LANDMASS_POLYGONS.mapIndexed { idx, ring ->
        val projected = ring.map { (lat, lon) ->
          val (nx, ny) = EqualEarthProjection.projectNormalized(lat, lon)
          Offset(nx, ny)
        }
        GeoProjectedFeature(
          adminName = "Region $idx",
          continent = "Global",
          rings = listOf(projected)
        )
      }
    }
  }
}
