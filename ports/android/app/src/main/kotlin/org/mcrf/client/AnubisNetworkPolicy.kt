package org.mcrf.client

/** Operational scope, independent of permission/setup visibility and VPN ownership. */
internal object AnubisNetworkPolicy {
    enum class Mode(val id:String,val title:String){
        ALWAYS("always","Всегда"),WIFI("wifi","Только на Wi-Fi"),
        SELECTED_WIFI("wifi-selected","Только на выбранных сетях Wi-Fi"),MOBILE("mobile","Только на мобильном интернете")
    }
    enum class Transport { NONE,WIFI,MOBILE,OTHER }
    data class Network(val transport:Transport,val ssid:String?=null)
    fun decode(value:String?)=Mode.entries.firstOrNull {it.id==value}?:Mode.ALWAYS
    fun active(mode:Mode,network:Network,selected:Set<String>):Boolean=when(mode){
        Mode.ALWAYS->true
        Mode.WIFI->network.transport==Transport.WIFI
        Mode.MOBILE->network.transport==Transport.MOBILE
        Mode.SELECTED_WIFI->network.transport==Transport.WIFI&&network.ssid!=null&&network.ssid in selected
    }
}
