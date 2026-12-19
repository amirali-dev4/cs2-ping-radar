package com.example.features.map

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import com.example.shared.rememberRadarHaptics
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.ZoomOutMap
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.R
import com.example.core.model.MeasurementState
import com.example.core.model.OriginPreset
import com.example.core.model.SdrPopWithPing
import com.example.core.util.NumberFormatter
import com.example.features.home.MeasurementTypePill
import com.example.features.radar.RadarUiState
import com.example.shared.AnimatedPingDisplay
import com.example.shared.CyberBackground
import com.example.shared.GlassCard
import com.example.shared.LiquidGlassSurface
import com.example.shared.LocalActiveLocale
import com.example.shared.PingStatusChip
import com.example.shared.PredictiveBackScaleContainer
import com.example.ui.theme.LocalRadarColors
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import java.util.Locale

@Composable
fun WorldMapScreen(
  uiState: RadarUiState,
  onSelectOriginPreset: (OriginPreset) -> Unit,
  onSaveCustomOrigin: (Double, Double) -> Unit,
  onRetestPop: (String) -> Unit,
  onOpenDetail: (String) -> Unit,
  onBack: () -> Unit = {},
  modifier: Modifier = Modifier,
  mapViewModel: MapViewModel = viewModel()
) {
  val colors = LocalRadarColors.current
  val localeInfo = LocalActiveLocale.current
  val radarHaptics = rememberRadarHaptics()
  val mapState by mapViewModel.state.collectAsStateWithLifecycle()

  val animatedZoom by animateFloatAsState(
    targetValue = mapState.zoom,
    animationSpec = spring(
      dampingRatio = Spring.DampingRatioLowBouncy,
      stiffness = Spring.StiffnessMedium
    ),
    label = "mapSpringZoom"
  )
  val animatedPan by animateOffsetAsState(
    targetValue = mapState.pan,
    animationSpec = spring(
      dampingRatio = Spring.DampingRatioLowBouncy,
      stiffness = Spring.StiffnessMedium
    ),
    label = "mapSpringPan"
  )

  // Prepare sanitized + Equal-Earth projected POP nodes off the main thread
  val mapNodes by produceState<ImmutableList<MapPopNode>>(initialValue = persistentListOf(), uiState.allPops) {
    value = mapViewModel.prepareMapNodes(uiState.allPops)
  }

  LaunchedEffect(uiState.bestPop?.pop?.id, mapNodes) {
    val defaultId = uiState.bestPop?.pop?.id ?: mapNodes.firstOrNull()?.item?.pop?.id
    mapViewModel.ensureInitialSelection(defaultId)
  }

  val selectedPop = mapNodes.firstOrNull { it.item.pop.id == mapState.selectedPopId }?.item
    ?: uiState.bestPop?.takeIf { !PopCoordinateQuality.shouldHideOnMap(it.pop.id) }
    ?: mapNodes.firstOrNull()?.item

  var showOriginMenu by remember { mutableStateOf(false) }
  var showManualCoordDialog by remember { mutableStateOf(false) }

  val prefs = uiState.preferences
  val originLabel = if (prefs.originPreset == OriginPreset.CUSTOM) {
    String.format(Locale.US, "%.2f°, %.2f°", prefs.originLat, prefs.originLon)
  } else {
    stringResource(prefs.originPreset.labelRes)
  }

  PredictiveBackScaleContainer(
    enabled = true,
    onBack = onBack,
    modifier = modifier
  ) {
  CyberBackground(showParticles = false) {
    Column(
      modifier = Modifier
        .fillMaxSize()
        .statusBarsPadding()
    ) {
      // Header + Origin Selector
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
                text = stringResource(R.string.map_origin_label, originLabel),
                style = MaterialTheme.typography.labelMedium,
                color = colors.textPrimary
              )
            }
          }

          DropdownMenu(
            expanded = showOriginMenu,
            onDismissRequest = { showOriginMenu = false }
          ) {
            OriginPreset.entries.forEach { preset ->
              DropdownMenuItem(
                text = {
                  Text(
                    text = stringResource(preset.labelRes),
                    fontWeight = if (prefs.originPreset == preset) FontWeight.Bold else FontWeight.Normal,
                    color = if (prefs.originPreset == preset) colors.accentCyan else colors.textPrimary
                  )
                },
                onClick = {
                  showOriginMenu = false
                  if (preset == OriginPreset.CUSTOM) {
                    showManualCoordDialog = true
                  } else {
                    onSelectOriginPreset(preset)
                  }
                }
              )
            }
          }
        }
      }

      // Legend Row
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .horizontalScroll(rememberScrollState())
          .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
      ) {
        LegendItem(
          color = if (colors.isDark) Color(0xFF00F5D4) else Color(0xFF00897B),
          label = stringResource(R.string.map_legend_success)
        )
        LegendItem(
          color = colors.accentYellow,
          label = stringResource(R.string.map_legend_high)
        )
        LegendItem(
          color = colors.accentOrange,
          label = stringResource(R.string.status_stale)
        )
        LegendItem(
          color = colors.accentPurple,
          label = stringResource(R.string.map_legend_unavailable)
        )
        LegendItem(
          color = colors.accentRed,
          label = stringResource(R.string.status_failed)
        )
      }

      // Region Focus Presets
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .horizontalScroll(rememberScrollState())
          .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        EQUAL_EARTH_REGION_PRESETS.forEach { preset ->
          val isSelected = mapState.activePresetId == preset.id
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
              .clickable {
                radarHaptics.zoomDetent()
                mapViewModel.focusRegion(preset)
              }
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

      // Equal Earth Map Viewport
      val viewportBgBrush = remember(colors.isDark) {
        Brush.radialGradient(
          colors = if (colors.isDark) {
            listOf(Color(0xFF0A112E), Color(0xFF050819))
          } else {
            listOf(Color(0xFFEAF2FF), Color(0xFFD6E4FA))
          }
        )
      }
      val viewportBorderBrush = remember(colors.glassBorderStart, colors.glassBorderEnd) {
        Brush.linearGradient(listOf(colors.glassBorderStart, colors.glassBorderEnd))
      }
      Box(
        modifier = Modifier
          .weight(1f)
          .fillMaxWidth()
          .padding(horizontal = 8.dp, vertical = 4.dp)
          .clip(RoundedCornerShape(24.dp))
          .background(viewportBgBrush)
          .border(1.dp, viewportBorderBrush, RoundedCornerShape(24.dp))
      ) {
        EqualEarthMapCanvas(
          staticPaths = mapState.staticPaths,
          geoFeatures = mapState.geoFeatures,
          popNodes = mapNodes,
          originLat = prefs.originLat,
          originLon = prefs.originLon,
          zoomProvider = { animatedZoom },
          panProvider = { animatedPan },
          canvasSize = mapState.canvasSize,
          selectedPopId = mapState.selectedPopId,
          onCanvasSizeChanged = mapViewModel::onCanvasSizeChanged,
          onTransformGesture = mapViewModel::onTransformGesture,
          onDoubleTap = { offset ->
            radarHaptics.zoomDetent()
            mapViewModel.onDoubleTap(offset)
          },
          onSelectPop = { popId ->
            radarHaptics.selectionTick()
            mapViewModel.selectPop(popId)
          },
          onClusterTap = { cluster ->
            radarHaptics.zoomDetent()
            mapViewModel.zoomIntoCluster(cluster.avgLat, cluster.avgLon)
          }
        )

        // Floating Zoom Controls (100% - 320%)
        Column(
          modifier = Modifier
            .align(Alignment.TopEnd)
            .padding(10.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(colors.glassSurfaceElevated.copy(alpha = 0.88f))
            .border(1.dp, colors.glassBorderStart.copy(alpha = 0.45f), RoundedCornerShape(16.dp)),
          horizontalAlignment = Alignment.CenterHorizontally
        ) {
          IconButton(
            onClick = {
              radarHaptics.zoomDetent()
              mapViewModel.stepZoom(0.55f)
            },
            enabled = mapState.zoom < MapViewModel.MAX_ZOOM - 0.01f,
            modifier = Modifier.size(36.dp)
          ) {
            Icon(
              imageVector = Icons.Rounded.Add,
              contentDescription = null,
              tint = colors.accentCyan,
              modifier = Modifier.size(18.dp)
            )
          }
          IconButton(
            onClick = {
              radarHaptics.zoomDetent()
              mapViewModel.stepZoom(-0.55f)
            },
            enabled = mapState.zoom > MapViewModel.MIN_ZOOM + 0.01f,
            modifier = Modifier.size(36.dp)
          ) {
            Icon(
              imageVector = Icons.Rounded.Remove,
              contentDescription = null,
              tint = colors.accentCyan,
              modifier = Modifier.size(18.dp)
            )
          }
          if (mapState.zoom > 1.05f || mapState.pan != Offset.Zero) {
            IconButton(
              onClick = {
                radarHaptics.zoomDetent()
                mapViewModel.focusRegion(EQUAL_EARTH_REGION_PRESETS.first())
              },
              modifier = Modifier.size(36.dp)
            ) {
              Icon(
                imageVector = Icons.Rounded.ZoomOutMap,
                contentDescription = null,
                tint = colors.accentPurple,
                modifier = Modifier.size(16.dp)
              )
            }
          }
        }

        // Bottom Selected POP Card
        MapBottomSheetOverlay(
          visible = selectedPop != null && !mapState.sheetDismissed,
          selectedPop = selectedPop,
          isPersian = localeInfo.isPersian,
          usePersianDigits = prefs.usePersianDigits,
          onDismiss = mapViewModel::dismissSheet,
          onRetestPop = onRetestPop,
          onOpenDetail = onOpenDetail,
          modifier = Modifier
            .align(Alignment.BottomCenter)
            .padding(12.dp)
        )
      }
    }
  }
  }

  if (showManualCoordDialog) {
    ManualOriginDialog(
      initialLat = prefs.originLat,
      initialLon = prefs.originLon,
      onDismiss = { showManualCoordDialog = false },
      onSave = { lat, lon ->
        onSaveCustomOrigin(lat, lon)
        showManualCoordDialog = false
      }
    )
  }
}

@Composable
private fun ManualOriginDialog(
  initialLat: Double,
  initialLon: Double,
  onDismiss: () -> Unit,
  onSave: (Double, Double) -> Unit
) {
  val colors = LocalRadarColors.current
  var latText by remember { mutableStateOf(String.format(Locale.US, "%.4f", initialLat)) }
  var lonText by remember { mutableStateOf(String.format(Locale.US, "%.4f", initialLon)) }
  var hasError by remember { mutableStateOf(false) }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.origin_custom)) },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(
          value = latText,
          onValueChange = { latText = it; hasError = false },
          label = { Text(stringResource(R.string.settings_origin_lat)) },
          singleLine = true,
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
          isError = hasError
        )
        OutlinedTextField(
          value = lonText,
          onValueChange = { lonText = it; hasError = false },
          label = { Text(stringResource(R.string.settings_origin_lon)) },
          singleLine = true,
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
          isError = hasError
        )
        if (hasError) {
          Text(
            text = stringResource(R.string.settings_origin_invalid),
            style = MaterialTheme.typography.labelSmall,
            color = colors.accentRed
          )
        }
      }
    },
    confirmButton = {
      Button(
        onClick = {
          val lat = latText.trim().replace(',', '.').toDoubleOrNull()
          val lon = lonText.trim().replace(',', '.').toDoubleOrNull()
          if (lat != null && lon != null && lat in -90.0..90.0 && lon in -180.0..180.0) {
            onSave(lat, lon)
          } else {
            hasError = true
          }
        }
      ) {
        Text(stringResource(R.string.settings_origin_save))
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) {
        Text(stringResource(R.string.cd_back))
      }
    }
  )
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

  LiquidGlassSurface(
    modifier = Modifier
      .fillMaxWidth()
      .testTag("map_selected_pop_card"),
    shape = RoundedCornerShape(24.dp),
    cornerRadiusForGlow = 24.dp,
    accentGlow = colors.accentCyan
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
          pingMs = if (ping?.hasValidRtt == true) ping.avgPingMs else null,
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
        Row(
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          verticalAlignment = Alignment.CenterVertically
        ) {
          PingStatusChip(status = item.effectiveStatus)
          if (ping != null && ping.measurementState != MeasurementState.UNAVAILABLE) {
            MeasurementTypePill(
              type = ping.measurementType,
              viaRelayPopId = ping.viaRelayPopId,
              isLegacy = ping.isLegacy
            )
          }
        }
        val metricParts = buildList {
          ping?.jitterMs?.let {
            add("${stringResource(R.string.detail_jitter)}: ${NumberFormatter.formatInt(it, usePersianDigits)} ${stringResource(R.string.unit_ms)}")
          }
          ping?.packetLossPercent?.let {
            if (it > 0) {
              add("${stringResource(R.string.detail_packet_loss)}: ${NumberFormatter.formatInt(it, usePersianDigits)}${stringResource(R.string.unit_percent)}")
            }
          }
          ping?.stabilityScore?.let {
            add("${stringResource(R.string.detail_stability_score)}: ${NumberFormatter.formatInt(it, usePersianDigits)}${stringResource(R.string.unit_percent)}")
          }
        }
        if (metricParts.isNotEmpty()) {
          Text(
            text = metricParts.joinToString("  •  "),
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

@Composable
private fun MapBottomSheetOverlay(
  visible: Boolean,
  selectedPop: SdrPopWithPing?,
  isPersian: Boolean,
  usePersianDigits: Boolean,
  onDismiss: () -> Unit,
  onRetestPop: (String) -> Unit,
  onOpenDetail: (String) -> Unit,
  modifier: Modifier = Modifier
) {
  Box(modifier = modifier) {
    AnimatedVisibility(
      visible = visible,
      enter = fadeIn() + slideInVertically { it / 2 }
    ) {
      if (selectedPop != null) {
        MapPopOverlayCard(
          item = selectedPop,
          isPersian = isPersian,
          usePersianDigits = usePersianDigits,
          onDismiss = onDismiss,
          onRetest = { onRetestPop(selectedPop.pop.id) },
          onOpenDetail = { onOpenDetail(selectedPop.pop.id) }
        )
      }
    }
  }
}
