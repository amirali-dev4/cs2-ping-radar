package com.example.core.network

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import okhttp3.OkHttpClient
import okhttp3.ResponseBody
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import retrofit2.http.GET
import retrofit2.http.Query
import java.util.concurrent.TimeUnit

@JsonClass(generateAdapter = true)
data class SdrConfigResponseDto(
  val revision: Long = 0L,
  val pops: Map<String, SdrPopDto> = emptyMap()
)

@JsonClass(generateAdapter = true)
data class SdrPopDto(
  val desc: String? = null,
  val geo: List<Double>? = null, // Valve SDR JSON uses [longitude, latitude]
  val partners: Int? = null,
  val relays: List<SdrRelayDto>? = null
)

@JsonClass(generateAdapter = true)
data class SdrRelayDto(
  val ipv4: String? = null,
  @Json(name = "port_range") val portRange: List<Int>? = null,
  val port: Int? = null
)

interface ValveSdrApi {
  @GET("ISteamApps/GetSDRConfig/v1/")
  suspend fun getSdrConfig(@Query("appid") appId: Int = CS2_APP_ID): SdrConfigResponseDto

  @GET("ISteamApps/GetSDRConfig/v1/")
  suspend fun getSdrConfigRaw(@Query("appid") appId: Int = CS2_APP_ID): Response<ResponseBody>

  companion object {
    const val BASE_URL = "https://api.steampowered.com/"
    const val CS2_APP_ID = 730
  }
}

object SdrNetworkModule {
  val moshi: Moshi by lazy {
    Moshi.Builder()
      .addLast(KotlinJsonAdapterFactory())
      .build()
  }

  private val okHttpClient: OkHttpClient by lazy {
    val logging = HttpLoggingInterceptor().apply {
      level = HttpLoggingInterceptor.Level.BASIC
    }
    OkHttpClient.Builder()
      .connectTimeout(20, TimeUnit.SECONDS)
      .readTimeout(20, TimeUnit.SECONDS)
      .addInterceptor { chain ->
        val req = chain.request().newBuilder()
          .header("User-Agent", "CS2PingRadar/1.0 (Android)")
          .header("Accept", "application/json")
          .build()
        chain.proceed(req)
      }
      .addInterceptor(logging)
      .build()
  }

  val api: ValveSdrApi by lazy {
    Retrofit.Builder()
      .baseUrl(ValveSdrApi.BASE_URL)
      .client(okHttpClient)
      .addConverterFactory(MoshiConverterFactory.create(moshi))
      .build()
      .create(ValveSdrApi::class.java)
  }
}
