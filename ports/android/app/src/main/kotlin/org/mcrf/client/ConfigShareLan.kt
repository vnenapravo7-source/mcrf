package org.mcrf.client

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.RouteInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.ext.SdkExtensions
import java.net.Inet4Address
import java.net.InetAddress
import java.nio.ByteBuffer

/** Config sharing uses only a directly connected private IPv4 Wi-Fi or Ethernet link. */
internal object ConfigShareLan {
    data class Link(val network: Network, val address: Inet4Address)

    fun discoveryRequest(): NetworkRequest = NetworkRequest.Builder()
        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
        .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        .build()

    @Suppress("DEPRECATION")
    fun listenOn(connectivity: ConnectivityManager): Link? {
        val active = connectivity.activeNetwork
        return connectivity.allNetworks.sortedBy { it != active }.firstNotNullOfOrNull { network ->
            properties(connectivity, network)?.linkAddresses?.firstNotNullOfOrNull { link ->
                val address = link.address as? Inet4Address
                address?.takeIf { it.isSiteLocalAddress && link.prefixLength in 1..31 }?.let { Link(network, it) }
            }
        }
    }

    @Suppress("DEPRECATION")
    fun connectOn(connectivity: ConnectivityManager, peer: InetAddress, discoveredOn: Network?): Link? {
        val networks = if (discoveredOn != null) listOf(discoveredOn) else connectivity.allNetworks.toList()
        // Older NSD does not report the discovery network. Refuse an ambiguous source.
        return networks.mapNotNull { network ->
            val properties = properties(connectivity, network) ?: return@mapNotNull null
            if (!hasDirectRoute(properties, peer)) return@mapNotNull null
            properties.linkAddresses.firstNotNullOfOrNull { link ->
                val address = link.address as? Inet4Address
                address?.takeIf { isOnLink(it, link.prefixLength, peer) }?.let { Link(network, it) }
            }
        }.singleOrNull()
    }

    fun accepts(connectivity: ConnectivityManager, link: Link, peer: InetAddress): Boolean {
        val properties = properties(connectivity, link.network) ?: return false
        return properties.linkAddresses.any { it.address == link.address && isOnLink(link.address, it.prefixLength, peer) } &&
            hasDirectRoute(properties, peer)
    }

    @Suppress("DEPRECATION")
    fun discoveryLock(context: Context, connectivity: ConnectivityManager): WifiManager.MulticastLock? {
        val needsLock = Build.VERSION.SDK_INT < 33 ||
            (Build.VERSION.SDK_INT == 33 && SdkExtensions.getExtensionVersion(Build.VERSION_CODES.TIRAMISU) < 7)
        if (!needsLock || connectivity.allNetworks.none {
                connectivity.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true &&
                    properties(connectivity, it) != null
            }) return null
        val wifi = context.applicationContext.getSystemService(WifiManager::class.java) ?: return null
        return wifi.createMulticastLock("MCRF config share").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun properties(connectivity: ConnectivityManager, network: Network): LinkProperties? {
        val caps = connectivity.getNetworkCapabilities(network) ?: return null
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
            !(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
        ) return null
        return connectivity.getLinkProperties(network)
    }

    private fun hasDirectRoute(properties: LinkProperties, peer: InetAddress): Boolean {
        val interfaceName = properties.interfaceName ?: return false
        val routes = properties.routes.filter { it.matches(peer) }
        val prefix = routes.maxOfOrNull { it.destination.prefixLength } ?: return false
        return prefix > 0 && routes.filter { it.destination.prefixLength == prefix }.all {
            it.`interface` == interfaceName && !it.hasGateway() &&
                (Build.VERSION.SDK_INT < 33 || it.type == RouteInfo.RTN_UNICAST)
        }
    }

    fun isOnLink(source: InetAddress, prefix: Int, peer: InetAddress): Boolean {
        if (source !is Inet4Address || !source.isSiteLocalAddress ||
            peer !is Inet4Address || !peer.isSiteLocalAddress || peer == source || prefix !in 1..31
        ) return false
        val mask = -1 shl (32 - prefix)
        val local = ByteBuffer.wrap(source.address).int
        val remote = ByteBuffer.wrap(peer.address).int
        if ((local and mask) != (remote and mask)) return false
        val host = remote and mask.inv()
        return prefix == 31 || (host != 0 && host != mask.inv())
    }
}
