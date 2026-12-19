package com.example.features.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Science
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.model.AppLanguage
import com.example.core.model.AppThemeMode
import com.example.core.model.OriginPreset
import com.example.core.util.NumberFormatter
import com.example.features.radar.RadarUiState
import com.example.shared.CyberBackground
import com.example.shared.GlassCard
import com.example.shared.LocalActiveLocale
import com.example.shared.PredictiveBackScaleContainer
import com.example.shared.rememberSkeletonShimmerBrush
import com.example.ui.theme.LocalRadarColors
import java.util.Locale

@Composable
fun SettingsScreen(
  uiState: RadarUiState,
  onSelectLanguage: (AppLanguage) -> Unit,
  onSelectTheme: (AppThemeMode) -> Unit,
  onTogglePersianDigits: (Boolean) -> Unit,
  onToggleAutoRefresh: (Boolean) -> Unit,
  onSelectRefreshInterval: (Int) -> Unit,
  onSelectOriginPreset: (OriginPreset) -> Unit,
  onSaveCustomOrigin: (Double, Double) -> Unit,
  onRefreshSdrList: () -> Unit,
  onClearCache: () -> Unit,
  onOpenIcmpDiagnostics: () -> Unit = {},
  onBack: () -> Unit = {},
  modifier: Modifier = Modifier
) {
  val colors = LocalRadarColors.current
  val localeInfo = LocalActiveLocale.current
  val prefs = uiState.preferences

  PredictiveBackScaleContainer(
    enabled = true,
    onBack = onBack,
    modifier = modifier
  ) {
  CyberBackground {
    Column(
      modifier = Modifier
        .fillMaxSize()
        .statusBarsPadding()
        .verticalScroll(rememberScrollState())
        .padding(horizontal = 16.dp, vertical = 12.dp),
      verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
      Text(
        text = stringResource(R.string.settings_title),
        style = MaterialTheme.typography.headlineMedium,
        color = colors.textPrimary,
        fontWeight = FontWeight.Bold
      )

      // Section 1: Language & Appearance
      SettingsSectionTitle(stringResource(R.string.settings_section_appearance))
      GlassCard(modifier = Modifier.fillMaxWidth()) {
        Column(
          modifier = Modifier.padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
          Text(
            text = stringResource(R.string.settings_language),
            style = MaterialTheme.typography.titleMedium,
            color = colors.textPrimary
          )
          val activeIsPersian = localeInfo.isPersian
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
          ) {
            OptionChip(
              label = stringResource(R.string.settings_language_en),
              selected = !activeIsPersian,
              onClick = { onSelectLanguage(AppLanguage.EN) },
              modifier = Modifier
                .weight(1f)
                .testTag("lang_en_button")
            )
            OptionChip(
              label = stringResource(R.string.settings_language_fa),
              selected = activeIsPersian,
              onClick = { onSelectLanguage(AppLanguage.FA) },
              modifier = Modifier
                .weight(1f)
                .testTag("lang_fa_button")
            )
          }

          Text(
            text = stringResource(R.string.settings_theme),
            style = MaterialTheme.typography.titleMedium,
            color = colors.textPrimary
          )
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
          ) {
            OptionChip(
              label = stringResource(R.string.settings_theme_dark),
              selected = prefs.themeMode == AppThemeMode.DARK,
              onClick = { onSelectTheme(AppThemeMode.DARK) },
              modifier = Modifier
                .weight(1f)
                .testTag("theme_dark_button")
            )
            OptionChip(
              label = stringResource(R.string.settings_theme_light),
              selected = prefs.themeMode == AppThemeMode.LIGHT,
              onClick = { onSelectTheme(AppThemeMode.LIGHT) },
              modifier = Modifier
                .weight(1f)
                .testTag("theme_light_button")
            )
          }

          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = stringResource(R.string.settings_persian_digits),
                style = MaterialTheme.typography.titleMedium,
                color = colors.textPrimary
              )
              Text(
                text = stringResource(R.string.settings_persian_digits_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textSecondary
              )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Switch(
              checked = prefs.usePersianDigits,
              onCheckedChange = onTogglePersianDigits,
              colors = SwitchDefaults.colors(
                checkedThumbColor = colors.accentCyan,
                checkedTrackColor = colors.accentCyan.copy(alpha = 0.3f)
              ),
              modifier = Modifier.testTag("persian_digits_switch")
            )
          }
        }
      }

      // Section 2: Radar & Measurement Engine
      SettingsSectionTitle(stringResource(R.string.settings_section_radar))
      GlassCard(modifier = Modifier.fillMaxWidth()) {
        Column(
          modifier = Modifier.padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
          val cap = uiState.measurementCapability
          Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
              text = stringResource(R.string.settings_measurement_status_label),
              style = MaterialTheme.typography.titleMedium,
              color = colors.textPrimary
            )
            Text(
              text = if (cap.available) {
                stringResource(
                  R.string.settings_measurement_status_available,
                  cap.supportedTypes.joinToString { it.name }
                )
              } else {
                stringResource(R.string.settings_measurement_status_unavailable)
              },
              style = MaterialTheme.typography.bodySmall,
              color = if (cap.available) colors.accentGreen else colors.accentOrange,
              modifier = Modifier.testTag("settings_measurement_status")
            )
          }

          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = stringResource(R.string.settings_auto_refresh),
                style = MaterialTheme.typography.titleMedium,
                color = colors.textPrimary
              )
              Text(
                text = stringResource(R.string.settings_auto_refresh_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textSecondary
              )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Switch(
              checked = prefs.autoRefreshEnabled,
              onCheckedChange = onToggleAutoRefresh,
              colors = SwitchDefaults.colors(
                checkedThumbColor = colors.accentCyan,
                checkedTrackColor = colors.accentCyan.copy(alpha = 0.3f)
              ),
              modifier = Modifier.testTag("auto_refresh_switch")
            )
          }

          if (prefs.autoRefreshEnabled) {
            Text(
              text = stringResource(R.string.settings_refresh_interval),
              style = MaterialTheme.typography.titleMedium,
              color = colors.textPrimary
            )
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              listOf(30, 60, 120, 300).forEach { sec ->
                OptionChip(
                  label = stringResource(
                    R.string.settings_interval_seconds,
                    NumberFormatter.formatInt(sec, prefs.usePersianDigits)
                  ),
                  selected = prefs.autoRefreshIntervalSec == sec,
                  onClick = { onSelectRefreshInterval(sec) },
                  modifier = Modifier.weight(1f)
                )
              }
            }
          }
        }
      }

      // Section 3: Map Origin Location
      SettingsSectionTitle(stringResource(R.string.settings_section_origin))
      GlassCard(modifier = Modifier.fillMaxWidth()) {
        var latInput by remember { mutableStateOf(String.format(Locale.US, "%.4f", prefs.originLat)) }
        var lonInput by remember { mutableStateOf(String.format(Locale.US, "%.4f", prefs.originLon)) }
        var coordError by remember { mutableStateOf(false) }

        LaunchedEffect(prefs.originPreset, prefs.originLat, prefs.originLon) {
          latInput = String.format(Locale.US, "%.4f", prefs.originLat)
          lonInput = String.format(Locale.US, "%.4f", prefs.originLon)
          coordError = false
        }

        Column(
          modifier = Modifier.padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
          Text(
            text = stringResource(R.string.settings_origin_desc),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.textSecondary
          )

          OriginPreset.entries.chunked(2).forEach { rowPresets ->
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              rowPresets.forEach { preset ->
                OptionChip(
                  label = stringResource(preset.labelRes),
                  selected = prefs.originPreset == preset,
                  onClick = {
                    coordError = false
                    onSelectOriginPreset(preset)
                  },
                  modifier = Modifier
                    .weight(1f)
                    .testTag("origin_preset_${preset.code}")
                )
              }
              if (rowPresets.size == 1) {
                Spacer(modifier = Modifier.weight(1f))
              }
            }
          }

          if (prefs.originPreset == OriginPreset.CUSTOM) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
              OutlinedTextField(
                value = latInput,
                onValueChange = {
                  latInput = it
                  coordError = false
                },
                label = { Text(stringResource(R.string.settings_origin_lat)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                isError = coordError,
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                  focusedBorderColor = colors.accentCyan,
                  unfocusedBorderColor = colors.glassBorderStart,
                  focusedTextColor = colors.textPrimary,
                  unfocusedTextColor = colors.textPrimary
                ),
                modifier = Modifier
                  .weight(1f)
                  .testTag("origin_lat_input")
              )
              OutlinedTextField(
                value = lonInput,
                onValueChange = {
                  lonInput = it
                  coordError = false
                },
                label = { Text(stringResource(R.string.settings_origin_lon)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                isError = coordError,
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                  focusedBorderColor = colors.accentCyan,
                  unfocusedBorderColor = colors.glassBorderStart,
                  focusedTextColor = colors.textPrimary,
                  unfocusedTextColor = colors.textPrimary
                ),
                modifier = Modifier
                  .weight(1f)
                  .testTag("origin_lon_input")
              )
            }

            if (coordError) {
              Text(
                text = stringResource(R.string.settings_origin_invalid),
                style = MaterialTheme.typography.labelMedium,
                color = colors.accentRed
              )
            }

            Button(
              onClick = {
                val parsedLat = latInput.trim().replace(',', '.').toDoubleOrNull()
                val parsedLon = lonInput.trim().replace(',', '.').toDoubleOrNull()
                if (parsedLat != null && parsedLon != null &&
                  parsedLat in -90.0..90.0 && parsedLon in -180.0..180.0
                ) {
                  coordError = false
                  onSaveCustomOrigin(parsedLat, parsedLon)
                } else {
                  coordError = true
                }
              },
              modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("origin_save_button"),
              shape = RoundedCornerShape(14.dp),
              colors = ButtonDefaults.buttonColors(
                containerColor = colors.accentPurple,
                contentColor = Color.White
              )
            ) {
              Text(
                text = stringResource(R.string.settings_origin_save),
                fontWeight = FontWeight.Bold
              )
            }
          }
        }
      }

      // Section 4: Valve SDR Network
      SettingsSectionTitle(stringResource(R.string.settings_section_sdr))
      GlassCard(modifier = Modifier.fillMaxWidth()) {
        Column(
          modifier = Modifier.padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
          Text(
            text = stringResource(R.string.settings_sdr_description),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.textSecondary
          )

          Text(
            text = stringResource(
              R.string.settings_sdr_cached_count,
              NumberFormatter.formatInt(uiState.allPops.size, prefs.usePersianDigits)
            ),
            style = MaterialTheme.typography.labelLarge,
            color = colors.accentCyan
          )

          Button(
            onClick = onRefreshSdrList,
            enabled = !uiState.isRefreshingSdrList,
            modifier = Modifier
              .fillMaxWidth()
              .height(50.dp)
              .testTag("refresh_sdr_list_button"),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(
              containerColor = colors.accentCyan,
              contentColor = if (colors.isDark) Color(0xFF00141A) else Color.White
            )
          ) {
            if (uiState.isRefreshingSdrList) {
              val shimmerBrush = rememberSkeletonShimmerBrush(colors.accentCyan)
              Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                  modifier = Modifier
                    .width(28.dp)
                    .height(10.dp)
                    .clip(CircleShape)
                    .background(shimmerBrush)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                  text = stringResource(R.string.settings_refreshing_sdr),
                  fontWeight = FontWeight.Bold
                )
              }
            } else {
              Icon(
                Icons.Rounded.CloudSync,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
              )
              Spacer(modifier = Modifier.width(8.dp))
              Text(
                text = stringResource(R.string.settings_refresh_sdr_list),
                fontWeight = FontWeight.Bold
              )
            }
          }

          OutlinedButton(
            onClick = onClearCache,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("clear_cache_button"),
            shape = RoundedCornerShape(14.dp)
          ) {
            Icon(
              Icons.Rounded.DeleteSweep,
              contentDescription = null,
              tint = colors.accentOrange,
              modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
              text = stringResource(R.string.settings_clear_cache),
              color = colors.accentOrange
            )
          }
        }
      }

      // Section 5: Experimental Stage 0 Diagnostics
      SettingsSectionTitle(stringResource(R.string.settings_section_diagnostics))
      GlassCard(modifier = Modifier.fillMaxWidth()) {
        Column(
          modifier = Modifier.padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            Icon(
              imageVector = Icons.Rounded.Science,
              contentDescription = null,
              tint = colors.accentOrange,
              modifier = Modifier.size(20.dp)
            )
            Text(
              text = stringResource(R.string.settings_icmp_diag_title),
              style = MaterialTheme.typography.titleMedium,
              color = colors.textPrimary,
              fontWeight = FontWeight.SemiBold
            )
          }
          Text(
            text = stringResource(R.string.settings_icmp_diag_desc),
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary
          )
          OutlinedButton(
            onClick = onOpenIcmpDiagnostics,
            modifier = Modifier
              .fillMaxWidth()
              .height(48.dp)
              .testTag("settings_open_icmp_diagnostics_button"),
            shape = RoundedCornerShape(14.dp)
          ) {
            Icon(
              imageVector = Icons.Rounded.Science,
              contentDescription = null,
              tint = colors.accentCyan,
              modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
              text = stringResource(R.string.settings_icmp_diag_open),
              color = colors.accentCyan,
              fontWeight = FontWeight.SemiBold
            )
          }
        }
      }

      Spacer(modifier = Modifier.height(24.dp))
    }
  }
  }
}

@Composable
private fun SettingsSectionTitle(title: String) {
  val colors = LocalRadarColors.current
  Text(
    text = title,
    style = MaterialTheme.typography.labelLarge,
    color = colors.accentCyan,
    fontWeight = FontWeight.Bold
  )
}

@Composable
private fun OptionChip(
  label: String,
  selected: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier
) {
  val colors = LocalRadarColors.current
  Box(
    modifier = modifier
      .clip(RoundedCornerShape(14.dp))
      .background(
        if (selected) colors.accentCyan.copy(alpha = 0.22f) else colors.glassSurfaceElevated
      )
      .border(
        width = 1.dp,
        color = if (selected) colors.accentCyan else colors.glassBorderStart.copy(alpha = 0.35f),
        shape = RoundedCornerShape(14.dp)
      )
      .clickable(onClick = onClick)
      .padding(horizontal = 12.dp, vertical = 12.dp),
    contentAlignment = Alignment.Center
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.labelLarge,
      color = if (selected) colors.accentCyan else colors.textSecondary,
      fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
    )
  }
}
