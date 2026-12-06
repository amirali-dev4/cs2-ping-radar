package com.example.core.network

import android.util.Log
import com.example.core.model.Continent
import com.example.core.model.SdrPop
import com.example.core.model.SdrRelay
import com.squareup.moshi.JsonReader
import okio.Buffer

/**
 * Maps Valve's GetSDRConfig JSON response into localized SdrPop domain models
 * enriched with continent classification and geographic coordinates for the world map.
 */
object SdrPopMapper {

  private const val TAG = "SdrPopMapper"

  private data class PopGeoMeta(
    val regionEn: String,
    val nameFa: String,
    val regionFa: String,
    val continent: Continent,
    val flag: String,
    val lat: Double,
    val lon: Double
  )

  private val IPV4_REGEX =
    Regex("^((25[0-5]|2[0-4]\\d|[01]?\\d\\d?)\\.){3}(25[0-5]|2[0-4]\\d|[01]?\\d\\d?)$")

  private val PARTNER_KEYWORDS = listOf("alibaba", "tencent", "perfect world")

  /**
   * Resiliently parses the raw Steam GetSDRConfig JSON string via Moshi's streaming JsonReader
   * so an unexpected field type or single malformed POP entry never crashes the entire fetch.
   */
  fun mapRawJson(rawJson: String): List<SdrPop> {
    if (rawJson.isBlank()) return emptyList()
    val allParsed = ArrayList<Pair<SdrPop, Boolean>>()
    try {
      val reader = JsonReader.of(Buffer().writeUtf8(rawJson))
      reader.isLenient = true
      if (reader.peek() != JsonReader.Token.BEGIN_OBJECT) {
        safeLogError("Expected root JSON object, got ${reader.peek()}")
        return emptyList()
      }
      reader.beginObject()
      while (reader.hasNext()) {
        when (reader.nextName()) {
          "pops" -> parsePopsObject(reader, allParsed)
          "routing" -> {
            if (reader.peek() == JsonReader.Token.BEGIN_OBJECT) {
              reader.beginObject()
              while (reader.hasNext()) {
                if (reader.nextName() == "pops") {
                  parsePopsObject(reader, allParsed)
                } else {
                  reader.skipValue()
                }
              }
              reader.endObject()
            } else {
              reader.skipValue()
            }
          }
          else -> reader.skipValue()
        }
      }
      reader.endObject()
    } catch (e: Exception) {
      safeLogError("Failed while streaming GetSDRConfig JSON", e)
    }

    val officialOnly = allParsed.filter { !it.second }.map { it.first }
    val result = if (officialOnly.isNotEmpty()) {
      officialOnly
    } else {
      // Resilience fallback: never throw away the entire list if partner flags shift unexpectedly
      allParsed.map { it.first }
    }
    safeLogDebug("Parsed ${allParsed.size} POPs with relays -> returning ${result.size} POPs")
    return result.sortedBy { it.name }
  }

  private fun parsePopsObject(
    reader: JsonReader,
    out: MutableList<Pair<SdrPop, Boolean>>
  ) {
    if (reader.peek() != JsonReader.Token.BEGIN_OBJECT) {
      reader.skipValue()
      return
    }
    var loggedSample = false
    reader.beginObject()
    while (reader.hasNext()) {
      val key = reader.nextName()
      try {
        if (reader.peek() != JsonReader.Token.BEGIN_OBJECT) {
          reader.skipValue()
          continue
        }
        val cleanKey = key.trim().lowercase()
        var rawDesc = ""
        var partnersMask = 0
        var relays = emptyList<SdrRelay>()
        var rawGeoLat: Double? = null
        var rawGeoLon: Double? = null

        reader.beginObject()
        while (reader.hasNext()) {
          when (reader.nextName()) {
            "desc" -> rawDesc = readStringSafely(reader).trim()
            "partners" -> partnersMask = readIntSafely(reader, defaultValue = 0)
            "relays" -> relays = readRelaysSafely(reader)
            "geo", "loc" -> {
              val coords = readGeoArraySafely(reader)
              if (coords != null) {
                rawGeoLat = coords.first
                rawGeoLon = coords.second
              }
            }
            "geo_coordinates" -> {
              val coords = readGeoObjectSafely(reader)
              if (coords != null) {
                rawGeoLat = coords.first
                rawGeoLon = coords.second
              }
            }
            else -> reader.skipValue()
          }
        }
        reader.endObject()

        if (!loggedSample) {
          loggedSample = true
          safeLogDebug("Sample POP '$cleanKey' desc='$rawDesc' partners=$partnersMask relays=${relays.size}")
        }

        if (relays.isEmpty()) continue

        val desc = rawDesc.ifBlank { cleanKey.uppercase() }
        val meta = POP_CATALOG[cleanKey] ?: inferMetaFromDesc(cleanKey, desc)
        val candidateLat = rawGeoLat?.takeIf { it in -90.0..90.0 } ?: meta.lat
        val candidateLon = rawGeoLon?.takeIf { it in -180.0..180.0 } ?: meta.lon
        val (lat, lon) = com.example.features.map.PopCoordinateQuality.resolveCoordinates(
          popId = cleanKey,
          rawLat = candidateLat,
          rawLon = candidateLon
        )

        val isChinaPartnerOnly = isPartnerOnlyPop(cleanKey, desc, partnersMask)
        val pop = SdrPop(
          id = cleanKey,
          name = desc,
          region = meta.regionEn,
          nameFa = meta.nameFa.ifBlank { desc },
          regionFa = meta.regionFa.ifBlank { meta.regionEn },
          continent = meta.continent,
          lat = lat,
          lon = lon,
          flag = meta.flag,
          relays = relays
        )
        out.add(pop to isChinaPartnerOnly)
      } catch (e: Exception) {
        safeLogError("Skipping malformed POP '$key'", e)
      }
    }
    reader.endObject()
  }

  private fun readRelaysSafely(reader: JsonReader): List<SdrRelay> {
    if (reader.peek() != JsonReader.Token.BEGIN_ARRAY) {
      reader.skipValue()
      return emptyList()
    }
    val relays = ArrayList<SdrRelay>()
    reader.beginArray()
    while (reader.hasNext()) {
      if (reader.peek() != JsonReader.Token.BEGIN_OBJECT) {
        reader.skipValue()
        continue
      }
      var ipv4 = ""
      var rangePort: Int? = null
      var singlePort: Int? = null

      reader.beginObject()
      while (reader.hasNext()) {
        when (reader.nextName()) {
          "ipv4" -> ipv4 = readStringSafely(reader).trim()
          "port_range" -> rangePort = readFirstPortFromRangeSafely(reader)
          "port" -> singlePort = readIntSafely(reader, defaultValue = -1).takeIf { it in 1..65535 }
          else -> reader.skipValue()
        }
      }
      reader.endObject()

      if (IPV4_REGEX.matches(ipv4)) {
        val port = rangePort ?: singlePort ?: 27015
        relays.add(SdrRelay(ip = ipv4, port = port))
      }
    }
    reader.endArray()
    return relays
  }

  private fun readFirstPortFromRangeSafely(reader: JsonReader): Int? {
    if (reader.peek() != JsonReader.Token.BEGIN_ARRAY) {
      reader.skipValue()
      return null
    }
    var firstPort: Int? = null
    reader.beginArray()
    while (reader.hasNext()) {
      val v = readIntSafely(reader, defaultValue = -1)
      if (firstPort == null && v in 1..65535) {
        firstPort = v
      }
    }
    reader.endArray()
    return firstPort
  }

  private fun readGeoArraySafely(reader: JsonReader): Pair<Double, Double>? {
    if (reader.peek() != JsonReader.Token.BEGIN_ARRAY) {
      reader.skipValue()
      return null
    }
    val vals = ArrayList<Double>(2)
    reader.beginArray()
    while (reader.hasNext()) {
      val d = readDoubleSafely(reader)
      if (d != null) vals.add(d)
    }
    reader.endArray()
    if (vals.size < 2) return null
    // Valve's "geo" array is [longitude, latitude]
    val lon = vals[0]
    val lat = vals[1]
    return if (lat in -90.0..90.0 && lon in -180.0..180.0) lat to lon else null
  }

  private fun readGeoObjectSafely(reader: JsonReader): Pair<Double, Double>? {
    if (reader.peek() != JsonReader.Token.BEGIN_OBJECT) {
      reader.skipValue()
      return null
    }
    var lat: Double? = null
    var lon: Double? = null
    reader.beginObject()
    while (reader.hasNext()) {
      when (reader.nextName()) {
        "latitude" -> lat = readDoubleSafely(reader)
        "longitude" -> lon = readDoubleSafely(reader)
        else -> reader.skipValue()
      }
    }
    reader.endObject()
    val validLat = lat?.takeIf { it in -90.0..90.0 } ?: return null
    val validLon = lon?.takeIf { it in -180.0..180.0 } ?: return null
    return validLat to validLon
  }

  private fun readStringSafely(reader: JsonReader): String {
    return when (reader.peek()) {
      JsonReader.Token.STRING -> reader.nextString()
      JsonReader.Token.NUMBER -> reader.nextString()
      else -> {
        reader.skipValue()
        ""
      }
    }
  }

  private fun readIntSafely(reader: JsonReader, defaultValue: Int): Int {
    return when (reader.peek()) {
      JsonReader.Token.NUMBER -> runCatching { reader.nextInt() }.getOrElse {
        runCatching { reader.nextDouble().toInt() }.getOrDefault(defaultValue)
      }
      JsonReader.Token.STRING -> reader.nextString().toIntOrNull() ?: defaultValue
      else -> {
        reader.skipValue()
        defaultValue
      }
    }
  }

  private fun readDoubleSafely(reader: JsonReader): Double? {
    return when (reader.peek()) {
      JsonReader.Token.NUMBER -> runCatching { reader.nextDouble() }.getOrNull()?.takeIf { !it.isNaN() }
      JsonReader.Token.STRING -> reader.nextString().toDoubleOrNull()?.takeIf { !it.isNaN() }
      else -> {
        reader.skipValue()
        null
      }
    }
  }

  /**
   * In Steam GetSDRConfig, `partners` is a bitmask where bit 0 (1) = Valve/Steam global
   * and bit 1 (2) = Perfect World / Steam China.
   * Only POPs restricted to non-Valve partners (e.g. partners == 2, or pw-prefixed / Alibaba / Tencent)
   * should be excluded from the global matchmaking radar.
   */
  private fun isPartnerOnlyPop(cleanKey: String, desc: String, partnersMask: Int): Boolean {
    if (partnersMask > 0 && (partnersMask and 1) == 0) return true
    if (cleanKey.startsWith("pw")) return true
    val lowerDesc = desc.lowercase()
    return PARTNER_KEYWORDS.any { it in lowerDesc }
  }

  fun mapResponse(response: SdrConfigResponseDto): List<SdrPop> {
    val allParsed = response.pops.entries.mapNotNull { (key, dto) ->
      val cleanKey = key.trim().lowercase()
      val rawDesc = dto.desc?.trim().orEmpty()

      val relays = dto.relays.orEmpty().mapNotNull { relayDto ->
        val ip = relayDto.ipv4?.trim().orEmpty()
        if (!IPV4_REGEX.matches(ip)) return@mapNotNull null
        val port = relayDto.portRange?.firstOrNull()?.takeIf { it in 1..65535 }
          ?: relayDto.port?.takeIf { it in 1..65535 }
          ?: 27015
        SdrRelay(ip = ip, port = port)
      }
      if (relays.isEmpty()) return@mapNotNull null

      val desc = rawDesc.ifBlank { cleanKey.uppercase() }
      val meta = POP_CATALOG[cleanKey] ?: inferMetaFromDesc(cleanKey, desc)
      val candidateLon = dto.geo?.getOrNull(0)?.takeIf { it in -180.0..180.0 } ?: meta.lon
      val candidateLat = dto.geo?.getOrNull(1)?.takeIf { it in -90.0..90.0 } ?: meta.lat
      val (lat, lon) = com.example.features.map.PopCoordinateQuality.resolveCoordinates(
        popId = cleanKey,
        rawLat = candidateLat,
        rawLon = candidateLon
      )

      val pop = SdrPop(
        id = cleanKey,
        name = desc,
        region = meta.regionEn,
        nameFa = meta.nameFa.ifBlank { desc },
        regionFa = meta.regionFa.ifBlank { meta.regionEn },
        continent = meta.continent,
        lat = lat,
        lon = lon,
        flag = meta.flag,
        relays = relays
      )
      pop to isPartnerOnlyPop(cleanKey, desc, dto.partners ?: 0)
    }

    val officialOnly = allParsed.filter { !it.second }.map { it.first }
    return (if (officialOnly.isNotEmpty()) officialOnly else allParsed.map { it.first })
      .sortedBy { it.name }
  }

  private fun safeLogDebug(message: String) {
    runCatching { Log.d(TAG, message) }
  }

  private fun safeLogError(message: String, throwable: Throwable? = null) {
    runCatching {
      if (throwable != null) Log.e(TAG, message, throwable) else Log.e(TAG, message)
    }
  }

  private fun inferMetaFromDesc(key: String, desc: String): PopGeoMeta {
    val lower = "$key $desc".lowercase()
    return when {
      "dubai" in lower || "dxb" in lower -> PopGeoMeta("UAE", "دبی", "امارات", Continent.MIDDLE_EAST, "🇦🇪", 25.2048, 55.2708)
      "frankfurt" in lower || "fra" in lower -> PopGeoMeta("Germany", "فرانکفورت", "آلمان", Continent.EUROPE, "🇩🇪", 50.1109, 8.6821)
      "london" in lower || "lhr" in lower -> PopGeoMeta("UK", "لندن", "بریتانیا", Continent.EUROPE, "🇬🇧", 51.5074, -0.1278)
      "amsterdam" in lower || "ams" in lower -> PopGeoMeta("Netherlands", "آمستردام", "هلند", Continent.EUROPE, "🇳🇱", 52.3676, 4.9041)
      "paris" in lower || "par" in lower -> PopGeoMeta("France", "پاریس", "فرانسه", Continent.EUROPE, "🇫🇷", 48.8566, 2.3522)
      "warsaw" in lower || "waw" in lower -> PopGeoMeta("Poland", "ورشو", "لهستان", Continent.EUROPE, "🇵🇱", 52.2297, 21.0122)
      "stockholm" in lower || "sto" in lower -> PopGeoMeta("Sweden", "استکهلم", "سوئد", Continent.EUROPE, "🇸🇪", 59.3293, 18.0686)
      "helsinki" in lower || "hel" in lower -> PopGeoMeta("Finland", "هلسینکی", "فنلاند", Continent.EUROPE, "🇫🇮", 60.1699, 24.9384)
      "vienna" in lower || "vie" in lower -> PopGeoMeta("Austria", "وین", "اتریش", Continent.EUROPE, "🇦🇹", 48.2082, 16.3738)
      "madrid" in lower || "mad" in lower -> PopGeoMeta("Spain", "مادرید", "اسپانیا", Continent.EUROPE, "🇪🇸", 40.4168, -3.7038)
      "singapore" in lower || "sgp" in lower -> PopGeoMeta("Singapore", "سنگاپور", "سنگاپور", Continent.ASIA, "🇸🇬", 1.3521, 103.8198)
      "tokyo" in lower || "tyo" in lower -> PopGeoMeta("Japan", "توکیو", "ژاپن", Continent.ASIA, "🇯🇵", 35.6762, 139.6503)
      "seoul" in lower || "seo" in lower -> PopGeoMeta("South Korea", "سئول", "کره جنوبی", Continent.ASIA, "🇰🇷", 37.5665, 126.9780)
      "mumbai" in lower || "bom" in lower -> PopGeoMeta("India", "بمبئی", "هند", Continent.ASIA, "🇮🇳", 19.0760, 72.8777)
      "chennai" in lower || "maa" in lower -> PopGeoMeta("India", "چنای", "هند", Continent.ASIA, "🇮🇳", 13.0827, 80.2707)
      "hong kong" in lower || "hkg" in lower -> PopGeoMeta("Hong Kong", "هنگ‌کنگ", "هنگ‌کنگ", Continent.ASIA, "🇭🇰", 22.3193, 114.1694)
      "shanghai" in lower || "beijing" in lower || "guangzhou" in lower || "tianjin" in lower || "chengdu" in lower ->
        PopGeoMeta("China", desc, "چین", Continent.ASIA, "🇨🇳", 31.2304, 121.4737)
      "sydney" in lower || "syd" in lower -> PopGeoMeta("Australia", "سیدنی", "استرالیا", Continent.OCEANIA, "🇦🇺", -33.8688, 151.2093)
      "johannesburg" in lower || "jnb" in lower -> PopGeoMeta("South Africa", "ژوهانسبورگ", "آفریقای جنوبی", Continent.AFRICA, "🇿🇦", -26.2041, 28.0473)
      "sao paulo" in lower || "gru" in lower -> PopGeoMeta("Brazil", "سائوپائولو", "برزیل", Continent.SOUTH_AMERICA, "🇧🇷", -23.5505, -46.6333)
      "santiago" in lower || "scl" in lower -> PopGeoMeta("Chile", "سانتیاگو", "شیلی", Continent.SOUTH_AMERICA, "🇨🇱", -33.4489, -70.6693)
      "buenos aires" in lower || "eze" in lower -> PopGeoMeta("Argentina", "بوئنوس آیرس", "آرژانتین", Continent.SOUTH_AMERICA, "🇦🇷", -34.6037, -58.3816)
      "lima" in lower || "lim" in lower -> PopGeoMeta("Peru", "لیما", "پرو", Continent.SOUTH_AMERICA, "🇵🇪", -12.0464, -77.0428)
      "ashburn" in lower || "chicago" in lower || "los angeles" in lower || "seattle" in lower ||
        "atlanta" in lower || "dallas" in lower || "denver" in lower || "virginia" in lower ||
        "new york" in lower || "washington" in lower ->
        PopGeoMeta("USA", desc, "آمریکا", Continent.NORTH_AMERICA, "🇺🇸", 39.0438, -77.4874)
      else -> PopGeoMeta("Global", desc, "جهانی", Continent.EUROPE, "🌐", 48.0, 10.0)
    }
  }

  private val POP_CATALOG: Map<String, PopGeoMeta> = mapOf(
    "dxb" to PopGeoMeta("UAE", "دبی", "امارات", Continent.MIDDLE_EAST, "🇦🇪", 25.2048, 55.2708),
    "fra" to PopGeoMeta("Germany", "فرانکفورت", "آلمان", Continent.EUROPE, "🇩🇪", 50.1109, 8.6821),
    "dfra" to PopGeoMeta("Germany", "فرانکفورت (DFRA)", "آلمان", Continent.EUROPE, "🇩🇪", 50.1109, 8.6821),
    "lhr" to PopGeoMeta("UK", "لندن", "بریتانیا", Continent.EUROPE, "🇬🇧", 51.5074, -0.1278),
    "dlhr" to PopGeoMeta("UK", "لندن (DLHR)", "بریتانیا", Continent.EUROPE, "🇬🇧", 51.5074, -0.1278),
    "ams" to PopGeoMeta("Netherlands", "آمستردام", "هلند", Continent.EUROPE, "🇳🇱", 52.3676, 4.9041),
    "par" to PopGeoMeta("France", "پاریس", "فرانسه", Continent.EUROPE, "🇫🇷", 48.8566, 2.3522),
    "waw" to PopGeoMeta("Poland", "ورشو", "لهستان", Continent.EUROPE, "🇵🇱", 52.2297, 21.0122),
    "sto" to PopGeoMeta("Sweden", "استکهلم", "سوئد", Continent.EUROPE, "🇸🇪", 59.3293, 18.0686),
    "sto2" to PopGeoMeta("Sweden", "استکهلم (بروما)", "سوئد", Continent.EUROPE, "🇸🇪", 59.3544, 17.9417),
    "hel" to PopGeoMeta("Finland", "هلسینکی", "فنلاند", Continent.EUROPE, "🇫🇮", 60.1699, 24.9384),
    "vie" to PopGeoMeta("Austria", "وین", "اتریش", Continent.EUROPE, "🇦🇹", 48.2082, 16.3738),
    "dvie" to PopGeoMeta("Austria", "وین (DVIE)", "اتریش", Continent.EUROPE, "🇦🇹", 48.2082, 16.3738),
    "mad" to PopGeoMeta("Spain", "مادرید", "اسپانیا", Continent.EUROPE, "🇪🇸", 40.4168, -3.7038),
    "lux" to PopGeoMeta("Luxembourg", "لوکزامبورگ", "لوکزامبورگ", Continent.EUROPE, "🇱🇺", 49.6116, 6.1319),
    "iad" to PopGeoMeta("USA", "اشبرن", "آمریکا", Continent.NORTH_AMERICA, "🇺🇸", 39.0438, -77.4874),
    "atl" to PopGeoMeta("USA", "آتلانتا", "آمریکا", Continent.NORTH_AMERICA, "🇺🇸", 33.7490, -84.3880),
    "ord" to PopGeoMeta("USA", "شیکاگو", "آمریکا", Continent.NORTH_AMERICA, "🇺🇸", 41.8781, -87.6298),
    "dfw" to PopGeoMeta("USA", "دالاس", "آمریکا", Continent.NORTH_AMERICA, "🇺🇸", 32.7767, -96.7970),
    "lax" to PopGeoMeta("USA", "لس‌آنجلس", "آمریکا", Continent.NORTH_AMERICA, "🇺🇸", 34.0522, -118.2437),
    "sea" to PopGeoMeta("USA", "سیاتل", "آمریکا", Continent.NORTH_AMERICA, "🇺🇸", 47.6062, -122.3321),
    "jfk" to PopGeoMeta("USA", "نیویورک", "آمریکا", Continent.NORTH_AMERICA, "🇺🇸", 40.7128, -74.0060),
    "den" to PopGeoMeta("USA", "دنور", "آمریکا", Continent.NORTH_AMERICA, "🇺🇸", 39.7392, -104.9903),
    "okc" to PopGeoMeta("USA", "اوکلاهما سیتی", "آمریکا", Continent.NORTH_AMERICA, "🇺🇸", 35.4676, -97.5164),
    "slc" to PopGeoMeta("USA", "سالت‌لیک سیتی", "آمریکا", Continent.NORTH_AMERICA, "🇺🇸", 40.7608, -111.8910),
    "eat" to PopGeoMeta("USA", "موسیز لیک", "آمریکا", Continent.NORTH_AMERICA, "🇺🇸", 47.1301, -119.2781),
    "yyz" to PopGeoMeta("Canada", "تورنتو", "کانادا", Continent.NORTH_AMERICA, "🇨🇦", 43.6532, -79.3832),
    "bom" to PopGeoMeta("India", "بمبئی", "هند", Continent.ASIA, "🇮🇳", 19.0760, 72.8777),
    "bom2" to PopGeoMeta("India", "بمبئی ۲", "هند", Continent.ASIA, "🇮🇳", 19.0760, 72.8777),
    "maa" to PopGeoMeta("India", "چنای", "هند", Continent.ASIA, "🇮🇳", 13.0827, 80.2707),
    "maa2" to PopGeoMeta("India", "چنای ۲", "هند", Continent.ASIA, "🇮🇳", 13.0827, 80.2707),
    "sgp" to PopGeoMeta("Singapore", "سنگاپور", "سنگاپور", Continent.ASIA, "🇸🇬", 1.3521, 103.8198),
    "tyo" to PopGeoMeta("Japan", "توکیو", "ژاپن", Continent.ASIA, "🇯🇵", 35.6762, 139.6503),
    "tyo1" to PopGeoMeta("Japan", "توکیو (ایچیهارا)", "ژاپن", Continent.ASIA, "🇯🇵", 35.4980, 140.1156),
    "osa" to PopGeoMeta("Japan", "اوساکا", "ژاپن", Continent.ASIA, "🇯🇵", 34.6937, 135.5023),
    "seo" to PopGeoMeta("South Korea", "سئول", "کره جنوبی", Continent.ASIA, "🇰🇷", 37.5665, 126.9780),
    "hkg" to PopGeoMeta("Hong Kong", "هنگ‌کنگ", "هنگ‌کنگ", Continent.ASIA, "🇭🇰", 22.3193, 114.1694),
    "gru" to PopGeoMeta("Brazil", "سائوپائولو", "برزیل", Continent.SOUTH_AMERICA, "🇧🇷", -23.5505, -46.6333),
    "eze" to PopGeoMeta("Argentina", "بوئنوس آیرس", "آرژانتین", Continent.SOUTH_AMERICA, "🇦🇷", -34.6037, -58.3816),
    "scl" to PopGeoMeta("Chile", "سانتیاگو", "شیلی", Continent.SOUTH_AMERICA, "🇨🇱", -33.4489, -70.6693),
    "lim" to PopGeoMeta("Peru", "لیما", "پرو", Continent.SOUTH_AMERICA, "🇵🇪", -12.0464, -77.0428),
    "syd" to PopGeoMeta("Australia", "سیدنی", "استرالیا", Continent.OCEANIA, "🇦🇺", -33.8688, 151.2093),
    "jnb" to PopGeoMeta("South Africa", "ژوهانسبورگ", "آفریقای جنوبی", Continent.AFRICA, "🇿🇦", -26.2041, 28.0473)
  )
}
