package com.example.core.network.icmp

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class IcmpNetworkMonitorTest {

  private fun connectivityManager(): ConnectivityManager =
    ApplicationProvider.getApplicationContext<Context>()
      .getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

  @Suppress("DEPRECATION")
  private fun configureActiveNetwork(
    cm: ConnectivityManager,
    transports: List<Int>,
    capabilities: List<Int>
  ): Network {
    val caps = ShadowNetworkCapabilities.newInstance()
    val shadowCaps = shadowOf(caps)
    transports.forEach { shadowCaps.addTransportType(it) }
    capabilities.forEach { shadowCaps.addCapability(it) }

    val legacyType = when {
      NetworkCapabilities.TRANSPORT_VPN in transports -> ConnectivityManager.TYPE_VPN
      NetworkCapabilities.TRANSPORT_WIFI in transports -> ConnectivityManager.TYPE_WIFI
      NetworkCapabilities.TRANSPORT_CELLULAR in transports -> ConnectivityManager.TYPE_MOBILE
      else -> ConnectivityManager.TYPE_ETHERNET
    }
    val networkInfo = org.robolectric.shadows.ShadowNetworkInfo.newInstance(
      android.net.NetworkInfo.DetailedState.CONNECTED,
      legacyType,
      0,
      true,
      android.net.NetworkInfo.State.CONNECTED
    )

    val shadowCm = shadowOf(cm)
    shadowCm.clearAllNetworks()
    shadowCm.setActiveNetworkInfo(networkInfo)
    val active = checkNotNull(cm.activeNetwork) { "Expected Robolectric activeNetwork after setActiveNetworkInfo" }
    shadowCm.setNetworkCapabilities(active, caps)
    shadowCm.setDefaultNetworkActive(true)
    return active
  }

  @Test
  fun `captureDefaultNetwork records Wi-Fi with INTERNET and VALIDATED`() {
    val cm = connectivityManager()
    val network = configureActiveNetwork(
      cm = cm,
      transports = listOf(NetworkCapabilities.TRANSPORT_WIFI),
      capabilities = listOf(
        NetworkCapabilities.NET_CAPABILITY_INTERNET,
        NetworkCapabilities.NET_CAPABILITY_VALIDATED,
        NetworkCapabilities.NET_CAPABILITY_NOT_VPN
      )
    )

    val monitor = AndroidIcmpNetworkMonitor(cm)
    val snapshot = monitor.captureDefaultNetwork()

    assertEquals(network, snapshot.network)
    assertTrue(snapshot.hasActiveNetwork)
    assertTrue(snapshot.transports.contains("WIFI"))
    assertTrue(snapshot.hasInternetCapability)
    assertTrue(snapshot.isValidated)
    assertFalse(snapshot.isVpn)
  }

  @Test
  fun `captureDefaultNetwork records cellular transport`() {
    val cm = connectivityManager()
    configureActiveNetwork(
      cm = cm,
      transports = listOf(NetworkCapabilities.TRANSPORT_CELLULAR),
      capabilities = listOf(
        NetworkCapabilities.NET_CAPABILITY_INTERNET,
        NetworkCapabilities.NET_CAPABILITY_VALIDATED
      )
    )

    val snapshot = AndroidIcmpNetworkMonitor(cm).captureDefaultNetwork()

    assertTrue(snapshot.hasActiveNetwork)
    assertTrue(snapshot.transports.contains("CELLULAR"))
    assertTrue(snapshot.hasInternetCapability)
    assertTrue(snapshot.isValidated)
    assertFalse(snapshot.isVpn)
  }

  @Test
  fun `captureDefaultNetwork keeps active VPN eligible without requiring NOT_VPN`() {
    val cm = connectivityManager()
    val network = configureActiveNetwork(
      cm = cm,
      transports = listOf(NetworkCapabilities.TRANSPORT_VPN, NetworkCapabilities.TRANSPORT_WIFI),
      capabilities = listOf(
        NetworkCapabilities.NET_CAPABILITY_INTERNET,
        NetworkCapabilities.NET_CAPABILITY_VALIDATED
      )
    )

    val snapshot = AndroidIcmpNetworkMonitor(cm).captureDefaultNetwork()

    assertEquals(network, snapshot.network)
    assertTrue(snapshot.hasActiveNetwork)
    assertTrue(snapshot.isVpn)
    assertTrue(snapshot.transports.contains("VPN"))
    assertTrue(snapshot.hasInternetCapability)
    assertTrue(snapshot.isValidated)
  }

  @Test
  fun `captureDefaultNetwork discloses INTERNET without VALIDATED separately`() {
    val cm = connectivityManager()
    configureActiveNetwork(
      cm = cm,
      transports = listOf(NetworkCapabilities.TRANSPORT_WIFI),
      capabilities = listOf(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    )

    val snapshot = AndroidIcmpNetworkMonitor(cm).captureDefaultNetwork()

    assertTrue(snapshot.hasActiveNetwork)
    assertTrue(snapshot.hasInternetCapability)
    assertFalse(snapshot.isValidated)
  }

  @Test
  fun `captureDefaultNetwork returns empty snapshot when no active network exists`() {
    val cm = connectivityManager()
    shadowOf(cm).clearAllNetworks()
    shadowOf(cm).setActiveNetworkInfo(null)

    val snapshot = AndroidIcmpNetworkMonitor(cm).captureDefaultNetwork()

    assertNull(snapshot.network)
    assertFalse(snapshot.hasActiveNetwork)
    assertTrue(snapshot.transports.isEmpty())
    assertFalse(snapshot.hasInternetCapability)
    assertFalse(snapshot.isValidated)
    assertFalse(snapshot.isVpn)
  }

  @Test
  fun `observeDefaultNetworkChanges fires once on loss or replacement and unregisters cleanly`() {
    val cm = connectivityManager()
    val initialNetwork = configureActiveNetwork(
      cm = cm,
      transports = listOf(NetworkCapabilities.TRANSPORT_WIFI),
      capabilities = listOf(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    )
    val monitor = AndroidIcmpNetworkMonitor(cm)
    val snapshot = monitor.captureDefaultNetwork()
    val changedCount = AtomicInteger(0)

    val subscription = monitor.observeDefaultNetworkChanges(snapshot) {
      changedCount.incrementAndGet()
    }

    val callbacks = shadowOf(cm).networkCallbacks
    assertEquals(1, callbacks.size)
    val callback = callbacks.first()

    // Same network becoming available again must NOT trigger NETWORK_CHANGED.
    callback.onAvailable(initialNetwork)
    assertEquals(0, changedCount.get())

    // Losing the captured default network triggers NETWORK_CHANGED exactly once.
    callback.onLost(initialNetwork)
    assertEquals(1, changedCount.get())

    // Subsequent replacement does not double-fire.
    val replacementNetwork = org.robolectric.shadow.api.Shadow.newInstanceOf(Network::class.java)
    callback.onAvailable(replacementNetwork)
    assertEquals(1, changedCount.get())

    subscription.close()
    assertTrue(shadowOf(cm).networkCallbacks.isEmpty())
  }

  @Test
  fun `observeDefaultNetworkChanges fires when a different default network replaces captured network`() {
    val cm = connectivityManager()
    configureActiveNetwork(
      cm = cm,
      transports = listOf(NetworkCapabilities.TRANSPORT_WIFI),
      capabilities = listOf(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    )
    val monitor = AndroidIcmpNetworkMonitor(cm)
    val snapshot = monitor.captureDefaultNetwork()
    val changedCount = AtomicInteger(0)

    val subscription = monitor.observeDefaultNetworkChanges(snapshot) {
      changedCount.incrementAndGet()
    }

    val callback = shadowOf(cm).networkCallbacks.first()
    val cellular = org.robolectric.shadow.api.Shadow.newInstanceOf(Network::class.java)
    callback.onAvailable(cellular)
    assertEquals(1, changedCount.get())
    assertNotNull(snapshot.network)

    subscription.close()
    assertTrue(shadowOf(cm).networkCallbacks.isEmpty())
  }

  @Test
  fun `close unregisters callback at most once when called multiple times`() {
    val cm = connectivityManager()
    configureActiveNetwork(
      cm = cm,
      transports = listOf(NetworkCapabilities.TRANSPORT_WIFI),
      capabilities = listOf(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    )
    val unregisterCount = AtomicInteger(0)
    val monitor = AndroidIcmpNetworkMonitor(
      connectivityManager = cm,
      unregisterCallback = { callback ->
        unregisterCount.incrementAndGet()
        cm.unregisterNetworkCallback(callback)
      }
    )
    val snapshot = monitor.captureDefaultNetwork()

    val subscription = monitor.observeDefaultNetworkChanges(snapshot) { }
    subscription.close()
    subscription.close()
    subscription.close()

    assertEquals(1, unregisterCount.get())
    assertTrue(shadowOf(cm).networkCallbacks.isEmpty())
  }

  @Test
  fun `observeDefaultNetworkChanges surfaces structured failure when callback registration throws`() {
    val cm = connectivityManager()
    configureActiveNetwork(
      cm = cm,
      transports = listOf(NetworkCapabilities.TRANSPORT_WIFI),
      capabilities = listOf(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    )
    val rootCause = SecurityException("Caller missing network callback permission")
    val monitor = AndroidIcmpNetworkMonitor(
      connectivityManager = cm,
      registerCallback = { throw rootCause }
    )
    val snapshot = monitor.captureDefaultNetwork()

    val thrown = runCatching {
      monitor.observeDefaultNetworkChanges(snapshot) { }
    }.exceptionOrNull()

    assertTrue(thrown is IcmpNetworkMonitorException)
    val monitorError = thrown as IcmpNetworkMonitorException
    assertEquals("registerDefaultNetworkCallback", monitorError.operation)
    assertEquals(rootCause, monitorError.cause)
    assertTrue(monitorError.message.contains("registerDefaultNetworkCallback"))
    assertTrue(monitorError.message.contains("Caller missing network callback permission"))
  }
}
