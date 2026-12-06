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
   * Sends a UDP Source Engine A2S_INFO query packet to [ip]:[port] using a DatagramSocket
   * with [timeoutMs]. Returns round-trip latency in milliseconds (>= 1) on UDP reply or
   * ICMP PortUnreachableException, or null on timeout/error.
   */
  suspend fun probeUdpOnce(
    ip: String,
    port: Int,
    timeoutMs: Int
  ): Int?
}

/**
 * Real Android UDP DatagramSocket prober targeting official Valve SDR relay IPs and Ports.
 * Sends a valid Source Engine A2S_INFO query payload with a 2-second timeout and measures
 * RTT from send to UDP response or ICMP PortUnreachableException.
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

    var startNs = System.nanoTime()
    return try {
      DatagramSocket().use { socket ->
        socket.soTimeout = timeoutMs
        socket.connect(address, port)

        val outPacket = DatagramPacket(A2S_INFO_PAYLOAD, A2S_INFO_PAYLOAD.size)
        val recvBuffer = ByteArray(1024)
        val inPacket = DatagramPacket(recvBuffer, recvBuffer.size)

        startNs = System.nanoTime()
        socket.send(outPacket)
        socket.receive(inPacket)
      }
      elapsedMs(startNs)
    } catch (_: PortUnreachableException) {
      // Host/OS responded with ICMP Port Unreachable -> valid real network RTT measurement.
      val ms = elapsedMs(startNs)
      if (ms < timeoutMs) ms else null
    } catch (e: java.net.SocketException) {
      val isPortUnreachable = e.cause is PortUnreachableException ||
        e.message?.contains("ECONNREFUSED", ignoreCase = true) == true ||
        e.message?.contains("unreachable", ignoreCase = true) == true
      if (isPortUnreachable) {
        val ms = elapsedMs(startNs)
        if (ms < timeoutMs) ms else null
      } else {
        null
      }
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

  companion object {
    // Standard Valve Source Engine A2S_INFO query: 0xFFFFFFFF + 'T' + "Source Engine Query\0"
    val A2S_INFO_PAYLOAD: ByteArray =
      byteArrayOf(
        0xFF.toByte(),
        0xFF.toByte(),
        0xFF.toByte(),
        0xFF.toByte(),
        0x54.toByte()
      ) + "Source Engine Query\u0000".toByteArray(Charsets.US_ASCII)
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
