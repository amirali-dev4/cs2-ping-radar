package com.example.ui.theme

import androidx.compose.ui.graphics.Color
import com.example.core.model.PingStatus

// Core Neon Cyberpunk Palette
val CyberBgTop = Color(0xFF0A0A1F)
val CyberBgMid = Color(0xFF1A0033)
val CyberBgBottom = Color(0xFF000814)

val NeonLightBgTop = Color(0xFFEEF4FF)
val NeonLightBgMid = Color(0xFFE7DEFF)
val NeonLightBgBottom = Color(0xFFF5FAFF)

val NeonCyan = Color(0xFF00F5FF)
val NeonCyanAccessibleLight = Color(0xFF006B75)
val NeonPurple = Color(0xFFB026FF)
val NeonPurpleAccessibleLight = Color(0xFF7B12C4)
val NeonGreen = Color(0xFF00FF9D)
val NeonGreenAccessibleLight = Color(0xFF007E4D)
val NeonYellow = Color(0xFFFFE500)
val NeonYellowAccessibleLight = Color(0xFF9C7800)
val NeonOrange = Color(0xFFFF8A00)
val NeonOrangeAccessibleLight = Color(0xFFB85600)
val NeonRed = Color(0xFFFF2E63)
val NeonRedAccessibleLight = Color(0xFFC41042)

val DarkGlassSurface = Color(0x14FFFFFF)
val DarkGlassSurfaceElevated = Color(0x21FFFFFF)
val LightGlassSurface = Color(0xCCFFFFFF)
val LightGlassSurfaceElevated = Color(0xE8FFFFFF)

val DarkTextPrimary = Color(0xFFF4F7FF)
val DarkTextSecondary = Color(0xFFB5C2DC)
val LightTextPrimary = Color(0xFF0B1026)
val LightTextSecondary = Color(0xFF3F4B6E)

fun pingStatusColor(status: PingStatus, isDark: Boolean): Color = when (status) {
  PingStatus.OPTIMAL -> if (isDark) NeonGreen else NeonGreenAccessibleLight
  PingStatus.GOOD -> if (isDark) NeonYellow else NeonYellowAccessibleLight
  PingStatus.FAIR -> if (isDark) NeonOrange else NeonOrangeAccessibleLight
  PingStatus.HIGH, PingStatus.OFFLINE, PingStatus.FAILED -> if (isDark) NeonRed else NeonRedAccessibleLight
  PingStatus.PROBING, PingStatus.INITIALIZING -> if (isDark) NeonCyan else NeonCyanAccessibleLight
  PingStatus.STALE -> if (isDark) NeonOrange else NeonOrangeAccessibleLight
  PingStatus.UNAVAILABLE -> if (isDark) NeonPurple else NeonPurpleAccessibleLight
  PingStatus.UNTESTED -> if (isDark) DarkTextSecondary else LightTextSecondary
}

fun pingMsColor(pingMs: Int?, isDark: Boolean): Color {
  if (pingMs == null || pingMs < 0) return if (isDark) DarkTextSecondary else LightTextSecondary
  return when {
    pingMs <= 40 -> if (isDark) NeonGreen else NeonGreenAccessibleLight
    pingMs <= 80 -> if (isDark) NeonYellow else NeonYellowAccessibleLight
    pingMs <= 120 -> if (isDark) NeonOrange else NeonOrangeAccessibleLight
    else -> if (isDark) NeonRed else NeonRedAccessibleLight
  }
}
