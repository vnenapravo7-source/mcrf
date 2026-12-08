package org.mcrf.client

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.LinkProperties
import android.net.RouteInfo
import android.os.Build

/** Unknown network state never pretends that IPv6 is unavailable. */
object DirectDnsNetwork {
    fun ipv4Only(context:Context,physical:Network?=null):Boolean = try {
        val manager=context.getSystemService(ConnectivityManager::class.java)
        val network=physical?:DirectAccessCheck.physical(context)
        val caps=network?.let(manager::getNetworkCapabilities)
        val properties=network?.let(manager::getLinkProperties)
        PhysicalNetworkSelection.isPhysical(caps)&&properties!=null&&ipv4Only(properties)
    }catch(_:Exception){false}

    internal fun ipv4Only(properties: LinkProperties): Boolean = properties.routes.none { route ->
        (Build.VERSION.SDK_INT < 33 || route.type == RouteInfo.RTN_UNICAST) &&
            DirectDnsFamily.canRouteGlobalIpv6(route.destination.address, route.destination.prefixLength)
    }
}
