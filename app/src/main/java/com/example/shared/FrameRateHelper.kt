package com.example.shared

import android.os.Build
import android.view.View
import android.view.Window
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.platform.LocalView

/**
 * Applies Android 15+ (API 35+) Adaptive Refresh Rate (ARR) hints so animations,
 * scrolling, and Compose Canvas overlays can sustain 90Hz/120Hz+ without 60Hz throttling.
 */
fun applyWindowHighRefreshRateHint(window: Window?) {
  window ?: return
  if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
    runCatching {
      window.isFrameRatePowerSavingsBalanced = false
    }
  }
}

/**
 * Requests the high refresh rate category from Android 15+ Display/Window compositor
 * while the hosting composable is active in the composition tree.
 */
fun Modifier.preferredHighFrameRate(): Modifier = composed {
  if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
    val view = LocalView.current
    DisposableEffect(view) {
      val previous = runCatching { view.requestedFrameRate }.getOrNull()
      runCatching {
        view.requestedFrameRate = View.REQUESTED_FRAME_RATE_CATEGORY_HIGH
      }
      onDispose {
        if (previous != null) {
          runCatching { view.requestedFrameRate = previous }
        }
      }
    }
  }
  this
}
