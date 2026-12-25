package com.example.core.network.icmp

import android.net.Network
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import java.net.Inet4Address
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Thrown immediately when a caller attempts to start a Quick POP or Full Relay scan while another
 * scan already owns the shared [RelayIcmpScanEngine].
 */
class RelayIcmpScanBusyException(
  message: String = "Another ICMP Relay scan is already active"
) : IllegalStateException(message)

/**
 * Shared single-flight Stage 1 ICMP Relay scan scheduler.
 *
 * Guarantees:
 * - Only one scan (Quick POP or Full Relay) executes at a time across callers sharing an instance.
 * - Captures the active Android default [Network] once per scan and binds every probe to it.
 * - Enforces one scan-wide monotonic deadline, bounded target concurrency, and sequential attempts per IP.
 * - Keeps `NETWORK_CHANGED`, `CANCELLED`, `DEADLINE_EXCEEDED`, `SKIPPED_DEADLINE`, `NO_ECHO_REPLY`,
 *   `SOCKET_UNAVAILABLE`, `SOCKET_ERROR`, and `NETWORK_UNAVAILABLE` distinct.
 * - Controlled [stopActiveScan] keeps the collector alive and emits `Completed`; external collector/job
 *   cancellation propagates [CancellationException] after child cleanup completes.
 * - Closes the network subscription exactly once and releases the single-flight lock only after all
 *   child probes finish cleanup.
 */
class RelayIcmpScanEngine private constructor(
  private val networkMonitor: IcmpNetworkMonitor,
  private val probeTargetWithStop: suspend (
    target: Inet4Address,
    network: Network?,
    timeoutMs: Long,
    sequence: Int,
    isNetworkChanged: () -> Boolean,
    isStopped: () -> Boolean
  ) -> IcmpAttemptResult,
  private val cooperativeStop: Boolean,
  private val nanoTime: () -> Long,
  private val nowEpochMs: () -> Long,
  private val scanIdGenerator: () -> String
) {

  constructor(
    networkMonitor: IcmpNetworkMonitor,
    probeTarget: suspend (
      target: Inet4Address,
      network: Network?,
      timeoutMs: Long,
      sequence: Int,
      isNetworkChanged: () -> Boolean
    ) -> IcmpAttemptResult,
    nanoTime: () -> Long = System::nanoTime,
    nowEpochMs: () -> Long = System::currentTimeMillis,
    scanIdGenerator: () -> String = { UUID.randomUUID().toString().take(8) }
  ) : this(
    networkMonitor = networkMonitor,
    probeTargetWithStop = { target, network, timeoutMs, sequence, isNetworkChanged, _ ->
      probeTarget(target, network, timeoutMs, sequence, isNetworkChanged)
    },
    cooperativeStop = false,
    nanoTime = nanoTime,
    nowEpochMs = nowEpochMs,
    scanIdGenerator = scanIdGenerator
  )

  constructor(
    networkMonitor: IcmpNetworkMonitor,
    client: AndroidIcmpEchoClient,
    nanoTime: () -> Long = System::nanoTime,
    nowEpochMs: () -> Long = System::currentTimeMillis,
    scanIdGenerator: () -> String = { UUID.randomUUID().toString().take(8) }
  ) : this(
    networkMonitor = networkMonitor,
    probeTargetWithStop = { target, network, timeoutMs, sequence, isNetworkChanged, isStopped ->
      client.probe(
        target = target,
        network = network,
        timeoutMs = timeoutMs,
        sequence = sequence,
        isNetworkChanged = isNetworkChanged,
        isCancelled = isStopped
      )
    },
    cooperativeStop = true,
    nanoTime = nanoTime,
    nowEpochMs = nowEpochMs,
    scanIdGenerator = scanIdGenerator
  )

  private val scanMutex = Mutex()
  private val sequenceCounter = AtomicInteger(0)

  @Volatile
  private var activeRunControl: ActiveRunControl? = null

  /**
   * Requests a controlled user stop of the currently active scan without cancelling its collector.
   * Returns `true` if an active scan was signalled to stop, `false` otherwise.
   */
  fun stopActiveScan(): Boolean {
    val control = activeRunControl ?: return false
    return control.triggerStop("Scan stopped by user", control.stoppedByUser)
  }

  fun nextScanId(): String = scanIdGenerator()

  fun scan(request: RelayIcmpScanRequest): Flow<RelayIcmpScanEvent> = flow {
    if (!scanMutex.tryLock()) {
      throw RelayIcmpScanBusyException()
    }

    val startedAtEpochMs = nowEpochMs()
    val startNs = nanoTime()
    val deadlineNs = startNs + request.config.scanDeadlineMs * NANOS_PER_MS
    val control = ActiveRunControl(cooperativeStop = cooperativeStop)
    activeRunControl = control
    var subscription: AutoCloseable? = null

    try {
      val snapshot = networkMonitor.captureDefaultNetwork()
      val targets = request.targets
      val totalCount = targets.size

      if (!snapshot.hasActiveNetwork || !snapshot.hasInternetCapability) {
        emit(
          RelayIcmpScanEvent.Started(
            scanId = request.scanId,
            mode = request.mode,
            startedAtEpochMs = startedAtEpochMs,
            networkSnapshot = snapshot,
            totalTargetCount = totalCount
          )
        )
        val unavailableResults = targets.mapIndexed { index, target ->
          val ts = nowEpochMs()
          val res = RelayIcmpTargetResult.fromAttempts(
            relayIp = target.relayIp,
            associations = target.associations,
            status = RelayIcmpTargetStatus.NETWORK_UNAVAILABLE,
            attempts = emptyList(),
            startedAtEpochMs = ts,
            completedAtEpochMs = ts,
            isCycleComplete = false
          )
          emit(
            RelayIcmpScanEvent.TargetUpdated(
              scanId = request.scanId,
              mode = request.mode,
              targetResult = res,
              completedTargetCount = index + 1,
              totalTargetCount = totalCount
            )
          )
          res
        }
        emit(
          RelayIcmpScanEvent.Completed(
            report = RelayIcmpScanReport(
              scanId = request.scanId,
              mode = request.mode,
              startedAtEpochMs = startedAtEpochMs,
              completedAtEpochMs = nowEpochMs(),
              networkSnapshot = snapshot,
              targetResults = unavailableResults,
              rejectedEntries = request.rejectedEntries,
              metadataDistinctIpCountByPop = request.metadataDistinctIpCountByPop,
              totalDistinctMetadataIpCount = request.totalDistinctMetadataIpCount,
              deadlineExceeded = false,
              networkChangedDuringRun = false,
              stoppedByUser = false
            )
          )
        )
        return@flow
      }

      val registeredSubscription = networkMonitor.observeDefaultNetworkChanges(snapshot) {
        control.triggerStop("Default network changed", control.networkChanged)
      }
      subscription = registeredSubscription

      emit(
        RelayIcmpScanEvent.Started(
          scanId = request.scanId,
          mode = request.mode,
          startedAtEpochMs = startedAtEpochMs,
          networkSnapshot = snapshot,
          totalTargetCount = totalCount
        )
      )

      val resultsByIndex = arrayOfNulls<RelayIcmpTargetResult>(totalCount)
      val startedIndices = ConcurrentHashMap.newKeySet<Int>()
      val parentContext = currentCoroutineContext()
      var emittedCount = 0

      if (totalCount > 0) {
        val nextIndex = AtomicInteger(0)
        val resultChannel = Channel<Pair<Int, RelayIcmpTargetResult>>(capacity = Channel.UNLIMITED)
        val workerCount = minOf(request.config.maxConcurrentTargets, totalCount)

        coroutineScope {
          val watchdogJob = launch {
            while (true) {
              if (control.isInterrupted()) break
              val remainingNs = deadlineNs - nanoTime()
              if (remainingNs <= 0L) {
                control.triggerStop("Scan deadline exceeded", control.deadlineExceeded)
                break
              }
              val remainingMs = ((remainingNs + NANOS_PER_MS - 1L) / NANOS_PER_MS).coerceAtLeast(1L)
              delay(remainingMs)
            }
          }

          val coordinatorJob = launch {
            val workerJobs = (0 until workerCount).map {
              launch {
                val thisJob = currentCoroutineContext()[Job]
                if (thisJob != null) control.register(thisJob)
                try {
                  while (true) {
                    if (!parentContext.isActive || control.isInterrupted()) break
                    val remainingBeforeTarget = deadlineNs - nanoTime()
                    if (remainingBeforeTarget <= 0L) {
                      control.triggerStop("Scan deadline exceeded", control.deadlineExceeded)
                      break
                    }
                    val idx = nextIndex.getAndIncrement()
                    if (idx >= totalCount) break

                    startedIndices += idx
                    val target = targets[idx]
                    val targetResult = executeTarget(
                      target = target,
                      network = snapshot.network,
                      config = request.config,
                      deadlineNs = deadlineNs,
                      control = control,
                      parentContextIsActive = { parentContext.isActive }
                    )
                    resultChannel.trySend(idx to targetResult)
                  }
                } finally {
                  if (thisJob != null) control.unregister(thisJob)
                }
              }
            }
            workerJobs.joinAll()
            watchdogJob.cancel()
            resultChannel.close()
          }

          for ((idx, result) in resultChannel) {
            resultsByIndex[idx] = result
            emittedCount++
            emit(
              RelayIcmpScanEvent.TargetUpdated(
                scanId = request.scanId,
                mode = request.mode,
                targetResult = result,
                completedTargetCount = emittedCount,
                totalTargetCount = totalCount
              )
            )
          }

          coordinatorJob.join()
        }

        parentContext.ensureActive()

        for (idx in 0 until totalCount) {
          if (resultsByIndex[idx] != null) continue
          val target = targets[idx]
          val wasStarted = idx in startedIndices
          val status = when {
            control.networkChanged.get() -> RelayIcmpTargetStatus.NETWORK_CHANGED
            control.stoppedByUser.get() -> RelayIcmpTargetStatus.CANCELLED
            control.deadlineExceeded.get() ->
              if (wasStarted) RelayIcmpTargetStatus.DEADLINE_EXCEEDED else RelayIcmpTargetStatus.SKIPPED_DEADLINE
            else -> RelayIcmpTargetStatus.SKIPPED_DEADLINE
          }
          val unrunResult = RelayIcmpTargetResult.fromAttempts(
            relayIp = target.relayIp,
            associations = target.associations,
            status = status,
            attempts = emptyList(),
            startedAtEpochMs = null,
            completedAtEpochMs = nowEpochMs(),
            isCycleComplete = false
          )
          resultsByIndex[idx] = unrunResult
          emittedCount++
          emit(
            RelayIcmpScanEvent.TargetUpdated(
              scanId = request.scanId,
              mode = request.mode,
              targetResult = unrunResult,
              completedTargetCount = emittedCount,
              totalTargetCount = totalCount
            )
          )
        }
      }

      val finalResults = resultsByIndex.mapIndexed { idx, res ->
        res ?: RelayIcmpTargetResult.fromAttempts(
          relayIp = targets[idx].relayIp,
          associations = targets[idx].associations,
          status = RelayIcmpTargetStatus.SKIPPED_DEADLINE,
          attempts = emptyList(),
          startedAtEpochMs = null,
          completedAtEpochMs = nowEpochMs(),
          isCycleComplete = false
        )
      }

      emit(
        RelayIcmpScanEvent.Completed(
          report = RelayIcmpScanReport(
            scanId = request.scanId,
            mode = request.mode,
            startedAtEpochMs = startedAtEpochMs,
            completedAtEpochMs = nowEpochMs(),
            networkSnapshot = snapshot,
            targetResults = finalResults,
            rejectedEntries = request.rejectedEntries,
            metadataDistinctIpCountByPop = request.metadataDistinctIpCountByPop,
            totalDistinctMetadataIpCount = request.totalDistinctMetadataIpCount,
            deadlineExceeded = control.deadlineExceeded.get(),
            networkChangedDuringRun = control.networkChanged.get(),
            stoppedByUser = control.stoppedByUser.get()
          )
        )
      )
    } finally {
      activeRunControl = null
      subscription?.let { sub ->
        runCatching { sub.close() }
      }
      scanMutex.unlock()
    }
  }

  private suspend fun executeTarget(
    target: RelayProbeTarget,
    network: Network?,
    config: RelayIcmpScanConfig,
    deadlineNs: Long,
    control: ActiveRunControl,
    parentContextIsActive: () -> Boolean
  ): RelayIcmpTargetResult {
    val targetStartedAt = nowEpochMs()
    val attempts = ArrayList<IcmpAttemptResult>(config.attemptsPerTarget)
    var abortedEarly = false
    var socketUnavailable = false

    for (attemptIndex in 0 until config.attemptsPerTarget) {
      if (!parentContextIsActive()) {
        throw CancellationException("Scan collector cancelled")
      }
      if (control.isInterrupted()) {
        abortedEarly = true
        break
      }

      val remainingNs = deadlineNs - nanoTime()
      if (remainingNs <= 0L) {
        control.triggerStop("Scan deadline exceeded", control.deadlineExceeded)
        abortedEarly = true
        break
      }

      val remainingMs = ((remainingNs + NANOS_PER_MS - 1L) / NANOS_PER_MS).coerceAtLeast(1L)
      val boundedTimeoutMs = minOf(config.attemptTimeoutMs, remainingMs)
      val seq = nextSequence()

      val attempt = try {
        probeTargetWithStop(
          target.address,
          network,
          boundedTimeoutMs,
          seq,
          { control.networkChanged.get() },
          { control.stoppedByUser.get() || control.deadlineExceeded.get() }
        )
      } catch (e: CancellationException) {
        if (!parentContextIsActive()) throw e
        if (!control.isInterrupted() && deadlineNs - nanoTime() <= 0L) {
          control.triggerStop("Scan deadline exceeded", control.deadlineExceeded)
        }
        abortedEarly = true
        break
      }

      if (attempt.status == IcmpAttemptStatus.CANCELLED && !parentContextIsActive()) {
        throw CancellationException("Scan collector cancelled")
      }

      // Always retain the actual returned attempt outcome before handling interruption flags.
      attempts += attempt

      if (attempt.status == IcmpAttemptStatus.NETWORK_CHANGED) {
        control.triggerStop("Default network changed", control.networkChanged)
        abortedEarly = true
        break
      }

      if (attempt.status == IcmpAttemptStatus.CANCELLED) {
        if (!control.isInterrupted() && deadlineNs - nanoTime() <= 0L) {
          control.triggerStop("Scan deadline exceeded", control.deadlineExceeded)
        }
        abortedEarly = true
        break
      }

      if (attempt.status == IcmpAttemptStatus.SOCKET_UNAVAILABLE) {
        socketUnavailable = true
        abortedEarly = true
        break
      }

      if (attemptIndex < config.attemptsPerTarget - 1 && config.attemptSpacingMs > 0L) {
        if (!parentContextIsActive()) {
          throw CancellationException("Scan collector cancelled")
        }
        if (control.isInterrupted()) {
          abortedEarly = true
          break
        }
        val remainingBeforeSpace = deadlineNs - nanoTime()
        if (remainingBeforeSpace <= 0L) {
          control.triggerStop("Scan deadline exceeded", control.deadlineExceeded)
          abortedEarly = true
          break
        }
        val spaceMs = minOf(
          config.attemptSpacingMs,
          ((remainingBeforeSpace + NANOS_PER_MS - 1L) / NANOS_PER_MS).coerceAtLeast(1L)
        )
        try {
          coroutineScope {
            val sleepJob = launch { delay(spaceMs) }
            control.registerSpacing(sleepJob)
            try {
              sleepJob.join()
            } finally {
              control.unregisterSpacing(sleepJob)
            }
          }
        } catch (e: CancellationException) {
          if (!parentContextIsActive()) throw e
          abortedEarly = true
          break
        }
      }
    }

    val cycleComplete = !abortedEarly && attempts.size == config.attemptsPerTarget
    val status = when {
      control.networkChanged.get() && !cycleComplete -> RelayIcmpTargetStatus.NETWORK_CHANGED
      control.stoppedByUser.get() && !cycleComplete -> RelayIcmpTargetStatus.CANCELLED
      control.deadlineExceeded.get() && !cycleComplete -> RelayIcmpTargetStatus.DEADLINE_EXCEEDED
      socketUnavailable -> RelayIcmpTargetStatus.SOCKET_UNAVAILABLE
      attempts.any { it.isSuccess } -> RelayIcmpTargetStatus.RESPONDED
      attempts.any { it.status == IcmpAttemptStatus.SOCKET_UNAVAILABLE } -> RelayIcmpTargetStatus.SOCKET_UNAVAILABLE
      attempts.isNotEmpty() && attempts.all { it.status == IcmpAttemptStatus.TIMEOUT } -> RelayIcmpTargetStatus.NO_ECHO_REPLY
      attempts.any { it.status == IcmpAttemptStatus.SOCKET_ERROR } -> RelayIcmpTargetStatus.SOCKET_ERROR
      !cycleComplete && control.networkChanged.get() -> RelayIcmpTargetStatus.NETWORK_CHANGED
      !cycleComplete && control.stoppedByUser.get() -> RelayIcmpTargetStatus.CANCELLED
      !cycleComplete -> RelayIcmpTargetStatus.DEADLINE_EXCEEDED
      else -> RelayIcmpTargetStatus.NO_ECHO_REPLY
    }

    return RelayIcmpTargetResult.fromAttempts(
      relayIp = target.relayIp,
      associations = target.associations,
      status = status,
      attempts = attempts.toList(),
      startedAtEpochMs = targetStartedAt,
      completedAtEpochMs = nowEpochMs(),
      isCycleComplete = cycleComplete
    )
  }

  private fun nextSequence(): Int {
    val raw = sequenceCounter.incrementAndGet() and 0xFFFF
    return if (raw == 0) 1 else raw
  }

  private class ActiveRunControl(
    private val cooperativeStop: Boolean
  ) {
    val stoppedByUser = AtomicBoolean(false)
    val networkChanged = AtomicBoolean(false)
    val deadlineExceeded = AtomicBoolean(false)
    private val workerJobs: MutableSet<Job> = ConcurrentHashMap.newKeySet()
    private val spacingJobs: MutableSet<Job> = ConcurrentHashMap.newKeySet()

    fun register(job: Job) {
      workerJobs += job
      if (!cooperativeStop && isInterrupted()) {
        job.cancel(CancellationException(stopReason()))
      }
    }

    fun unregister(job: Job) {
      workerJobs -= job
    }

    fun registerSpacing(job: Job) {
      spacingJobs += job
      if (isInterrupted()) {
        job.cancel(CancellationException(stopReason()))
      }
    }

    fun unregisterSpacing(job: Job) {
      spacingJobs -= job
    }

    fun triggerStop(reason: String, flag: AtomicBoolean): Boolean {
      if (flag.compareAndSet(false, true)) {
        val ex = CancellationException(reason)
        spacingJobs.forEach { it.cancel(ex) }
        if (!cooperativeStop) {
          workerJobs.forEach { it.cancel(ex) }
        }
        return true
      }
      return false
    }

    fun isInterrupted(): Boolean =
      stoppedByUser.get() || networkChanged.get() || deadlineExceeded.get()

    private fun stopReason(): String = when {
      networkChanged.get() -> "Default network changed"
      stoppedByUser.get() -> "Scan stopped by user"
      deadlineExceeded.get() -> "Scan deadline exceeded"
      else -> "Scan interrupted"
    }
  }

  companion object {
    private const val NANOS_PER_MS = 1_000_000L
  }
}
