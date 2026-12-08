package com.example.features.map

import android.util.Log
import java.util.Locale

data class MapPerfSnapshot(
  val projectionPathMs: Double = 0.0,
  val staticContinentDrawMs: Double = 0.0,
  val glowShadowDrawMs: Double = 0.0,
  val particlesAndOverlayMs: Double = 0.0,
  val totalFrameMs: Double = 0.0,
  val staticCacheHit: Boolean = false
)

/**
 * High-precision System.nanoTime() performance instrumentation for the Equal Earth Compose Canvas.
 * Logs projection path calculation, static continent drawing, neon glow/shadow passes,
 * and animated pulse/particle overlay timings to Logcat under tag "MapPerf".
 */
object MapPerfTracker {

  private const val TAG = "MapPerf"
  private const val LOG_INTERVAL_FRAMES = 30
  private const val SLOW_FRAME_THRESHOLD_MS = 8.0

  private var frameCounter = 0L
  private var lastProjectionMs = 0.0
  private var lastStaticDrawMs = 0.0
  private var lastGlowShadowMs = 0.0
  private var lastCacheHit = false

  fun nsToMs(elapsedNs: Long): Double = elapsedNs / 1_000_000.0

  fun recordBackgroundPathBuild(featureCount: Int, ringCount: Int, elapsedNs: Long) {
    val ms = nsToMs(elapsedNs)
    lastProjectionMs = ms
    safeLogDebug(
      String.format(
        Locale.US,
        "BG Path pre-calc: features=%d rings=%d projectionPathMs=%.2f ms (off main thread)",
        featureCount,
        ringCount,
        ms
      )
    )
  }

  fun recordStaticCacheRebuild(
    projectionPathMs: Double,
    staticContinentDrawMs: Double,
    glowShadowDrawMs: Double
  ) {
    lastProjectionMs = projectionPathMs
    lastStaticDrawMs = staticContinentDrawMs
    lastGlowShadowMs = glowShadowDrawMs
    lastCacheHit = false
    safeLogDebug(
      String.format(
        Locale.US,
        "Static ImageBitmap cache rebuilt | projectionPathMs=%.2f ms | staticContinentDrawMs=%.2f ms | glowShadowDrawMs=%.2f ms",
        projectionPathMs,
        staticContinentDrawMs,
        glowShadowDrawMs
      )
    )
  }

  fun recordOverlayFrame(
    particlesAndOverlayMs: Double,
    staticBlitMs: Double,
    usedStaticCache: Boolean
  ): MapPerfSnapshot {
    frameCounter++
    val effectiveStaticMs = if (usedStaticCache) staticBlitMs else lastStaticDrawMs
    val effectiveGlowMs = if (usedStaticCache) 0.0 else lastGlowShadowMs
    val totalMs = staticBlitMs + particlesAndOverlayMs

    val snapshot = MapPerfSnapshot(
      projectionPathMs = if (usedStaticCache) 0.0 else lastProjectionMs,
      staticContinentDrawMs = effectiveStaticMs,
      glowShadowDrawMs = effectiveGlowMs,
      particlesAndOverlayMs = particlesAndOverlayMs,
      totalFrameMs = totalMs,
      staticCacheHit = usedStaticCache
    )

    if (frameCounter % LOG_INTERVAL_FRAMES == 0L || totalMs > SLOW_FRAME_THRESHOLD_MS) {
      safeLogDebug(
        String.format(
          Locale.US,
          "Frame #%d | cacheHit=%s | projectionPathMs=%.2f ms | staticDrawMs=%.2f ms | glowShadowMs=%.2f ms | pulseParticlesMs=%.2f ms | total=%.2f ms",
          frameCounter,
          usedStaticCache,
          snapshot.projectionPathMs,
          snapshot.staticContinentDrawMs,
          snapshot.glowShadowDrawMs,
          snapshot.particlesAndOverlayMs,
          snapshot.totalFrameMs
        )
      )
    }

    return snapshot
  }

  private fun safeLogDebug(message: String) {
    runCatching { Log.d(TAG, message) }
  }
}
