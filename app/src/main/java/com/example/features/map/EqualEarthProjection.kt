package com.example.features.map

import androidx.compose.ui.geometry.Offset
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Equal Earth pseudocylindrical equal-area map projection (Šavrič, Patterson, & Jenny, 2018).
 * Converts geographic (latitude, longitude) in degrees to planar X/Y coordinates for Compose Canvas.
 */
object EqualEarthProjection {

  private const val A1 = 1.340264
  private const val A2 = -0.081106
  private const val A3 = 0.000893
  private const val A4 = 0.003796
  private val M = sqrt(3.0) / 2.0

  // Maximum X occurs at equator (theta = 0) and lon = ±180° (±PI rad)
  val MAX_X: Double = (2.0 * sqrt(3.0) * PI) / (3.0 * A1)
  // Maximum Y occurs at poles (lat = ±90°, theta = ±PI/3)
  val MAX_Y: Double = rawYFromTheta(PI / 3.0)
  val ASPECT_RATIO: Float = (MAX_X / MAX_Y).toFloat()

  private fun rawYFromTheta(theta: Double): Double {
    val t2 = theta * theta
    val t6 = t2 * t2 * t2
    val t8 = t6 * t2
    return theta * (A1 + A2 * t2 + A3 * t6 + A4 * t8)
  }

  /**
   * Projects (latDeg, lonDeg) into raw Equal Earth unit-sphere coordinates (x, y).
   */
  fun projectRaw(latDeg: Double, lonDeg: Double): Pair<Double, Double> {
    val clampedLat = latDeg.coerceIn(-90.0, 90.0)
    val clampedLon = lonDeg.coerceIn(-180.0, 180.0)
    val phi = Math.toRadians(clampedLat)
    val lambda = Math.toRadians(clampedLon)

    val sinTheta = (M * sin(phi)).coerceIn(-1.0, 1.0)
    val theta = asin(sinTheta)
    val t2 = theta * theta
    val t6 = t2 * t2 * t2
    val t8 = t6 * t2

    val denom = 3.0 * (9.0 * A4 * t8 + 7.0 * A3 * t6 + 3.0 * A2 * t2 + A1)
    val x = (2.0 * sqrt(3.0) * lambda * cos(theta)) / denom
    val y = theta * (A1 + A2 * t2 + A3 * t6 + A4 * t8)
    return x to y
  }

  /**
   * Projects (latDeg, lonDeg) into normalized [0f, 1f] viewport space where
   * (0, 0) is top-left (-180°, +90°) and (1, 1) is bottom-right (+180°, -90°).
   */
  fun projectNormalized(latDeg: Double, lonDeg: Double): Pair<Float, Float> {
    val (x, y) = projectRaw(latDeg, lonDeg)
    val normX = ((x + MAX_X) / (2.0 * MAX_X)).toFloat().coerceIn(0f, 1f)
    val normY = ((MAX_Y - y) / (2.0 * MAX_Y)).toFloat().coerceIn(0f, 1f)
    return normX to normY
  }

  fun fitSize(width: Float, height: Float): Pair<Float, Float> {
    if (width <= 0f || height <= 0f) return 0f to 0f
    val isPortrait = height > width
    val widthRatio = if (isPortrait) 1.08f else 0.98f
    val availW = width * widthRatio
    val availH = height * 0.96f
    val fitW = min(availW, availH * ASPECT_RATIO)
    val fitH = fitW / ASPECT_RATIO
    return fitW to fitH
  }

  fun normalizedToCanvas(
    normX: Float,
    normY: Float,
    width: Float,
    height: Float,
    zoom: Float,
    pan: Offset
  ): Offset {
    val (fitW, fitH) = fitSize(width, height)
    val mapLeft = (width - fitW) / 2f
    val mapTop = (height - fitH) / 2f
    val baseX = mapLeft + normX * fitW
    val baseY = mapTop + normY * fitH
    val cx = width / 2f
    val cy = height / 2f
    return Offset(
      x = cx + (baseX - cx) * zoom + pan.x,
      y = cy + (baseY - cy) * zoom + pan.y
    )
  }

  fun projectToCanvas(
    latDeg: Double,
    lonDeg: Double,
    width: Float,
    height: Float,
    zoom: Float,
    pan: Offset
  ): Offset {
    val (normX, normY) = projectNormalized(latDeg, lonDeg)
    return normalizedToCanvas(normX, normY, width, height, zoom, pan)
  }

  fun calculatePanToCenter(
    latDeg: Double,
    lonDeg: Double,
    width: Float,
    height: Float,
    zoom: Float
  ): Offset {
    val (normX, normY) = projectNormalized(latDeg, lonDeg)
    val (fitW, fitH) = fitSize(width, height)
    val mapLeft = (width - fitW) / 2f
    val mapTop = (height - fitH) / 2f
    val baseX = mapLeft + normX * fitW
    val baseY = mapTop + normY * fitH
    val cx = width / 2f
    val cy = height / 2f
    return clampPan(
      pan = Offset(x = -(baseX - cx) * zoom, y = -(baseY - cy) * zoom),
      width = width,
      height = height,
      zoom = zoom
    )
  }

  fun clampPan(pan: Offset, width: Float, height: Float, zoom: Float): Offset {
    val (fitW, fitH) = fitSize(width, height)
    val maxPanX = ((fitW * zoom - width) / 2f + width * 0.14f).coerceAtLeast(fitW * zoom * 0.18f)
    val maxPanY = ((fitH * zoom - height) / 2f + height * 0.14f).coerceAtLeast(fitH * zoom * 0.18f)
    return Offset(
      x = pan.x.coerceIn(-maxPanX, maxPanX),
      y = pan.y.coerceIn(-maxPanY, maxPanY)
    )
  }
}
