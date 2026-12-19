package com.example.core.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException

/**
 * EXPERIMENTAL / LEGACY ONLY — NOT VALID FOR VALVE SDR RELAY POPs.
 *
 * Background: Valve Steam Datagram Relay (SDR) IP:Port endpoints returned by
 * `ISteamApps/GetSDRConfig/v1/?appid=730` are proprietary relay servers, NOT Source Engine
 * dedicated game servers listening for `A2S_INFO`. Sending `A2S_INFO` packets to SDR relays
 * produces timeouts or ICMP Port Unreachable errors, neither of which measures CS2 SDR latency.
 *
 * This class is strictly isolated from the primary radar scan pipeline, official Room history,
 * and `SmartServerAdvisor`. ICMP `PortUnreachableException` and `ECONNREFUSED` are explicitly
 * rejected and NEVER treated as valid RTT.
 */
@Deprecated(
  message = "A2S_INFO is invalid for Valve SDR relay endpoints. Use PopMeasurementProvider instead."
)
class LegacyExperimentalUdpProber {

  /**
   * Sends a single Source Engine A2S_INFO query ONLY for an explicitly configured
   * Source dedicated game server that implements the A2S protocol.
   *
   * Returns RTT in ms (>= 1) ONLY if an actual UDP reply payload is received.
   * ICMP errors, timeouts, and socket exceptions always return `null`.
   */
  fun probeGameServerA2sOnce(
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
      val receivedLength = DatagramSocket().use { socket ->
        socket.soTimeout = timeoutMs
        socket.connect(address, port)

        val outPacket = DatagramPacket(A2S_INFO_PAYLOAD, A2S_INFO_PAYLOAD.size)
        val recvBuffer = ByteArray(1024)
        val inPacket = DatagramPacket(recvBuffer, recvBuffer.size)

        startNs = System.nanoTime()
        socket.send(outPacket)
        socket.receive(inPacket)
        inPacket.length
      }
      // Require an actual non-empty UDP reply from the game server.
      if (receivedLength > 0) elapsedMs(startNs) else null
    } catch (_: SocketTimeoutException) {
      null
    } catch (_: Exception) {
      // Explicitly reject PortUnreachableException / ECONNREFUSED / ICMP errors.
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
