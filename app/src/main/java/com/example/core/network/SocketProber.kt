package com.example.core.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.PortUnreachableException
import java.net.SocketTimeoutException

/**
 * Abstracts single-sample UDP relay probing for testability.
 */
interface UdpProber {
  /**
   * Sends an empty UDP packet to [ip]:[port] using a DatagramSocket with [timeoutMs].
   * Returns round-trip latency in milliseconds (>= 1), or null on timeout/unreachable.
   */
  suspend fun probeUdpOnce(
    ip: String,
    port: Int,
    timeoutMs: Int
  ): Int?
}

/**
 * Real Android UDP DatagramSocket prober targeting official Valve SDR relay IPs and Ports.
 * Sends an empty UDP packet with a 2-second timeout and measures RTT from send to response
 * or ICMP PortUnreachableException.
 */
class RealUdpProber : UdpProber {

  override suspend fun probeUdpOnce(
    ip: String,
    port: Int,
    timeoutMs: Int
  ): Int? {
    val address = try {
      InetAddress.getByName(ip)
    } catch (_: Exception) {
      return null
    }

    val startNs = System.nanoTime()
    return try {
      DatagramSocket().use { socket ->
        socket.soTimeout = timeoutMs
        socket.connect(address, port)

        // Send empty UDP packet to the SDR relay IP & Port
        val emptyPayload = ByteArray(0)
        val outPacket = DatagramPacket(emptyPayload, 0, address, port)
        socket.send(outPacket)

        val recvBuffer = ByteArray(512)
        val inPacket = DatagramPacket(recvBuffer, recvBuffer.size)
        socket.receive(inPacket)
      }
      elapsedMs(startNs)
    } catch (_: PortUnreachableException) {
      // Host/router responded with ICMP Port Unreachable -> measures real network RTT.
      val ms = elapsedMs(startNs)
      if (ms < timeoutMs) ms else null
    } catch (_: SocketTimeoutException) {
      null
    } catch (_: Exception) {
      null
    }
  }

  private fun elapsedMs(startNs: Long): Int {
    val diffMs = ((System.nanoTime() - startNs) / 1_000_000L).toInt()
    return diffMs.coerceAtLeast(1)
  }
}

object NetworkStatusHelper {
  fun isNetworkAvailable(context: Context): Boolean {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
    val network = cm.activeNetwork ?: return false
    val caps = cm.getNetworkCapabilities(network) ?: return false
    return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
  }
}
