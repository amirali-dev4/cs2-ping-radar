package com.example.core.network.icmp

import android.net.Network
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Single-target ICMPv4 Echo probe client backed by an unprivileged datagram ping socket.
 *
 * Ownership & safety invariants:
 * - The entire `open -> bind -> send -> poll loop -> receive -> close` lifecycle runs inside one
 *   non-suspending `withContext(probeDispatcher)` block on a single worker thread.
 * - Cancellation and network-change flags are checked between bounded `<= 100 ms` poll slices.
 * - No cancellation handler or external thread ever closes the descriptor; only the owning worker
 *   closes it exactly once in `finally` guarded by an [AtomicBoolean].
 * - Zero protocol fallbacks (no `SOCK_RAW`, no TCP, no A2S, no shell `ping`).
 */
class AndroidIcmpEchoClient(
  private val platform: IcmpSocketPlatform = AndroidIcmpSocketPlatform(),
  private val nanoTime: () -> Long = System::nanoTime,
  private val nonceGenerator: (Int) -> ByteArray = { length ->
    ByteArray(length).also { secureRandom.nextBytes(it) }
  },
  private val probeDispatcher: CoroutineDispatcher = Dispatchers.IO
) {

  private val sequenceCounter = AtomicInteger(0)

  fun nextSequence(): Int {
    val raw = sequenceCounter.incrementAndGet() and 0xFFFF
    return if (raw == 0) 1 else raw
  }

  suspend fun probe(
    target: Inet4Address,
    network: Network?,
    timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    sequence: Int = nextSequence(),
    isNetworkChanged: () -> Boolean = { false },
    isCancelled: () -> Boolean = { false },
    allowUnboundForTest: Boolean = false
  ): IcmpAttemptResult = withContext(probeDispatcher) {
    val targetIp = target.hostAddress ?: return@withContext IcmpAttemptResult(
      sequence = sequence and 0xFFFF,
      status = IcmpAttemptStatus.SOCKET_ERROR,
      failingOperation = "target",
      errorMessage = "Target IPv4 has no numeric hostAddress"
    )
    val seq16 = sequence and 0xFFFF
    val boundedTimeoutMs = timeoutMs.coerceAtLeast(1L)

    if (network == null && !target.isLoopbackAddress && !allowUnboundForTest) {
      return@withContext IcmpAttemptResult(
        sequence = seq16,
        status = IcmpAttemptStatus.SOCKET_ERROR,
        failingOperation = "bind",
        errorMessage = "Active Android Network required for non-loopback target $targetIp"
      )
    }

    if (!coroutineContext.isActive || isCancelled()) {
      return@withContext IcmpAttemptResult(sequence = seq16, status = IcmpAttemptStatus.CANCELLED)
    }
    if (isNetworkChanged()) {
      return@withContext IcmpAttemptResult(sequence = seq16, status = IcmpAttemptStatus.NETWORK_CHANGED)
    }

    val nonce = nonceGenerator(IcmpEchoPacketCodec.DEFAULT_NONCE_BYTES)
    val requestPacket = IcmpEchoPacketCodec.buildEchoRequest(sequence = seq16, nonce = nonce)
    val receiveBuffer = ByteArray(MAX_RECEIVE_BUFFER_BYTES)
    val closed = AtomicBoolean(false)
    var handle: IcmpSocketHandle? = null
    var ignoredPackets = 0
    var requestSent = false

    try {
      handle = platform.openIcmpDatagramSocket()

      if (network != null) {
        platform.bindToNetwork(handle, network)
      }

      if (!coroutineContext.isActive || isCancelled()) {
        return@withContext IcmpAttemptResult(sequence = seq16, status = IcmpAttemptStatus.CANCELLED)
      }
      if (isNetworkChanged()) {
        return@withContext IcmpAttemptResult(sequence = seq16, status = IcmpAttemptStatus.NETWORK_CHANGED)
      }

      val sentAtNs = nanoTime()
      val deadlineNs = sentAtNs + boundedTimeoutMs * NANOS_PER_MS
      val bytesSent = platform.sendTo(handle, target, requestPacket)
      if (bytesSent != requestPacket.size) {
        return@withContext IcmpAttemptResult(
          sequence = seq16,
          status = IcmpAttemptStatus.SOCKET_ERROR,
          ignoredPackets = ignoredPackets,
          failingOperation = "sendto",
          errorMessage = "Short ICMP send: sent $bytesSent of ${requestPacket.size} bytes",
          requestSent = false
        )
      }
      requestSent = true

      while (true) {
        if (!coroutineContext.isActive || isCancelled()) {
          return@withContext IcmpAttemptResult(
            sequence = seq16,
            status = IcmpAttemptStatus.CANCELLED,
            ignoredPackets = ignoredPackets,
            requestSent = requestSent
          )
        }
        if (isNetworkChanged()) {
          return@withContext IcmpAttemptResult(
            sequence = seq16,
            status = IcmpAttemptStatus.NETWORK_CHANGED,
            ignoredPackets = ignoredPackets,
            requestSent = requestSent
          )
        }

        val remainingNs = deadlineNs - nanoTime()
        if (remainingNs <= 0L) {
          return@withContext IcmpAttemptResult(
            sequence = seq16,
            status = IcmpAttemptStatus.TIMEOUT,
            ignoredPackets = ignoredPackets,
            requestSent = requestSent
          )
        }

        val remainingMs = ((remainingNs + NANOS_PER_MS - 1L) / NANOS_PER_MS).coerceAtLeast(1L)
        val pollSliceMs = minOf(MAX_POLL_SLICE_MS.toLong(), remainingMs).toInt()
        val readable = platform.pollReadable(handle, pollSliceMs)

        if (!coroutineContext.isActive || isCancelled()) {
          return@withContext IcmpAttemptResult(
            sequence = seq16,
            status = IcmpAttemptStatus.CANCELLED,
            ignoredPackets = ignoredPackets,
            requestSent = requestSent
          )
        }
        if (isNetworkChanged()) {
          return@withContext IcmpAttemptResult(
            sequence = seq16,
            status = IcmpAttemptStatus.NETWORK_CHANGED,
            ignoredPackets = ignoredPackets,
            requestSent = requestSent
          )
        }

        if (!readable) continue

        val datagram = platform.receiveFrom(handle, receiveBuffer) ?: continue
        val receivedAtNs = nanoTime()

        if (datagram.senderIp != targetIp) {
          ignoredPackets++
          continue
        }

        val parsed = IcmpEchoPacketCodec.parseEchoReply(
          packet = datagram.bytes,
          expectedSequence = seq16,
          expectedNonce = nonce
        )
        if (parsed == null) {
          ignoredPackets++
          continue
        }

        val elapsedNs = (receivedAtNs - sentAtNs).coerceAtLeast(0L)
        return@withContext IcmpAttemptResult(
          sequence = seq16,
          status = IcmpAttemptStatus.RESPONDED,
          rttNanos = elapsedNs,
          rttMs = elapsedNs / NANOS_PER_MS.toDouble(),
          senderIp = datagram.senderIp,
          kernelIdentifier = parsed.kernelIdentifier,
          ignoredPackets = ignoredPackets,
          requestSent = requestSent
        )
      }
    } catch (_: CancellationException) {
      return@withContext IcmpAttemptResult(
        sequence = seq16,
        status = IcmpAttemptStatus.CANCELLED,
        ignoredPackets = ignoredPackets,
        requestSent = requestSent
      )
    } catch (e: IcmpPlatformException) {
      return@withContext IcmpAttemptResult(
        sequence = seq16,
        status = if (e.isUnavailable) IcmpAttemptStatus.SOCKET_UNAVAILABLE else IcmpAttemptStatus.SOCKET_ERROR,
        ignoredPackets = ignoredPackets,
        failingOperation = e.operation,
        errno = e.errno,
        errnoName = e.errnoName,
        errorMessage = e.message,
        requestSent = requestSent
      )
    } finally {
      val toClose = handle
      if (toClose != null && closed.compareAndSet(false, true)) {
        platform.close(toClose)
      }
    }
    @Suppress("UNREACHABLE_CODE")
    IcmpAttemptResult(
      sequence = seq16,
      status = IcmpAttemptStatus.TIMEOUT,
      ignoredPackets = ignoredPackets,
      requestSent = requestSent
    )
  }

  companion object {
    const val DEFAULT_TIMEOUT_MS = 1_000L
    const val MAX_POLL_SLICE_MS = 100
    const val MAX_RECEIVE_BUFFER_BYTES = 1_500
    private const val NANOS_PER_MS = 1_000_000L
    private val secureRandom = SecureRandom()
  }
}
