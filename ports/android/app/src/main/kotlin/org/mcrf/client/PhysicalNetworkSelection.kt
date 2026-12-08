package org.mcrf.client

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities

internal object PhysicalNetworkSelection {
    data class Candidate(val suspended: Boolean, val validated: Boolean, val transportPriority: Int)

    fun <T> choose(active: T?, candidates: Map<T, Candidate>, allowSuspended: Boolean = true): T? {
        val usable = candidates.filterValues { !it.suspended }
        val ready = if (allowSuspended && usable.isEmpty()) candidates else usable
        if (active != null && active in ready) return active
        return ready.maxByOrNull { (_, candidate) ->
            (if (candidate.validated) 100 else 0) + candidate.transportPriority
        }?.key
    }

    fun isPhysical(caps: NetworkCapabilities?): Boolean =
        caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)

    fun choose(manager: ConnectivityManager, networks: Iterable<Network>, allowSuspended: Boolean = true): Network? {
        val candidates = linkedMapOf<Network, Candidate>()
        for (network in networks) {
            val caps = manager.getNetworkCapabilities(network) ?: continue
            if (!isPhysical(caps)) continue
            val priority = when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> 20
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> 10
                else -> 0
            }
            candidates[network] = Candidate(
                !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED),
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED), priority
            )
        }
        return choose(manager.activeNetwork, candidates, allowSuspended)
    }
}
