package org.mcrf.client

import android.net.InetAddresses
import org.mcrf.engine.spi.v1.Platform

/** Revalidates the native allowlist at the module boundary before journal persistence. */
internal object PacketNativeEvents {
    fun tcpQuery(payload:String):Platform.ConnectionQuery? {
        if(payload.length>111)return null
        val fields=payload.split('\t')
        if(fields.size!=4)return null
        val sourcePort=fields[1].toIntOrNull()?.takeIf {it in 1..65535}?:return null
        val destinationPort=fields[3].toIntOrNull()?.takeIf {it in 1..65535 && it!=53 && it!=853}?:return null
        return try {
            InetAddresses.parseNumericAddress(fields[0])
            InetAddresses.parseNumericAddress(fields[2])
            Platform.ConnectionQuery(6,fields[0],sourcePort,fields[2],destinationPort)
        } catch(_:IllegalArgumentException) { null }
    }

    fun message(code: String): String? = when (code) {
        "UDP_BIND_UPDATED" -> "UDP bind has been updated"
        "UDP_BIND_FAILED" -> "Unable to update UDP bind"
        "HANDSHAKE_INIT_SENT" -> "Sending handshake initiation"
        "HANDSHAKE_INIT_RECEIVED" -> "Received handshake initiation"
        "HANDSHAKE_RESPONSE_RECEIVED" -> "Received handshake response"
        "HANDSHAKE_TIMEOUT_RETRY" -> "Handshake timed out, retrying"
        "HANDSHAKE_TIMEOUT_GIVE_UP" -> "Handshake did not complete, giving up"
        "HANDSHAKE_SEND_FAILED" -> "Failed to send handshake message"
        "TUN_WRITE_FAILED" -> "Failed to write packets to TUN device"
        "TUN_READ_FAILED" -> "Failed to read packet from TUN device"
        else -> null
    }
}
