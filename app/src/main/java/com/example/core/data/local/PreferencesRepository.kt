package com.example.core.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.core.model.AppLanguage
import com.example.core.model.AppThemeMode
import com.example.core.model.OriginPreset
import com.example.core.model.UserPreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.radarDataStore: DataStore<Preferences> by preferencesDataStore(name = "radar_prefs")

class PreferencesRepository(private val context: Context) {

  private object Keys {
    val LANGUAGE = stringPreferencesKey("language")
    val THEME_MODE = stringPreferencesKey("theme_mode")
    val AUTO_REFRESH_ENABLED = booleanPreferencesKey("auto_refresh_enabled")
    val AUTO_REFRESH_INTERVAL_SEC = intPreferencesKey("auto_refresh_interval_sec")
    val USE_PERSIAN_DIGITS = booleanPreferencesKey("use_persian_digits")
    val ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")
    val ORIGIN_POP_ID = stringPreferencesKey("origin_pop_id")
    val ORIGIN_PRESET = stringPreferencesKey("origin_preset")
    val ORIGIN_LAT = doublePreferencesKey("origin_lat")
    val ORIGIN_LON = doublePreferencesKey("origin_lon")
  }

  val preferencesFlow: Flow<UserPreferences> = context.radarDataStore.data.map { prefs ->
    val preset = OriginPreset.fromCode(prefs[Keys.ORIGIN_PRESET])
    val resolvedLat = prefs[Keys.ORIGIN_LAT] ?: preset.lat
    val resolvedLon = prefs[Keys.ORIGIN_LON] ?: preset.lon
    UserPreferences(
      language = AppLanguage.entries.firstOrNull {
        it.code == prefs[Keys.LANGUAGE]
      } ?: AppLanguage.SYSTEM,
      themeMode = runCatching {
        AppThemeMode.valueOf(prefs[Keys.THEME_MODE] ?: AppThemeMode.DARK.name)
      }.getOrDefault(AppThemeMode.DARK),
      autoRefreshEnabled = prefs[Keys.AUTO_REFRESH_ENABLED] ?: true,
      autoRefreshIntervalSec = prefs[Keys.AUTO_REFRESH_INTERVAL_SEC] ?: 60,
      usePersianDigits = prefs[Keys.USE_PERSIAN_DIGITS] ?: false,
      onboardingCompleted = prefs[Keys.ONBOARDING_COMPLETED] ?: false,
      originPopId = prefs[Keys.ORIGIN_POP_ID] ?: preset.code,
      originPreset = preset,
      originLat = resolvedLat.coerceIn(-90.0, 90.0),
      originLon = resolvedLon.coerceIn(-180.0, 180.0)
    )
  }

  suspend fun setLanguage(language: AppLanguage) {
    context.radarDataStore.edit { it[Keys.LANGUAGE] = language.code }
  }

  suspend fun setThemeMode(mode: AppThemeMode) {
    context.radarDataStore.edit { it[Keys.THEME_MODE] = mode.name }
  }

  suspend fun setAutoRefreshEnabled(enabled: Boolean) {
    context.radarDataStore.edit { it[Keys.AUTO_REFRESH_ENABLED] = enabled }
  }

  suspend fun setAutoRefreshIntervalSec(seconds: Int) {
    context.radarDataStore.edit { it[Keys.AUTO_REFRESH_INTERVAL_SEC] = seconds }
  }

  suspend fun setUsePersianDigits(enabled: Boolean) {
    context.radarDataStore.edit { it[Keys.USE_PERSIAN_DIGITS] = enabled }
  }

  suspend fun setOnboardingCompleted(completed: Boolean) {
    context.radarDataStore.edit { it[Keys.ONBOARDING_COMPLETED] = completed }
  }

  suspend fun setOriginPopId(popId: String) {
    context.radarDataStore.edit { it[Keys.ORIGIN_POP_ID] = popId }
  }

  suspend fun setOriginPreset(preset: OriginPreset) {
    context.radarDataStore.edit {
      it[Keys.ORIGIN_PRESET] = preset.code
      if (preset != OriginPreset.CUSTOM) {
        it[Keys.ORIGIN_LAT] = preset.lat
        it[Keys.ORIGIN_LON] = preset.lon
      }
    }
  }

  suspend fun setCustomOrigin(lat: Double, lon: Double) {
    context.radarDataStore.edit {
      it[Keys.ORIGIN_PRESET] = OriginPreset.CUSTOM.code
      it[Keys.ORIGIN_LAT] = lat.coerceIn(-90.0, 90.0)
      it[Keys.ORIGIN_LON] = lon.coerceIn(-180.0, 180.0)
    }
  }
}
