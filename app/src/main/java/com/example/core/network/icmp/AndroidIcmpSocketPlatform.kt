package com.example.core.network.icmp

import android.net.Network
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import java.io.FileDescriptor
import java.io.IOException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.SocketException

/**
 * Android implementation of [IcmpSocketPlatform] using unprivileged datagram ping sockets
 * (`AF_INET + SOCK_DGRAM + IPPROTO_ICMP`).
 *
 * Compatible with `minSdk = 24`:
 * - Uses `Os.socket`, `Os.sendto`, `Os.poll` + `StructPollfd`, `Os.recvfrom`, `Os.close` (API 21+).
 * - Uses `Network.bindSocket(FileDescriptor)` (API 23+).
 * - Never calls `Os.setsockoptTimeval` (API 29+), `SOCK_RAW`, JNI/NDK, or shell `ping`.
 */
class AndroidIcmpSocketPlatform : IcmpSocketPlatform {

  private class FdHandle(val fd: FileDescriptor) : IcmpSocketHandle

  override fun openIcmpDatagramSocket(): IcmpSocketHandle {
    return try {
      val fd = Os.socket(OsConstants.AF_INET, OsConstants.SOCK_DGRAM, OsConstants.IPPROTO_ICMP)
      FdHandle(fd)
    } catch (e: ErrnoException) {
      throw e.toPlatformException(
        operation = "socket",
        isUnavailable = isSocketUnavailableErrno(e.errno)
      )
    }
  }

  override fun bindToNetwork(handle: IcmpSocketHandle, network: Network) {
    val fd = requireFd(handle)
    try {
      network.bindSocket(fd)
    } catch (e: IOException) {
      val causeErrno = e.cause as? ErrnoException
      throw IcmpPlatformException(
        operation = "bind",
        errno = causeErrno?.errno,
        errnoName = causeErrno?.errno?.let { safeErrnoName(it) },
        message = e.message ?: "Network.bindSocket failed",
        isUnavailable = false,
        cause = e
      )
    }
  }

  override fun sendTo(handle: IcmpSocketHandle, target: Inet4Address, payload: ByteArray): Int {
    val fd = requireFd(handle)
    return executeSend {
      // ICMP has no port; pass port 0 for SOCK_DGRAM/IPPROTO_ICMP.
      Os.sendto(fd, payload, 0, payload.size, 0, target, 0)
    }
  }

  internal fun executeSend(block: () -> Int): Int {
    return try {
      block()
    } catch (e: ErrnoException) {
      throw e.toPlatformException(
        operation = "sendto",
        isUnavailable = isSocketUnavailableErrno(e.errno)
      )
    } catch (e: SocketException) {
      throw e.toPlatformException(
        operation = "sendto",
        checkUnavailable = true
      )
    }
  }

  override fun pollReadable(handle: IcmpSocketHandle, timeoutMs: Int): Boolean {
    val fd = requireFd(handle)
    val pollFd = StructPollfd().apply {
      this.fd = fd
      events = OsConstants.POLLIN.toShort()
      revents = 0
    }
    return try {
      val readyCount = Os.poll(arrayOf(pollFd), timeoutMs.coerceAtLeast(1))
      if (readyCount <= 0) return false
      val revents = pollFd.revents.toInt()
      if ((revents and OsConstants.POLLIN) != 0) {
        return true
      }
      val errorFlags = buildList {
        if ((revents and OsConstants.POLLERR) != 0) add("POLLERR")
        if ((revents and OsConstants.POLLHUP) != 0) add("POLLHUP")
        if ((revents and OsConstants.POLLNVAL) != 0) add("POLLNVAL")
      }
      if (errorFlags.isNotEmpty()) {
        throw IcmpPlatformException(
          operation = "poll",
          errno = null,
          errnoName = errorFlags.joinToString("|"),
          message = "Poll reported socket error flags: ${errorFlags.joinToString("|")}"
        )
      }
      false
    } catch (e: ErrnoException) {
      if (e.errno == OsConstants.EINTR) return false
      throw e.toPlatformException(operation = "poll", isUnavailable = false)
    }
  }

  override fun receiveFrom(handle: IcmpSocketHandle, buffer: ByteArray): ReceivedIcmpDatagram? {
    val fd = requireFd(handle)
    val senderAddress = InetSocketAddress(0)
    return executeReceive {
      val bytesRead = Os.recvfrom(fd, buffer, 0, buffer.size, 0, senderAddress)
      if (bytesRead <= 0) return@executeReceive null
      val senderIp = (senderAddress.address as? Inet4Address)?.hostAddress ?: return@executeReceive null
      ReceivedIcmpDatagram(
        senderIp = senderIp,
        bytes = buffer.copyOf(bytesRead)
      )
    }
  }

  internal fun executeReceive(block: () -> ReceivedIcmpDatagram?): ReceivedIcmpDatagram? {
    return try {
      block()
    } catch (e: ErrnoException) {
      if (e.errno == OsConstants.EAGAIN || e.errno == OsConstants.EINTR) {
        null
      } else {
        throw e.toPlatformException(operation = "recvfrom", isUnavailable = false)
      }
    } catch (e: SocketException) {
      throw e.toPlatformException(
        operation = "recvfrom",
        checkUnavailable = false
      )
    }
  }

  override fun close(handle: IcmpSocketHandle) {
    val fd = requireFd(handle)
    try {
      Os.close(fd)
    } catch (_: ErrnoException) {
      // Closing on the owning worker's finally block; no safe recovery path exists.
    }
  }

  private fun requireFd(handle: IcmpSocketHandle): FileDescriptor {
    val fdHandle = handle as? FdHandle
      ?: throw IllegalArgumentException("Expected FdHandle from AndroidIcmpSocketPlatform")
    return fdHandle.fd
  }

  private fun isSocketUnavailableErrno(errno: Int): Boolean {
    return errno == OsConstants.EACCES ||
      errno == OsConstants.EPERM ||
      errno == OsConstants.EPROTONOSUPPORT ||
      errno == OsConstants.EAFNOSUPPORT
  }

  private fun ErrnoException.toPlatformException(
    operation: String,
    isUnavailable: Boolean
  ): IcmpPlatformException {
    val name = safeErrnoName(errno)
    val detail = message ?: name ?: "errno=$errno"
    return IcmpPlatformException(
      operation = operation,
      errno = errno,
      errnoName = name,
      message = detail,
      isUnavailable = isUnavailable,
      cause = this
    )
  }

  private fun SocketException.toPlatformException(
    operation: String,
    checkUnavailable: Boolean
  ): IcmpPlatformException {
    val causeErrno = cause as? ErrnoException
    val errno = causeErrno?.errno
    val errnoName = errno?.let { safeErrnoName(it) }
    val detail = message?.takeIf { it.isNotBlank() } ?: errnoName ?: "SocketException during $operation"
    return IcmpPlatformException(
      operation = operation,
      errno = errno,
      errnoName = errnoName,
      message = detail,
      isUnavailable = checkUnavailable && errno != null && isSocketUnavailableErrno(errno),
      cause = this
    )
  }

  private fun safeErrnoName(errno: Int): String? = runCatching { OsConstants.errnoName(errno) }.getOrNull()
}
