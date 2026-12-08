package org.mcrf.client

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import org.json.JSONObject

/** Isolated service check: one app UID, documentation addresses, no peer socket. */
internal object ClientXrayServiceFixture {
    const val KEY = "mcrf_xray_service_fixture"
    const val RESOLVER = "192.0.2.53"
    private const val COMMIT = "e662c22ab1096883c4df200a0e8068a89da04df1"

    fun pin(input: JSONObject): ClientXrayPrimaryIdentity.Pin {
        require(input.keys().asSequence().toSet() == setOf("apkSha256", "sourceSha256", "abi"))
        return ClientXrayPrimaryIdentity.Pin(
            input.getString("apkSha256"), 1L, COMMIT, input.getString("sourceSha256"), setOf(input.getString("abi")),
        )
    }

    fun prepared() = ClientXrayPrimaryProjection.prepare(JSONObject("""{
        "mode":"vpn",
        "inbounds":[{"type":"tun","stack":"gvisor","address":["10.89.0.2/32","fd00:89::2/128"],
            "mtu":1400,"auto_route":true,"strict_route":true,"route_address":["0.0.0.0/0","::/0"],"dns_mode":"fakeip"}],
        "outbounds":[{"type":"vless","tag":"proxy","server":"192.0.2.1","server_port":443,
            "uuid":"00112233-4455-6677-8899-aabbccddeeff",
            "tls":{"enabled":true,"insecure":false,"server_name":"owned.example.test"}}],
        "route":{"final":"proxy","rules":[]},
        "dns":{"mode":"fakeip","outbound":"proxy","servers":["$RESOLVER"],"fakeIpv6":true}
    }"""), false)

    fun verify(isDefaultVpn: () -> Boolean) {
        for ((type, pool) in listOf(1 to "198.18.0.0/15", 28 to "2001:2::/48")) {
            check(isDefaultVpn()) { "XRAY_SERVICE_FIXTURE_DEFAULT_NETWORK" }
            val request = PacketDnsWire.query("service-fakedns.fixture.test", type, 32000 + type)
            DatagramSocket(null).use { socket ->
                socket.connect(InetSocketAddress(RESOLVER, 53))
                socket.soTimeout = 3_000
                check(isDefaultVpn()) { "XRAY_SERVICE_FIXTURE_DEFAULT_NETWORK" }
                socket.send(DatagramPacket(request, request.size))
                val response = DatagramPacket(ByteArray(512), 512)
                socket.receive(response)
                check(isDefaultVpn()) { "XRAY_SERVICE_FIXTURE_DEFAULT_NETWORK" }
                val answer = PacketDnsWire.addresses(request, response.data.copyOf(response.length)).single()
                val prefix = if (type == 1) 32 else 128
                val literal = requireNotNull(answer.hostAddress)
                check(ClientTunCidr.parse(pool).overlaps(ClientTunCidr.parse("$literal/$prefix"))) {
                    "XRAY_SERVICE_FIXTURE_DNS_POOL"
                }
            }
        }
    }
}
