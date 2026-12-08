package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class ManualConnectionTest {
    private val uuid = "11111111-1111-4111-8111-111111111111"

    private fun ordinary(protocol: String, edit: JSONObject.() -> Unit = {}): ServerImport.Server {
        val draft = ManualConnection.draft(protocol)
        val options = ConnectionEdits.snapshot(draft).put("name", "Test connection")
        options.getJSONObject("outbound").put("server", "example.test").put("server_port", 8443).apply(edit)
        return ConnectionEdits.apply(draft, options)
    }

    @Test fun offeredProtocolsRoundTripThroughStandardImport() {
        for (protocol in ManualConnection.protocols.keys - "wireguard") {
            val profile = ordinary(protocol) {
                if (protocol in setOf("vless", "vmess", "tuic")) put("uuid", uuid)
                if (has("password")) put("password", " exact synthetic password ")
                if (has("method")) put("method", "aes-128-gcm")
            }
            val plan = ManualConnection.prepare(profile, ManualConnection.source(profile))
            val imported = plan.entries.single()
            assertEquals(protocol, imported.protocol)
            assertEquals("Test connection", imported.name)
            assertEquals("example.test", imported.host)
            assertEquals(8443, imported.port)
            assertEquals("mcrf", imported.routingRules)
            assertTrue(plan.subscriptions.isEmpty())
            val catalogue = ConnectionCatalogue("")
            assertEquals(1, catalogue.add(plan.manual))
            assertEquals(0, catalogue.add(plan.manual))
            assertEquals(imported.id, ConnectionCatalogue(catalogue.serialize()).entries().single().id)
        }
    }

    @Test fun invalidDraftAndMissingRequiredCredentialsDoNotReachImport() {
        val draft = ManualConnection.draft("vless")
        assertRejected { ConnectionEdits.apply(draft, ConnectionEdits.snapshot(draft)) }
        assertRejected { ManualConnection.source(ordinary("vless") { put("uuid", "1-1-1-1-1") }) }
        assertRejected { ManualConnection.source(ordinary("tuic") { put("uuid", uuid) }) }
        assertRejected { ManualConnection.source(ordinary("shadowsocks") { put("password", "synthetic") }) }
        assertRejected { ManualConnection.source(ordinary("http") { put("password", "synthetic") }) }
        assertRejected { ManualConnection.source(ordinary("socks") { put("server", "example.test?query") }) }
        assertRejected { ordinary("socks") { put("server_port", 65536) } }
    }

    @Test fun tlsAndExactCredentialSurviveRoundTrip() {
        val plain = ordinary("http")
        assertFalse(JSONObject(ManualConnection.source(plain)).has("tls"))
        val secure = ordinary("http") {
            getJSONObject("tls").put("enabled", true).put("server_name", "tls.example.test")
            put("username", "account").put("password", " synthetic ")
        }
        val result = ManualConnection.prepare(secure, ManualConnection.source(secure)).entries.single().outbound!!
        assertEquals("tls.example.test", result.getJSONObject("tls").getString("server_name"))
        assertEquals(" synthetic ", result.getString("password"))
    }

    @Test fun wireGuardUsesStandardEndpointAndProfileCodec() {
        val draft = ManualConnection.draft("wireguard")
        val options = ConnectionEdits.snapshot(draft).put("profileDns", JSONArray(listOf("192.0.2.53")))
        val endpoint = options.getJSONObject("endpoint")
        val privateKey = Base64.getEncoder().encodeToString(ByteArray(32) { 1 })
        val publicKey = Base64.getEncoder().encodeToString(ByteArray(32) { 2 })
        endpoint.put("private_key", privateKey).put("address", JSONArray(listOf("10.0.0.2/32")))
        endpoint.getJSONArray("peers").getJSONObject(0)
            .put("address", "2001:db8::1").put("port", 51820).put("public_key", publicKey)
            .put("allowed_ips", JSONArray(listOf("0.0.0.0/0")))
        val candidate = ConnectionEdits.apply(draft, options)
        val imported = ManualConnection.prepare(candidate, ManualConnection.source(candidate)).entries.single()
        assertEquals("wireguard", imported.protocol)
        assertEquals(51820, imported.port)
        assertEquals("2001:db8::1", imported.host)
        assertEquals(listOf("192.0.2.53"), imported.profileDns)
    }

    private fun assertRejected(action: () -> Any) {
        try {
            action()
            fail("Invalid manual connection accepted")
        } catch (_: IllegalArgumentException) {
        } catch (_: org.json.JSONException) {
        }
    }
}
