package com.example.core.network

import com.example.core.model.Continent
import com.example.core.model.SdrPop
import com.example.core.model.SdrRelay

/**
 * Maps Valve's GetSDRConfig JSON response into localized SdrPop domain models
 * enriched with continent classification and geographic coordinates for the world map.
 */
object SdrPopMapper {

  private data class PopGeoMeta(
    val regionEn: String,
    val nameFa: String,
    val regionFa: String,
    val continent: Continent,
    val flag: String,
    val lat: Double,
    val lon: Double
  )

  fun mapResponse(response: SdrConfigResponseDto): List<SdrPop> {
    return response.pops.entries.mapNotNull { (key, dto) ->
      val relays = dto.relays.orEmpty().mapNotNull { relayDto ->
        val ip = relayDto.ipv4?.trim().orEmpty()
        if (ip.isEmpty()) return@mapNotNull null
        val port = relayDto.portRange?.firstOrNull()?.takeIf { it in 1..65535 }
          ?: relayDto.port?.takeIf { it in 1..65535 }
          ?: 27015
        SdrRelay(ip = ip, port = port)
      }
      if (relays.isEmpty()) return@mapNotNull null

      val cleanKey = key.trim().lowercase()
      val desc = dto.desc?.trim().takeIf { !it.isNullOrBlank() } ?: cleanKey.uppercase()
      val meta = POP_CATALOG[cleanKey] ?: inferMetaFromDesc(cleanKey, desc)

      // Valve's "geo" array is [longitude, latitude]
      val lon = dto.geo?.getOrNull(0)?.takeIf { it in -180.0..180.0 } ?: meta.lon
      val lat = dto.geo?.getOrNull(1)?.takeIf { it in -90.0..90.0 } ?: meta.lat

      SdrPop(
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
    }.sortedBy { it.name }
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
    "lhr" to PopGeoMeta("UK", "لندن", "بریتانیا", Continent.EUROPE, "🇬🇧", 51.5074, -0.1278),
    "ams" to PopGeoMeta("Netherlands", "آمستردام", "هلند", Continent.EUROPE, "🇳🇱", 52.3676, 4.9041),
    "par" to PopGeoMeta("France", "پاریس", "فرانسه", Continent.EUROPE, "🇫🇷", 48.8566, 2.3522),
    "waw" to PopGeoMeta("Poland", "ورشو", "لهستان", Continent.EUROPE, "🇵🇱", 52.2297, 21.0122),
    "sto" to PopGeoMeta("Sweden", "استکهلم", "سوئد", Continent.EUROPE, "🇸🇪", 59.3293, 18.0686),
    "sto2" to PopGeoMeta("Sweden", "استکهلم (بروما)", "سوئد", Continent.EUROPE, "🇸🇪", 59.3544, 17.9417),
    "hel" to PopGeoMeta("Finland", "هلسینکی", "فنلاند", Continent.EUROPE, "🇫🇮", 60.1699, 24.9384),
    "vie" to PopGeoMeta("Austria", "وین", "اتریش", Continent.EUROPE, "🇦🇹", 48.2082, 16.3738),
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
    "sha" to PopGeoMeta("China", "شانگهای", "چین", Continent.ASIA, "🇨🇳", 31.2304, 121.4737),
    "tsn" to PopGeoMeta("China", "تیانجین", "چین", Continent.ASIA, "🇨🇳", 39.3434, 117.3616),
    "can" to PopGeoMeta("China", "گوانگژو", "چین", Continent.ASIA, "🇨🇳", 23.1291, 113.2644),
    "pwg" to PopGeoMeta("China", "گوانگژو (پرفکت ورلد)", "چین", Continent.ASIA, "🇨🇳", 23.1291, 113.2644),
    "pwt" to PopGeoMeta("China", "تیانجین (پرفکت ورلد)", "چین", Continent.ASIA, "🇨🇳", 39.3434, 117.3616),
    "pwu" to PopGeoMeta("China", "ووهان (پرفکت ورلد)", "چین", Continent.ASIA, "🇨🇳", 30.5928, 114.3055),
    "pwj" to PopGeoMeta("China", "تای‌یوان (پرفکت ورلد)", "چین", Continent.ASIA, "🇨🇳", 37.8706, 112.5489),
    "gru" to PopGeoMeta("Brazil", "سائوپائولو", "برزیل", Continent.SOUTH_AMERICA, "🇧🇷", -23.5505, -46.6333),
    "eze" to PopGeoMeta("Argentina", "بوئنوس آیرس", "آرژانتین", Continent.SOUTH_AMERICA, "🇦🇷", -34.6037, -58.3816),
    "scl" to PopGeoMeta("Chile", "سانتیاگو", "شیلی", Continent.SOUTH_AMERICA, "🇨🇱", -33.4489, -70.6693),
    "lim" to PopGeoMeta("Peru", "لیما", "پرو", Continent.SOUTH_AMERICA, "🇵🇪", -12.0464, -77.0428),
    "syd" to PopGeoMeta("Australia", "سیدنی", "استرالیا", Continent.OCEANIA, "🇦🇺", -33.8688, 151.2093),
    "jnb" to PopGeoMeta("South Africa", "ژوهانسبورگ", "آفریقای جنوبی", Continent.AFRICA, "🇿🇦", -26.2041, 28.0473)
  )
}
