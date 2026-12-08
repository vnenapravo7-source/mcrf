package org.mcrf.client

import android.os.Bundle
import java.util.Base64
import org.json.JSONObject

internal object OwnedExitChainProfiles {
    val packet = setOf("wg", "awg", "awg2", "awg3", "awg31")
    val udp = packet + setOf("hysteria", "hysteria2", "tuic")
    val regular = udp + setOf("trojan", "vless-tcp", "vless-ws", "vless-grpc", "vmess", "shadowsocks", "socks", "http", "anytls")

    fun link(protocol: String, host: String, port: Int, leg: String, arguments: Bundle): String {
        val name = "Owned-chain-$leg"
        val password = "mcrf-owned-chain-${leg.lowercase(java.util.Locale.ROOT)}"
        val uuid = "11111111-1111-4111-8111-111111111111"
        return when (protocol) {
            "wg", "awg", "awg2", "awg3", "awg31" -> {
                val privateKey = key(arguments, "privateKey$leg")
                val publicKey = key(arguments, "publicKey$leg")
                val subnet = if (leg == "A") 1 else 2
                val (version, parameters) = packetParameters(protocol, leg, arguments)
                WireGuardProfile.parse(
                    "[Interface]\nName=$name\nPrivateKey=$privateKey\nAddress=10.77.$subnet.2/32\n$parameters" +
                        "[Peer]\nPublicKey=$publicKey\nEndpoint=$host:$port\nAllowedIPs=0.0.0.0/0\n"
                ).also { parsed ->
                    check(parsed.version == version)
                }.link()
            }
            "trojan" -> "trojan://$password@$host:$port?allowInsecure=1#$name"
            "vless-tcp" -> "vless://$uuid@$host:$port#$name"
            "vless-ws" -> if (leg == "A") "vless://$uuid@$host:$port?type=ws&path=%2Fowned#$name"
                else "vless://$uuid@$host:$port?security=tls&type=ws&path=%2Fowned&allowInsecure=1#$name"
            "vless-grpc" -> "vless://$uuid@$host:$port?security=tls&type=grpc&serviceName=owned&allowInsecure=1#$name"
            "vmess" -> "vmess://" + Base64.getEncoder().encodeToString(JSONObject().put("v", "2")
                .put("ps", name).put("add", host).put("port", port).put("id", uuid).put("aid", 0)
                .put("scy", "auto").put("net", "tcp").toString().toByteArray(Charsets.UTF_8))
            "shadowsocks" -> "ss://YWVzLTEyOC1nY206bWNyZi1vd25lZC1zcw@$host:$port#$name"
            "socks", "http" -> "$protocol://$host:$port#$name"
            "anytls" -> "anytls://$password@$host:$port?security=tls&allowInsecure=1#$name"
            "hysteria" -> "hysteria://$password@$host:$port?insecure=1&upmbps=10&downmbps=10#$name"
            "hysteria2" -> "hysteria2://$password@$host:$port?insecure=1#$name"
            "tuic" -> "tuic://$uuid:$password@$host:$port?insecure=1#$name"
            else -> error("Unknown owned exit protocol")
        }
    }

    private fun packetParameters(protocol: String, leg: String, arguments: Bundle): Pair<WireGuardProfile.Version, String> {
        val awg1 = "Jc=4\nJmin=40\nJmax=70\nH1=110\nH2=120\nH3=130\nH4=140\n"
        return when (protocol) {
            "wg" -> WireGuardProfile.Version.WG to ""
            "awg" -> WireGuardProfile.Version.AWG_1 to awg1
            "awg2" -> WireGuardProfile.Version.AWG_2 to (awg1 + "S3=12\nS4=12\nI1=<b 0x01020304><r 8>\n")
            "awg3", "awg31" -> {
                val header = key(arguments, "headerProtectionKey$leg")
                val common = "Jc=4\nJmin=10\nJmax=50\nS1=55\nS2=42\nS3=40\nS4=12\nH1=1\nH2=2\nH3=3\nH4=4\n" +
                    "HeaderProtectionKey=$header\nContentPaddingAddition=10-100\n"
                if (protocol == "awg3") WireGuardProfile.Version.AWG_3 to common
                else WireGuardProfile.Version.AWG_3_1 to (common +
                    "RekeyAfterTime=100-120\nRekeyTimeout=3-7\nRejectAfterTime=150-180\nKeepaliveTimeout=5-15\n" +
                    "MaxHandshakeAttempts=15-20\nRandomTrailers=true\nDisableCookies=true\n")
            }
            else -> error("Unknown owned packet protocol")
        }
    }

    private fun key(arguments: Bundle, label: String): String {
        val key = requireNotNull(arguments.getString(label)) { "Missing owned key" }
        check(key.matches(Regex("[A-Za-z0-9+/]{43}=")) && Base64.getDecoder().decode(key).size == 32)
        return key
    }
}
