package com.example.core.network.icmp

import android.net.Network
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.Inet4Address
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AndroidIcmpEchoClientTest {

  private class FakeSocketHandle(val id: Int) : IcmpSocketHandle

  private class FakeIcmpSocketPlatform(
    private val openError: IcmpPlatformException? = null,
    private val bindError: IcmpPlatformException? = null,
    private val onSend: (target: Inet4Address, payload: ByteArray) -> Int = { _, payload -> payload.size },
    private val onPoll: (sliceMs: Int, pollIndex: Int) -> Boolean = { _, _ -> false },
    private val onReceive: (receiveIndex: Int) -> ReceivedIcmpDatagram? = { null },
    private val onClose: (threadName: String) -> Unit = {}
  ) : IcmpSocketPlatform {
    val openCount = AtomicInteger(0)
    val bindCount = AtomicInteger(0)
    val sendCount = AtomicInteger(0)
    val closeCount = AtomicInteger(0)
    val pollSlices = mutableListOf<Int>()
    val operationThreads = mutableSetOf<String>()
    var boundNetwork: Network? = null
    var lastSentPayload: ByteArray? = null
    private val pollIndex = AtomicInteger(0)
    private val receiveIndex = AtomicInteger(0)
    private var openThread: String? = null

    override fun openIcmpDatagramSocket(): IcmpSocketHandle {
      val thread = Thread.currentThread().name
      operationThreads += thread
      openThread = thread
      val id = openCount.incrementAndGet()
      openError?.let { throw it }
      return FakeSocketHandle(id)
    }

    override fun bindToNetwork(handle: IcmpSocketHandle, network: Network) {
      operationThreads += Thread.currentThread().name
      bindCount.incrementAndGet()
      bindError?.let { throw it }
      boundNetwork = network
    }

    override fun sendTo(handle: IcmpSocketHandle, target: Inet4Address, payload: ByteArray): Int {
      operationThreads += Thread.currentThread().name
      sendCount.incrementAndGet()
      lastSentPayload = payload.copyOf()
      return onSend(target, payload)
    }

    override fun pollReadable(handle: IcmpSocketHandle, timeoutMs: Int): Boolean {
      operationThreads += Thread.currentThread().name
      synchronized(pollSlices) { pollSlices.add(timeoutMs) }
      return onPoll(timeoutMs, pollIndex.getAndIncrement())
    }

    override fun receiveFrom(handle: IcmpSocketHandle, buffer: ByteArray): ReceivedIcmpDatagram? {
      operationThreads += Thread.currentThread().name
      return onReceive(receiveIndex.getAndIncrement())
    }

    override fun close(handle: IcmpSocketHandle) {
      val thread = Thread.currentThread().name
      operationThreads += thread
      closeCount.incrementAndGet()
      onClose(thread)
    }

    fun closedOnSameThreadAsOpen(): Boolean = openThread != null && operationThreads.size == 1
  }

  private fun validReplyFrom(senderIp: String, requestPayload: ByteArray, kernelId: Int = 0x55AA): ReceivedIcmpDatagram {
    val reply = requestPayload.copyOf()
    reply[0] = IcmpEchoPacketCodec.TYPE_ECHO_REPLY.toByte()
    reply[1] = 0
    reply[2] = 0x12
    reply[3] = 0x34
    reply[4] = ((kernelId ushr 8) and 0xFF).toByte()
    reply[5] = (kernelId and 0xFF).toByte()
    return ReceivedIcmpDatagram(senderIp = senderIp, bytes = reply)
  }

  @Test
  fun `successful Echo Reply computes RTT from injected monotonic clock and accepts kernel-rewritten identifier`() = runTest {
    val clock = AtomicLong(1_000_000_000L) // 1.0 s
    val target = Ipv4TargetPolicy.parseNumericIpv4("1.1.1.1")!!
    val nonce = ByteArray(16) { (it + 1).toByte() }
    var sentPayload: ByteArray? = null

    val platform = FakeIcmpSocketPlatform(
      onSend = { _, payload ->
        sentPayload = payload.copyOf()
        // Advance monotonic clock by 42.5 ms before reply arrives
        clock.addAndGet(42_500_000L)
        payload.size
      },
      onPoll = { _, idx -> idx == 0 },
      onReceive = { validReplyFrom("1.1.1.1", sentPayload!!, kernelId = 0xBEEF) }
    )

    val client = AndroidIcmpEchoClient(
      platform = platform,
      nanoTime = { clock.get() },
      nonceGenerator = { nonce.copyOf() },
      probeDispatcher = StandardTestDispatcher(testScheduler)
    )

    val result = client.probe(target = target, network = null, sequence = 9, timeoutMs = 1_000L, allowUnboundForTest = true)

    assertEquals(IcmpAttemptStatus.RESPONDED, result.status)
    assertTrue(result.requestSent)
    assertEquals(9, result.sequence)
    assertEquals("1.1.1.1", result.senderIp)
    assertEquals(0xBEEF, result.kernelIdentifier)
    assertEquals(42_500_000L, result.rttNanos)
    assertEquals(42.5, result.rttMs!!, 0.001)
    assertEquals(1, platform.openCount.get())
    assertEquals(1, platform.closeCount.get())
    assertTrue(platform.closedOnSameThreadAsOpen())
    assertTrue(platform.pollSlices.all { it in 1..AndroidIcmpEchoClient.MAX_POLL_SLICE_MS })
  }

  @Test
  fun `ignores wrong sender IP and malformed packet contents until matching reply arrives`() = runTest {
    val clock = AtomicLong(10_000_000L)
    val target = Ipv4TargetPolicy.parseNumericIpv4("155.133.248.34")!!
    val nonce = ByteArray(16) { 0x3C }
    var sentPayload: ByteArray? = null

    val platform = FakeIcmpSocketPlatform(
      onSend = { _, payload ->
        sentPayload = payload.copyOf()
        payload.size
      },
      onPoll = { _, idx -> idx < 4 },
      onReceive = { idx ->
        when (idx) {
          0 -> validReplyFrom("8.8.8.8", sentPayload!!) // wrong sender
          1 -> ReceivedIcmpDatagram("155.133.248.34", byteArrayOf(0, 0, 0)) // truncated
          2 -> {
            val badSeq = validReplyFrom("155.133.248.34", sentPayload!!)
            badSeq.bytes[7] = ((badSeq.bytes[7].toInt() + 1) and 0xFF).toByte()
            badSeq
          }
          else -> {
            clock.addAndGet(18_000_000L)
            validReplyFrom("155.133.248.34", sentPayload!!)
          }
        }
      }
    )

    val client = AndroidIcmpEchoClient(
      platform = platform,
      nanoTime = { clock.get() },
      nonceGenerator = { nonce.copyOf() },
      probeDispatcher = StandardTestDispatcher(testScheduler)
    )

    val result = client.probe(target = target, network = null, sequence = 3, timeoutMs = 1_000L, allowUnboundForTest = true)

    assertEquals(IcmpAttemptStatus.RESPONDED, result.status)
    assertEquals(3, result.ignoredPackets)
    assertEquals(18.0, result.rttMs!!, 0.001)
    assertEquals(1, platform.closeCount.get())
  }

  @Test
  fun `no reply before deadline returns TIMEOUT without fabricating RTT and closes descriptor once`() = runTest {
    val clock = AtomicLong(0L)
    val target = Ipv4TargetPolicy.parseNumericIpv4("1.1.1.1")!!
    val platform = FakeIcmpSocketPlatform(
      onPoll = { slice, _ ->
        clock.addAndGet(slice * 1_000_000L)
        false
      }
    )

    val client = AndroidIcmpEchoClient(
      platform = platform,
      nanoTime = { clock.get() },
      probeDispatcher = StandardTestDispatcher(testScheduler)
    )

    val result = client.probe(target = target, network = null, sequence = 1, timeoutMs = 350L, allowUnboundForTest = true)

    assertEquals(IcmpAttemptStatus.TIMEOUT, result.status)
    assertTrue(result.requestSent)
    assertNull(result.rttMs)
    assertNull(result.rttNanos)
    assertEquals(1, platform.sendCount.get())
    assertEquals(1, platform.closeCount.get())
    assertTrue(platform.pollSlices.isNotEmpty())
    assertTrue(platform.pollSlices.all { it in 1..AndroidIcmpEchoClient.MAX_POLL_SLICE_MS })
  }

  @Test
  fun `socket open permission denial preserves operation and errno with zero fallback calls`() = runTest {
    val target = Ipv4TargetPolicy.parseNumericIpv4("1.1.1.1")!!
    val platform = FakeIcmpSocketPlatform(
      openError = IcmpPlatformException(
        operation = "socket",
        errno = 13,
        errnoName = "EACCES",
        message = "Permission denied",
        isUnavailable = true
      )
    )

    val client = AndroidIcmpEchoClient(
      platform = platform,
      probeDispatcher = StandardTestDispatcher(testScheduler)
    )

    val result = client.probe(target = target, network = null, sequence = 1, timeoutMs = 500L, allowUnboundForTest = true)

    assertEquals(IcmpAttemptStatus.SOCKET_UNAVAILABLE, result.status)
    assertEquals(false, result.requestSent)
    assertEquals("socket", result.failingOperation)
    assertEquals(13, result.errno)
    assertEquals("EACCES", result.errnoName)
    assertEquals(0, platform.bindCount.get())
    assertEquals(0, platform.sendCount.get())
    assertEquals(0, platform.closeCount.get())
    assertNull(result.rttMs)
  }

  @Test
  fun `bind error preserves operation and errno and closes opened descriptor exactly once`() = runTest {
    val target = Ipv4TargetPolicy.parseNumericIpv4("1.1.1.1")!!
    val platform = FakeIcmpSocketPlatform(
      bindError = IcmpPlatformException(
        operation = "bind",
        errno = 64,
        errnoName = "ENONET",
        message = "Network unavailable",
        isUnavailable = false
      )
    )

    val client = AndroidIcmpEchoClient(
      platform = platform,
      probeDispatcher = StandardTestDispatcher(testScheduler)
    )

    val fakeNetwork = org.robolectric.shadow.api.Shadow.newInstanceOf(Network::class.java)

    val result = client.probe(target = target, network = fakeNetwork, sequence = 2, timeoutMs = 500L)

    assertEquals(IcmpAttemptStatus.SOCKET_ERROR, result.status)
    assertEquals(false, result.requestSent)
    assertEquals("bind", result.failingOperation)
    assertEquals(64, result.errno)
    assertEquals("ENONET", result.errnoName)
    assertEquals(1, platform.openCount.get())
    assertEquals(1, platform.bindCount.get())
    assertEquals(0, platform.sendCount.get())
    assertEquals(1, platform.closeCount.get())
  }

  @Test
  fun `network change flag during polling terminates as NETWORK_CHANGED and closes descriptor once`() = runTest {
    val clock = AtomicLong(0L)
    val networkChanged = AtomicBoolean(false)
    val target = Ipv4TargetPolicy.parseNumericIpv4("1.1.1.1")!!
    val platform = FakeIcmpSocketPlatform(
      onPoll = { slice, idx ->
        clock.addAndGet(slice * 1_000_000L)
        if (idx == 1) networkChanged.set(true)
        false
      }
    )

    val client = AndroidIcmpEchoClient(
      platform = platform,
      nanoTime = { clock.get() },
      probeDispatcher = StandardTestDispatcher(testScheduler)
    )

    val result = client.probe(
      target = target,
      network = null,
      sequence = 4,
      timeoutMs = 1_000L,
      isNetworkChanged = { networkChanged.get() },
      allowUnboundForTest = true
    )

    assertEquals(IcmpAttemptStatus.NETWORK_CHANGED, result.status)
    assertTrue(result.requestSent)
    assertNull(result.rttMs)
    assertEquals(1, platform.closeCount.get())
    assertTrue(platform.pollSlices.all { it in 1..AndroidIcmpEchoClient.MAX_POLL_SLICE_MS })
  }

  @Test
  fun `cancellation between poll slices stops promptly and closes descriptor once on owning worker`() = runTest {
    val clock = AtomicLong(0L)
    val target = Ipv4TargetPolicy.parseNumericIpv4("1.1.1.1")!!
    val cancelTriggered = AtomicBoolean(false)
    lateinit var clientJob: kotlinx.coroutines.Job

    val platform = FakeIcmpSocketPlatform(
      onPoll = { slice, idx ->
        clock.addAndGet(slice * 1_000_000L)
        if (idx == 2) {
          cancelTriggered.set(true)
          clientJob.cancel(CancellationException("user stop"))
        }
        false
      }
    )

    val client = AndroidIcmpEchoClient(
      platform = platform,
      nanoTime = { clock.get() },
      probeDispatcher = StandardTestDispatcher(testScheduler)
    )

    var result: IcmpAttemptResult? = null
    clientJob = launch {
      result = client.probe(target = target, network = null, sequence = 5, timeoutMs = 5_000L, allowUnboundForTest = true)
    }
    advanceUntilIdle()

    assertTrue(cancelTriggered.get())
    assertEquals(1, platform.closeCount.get())
    assertTrue(platform.closedOnSameThreadAsOpen())
    assertTrue(platform.pollSlices.all { it in 1..AndroidIcmpEchoClient.MAX_POLL_SLICE_MS })
    assertTrue(platform.pollSlices.size <= 4)
    assertNotNull(result == null || result.status == IcmpAttemptStatus.CANCELLED)
  }

  @Test
  fun `non-loopback target without bound network is rejected before opening a socket`() = runTest {
    val target = Ipv4TargetPolicy.parseNumericIpv4("1.1.1.1")!!
    val platform = FakeIcmpSocketPlatform()
    val client = AndroidIcmpEchoClient(
      platform = platform,
      probeDispatcher = StandardTestDispatcher(testScheduler)
    )

    val result = client.probe(target = target, network = null, sequence = 1, timeoutMs = 500L)

    assertEquals(IcmpAttemptStatus.SOCKET_ERROR, result.status)
    assertEquals(false, result.requestSent)
    assertEquals("bind", result.failingOperation)
    assertEquals(0, platform.openCount.get())
    assertEquals(0, platform.closeCount.get())
  }

  @Test
  fun `send failure marks requestSent false and does not enter poll loop`() = runTest {
    val target = Ipv4TargetPolicy.parseNumericIpv4("1.1.1.1")!!
    val platform = FakeIcmpSocketPlatform(
      onSend = { _, _ ->
        throw IcmpPlatformException(
          operation = "sendto",
          errno = 101,
          errnoName = "ENETUNREACH",
          message = "Network is unreachable"
        )
      }
    )
    val client = AndroidIcmpEchoClient(
      platform = platform,
      probeDispatcher = StandardTestDispatcher(testScheduler)
    )

    val result = client.probe(target = target, network = null, sequence = 6, timeoutMs = 500L, allowUnboundForTest = true)

    assertEquals(IcmpAttemptStatus.SOCKET_ERROR, result.status)
    assertEquals(false, result.requestSent)
    assertEquals("sendto", result.failingOperation)
    assertEquals(101, result.errno)
    assertEquals("ENETUNREACH", result.errnoName)
    assertTrue(platform.pollSlices.isEmpty())
    assertEquals(1, platform.closeCount.get())
  }

  @Test
  fun `short send returns SOCKET_ERROR with requestSent false and skips polling`() = runTest {
    val target = Ipv4TargetPolicy.parseNumericIpv4("1.1.1.1")!!
    val platform = FakeIcmpSocketPlatform(
      onSend = { _, payload -> payload.size - 4 }
    )
    val client = AndroidIcmpEchoClient(
      platform = platform,
      probeDispatcher = StandardTestDispatcher(testScheduler)
    )

    val result = client.probe(target = target, network = null, sequence = 7, timeoutMs = 500L, allowUnboundForTest = true)

    assertEquals(IcmpAttemptStatus.SOCKET_ERROR, result.status)
    assertEquals(false, result.requestSent)
    assertEquals("sendto", result.failingOperation)
    assertTrue(result.errorMessage.orEmpty().contains("Short"))
    assertTrue(platform.pollSlices.isEmpty())
    assertEquals(1, platform.closeCount.get())
  }

  @Test
  fun `cancellation after confirmed full send reports requestSent true`() = runTest {
    val clock = AtomicLong(0L)
    val target = Ipv4TargetPolicy.parseNumericIpv4("1.1.1.1")!!

    val platform = FakeIcmpSocketPlatform(
      onPoll = { slice, _ ->
        clock.addAndGet(slice * 1_000_000L)
        throw CancellationException("stop after send")
      }
    )
    val client = AndroidIcmpEchoClient(
      platform = platform,
      nanoTime = { clock.get() },
      probeDispatcher = StandardTestDispatcher(testScheduler)
    )

    val result = client.probe(
      target = target,
      network = null,
      sequence = 8,
      timeoutMs = 2_000L,
      allowUnboundForTest = true
    )

    assertEquals(IcmpAttemptStatus.CANCELLED, result.status)
    assertTrue(result.requestSent)
    assertEquals(1, platform.sendCount.get())
    assertEquals(1, platform.closeCount.get())
  }
}
