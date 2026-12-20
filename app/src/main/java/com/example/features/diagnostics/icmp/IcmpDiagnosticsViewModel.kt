package com.example.features.diagnostics.icmp

import android.content.Context
import android.net.ConnectivityManager
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.core.model.SdrPop
import com.example.core.network.icmp.AndroidIcmpEchoClient
import com.example.core.network.icmp.AndroidIcmpNetworkMonitor
import com.example.core.network.icmp.IcmpDiagnosticEvent
import com.example.core.network.icmp.IcmpDiagnosticPhaseResult
import com.example.core.network.icmp.IcmpDiagnosticReport
import com.example.core.network.icmp.IcmpDiagnosticRunner
import com.example.core.network.icmp.IcmpNetworkSnapshot
import com.example.core.network.icmp.IcmpPhaseStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class IcmpDiagnosticRunState {
  IDLE,
  RUNNING,
  COMPLETED,
  FAILED,
  CANCELLED
}

@Immutable
data class IcmpDiagnosticsUiState(
  val runState: IcmpDiagnosticRunState = IcmpDiagnosticRunState.IDLE,
  val scanId: String? = null,
  val networkSnapshot: IcmpNetworkSnapshot? = null,
  val networkChangedDuringRun: Boolean = false,
  val phases: List<IcmpDiagnosticPhaseResult> = emptyList(),
  val report: IcmpDiagnosticReport? = null,
  val errorMessage: String? = null
) {
  val isRunning: Boolean
    get() = runState == IcmpDiagnosticRunState.RUNNING
}

/**
 * Dedicated ViewModel for the isolated Stage 0 ICMP diagnostic screen.
 * Completely independent from `RadarViewModel`, `PingEngine`, Room, and `SmartServerAdvisor`.
 */
class IcmpDiagnosticsViewModel(
  private val runner: IcmpDiagnosticRunner
) : ViewModel() {

  private val _uiState = MutableStateFlow(IcmpDiagnosticsUiState())
  val uiState: StateFlow<IcmpDiagnosticsUiState> = _uiState.asStateFlow()

  private var runJob: Job? = null

  fun startDiagnostic(pops: List<SdrPop>) {
    if (runJob != null) return

    _uiState.value = IcmpDiagnosticsUiState(runState = IcmpDiagnosticRunState.RUNNING)
    val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
      try {
        runner.run(pops).collect { event ->
          when (event) {
            is IcmpDiagnosticEvent.Started -> {
              _uiState.update {
                it.copy(
                  runState = IcmpDiagnosticRunState.RUNNING,
                  scanId = event.scanId,
                  networkSnapshot = event.networkSnapshot,
                  phases = event.phases,
                  report = null,
                  errorMessage = null
                )
              }
            }
            is IcmpDiagnosticEvent.PhaseUpdated -> {
              _uiState.update { current ->
                val updated = current.phases.toMutableList()
                if (event.phaseIndex in updated.indices) {
                  updated[event.phaseIndex] = event.phaseResult
                }
                current.copy(phases = updated)
              }
            }
            is IcmpDiagnosticEvent.Completed -> {
              val allSocketFailures = event.report.phases.isNotEmpty() &&
                event.report.phases.all {
                  it.status == IcmpPhaseStatus.SOCKET_UNAVAILABLE ||
                    it.status == IcmpPhaseStatus.SOCKET_ERROR
                }
              _uiState.update {
                it.copy(
                  runState = if (allSocketFailures) IcmpDiagnosticRunState.FAILED else IcmpDiagnosticRunState.COMPLETED,
                  scanId = event.report.scanId,
                  networkSnapshot = event.report.networkSnapshot,
                  networkChangedDuringRun = event.report.networkChangedDuringRun,
                  phases = event.report.phases,
                  report = event.report
                )
              }
            }
          }
        }
      } catch (_: CancellationException) {
        _uiState.update { current ->
          val cancelledPhases = current.phases.map { phase ->
            if (phase.status == IcmpPhaseStatus.RUNNING || phase.status == IcmpPhaseStatus.PENDING) {
              phase.copy(status = IcmpPhaseStatus.CANCELLED)
            } else {
              phase
            }
          }
          current.copy(
            runState = IcmpDiagnosticRunState.CANCELLED,
            phases = cancelledPhases
          )
        }
      } catch (e: Exception) {
        _uiState.update {
          it.copy(
            runState = IcmpDiagnosticRunState.FAILED,
            errorMessage = e.message ?: e::class.simpleName
          )
        }
      } finally {
        if (runJob === coroutineContext[Job]) {
          runJob = null
        }
      }
    }
    runJob = job
    job.start()
  }

  fun stopDiagnostic() {
    val active = runJob ?: return
    active.cancel(CancellationException("Stopped by user"))
    _uiState.update { current ->
      if (current.runState != IcmpDiagnosticRunState.RUNNING) return@update current
      val cancelledPhases = current.phases.map { phase ->
        if (phase.status == IcmpPhaseStatus.RUNNING || phase.status == IcmpPhaseStatus.PENDING) {
          phase.copy(status = IcmpPhaseStatus.CANCELLED)
        } else {
          phase
        }
      }
      current.copy(
        runState = IcmpDiagnosticRunState.CANCELLED,
        phases = cancelledPhases
      )
    }
  }

  override fun onCleared() {
    runJob?.cancel(CancellationException("ViewModel cleared"))
    super.onCleared()
  }

  companion object {
    fun factory(context: Context): ViewModelProvider.Factory {
      val appContext = context.applicationContext
      return object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
          val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
          val monitor = AndroidIcmpNetworkMonitor(cm)
          val client = AndroidIcmpEchoClient()
          val runner = IcmpDiagnosticRunner(networkMonitor = monitor, client = client)
          return IcmpDiagnosticsViewModel(runner = runner) as T
        }
      }
    }
  }
}
