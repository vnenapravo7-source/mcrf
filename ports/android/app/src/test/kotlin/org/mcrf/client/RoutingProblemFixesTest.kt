package org.mcrf.client

import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class RoutingProblemFixesTest {
    private val country="ru\nyandex.ru\n192.0.2.0/24"
    @Test fun addsOnlyCountryRuleAndScopedDns(){
        val original=RouteRules.defaults()
        val result=RoutingProblemFixes.russiaYandexDns(original,country)
        assertEquals(0,original.getJSONArray("rules").length())
        val rule=result.getJSONArray("rules").getJSONObject(0)
        assertEquals(RouteRules.COUNTRY_DIRECT,rule.getString("builtinPreset"))
        assertEquals("direct",rule.getString("target"));assertTrue(rule.getBoolean("enabled"))
        assertEquals("Яндекс",rule.getJSONObject("dns").getString("provider"))
        assertEquals("DoH",rule.getJSONObject("dns").getString("protocol"))
        assertEquals(original.getJSONObject("globalDns").toString(),result.getJSONObject("globalDns").toString())
    }
    @Test fun repeatedApplyUpdatesExistingWithoutDuplicatingOrReplacingItsText(){
        val original=RouteRules.defaults()
        original.getJSONArray("rules").put(RouteRules.russiaDirect("yandex.ru").put("enabled",false))
        val first=RoutingProblemFixes.russiaYandexDns(original,country)
        val second=RoutingProblemFixes.russiaYandexDns(first,country)
        assertEquals(first.toString(),second.toString())
        assertEquals(1,second.getJSONArray("rules").length())
        assertEquals("yandex.ru",second.getJSONArray("rules").getJSONObject(0).getString("text"))
    }
    @Test fun unrelatedRulesGroupsAndAppPoliciesArePreserved(){
        val original=RouteRules.defaults().put("appMode","include").put("vpnApps",JSONArray(listOf("org.example.app")))
        val custom=JSONObject().put("id","custom").put("name","Custom").put("mode","addresses").put("text","example.org").put("target","proxy").put("enabled",true)
        original.getJSONArray("rules").put(custom)
        original.put("routingGroups",JSONObject().put("inactive",JSONObject().put("marker",42)))
        val result=RoutingProblemFixes.russiaYandexDns(original,country)
        assertEquals(custom.toString(),result.getJSONArray("rules").getJSONObject(0).toString())
        for(key in listOf("routingGroups","appMode","vpnApps","excludedApps","globalDns","defaultTarget"))
            assertEquals(key,original.get(key).toString(),result.get(key).toString())
    }
    @Test fun doesNotOverwriteUserRuleWithCollidingId(){
        val original=RouteRules.defaults()
        original.getJSONArray("rules").put(JSONObject().put("id",RouteRules.COUNTRY_DIRECT).put("text","example.org"))
        val before=original.toString()
        assertThrows(IllegalArgumentException::class.java){RoutingProblemFixes.russiaYandexDns(original,country)}
        assertEquals(before,original.toString())
    }
    @Test fun compilesYandexDnsForDomainsWithoutChangingProxyDns(){
        val state=RoutingProblemFixes.russiaYandexDns(RouteRules.defaults(),country)
        val config=JSONObject("""{"outbounds":[{"type":"direct","tag":"direct"},{"type":"socks","tag":"proxy","server":"127.0.0.1","server_port":1234}],"inbounds":[{"type":"tun","tag":"tun"}],"route":{"final":"proxy","rules":[]}}""")
        DnsConfig.applyGenerated(config,state.getJSONObject("globalDns"))
        val compiled=RouteRules.apply(config,state,true)
        val servers=compiled.getJSONObject("dns").getJSONArray("servers")
        val yandex=(0 until servers.length()).map(servers::getJSONObject).single {it.optString("server")=="77.88.8.8"}
        assertEquals("https",yandex.getString("type"));assertFalse(yandex.has("detour"))
        val rules=compiled.getJSONObject("dns").getJSONArray("rules")
        assertTrue((0 until rules.length()).map(rules::getJSONObject).any {it.optString("server")==yandex.getString("tag")&&it.toString().contains("yandex.ru")})
        assertTrue((0 until servers.length()).map(servers::getJSONObject).any {it.optString("server")=="1.1.1.1"})
    }
    @Test fun invalidKnownRuleDoesNotPartiallyMutateSettings(){
        val original=RouteRules.defaults()
        original.getJSONArray("rules").put(RouteRules.russiaDirect("app:org.example.app").put("mode","apps"))
        val before=original.toString()
        assertThrows(IllegalArgumentException::class.java){RoutingProblemFixes.russiaYandexDns(original,country)}
        assertEquals(before,original.toString())
    }
}
