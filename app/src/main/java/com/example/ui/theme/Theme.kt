package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

@Immutable
data class RadarExtendedColors(
  val isDark: Boolean,
  val bgGradient: List<Color>,
  val glassSurface: Color,
  val glassSurfaceElevated: Color,
  val glassBorderStart: Color,
  val glassBorderEnd: Color,
  val accentCyan: Color,
  val accentPurple: Color,
  val accentGreen: Color,
  val accentYellow: Color,
  val accentOrange: Color,
  val accentRed: Color,
  val textPrimary: Color,
  val textSecondary: Color,
  val glowCyan: Color,
  val mapLandFill: Color,
  val mapLandStroke: Color
)

private val DarkRadarExtended = RadarExtendedColors(
  isDark = true,
  bgGradient = listOf(CyberBgTop, CyberBgMid, CyberBgBottom),
  glassSurface = DarkGlassSurface,
  glassSurfaceElevated = DarkGlassSurfaceElevated,
  glassBorderStart = NeonCyan.copy(alpha = 0.55f),
  glassBorderEnd = NeonPurple.copy(alpha = 0.55f),
  accentCyan = NeonCyan,
  accentPurple = NeonPurple,
  accentGreen = NeonGreen,
  accentYellow = NeonYellow,
  accentOrange = NeonOrange,
  accentRed = NeonRed,
  textPrimary = DarkTextPrimary,
  textSecondary = DarkTextSecondary,
  glowCyan = NeonCyan.copy(alpha = 0.35f),
  mapLandFill = Color(0xFF141838),
  mapLandStroke = NeonCyan.copy(alpha = 0.35f)
)

private val LightRadarExtended = RadarExtendedColors(
  isDark = false,
  bgGradient = listOf(NeonLightBgTop, NeonLightBgMid, NeonLightBgBottom),
  glassSurface = LightGlassSurface,
  glassSurfaceElevated = LightGlassSurfaceElevated,
  glassBorderStart = NeonCyanAccessibleLight.copy(alpha = 0.45f),
  glassBorderEnd = NeonPurpleAccessibleLight.copy(alpha = 0.45f),
  accentCyan = NeonCyanAccessibleLight,
  accentPurple = NeonPurpleAccessibleLight,
  accentGreen = NeonGreenAccessibleLight,
  accentYellow = NeonYellowAccessibleLight,
  accentOrange = NeonOrangeAccessibleLight,
  accentRed = NeonRedAccessibleLight,
  textPrimary = LightTextPrimary,
  textSecondary = LightTextSecondary,
  glowCyan = NeonPurpleAccessibleLight.copy(alpha = 0.18f),
  mapLandFill = Color(0xFFD6E2FA),
  mapLandStroke = NeonPurpleAccessibleLight.copy(alpha = 0.45f)
)

val LocalRadarColors = staticCompositionLocalOf { DarkRadarExtended }

private val DarkColorScheme = darkColorScheme(
  primary = NeonCyan,
  onPrimary = Color(0xFF00141A),
  secondary = NeonPurple,
  onSecondary = Color.White,
  tertiary = NeonGreen,
  onTertiary = Color(0xFF001E11),
  background = CyberBgTop,
  onBackground = DarkTextPrimary,
  surface = Color(0xFF10102A),
  onSurface = DarkTextPrimary,
  surfaceVariant = Color(0xFF1A1A3D),
  onSurfaceVariant = DarkTextSecondary,
  error = NeonRed,
  onError = Color.White
)

private val LightColorScheme = lightColorScheme(
  primary = NeonCyanAccessibleLight,
  onPrimary = Color.White,
  secondary = NeonPurpleAccessibleLight,
  onSecondary = Color.White,
  tertiary = NeonGreenAccessibleLight,
  onTertiary = Color.White,
  background = NeonLightBgTop,
  onBackground = LightTextPrimary,
  surface = Color(0xFFF7FAFF),
  onSurface = LightTextPrimary,
  surfaceVariant = Color(0xFFE5ECFA),
  onSurfaceVariant = LightTextSecondary,
  error = NeonRedAccessibleLight,
  onError = Color.White
)

private val RadarShapes = Shapes(
  small = RoundedCornerShape(12.dp),
  medium = RoundedCornerShape(18.dp),
  large = RoundedCornerShape(24.dp)
)

@Composable
fun CS2PingRadarTheme(
  darkTheme: Boolean = true,
  isPersian: Boolean = false,
  content: @Composable () -> Unit
) {
  val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme
  val extendedColors = if (darkTheme) DarkRadarExtended else LightRadarExtended
  val typography = buildRadarTypography(isPersian)

  CompositionLocalProvider(LocalRadarColors provides extendedColors) {
    MaterialTheme(
      colorScheme = colorScheme,
      typography = typography,
      shapes = RadarShapes,
      content = content
    )
  }
}
