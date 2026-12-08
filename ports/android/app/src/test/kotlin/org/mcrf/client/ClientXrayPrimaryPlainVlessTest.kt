package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ClientXrayPrimaryPlainVlessTest {
    private val id="11111111-2222-4333-8444-555555555555"
    private fun source(security:String="none"):JSONObject {
        val entry=ServerImport.read("vless://$id@192.0.2.80:443?security=$security&sni=proxy.example.test#fixture").single()
        assertEquals("vless",entry.protocol)
        assertNull(entry.configuration)
        return ServerImport.build(listOf(entry),entry.id,false,60,0,"Cloudflare")
    }
    private fun routing()=RouteRules.defaults().put("globalDns",DnsConfig.defaults().put("protocol","UDP"))
    private fun prepare(source:JSONObject,rules:JSONObject=routing())=requireNotNull(ClientXrayPrimaryRuntime.prepareSnapshot(
        source,rules,true,false,ClientTunSettings(mtu=1380,mixedEnabled=false),ClientBehaviorSettings(),OptionalCoreSettings(),CoreTuningSettings()))
    private fun selected(source:JSONObject):JSONObject {
        val tag=source.getJSONObject("route").getString("final")
        val outputs=source.getJSONArray("outbounds")
        return (0 until outputs.length()).map(outputs::getJSONObject).single {it.optString("tag")==tag}
    }

    @Test fun explicitPlainVlessUsesStandaloneFullGraphAndMcrfDnsAndRulesOnlyAtRuntime() {
        val source=source();val before=source.toString();val routing=routing()
        routing.getJSONArray("rules").put(JSONObject().put("id","owned").put("mode","addresses")
            .put("target","block").put("text","192.0.2.19"))
        val prepared=prepare(source,routing)
        assertTrue(prepared.usesFullProfile)
        val profile=JSONObject(prepared.profileJson)
        assertEquals("mcrf",profile.getString("routingMode"))
        val graph=profile.getJSONObject("fullProfile")
        val outbound=graph.getJSONArray("outbounds").getJSONObject(0)
        assertEquals("proxy",outbound.getString("tag"))
        val user=outbound.getJSONObject("settings").getJSONArray("vnext").getJSONObject(0).getJSONArray("users").getJSONObject(0)
        assertEquals(id,user.getString("id"))
        assertEquals("none",user.getString("encryption"))
        assertEquals("none",outbound.getJSONObject("streamSettings").getString("security"))
        assertFalse(graph.has("dns"))
        assertFalse(graph.has("routing"))
        val settings=JSONObject(prepared.settingsJson)
        val expectedDns=DnsConfig.build(routing.getJSONObject("globalDns"),"dns","bootstrap").getString("server")
        assertEquals(expectedDns,settings.getJSONArray("dns").getString(0))
        assertEquals("block",settings.getJSONArray("addressRules").getJSONObject(0).getString("target"))
        assertEquals(before,source.toString())
    }

    @Test fun tlsKeepsExistingProjectionAndNeverFallsBackToPlaintextOnTlsFailure() {
        val source=source("tls")
        val prepared=prepare(source)
        assertFalse(prepared.usesFullProfile)
        assertEquals("proxy.example.test",JSONObject(prepared.profileJson).getString("serverName"))
        selected(source).getJSONObject("tls").put("insecure",true)
        assertTrue(runCatching {prepare(source)}.isFailure)
    }

    @Test fun promotionNeverDropsOtherPeersCustomRoutesOrUnrecognizedOptions() {
        val multi=source();multi.getJSONArray("outbounds").put(JSONObject(selected(multi).toString()).put("tag","other").put("server","192.0.2.81"))
        assertTrue(runCatching {prepare(multi)}.isFailure)
        val custom=source();custom.getJSONObject("route").getJSONArray("rules")
            .put(JSONObject().put("domain_suffix",JSONArray().put("example.test")).put("outbound","direct"))
        assertTrue(runCatching {prepare(custom)}.isFailure)
        val options=source();selected(options).put("tcp_fast_open",true)
        assertTrue(runCatching {prepare(options)}.isFailure)
        val disabledTls=source();selected(disabledTls).put("tls",JSONObject().put("enabled",false).put("server_name","unexpected.test"))
        assertTrue(runCatching {prepare(disabledTls)}.isFailure)
    }
}
