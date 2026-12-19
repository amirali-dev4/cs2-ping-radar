package com.example.core.network.icmp

import android.net.Network
import java.net.Inet4Address

/**
 * Opaque handle for an open ICMP datagram socket.
 * Owned exclusively by the worker coroutine that called [IcmpSocketPlatform.openIcmpDatagramSocket].
 */
interface IcmpSocketHandle

/**
 * Raw datagram returned by `recvfrom` on an Android/Linux `SOCK_DGRAM/IPPROTO_ICMP` socket.
 * [bytes] starts at the ICMP header (byte offset 0) with no IPv4 header.
 */
data class ReceivedIcmpDatagram(
  val senderIp: String,
  val bytes: ByteArray
) {
  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other !is ReceivedIcmpDatagram) return false
    return senderIp == other.senderIp && bytes.contentEquals(other.bytes)
  }

  override fun hashCode(): Int {
    var result = senderIp.hashCode()
    result = 31 * result + bytes.contentHashCode()
    return result
  }
}

/**
 * Structured OS/platform socket error preserving the failing operation and errno details.
 */
class IcmpPlatformException(
  val operation: String,
  val errno: Int?,
  val errnoName: String?,
  override val message: String,
  val isUnavailable: Boolean = false,
  cause: Throwable? = null
) : RuntimeException(message, cause)

/**
 * Narrow platform boundary around Android `android.system.Os` datagram ping sockets so JVM unit
 * tests can substitute a deterministic fake without touching the network or real file descriptors.
 */
interface IcmpSocketPlatform {
  fun openIcmpDatagramSocket(): IcmpSocketHandle

  fun bindToNetwork(handle: IcmpSocketHandle, network: Network)

  fun sendTo(handle: IcmpSocketHandle, target: Inet4Address, payload: ByteArray): Int

  /**
   * Waits up to [timeoutMs] (bounded by caller to <= 100 ms) for the socket to become readable.
   * Returns true if readable (`POLLIN`), false on timeout or `EINTR`.
   */
  fun pollReadable(handle: IcmpSocketHandle, timeoutMs: Int): Boolean

  /**
   * Reads a single incoming ICMP datagram if available, or returns null on `EAGAIN`/`EWOULDBLOCK`/`EINTR`.
   */
  fun receiveFrom(handle: IcmpSocketHandle, buffer: ByteArray): ReceivedIcmpDatagram?

  /**
   * Closes the socket handle. Must only be invoked by the owning worker in `finally`.
   */
  fun close(handle: IcmpSocketHandle)
}
