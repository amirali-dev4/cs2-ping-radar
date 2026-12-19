package com.example.core.network.icmp

import android.net.Network
import androidx.compose.runtime.Immutable

/**
 * Privacy-safe snapshot of the active Android default network captured once at the start of a
 * Stage 0 ICMP diagnostic run.
 *
 * Deliberately excludes SSID, BSSID, MAC addresses, subscriber identifiers, and public client IP.
 */
@Immutable
data class IcmpNetworkSnapshot(
  val network: Network?,
  val transports: List<String>,
  val hasInternetCapability: Boolean,
  val isValidated: Boolean,
  val isVpn: Boolean
) {
  val hasActiveNetwork: Boolean
    get() = network != null

  companion object {
    val NONE = IcmpNetworkSnapshot(
      network = null,
      transports = emptyList(),
      hasInternetCapability = false,
      isValidated = false,
      isVpn = false
    )
  }
}
