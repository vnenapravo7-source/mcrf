package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SingBoxLargeRuleSetsTest {
    @Test fun largeHappAsIsSharesDomainSourceAndRetainsFirstMatchBoundaries() {
        val domains = JSONArray()
        val ips = JSONArray()
        repeat(82_003) { i -> domains.put((if (i % 2 == 0) "full:" else "") + "host$i.example.test") }
        repeat(89_999) { i -> ips.put("10.${24 + i / 65_536}.${i / 256 % 256}.${i % 256}/32") }
        ips.put("198.51.100.77/32")
        val settings = RouteRules.defaults().put("defaultTarget", "direct")
            .put("geoData", GeoDataConfig.fromProvider(JSONObject().put("DomainStrategy", "AsIs")
                .put("ProxySites", domains).put("ProxyIp", ips).put("BlockIp", JSONArray().put("198.51.100.78/32"))
                .put("DirectIp", JSONArray().put("192.0.2.1/32"))))
            .put("advancedDns", AdvancedDnsConfig.defaults().put("enabled", true).put("remoteNoAAAA", true))
        val source = JSONObject("""{
          "inbounds":[{"type":"tun","tag":"tun"}],
          "outbounds":[{"type":"direct","tag":"direct"},{"type":"socks","tag":"proxy","server":"127.0.0.1","server_port":1080}],
          "route":{"final":"proxy","rules":[],"rule_set":[{"type":"local","format":"source","tag":"existing","path":"/private/existing.json"}]}
        }""")
        val input = ClientPrimarySelection.envelope(RouteRules.apply(source, settings, true), true, false)
        assertTrue(SingBoxLargeRuleSets.oversized(input))
        val files = linkedMapOf<String, JSONObject>()
        val output = SingBoxLargeRuleSets.compact(input) { index, bytes ->
            "/private/rules-$index.json".also { files[it] = JSONObject(bytes.toString(Charsets.UTF_8)) }
        }
        assertFalse(SingBoxLargeRuleSets.oversized(output))
        assertEquals(2, files.size)

        val config = JSONObject(output).getJSONObject("config")
        val route = config.getJSONObject("route")
        assertEquals("direct", route.getString("final"))
        val definitions = route.getJSONArray("rule_set").objects().associateBy { it.getString("tag") }
        assertEquals("/private/existing.json", definitions.getValue("existing").getString("path"))
        fun payload(row: JSONObject): JSONObject {
            val tag = row.getJSONArray("rule_set").getString(0)
            val definition = definitions.getValue(tag)
            assertEquals("local", definition.getString("type"))
            assertEquals("source", definition.getString("format"))
            val document = files.getValue(definition.getString("path"))
            assertEquals(3, document.getInt("version"))
            return document.getJSONArray("rules").getJSONObject(0)
        }

        val rules = route.getJSONArray("rules").objects()
        assertEquals(listOf("sniff", "hijack-dns", "reject", "route", "route", "route"), rules.map { it.getString("action") })
        fun guarded(row: JSONObject): JSONObject {
            assertEquals("logical", row.getString("type"))
            assertEquals("and", row.getString("mode"))
            val clauses = row.getJSONArray("rules")
            val guard = clauses.getJSONObject(0)
            assertTrue(HappRouteDomainPolicy.isAddressTypeGuard(guard))
            assertFalse(guard.has("invert"))
            return clauses.getJSONObject(1)
        }
        assertEquals("198.51.100.78/32", guarded(rules[2]).getJSONArray("ip_cidr").getString(0))
        assertEquals("proxy", rules[3].getString("outbound"))
        val domainMatches = payload(rules[3])
        assertEquals(41_002, domainMatches.getJSONArray("domain").length())
        assertEquals("host82002.example.test", domainMatches.getJSONArray("domain").getString(41_001))
        assertEquals(41_001, domainMatches.getJSONArray("domain_suffix").length())
        assertEquals("host82001.example.test", domainMatches.getJSONArray("domain_suffix").getString(41_000))
        assertEquals("proxy", rules[4].getString("outbound"))
        val ipMatches = payload(guarded(rules[4])).getJSONArray("ip_cidr")
        assertEquals(90_000, ipMatches.length())
        assertEquals("198.51.100.77/32", ipMatches.getString(89_999))
        assertEquals("direct", rules[5].getString("outbound"))
        assertEquals("192.0.2.1/32", guarded(rules[5]).getJSONArray("ip_cidr").getString(0))

        val dns = config.getJSONObject("dns").getJSONArray("rules").objects()
        assertEquals("predefined", dns[0].getString("action"))
        assertEquals("AAAA", dns[0].getJSONArray("query_type").getString(0))
        assertEquals("NOERROR", dns[0].getString("rcode"))
        assertEquals("mcrf-dns-remote", dns[1].getString("server"))
        assertEquals(rules[3].getJSONArray("rule_set").getString(0), dns[0].getJSONArray("rule_set").getString(0))
        assertEquals(rules[3].getJSONArray("rule_set").getString(0), dns[1].getJSONArray("rule_set").getString(0))
    }

    @Test fun smallSettingsStayByteIdenticalAndOversizedUnrecognizedFieldsFailClosed() {
        val small = """ {"schema":1,"mode":"proxy","metered":false,"config":{"route":{"rules":[]}}} """
        assertEquals(small, SingBoxLargeRuleSets.compact(small) { _, _ -> error("unexpected source write") })
        val unsupported = JSONObject(small)
        unsupported.getJSONObject("config").put("unrelated", "⭑".repeat(SingBoxLargeRuleSets.ENVELOPE_LIMIT / 3))
        val result = runCatching { SingBoxLargeRuleSets.compact(unsupported.toString()) { _, _ -> error("unexpected source write") } }
        assertEquals("PRIMARY_CORE_CONFIG_SIZE", result.exceptionOrNull()?.message)
    }

    private fun JSONArray.objects() = (0 until length()).map(::getJSONObject)
}
