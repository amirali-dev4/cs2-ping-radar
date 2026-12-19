package com.example.features.radar

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.R
import com.example.core.data.local.PingHistoryEntity
import com.example.core.data.local.PreferencesRepository
import com.example.core.data.local.RadarDatabase
import com.example.core.data.repository.SdrRepository
import com.example.core.model.AppLanguage
import com.example.core.model.AppThemeMode
import com.example.core.model.Continent
import com.example.core.model.MeasurementCapability
import com.example.core.model.MeasurementState
import com.example.core.model.PingHistoryPoint
import com.example.core.model.PingResult
import com.example.core.model.PingStatus
import com.example.core.model.RecommendationOutcome
import com.example.core.model.RouteSnapshot
import com.example.core.model.RouteTagPreset
import com.example.core.model.ScanProgress
import com.example.core.model.SdrPop
import com.example.core.model.SdrPopWithPing
import com.example.core.model.SmartRecommendation
import com.example.core.model.SortMode
import com.example.core.model.StressTestUiState
import com.example.core.model.UserPreferences
import com.example.core.network.NetworkStatusHelper
import com.example.core.network.ScanEvent
import com.example.core.network.SmartServerAdvisor
import com.example.core.network.UnavailableValveSdrNativeBridge
import androidx.compose.runtime.Immutable
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed interface RadarToast {
  data class MessageRes(val resId: Int, val args: List<Any> = emptyList()) : RadarToast
  data class ScanDone(val bestPop: SdrPopWithPing?) : RadarToast
}

@Immutable
data class RadarUiState(
  val preferences: UserPreferences = UserPreferences(),
  val allPops: ImmutableList<SdrPopWithPing> = persistentListOf(),
  val filteredPops: ImmutableList<SdrPopWithPing> = persistentListOf(),
  val bestPop: SdrPopWithPing? = null,
  val scanProgress: ScanProgress = ScanProgress(),
  val isRefreshingSdrList: Boolean = false,
  val selectedContinent: Continent = Continent.ALL,
  val sortMode: SortMode = SortMode.LOWEST_PING,
  val searchQuery: String = "",
  val lastScanTimeMillis: Long? = null,
  val isInitialLoading: Boolean = true,
  val smartRecommendation: SmartRecommendation? = null,
  val recommendationOutcome: RecommendationOutcome = RecommendationOutcome.Unavailable(
    UnavailableValveSdrNativeBridge.DEFAULT_REASON
  ),
  val measurementCapability: MeasurementCapability = MeasurementCapability(
    available = false,
    supportedTypes = emptySet(),
    status = MeasurementState.UNAVAILABLE,
    reason = UnavailableValveSdrNativeBridge.DEFAULT_REASON
  ),
  val routeSnapshots: ImmutableList<RouteSnapshot> = persistentListOf()
)

class RadarViewModel(application: Application) : AndroidViewModel(application) {

  private val prefsRepo = PreferencesRepository(application)
  private val db = RadarDatabase.getInstance(application)
  private val sdrRepo = SdrRepository(db.radarDao())

  private val probingIdsFlow = MutableStateFlow<Set<String>>(emptySet())
  private val scanProgressFlow = MutableStateFlow(ScanProgress())
  private val isRefreshingSdrFlow = MutableStateFlow(false)
  private val selectedContinentFlow = MutableStateFlow(Continent.ALL)
  private val sortModeFlow = MutableStateFlow(SortMode.LOWEST_PING)
  private val searchQueryFlow = MutableStateFlow("")
  private val isInitialLoadingFlow = MutableStateFlow(true)

  private val _stressTestState = MutableStateFlow(StressTestUiState())
  val stressTestState: StateFlow<StressTestUiState> = _stressTestState.asStateFlow()

  private val _toastEvents = MutableSharedFlow<RadarToast>(extraBufferCapacity = 8)
  val toastEvents: SharedFlow<RadarToast> = _toastEvents.asSharedFlow()

  private var scanJob: Job? = null
  private var stressTestJob: Job? = null
  private var autoRefreshJob: Job? = null

  private val filterFlow = combine(
    selectedContinentFlow,
    sortModeFlow,
    searchQueryFlow,
    probingIdsFlow
  ) { continent, sortMode, query, probingIds ->
    FilterState(continent, sortMode, query, probingIds)
  }

  private val dataFlow = combine(
    prefsRepo.preferencesFlow,
    sdrRepo.observeSdrPops(),
    sdrRepo.observeCachedPings(),
    isInitialLoadingFlow,
    isRefreshingSdrFlow
  ) { prefs, pops, cachedPings, isLoading, isRefreshingSdr ->
    DataBundle(prefs, pops, cachedPings, isLoading, isRefreshingSdr)
  }

  private val telemetryFlow = combine(
    sdrRepo.observeOfficial24hHistoryEntities(),
    sdrRepo.observeRouteSnapshots()
  ) { history24h, snapshots ->
    history24h to snapshots
  }

  private val smartRecOutcomeFlow: Flow<RecommendationOutcome> = combine(
    dataFlow,
    sdrRepo.observeOfficial24hHistoryEntities()
  ) { data, history24h ->
    val popsWithPing = data.pops.map { pop ->
      SdrPopWithPing(
        pop = pop,
        pingResult = data.cachedPings[pop.id],
        isProbing = false
      )
    }
    SmartServerAdvisor.recommendOutcome(
      allPops = popsWithPing,
      history24h = history24h
    )
  }.flowOn(Dispatchers.Default)

  private val baseUiStateFlow: Flow<RadarUiState> = combine(
    dataFlow,
    filterFlow,
    telemetryFlow
  ) { data, filter, (_, snapshots) ->
    val allWithPing = data.pops.map { pop ->
      SdrPopWithPing(
        pop = pop,
        pingResult = data.cachedPings[pop.id],
        isProbing = pop.id in filter.probingIds
      )
    }

    val isPersian = data.prefs.language == AppLanguage.FA ||
      (data.prefs.language == AppLanguage.SYSTEM &&
        java.util.Locale.getDefault().language.equals("fa", ignoreCase = true))

    val sortedAll = sortPops(allWithPing, SortMode.LOWEST_PING, isPersian).toImmutableList()
    val q = filter.query.trim()
    val filtered = if (filter.continent == Continent.ALL && q.isEmpty() && filter.sortMode == SortMode.LOWEST_PING) {
      sortedAll
    } else {
      sortedAll
        .filter { item ->
          val matchesContinent = filter.continent == Continent.ALL ||
            item.pop.continent == filter.continent
          val matchesQuery = q.isEmpty() ||
            item.pop.id.contains(q, ignoreCase = true) ||
            item.pop.name.contains(q, ignoreCase = true) ||
            item.pop.region.contains(q, ignoreCase = true) ||
            item.pop.nameFa.contains(q, ignoreCase = true) ||
            item.pop.regionFa.contains(q, ignoreCase = true)
          matchesContinent && matchesQuery
        }
        .let { list ->
          if (filter.sortMode == SortMode.LOWEST_PING) list else sortPops(list, filter.sortMode, isPersian)
        }
        .toImmutableList()
    }

    val best = sortedAll.firstOrNull { it.pingResult?.hasValidRtt == true }
    val latestScan = allWithPing
      .filter { it.pingResult?.hasValidRtt == true }
      .mapNotNull { it.pingResult?.lastTestedAt }
      .maxOrNull()

    RadarUiState(
      preferences = data.prefs,
      allPops = sortedAll,
      filteredPops = filtered,
      bestPop = best,
      scanProgress = ScanProgress(),
      isRefreshingSdrList = data.isRefreshingSdr,
      selectedContinent = filter.continent,
      sortMode = filter.sortMode,
      searchQuery = filter.query,
      lastScanTimeMillis = latestScan,
      isInitialLoading = data.isLoading,
      smartRecommendation = null,
      measurementCapability = sdrRepo.measurementCapability,
      routeSnapshots = snapshots.toImmutableList()
    )
  }.flowOn(Dispatchers.Default)

  val uiState: StateFlow<RadarUiState> = combine(
    baseUiStateFlow,
    scanProgressFlow,
    smartRecOutcomeFlow
  ) { base, progress, outcome ->
    base.copy(
      scanProgress = progress,
      recommendationOutcome = outcome,
      smartRecommendation = (outcome as? RecommendationOutcome.Available)?.recommendation,
      measurementCapability = sdrRepo.measurementCapability
    )
  }.stateIn(
    scope = viewModelScope,
    started = SharingStarted.WhileSubscribed(5000),
    initialValue = RadarUiState(measurementCapability = sdrRepo.measurementCapability)
  )

  init {
    viewModelScope.launch {
      // Load instantly from Room if cached; fetch from Valve SDR API on first launch
      sdrRepo.syncSdrConfigIfNeeded(forceRemote = false).onFailure { err ->
        runCatching { android.util.Log.e("RadarViewModel", "Initial SDR sync failed", err) }
      }
      isInitialLoadingFlow.value = false
    }
    observeAutoRefresh()
  }

  private fun observeAutoRefresh() {
    autoRefreshJob?.cancel()
    autoRefreshJob = viewModelScope.launch {
      prefsRepo.preferencesFlow.collect { prefs ->
        if (!prefs.autoRefreshEnabled || !prefs.onboardingCompleted) return@collect
        while (true) {
          delay(prefs.autoRefreshIntervalSec.coerceAtLeast(15) * 1000L)
          if (!scanProgressFlow.value.isScanning && uiState.value.allPops.isNotEmpty()) {
            startFullScan(silent = true)
          }
        }
      }
    }
  }

  fun refreshSdrList(showToast: Boolean = true) {
    if (isRefreshingSdrFlow.value) return
    val context = getApplication<Application>()
    if (!NetworkStatusHelper.isNetworkAvailable(context)) {
      if (showToast) {
        _toastEvents.tryEmit(RadarToast.MessageRes(R.string.error_no_internet))
      }
      return
    }

    viewModelScope.launch {
      isRefreshingSdrFlow.value = true
      val result = sdrRepo.syncSdrConfigIfNeeded(forceRemote = true)
      isRefreshingSdrFlow.value = false
      result.onSuccess { count ->
        if (showToast) {
          _toastEvents.tryEmit(RadarToast.MessageRes(R.string.sdr_refreshed_toast, listOf(count)))
        }
      }.onFailure {
        if (showToast) {
          _toastEvents.tryEmit(RadarToast.MessageRes(R.string.error_sdr_fetch_failed))
        }
      }
    }
  }

  fun startFullScan(silent: Boolean = false) {
    if (scanProgressFlow.value.isScanning) return

    val context = getApplication<Application>()
    if (!NetworkStatusHelper.isNetworkAvailable(context)) {
      if (!silent) {
        _toastEvents.tryEmit(RadarToast.MessageRes(R.string.error_no_internet))
      }
      return
    }

    scanJob?.cancel()
    scanJob = viewModelScope.launch {
      if (uiState.value.allPops.isEmpty()) {
        isRefreshingSdrFlow.value = true
        val fetchResult = sdrRepo.syncSdrConfigIfNeeded(forceRemote = true)
        isRefreshingSdrFlow.value = false
        if (fetchResult.isFailure) {
          if (!silent) {
            _toastEvents.tryEmit(RadarToast.MessageRes(R.string.error_sdr_fetch_failed))
          }
          return@launch
        }
      }

      val currentState = uiState.value
      val targets = currentState.allPops.map { it.pop }
      if (targets.isEmpty()) return@launch

      val isPersian = currentState.preferences.language == AppLanguage.FA ||
        (currentState.preferences.language == AppLanguage.SYSTEM &&
          java.util.Locale.getDefault().language.equals("fa", ignoreCase = true))

      scanProgressFlow.value = ScanProgress(
        isScanning = true,
        completedCount = 0,
        totalCount = targets.size,
        currentPopLabel = ""
      )

      var bestResult: Pair<SdrPop, PingResult>? = null
      var providerUnavailable = false
      var refreshIncompleteState: MeasurementState? = null

      try {
        sdrRepo.scanPops(targets).collect { event ->
          when (event) {
            is ScanEvent.ProviderUnavailable -> {
              providerUnavailable = true
              probingIdsFlow.value = emptySet()
              scanProgressFlow.value = ScanProgress(isScanning = false)
            }
            is ScanEvent.RefreshIncomplete -> {
              refreshIncompleteState = event.state
              probingIdsFlow.value = emptySet()
              scanProgressFlow.value = ScanProgress(isScanning = false)
            }
            is ScanEvent.PopStarted -> {
              probingIdsFlow.value = probingIdsFlow.value + event.pop.id
              scanProgressFlow.value = scanProgressFlow.value.copy(
                currentPopLabel = event.pop.localizedDisplayTitle(isPersian)
              )
            }
            is ScanEvent.PopCompleted -> {
              probingIdsFlow.value = probingIdsFlow.value - event.pop.id
              scanProgressFlow.value = scanProgressFlow.value.copy(
                completedCount = event.completedCount,
                totalCount = event.totalCount
              )
              if (event.result.hasValidRtt) {
                val ping = event.result.avgPingMs!!
                val currentBest = bestResult?.second?.avgPingMs ?: Int.MAX_VALUE
                if (ping < currentBest) {
                  bestResult = event.pop to event.result
                }
              }
            }
          }
        }
      } finally {
        probingIdsFlow.value = emptySet()
        scanProgressFlow.value = ScanProgress(isScanning = false)
      }

      if (!silent) {
        when {
          providerUnavailable ->
            _toastEvents.tryEmit(RadarToast.MessageRes(R.string.measurement_unavailable_toast))
          refreshIncompleteState == MeasurementState.INITIALIZING ->
            _toastEvents.tryEmit(RadarToast.MessageRes(R.string.measurement_initializing_toast))
          refreshIncompleteState != null ->
            _toastEvents.tryEmit(RadarToast.MessageRes(R.string.measurement_stale_toast))
          else -> {
            val bestItem = bestResult?.let { (pop, res) -> SdrPopWithPing(pop, res) }
            _toastEvents.tryEmit(RadarToast.ScanDone(bestItem))
          }
        }
      }
    }
  }

  fun retestPop(popId: String) {
    val context = getApplication<Application>()
    if (!NetworkStatusHelper.isNetworkAvailable(context)) {
      _toastEvents.tryEmit(RadarToast.MessageRes(R.string.error_no_internet))
      return
    }
    val target = uiState.value.allPops.firstOrNull { it.pop.id == popId }?.pop ?: return

    viewModelScope.launch {
      probingIdsFlow.value = probingIdsFlow.value + target.id
      try {
        val result = sdrRepo.probeSinglePop(target, refreshIfNeeded = true)
        when (result.measurementState) {
          MeasurementState.UNAVAILABLE ->
            _toastEvents.tryEmit(RadarToast.MessageRes(R.string.measurement_unavailable_toast))
          MeasurementState.INITIALIZING ->
            _toastEvents.tryEmit(RadarToast.MessageRes(R.string.measurement_initializing_toast))
          MeasurementState.STALE ->
            _toastEvents.tryEmit(RadarToast.MessageRes(R.string.measurement_stale_toast))
          MeasurementState.FAILED,
          MeasurementState.UNKNOWN_POP,
          MeasurementState.INVALID_POP ->
            _toastEvents.tryEmit(
              RadarToast.MessageRes(
                R.string.measurement_failed_toast,
                listOf(target.name)
              )
            )
          MeasurementState.SUCCESS -> Unit
        }
      } finally {
        probingIdsFlow.value = probingIdsFlow.value - target.id
      }
    }
  }

  fun observePopHistory(popId: String): Flow<List<PingHistoryPoint>> =
    sdrRepo.observe24hHistory(popId)

  fun startStressTest(popId: String) {
    val context = getApplication<Application>()
    if (!NetworkStatusHelper.isNetworkAvailable(context)) {
      _toastEvents.tryEmit(RadarToast.MessageRes(R.string.error_no_internet))
      return
    }
    val target = uiState.value.allPops.firstOrNull { it.pop.id == popId }?.pop ?: return
    stressTestJob?.cancel()
    stressTestJob = viewModelScope.launch {
      try {
        sdrRepo.runLiveStressTest(target).collect { state ->
          _stressTestState.value = state
        }
      } finally {
        if (_stressTestState.value.isRunning) {
          _stressTestState.value = _stressTestState.value.copy(isRunning = false)
        }
      }
    }
  }

  fun stopStressTest() {
    stressTestJob?.cancel()
    stressTestJob = null
    _stressTestState.value = _stressTestState.value.copy(isRunning = false)
  }

  fun saveRouteSnapshot(tagName: String, preset: RouteTagPreset) {
    val currentPops = uiState.value.allPops
    if (currentPops.none { it.pingResult?.hasValidRtt == true }) {
      _toastEvents.tryEmit(RadarToast.MessageRes(R.string.compare_no_valid_measurements))
      return
    }
    viewModelScope.launch {
      val id = sdrRepo.saveRouteSnapshot(tagName = tagName, preset = preset, pops = currentPops)
      if (id != null) {
        _toastEvents.tryEmit(RadarToast.MessageRes(R.string.compare_snapshot_saved, listOf(tagName)))
      } else {
        _toastEvents.tryEmit(RadarToast.MessageRes(R.string.compare_no_valid_measurements))
      }
    }
  }

  fun deleteRouteSnapshot(id: Long) {
    viewModelScope.launch {
      sdrRepo.deleteRouteSnapshot(id)
    }
  }

  fun setContinentFilter(continent: Continent) {
    selectedContinentFlow.value = continent
  }

  fun setSortMode(sortMode: SortMode) {
    sortModeFlow.value = sortMode
  }

  fun setSearchQuery(query: String) {
    searchQueryFlow.value = query
  }

  fun setLanguage(language: AppLanguage) {
    viewModelScope.launch { prefsRepo.setLanguage(language) }
  }

  fun setThemeMode(mode: AppThemeMode) {
    viewModelScope.launch { prefsRepo.setThemeMode(mode) }
  }

  fun setAutoRefreshEnabled(enabled: Boolean) {
    viewModelScope.launch { prefsRepo.setAutoRefreshEnabled(enabled) }
  }

  fun setAutoRefreshInterval(seconds: Int) {
    viewModelScope.launch { prefsRepo.setAutoRefreshIntervalSec(seconds) }
  }

  fun setUsePersianDigits(enabled: Boolean) {
    viewModelScope.launch { prefsRepo.setUsePersianDigits(enabled) }
  }

  fun completeOnboarding() {
    viewModelScope.launch {
      prefsRepo.setOnboardingCompleted(true)
      startFullScan(silent = true)
    }
  }

  fun setOriginPop(popId: String) {
    viewModelScope.launch { prefsRepo.setOriginPopId(popId) }
  }

  fun setOriginPreset(preset: com.example.core.model.OriginPreset) {
    viewModelScope.launch { prefsRepo.setOriginPreset(preset) }
  }

  fun setCustomOrigin(lat: Double, lon: Double) {
    viewModelScope.launch { prefsRepo.setCustomOrigin(lat, lon) }
  }

  fun clearHistoryAndCache() {
    viewModelScope.launch {
      sdrRepo.clearPingCacheAndHistory()
      _toastEvents.tryEmit(RadarToast.MessageRes(R.string.settings_cache_cleared))
    }
  }

  private fun sortPops(
    list: List<SdrPopWithPing>,
    mode: SortMode,
    isPersian: Boolean
  ): List<SdrPopWithPing> {
    return when (mode) {
      SortMode.LOWEST_PING -> list.sortedWith(
        compareBy<SdrPopWithPing>(
          { it.pingResult?.hasValidRtt != true },
          { if (it.pingResult?.hasValidRtt == true) it.pingResult.avgPingMs ?: Int.MAX_VALUE else Int.MAX_VALUE },
          { it.pop.localizedDisplayTitle(isPersian) }
        )
      )
      SortMode.ALPHABETICAL -> list.sortedBy { it.pop.localizedDisplayTitle(isPersian).lowercase() }
      SortMode.CONTINENT -> list.sortedWith(
        compareBy<SdrPopWithPing>(
          { it.pop.continent.ordinal },
          { it.pingResult?.hasValidRtt != true },
          { if (it.pingResult?.hasValidRtt == true) it.pingResult.avgPingMs ?: Int.MAX_VALUE else Int.MAX_VALUE },
          { it.pop.localizedDisplayTitle(isPersian) }
        )
      )
    }
  }

  private data class FilterState(
    val continent: Continent,
    val sortMode: SortMode,
    val query: String,
    val probingIds: Set<String>
  )

  private data class DataBundle(
    val prefs: UserPreferences,
    val pops: List<SdrPop>,
    val cachedPings: Map<String, PingResult>,
    val isLoading: Boolean,
    val isRefreshingSdr: Boolean
  )
}
