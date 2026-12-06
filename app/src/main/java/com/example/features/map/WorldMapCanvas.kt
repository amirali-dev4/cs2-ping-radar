package com.example.features.map

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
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

@Composable
fun EqualEarthMapCanvas(
  geoFeatures: List<GeoProjectedFeature>,
  popNodes: List<MapPopNode>,
  originLat: Double,
  originLon: Double,
  zoom: Float,
  pan: Offset,
  selectedPopId: String?,
  arcPhase: Float,
  radarPulsePhase: Float,
  particleTravel: Float,
  onCanvasSizeChanged: (IntSize) -> Unit,
  onTransformGesture: (Offset, Float) -> Unit,
  onDoubleTap: (Offset) -> Unit,
  onSelectPop: (String) -> Unit,
  onClusterTap: (MapCluster) -> Unit,
  modifier: Modifier = Modifier
) {
  val colors = LocalRadarColors.current
  val textMeasurer = rememberTextMeasurer()

  val transformState = rememberTransformableState { zoomChange, panChange, _ ->
    onTransformGesture(panChange, zoomChange)
  }

  // Pre-projected Equal Earth globe silhouette outline (lon = ±180°, lat = -90..+90)
  val globeOutlineNorm = remember { buildNormalizedEqualEarthOutline() }
  val meridianLinesNorm = remember { buildNormalizedMeridians() }
  val parallelLinesNorm = remember { buildNormalizedParallels() }

  Canvas(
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
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return@Canvas

    // 1. Equal Earth Globe Background + Subtle Graticule
    drawEqualEarthGlobe(
      globeOutlineNorm = globeOutlineNorm,
      meridianLinesNorm = meridianLinesNorm,
      parallelLinesNorm = parallelLinesNorm,
      w = w,
      h = h,
      zoom = zoom,
      pan = pan,
      colors = colors
    )

    // 2. Natural Earth 1:110m Admin 0 Countries with Cyber Gradient Fill & Glowing Borders
    drawNaturalEarthCountries(
      geoFeatures = geoFeatures,
      w = w,
      h = h,
      zoom = zoom,
      pan = pan,
      colors = colors
    )

    // 3. Origin Beacon
    val originPt = EqualEarthProjection.projectToCanvas(originLat, originLon, w, h, zoom, pan)
    drawOriginBeacon(originPt = originPt, colors = colors, pulsePhase = radarPulsePhase)

    // 4. Quadratic Bézier Arcs + 3 Orbiting Particles (1800ms) for active tests + selected route
    val activeProbingNodes = popNodes.filter { it.item.isProbing }
    activeProbingNodes.forEach { node ->
      val targetPt = EqualEarthProjection.normalizedToCanvas(node.normX, node.normY, w, h, zoom, pan)
      val ctrlPt = MapViewModel.computeArcControlPoint(originPt, targetPt, node.item.pop.id, h)
      drawAnimatedBezierArc(
        startPt = originPt,
        ctrlPt = ctrlPt,
        endPt = targetPt,
        arcColor = colors.accentCyan,
        colors = colors,
        arcPhase = arcPhase,
        particleTravel = particleTravel,
        particleCount = 3,
        isActiveProbe = true
      )
    }

    // Also render route arc for selected POP if not already actively probing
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
      val ctrlPt = MapViewModel.computeArcControlPoint(
        originPt,
        targetPt,
        selectedNode.item.pop.id,
        h
      )
      drawAnimatedBezierArc(
        startPt = originPt,
        ctrlPt = ctrlPt,
        endPt = targetPt,
        arcColor = mapPinColor(selectedNode.item, colors),
        colors = colors,
        arcPhase = arcPhase,
        particleTravel = particleTravel,
        particleCount = 1,
        isActiveProbe = false
      )
    }

    // 5. Clustered POP Pins & Collision-Free Labels
    val clusters = MapViewModel.clusterNodes(
      nodes = popNodes,
      width = w,
      height = h,
      zoom = zoom,
      pan = pan,
      baseClusterRadiusPx = 28.dp.toPx(),
      selectedPopId = selectedPopId
    )

    val placedLabelRects = ArrayList<Rect>(clusters.size)
    // Reserve origin pin rect so POP labels don't sit on top of Origin
    val originReserve = 16.dp.toPx()
    placedLabelRects.add(
      Rect(
        originPt.x - originReserve,
        originPt.y - originReserve,
        originPt.x + originReserve,
        originPt.y + originReserve
      )
    )

    // Render lower-priority clusters first so selected/probing beacons render cleanly on top
    val drawOrder = clusters.sortedWith(
      compareBy<MapCluster>(
        { c -> c.members.any { it.item.pop.id == selectedPopId } },
        { c -> c.members.any { it.item.isProbing } },
        { !it.isSingle }
      )
    )

    drawOrder.forEachIndexed { idx, cluster ->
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
        drawClusterBeacon(
          cluster = cluster,
          radarPulsePhase = radarPulsePhase,
          phaseIndex = idx,
          colors = colors,
          textMeasurer = textMeasurer
        )
      }
    }

    // 6. Collision-handled Labels (priority: selected -> probing -> single with ping -> clusters)
    val labelPriority = clusters.sortedWith(
      compareBy<MapCluster>(
        { c -> !c.members.any { it.item.pop.id == selectedPopId } },
        { c -> !c.members.any { it.item.isProbing } },
        { !it.isSingle },
        { c -> c.members.mapNotNull { it.item.pingResult?.avgPingMs }.minOrNull() ?: Int.MAX_VALUE }
      )
    )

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

      drawCollisionFreeLabel(
        text = labelText,
        anchor = cluster.center,
        pinRadius = if (isSelected) 9.dp.toPx() else 6.5.dp.toPx(),
        isHighlighted = isSelected || item.isProbing,
        placedRects = placedLabelRects,
        w = w,
        h = h,
        colors = colors,
        textMeasurer = textMeasurer
      )
    }
  }
}

private fun DrawScope.drawEqualEarthGlobe(
  globeOutlineNorm: List<Offset>,
  meridianLinesNorm: List<List<Offset>>,
  parallelLinesNorm: List<List<Offset>>,
  w: Float,
  h: Float,
  zoom: Float,
  pan: Offset,
  colors: RadarExtendedColors
) {
  val globePath = Path()
  globeOutlineNorm.forEachIndexed { idx, norm ->
    val pt = EqualEarthProjection.normalizedToCanvas(norm.x, norm.y, w, h, zoom, pan)
    if (idx == 0) globePath.moveTo(pt.x, pt.y) else globePath.lineTo(pt.x, pt.y)
  }
  globePath.close()

  drawPath(
    path = globePath,
    brush = Brush.radialGradient(
      colors = if (colors.isDark) {
        listOf(Color(0xFF0E173B), Color(0xFF060B20), Color(0xFF030614))
      } else {
        listOf(Color(0xFFF3F8FF), Color(0xFFDCE8FC))
      },
      center = Offset(w / 2f + pan.x, h / 2f + pan.y),
      radius = (w * 0.55f * zoom).coerceAtLeast(1f)
    )
  )

  val gridColor = colors.accentCyan.copy(alpha = if (colors.isDark) 0.08f else 0.14f)
  val majorGridColor = colors.accentCyan.copy(alpha = if (colors.isDark) 0.20f else 0.24f)

  meridianLinesNorm.forEachIndexed { idx, line ->
    val path = Path()
    line.forEachIndexed { ptIdx, norm ->
      val pt = EqualEarthProjection.normalizedToCanvas(norm.x, norm.y, w, h, zoom, pan)
      if (ptIdx == 0) path.moveTo(pt.x, pt.y) else path.lineTo(pt.x, pt.y)
    }
    val isPrimeMeridian = idx == meridianLinesNorm.size / 2
    drawPath(
      path = path,
      color = if (isPrimeMeridian) majorGridColor else gridColor,
      style = Stroke(width = (if (isPrimeMeridian) 1.0 else 0.65).dp.toPx())
    )
  }

  parallelLinesNorm.forEachIndexed { idx, line ->
    val path = Path()
    line.forEachIndexed { ptIdx, norm ->
      val pt = EqualEarthProjection.normalizedToCanvas(norm.x, norm.y, w, h, zoom, pan)
      if (ptIdx == 0) path.moveTo(pt.x, pt.y) else path.lineTo(pt.x, pt.y)
    }
    val isEquator = idx == parallelLinesNorm.size / 2
    drawPath(
      path = path,
      color = if (isEquator) majorGridColor else gridColor,
      style = Stroke(
        width = (if (isEquator) 1.0 else 0.65).dp.toPx(),
        pathEffect = if (isEquator) PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f) else null
      )
    )
  }

  // Glowing Equal Earth outer ellipse rim
  drawPath(
    path = globePath,
    brush = Brush.linearGradient(
      listOf(
        colors.accentCyan.copy(alpha = 0.35f),
        colors.accentPurple.copy(alpha = 0.35f)
      )
    ),
    style = Stroke(width = 1.4.dp.toPx())
  )
}

private fun DrawScope.drawNaturalEarthCountries(
  geoFeatures: List<GeoProjectedFeature>,
  w: Float,
  h: Float,
  zoom: Float,
  pan: Offset,
  colors: RadarExtendedColors
) {
  val landGradientBrush = if (colors.isDark) {
    Brush.linearGradient(
      colors = listOf(Color(0xFF1D2B5B), Color(0xFF111A3B), Color(0xFF0A0F27)),
      start = Offset(0f, 0f),
      end = Offset(w, h)
    )
  } else {
    Brush.linearGradient(
      colors = listOf(Color(0xFFE3ECFF), Color(0xFFC6D6F7)),
      start = Offset(0f, 0f),
      end = Offset(w, h)
    )
  }

  val borderBrush = Brush.linearGradient(
    colors = listOf(
      colors.accentCyan.copy(alpha = if (colors.isDark) 0.85f else 0.78f),
      colors.accentPurple.copy(alpha = if (colors.isDark) 0.75f else 0.70f)
    ),
    start = Offset(0f, 0f),
    end = Offset(w, h)
  )

  val shadowOffset = Offset(1.8.dp.toPx(), 2.8.dp.toPx())
  val shadowColor = if (colors.isDark) Color.Black.copy(alpha = 0.48f) else Color(0xFF1E293B).copy(alpha = 0.12f)
  val glowStroke = Stroke(width = 3.2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
  val borderStroke = Stroke(width = 1.15.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)

  geoFeatures.forEach { feature ->
    feature.rings.forEach { ring ->
      val path = Path()
      val shadowPath = Path()
      ring.forEachIndexed { idx, norm ->
        val pt = EqualEarthProjection.normalizedToCanvas(norm.x, norm.y, w, h, zoom, pan)
        if (idx == 0) {
          path.moveTo(pt.x, pt.y)
          shadowPath.moveTo(pt.x + shadowOffset.x, pt.y + shadowOffset.y)
        } else {
          path.lineTo(pt.x, pt.y)
          shadowPath.lineTo(pt.x + shadowOffset.x, pt.y + shadowOffset.y)
        }
      }
      path.close()
      shadowPath.close()

      drawPath(shadowPath, color = shadowColor)
      drawPath(path, brush = landGradientBrush)
      drawPath(
        path,
        color = colors.accentCyan.copy(alpha = if (colors.isDark) 0.14f else 0.10f),
        style = glowStroke
      )
      drawPath(path, brush = borderBrush, style = borderStroke)
    }
  }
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
  startPt: Offset,
  ctrlPt: Offset,
  endPt: Offset,
  arcColor: Color,
  colors: RadarExtendedColors,
  arcPhase: Float,
  particleTravel: Float,
  particleCount: Int,
  isActiveProbe: Boolean
) {
  val arcPath = Path().apply {
    moveTo(startPt.x, startPt.y)
    quadraticTo(ctrlPt.x, ctrlPt.y, endPt.x, endPt.y)
  }

  // Outer bloom
  drawPath(
    path = arcPath,
    color = arcColor.copy(alpha = if (isActiveProbe) 0.22f else 0.12f),
    style = Stroke(width = (if (isActiveProbe) 10 else 7).dp.toPx(), cap = StrokeCap.Round)
  )
  // Core neon arc
  drawPath(
    path = arcPath,
    brush = Brush.linearGradient(listOf(colors.accentPurple, colors.accentCyan, arcColor)),
    style = Stroke(width = (if (isActiveProbe) 2.2 else 1.7).dp.toPx(), cap = StrokeCap.Round)
  )
  // Animated dashed energy stream
  drawPath(
    path = arcPath,
    color = Color.White.copy(alpha = if (isActiveProbe) 0.72f else 0.45f),
    style = Stroke(
      width = 1.2.dp.toPx(),
      cap = StrokeCap.Round,
      pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 16f), -arcPhase)
    )
  )

  // Moving orbital particles along Quadratic Bezier (3 evenly spaced particles for active probes)
  for (p in 0 until particleCount) {
    val t = (particleTravel + p.toFloat() / particleCount.toFloat()) % 1f
    val oneMinusT = 1f - t
    val px = oneMinusT * oneMinusT * startPt.x +
      2f * oneMinusT * t * ctrlPt.x +
      t * t * endPt.x
    val py = oneMinusT * oneMinusT * startPt.y +
      2f * oneMinusT * t * ctrlPt.y +
      t * t * endPt.y
    val pos = Offset(px, py)

    val glowRadius = (if (isActiveProbe) 10.5 else 8.5).dp.toPx()
    drawCircle(
      brush = Brush.radialGradient(
        colors = listOf(Color.White, colors.accentCyan.copy(alpha = 0.85f), Color.Transparent),
        center = pos,
        radius = glowRadius
      ),
      radius = glowRadius,
      center = pos
    )
    drawCircle(
      color = Color.White,
      radius = (if (isActiveProbe) 3.0 else 2.4).dp.toPx(),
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
  cluster: MapCluster,
  radarPulsePhase: Float,
  phaseIndex: Int,
  colors: RadarExtendedColors,
  textMeasurer: TextMeasurer
) {
  val bestMember = cluster.members
    .minByOrNull { it.item.pingResult?.avgPingMs ?: Int.MAX_VALUE }
    ?: cluster.primary
  val clusterColor = mapPinColor(bestMember.item, colors)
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

  val countText = cluster.members.size.toString()
  val measured = textMeasurer.measure(
    text = countText,
    style = TextStyle(
      fontSize = 10.sp,
      fontWeight = FontWeight.Bold
    )
  )
  drawText(
    textLayoutResult = measured,
    color = clusterColor,
    topLeft = Offset(
      x = cluster.center.x - measured.size.width / 2f,
      y = cluster.center.y - measured.size.height / 2f
    )
  )
}

private fun DrawScope.drawCollisionFreeLabel(
  text: String,
  anchor: Offset,
  pinRadius: Float,
  isHighlighted: Boolean,
  placedRects: MutableList<Rect>,
  w: Float,
  h: Float,
  colors: RadarExtendedColors,
  textMeasurer: TextMeasurer
) {
  val measured = textMeasurer.measure(
    text = text,
    style = TextStyle(
      fontSize = if (isHighlighted) 10.sp else 8.5.sp,
      fontWeight = FontWeight.Bold
    )
  )
  val lw = measured.size.width.toFloat()
  val lh = measured.size.height.toFloat()
  val pad = 4.dp.toPx()

  val candidates = listOf(
    Offset(anchor.x + pinRadius + pad, anchor.y - lh / 2f),       // Right
    Offset(anchor.x - lw / 2f, anchor.y - pinRadius - lh - pad),  // Top
    Offset(anchor.x - pinRadius - lw - pad, anchor.y - lh / 2f),  // Left
    Offset(anchor.x - lw / 2f, anchor.y + pinRadius + pad)        // Bottom
  )

  val chosenRect = candidates
    .map { pos -> Rect(pos.x - 2f, pos.y - 1f, pos.x + lw + 2f, pos.y + lh + 1f) to pos }
    .firstOrNull { (rect, _) ->
      rect.left >= 4f && rect.right <= w - 4f &&
        rect.top >= 4f && rect.bottom <= h - 4f &&
        placedRects.none { existing -> rect.overlaps(existing) }
    }

  if (chosenRect != null) {
    placedRects.add(chosenRect.first)
    drawText(
      textLayoutResult = measured,
      color = if (isHighlighted) Color.White else colors.textPrimary.copy(alpha = 0.90f),
      topLeft = chosenRect.second
    )
  }
}

private fun buildNormalizedEqualEarthOutline(): List<Offset> {
  val pts = ArrayList<Offset>()
  for (lat in -90..90 step 5) {
    val (nx, ny) = EqualEarthProjection.projectNormalized(lat.toDouble(), -180.0)
    pts.add(Offset(nx, ny))
  }
  for (lat in 90 downTo -90 step 5) {
    val (nx, ny) = EqualEarthProjection.projectNormalized(lat.toDouble(), 180.0)
    pts.add(Offset(nx, ny))
  }
  return pts
}

private fun buildNormalizedMeridians(): List<List<Offset>> {
  return (-150..150 step 30).map { lon ->
    (-90..90 step 6).map { lat ->
      val (nx, ny) = EqualEarthProjection.projectNormalized(lat.toDouble(), lon.toDouble())
      Offset(nx, ny)
    }
  }
}

private fun buildNormalizedParallels(): List<List<Offset>> {
  return (-60..60 step 30).map { lat ->
    (-180..180 step 10).map { lon ->
      val (nx, ny) = EqualEarthProjection.projectNormalized(lat.toDouble(), lon.toDouble())
      Offset(nx, ny)
    }
  }
}
