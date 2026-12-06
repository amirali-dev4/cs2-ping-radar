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
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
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
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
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
import kotlin.math.hypot
import kotlin.math.min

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
            onClick = {
              zoom = 1f
              pan = Offset.Zero
            },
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

      Box(
        modifier = Modifier
          .weight(1f)
          .fillMaxWidth()
          .padding(horizontal = 12.dp, vertical = 6.dp)
          .clip(RoundedCornerShape(24.dp))
          .background(colors.glassSurface)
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
                val newZoom = (zoom * zoomDelta).coerceIn(1f, 3.5f)
                zoom = newZoom
                val maxPanX = (canvasSize.width * (newZoom - 1f)) / 2f
                val maxPanY = (canvasSize.height * (newZoom - 1f)) / 2f
                pan = Offset(
                  x = (pan.x + panDelta.x).coerceIn(-maxPanX, maxPanX),
                  y = (pan.y + panDelta.y).coerceIn(-maxPanY, maxPanY)
                )
              }
            }
            .pointerInput(pops, zoom, pan, canvasSize) {
              detectTapGestures { tapOffset ->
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
            }
            .testTag("world_map_canvas")
        ) {
          val w = size.width
          val h = size.height

          val gridColor = colors.accentCyan.copy(alpha = if (colors.isDark) 0.10f else 0.14f)
          for (lonStep in -150..150 step 30) {
            val p1 = projectLatLon(80.0, lonStep.toDouble(), w, h, zoom, pan)
            val p2 = projectLatLon(-65.0, lonStep.toDouble(), w, h, zoom, pan)
            drawLine(gridColor, p1, p2, strokeWidth = 1.dp.toPx())
          }
          for (latStep in -60..75 step 30) {
            val p1 = projectLatLon(latStep.toDouble(), -180.0, w, h, zoom, pan)
            val p2 = projectLatLon(latStep.toDouble(), 180.0, w, h, zoom, pan)
            drawLine(gridColor, p1, p2, strokeWidth = 1.dp.toPx())
          }

          WORLD_CONTINENT_POLYGONS.forEach { polygon ->
            val path = Path()
            polygon.forEachIndexed { idx, (lat, lon) ->
              val pt = projectLatLon(lat, lon, w, h, zoom, pan)
              if (idx == 0) path.moveTo(pt.x, pt.y) else path.lineTo(pt.x, pt.y)
            }
            path.close()
            drawPath(path, color = colors.mapLandFill)
            drawPath(path, color = colors.mapLandStroke, style = Stroke(width = 1.1.dp.toPx()))
          }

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
              radius = 6.dp.toPx(),
              center = startPt
            )
          }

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
              ping == null -> 5.5.dp.toPx()
              ping <= 40 -> 8.dp.toPx()
              ping <= 80 -> 7.dp.toPx()
              ping <= 120 -> 6.dp.toPx()
              else -> 5.5.dp.toPx()
            }

            if (isSelected) {
              drawCircle(
                color = pinColor.copy(alpha = 0.28f),
                radius = baseRadius * pulseRadius * 1.4f,
                center = pt
              )
              drawCircle(
                color = Color.White,
                radius = baseRadius + 2.5.dp.toPx(),
                center = pt,
                style = Stroke(width = 1.6.dp.toPx())
              )
            } else {
              drawCircle(
                color = pinColor.copy(alpha = 0.25f),
                radius = baseRadius * 1.65f,
                center = pt
              )
            }

            drawCircle(
              color = pinColor,
              radius = baseRadius,
              center = pt
            )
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

private fun projectLatLon(
  lat: Double,
  lon: Double,
  width: Float,
  height: Float,
  zoom: Float,
  pan: Offset
): Offset {
  val baseX = ((lon.toFloat() + 180f) / 360f) * width
  val clampedLat = lat.coerceIn(-65.0, 80.0).toFloat()
  val baseY = ((80f - clampedLat) / 145f) * height
  val cx = width / 2f
  val cy = height / 2f
  return Offset(
    x = cx + (baseX - cx) * zoom + pan.x,
    y = cy + (baseY - cy) * zoom + pan.y
  )
}

private val WORLD_CONTINENT_POLYGONS: List<List<Pair<Double, Double>>> = listOf(
  listOf(
    70.0 to -162.0, 71.0 to -130.0, 62.0 to -94.0, 52.0 to -56.0,
    43.0 to -66.0, 30.0 to -81.0, 25.0 to -80.0, 29.0 to -90.0,
    20.0 to -96.0, 15.0 to -85.0, 9.0 to -79.0, 18.0 to -104.0,
    32.0 to -117.0, 48.0 to -125.0, 60.0 to -148.0
  ),
  listOf(
    11.0 to -74.0, 10.0 to -62.0, -5.0 to -35.0, -23.0 to -42.0,
    -35.0 to -57.0, -54.0 to -68.0, -42.0 to -74.0, -18.0 to -71.0,
    -2.0 to -80.0
  ),
  listOf(
    81.0 to -35.0, 76.0 to -18.0, 60.0 to -44.0, 70.0 to -55.0, 78.0 to -68.0
  ),
  listOf(
    36.0 to -9.0, 43.0 to -9.0, 48.0 to -5.0, 51.0 to 2.0,
    58.0 to 5.0, 70.0 to 20.0, 69.0 to 32.0, 60.0 to 30.0,
    54.0 to 28.0, 46.0 to 30.0, 41.0 to 29.0, 38.0 to 24.0,
    41.0 to 16.0, 44.0 to 8.0, 38.0 to -1.0
  ),
  listOf(
    58.5 to -5.0, 57.0 to -2.0, 51.0 to 1.5, 50.0 to -5.5, 54.5 to -6.0
  ),
  listOf(
    36.0 to -6.0, 37.0 to 10.0, 31.0 to 32.0, 15.0 to 41.0,
    11.0 to 51.0, -4.0 to 40.0, -26.0 to 33.0, -34.0 to 18.0,
    -15.0 to 12.0, 4.0 to 9.0, 5.0 to -8.0, 15.0 to -17.0
  ),
  listOf(
    41.0 to 29.0, 42.0 to 42.0, 55.0 to 60.0, 68.0 to 70.0,
    72.0 to 120.0, 66.0 to 170.0, 52.0 to 141.0, 40.0 to 129.0,
    31.0 to 122.0, 22.0 to 114.0, 12.0 to 109.0, 2.0 to 103.0,
    15.0 to 97.0, 22.0 to 90.0, 8.0 to 77.0, 23.0 to 68.0,
    25.0 to 56.0, 13.0 to 44.0, 29.0 to 35.0, 36.0 to 36.0
  ),
  listOf(
    45.0 to 142.0, 40.0 to 142.0, 34.0 to 136.0, 32.0 to 130.0, 38.0 to 139.0
  ),
  listOf(
    -12.0 to 130.0, -14.0 to 144.0, -28.0 to 153.0, -38.0 to 147.0,
    -35.0 to 136.0, -33.0 to 115.0, -20.0 to 118.0
  )
)
