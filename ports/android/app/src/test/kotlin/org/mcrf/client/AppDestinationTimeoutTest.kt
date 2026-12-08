package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AppDestinationTimeoutTest {
    private val app = "org.example.client"

    private fun base() = JSONObject("""{
        "outbounds":[{"type":"direct","tag":"direct"},{"type":"socks","tag":"proxy","server":"127.0.0.1","server_port":1234}],
        "inbounds":[{"type":"tun","tag":"tun-in","stack":"gvisor"}],
        "route":{"final":"proxy","rules":[]}
    }""")

    private fun rule(destination: String = "192.0.2.1") = JSONObject()
        .put("id", "timeout").put("name", "Timeout").put("text", "app:$app\n$destination")
        .put("mode", "in-apps").put("target", "block").put(AppDestinationTimeout.KEY, true)

    private fun state(vararg rules: JSONObject) = RouteRules.defaults().put("rules", JSONArray(rules.toList()))
    private fun rules(config: JSONObject) = config.getJSONObject("route").getJSONArray("rules")

    @Test fun directRestFollowsSpecificRulesAndPrecedesTheGlobalFallback() {
        val specific = JSONObject().put("id","specific").put("name","Specific").put("text","203.0.113.3")
            .put("target","proxy").put("mode","addresses")
        val timeout = rule().put(AppDestinationTimeout.DIRECT_REST,true)
        val output = rules(RouteRules.apply(base(),state(specific,timeout).put("defaultTarget","block"),true))
        val fallback = output.getJSONObject(output.length()-2)
        assertEquals("direct",fallback.getString("outbound"))
        assertEquals(app,fallback.getJSONArray("rules").getJSONObject(0).getJSONArray("package_name").getString(0))
        assertEquals("reject",output.getJSONObject(output.length()-1).getString("action"))
        val without = rules(RouteRules.apply(base(),state(specific,timeout.put(AppDestinationTimeout.DIRECT_REST,false))
            .put("defaultTarget","block"),true))
        assertEquals(output.length()-1,without.length())
    }

    @Test fun scopeIsAnIntersectionAndDropsBeforeSniffWithoutChangingOtherRouteDecisions() {
        val other = JSONObject().put("id", "other").put("name", "Other")
            .put("text", "203.0.113.3").put("target", "direct").put("mode", "addresses")
        val before = rules(RouteRules.apply(base(), state(other), true))
        val after = rules(RouteRules.apply(base(), state(other, rule()), true))
        assertEquals(before.length()+1, after.length())
        for (index in 0 until before.length()) {
            assertEquals(before.getJSONObject(index).toString(), after.getJSONObject(index+1).toString())
        }
        val drop = after.getJSONObject(0)
        assertEquals("reject", drop.getString("action"))
        assertEquals("drop", drop.getString("method"))
        assertEquals("and", drop.getString("mode"))
        val clauses = drop.getJSONArray("rules")
        val intersection = clauses.getJSONObject(0)
        assertEquals("and", intersection.getString("mode"))
        val appAndDestination = intersection.getJSONArray("rules")
        assertEquals("192.0.2.1/32", appAndDestination.getJSONObject(0).getJSONArray("ip_cidr").getString(0))
        assertEquals(app, appAndDestination.getJSONObject(1).getJSONArray("package_name").getString(0))
        assertEquals("tun-in", clauses.getJSONObject(1).getJSONArray("inbound").getString(0))
        assertEquals("[\"tcp\",\"udp\"]", clauses.getJSONObject(1).getJSONArray("network").toString())
        assertEquals(53, clauses.getJSONObject(2).getJSONArray("port").getInt(0))
        assertTrue(clauses.getJSONObject(2).getBoolean("invert"))
        assertTrue(clauses.getJSONObject(3).getBoolean("invert"))
    }

    @Test fun sharedUidGuardMatchesAnyUnselectedPackageAndNeverMatchesASelectedOne() {
        val selected = listOf(app, "$app.lite", "org.example.Other_7")
        val expression = Regex(AppDestinationTimeout.unselectedPackages(selected))
        assertTrue(selected.none(expression::matches))
        assertTrue(listOf("org.example", "org.example.other_7", "${app}x", "$app.lite.extra", "com.example.client")
            .all(expression::matches))
    }

    @Test fun domainDropPrecedesFakeIpAndIsScopedToSelectedApps() {
        val timeout = rule("timeout.example")
        assertThrows(IllegalArgumentException::class.java) { RouteRules.apply(base(), state(timeout), true) }
        val dns = AdvancedDnsConfig.defaults().put("enabled", true).put("fakeIp", true)
        val baseline = RouteRules.apply(base(), state().put("advancedDns", dns), true)
        val configured = RouteRules.apply(base(), state(timeout).put("advancedDns", dns), true)
        val dnsRules = configured.getJSONObject("dns").getJSONArray("rules")
        val originalDns = baseline.getJSONObject("dns").getJSONArray("rules")
        val drop = dnsRules.getJSONObject(0)
        assertEquals("reject", drop.getString("action"))
        assertEquals("drop", drop.getString("method"))
        val clauses = drop.getJSONArray("rules")
        assertEquals("timeout.example", clauses.getJSONObject(0).getJSONArray("domain_suffix").getString(0))
        val owner = clauses.getJSONObject(1).getJSONArray("rules")
        assertEquals(app, owner.getJSONObject(0).getJSONArray("package_name").getString(0))
        assertTrue(owner.getJSONObject(1).getBoolean("invert"))
        assertEquals("tun-in", clauses.getJSONObject(2).getJSONArray("inbound").getString(0))
        val cacheGuard = dnsRules.getJSONObject(1)
        assertEquals("route-options", cacheGuard.getString("action"))
        assertTrue(cacheGuard.getBoolean("disable_cache"))
        assertEquals(0, cacheGuard.getInt("rewrite_ttl"))
        assertEquals("timeout.example", cacheGuard.getJSONArray("rules").getJSONObject(0).getJSONArray("domain_suffix").getString(0))
        repeat(originalDns.length()) { index ->
            assertEquals(originalDns.getJSONObject(index).toString(), dnsRules.getJSONObject(index + 2).toString())
        }
        assertEquals("hijack-dns", rules(configured).getJSONObject(0).getString("action"))
        assertTrue(rules(configured).getJSONObject(1).toString().contains("timeout.example"))
    }

    @Test fun ipOnlyDoesNotDropUnrelatedDnsQueries() {
        val baseline = RouteRules.apply(base(), state(), true)
        val configured = RouteRules.apply(base(), state(rule()), true)
        assertEquals(baseline.optJSONObject("dns")?.toString(), configured.optJSONObject("dns")?.toString())
    }

    @Test fun servicePresetAndAppRemainOneRule() {
        val id = "d33d35e0d0355ba3"
        val timeout = rule("").put("presetIds", JSONArray().put(id))
        val state = state(timeout).put("advancedDns", AdvancedDnsConfig.defaults().put("enabled", true).put("fakeIp", true))
        RoutingStore.validate(state)
        val config = RouteRules.apply(base(), state, true, mapOf(id to "/fixture/preset.srs"))
        val drop = rules(config).getJSONObject(1)
        assertEquals("drop", drop.getString("method"))
        assertTrue(drop.toString().contains(PresetRules.tag(id)))
        assertTrue(drop.toString().contains(app))
    }

    @Test fun unsupportedBackendAndIncompleteConditionsAreRejectedRatherThanExpanded() {
        assertThrows(IllegalArgumentException::class.java) { RouteRules.apply(base(), state(rule()), false) }
        assertThrows(IllegalArgumentException::class.java) { RouteRules.apply(base(), state(rule()), true, nativeBs=true) }
        assertThrows(IllegalArgumentException::class.java) { RoutingStore.validate(state(rule(""))) }
        assertThrows(IllegalArgumentException::class.java) { RoutingStore.validate(state(rule().put("mode", "any"))) }
        val excluded = state(rule()).put("excludedApps", JSONArray().put(app))
        assertThrows(IllegalArgumentException::class.java) { RouteRules.apply(base(), excluded, true) }
        val disabled = rules(RouteRules.apply(base(), state(rule().put("enabled", false)), false))
        assertFalse(disabled.toString().contains("drop"))
    }
}
