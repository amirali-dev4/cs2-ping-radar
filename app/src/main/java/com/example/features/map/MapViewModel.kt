package com.example.features.map

import android.app.Application
import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.R
import com.example.core.model.SdrPopWithPing
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.hypot

@Immutable
data class MapRegionPreset(
  val id: String,
  val labelRes: Int,
  val centerLat: Double,
  val centerLon: Double,
  val targetZoom: Float
)

val EQUAL_EARTH_REGION_PRESETS: ImmutableList<MapRegionPreset> = persistentListOf(
  MapRegionPreset("all", R.string.continent_all, 15.0, 10.0, 1.0f),
  MapRegionPreset("me", R.string.continent_middle_east, 29.0, 50.0, 2.8f),
  MapRegionPreset("eu", R.string.continent_europe, 50.5, 11.0, 3.0f),
  MapRegionPreset("as", R.string.continent_asia, 26.0, 104.0, 2.2f),
  MapRegionPreset("na", R.string.continent_north_america, 40.0, -96.0, 2.2f)
)

@Immutable
data class MapPopNode(
  val item: SdrPopWithPing,
  val normX: Float,
  val normY: Float
)

@Immutable
data class MapCluster(
  val id: String,
  val members: ImmutableList<MapPopNode>,
  val center: Offset,
  val avgLat: Double,
  val avgLon: Double
) {
  val isSingle: Boolean get() = members.size == 1
  val primary: MapPopNode get() = members.first()
}

@Immutable
data class StaticWorldPaths(
  val width: Float,
  val height: Float,
  val globePath: Path,
  val meridiansPath: Path,
  val primeMeridianPath: Path,
  val parallelsPath: Path,
  val equatorPath: Path,
  val mergedCountriesPath: Path,
  val buildTimeMs: Double
)

@Immutable
data class MapViewportState(
  val geoFeatures: ImmutableList<GeoProjectedFeature> = persistentListOf(),
  val staticPaths: StaticWorldPaths? = null,
  val isGeoLoaded: Boolean = false,
  val zoom: Float = MapViewModel.INITIAL_TACTICAL_ZOOM,
  val pan: Offset = Offset.Zero,
  val activePresetId: String = "tactical",
  val selectedPopId: String? = null,
  val sheetDismissed: Boolean = false,
  val canvasSize: IntSize = IntSize.Zero
)

/**
 * Dedicated ViewModel for the Equal Earth SDR World Map.
 * Loads Natural Earth 1:110m GeoJSON and pre-calculates base X/Y Path geometry on background threads,
 * manages constrained zoom (100%..320%) & pan state, and provides POP clustering.
 */
class MapViewModel(application: Application) : AndroidViewModel(application) {

  private val geoRepository = NaturalEarthGeoRepository(application)

  private val _state = MutableStateFlow(MapViewportState())
  val state: StateFlow<MapViewportState> = _state.asStateFlow()

  private var pathBuildJob: Job? = null

  private var initialFramingApplied = false

  init {
    viewModelScope.launch {
      val features = geoRepository.loadProjectedFeatures()
      _state.update { it.copy(geoFeatures = features, isGeoLoaded = true) }
      val size = _state.value.canvasSize
      if (size.width > 0 && size.height > 0) {
        scheduleBackgroundPathBuild(features, size)
      }
    }
  }

  fun onCanvasSizeChanged(size: IntSize) {
    if (_state.value.canvasSize == size) return
    _state.update { current ->
      val shouldApplyInitialPan = !initialFramingApplied && size.width > 0 && size.height > 0
      val initialPan = if (shouldApplyInitialPan) {
        initialFramingApplied = true
        EqualEarthProjection.calculatePanToCenter(
          latDeg = 28.0,
          lonDeg = 34.0,
          width = size.width.toFloat(),
          height = size.height.toFloat(),
          zoom = current.zoom
        )
      } else {
        current.pan
      }
      current.copy(canvasSize = size, pan = initialPan)
    }
    val features = _state.value.geoFeatures
    if (features.isNotEmpty() && size.width > 0 && size.height > 0) {
      scheduleBackgroundPathBuild(features, size)
    }
  }

  private fun scheduleBackgroundPathBuild(
    features: ImmutableList<GeoProjectedFeature>,
    size: IntSize
  ) {
    pathBuildJob?.cancel()
    pathBuildJob = viewModelScope.launch {
      val built = buildStaticWorldPathsOffMain(
        features = features,
        width = size.width.toFloat(),
        height = size.height.toFloat()
      )
      _state.update { it.copy(staticPaths = built) }
    }
  }

  private suspend fun buildStaticWorldPathsOffMain(
    features: ImmutableList<GeoProjectedFeature>,
    width: Float,
    height: Float
  ): StaticWorldPaths = withContext(Dispatchers.Default) {
    val startNs = System.nanoTime()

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

    var ringCount = 0
    val mergedCountriesPath = Path()
    features.forEach { feature ->
      feature.rings.forEach { ring ->
        ringCount++
        ring.forEachIndexed { idx, norm ->
          val pt = EqualEarthProjection.normalizedToCanvas(
            normX = norm.x,
            normY = norm.y,
            width = width,
            height = height,
            zoom = 1f,
            pan = Offset.Zero
          )
          if (idx == 0) mergedCountriesPath.moveTo(pt.x, pt.y)
          else mergedCountriesPath.lineTo(pt.x, pt.y)
        }
        mergedCountriesPath.close()
      }
    }

    val elapsedNs = System.nanoTime() - startNs
    MapPerfTracker.recordBackgroundPathBuild(features.size, ringCount, elapsedNs)

    StaticWorldPaths(
      width = width,
      height = height,
      globePath = globePath,
      meridiansPath = meridiansPath,
      primeMeridianPath = primeMeridianPath,
      parallelsPath = parallelsPath,
      equatorPath = equatorPath,
      mergedCountriesPath = mergedCountriesPath,
      buildTimeMs = MapPerfTracker.nsToMs(elapsedNs)
    )
  }

  fun ensureInitialSelection(defaultPopId: String?) {
    if (_state.value.selectedPopId == null && defaultPopId != null) {
      _state.update { it.copy(selectedPopId = defaultPopId) }
    }
  }

  fun onTransformGesture(panDelta: Offset, zoomDelta: Float) {
    _state.update { current ->
      val w = current.canvasSize.width.toFloat()
      val h = current.canvasSize.height.toFloat()
      val newZoom = (current.zoom * zoomDelta).coerceIn(MIN_ZOOM, MAX_ZOOM)
      val updatedPan = if (w > 0f && h > 0f) {
        EqualEarthProjection.clampPan(
          pan = Offset(current.pan.x + panDelta.x, current.pan.y + panDelta.y),
          width = w,
          height = h,
          zoom = newZoom
        )
      } else {
        Offset.Zero
      }
      current.copy(
        zoom = newZoom,
        pan = if (newZoom <= 1.01f) Offset.Zero else updatedPan,
        activePresetId = if (newZoom <= 1.05f) "all" else ""
      )
    }
  }

  fun onDoubleTap(tapOffset: Offset) {
    _state.update { current ->
      val w = current.canvasSize.width.toFloat()
      val h = current.canvasSize.height.toFloat()
      if (w <= 0f || h <= 0f) return@update current

      if (current.zoom > 1.6f) {
        current.copy(zoom = MIN_ZOOM, pan = Offset.Zero, activePresetId = "all")
      } else {
        val prevZoom = current.zoom.coerceAtLeast(MIN_ZOOM)
        val newZoom = 2.4f.coerceIn(MIN_ZOOM, MAX_ZOOM)
        val scale = newZoom / prevZoom
        val cx = w / 2f
        val cy = h / 2f
        val newPan = EqualEarthProjection.clampPan(
          pan = Offset(
            x = (current.pan.x - (tapOffset.x - cx)) * scale,
            y = (current.pan.y - (tapOffset.y - cy)) * scale
          ),
          width = w,
          height = h,
          zoom = newZoom
        )
        current.copy(zoom = newZoom, pan = newPan, activePresetId = "")
      }
    }
  }

  fun focusRegion(preset: MapRegionPreset) {
    _state.update { current ->
      val targetZoom = preset.targetZoom.coerceIn(MIN_ZOOM, MAX_ZOOM)
      val w = current.canvasSize.width.toFloat()
      val h = current.canvasSize.height.toFloat()
      val targetPan = if (targetZoom <= 1.01f || w <= 0f || h <= 0f) {
        Offset.Zero
      } else {
        EqualEarthProjection.calculatePanToCenter(
          latDeg = preset.centerLat,
          lonDeg = preset.centerLon,
          width = w,
          height = h,
          zoom = targetZoom
        )
      }
      current.copy(
        zoom = targetZoom,
        pan = targetPan,
        activePresetId = preset.id
      )
    }
  }

  fun zoomIntoCluster(lat: Double, lon: Double) {
    _state.update { current ->
      val w = current.canvasSize.width.toFloat()
      val h = current.canvasSize.height.toFloat()
      val nextZoom = (current.zoom * 1.75f).coerceIn(2.2f, MAX_ZOOM)
      val nextPan = if (w > 0f && h > 0f) {
        EqualEarthProjection.calculatePanToCenter(lat, lon, w, h, nextZoom)
      } else {
        Offset.Zero
      }
      current.copy(zoom = nextZoom, pan = nextPan, activePresetId = "")
    }
  }

  fun stepZoom(delta: Float) {
    _state.update { current ->
      val w = current.canvasSize.width.toFloat()
      val h = current.canvasSize.height.toFloat()
      val newZoom = (current.zoom + delta).coerceIn(MIN_ZOOM, MAX_ZOOM)
      val scale = newZoom / current.zoom.coerceAtLeast(MIN_ZOOM)
      val newPan = if (newZoom <= 1.01f || w <= 0f || h <= 0f) {
        Offset.Zero
      } else {
        EqualEarthProjection.clampPan(
          pan = Offset(current.pan.x * scale, current.pan.y * scale),
          width = w,
          height = h,
          zoom = newZoom
        )
      }
      current.copy(
        zoom = newZoom,
        pan = newPan,
        activePresetId = if (newZoom <= 1.05f) "all" else ""
      )
    }
  }

  fun selectPop(popId: String) {
    _state.update { it.copy(selectedPopId = popId, sheetDismissed = false) }
  }

  fun dismissSheet() {
    _state.update { it.copy(sheetDismissed = true) }
  }

  suspend fun prepareMapNodes(rawPops: List<SdrPopWithPing>): ImmutableList<MapPopNode> =
    withContext(Dispatchers.Default) {
      PopCoordinateQuality.applyToMapPops(rawPops).map { item ->
        val (nx, ny) = EqualEarthProjection.projectNormalized(item.pop.lat, item.pop.lon)
        MapPopNode(item = item, normX = nx, normY = ny)
      }.toImmutableList()
    }

  companion object {
    const val MIN_ZOOM = 1.0f   // 100%
    const val MAX_ZOOM = 3.2f   // 320%
    const val INITIAL_TACTICAL_ZOOM = 1.48f

    /**
     * Computes deterministic Quadratic Bézier control point for a POP routing arc
     * based on [popId] hash so overlapping regions fan out cleanly without colliding lines.
     */
    fun computeArcControlPoint(
      start: Offset,
      end: Offset,
      popId: String,
      canvasHeight: Float
    ): Offset {
      val dx = end.x - start.x
      val dy = end.y - start.y
      val dist = hypot(dx, dy).coerceAtLeast(1f)
      val midX = (start.x + end.x) / 2f
      val midY = (start.y + end.y) / 2f

      val hash = abs(popId.hashCode())
      // Deterministic variance in [-1f, +1f] and lift factor in [0.24f, 0.44f]
      val signedJitter = ((hash % 201) - 100) / 100f
      val liftFraction = 0.24f + ((hash / 201) % 21) * 0.01f
      val archLift = (dist * liftFraction).coerceIn(22f, canvasHeight * 0.36f)

      // Unit perpendicular vector to the start->end segment
      val perpX = -dy / dist
      val perpY = dx / dist
      val lateralOffset = dist * 0.14f * signedJitter

      return Offset(
        x = midX + perpX * lateralOffset,
        y = midY - archLift + perpY * lateralOffset * 0.45f
      )
    }

    /**
     * Groups nearby POP nodes into clusters when zoomed out so pins never clutter.
     * Actively probing POPs and the currently selected POP remain accessible.
     */
    fun clusterNodes(
      nodes: List<MapPopNode>,
      width: Float,
      height: Float,
      zoom: Float,
      pan: Offset,
      baseClusterRadiusPx: Float,
      selectedPopId: String?
    ): ImmutableList<MapCluster> {
      if (nodes.isEmpty() || width <= 0f || height <= 0f) return persistentListOf()

      // Disable clustering once zoomed in >= 2.25x (225%)
      val effectiveThreshold = if (zoom >= 2.25f) {
        0f
      } else {
        baseClusterRadiusPx * ((2.25f - zoom) / 1.25f).coerceIn(0f, 1f)
      }

      val projected = nodes.map { node ->
        node to EqualEarthProjection.normalizedToCanvas(
          normX = node.normX,
          normY = node.normY,
          width = width,
          height = height,
          zoom = zoom,
          pan = pan
        )
      }

      if (effectiveThreshold <= 1f) {
        return projected.map { (node, pos) ->
          MapCluster(
            id = node.item.pop.id,
            members = persistentListOf(node),
            center = pos,
            avgLat = node.item.pop.lat,
            avgLon = node.item.pop.lon
          )
        }.toImmutableList()
      }

      // Prioritize selected/probing/lowest-ping POPs as cluster seeds
      val sorted = projected.sortedWith(
        compareBy<Pair<MapPopNode, Offset>>(
          { it.first.item.pop.id != selectedPopId },
          { !it.first.item.isProbing },
          { it.first.item.pingResult?.avgPingMs ?: Int.MAX_VALUE }
        )
      )

      val assigned = BooleanArray(sorted.size)
      val clusters = ArrayList<MapCluster>(sorted.size)

      for (i in sorted.indices) {
        if (assigned[i]) continue
        assigned[i] = true
        val (seedNode, seedPos) = sorted[i]
        val group = mutableListOf(seedNode to seedPos)

        for (j in i + 1 until sorted.size) {
          if (assigned[j]) continue
          val (candNode, candPos) = sorted[j]
          // Keep actively probing POPs as dedicated visible targets
          if (candNode.item.isProbing) continue
          val dist = hypot(candPos.x - seedPos.x, candPos.y - seedPos.y)
          if (dist <= effectiveThreshold) {
            assigned[j] = true
            group.add(candNode to candPos)
          }
        }

        val members = group.map { it.first }.toImmutableList()
        val centerX = group.map { it.second.x }.average().toFloat()
        val centerY = group.map { it.second.y }.average().toFloat()
        val avgLat = members.map { it.item.pop.lat }.average()
        val avgLon = members.map { it.item.pop.lon }.average()

        clusters.add(
          MapCluster(
            id = members.joinToString("_") { it.item.pop.id },
            members = members,
            center = Offset(centerX, centerY),
            avgLat = avgLat,
            avgLon = avgLon
          )
        )
      }
      return clusters.toImmutableList()
    }
  }
}
