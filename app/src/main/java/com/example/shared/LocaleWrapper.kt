package com.example.shared

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import com.example.core.model.AppLanguage
import java.util.Locale

data class ActiveLocaleInfo(
  val locale: Locale,
  val isPersian: Boolean,
  val isRtl: Boolean
)

val LocalActiveLocale = staticCompositionLocalOf {
  ActiveLocaleInfo(locale = Locale.ENGLISH, isPersian = false, isRtl = false)
}

fun resolveLocaleInfo(appLanguage: AppLanguage, systemLocale: Locale = Locale.getDefault()): ActiveLocaleInfo {
  val targetLocale = when (appLanguage) {
    AppLanguage.EN -> Locale.ENGLISH
    AppLanguage.FA -> Locale("fa")
    AppLanguage.SYSTEM -> if (systemLocale.language.equals("fa", ignoreCase = true)) {
      Locale("fa")
    } else {
      Locale.ENGLISH
    }
  }
  val isPersian = targetLocale.language.equals("fa", ignoreCase = true)
  return ActiveLocaleInfo(
    locale = targetLocale,
    isPersian = isPersian,
    isRtl = isPersian
  )
}

/**
 * Provides runtime locale switching and instant RTL/LTR mirroring without restarting the Activity.
 */
@Composable
fun ProvideAppLocale(
  appLanguage: AppLanguage,
  content: @Composable () -> Unit
) {
  val baseContext = LocalContext.current
  val baseConfig = LocalConfiguration.current
  val localeInfo = remember(appLanguage) { resolveLocaleInfo(appLanguage) }

  val localizedConfig = remember(baseConfig, localeInfo.locale) {
    Configuration(baseConfig).apply {
      setLocale(localeInfo.locale)
      setLayoutDirection(localeInfo.locale)
    }
  }

  val localizedContext = remember(baseContext, localizedConfig) {
    baseContext.createConfigurationContext(localizedConfig)
  }

  val layoutDirection = if (localeInfo.isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr

  CompositionLocalProvider(
    LocalContext provides localizedContext,
    LocalConfiguration provides localizedConfig,
    LocalLayoutDirection provides layoutDirection,
    LocalActiveLocale provides localeInfo
  ) {
    content()
  }
}
