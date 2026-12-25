package com.example.core.network.icmp

import android.net.Network
import com.example.core.model.SdrPop
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.net.Inet4Address
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

sealed interface IcmpDiagnosticEvent {
  data class Started(
    val scanId: String,
    val networkSnapshot: IcmpNetworkSnapshot,
    val phases: List<IcmpDiagnosticPhaseResult>
  ) : IcmpDiagnosticEvent

  data class PhaseUpdated(
    val phaseIndex: Int,
    val phaseResult: IcmpDiagnosticPhaseResult
  ) : IcmpDiagnosticEvent

  data class Completed(
    val report: IcmpDiagnosticReport
  ) : IcmpDiagnosticEvent
}

/**
 * Isolated Stage 0 ICMP diagnostic runner.
 *
 * Probes three targets sequentially over the unprivileged datagram ping socket:
 * 1. Loopback (`127.0.0.1`) — bypasses [Ipv4TargetPolicy.isEligibleRelayTarget] directly.
 * 2. External IPv4 control target (default `1.1.1.1`) — validated via production global policy.
 * 3. First deterministic eligible IPv4 Valve Relay from existing cached [SdrPop] metadata.
 *
 * Completely independent from `PingEngine`, `SdrRepository.scanPops()`, Room, and `SmartServerAdvisor`.
 */
class IcmpDiagnosticRunner(
  private val networkMonitor: IcmpNetworkMonitor,
  private val probeTarget: suspend (
    target: Inet4Address,
    network: Network?,
    timeoutMs: Long,
    sequence: Int,
    isNetworkChanged: () -> Boolean
  ) -> IcmpAttemptResult,
  private val deviceMetadata: IcmpDeviceMetadata = IcmpDeviceMetadata.current(),
  private val scanIdGenerator: () -> String = { UUID.randomUUID().toString().take(8) },
  private val nowEpochMs: () -> Long = System::currentTimeMillis,
  private val externalControlIp: String = DEFAULT_EXTERNAL_CONTROL_IP,
  private val attemptsPerPhase: Int = DEFAULT_ATTEMPTS_PER_PHASE,
  private val attemptTimeoutMs: Long = AndroidIcmpEchoClient.DEFAULT_TIMEOUT_MS,
  private val attemptSpacingMs: Long = DEFAULT_ATTEMPT_SPACING_MS
) {

  constructor(
    networkMonitor: IcmpNetworkMonitor,
    client: AndroidIcmpEchoClient,
    deviceMetadata: IcmpDeviceMetadata = IcmpDeviceMetadata.current(),
    scanIdGenerator: () -> String = { UUID.randomUUID().toString().take(8) },
    nowEpochMs: () -> Long = System::currentTimeMillis,
    externalControlIp: String = DEFAULT_EXTERNAL_CONTROL_IP,
    attemptsPerPhase: Int = DEFAULT_ATTEMPTS_PER_PHASE,
    attemptTimeoutMs: Long = AndroidIcmpEchoClient.DEFAULT_TIMEOUT_MS,
    attemptSpacingMs: Long = DEFAULT_ATTEMPT_SPACING_MS
  ) : this(
    networkMonitor = networkMonitor,
    probeTarget = { target, network, timeoutMs, sequence, isNetworkChanged ->
      client.probe(
        target = target,
        network = network,
        timeoutMs = timeoutMs,
        sequence = sequence,
        isNetworkChanged = isNetworkChanged
      )
    },
    deviceMetadata = deviceMetadata,
    scanIdGenerator = scanIdGenerator,
    nowEpochMs = nowEpochMs,
    externalControlIp = externalControlIp,
    attemptsPerPhase = attemptsPerPhase,
    attemptTimeoutMs = attemptTimeoutMs,
    attemptSpacingMs = attemptSpacingMs
  )

  fun run(pops: List<SdrPop>): Flow<IcmpDiagnosticEvent> = flow {
    val scanId = scanIdGenerator()
    val snapshot = networkMonitor.captureDefaultNetwork()
    val networkChanged = AtomicBoolean(false)
    val subscription = networkMonitor.observeDefaultNetworkChanges(snapshot) {
      networkChanged.set(true)
    }

    try {
      val relaySelection = selectDeterministicEligibleRelay(pops)
      val initialPhases = mutableListOf(
        IcmpDiagnosticPhaseResult(
          phase = IcmpDiagnosticPhase.LOOPBACK,
          targetIp = LOOPBACK_IP,
          status = IcmpPhaseStatus.PENDING,
          note = "Direct low-level loopback proof (bypasses production Relay validator)"
        ),
        IcmpDiagnosticPhaseResult(
          phase = IcmpDiagnosticPhase.EXTERNAL_CONTROL,
          targetIp = externalControlIp,
          status = IcmpPhaseStatus.PENDING,
          note = "External IPv4 control baseline"
        ),
        IcmpDiagnosticPhaseResult(
          phase = IcmpDiagnosticPhase.VALVE_RELAY,
          targetIp = relaySelection?.canonicalIp,
          status = IcmpPhaseStatus.PENDING,
          popId = relaySelection?.popId,
          relayPort = relaySelection?.port,
          note = if (relaySelection != null) {
            "Cached Valve SDR metadata (${relaySelection.popId}:${relaySelection.port})"
          } else {
            "No eligible globally-reachable IPv4 Relay found in cached metadata"
          }
        )
      )

      emit(
        IcmpDiagnosticEvent.Started(
          scanId = scanId,
          networkSnapshot = snapshot,
          phases = initialPhases.toList()
        )
      )

      var socketUnavailableError: IcmpAttemptResult? = null
      val results = initialPhases.toMutableList()

      for (index in results.indices) {
        currentCoroutineContext().ensureActive()
        val template = results[index]

        if (networkChanged.get()) {
          val changed = template.copy(
            status = IcmpPhaseStatus.NETWORK_CHANGED,
            note = "Default network lost or replaced during diagnostic run"
          )
          results[index] = changed
          emit(IcmpDiagnosticEvent.PhaseUpdated(index, changed))
          continue
        }

        if (socketUnavailableError != null) {
          val unavailable = template.copy(
            status = IcmpPhaseStatus.SOCKET_UNAVAILABLE,
            attempts = listOf(
              socketUnavailableError.copy(
                errorMessage = "Skipped after previous socket denial: ${socketUnavailableError.errorMessage ?: socketUnavailableError.errnoName.orEmpty()}"
              )
            ),
            summary = IcmpTargetSummary.fromAttempts(emptyList())
          )
          results[index] = unavailable
          emit(IcmpDiagnosticEvent.PhaseUpdated(index, unavailable))
          continue
        }

        val targetAddress: Inet4Address? = when (template.phase) {
          IcmpDiagnosticPhase.LOOPBACK -> {
            // Deliberately bypass Ipv4TargetPolicy.isEligibleRelayTarget for Stage 0 loopback proof.
            Ipv4TargetPolicy.parseNumericIpv4(LOOPBACK_IP)
          }
          IcmpDiagnosticPhase.EXTERNAL_CONTROL -> {
            if (!snapshot.hasActiveNetwork || !snapshot.hasInternetCapability) {
              val skipped = template.copy(
                status = IcmpPhaseStatus.SKIPPED_NO_INTERNET,
                note = "Skipped: no active network with NET_CAPABILITY_INTERNET"
              )
              results[index] = skipped
              emit(IcmpDiagnosticEvent.PhaseUpdated(index, skipped))
              continue
            }
            val parsed = Ipv4TargetPolicy.parseNumericIpv4(externalControlIp)
            if (parsed == null || !Ipv4TargetPolicy.isEligibleRelayTarget(parsed)) {
              val invalid = template.copy(
                status = IcmpPhaseStatus.INVALID_TARGET,
                note = "External control target failed strict globally-reachable IPv4 validation"
              )
              results[index] = invalid
              emit(IcmpDiagnosticEvent.PhaseUpdated(index, invalid))
              continue
            }
            parsed
          }
          IcmpDiagnosticPhase.VALVE_RELAY -> {
            if (!snapshot.hasActiveNetwork || !snapshot.hasInternetCapability) {
              val skipped = template.copy(
                status = IcmpPhaseStatus.SKIPPED_NO_INTERNET,
                note = "Skipped: no active network with NET_CAPABILITY_INTERNET"
              )
              results[index] = skipped
              emit(IcmpDiagnosticEvent.PhaseUpdated(index, skipped))
              continue
            }
            if (relaySelection == null) {
              val missing = template.copy(
                status = IcmpPhaseStatus.NO_ELIGIBLE_TARGET,
                note = "No eligible globally-reachable IPv4 Relay found in cached metadata"
              )
              results[index] = missing
              emit(IcmpDiagnosticEvent.PhaseUpdated(index, missing))
              continue
            }
            relaySelection.address
          }
        }

        if (targetAddress == null) {
          val invalid = template.copy(status = IcmpPhaseStatus.INVALID_TARGET)
          results[index] = invalid
          emit(IcmpDiagnosticEvent.PhaseUpdated(index, invalid))
          continue
        }

        val running = template.copy(status = IcmpPhaseStatus.RUNNING)
        results[index] = running
        emit(IcmpDiagnosticEvent.PhaseUpdated(index, running))

        val attempts = mutableListOf<IcmpAttemptResult>()
        val targetNetwork = if (template.phase == IcmpDiagnosticPhase.LOOPBACK && !snapshot.hasActiveNetwork) {
          null
        } else {
          snapshot.network
        }

        for (seq in 1..attemptsPerPhase) {
          currentCoroutineContext().ensureActive()
          if (networkChanged.get()) break

          val attempt = probeTarget(
            targetAddress,
            targetNetwork,
            attemptTimeoutMs,
            seq,
            { networkChanged.get() }
          )
          attempts += attempt

          val interim = template.copy(
            status = IcmpPhaseStatus.RUNNING,
            attempts = attempts.toList(),
            summary = IcmpTargetSummary.fromAttempts(attempts)
          )
          results[index] = interim
          emit(IcmpDiagnosticEvent.PhaseUpdated(index, interim))

          if (attempt.status == IcmpAttemptStatus.SOCKET_UNAVAILABLE) {
            socketUnavailableError = attempt
            break
          }
          if (attempt.status == IcmpAttemptStatus.NETWORK_CHANGED) {
            networkChanged.set(true)
            break
          }
          if (attempt.status == IcmpAttemptStatus.CANCELLED) {
            throw CancellationException("ICMP diagnostic attempt cancelled")
          }

          if (seq < attemptsPerPhase && attemptSpacingMs > 0L && !networkChanged.get()) {
            delay(attemptSpacingMs)
          }
        }

        val finalStatus = computePhaseStatus(
          attempts = attempts,
          expectedAttempts = attemptsPerPhase,
          networkChanged = networkChanged.get()
        )
        val completedPhase = template.copy(
          status = finalStatus,
          attempts = attempts.toList(),
          summary = IcmpTargetSummary.fromAttempts(attempts),
          note = when {
            finalStatus == IcmpPhaseStatus.NO_ECHO_REPLY ->
              "No ICMP reply (does not prove target is offline)"
            finalStatus == IcmpPhaseStatus.NETWORK_CHANGED ->
              "Aborted because the default network changed mid-run"
            else -> template.note
          }
        )
        results[index] = completedPhase
        emit(IcmpDiagnosticEvent.PhaseUpdated(index, completedPhase))
      }

      emit(
        IcmpDiagnosticEvent.Completed(
          report = IcmpDiagnosticReport(
            scanId = scanId,
            generatedAtEpochMs = nowEpochMs(),
            deviceMetadata = deviceMetadata,
            networkSnapshot = snapshot,
            networkChangedDuringRun = networkChanged.get(),
            pollSliceMs = AndroidIcmpEchoClient.MAX_POLL_SLICE_MS,
            attemptTimeoutMs = attemptTimeoutMs,
            attemptSpacingMs = attemptSpacingMs,
            attemptsPerPhase = attemptsPerPhase,
            phases = results.toList()
          )
        )
      )
    } finally {
      runCatching { subscription.close() }
    }
  }

  private fun computePhaseStatus(
    attempts: List<IcmpAttemptResult>,
    expectedAttempts: Int,
    networkChanged: Boolean
  ): IcmpPhaseStatus = when {
    networkChanged || attempts.any { it.status == IcmpAttemptStatus.NETWORK_CHANGED } ->
      IcmpPhaseStatus.NETWORK_CHANGED
    attempts.any { it.status == IcmpAttemptStatus.SOCKET_UNAVAILABLE } ->
      IcmpPhaseStatus.SOCKET_UNAVAILABLE
    attempts.any { it.isSuccess } ->
      IcmpPhaseStatus.RESPONDED
    attempts.size == expectedAttempts && attempts.all { it.status == IcmpAttemptStatus.TIMEOUT } ->
      IcmpPhaseStatus.NO_ECHO_REPLY
    attempts.any { it.status == IcmpAttemptStatus.SOCKET_ERROR } ->
      IcmpPhaseStatus.SOCKET_ERROR
    attempts.any { it.status == IcmpAttemptStatus.CANCELLED } ->
      IcmpPhaseStatus.CANCELLED
    else ->
      IcmpPhaseStatus.NO_ECHO_REPLY
  }

  private data class SelectedRelay(
    val popId: String,
    val canonicalIp: String,
    val port: Int,
    val address: Inet4Address
  )

  private fun selectDeterministicEligibleRelay(pops: List<SdrPop>): SelectedRelay? {
    val sortedPops = pops.sortedBy { it.id.lowercase() }
    for (pop in sortedPops) {
      val candidate = pop.relays
        .mapNotNull { relay ->
          val parsed = Ipv4TargetPolicy.parseNumericIpv4(relay.ip.trim()) ?: return@mapNotNull null
          if (!Ipv4TargetPolicy.isEligibleRelayTarget(parsed)) return@mapNotNull null
          val canonical = parsed.hostAddress ?: return@mapNotNull null
          SelectedRelay(popId = pop.id, canonicalIp = canonical, port = relay.port, address = parsed)
        }
        .sortedWith(compareBy<SelectedRelay>({ it.canonicalIp }, { it.port }))
        .firstOrNull()
      if (candidate != null) return candidate
    }
    return null
  }

  companion object {
    const val LOOPBACK_IP = "127.0.0.1"
    const val DEFAULT_EXTERNAL_CONTROL_IP = "1.1.1.1"
    const val DEFAULT_ATTEMPTS_PER_PHASE = 10
    const val DEFAULT_ATTEMPT_SPACING_MS = 200L
  }
}
