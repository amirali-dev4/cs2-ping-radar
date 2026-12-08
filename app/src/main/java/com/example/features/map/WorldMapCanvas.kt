package com.example.features.map

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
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
import com.example.core.model.SdrPopWithPing
import com.example.ui.theme.LocalRadarColors
import com.example.ui.theme.RadarExtendedColors
import kotlin.math.abs
import kotlin.math.hypot

private val TURQUOISE_DARK = Color(0xFF00F5D4)
private val TURQUOISE_LIGHT = Color(0xFF00897B)

fun mapPinColor(item: SdrPopWithPing, colors: RadarExtendedColors): Color {
  val ping = item.pingResult?.avgPingMs
  return when {
    item.isProbing -> colors.accentCyan
    item.pingResult == null -> colors.accentCyan.copy(alpha = 0.78f)
    ping == null -> colors.accentRed // Timeout
    ping <= 80 -> if (colors.isDark) TURQUOISE_DARK else TURQUOISE_LIGHT // Success
    else -> colors.accentYellow // High ping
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

@Composable
fun EqualEarthMapCanvas(
  staticPaths: StaticWorldPaths?,
  geoFeatures: List<GeoProjectedFeature>,
  popNodes: List<MapPopNode>,
  originLat: Double,
  originLon: Double,
  zoom: Float,
  pan: Offset,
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

  Box(
    modifier = modifier
      .fillMaxSize()
      .onSizeChanged(onCanvasSizeChanged)
      .transformable(state = transformState)
      .pointerInput(popNodes, zoom, pan, selectedPopId) {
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
              zoom = zoom,
              pan = pan,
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
    // Layer 1: Offscreen ImageBitmap-cached Equal Earth globe + continents + neon shadows/glows.
    // Rebuilds only when background-built paths, viewport zoom/pan, or theme changes (0ms on animation ticks).
    StaticEqualEarthMapLayer(
      staticPaths = staticPaths,
      geoFeatures = geoFeatures,
      zoom = zoom,
      pan = pan,
      blitTimingHolder = blitTimingHolder
    )

    // Layer 2: Isolated 60fps animation layer reading animation State<Float> strictly in DrawScope.
    // Parent composables never recompose on animation ticks.
    MapAnimatedOverlayLayer(
      popNodes = popNodes,
      originLat = originLat,
      originLon = originLon,
      zoom = zoom,
      pan = pan,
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
  geoFeatures: List<GeoProjectedFeature>,
  zoom: Float,
  pan: Offset,
  blitTimingHolder: BlitTimingHolder
) {
  val colors = LocalRadarColors.current
  val offscreenDrawScope = remember { CanvasDrawScope() }

  val cacheModifier = remember(staticPaths, geoFeatures, zoom, pan, colors.isDark) {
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
          staticPaths!!
        } else {
          buildFallbackStaticPaths(geoFeatures, w, h)
        }
        val projectionPathMs = if (pathsReady) {
          0.0
        } else {
          MapPerfTracker.nsToMs(System.nanoTime() - projStartNs)
        }

        val cachedBitmap = ImageBitmap(pxW, pxH, ImageBitmapConfig.Argb8888)
        var staticContinentDrawMs = 0.0
        var glowShadowDrawMs = 0.0

        offscreenDrawScope.draw(
          density = this,
          layoutDirection = layoutDirection,
          canvas = UiCanvas(cachedBitmap),
          size = size
        ) {
          val cx = w / 2f
          val cy = h / 2f

          withTransform({
            translate(left = cx + pan.x, top = cy + pan.y)
            scale(scaleX = zoom, scaleY = zoom, pivot = Offset.Zero)
            translate(left = -cx, top = -cy)
          }) {
            val invZoom = 1f / zoom.coerceAtLeast(1f)

            // Pass 1: Static globe fill, graticule & Natural Earth continent fills
            val staticStartNs = System.nanoTime()
            drawPath(
              path = resolvedPaths.globePath,
              brush = Brush.radialGradient(
                colors = if (colors.isDark) {
                  listOf(Color(0xFF0E173B), Color(0xFF060B20), Color(0xFF030614))
                } else {
                  listOf(Color(0xFFF3F8FF), Color(0xFFDCE8FC))
                },
                center = Offset(cx, cy),
                radius = (w * 0.55f).coerceAtLeast(1f)
              )
            )

            val gridColor = colors.accentCyan.copy(alpha = if (colors.isDark) 0.08f else 0.14f)
            val majorGridColor = colors.accentCyan.copy(alpha = if (colors.isDark) 0.20f else 0.24f)

            drawPath(
              path = resolvedPaths.meridiansPath,
              color = gridColor,
              style = Stroke(width = 0.65.dp.toPx() * invZoom)
            )
            drawPath(
              path = resolvedPaths.primeMeridianPath,
              color = majorGridColor,
              style = Stroke(width = 1.0.dp.toPx() * invZoom)
            )
            drawPath(
              path = resolvedPaths.parallelsPath,
              color = gridColor,
              style = Stroke(width = 0.65.dp.toPx() * invZoom)
            )
            drawPath(
              path = resolvedPaths.equatorPath,
              color = majorGridColor,
              style = Stroke(
                width = 1.0.dp.toPx() * invZoom,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f * invZoom, 8f * invZoom), 0f)
              )
            )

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
            drawPath(path = resolvedPaths.mergedCountriesPath, brush = landGradientBrush)
            staticContinentDrawMs = MapPerfTracker.nsToMs(System.nanoTime() - staticStartNs)

            // Pass 2: Drop shadow, neon glow bloom, and crisp borders (cached into ImageBitmap)
            val glowStartNs = System.nanoTime()
            val shadowDx = 1.8.dp.toPx() * invZoom
            val shadowDy = 2.8.dp.toPx() * invZoom
            val shadowColor = if (colors.isDark) {
              Color.Black.copy(alpha = 0.48f)
            } else {
              Color(0xFF1E293B).copy(alpha = 0.12f)
            }

            withTransform({
              translate(left = shadowDx, top = shadowDy)
            }) {
              drawPath(path = resolvedPaths.mergedCountriesPath, color = shadowColor)
            }

            drawPath(
              path = resolvedPaths.mergedCountriesPath,
              color = colors.accentCyan.copy(alpha = if (colors.isDark) 0.14f else 0.10f),
              style = Stroke(
                width = 3.2.dp.toPx() * invZoom,
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
              )
            )

            val borderBrush = Brush.linearGradient(
              colors = listOf(
                colors.accentCyan.copy(alpha = if (colors.isDark) 0.85f else 0.78f),
                colors.accentPurple.copy(alpha = if (colors.isDark) 0.75f else 0.70f)
              ),
              start = Offset.Zero,
              end = Offset(w, h)
            )
            drawPath(
              path = resolvedPaths.mergedCountriesPath,
              brush = borderBrush,
              style = Stroke(
                width = 1.15.dp.toPx() * invZoom,
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
              )
            )

            // Outer Equal Earth rim
            drawPath(
              path = resolvedPaths.globePath,
              brush = Brush.linearGradient(
                listOf(
                  colors.accentCyan.copy(alpha = 0.35f),
                  colors.accentPurple.copy(alpha = 0.35f)
                )
              ),
              style = Stroke(width = 1.4.dp.toPx() * invZoom)
            )
            glowShadowDrawMs = MapPerfTracker.nsToMs(System.nanoTime() - glowStartNs)
          }
        }

        MapPerfTracker.recordStaticCacheRebuild(
          projectionPathMs = projectionPathMs,
          staticContinentDrawMs = staticContinentDrawMs,
          glowShadowDrawMs = glowShadowDrawMs
        )

        onDrawBehind {
          val blitStartNs = System.nanoTime()
          drawImage(cachedBitmap)
          blitTimingHolder.lastBlitMs = MapPerfTracker.nsToMs(System.nanoTime() - blitStartNs)
        }
      }
  }

  Spacer(modifier = cacheModifier)
}

@Composable
private fun MapAnimatedOverlayLayer(
  popNodes: List<MapPopNode>,
  originLat: Double,
  originLon: Double,
  zoom: Float,
  pan: Offset,
  canvasSize: IntSize,
  selectedPopId: String?,
  hasStaticCache: Boolean,
  blitTimingHolder: BlitTimingHolder
) {
  val colors = LocalRadarColors.current
  val density = LocalDensity.current
  val textMeasurer = rememberTextMeasurer()

  // Isolated InfiniteTransition: read .value ONLY inside Canvas.onDraw so composables never recompose at 60fps.
  val infiniteTransition = rememberInfiniteTransition(label = "equalEarthOverlay")
  val arcPhaseState: State<Float> = infiniteTransition.animateFloat(
    initialValue = 0f,
    targetValue = 40f,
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
      animation = tween(durationMillis = 1800, easing = LinearEasing),
      repeatMode = RepeatMode.Restart
    ),
    label = "bezierOrbitalParticles"
  )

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

  Canvas(modifier = Modifier.fillMaxSize()) {
    if (size.width <= 0f || size.height <= 0f || overlayLayout == null) return@Canvas

    val overlayStartNs = System.nanoTime()
    val arcPhase = arcPhaseState.value
    val radarPulsePhase = radarPulseState.value
    val particleTravel = particleTravelState.value

    // 1. Origin Beacon + Expanding Pulse
    drawOriginBeacon(
      originPt = overlayLayout.originPt,
      colors = colors,
      pulsePhase = radarPulsePhase
    )

    // 2. Cached Quadratic Bezier Arcs + Animated Dash & Orbital Particles
    overlayLayout.arcs.forEach { arc ->
      drawAnimatedBezierArc(
        arc = arc,
        colors = colors,
        arcPhase = arcPhase,
        particleTravel = particleTravel
      )
    }

    // 3. Clustered POP Beacons & Pulse Ripples
    overlayLayout.drawOrder.forEachIndexed { idx, cluster ->
      if (cluster.isSingle) {
        drawSinglePopBeacon(
          node = cluster.primary,
          pt = cluster.center,
          isSelected = cluster.primary.item.pop.id == selectedPopId,
          radarPulsePhase = radarPulsePhase,
          phaseIndex = idx,
          colors = colors
        )
      } else {
        val badge = overlayLayout.clusterBadges[cluster.id]
        if (badge != null) {
          drawClusterBeacon(
            badge = badge,
            radarPulsePhase = radarPulsePhase,
            phaseIndex = idx,
            colors = colors
          )
        }
      }
    }

    // 4. Pre-measured Collision-Free Labels
    overlayLayout.labels.forEach { label ->
      drawText(
        textLayoutResult = label.textLayout,
        color = if (label.isHighlighted) Color.White else colors.textPrimary.copy(alpha = 0.90f),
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

private fun buildCachedOverlayLayout(
  popNodes: List<MapPopNode>,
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
      .minByOrNull { it.item.pingResult?.avgPingMs ?: Int.MAX_VALUE }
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
      { c -> c.members.mapNotNull { it.item.pingResult?.avgPingMs }.minOrNull() ?: Int.MAX_VALUE }
    )
  )

  val labels = ArrayList<CachedLabelPlacement>(labelPriority.size)
  labelPriority.forEach { cluster ->
    if (!cluster.isSingle) return@forEach
    val item = cluster.primary.item
    val isSelected = item.pop.id == selectedPopId
    val showLabel = isSelected || item.isProbing || zoom >= 1.35f || item.pingResult?.avgPingMs != null
    if (!showLabel) return@forEach

    val labelText = if (isSelected && item.pingResult?.avgPingMs != null) {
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

private fun DrawScope.drawOriginBeacon(
  originPt: Offset,
  colors: RadarExtendedColors,
  pulsePhase: Float
) {
  listOf(20.dp.toPx(), 38.dp.toPx()).forEach { r ->
    drawCircle(
      color = colors.accentPurple.copy(alpha = 0.20f),
      radius = r,
      center = originPt,
      style = Stroke(
        width = 1.dp.toPx(),
        pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 5f), 0f)
      )
    )
  }

  val rippleRadius = 7.dp.toPx() * (1.2f + pulsePhase * 2.5f)
  drawCircle(
    color = colors.accentPurple.copy(alpha = (1f - pulsePhase) * 0.65f),
    radius = rippleRadius,
    center = originPt,
    style = Stroke(width = 1.5.dp.toPx())
  )

  drawCircle(
    brush = Brush.radialGradient(
      colors = listOf(colors.accentPurple.copy(alpha = 0.72f), Color.Transparent),
      center = originPt,
      radius = 18.dp.toPx()
    ),
    radius = 18.dp.toPx(),
    center = originPt
  )
  drawCircle(color = colors.accentPurple, radius = 6.5.dp.toPx(), center = originPt)
  drawCircle(color = Color.White, radius = 2.8.dp.toPx(), center = originPt)
}

private fun DrawScope.drawAnimatedBezierArc(
  arc: CachedArcGeometry,
  colors: RadarExtendedColors,
  arcPhase: Float,
  particleTravel: Float
) {
  val isActiveProbe = arc.isActiveProbe
  val particleCount = if (isActiveProbe) 3 else 2

  // Wide outer neon bloom
  drawPath(
    path = arc.path,
    color = colors.accentCyan.copy(alpha = if (isActiveProbe) 0.28f else 0.22f),
    style = Stroke(width = (if (isActiveProbe) 16 else 14).dp.toPx(), cap = StrokeCap.Round)
  )
  // Mid focused glow halo
  drawPath(
    path = arc.path,
    brush = Brush.linearGradient(
      listOf(
        colors.accentPurple.copy(alpha = 0.55f),
        colors.accentCyan.copy(alpha = 0.62f),
        arc.arcColor.copy(alpha = 0.55f)
      )
    ),
    style = Stroke(width = (if (isActiveProbe) 7.5 else 6.5).dp.toPx(), cap = StrokeCap.Round)
  )
  // Bright core energy route
  drawPath(
    path = arc.path,
    brush = Brush.linearGradient(
      listOf(colors.accentPurple, Color(0xFF00F5D4), arc.arcColor)
    ),
    style = Stroke(width = (if (isActiveProbe) 3.4 else 3.0).dp.toPx(), cap = StrokeCap.Round)
  )
  // High-contrast animated dashed energy pulse
  drawPath(
    path = arc.path,
    color = Color.White.copy(alpha = if (isActiveProbe) 0.95f else 0.88f),
    style = Stroke(
      width = 1.8.dp.toPx(),
      cap = StrokeCap.Round,
      pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 14f), -arcPhase)
    )
  )

  for (p in 0 until particleCount) {
    val t = (particleTravel + p.toFloat() / particleCount.toFloat()) % 1f
    val oneMinusT = 1f - t
    val px = oneMinusT * oneMinusT * arc.startPt.x +
      2f * oneMinusT * t * arc.ctrlPt.x +
      t * t * arc.endPt.x
    val py = oneMinusT * oneMinusT * arc.startPt.y +
      2f * oneMinusT * t * arc.ctrlPt.y +
      t * t * arc.endPt.y
    val pos = Offset(px, py)

    val glowRadius = (if (isActiveProbe) 14.0 else 12.5).dp.toPx()
    drawCircle(
      brush = Brush.radialGradient(
        colors = listOf(
          Color.White,
          Color(0xFF00F5D4).copy(alpha = 0.92f),
          colors.accentPurple.copy(alpha = 0.35f),
          Color.Transparent
        ),
        center = pos,
        radius = glowRadius
      ),
      radius = glowRadius,
      center = pos
    )
    drawCircle(
      color = Color.White,
      radius = (if (isActiveProbe) 3.8 else 3.4).dp.toPx(),
      center = pos
    )
  }
}

private fun DrawScope.drawSinglePopBeacon(
  node: MapPopNode,
  pt: Offset,
  isSelected: Boolean,
  radarPulsePhase: Float,
  phaseIndex: Int,
  colors: RadarExtendedColors
) {
  val item = node.item
  val pinColor = mapPinColor(item, colors)
  val baseRadius = when {
    isSelected || item.isProbing -> 6.8.dp.toPx()
    item.pingResult?.avgPingMs == null -> 4.6.dp.toPx()
    else -> 5.6.dp.toPx()
  }

  val localPulse = (radarPulsePhase + phaseIndex * 0.11f) % 1f
  val rippleRadius = baseRadius * (1.2f + localPulse * if (isSelected || item.isProbing) 2.9f else 2.0f)
  val rippleAlpha = (1f - localPulse) * if (isSelected || item.isProbing) 0.80f else 0.42f
  drawCircle(
    color = pinColor.copy(alpha = rippleAlpha),
    radius = rippleRadius,
    center = pt,
    style = Stroke(width = if (isSelected || item.isProbing) 1.6.dp.toPx() else 1.0.dp.toPx())
  )

  val haloRadius = baseRadius * if (isSelected || item.isProbing) 3.0f else 2.2f
  drawCircle(
    brush = Brush.radialGradient(
      colors = listOf(pinColor.copy(alpha = 0.65f), pinColor.copy(alpha = 0.14f), Color.Transparent),
      center = pt,
      radius = haloRadius
    ),
    radius = haloRadius,
    center = pt
  )

  if (isSelected) {
    drawCircle(
      color = Color.White.copy(alpha = 0.94f),
      radius = baseRadius + 2.5.dp.toPx(),
      center = pt,
      style = Stroke(width = 1.5.dp.toPx())
    )
  }

  drawCircle(color = pinColor, radius = baseRadius, center = pt)
  drawCircle(color = Color.White.copy(alpha = 0.90f), radius = baseRadius * 0.40f, center = pt)
}

private fun DrawScope.drawClusterBeacon(
  badge: CachedClusterBadge,
  radarPulsePhase: Float,
  phaseIndex: Int,
  colors: RadarExtendedColors
) {
  val cluster = badge.cluster
  val clusterColor = badge.clusterColor
  val radius = 12.5.dp.toPx()

  val localPulse = (radarPulsePhase + phaseIndex * 0.17f) % 1f
  drawCircle(
    color = clusterColor.copy(alpha = (1f - localPulse) * 0.55f),
    radius = radius * (1.15f + localPulse * 1.4f),
    center = cluster.center,
    style = Stroke(width = 1.4.dp.toPx())
  )

  drawCircle(
    brush = Brush.radialGradient(
      colors = listOf(clusterColor.copy(alpha = 0.55f), Color.Transparent),
      center = cluster.center,
      radius = radius * 2.1f
    ),
    radius = radius * 2.1f,
    center = cluster.center
  )

  drawCircle(
    color = if (colors.isDark) Color(0xE60B122E) else Color.White,
    radius = radius,
    center = cluster.center
  )
  drawCircle(
    color = clusterColor,
    radius = radius,
    center = cluster.center,
    style = Stroke(width = 2.dp.toPx())
  )

  val measured = badge.countLayout
  drawText(
    textLayoutResult = measured,
    color = clusterColor,
    topLeft = Offset(
      x = cluster.center.x - measured.size.width / 2f,
      y = cluster.center.y - measured.size.height / 2f
    )
  )
}

private fun buildFallbackStaticPaths(
  features: List<GeoProjectedFeature>,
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
