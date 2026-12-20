package com.example.core.network.icmp

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Captures the active Android default network once per diagnostic run and watches for loss or
 * replacement of that exact captured network without rebinding the process.
 */
interface IcmpNetworkMonitor {
  fun captureDefaultNetwork(): IcmpNetworkSnapshot

  /**
   * Registers a default-network observer against [captured]. Calls [onChanged] at most once
   * if the captured default network is lost or replaced by a different default network.
   */
  fun observeDefaultNetworkChanges(
    captured: IcmpNetworkSnapshot,
    onChanged: () -> Unit
  ): AutoCloseable
}

/**
 * Structured error thrown when registering the default-network change observer fails.
 */
class IcmpNetworkMonitorException(
  val operation: String,
  override val message: String,
  cause: Throwable? = null
) : RuntimeException(message, cause)

/**
 * Android implementation backed by [ConnectivityManager].
 *
 * Compatibility: uses the 1-arg `registerDefaultNetworkCallback(NetworkCallback)` overload
 * available since API 24 (`minSdk = 24`). Does NOT require `NET_CAPABILITY_NOT_VPN` and never
 * calls `bindProcessToNetwork()`.
 */
class AndroidIcmpNetworkMonitor(
  private val connectivityManager: ConnectivityManager,
  private val registerCallback: (ConnectivityManager.NetworkCallback) -> Unit = { callback ->
    connectivityManager.registerDefaultNetworkCallback(callback)
  },
  private val unregisterCallback: (ConnectivityManager.NetworkCallback) -> Unit = { callback ->
    connectivityManager.unregisterNetworkCallback(callback)
  }
) : IcmpNetworkMonitor {

  override fun captureDefaultNetwork(): IcmpNetworkSnapshot {
    val activeNetwork = connectivityManager.activeNetwork ?: return IcmpNetworkSnapshot.NONE
    val caps = connectivityManager.getNetworkCapabilities(activeNetwork)
    return snapshotFromCapabilities(network = activeNetwork, caps = caps)
  }

  override fun observeDefaultNetworkChanges(
    captured: IcmpNetworkSnapshot,
    onChanged: () -> Unit
  ): AutoCloseable {
    val capturedNetwork = captured.network ?: return AutoCloseable { }
    val fired = AtomicBoolean(false)
    val unregistered = AtomicBoolean(false)

    val callback = object : ConnectivityManager.NetworkCallback() {
      override fun onAvailable(network: Network) {
        if (network != capturedNetwork && fired.compareAndSet(false, true)) {
          onChanged()
        }
      }

      override fun onLost(network: Network) {
        if (network == capturedNetwork && fired.compareAndSet(false, true)) {
          onChanged()
        }
      }
    }

    try {
      registerCallback(callback)
    } catch (e: Exception) {
      val detail = e.message?.takeIf { it.isNotBlank() } ?: e::class.simpleName ?: "unknown error"
      throw IcmpNetworkMonitorException(
        operation = "registerDefaultNetworkCallback",
        message = "registerDefaultNetworkCallback failed: $detail",
        cause = e
      )
    }

    return AutoCloseable {
      if (unregistered.compareAndSet(false, true)) {
        runCatching { unregisterCallback(callback) }
      }
    }
  }

  companion object {
    internal fun snapshotFromCapabilities(
      network: Network,
      caps: NetworkCapabilities?
    ): IcmpNetworkSnapshot {
      if (caps == null) {
        return IcmpNetworkSnapshot(
          network = network,
          transports = emptyList(),
          hasInternetCapability = false,
          isValidated = false,
          isVpn = false
        )
      }

      val transports = buildList {
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) add("WIFI")
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) add("CELLULAR")
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) add("ETHERNET")
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) add("VPN")
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH)) add("BLUETOOTH")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
          caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI_AWARE)
        ) {
          add("WIFI_AWARE")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1 &&
          caps.hasTransport(NetworkCapabilities.TRANSPORT_LOWPAN)
        ) {
          add("LOWPAN")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
          caps.hasTransport(NetworkCapabilities.TRANSPORT_USB)
        ) {
          add("USB")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM &&
          caps.hasTransport(NetworkCapabilities.TRANSPORT_SATELLITE)
        ) {
          add("SATELLITE")
        }
      }

      return IcmpNetworkSnapshot(
        network = network,
        transports = transports,
        hasInternetCapability = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
        isValidated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
        isVpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
      )
    }
  }
}
