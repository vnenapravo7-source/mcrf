package org.mcrf.client

/** Android can retain the network handle while assigning the new TUN interface. */
internal object VpnLinkHandover {
    fun fresh(previous:Map<Long,String?>, handle:Long, interfaceName:String?):Boolean =
        !interfaceName.isNullOrBlank() &&
            (!previous.containsKey(handle) || previous[handle]?.let {it!=interfaceName}==true)

    fun readyForProbe(previous: Map<Long, String?>, candidate: Long, active: Long?, interfaceName: String?): Boolean =
        candidate == active && fresh(previous, candidate, interfaceName)
}
