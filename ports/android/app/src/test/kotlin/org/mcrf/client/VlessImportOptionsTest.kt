package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.net.URLEncoder

class VlessImportOptionsTest {
    private val base = "vless://11111111-1111-4111-8111-111111111111@fixture.invalid:443"
    private fun read(query: String) = requireNotNull(ServerImport.read("$base?$query").single().outbound)

    @Test fun securitySpellingMatrixPreservesProtectionAcrossTransports() {
        for (transport in listOf("tcp", "ws", "grpc", "httpupgrade", "xhttp")) {
            for (security in listOf("none", "tls", "reality")) {
                for (spelling in listOf(security, security.uppercase(), security.replaceFirstChar { it.uppercase() })) {
                    val source = "security=$spelling&type=$transport&sni=fixture.invalid&pbk=fixture-public-key&sid=12&serviceName=fixture"
                    val outbound = read(source)
                    val tls = outbound.optJSONObject("tls")
                    if (security == "none") assertNull(tls) else {
                        assertTrue(requireNotNull(tls).getBoolean("enabled"))
                        assertEquals("fixture.invalid", tls.getString("server_name"))
                        assertEquals(security == "reality", tls.optJSONObject("reality")?.optBoolean("enabled") == true)
                    }
                    val xray = XrayConfig.fromSingBox(outbound)
                    assertEquals(security, xray.getJSONObject("streamSettings").getString("security"))
                }
            }
        }
    }

    @Test fun optionKeyCasePreservesProtectionTransportAndCredentials() {
        for (suffix in listOf("Security", "SECURITY", "sEcUrItY")) {
            val source = "$suffix=Reality&TyPe=GRPC&PBK=fixture-public-key&SID=12&ServerName=fixture.invalid&ServiceNAME=qa"
            val outbound = read(source)
            val tls = outbound.getJSONObject("tls")
            assertEquals("fixture.invalid", tls.getString("server_name"))
            assertEquals("fixture-public-key", tls.getJSONObject("reality").getString("public_key"))
            assertEquals("qa", outbound.getJSONObject("transport").getString("service_name"))
            assertEquals("reality", XrayConfig.fromSingBox(outbound).getJSONObject("streamSettings").getString("security"))
            assertTrue(runCatching { read("$source&security=none") }.isFailure)
        }
    }

    @Test fun unknownProtectionCannotBecomePlaintext() {
        for (security in listOf("", "realty", "xtls", "unknown", "tls%20", "%20tls")) {
            for (transport in listOf("tcp", "ws", "grpc", "httpupgrade", "xhttp")) {
                assertTrue(runCatching { read("security=$security&type=$transport") }.isFailure)
            }
        }
        assertNull(read("type=tcp").optJSONObject("tls"))
    }

    @Test fun xhttpExtraSurvivesImportAndXrayConversion() {
        val extra = JSONObject().put("noGRPCHeader", true).put("xPaddingBytes", "100-200")
            .put("xmux", JSONObject().put("maxConcurrency", "8-16"))
        val encoded = URLEncoder.encode(extra.toString(), "UTF-8")
        val outbound = read("security=tls&type=xhttp&mode=packet-up&extra=$encoded")
        val imported = outbound.getJSONObject("transport").getJSONObject("extra")
        assertEquals(extra.toString(), imported.toString())
        val xray = XrayConfig.fromSingBox(outbound).getJSONObject("streamSettings")
            .getJSONObject("xhttpSettings").getJSONObject("extra")
        assertEquals(extra.toString(), xray.toString())
        for (invalid in listOf("[]", "null", "invalid", "42")) {
            assertTrue(runCatching {
                read("type=xhttp&extra=" + URLEncoder.encode(invalid, "UTF-8"))
            }.isFailure)
        }
    }

    @Test fun httpUpgradeHostSurvivesNewImportAndSavedProfilesOnBothCores() {
        val query = "type=httpupgrade&security=tls&sni=tls.invalid&host=front.invalid&path=%2Fupgrade"
        val fresh = read(query)
        val freshTransport = fresh.getJSONObject("transport")
        assertEquals("front.invalid", freshTransport.getString("host"))
        assertEquals("tls.invalid", fresh.getJSONObject("tls").getString("server_name"))
        assertFalse(freshTransport.has("headers"))
        assertEquals("front.invalid", read(query.replace("httpupgrade", "ws"))
            .getJSONObject("transport").getJSONObject("headers").getString("Host"))

        for (legacyHeader in listOf("front.invalid", JSONArray().put("front.invalid"))) {
            val legacy = JSONObject(fresh.toString()).put("tag", "fixture")
            val transport = legacy.getJSONObject("transport")
            transport.remove("host")
            transport.put("headers", JSONObject().put("hOsT", legacyHeader).put("X-Profile", "value"))
            val original = legacy.toString()
            val source = JSONObject().put("outbounds", JSONArray().put(legacy))
            for (tun in listOf(false, true)) {
                val singBox = ProfileConfig.build(source.toString(), tun, 10808)
                    .getJSONArray("outbounds").getJSONObject(0).getJSONObject("transport")
                assertEquals("front.invalid", singBox.getString("host"))
                assertEquals("/upgrade", singBox.getString("path"))
                assertEquals("value", singBox.getJSONObject("headers").getString("X-Profile"))
                assertFalse(singBox.getJSONObject("headers").has("hOsT"))
            }
            val xray = XrayConfig.fromSingBox(legacy).getJSONObject("streamSettings").getJSONObject("httpupgradeSettings")
            assertEquals("front.invalid", xray.getString("host"))
            assertEquals("/upgrade", xray.getString("path"))
            assertEquals("value", xray.getJSONObject("headers").getString("X-Profile"))
            assertFalse(xray.getJSONObject("headers").has("hOsT"))
            assertEquals(original, legacy.toString())
        }
    }

    @Test fun httpUpgradeRejectsAmbiguousLegacyHost() {
        val outbound = read("type=httpupgrade&host=front.invalid")
        for (invalid in listOf("other.invalid", JSONArray(), JSONArray().put("front.invalid").put("other.invalid"))) {
            val transport = outbound.getJSONObject("transport")
            transport.put("headers", JSONObject().put("Host", invalid))
            assertTrue(runCatching { XrayConfig.fromSingBox(outbound) }.isFailure)
        }
    }

    @Test fun unsupportedVlessEncryptionCannotSilentlyBecomeNone() {
        for (transport in listOf("tcp", "ws", "grpc", "httpupgrade", "xhttp")) {
            for (none in listOf("", "&encryption=none", "&encryption=NONE")) {
                assertEquals("vless", read("type=$transport$none").getString("type"))
            }
            for (unsupported in listOf("", "mlkem768x25519plus", "custom")) {
                assertTrue(runCatching { read("type=$transport&encryption=$unsupported") }.isFailure)
            }
        }
    }
}
