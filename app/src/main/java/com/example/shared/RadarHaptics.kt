package com.example.shared

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.core.content.ContextCompat

data class HapticWaveformSpec(
  val timingsMs: LongArray,
  val amplitudes: IntArray
) {
  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other !is HapticWaveformSpec) return false
    return timingsMs.contentEquals(other.timingsMs) && amplitudes.contentEquals(other.amplitudes)
  }

  override fun hashCode(): Int = 31 * timingsMs.contentHashCode() + amplitudes.contentHashCode()
}

/**
 * Tactile haptic & physical vibration engine:
 * - Heavy physical thud on primary scan actions
 * - Ultra-subtle micro-tick when scrolling through server cards
 * - Expressive double-pulse confirmation waveform when a scan/stress test completes
 */
object RadarHaptics {

  val SUCCESS_WAVEFORM = HapticWaveformSpec(
    timingsMs = longArrayOf(0L, 24L, 55L, 44L),
    amplitudes = intArrayOf(0, 145, 0, 235)
  )

  val HEAVY_THUD_MS = 38L
  val HEAVY_THUD_AMPLITUDE = 225

  val SCROLL_TICK_MS = 9L
  val SCROLL_TICK_AMPLITUDE = 48

  val RELEASE_POP_MS = 14L
  val RELEASE_POP_AMPLITUDE = 95

  val ZOOM_DETENT_MS = 12L
  val ZOOM_DETENT_AMPLITUDE = 115

  fun performHeavyThud(context: Context, composeHaptics: HapticFeedback? = null) {
    val vibrated = vibrateOneShot(context, HEAVY_THUD_MS, HEAVY_THUD_AMPLITUDE, useHeavyEffect = true)
    if (!vibrated) {
      composeHaptics?.performHapticFeedback(HapticFeedbackType.LongPress)
    }
  }

  fun performScrollTick(context: Context, composeHaptics: HapticFeedback? = null) {
    val vibrated = vibrateOneShot(context, SCROLL_TICK_MS, SCROLL_TICK_AMPLITUDE, useTickEffect = true)
    if (!vibrated) {
      composeHaptics?.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }
  }

  fun performReleasePop(context: Context, composeHaptics: HapticFeedback? = null) {
    val vibrated = vibrateOneShot(context, RELEASE_POP_MS, RELEASE_POP_AMPLITUDE, useClickEffect = true)
    if (!vibrated) {
      composeHaptics?.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }
  }

  fun performZoomDetent(context: Context, composeHaptics: HapticFeedback? = null) {
    val vibrated = vibrateOneShot(context, ZOOM_DETENT_MS, ZOOM_DETENT_AMPLITUDE, useTickEffect = true)
    if (!vibrated) {
      composeHaptics?.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }
  }

  fun performSelectionTick(composeHaptics: HapticFeedback) {
    composeHaptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
  }

  fun performSuccessPattern(context: Context, composeHaptics: HapticFeedback? = null) {
    val vibrated = vibrateWaveform(context, SUCCESS_WAVEFORM)
    if (!vibrated) {
      composeHaptics?.performHapticFeedback(HapticFeedbackType.LongPress)
    }
  }

  private fun vibrateOneShot(
    context: Context,
    durationMs: Long,
    amplitude: Int,
    useHeavyEffect: Boolean = false,
    useTickEffect: Boolean = false,
    useClickEffect: Boolean = false
  ): Boolean {
    val vibrator = resolveVibrator(context) ?: return false
    return runCatching {
      if (!vibrator.hasVibrator()) return false
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val effect = when {
          useHeavyEffect -> VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK)
          useTickEffect -> VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
          useClickEffect -> VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
          else -> VibrationEffect.createOneShot(durationMs, amplitude)
        }
        vibrator.vibrate(effect)
      } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        val safeAmp = if (vibrator.hasAmplitudeControl()) amplitude else VibrationEffect.DEFAULT_AMPLITUDE
        vibrator.vibrate(VibrationEffect.createOneShot(durationMs, safeAmp))
      } else {
        @Suppress("DEPRECATION")
        vibrator.vibrate(durationMs)
      }
      true
    }.getOrDefault(false)
  }

  private fun vibrateWaveform(context: Context, spec: HapticWaveformSpec): Boolean {
    val vibrator = resolveVibrator(context) ?: return false
    return runCatching {
      if (!vibrator.hasVibrator()) return false
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        val effect = if (vibrator.hasAmplitudeControl()) {
          VibrationEffect.createWaveform(spec.timingsMs, spec.amplitudes, -1)
        } else {
          VibrationEffect.createWaveform(spec.timingsMs, -1)
        }
        vibrator.vibrate(effect)
      } else {
        @Suppress("DEPRECATION")
        vibrator.vibrate(spec.timingsMs, -1)
      }
      true
    }.getOrDefault(false)
  }

  private fun resolveVibrator(context: Context): Vibrator? {
    val hasPermission = ContextCompat.checkSelfPermission(
      context,
      Manifest.permission.VIBRATE
    ) == PackageManager.PERMISSION_GRANTED
    if (!hasPermission) return null

    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      val manager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
      manager?.defaultVibrator
    } else {
      @Suppress("DEPRECATION")
      context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }
  }
}

class RadarHapticController(
  private val context: Context,
  private val composeHaptics: HapticFeedback
) {
  fun heavyThud() = RadarHaptics.performHeavyThud(context, composeHaptics)
  fun scrollTick() = RadarHaptics.performScrollTick(context, composeHaptics)
  fun releasePop() = RadarHaptics.performReleasePop(context, composeHaptics)
  fun zoomDetent() = RadarHaptics.performZoomDetent(context, composeHaptics)
  fun selectionTick() = RadarHaptics.performSelectionTick(composeHaptics)
  fun successPattern() = RadarHaptics.performSuccessPattern(context, composeHaptics)
}

@Composable
fun rememberRadarHaptics(): RadarHapticController {
  val context = LocalContext.current
  val haptics = LocalHapticFeedback.current
  return remember(context, haptics) {
    RadarHapticController(context, haptics)
  }
}
