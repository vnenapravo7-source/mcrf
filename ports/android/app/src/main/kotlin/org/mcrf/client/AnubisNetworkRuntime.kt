package org.mcrf.client

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager

internal object AnubisNetworkRuntime {
    fun active(context: Context): Boolean = runCatching {
        val settings = AnubisNetworkStore.load(context)
        if (settings.mode == AnubisNetworkPolicy.Mode.ALWAYS) return true
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val network = DirectAccessCheck.physical(context) ?: return false
        val caps = manager.getNetworkCapabilities(network) ?: return false
        val transport = when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> AnubisNetworkPolicy.Transport.WIFI
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> AnubisNetworkPolicy.Transport.MOBILE
            else -> AnubisNetworkPolicy.Transport.OTHER
        }
        val ssid = if (settings.mode == AnubisNetworkPolicy.Mode.SELECTED_WIFI &&
            transport == AnubisNetworkPolicy.Transport.WIFI && BsWifiMonitor.locationAvailable(context)
        ) context.applicationContext.getSystemService(WifiManager::class.java)
            ?.connectionInfo?.ssid?.let(BsWifiMonitor::ssid) else null
        AnubisNetworkPolicy.active(settings.mode, AnubisNetworkPolicy.Network(transport, ssid), settings.ssids)
    }.getOrDefault(false)
}
