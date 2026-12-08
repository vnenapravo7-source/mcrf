package org.mcrf.client

import org.json.JSONObject

/** SOCKS4 cannot carry UOT's reserved domain handshake. Do not resolve that
 * protocol marker with OS DNS or silently change the selected SOCKS version. */
internal object UdpOverTcpPolicy {
    const val SOCKS4_UNSUPPORTED="UDP over TCP не поддерживается с SOCKS4. Выберите SOCKS4a или SOCKS5, если сервер поддерживает этот режим."
    fun validateOutbound(outbound:JSONObject) {
        if(outbound.optString("type")!="socks"||outbound.optString("version","5")!="4")return
        val enabled=when(val value=outbound.opt("udp_over_tcp")){is Boolean->value;is JSONObject->value.optBoolean("enabled",false);else->false}
        require(!enabled){SOCKS4_UNSUPPORTED}
    }
    fun validate(config:JSONObject) {
        val outbounds=config.optJSONArray("outbounds")?:return
        repeat(outbounds.length()){outbounds.optJSONObject(it)?.let(::validateOutbound)}
    }
}
