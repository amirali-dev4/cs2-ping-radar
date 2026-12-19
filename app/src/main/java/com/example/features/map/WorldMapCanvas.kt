package com.example.features.map

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas as UiCanvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.core.model.MeasurementState
import com.example.core.model.SdrPopWithPing
import com.example.shared.preferredHighFrameRate
import com.example.ui.theme.LocalRadarColors
import com.example.ui.theme.RadarExtendedColors
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlin.math.abs
import kotlin.math.hypot

private val TURQUOISE_DARK = Color(0xFF00F5D4)
private val TURQUOISE_LIGHT = Color(0xFF00897B)
private const val ARC_DASH_PERIOD = 28f
private const val ARC_DASH_STEPS = 112

fun mapPinColor(item: SdrPopWithPing, colors: RadarExtendedColors): Color {
  val result = item.pingResult
  return when {
    item.isProbing -> colors.accentCyan
    result == null || result.measurementState == MeasurementState.UNAVAILABLE ->
      colors.accentPurple.copy(alpha = 0.85f)
    result.measurementState == MeasurementState.INITIALIZING -> colors.accentCyan
    result.isLegacy || result.measurementState == MeasurementState.STALE -> colors.accentOrange
    !result.hasValidRtt -> colors.accentRed
    (result.avgPingMs ?: Int.MAX_VALUE) <= 80 -> if (colors.isDark) TURQUOISE_DARK else TURQUOISE_LIGHT
    else -> colors.accentYellow
  }
}

private class BlitTimingHolder(var lastBlitMs: Double = 0.0)

@Immutable
private data class CachedArcGeometry(
  val startPt: Offset,
  val ctrlPt: Offset,
  val endPt: Offset,
  val path: Path,
  val arcColor: Color,
  val isActiveProbe: Boolean
)

@Immutable
private data class CachedLabelPlacement(
  val textLayout: TextLayoutResult,
  val topLeft: Offset,
  val isHighlighted: Boolean
)

@Immutable
private data class CachedClusterBadge(
  val cluster: MapCluster,
  val clusterColor: Color,
  val countLayout: TextLayoutResult
)

@Immutable
private data class CachedOverlayLayout(
  val originPt: Offset,
  val arcs: List<CachedArcGeometry>,
  val drawOrder: List<MapCluster>,
  val clusterBadges: Map<String, CachedClusterBadge>,
  val labels: List<CachedLabelPlacement>
)

private class CachedArcRenderAssets(
  val arc: CachedArcGeometry,
  val outerGlowColor: Color,
  val haloBrush: Brush,
  val coreBrush: Brush,
  val dashColor: Color,
  val outerStroke: Stroke,
  val haloStroke: Stroke,
  val coreStroke: Stroke,
  val particleCount: Int,
  val particleGlowRadius: Float,
  val particleCoreRadius: Float
)

@Composable
fun EqualEarthMapCanvas(
  staticPaths: StaticWorldPaths?,
  geoFeatures: ImmutableList<GeoProjectedFeature>,
  popNodes: ImmutableList<MapPopNode>,
  originLat: Double,
  originLon: Double,
  zoomProvider: () -> Float,
  panProvider: () -> Offset,
  canvasSize: IntSize,
  selectedPopId: String?,
  onCanvasSizeChanged: (IntSize) -> Unit,
  onTransformGesture: (Offset, Float) -> Unit,
  onDoubleTap: (Offset) -> Unit,
  onSelectPop: (String) -> Unit,
  onClusterTap: (MapCluster) -> Unit,
  modifier: Modifier = Modifier
) {
  val transformState = rememberTransformableState { zoomChange, panChange, _ ->
    onTransformGesture(panChange, zoomChange)
  }
  val blitTimingHolder = remember { BlitTimingHolder() }
  val currentZoomProvider by rememberUpdatedState(zoomProvider)
  val currentPanProvider by rememberUpdatedState(panProvider)

  Box(
    modifier = modifier
      .fillMaxSize()
      .preferredHighFrameRate()
      .onSizeChanged(onCanvasSizeChanged)
      .transformable(state = transformState)
      .pointerInput(popNodes, selectedPopId) {
        detectTapGestures(
          onDoubleTap = onDoubleTap,
          onTap = { tapOffset ->
            val w = size.width.toFloat()
            val h = size.height.toFloat()
            if (w <= 0f || h <= 0f) return@detectTapGestures

            val clusters = MapViewModel.clusterNodes(
              nodes = popNodes,
              width = w,
              height = h,
              zoom = currentZoomProvider(),
              pan = currentPanProvider(),
              baseClusterRadiusPx = 28.dp.toPx(),
              selectedPopId = selectedPopId
            )

            var bestCluster: MapCluster? = null
            var bestDist = Float.MAX_VALUE
            val hitRadius = 42.dp.toPx()

            clusters.forEach { cluster ->
              val d = hypot(cluster.center.x - tapOffset.x, cluster.center.y - tapOffset.y)
              if (d <= hitRadius && d < bestDist) {
                bestDist = d
                bestCluster = cluster
              }
            }

            bestCluster?.let { hit ->
              if (hit.isSingle) {
                onSelectPop(hit.primary.item.pop.id)
              } else {
                onClusterTap(hit)
              }
            }
          }
        )
      }
      .testTag("world_map_canvas")
  ) {
    // Layer 1: drawWithCache-backed Equal Earth globe + continents + neon shadows/glows.
    // Rebuilds overview bitmap & shaders ONLY on path/size/theme change (0 allocations on pan/zoom).
    StaticEqualEarthMapLayer(
      staticPaths = staticPaths,
      geoFeatures = geoFeatures,
      zoomProvider = zoomProvider,
      panProvider = panProvider,
      blitTimingHolder = blitTimingHolder
    )

    // Layer 2: Isolated 120fps overlay layer reading animation State<Float> strictly in onDrawBehind.
    // All Brushes, PathEffects, and Strokes are pre-built once in drawWithCache.
    MapAnimatedOverlayLayer(
      staticPaths = staticPaths,
      popNodes = popNodes,
      originLat = originLat,
      originLon = originLon,
      zoomProvider = zoomProvider,
      panProvider = panProvider,
      canvasSize = canvasSize,
      selectedPopId = selectedPopId,
      hasStaticCache = staticPaths != null,
      blitTimingHolder = blitTimingHolder
    )
  }
}

@Composable
private fun StaticEqualEarthMapLayer(
  staticPaths: StaticWorldPaths?,
  geoFeatures: ImmutableList<GeoProjectedFeature>,
  zoomProvider: () -> Float,
  panProvider: () -> Offset,
  blitTimingHolder: BlitTimingHolder
) {
  val colors = LocalRadarColors.current
  val offscreenDrawScope = remember { CanvasDrawScope() }

  val cacheModifier = remember(staticPaths, geoFeatures, colors.isDark) {
    Modifier
      .fillMaxSize()
      .drawWithCache {
        val w = size.width
        val h = size.height
        val pxW = w.toInt().coerceAtLeast(1)
        val pxH = h.toInt().coerceAtLeast(1)

        if (w <= 0f || h <= 0f) {
          return@drawWithCache onDrawBehind { }
        }

        val pathsReady = staticPaths != null &&
          abs(staticPaths.width - w) < 1f &&
          abs(staticPaths.height - h) < 1f

        val projStartNs = System.nanoTime()
        val resolvedPaths = if (pathsReady) {
          staticPaths
        } else {
          buildFallbackStaticPaths(geoFeatures, w, h)
        }
        val projectionPathMs = if (pathsReady) {
          0.0
        } else {
          MapPerfTracker.nsToMs(System.nanoTime() - projStartNs)
        }

        val cx = w / 2f
        val cy = h / 2f

        val globeBrush = Brush.radialGradient(
          colors = if (colors.isDark) {
            listOf(Color(0xFF0E173B), Color(0xFF060B20), Color(0xFF030614))
          } else {
            listOf(Color(0xFFF3F8FF), Color(0xFFDCE8FC))
          },
          center = Offset(cx, cy),
          radius = (w * 0.55f).coerceAtLeast(1f)
        )
        val gridColor = colors.accentCyan.copy(alpha = if (colors.isDark) 0.08f else 0.14f)
        val majorGridColor = colors.accentCyan.copy(alpha = if (colors.isDark) 0.20f else 0.24f)
        val equatorDash = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f)

        val landGradientBrush = if (colors.isDark) {
          Brush.linearGradient(
            colors = listOf(Color(0xFF1D2B5B), Color(0xFF111A3B), Color(0xFF0A0F27)),
            start = Offset.Zero,
            end = Offset(w, h)
          )
        } else {
          Brush.linearGradient(
            colors = listOf(Color(0xFFE3ECFF), Color(0xFFC6D6F7)),
            start = Offset.Zero,
            end = Offset(w, h)
          )
        }

        val shadowDxBase = 1.8.dp.toPx()
        val shadowDyBase = 2.8.dp.toPx()
        val shadowColor = if (colors.isDark) {
          Color.Black.copy(alpha = 0.48f)
        } else {
          Color(0xFF1E293B).copy(alpha = 0.12f)
        }
        val neonBloomColor = colors.accentCyan.copy(alpha = if (colors.isDark) 0.14f else 0.10f)
        val borderBrush = Brush.linearGradient(
          colors = listOf(
            colors.accentCyan.copy(alpha = if (colors.isDark) 0.85f else 0.78f),
            colors.accentPurple.copy(alpha = if (colors.isDark) 0.75f else 0.70f)
          ),
          start = Offset.Zero,
          end = Offset(w, h)
        )
        val rimBrush = Brush.linearGradient(
          listOf(
            colors.accentCyan.copy(alpha = 0.35f),
            colors.accentPurple.copy(alpha = 0.35f)
          )
        )

        val minorGridStrokePx = 0.65.dp.toPx()
        val majorGridStrokePx = 1.0.dp.toPx()
        val bloomStrokePx = 3.2.dp.toPx()
        val borderStrokePx = 1.15.dp.toPx()
        val rimStrokePx = 1.4.dp.toPx()

        val minorGridStroke1x = Stroke(width = minorGridStrokePx)
        val majorGridStroke1x = Stroke(width = majorGridStrokePx)
        val equatorStroke1x = Stroke(width = majorGridStrokePx, pathEffect = equatorDash)
        val bloomStroke1x = Stroke(width = bloomStrokePx, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val borderStroke1x = Stroke(width = borderStrokePx, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val rimStroke1x = Stroke(width = rimStrokePx)

        // Build crisp 1x overview ImageBitmap ONCE per geometry/size/theme
        val overviewBitmap = ImageBitmap(pxW, pxH, ImageBitmapConfig.Argb8888)
        var staticContinentDrawMs = 0.0
        var glowShadowDrawMs = 0.0

        offscreenDrawScope.draw(
          density = this,
          layoutDirection = layoutDirection,
          canvas = UiCanvas(overviewBitmap),
          size = size
        ) {
          val staticStartNs = System.nanoTime()
          drawPath(path = resolvedPaths.globePath, brush = globeBrush)
          drawPath(path = resolvedPaths.meridiansPath, color = gridColor, style = minorGridStroke1x)
          drawPath(path = resolvedPaths.primeMeridianPath, color = majorGridColor, style = majorGridStroke1x)
          drawPath(path = resolvedPaths.parallelsPath, color = gridColor, style = minorGridStroke1x)
          drawPath(path = resolvedPaths.equatorPath, color = majorGridColor, style = equatorStroke1x)
          drawPath(path = resolvedPaths.mergedCountriesPath, brush = landGradientBrush)
          staticContinentDrawMs = MapPerfTracker.nsToMs(System.nanoTime() - staticStartNs)

          val glowStartNs = System.nanoTime()
          withTransform({
            translate(left = shadowDxBase, top = shadowDyBase)
          }) {
            drawPath(path = resolvedPaths.mergedCountriesPath, color = shadowColor)
          }
          drawPath(path = resolvedPaths.mergedCountriesPath, color = neonBloomColor, style = bloomStroke1x)
          drawPath(path = resolvedPaths.mergedCountriesPath, brush = borderBrush, style = borderStroke1x)
          drawPath(path = resolvedPaths.globePath, brush = rimBrush, style = rimStroke1x)
          glowShadowDrawMs = MapPerfTracker.nsToMs(System.nanoTime() - glowStartNs)
        }

        MapPerfTracker.recordStaticCacheRebuild(
          projectionPathMs = projectionPathMs,
          staticContinentDrawMs = staticContinentDrawMs,
          glowShadowDrawMs = glowShadowDrawMs
        )

        // State reads zoomProvider()/panProvider() happen strictly in onDrawBehind (Draw phase only).
        onDrawBehind {
          val blitStartNs = System.nanoTime()
          val zoom = zoomProvider()
          val pan = panProvider()

          if (zoom <= 1.01f && pan == Offset.Zero) {
            drawImage(overviewBitmap)
          } else {
            val invZoom = 1f / zoom.coerceAtLeast(1f)
            withTransform({
              translate(left = cx + pan.x, top = cy + pan.y)
              scale(scaleX = zoom, scaleY = zoom, pivot = Offset.Zero)
              translate(left = -cx, top = -cy)
            }) {
              drawPath(path = resolvedPaths.globePath, brush = globeBrush)
              drawPath(
                path = resolvedPaths.meridiansPath,
                color = gridColor,
                style = Stroke(width = minorGridStrokePx * invZoom)
              )
              drawPath(
                path = resolvedPaths.primeMeridianPath,
                color = majorGridColor,
                style = Stroke(width = majorGridStrokePx * invZoom)
              )
              drawPath(
                path = resolvedPaths.parallelsPath,
                color = gridColor,
                style = Stroke(width = minorGridStrokePx * invZoom)
              )
              drawPath(
                path = resolvedPaths.equatorPath,
                color = majorGridColor,
                style = Stroke(width = majorGridStrokePx * invZoom, pathEffect = equatorDash)
              )
              drawPath(path = resolvedPaths.mergedCountriesPath, brush = landGradientBrush)

              withTransform({
                translate(left = shadowDxBase * invZoom, top = shadowDyBase * invZoom)
              }) {
                drawPath(path = resolvedPaths.mergedCountriesPath, color = shadowColor)
              }

              drawPath(
                path = resolvedPaths.mergedCountriesPath,
                color = neonBloomColor,
                style = Stroke(width = bloomStrokePx * invZoom, cap = StrokeCap.Round, join = StrokeJoin.Round)
              )
              drawPath(
                path = resolvedPaths.mergedCountriesPath,
                brush = borderBrush,
                style = Stroke(width = borderStrokePx * invZoom, cap = StrokeCap.Round, join = StrokeJoin.Round)
              )
              drawPath(
                path = resolvedPaths.globePath,
                brush = rimBrush,
                style = Stroke(width = rimStrokePx * invZoom)
              )
            }
          }
          blitTimingHolder.lastBlitMs = MapPerfTracker.nsToMs(System.nanoTime() - blitStartNs)
        }
      }
  }

  Spacer(modifier = cacheModifier)
}

@Composable
private fun MapAnimatedOverlayLayer(
  staticPaths: StaticWorldPaths?,
  popNodes: ImmutableList<MapPopNode>,
  originLat: Double,
  originLon: Double,
  zoomProvider: () -> Float,
  panProvider: () -> Offset,
  canvasSize: IntSize,
  selectedPopId: String?,
  hasStaticCache: Boolean,
  blitTimingHolder: BlitTimingHolder
) {
  val colors = LocalRadarColors.current
  val density = LocalDensity.current
  val textMeasurer = rememberTextMeasurer()

  // Isolated InfiniteTransition: read .value ONLY inside onDrawBehind so composables never recompose at 120fps.
  val infiniteTransition = rememberInfiniteTransition(label = "equalEarthOverlay")
  val arcPhaseState: State<Float> = infiniteTransition.animateFloat(
    initialValue = 0f,
    targetValue = ARC_DASH_PERIOD,
    animationSpec = infiniteRepeatable(
      animation = tween(durationMillis = 1200, easing = LinearEasing),
      repeatMode = RepeatMode.Restart
    ),
    label = "arcDash"
  )
  val radarPulseState: State<Float> = infiniteTransition.animateFloat(
    initialValue = 0f,
    targetValue = 1f,
    animationSpec = infiniteRepeatable(
      animation = tween(durationMillis = 2200, easing = LinearEasing),
      repeatMode = RepeatMode.Restart
    ),
    label = "radarBeaconPulse"
  )
  val particleTravelState: State<Float> = infiniteTransition.animateFloat(
    initialValue = 0f,
    targetValue = 1f,
    animationSpec = infiniteRepeatable(
      animation = tween(durationMillis = 1650, easing = LinearEasing),
      repeatMode = RepeatMode.Restart
    ),
    label = "bezierOrbitalParticles"
  )
  val borderElevationGlowState: State<Float> = infiniteTransition.animateFloat(
    initialValue = 0f,
    targetValue = 1f,
    animationSpec = infiniteRepeatable(
      animation = tween(durationMillis = 3200, easing = LinearEasing),
      repeatMode = RepeatMode.Reverse
    ),
    label = "continentElevationGlow"
  )

  val zoom = zoomProvider()
  val pan = panProvider()

  // Pre-compute clustering, Bezier arc paths, and text measurements only when viewport or POP data changes.
  val overlayLayout = remember(
    popNodes,
    originLat,
    originLon,
    zoom,
    pan,
    canvasSize,
    selectedPopId,
    colors.isDark,
    density
  ) {
    buildCachedOverlayLayout(
      popNodes = popNodes,
      originLat = originLat,
      originLon = originLon,
      zoom = zoom,
      pan = pan,
      canvasSize = canvasSize,
      selectedPopId = selectedPopId,
      colors = colors,
      textMeasurer = textMeasurer,
      clusterRadiusPx = with(density) { 28.dp.toPx() },
      originReservePx = with(density) { 16.dp.toPx() },
      selectedPinRadiusPx = with(density) { 9.dp.toPx() },
      defaultPinRadiusPx = with(density) { 6.5.dp.toPx() },
      labelPadPx = with(density) { 4.dp.toPx() }
    )
  }

  val overlayCacheModifier = remember(staticPaths, overlayLayout, colors.isDark, selectedPopId, hasStaticCache) {
    Modifier
      .fillMaxSize()
      .drawWithCache {
        if (size.width <= 0f || size.height <= 0f || overlayLayout == null) {
          return@drawWithCache onDrawBehind { }
        }

        val cx = size.width / 2f
        val cy = size.height / 2f
        val pathsMatch = staticPaths != null &&
          abs(staticPaths.width - size.width) < 1f &&
          abs(staticPaths.height - size.height) < 1f
        val elevStrokeOuter = Stroke(width = 7.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val elevStrokeInner = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val elevOuterColor = colors.accentCyan
        val elevInnerColor = colors.accentPurple

        // Pre-compute all Brushes, PathEffects, and Strokes once per layout (0 allocations per 120Hz frame)
        val originRingRadii = floatArrayOf(20.dp.toPx(), 38.dp.toPx())
        val originRingColor = colors.accentPurple.copy(alpha = 0.22f)
        val originRingStroke = Stroke(
          width = 1.dp.toPx(),
          pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 5f), 0f)
        )
        val originRippleStroke = Stroke(width = 1.6.dp.toPx())
        val originRippleBase = 7.dp.toPx()
        val originGlowRadius = 20.dp.toPx()
        val originGlowBrush = Brush.radialGradient(
          colors = listOf(colors.accentPurple.copy(alpha = 0.78f), Color.Transparent),
          center = Offset.Zero,
          radius = originGlowRadius
        )
        val originCoreOuterRadius = 7.dp.toPx()
        val originCoreInnerRadius = 3.dp.toPx()

        val arcDashPattern = floatArrayOf(16f, 12f)
        val arcDashStrokeWidthPx = 2.4.dp.toPx()
        val arcDashStrokes = Array(ARC_DASH_STEPS) { step ->
          val phase = (step.toFloat() / ARC_DASH_STEPS.toFloat()) * ARC_DASH_PERIOD
          Stroke(
            width = arcDashStrokeWidthPx,
            cap = StrokeCap.Round,
            pathEffect = PathEffect.dashPathEffect(arcDashPattern, -phase)
          )
        }

        val particleGlowActiveRadius = 17.5.dp.toPx()
        val particleGlowSelectedRadius = 15.5.dp.toPx()
        val particleCoreActiveRadius = 4.6.dp.toPx()
        val particleCoreSelectedRadius = 4.2.dp.toPx()
        val particleActiveBrush = Brush.radialGradient(
          colors = listOf(
            Color.White,
            TURQUOISE_DARK.copy(alpha = 0.95f),
            colors.accentPurple.copy(alpha = 0.45f),
            Color.Transparent
          ),
          center = Offset.Zero,
          radius = particleGlowActiveRadius
        )
        val particleSelectedBrush = Brush.radialGradient(
          colors = listOf(
            Color.White,
            TURQUOISE_DARK.copy(alpha = 0.95f),
            colors.accentPurple.copy(alpha = 0.42f),
            Color.Transparent
          ),
          center = Offset.Zero,
          radius = particleGlowSelectedRadius
        )

        val arcAssets = overlayLayout.arcs.map { arc ->
          val active = arc.isActiveProbe
          CachedArcRenderAssets(
            arc = arc,
            outerGlowColor = colors.accentCyan.copy(alpha = if (active) 0.30f else 0.24f),
            haloBrush = Brush.linearGradient(
              listOf(
                colors.accentPurple.copy(alpha = 0.62f),
                colors.accentCyan.copy(alpha = 0.72f),
                arc.arcColor.copy(alpha = 0.62f)
              )
            ),
            coreBrush = Brush.linearGradient(
              listOf(colors.accentPurple, TURQUOISE_DARK, arc.arcColor)
            ),
            dashColor = Color.White.copy(alpha = if (active) 0.96f else 0.90f),
            outerStroke = Stroke(width = (if (active) 22 else 18).dp.toPx(), cap = StrokeCap.Round),
            haloStroke = Stroke(width = (if (active) 10.5 else 9.0).dp.toPx(), cap = StrokeCap.Round),
            coreStroke = Stroke(width = (if (active) 4.6 else 4.0).dp.toPx(), cap = StrokeCap.Round),
            particleCount = if (active) 3 else 2,
            particleGlowRadius = if (active) particleGlowActiveRadius else particleGlowSelectedRadius,
            particleCoreRadius = if (active) particleCoreActiveRadius else particleCoreSelectedRadius
          )
        }

        val pinRadiusHighlight = 6.8.dp.toPx()
        val pinRadiusOffline = 4.6.dp.toPx()
        val pinRadiusDefault = 5.6.dp.toPx()
        val pinRippleHighlightStroke = Stroke(width = 1.6.dp.toPx())
        val pinRippleDefaultStroke = Stroke(width = 1.0.dp.toPx())
        val pinSelectedRingStroke = Stroke(width = 1.5.dp.toPx())
        val pinSelectedRingOffset = 2.5.dp.toPx()

        // Cache radial halo Brushes keyed by (color, haloRadius) to eliminate ~40 shader allocs/frame
        val haloBrushCache = HashMap<Long, Brush>(16)
        fun getOrCreateHaloBrush(pinColor: Color, haloRadius: Float): Brush {
          val key = (pinColor.value.toLong() shl 1) xor haloRadius.toBits().toLong()
          return haloBrushCache.getOrPut(key) {
            Brush.radialGradient(
              colors = listOf(
                pinColor.copy(alpha = 0.65f),
                pinColor.copy(alpha = 0.14f),
                Color.Transparent
              ),
              center = Offset.Zero,
              radius = haloRadius
            )
          }
        }

        val clusterRadiusPx = 12.5.dp.toPx()
        val clusterHaloRadiusPx = clusterRadiusPx * 2.1f
        val clusterPulseStroke = Stroke(width = 1.4.dp.toPx())
        val clusterBorderStroke = Stroke(width = 2.dp.toPx())
        val clusterBgColor = if (colors.isDark) Color(0xE60B122E) else Color.White
        val clusterHaloCache = HashMap<Color, Brush>(8)
        overlayLayout.clusterBadges.values.forEach { badge ->
          val baseColor = badge.clusterColor
          clusterHaloCache.getOrPut(baseColor) {
            Brush.radialGradient(
              colors = listOf(baseColor.copy(alpha = 0.55f), Color.Transparent),
              center = Offset.Zero,
              radius = clusterHaloRadiusPx
            )
          }
        }

        val labelHighlightColor = Color.White
        val labelDefaultColor = colors.textPrimary.copy(alpha = 0.90f)

        onDrawBehind {
          val overlayStartNs = System.nanoTime()
          val arcPhase = arcPhaseState.value
          val radarPulsePhase = radarPulseState.value
          val particleTravel = particleTravelState.value
          val elevPulse = borderElevationGlowState.value

          // 0. Dynamic Elevation Glow along Continent Borders (sci-fi flight-map depth aura)
          if (pathsMatch && staticPaths != null) {
            val z = zoomProvider()
            val p = panProvider()
            val invZ = 1f / z.coerceAtLeast(1f)
            val outerGlowAlpha = (if (colors.isDark) 0.08f else 0.05f) + elevPulse * 0.14f
            val innerGlowAlpha = (if (colors.isDark) 0.18f else 0.12f) + elevPulse * 0.22f
            withTransform({
              translate(left = cx + p.x, top = cy + p.y)
              scale(scaleX = z, scaleY = z, pivot = Offset.Zero)
              translate(left = -cx, top = -cy)
            }) {
              drawPath(
                path = staticPaths.mergedCountriesPath,
                color = elevOuterColor.copy(alpha = outerGlowAlpha),
                style = if (z <= 1.01f) elevStrokeOuter else Stroke(
                  width = elevStrokeOuter.width * invZ,
                  cap = StrokeCap.Round,
                  join = StrokeJoin.Round
                )
              )
              drawPath(
                path = staticPaths.mergedCountriesPath,
                color = elevInnerColor.copy(alpha = innerGlowAlpha),
                style = if (z <= 1.01f) elevStrokeInner else Stroke(
                  width = elevStrokeInner.width * invZ,
                  cap = StrokeCap.Round,
                  join = StrokeJoin.Round
                )
              )
            }
          }

          // 1. Origin Beacon + Expanding Pulse
          val originPt = overlayLayout.originPt
          for (r in originRingRadii) {
            drawCircle(
              color = originRingColor,
              radius = r,
              center = originPt,
              style = originRingStroke
            )
          }
          drawCircle(
            color = colors.accentPurple.copy(alpha = (1f - radarPulsePhase) * 0.65f),
            radius = originRippleBase * (1.2f + radarPulsePhase * 2.5f),
            center = originPt,
            style = originRippleStroke
          )
          translate(left = originPt.x, top = originPt.y) {
            drawCircle(
              brush = originGlowBrush,
              radius = originGlowRadius,
              center = Offset.Zero
            )
          }
          drawCircle(color = colors.accentPurple, radius = originCoreOuterRadius, center = originPt)
          drawCircle(color = Color.White, radius = originCoreInnerRadius, center = originPt)

          // 2. Thicker Quadratic Bezier Arcs + Animated Packet Orbs with Comet Tails
          val dashStep = ((arcPhase / ARC_DASH_PERIOD) * ARC_DASH_STEPS)
            .toInt()
            .coerceIn(0, ARC_DASH_STEPS - 1)
          val dashStroke = arcDashStrokes[dashStep]

          for (asset in arcAssets) {
            val arc = asset.arc
            drawPath(path = arc.path, color = asset.outerGlowColor, style = asset.outerStroke)
            drawPath(path = arc.path, brush = asset.haloBrush, style = asset.haloStroke)
            drawPath(path = arc.path, brush = asset.coreBrush, style = asset.coreStroke)
            drawPath(path = arc.path, color = asset.dashColor, style = dashStroke)

            val particleBrush = if (arc.isActiveProbe) particleActiveBrush else particleSelectedBrush
            val count = asset.particleCount
            for (pIdx in 0 until count) {
              val headT = (particleTravel + pIdx.toFloat() / count.toFloat()) % 1f
              // Draw comet tail behind each animated packet orb
              for (trail in 3 downTo 1) {
                val tailT = (headT - trail * 0.026f).coerceIn(0f, 1f)
                val oneMinusTail = 1f - tailT
                val tx = oneMinusTail * oneMinusTail * arc.startPt.x +
                  2f * oneMinusTail * tailT * arc.ctrlPt.x +
                  tailT * tailT * arc.endPt.x
                val ty = oneMinusTail * oneMinusTail * arc.startPt.y +
                  2f * oneMinusTail * tailT * arc.ctrlPt.y +
                  tailT * tailT * arc.endPt.y
                val tailAlpha = (0.55f - trail * 0.14f).coerceAtLeast(0.12f)
                drawCircle(
                  color = TURQUOISE_DARK.copy(alpha = tailAlpha),
                  radius = asset.particleCoreRadius * (1f - trail * 0.2f),
                  center = Offset(tx, ty)
                )
              }

              val oneMinusT = 1f - headT
              val px = oneMinusT * oneMinusT * arc.startPt.x +
                2f * oneMinusT * headT * arc.ctrlPt.x +
                headT * headT * arc.endPt.x
              val py = oneMinusT * oneMinusT * arc.startPt.y +
                2f * oneMinusT * headT * arc.ctrlPt.y +
                headT * headT * arc.endPt.y

              translate(left = px, top = py) {
                drawCircle(
                  brush = particleBrush,
                  radius = asset.particleGlowRadius,
                  center = Offset.Zero
                )
              }
              drawCircle(
                color = Color.White,
                radius = asset.particleCoreRadius,
                center = Offset(px, py)
              )
              if (headT > 0.88f) {
                val impactT = ((headT - 0.88f) / 0.12f).coerceIn(0f, 1f)
                drawCircle(
                  color = Color.White.copy(alpha = (1f - impactT) * 0.72f),
                  radius = asset.particleGlowRadius * (0.6f + impactT * 1.1f),
                  center = arc.endPt,
                  style = originRippleStroke
                )
              }
            }
          }

          // 3. Clustered POP Beacons & Pulse Ripples (using cached RadialGradient Brushes)
          overlayLayout.drawOrder.forEachIndexed { idx, cluster ->
            if (cluster.isSingle) {
              val node = cluster.primary
              val item = node.item
              val pt = cluster.center
              val isSelected = item.pop.id == selectedPopId
              val isHighlight = isSelected || item.isProbing
              val pinColor = mapPinColor(item, colors)
              val baseRadius = when {
                isHighlight -> pinRadiusHighlight
                item.pingResult?.hasValidRtt != true -> pinRadiusOffline
                else -> pinRadiusDefault
              }

              val localPulse = (radarPulsePhase + idx * 0.11f) % 1f
              val rippleRadius = baseRadius * (1.2f + localPulse * if (isHighlight) 2.9f else 2.0f)
              val rippleAlpha = (1f - localPulse) * if (isHighlight) 0.80f else 0.42f
              drawCircle(
                color = pinColor.copy(alpha = rippleAlpha),
                radius = rippleRadius,
                center = pt,
                style = if (isHighlight) pinRippleHighlightStroke else pinRippleDefaultStroke
              )

              val haloRadius = baseRadius * if (isHighlight) 3.0f else 2.2f
              val haloBrush = getOrCreateHaloBrush(pinColor, haloRadius)
              translate(left = pt.x, top = pt.y) {
                drawCircle(brush = haloBrush, radius = haloRadius, center = Offset.Zero)
              }

              if (isSelected) {
                drawCircle(
                  color = Color.White.copy(alpha = 0.94f),
                  radius = baseRadius + pinSelectedRingOffset,
                  center = pt,
                  style = pinSelectedRingStroke
                )
              }

              drawCircle(color = pinColor, radius = baseRadius, center = pt)
              drawCircle(
                color = Color.White.copy(alpha = 0.90f),
                radius = baseRadius * 0.40f,
                center = pt
              )
            } else {
              val badge = overlayLayout.clusterBadges[cluster.id]
              if (badge != null) {
                val clusterColor = badge.clusterColor
                val center = cluster.center
                val localPulse = (radarPulsePhase + idx * 0.17f) % 1f

                drawCircle(
                  color = clusterColor.copy(alpha = (1f - localPulse) * 0.55f),
                  radius = clusterRadiusPx * (1.15f + localPulse * 1.4f),
                  center = center,
                  style = clusterPulseStroke
                )

                val haloBrush = clusterHaloCache[clusterColor]
                if (haloBrush != null) {
                  translate(left = center.x, top = center.y) {
                    drawCircle(brush = haloBrush, radius = clusterHaloRadiusPx, center = Offset.Zero)
                  }
                }

                drawCircle(color = clusterBgColor, radius = clusterRadiusPx, center = center)
                drawCircle(
                  color = clusterColor,
                  radius = clusterRadiusPx,
                  center = center,
                  style = clusterBorderStroke
                )

                val measured = badge.countLayout
                drawText(
                  textLayoutResult = measured,
                  color = clusterColor,
                  topLeft = Offset(
                    x = center.x - measured.size.width / 2f,
                    y = center.y - measured.size.height / 2f
                  )
                )
              }
            }
          }

          // 4. Pre-measured Collision-Free Labels
          for (label in overlayLayout.labels) {
            drawText(
              textLayoutResult = label.textLayout,
              color = if (label.isHighlighted) labelHighlightColor else labelDefaultColor,
              topLeft = label.topLeft
            )
          }

          val particlesAndOverlayMs = MapPerfTracker.nsToMs(System.nanoTime() - overlayStartNs)
          MapPerfTracker.recordOverlayFrame(
            particlesAndOverlayMs = particlesAndOverlayMs,
            staticBlitMs = blitTimingHolder.lastBlitMs,
            usedStaticCache = hasStaticCache
          )
        }
      }
  }

  Spacer(modifier = overlayCacheModifier)
}

private fun buildCachedOverlayLayout(
  popNodes: ImmutableList<MapPopNode>,
  originLat: Double,
  originLon: Double,
  zoom: Float,
  pan: Offset,
  canvasSize: IntSize,
  selectedPopId: String?,
  colors: RadarExtendedColors,
  textMeasurer: TextMeasurer,
  clusterRadiusPx: Float,
  originReservePx: Float,
  selectedPinRadiusPx: Float,
  defaultPinRadiusPx: Float,
  labelPadPx: Float
): CachedOverlayLayout? {
  val w = canvasSize.width.toFloat()
  val h = canvasSize.height.toFloat()
  if (w <= 0f || h <= 0f) return null

  val originPt = EqualEarthProjection.projectToCanvas(originLat, originLon, w, h, zoom, pan)

  val arcs = ArrayList<CachedArcGeometry>()
  popNodes.filter { it.item.isProbing }.forEach { node ->
    val targetPt = EqualEarthProjection.normalizedToCanvas(node.normX, node.normY, w, h, zoom, pan)
    val ctrlPt = MapViewModel.computeArcControlPoint(originPt, targetPt, node.item.pop.id, h)
    val arcPath = Path().apply {
      moveTo(originPt.x, originPt.y)
      quadraticTo(ctrlPt.x, ctrlPt.y, targetPt.x, targetPt.y)
    }
    arcs.add(
      CachedArcGeometry(
        startPt = originPt,
        ctrlPt = ctrlPt,
        endPt = targetPt,
        path = arcPath,
        arcColor = colors.accentCyan,
        isActiveProbe = true
      )
    )
  }

  val selectedNode = popNodes.firstOrNull { it.item.pop.id == selectedPopId }
  if (selectedNode != null && !selectedNode.item.isProbing) {
    val targetPt = EqualEarthProjection.normalizedToCanvas(
      selectedNode.normX,
      selectedNode.normY,
      w,
      h,
      zoom,
      pan
    )
    val ctrlPt = MapViewModel.computeArcControlPoint(originPt, targetPt, selectedNode.item.pop.id, h)
    val arcPath = Path().apply {
      moveTo(originPt.x, originPt.y)
      quadraticTo(ctrlPt.x, ctrlPt.y, targetPt.x, targetPt.y)
    }
    arcs.add(
      CachedArcGeometry(
        startPt = originPt,
        ctrlPt = ctrlPt,
        endPt = targetPt,
        path = arcPath,
        arcColor = mapPinColor(selectedNode.item, colors),
        isActiveProbe = false
      )
    )
  }

  val clusters = MapViewModel.clusterNodes(
    nodes = popNodes,
    width = w,
    height = h,
    zoom = zoom,
    pan = pan,
    baseClusterRadiusPx = clusterRadiusPx,
    selectedPopId = selectedPopId
  )

  val drawOrder = clusters.sortedWith(
    compareBy<MapCluster>(
      { c -> c.members.any { it.item.pop.id == selectedPopId } },
      { c -> c.members.any { it.item.isProbing } },
      { !it.isSingle }
    )
  )

  val clusterBadges = HashMap<String, CachedClusterBadge>()
  clusters.filter { !it.isSingle }.forEach { cluster ->
    val bestMember = cluster.members
      .minByOrNull {
        if (it.item.pingResult?.hasValidRtt == true) it.item.pingResult.avgPingMs ?: Int.MAX_VALUE
        else Int.MAX_VALUE
      }
      ?: cluster.primary
    val clusterColor = mapPinColor(bestMember.item, colors)
    val countLayout = textMeasurer.measure(
      text = cluster.members.size.toString(),
      style = TextStyle(fontSize = 10.sp, fontWeight = FontWeight.Bold)
    )
    clusterBadges[cluster.id] = CachedClusterBadge(
      cluster = cluster,
      clusterColor = clusterColor,
      countLayout = countLayout
    )
  }

  val placedLabelRects = ArrayList<Rect>(clusters.size + 1)
  placedLabelRects.add(
    Rect(
      originPt.x - originReservePx,
      originPt.y - originReservePx,
      originPt.x + originReservePx,
      originPt.y + originReservePx
    )
  )

  val labelPriority = clusters.sortedWith(
    compareBy<MapCluster>(
      { c -> !c.members.any { it.item.pop.id == selectedPopId } },
      { c -> !c.members.any { it.item.isProbing } },
      { !it.isSingle },
      { c ->
        c.members
          .filter { it.item.pingResult?.hasValidRtt == true }
          .mapNotNull { it.item.pingResult?.avgPingMs }
          .minOrNull() ?: Int.MAX_VALUE
      }
    )
  )

  val labels = ArrayList<CachedLabelPlacement>(labelPriority.size)
  labelPriority.forEach { cluster ->
    if (!cluster.isSingle) return@forEach
    val item = cluster.primary.item
    val isSelected = item.pop.id == selectedPopId
    val hasValid = item.pingResult?.hasValidRtt == true
    val showLabel = isSelected || item.isProbing || zoom >= 1.35f || hasValid
    if (!showLabel) return@forEach

    val labelText = if (isSelected && hasValid && item.pingResult?.avgPingMs != null) {
      "${item.pop.id.uppercase()} ${item.pingResult.avgPingMs}ms"
    } else {
      item.pop.id.uppercase()
    }

    val isHighlighted = isSelected || item.isProbing
    val measured = textMeasurer.measure(
      text = labelText,
      style = TextStyle(
        fontSize = if (isHighlighted) 10.sp else 8.5.sp,
        fontWeight = FontWeight.Bold
      )
    )
    val lw = measured.size.width.toFloat()
    val lh = measured.size.height.toFloat()
    val pinRadius = if (isSelected) selectedPinRadiusPx else defaultPinRadiusPx
    val anchor = cluster.center

    val candidates = listOf(
      Offset(anchor.x + pinRadius + labelPadPx, anchor.y - lh / 2f),
      Offset(anchor.x - lw / 2f, anchor.y - pinRadius - lh - labelPadPx),
      Offset(anchor.x - pinRadius - lw - labelPadPx, anchor.y - lh / 2f),
      Offset(anchor.x - lw / 2f, anchor.y + pinRadius + labelPadPx)
    )

    val chosenRect = candidates
      .map { pos -> Rect(pos.x - 2f, pos.y - 1f, pos.x + lw + 2f, pos.y + lh + 1f) to pos }
      .firstOrNull { (rect, _) ->
        rect.left >= 4f && rect.right <= w - 4f &&
          rect.top >= 4f && rect.bottom <= h - 4f &&
          placedLabelRects.none { existing -> rect.overlaps(existing) }
      }

    if (chosenRect != null) {
      placedLabelRects.add(chosenRect.first)
      labels.add(
        CachedLabelPlacement(
          textLayout = measured,
          topLeft = chosenRect.second,
          isHighlighted = isHighlighted
        )
      )
    }
  }

  return CachedOverlayLayout(
    originPt = originPt,
    arcs = arcs,
    drawOrder = drawOrder,
    clusterBadges = clusterBadges,
    labels = labels
  )
}

private fun buildFallbackStaticPaths(
  features: ImmutableList<GeoProjectedFeature>,
  width: Float,
  height: Float
): StaticWorldPaths {
  val globePath = Path()
  var first = true
  for (lat in -90..90 step 5) {
    val (nx, ny) = EqualEarthProjection.projectNormalized(lat.toDouble(), -180.0)
    val pt = EqualEarthProjection.normalizedToCanvas(nx, ny, width, height, 1f, Offset.Zero)
    if (first) {
      globePath.moveTo(pt.x, pt.y)
      first = false
    } else {
      globePath.lineTo(pt.x, pt.y)
    }
  }
  for (lat in 90 downTo -90 step 5) {
    val (nx, ny) = EqualEarthProjection.projectNormalized(lat.toDouble(), 180.0)
    val pt = EqualEarthProjection.normalizedToCanvas(nx, ny, width, height, 1f, Offset.Zero)
    globePath.lineTo(pt.x, pt.y)
  }
  globePath.close()

  val meridiansPath = Path()
  val primeMeridianPath = Path()
  for (lon in -150..150 step 30) {
    val targetPath = if (lon == 0) primeMeridianPath else meridiansPath
    var start = true
    for (lat in -90..90 step 6) {
      val (nx, ny) = EqualEarthProjection.projectNormalized(lat.toDouble(), lon.toDouble())
      val pt = EqualEarthProjection.normalizedToCanvas(nx, ny, width, height, 1f, Offset.Zero)
      if (start) {
        targetPath.moveTo(pt.x, pt.y)
        start = false
      } else {
        targetPath.lineTo(pt.x, pt.y)
      }
    }
  }

  val parallelsPath = Path()
  val equatorPath = Path()
  for (lat in -60..60 step 30) {
    val targetPath = if (lat == 0) equatorPath else parallelsPath
    var start = true
    for (lon in -180..180 step 10) {
      val (nx, ny) = EqualEarthProjection.projectNormalized(lat.toDouble(), lon.toDouble())
      val pt = EqualEarthProjection.normalizedToCanvas(nx, ny, width, height, 1f, Offset.Zero)
      if (start) {
        targetPath.moveTo(pt.x, pt.y)
        start = false
      } else {
        targetPath.lineTo(pt.x, pt.y)
      }
    }
  }

  val mergedCountriesPath = Path()
  features.forEach { feature ->
    feature.rings.forEach { ring ->
      ring.forEachIndexed { idx, norm ->
        val pt = EqualEarthProjection.normalizedToCanvas(norm.x, norm.y, width, height, 1f, Offset.Zero)
        if (idx == 0) mergedCountriesPath.moveTo(pt.x, pt.y) else mergedCountriesPath.lineTo(pt.x, pt.y)
      }
      mergedCountriesPath.close()
    }
  }

  return StaticWorldPaths(
    width = width,
    height = height,
    globePath = globePath,
    meridiansPath = meridiansPath,
    primeMeridianPath = primeMeridianPath,
    parallelsPath = parallelsPath,
    equatorPath = equatorPath,
    mergedCountriesPath = mergedCountriesPath,
    buildTimeMs = 0.0
  )
}
