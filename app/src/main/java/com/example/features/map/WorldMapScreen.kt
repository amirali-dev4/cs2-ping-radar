package com.example.features.map

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.ZoomOutMap
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.core.model.SdrPopWithPing
import com.example.core.util.NumberFormatter
import com.example.features.radar.RadarUiState
import com.example.shared.AnimatedPingDisplay
import com.example.shared.CyberBackground
import com.example.shared.GlassCard
import com.example.shared.LocalActiveLocale
import com.example.shared.PingStatusChip
import com.example.ui.theme.LocalRadarColors
import com.example.ui.theme.pingMsColor
import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.tan

private data class MapRegionPreset(
  val id: String,
  val labelRes: Int,
  val centerLat: Double,
  val centerLon: Double,
  val targetZoom: Float
)

private val MAP_REGION_PRESETS = listOf(
  MapRegionPreset("all", R.string.continent_all, 20.0, 0.0, 1.0f),
  MapRegionPreset("me", R.string.continent_middle_east, 28.0, 48.0, 3.2f),
  MapRegionPreset("eu", R.string.continent_europe, 50.0, 12.0, 3.3f),
  MapRegionPreset("as", R.string.continent_asia, 26.0, 102.0, 2.3f),
  MapRegionPreset("na", R.string.continent_north_america, 40.0, -96.0, 2.3f)
)

@Composable
fun WorldMapScreen(
  uiState: RadarUiState,
  onSelectOrigin: (String) -> Unit,
  onRetestPop: (String) -> Unit,
  onOpenDetail: (String) -> Unit,
  modifier: Modifier = Modifier
) {
  val colors = LocalRadarColors.current
  val localeInfo = LocalActiveLocale.current
  val pops = uiState.allPops
  val textMeasurer = rememberTextMeasurer()

  var selectedPopId by remember(pops) {
    mutableStateOf(uiState.bestPop?.pop?.id ?: pops.firstOrNull()?.pop?.id)
  }
  val selectedPop = pops.firstOrNull { it.pop.id == selectedPopId }
    ?: uiState.bestPop
    ?: pops.firstOrNull()

  val originPop = pops.firstOrNull { it.pop.id == uiState.preferences.originPopId }
    ?: uiState.bestPop
    ?: pops.firstOrNull()

  var zoom by remember { mutableFloatStateOf(1f) }
  var pan by remember { mutableStateOf(Offset.Zero) }
  var activePresetId by remember { mutableStateOf("all") }
  var canvasSize by remember { mutableStateOf(IntSize.Zero) }
  var showOriginMenu by remember { mutableStateOf(false) }
  var sheetDismissed by remember { mutableStateOf(false) }

  val arcTransition = rememberInfiniteTransition(label = "mapArc")
  val arcPhase by arcTransition.animateFloat(
    initialValue = 0f,
    targetValue = 40f,
    animationSpec = infiniteRepeatable(
      animation = tween(durationMillis = 1200, easing = LinearEasing),
      repeatMode = RepeatMode.Restart
    ),
    label = "arcDash"
  )
  val pulseRadius by arcTransition.animateFloat(
    initialValue = 1f,
    targetValue = 1.9f,
    animationSpec = infiniteRepeatable(
      animation = tween(durationMillis = 1400, easing = LinearEasing),
      repeatMode = RepeatMode.Restart
    ),
    label = "pinPulse"
  )

  fun focusRegion(preset: MapRegionPreset) {
    activePresetId = preset.id
    zoom = preset.targetZoom
    if (preset.targetZoom <= 1.01f || canvasSize.width == 0 || canvasSize.height == 0) {
      pan = Offset.Zero
    } else {
      pan = calculatePanToCenter(
        lat = preset.centerLat,
        lon = preset.centerLon,
        width = canvasSize.width.toFloat(),
        height = canvasSize.height.toFloat(),
        zoom = preset.targetZoom
      )
    }
  }

  CyberBackground(modifier = modifier, showParticles = false) {
    Column(
      modifier = Modifier
        .fillMaxSize()
        .statusBarsPadding()
    ) {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = stringResource(R.string.map_title),
            style = MaterialTheme.typography.titleLarge,
            color = colors.textPrimary
          )
          Text(
            text = stringResource(R.string.map_subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.textSecondary
          )
        }

        Box {
          GlassCard(
            cornerRadius = 50.dp,
            onClick = { showOriginMenu = true }
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
              verticalAlignment = Alignment.CenterVertically
            ) {
              Icon(
                imageVector = Icons.Rounded.MyLocation,
                contentDescription = stringResource(R.string.map_select_origin),
                tint = colors.accentPurple,
                modifier = Modifier.size(16.dp)
              )
              Spacer(modifier = Modifier.width(6.dp))
              Text(
                text = stringResource(
                  R.string.map_origin_label,
                  originPop?.pop?.localizedName(localeInfo.isPersian) ?: "--"
                ),
                style = MaterialTheme.typography.labelMedium,
                color = colors.textPrimary
              )
            }
          }
          DropdownMenu(
            expanded = showOriginMenu,
            onDismissRequest = { showOriginMenu = false }
          ) {
            pops.forEach { item ->
              DropdownMenuItem(
                text = {
                  Text("${item.pop.flag} ${item.pop.localizedDisplayTitle(localeInfo.isPersian)}")
                },
                onClick = {
                  onSelectOrigin(item.pop.id)
                  showOriginMenu = false
                }
              )
            }
          }
        }
      }

      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
      ) {
        LegendItem(color = colors.accentGreen, label = stringResource(R.string.map_legend_optimal))
        LegendItem(color = colors.accentYellow, label = stringResource(R.string.map_legend_good))
        LegendItem(color = colors.accentOrange, label = stringResource(R.string.map_legend_fair))
        LegendItem(color = colors.accentRed, label = stringResource(R.string.map_legend_high))
        Spacer(modifier = Modifier.weight(1f))
        if (zoom > 1.05f || pan != Offset.Zero) {
          IconButton(
            onClick = { focusRegion(MAP_REGION_PRESETS.first()) },
            modifier = Modifier.size(32.dp)
          ) {
            Icon(
              imageVector = Icons.Rounded.ZoomOutMap,
              contentDescription = null,
              tint = colors.accentCyan,
              modifier = Modifier.size(18.dp)
            )
          }
        }
      }

      Row(
        modifier = Modifier
          .fillMaxWidth()
          .horizontalScroll(rememberScrollState())
          .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        MAP_REGION_PRESETS.forEach { preset ->
          val isSelected = activePresetId == preset.id
          Box(
            modifier = Modifier
              .clip(RoundedCornerShape(50.dp))
              .background(
                if (isSelected) colors.accentCyan.copy(alpha = 0.20f) else colors.glassSurface
              )
              .border(
                width = 1.dp,
                color = if (isSelected) colors.accentCyan else colors.glassBorderStart,
                shape = RoundedCornerShape(50.dp)
              )
              .clickable { focusRegion(preset) }
              .padding(horizontal = 12.dp, vertical = 6.dp)
          ) {
            Text(
              text = stringResource(preset.labelRes),
              style = MaterialTheme.typography.labelMedium,
              color = if (isSelected) colors.accentCyan else colors.textSecondary,
              fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
            )
          }
        }
      }

      Box(
        modifier = Modifier
          .weight(1f)
          .fillMaxWidth()
          .padding(horizontal = 12.dp, vertical = 6.dp)
          .clip(RoundedCornerShape(24.dp))
          .background(
            Brush.verticalGradient(
              listOf(
                colors.bgGradient.first().copy(alpha = 0.94f),
                colors.glassSurface
              )
            )
          )
          .border(
            1.dp,
            Brush.linearGradient(listOf(colors.glassBorderStart, colors.glassBorderEnd)),
            RoundedCornerShape(24.dp)
          )
      ) {
        Canvas(
          modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { canvasSize = it }
            .pointerInput(Unit) {
              detectTransformGestures { _, panDelta, zoomDelta, _ ->
                val newZoom = (zoom * zoomDelta).coerceIn(1f, 6f)
                zoom = newZoom
                activePresetId = if (newZoom <= 1.05f) "all" else ""
                val w = canvasSize.width.toFloat()
                val h = canvasSize.height.toFloat()
                val (fitW, fitH) = fitMercatorSize(w, h)
                val maxPanX = ((fitW * newZoom) * 0.5f).coerceAtLeast(0f)
                val maxPanY = ((fitH * newZoom) * 0.5f).coerceAtLeast(0f)
                pan = Offset(
                  x = (pan.x + panDelta.x).coerceIn(-maxPanX, maxPanX),
                  y = (pan.y + panDelta.y).coerceIn(-maxPanY, maxPanY)
                )
              }
            }
            .pointerInput(pops, zoom, pan, canvasSize) {
              detectTapGestures(
                onDoubleTap = { tapOffset ->
                  if (canvasSize.width == 0 || canvasSize.height == 0) return@detectTapGestures
                  if (zoom > 1.5f) {
                    focusRegion(MAP_REGION_PRESETS.first())
                  } else {
                    val prevZoom = zoom.coerceAtLeast(1f)
                    val newZoom = 2.8f
                    val w = canvasSize.width.toFloat()
                    val h = canvasSize.height.toFloat()
                    val cx = w / 2f
                    val cy = h / 2f
                    val (fitW, fitH) = fitMercatorSize(w, h)
                    val maxPanX = ((fitW * newZoom) * 0.5f).coerceAtLeast(0f)
                    val maxPanY = ((fitH * newZoom) * 0.5f).coerceAtLeast(0f)
                    val scale = newZoom / prevZoom
                    zoom = newZoom
                    activePresetId = ""
                    pan = Offset(
                      x = ((pan.x - (tapOffset.x - cx)) * scale).coerceIn(-maxPanX, maxPanX),
                      y = ((pan.y - (tapOffset.y - cy)) * scale).coerceIn(-maxPanY, maxPanY)
                    )
                  }
                },
                onTap = { tapOffset ->
                  if (canvasSize.width == 0 || canvasSize.height == 0) return@detectTapGestures
                  var bestMatch: SdrPopWithPing? = null
                  var bestDist = Float.MAX_VALUE
                  pops.forEach { item ->
                    val pos = projectLatLon(
                      lat = item.pop.lat,
                      lon = item.pop.lon,
                      width = canvasSize.width.toFloat(),
                      height = canvasSize.height.toFloat(),
                      zoom = zoom,
                      pan = pan
                    )
                    val dist = hypot(pos.x - tapOffset.x, pos.y - tapOffset.y)
                    if (dist < 44.dp.toPx() && dist < bestDist) {
                      bestDist = dist
                      bestMatch = item
                    }
                  }
                  bestMatch?.let {
                    selectedPopId = it.pop.id
                    sheetDismissed = false
                  }
                }
              )
            }
            .testTag("world_map_canvas")
        ) {
          val w = size.width
          val h = size.height

          // Mercator coordinate graticule
          val gridColor = colors.accentCyan.copy(alpha = if (colors.isDark) 0.08f else 0.12f)
          val majorGridColor = colors.accentCyan.copy(alpha = if (colors.isDark) 0.16f else 0.22f)
          for (lonStep in -150..150 step 30) {
            val p1 = projectLatLon(MERCATOR_LAT_MAX, lonStep.toDouble(), w, h, zoom, pan)
            val p2 = projectLatLon(MERCATOR_LAT_MIN, lonStep.toDouble(), w, h, zoom, pan)
            drawLine(
              color = if (lonStep == 0) majorGridColor else gridColor,
              start = p1,
              end = p2,
              strokeWidth = (if (lonStep == 0) 1.1 else 0.8).dp.toPx()
            )
          }
          for (latStep in -45..75 step 30) {
            val p1 = projectLatLon(latStep.toDouble(), -180.0, w, h, zoom, pan)
            val p2 = projectLatLon(latStep.toDouble(), 180.0, w, h, zoom, pan)
            drawLine(
              color = if (latStep == 0) majorGridColor else gridColor,
              start = p1,
              end = p2,
              strokeWidth = (if (latStep == 0) 1.1 else 0.8).dp.toPx()
            )
          }
          // Equator line
          val eqLeft = projectLatLon(0.0, -180.0, w, h, zoom, pan)
          val eqRight = projectLatLon(0.0, 180.0, w, h, zoom, pan)
          drawLine(
            color = majorGridColor,
            start = eqLeft,
            end = eqRight,
            strokeWidth = 1.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f)
          )

          // Detailed world continent & island vector polygons
          val glowStroke = Stroke(
            width = 3.2.dp.toPx(),
            cap = StrokeCap.Round,
            join = StrokeJoin.Round
          )
          val crispStroke = Stroke(
            width = 1.15.dp.toPx(),
            cap = StrokeCap.Round,
            join = StrokeJoin.Round
          )
          WorldAtlasData.LANDMASS_POLYGONS.forEach { polygon ->
            val path = Path()
            polygon.forEachIndexed { idx, (lat, lon) ->
              val pt = projectLatLon(lat, lon, w, h, zoom, pan)
              if (idx == 0) path.moveTo(pt.x, pt.y) else path.lineTo(pt.x, pt.y)
            }
            path.close()
            drawPath(path, color = colors.mapLandFill)
            drawPath(
              path,
              color = colors.accentCyan.copy(alpha = 0.18f),
              style = glowStroke
            )
            drawPath(
              path,
              color = colors.mapLandStroke.copy(alpha = if (colors.isDark) 0.75f else 0.85f),
              style = crispStroke
            )
          }

          // Inland seas (Black Sea, Caspian Sea) for unmistakable Middle East & Eurasia geography
          val seaFill = colors.bgGradient.first().copy(alpha = 0.96f)
          WorldAtlasData.INLAND_SEA_CUTOUTS.forEach { polygon ->
            val path = Path()
            polygon.forEachIndexed { idx, (lat, lon) ->
              val pt = projectLatLon(lat, lon, w, h, zoom, pan)
              if (idx == 0) path.moveTo(pt.x, pt.y) else path.lineTo(pt.x, pt.y)
            }
            path.close()
            drawPath(path, color = seaFill)
            drawPath(
              path,
              color = colors.mapLandStroke.copy(alpha = if (colors.isDark) 0.75f else 0.85f),
              style = crispStroke
            )
          }

          // Animated routing arc from Origin POP to Selected POP
          if (originPop != null && selectedPop != null && originPop.pop.id != selectedPop.pop.id) {
            val startPt = projectLatLon(originPop.pop.lat, originPop.pop.lon, w, h, zoom, pan)
            val endPt = projectLatLon(selectedPop.pop.lat, selectedPop.pop.lon, w, h, zoom, pan)
            val midX = (startPt.x + endPt.x) / 2f
            val dist = hypot(endPt.x - startPt.x, endPt.y - startPt.y)
            val lift = min(dist * 0.35f, h * 0.28f)
            val ctrlPt = Offset(midX, ((startPt.y + endPt.y) / 2f) - lift)

            val arcPath = Path().apply {
              moveTo(startPt.x, startPt.y)
              quadraticTo(ctrlPt.x, ctrlPt.y, endPt.x, endPt.y)
            }
            val arcColor = pingMsColor(selectedPop.pingResult?.avgPingMs, colors.isDark)
            drawPath(
              path = arcPath,
              color = arcColor.copy(alpha = 0.28f),
              style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round)
            )
            drawPath(
              path = arcPath,
              brush = Brush.linearGradient(listOf(colors.accentPurple, arcColor)),
              style = Stroke(
                width = 2.2.dp.toPx(),
                cap = StrokeCap.Round,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(16f, 12f), -arcPhase)
              )
            )
            drawCircle(
              color = colors.accentPurple,
              radius = 5.5.dp.toPx(),
              center = startPt
            )
          }

          // Valve SDR POP pins plotted at exact Mercator lat/lon
          pops.forEach { item ->
            val pt = projectLatLon(item.pop.lat, item.pop.lon, w, h, zoom, pan)
            val ping = item.pingResult?.avgPingMs
            val pinColor = if (ping == null && item.pingResult == null) {
              colors.accentCyan
            } else {
              pingMsColor(ping, colors.isDark)
            }
            val isSelected = item.pop.id == selectedPop?.pop?.id
            val baseRadius = when {
              ping == null -> 4.8.dp.toPx()
              ping <= 40 -> 7.dp.toPx()
              ping <= 80 -> 6.2.dp.toPx()
              ping <= 120 -> 5.4.dp.toPx()
              else -> 4.8.dp.toPx()
            }

            if (isSelected) {
              drawCircle(
                color = pinColor.copy(alpha = 0.30f),
                radius = baseRadius * pulseRadius * 1.45f,
                center = pt
              )
              drawCircle(
                color = Color.White,
                radius = baseRadius + 2.2.dp.toPx(),
                center = pt,
                style = Stroke(width = 1.6.dp.toPx())
              )
            } else {
              drawCircle(
                color = pinColor.copy(alpha = 0.24f),
                radius = baseRadius * 1.65f,
                center = pt
              )
            }

            drawCircle(
              color = pinColor,
              radius = baseRadius,
              center = pt
            )

            if (isSelected || zoom >= 2.1f) {
              val label = item.pop.id.uppercase()
              val measured = textMeasurer.measure(
                text = label,
                style = TextStyle(
                  fontSize = if (isSelected) 10.sp else 8.5.sp,
                  fontWeight = FontWeight.Bold
                )
              )
              val labelOffset = Offset(
                x = pt.x + baseRadius + 4.dp.toPx(),
                y = pt.y - measured.size.height / 2f
              )
              if (labelOffset.x + measured.size.width <= w && labelOffset.y >= 0f && labelOffset.y + measured.size.height <= h) {
                drawText(
                  textLayoutResult = measured,
                  color = if (isSelected) Color.White else colors.textPrimary.copy(alpha = 0.9f),
                  topLeft = labelOffset
                )
              }
            }
          }
        }

        androidx.compose.animation.AnimatedVisibility(
          visible = selectedPop != null && !sheetDismissed,
          enter = fadeIn() + slideInVertically { it / 2 },
          modifier = Modifier
            .align(Alignment.BottomCenter)
            .padding(12.dp)
        ) {
          if (selectedPop != null) {
            MapPopOverlayCard(
              item = selectedPop,
              isPersian = localeInfo.isPersian,
              usePersianDigits = uiState.preferences.usePersianDigits,
              onDismiss = { sheetDismissed = true },
              onRetest = { onRetestPop(selectedPop.pop.id) },
              onOpenDetail = { onOpenDetail(selectedPop.pop.id) }
            )
          }
        }
      }
    }
  }
}

@Composable
private fun MapPopOverlayCard(
  item: SdrPopWithPing,
  isPersian: Boolean,
  usePersianDigits: Boolean,
  onDismiss: () -> Unit,
  onRetest: () -> Unit,
  onOpenDetail: () -> Unit
) {
  val colors = LocalRadarColors.current
  val ping = item.pingResult
  val relayText = item.pop.primaryRelay?.let { "${it.ip}:${it.port}" } ?: "--"

  GlassCard(
    modifier = Modifier
      .fillMaxWidth()
      .testTag("map_selected_pop_card"),
    cornerRadius = 20.dp,
    glowColor = colors.accentCyan,
    elevated = true
  ) {
    Column(modifier = Modifier.padding(16.dp)) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
      ) {
        Text(text = item.pop.flag, fontSize = 28.sp)
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = stringResource(
              R.string.detail_valve_sdr_title,
              item.pop.localizedDisplayTitle(isPersian)
            ),
            style = MaterialTheme.typography.titleMedium,
            color = colors.textPrimary,
            fontWeight = FontWeight.Bold
          )
          Text(
            text = "${item.pop.id.uppercase()} • $relayText",
            style = MaterialTheme.typography.labelMedium,
            color = colors.textSecondary
          )
        }
        AnimatedPingDisplay(
          pingMs = ping?.avgPingMs,
          status = item.effectiveStatus,
          usePersianDigits = usePersianDigits,
          fontSize = 26.sp
        )
        IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
          Icon(
            imageVector = Icons.Rounded.Close,
            contentDescription = stringResource(R.string.cd_back),
            tint = colors.textSecondary,
            modifier = Modifier.size(18.dp)
          )
        }
      }

      Spacer(modifier = Modifier.height(10.dp))

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
      ) {
        PingStatusChip(status = item.effectiveStatus)
        if (ping != null) {
          Text(
            text = "${stringResource(R.string.detail_jitter)}: ${
              NumberFormatter.formatInt(ping.jitterMs, usePersianDigits)
            } ${stringResource(R.string.unit_ms)}  •  ${stringResource(R.string.detail_stability_score)}: ${
              NumberFormatter.formatInt(ping.stabilityScore, usePersianDigits)
            }${stringResource(R.string.unit_percent)}",
            style = MaterialTheme.typography.labelSmall,
            color = colors.textSecondary
          )
        }
      }

      Spacer(modifier = Modifier.height(12.dp))

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
      ) {
        OutlinedButton(
          onClick = onRetest,
          modifier = Modifier.weight(1f),
          shape = RoundedCornerShape(14.dp)
        ) {
          Icon(
            imageVector = Icons.Rounded.Refresh,
            contentDescription = stringResource(R.string.cd_retest_pop),
            modifier = Modifier.size(16.dp)
          )
          Spacer(modifier = Modifier.width(6.dp))
          Text(text = stringResource(R.string.map_retest))
        }

        Button(
          onClick = onOpenDetail,
          modifier = Modifier.weight(1f),
          shape = RoundedCornerShape(14.dp),
          colors = ButtonDefaults.buttonColors(
            containerColor = colors.accentCyan,
            contentColor = if (colors.isDark) Color(0xFF00141A) else Color.White
          )
        ) {
          Text(
            text = stringResource(R.string.map_view_details),
            fontWeight = FontWeight.Bold
          )
        }
      }
    }
  }
}

@Composable
private fun LegendItem(color: Color, label: String) {
  val colors = LocalRadarColors.current
  Row(verticalAlignment = Alignment.CenterVertically) {
    Box(
      modifier = Modifier
        .size(8.dp)
        .clip(CircleShape)
        .background(color)
    )
    Spacer(modifier = Modifier.width(4.dp))
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall,
      color = colors.textSecondary
    )
  }
}

private const val MERCATOR_LAT_MIN = -58.0
private const val MERCATOR_LAT_MAX = 78.0

private fun mercatorY(latDeg: Double): Double {
  val clamped = latDeg.coerceIn(MERCATOR_LAT_MIN, MERCATOR_LAT_MAX)
  val rad = Math.toRadians(clamped)
  return ln(tan(PI / 4.0 + rad / 2.0))
}

private val MERC_Y_MAX = mercatorY(MERCATOR_LAT_MAX)
private val MERC_Y_MIN = mercatorY(MERCATOR_LAT_MIN)
private val MERC_Y_SPAN = MERC_Y_MAX - MERC_Y_MIN
private val MERCATOR_ASPECT = ((2.0 * PI) / MERC_Y_SPAN).toFloat()

private fun fitMercatorSize(width: Float, height: Float): Pair<Float, Float> {
  if (width <= 0f || height <= 0f) return 0f to 0f
  val fitW = min(width, height * MERCATOR_ASPECT)
  val fitH = fitW / MERCATOR_ASPECT
  return fitW to fitH
}

private fun baseMercatorPoint(
  lat: Double,
  lon: Double,
  width: Float,
  height: Float
): Offset {
  val (fitW, fitH) = fitMercatorSize(width, height)
  val mapLeft = (width - fitW) / 2f
  val mapTop = (height - fitH) / 2f
  val normX = ((lon.coerceIn(-180.0, 180.0) + 180.0) / 360.0).toFloat()
  val normY = ((MERC_Y_MAX - mercatorY(lat)) / MERC_Y_SPAN).toFloat()
  return Offset(
    x = mapLeft + normX * fitW,
    y = mapTop + normY * fitH
  )
}

private fun calculatePanToCenter(
  lat: Double,
  lon: Double,
  width: Float,
  height: Float,
  zoom: Float
): Offset {
  val base = baseMercatorPoint(lat, lon, width, height)
  val cx = width / 2f
  val cy = height / 2f
  return Offset(
    x = -(base.x - cx) * zoom,
    y = -(base.y - cy) * zoom
  )
}

private fun projectLatLon(
  lat: Double,
  lon: Double,
  width: Float,
  height: Float,
  zoom: Float,
  pan: Offset
): Offset {
  val base = baseMercatorPoint(lat, lon, width, height)
  val cx = width / 2f
  val cy = height / 2f
  return Offset(
    x = cx + (base.x - cx) * zoom + pan.x,
    y = cy + (base.y - cy) * zoom + pan.y
  )
}
