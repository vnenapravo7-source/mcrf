package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class StrictProxyDnsTest {
    private fun profile()=JSONObject("""
        {"outbounds":[{"type":"direct","tag":"direct"},
          {"type":"socks","tag":"proxy","server":"proxy.example","server_port":1080,"domain_resolver":"legacy"},
          {"type":"socks","tag":"alternate","server":"alternate.example","server_port":1080}],
         "inbounds":[{"type":"tun","tag":"tun"}],
         "dns":{"servers":[{"type":"local","tag":"legacy"}],"final":"legacy"},
         "route":{"final":"proxy","rules":[]}}
    """)
    private fun system()=JSONObject().put("provider","Системный").put("protocol","Системный")
    private fun server(dns:JSONObject,tag:String):JSONObject {
        val rows=dns.getJSONArray("servers")
        return (0 until rows.length()).map(rows::getJSONObject).single {it.getString("tag")==tag}
    }
    private fun compile(source:JSONObject,state:JSONObject,strict:Boolean=true,nativeBs:Boolean=false)=
        RouteRules.apply(source,state,true,nativeBs=nativeBs,dnsViaProxy=strict)

    @Test fun legacyPreferencesDefaultOffAndExplicitOptInRoundTrips() {
        assertFalse(ClientBehaviorSettings.fromJson(JSONObject()).dnsViaProxy)
        assertTrue(ClientBehaviorSettings.fromJson(ClientBehaviorSettings(dnsViaProxy=true).json()).dnsViaProxy)
    }

    @Test fun nativeAndSingBoxSelectProxyAndKeepSystemForBootstrap() {
        for(native in listOf(false,true)){
            val source=profile()
            val state=RouteRules.defaults().put("globalDns",system())
            val before=state.toString()
            val compiled=compile(source,state,nativeBs=native)
            val dns=compiled.getJSONObject("dns")
            assertEquals("mcrf-dns-remote",dns.getString("final"))
            val remote=server(dns,"mcrf-dns-remote")
            assertEquals("proxy",remote.getString("detour"))
            assertEquals("https",remote.getString("type"))
            assertEquals("1.1.1.1",remote.getString("server"))
            assertEquals("local",server(dns,"mcrf-dns-local").getString("type"))
            val proxy=compiled.getJSONArray("outbounds").getJSONObject(1)
            assertEquals("mcrf-dns-local",proxy.getJSONObject("domain_resolver").getString("server"))
            assertEquals(before,state.toString())
            assertEquals("legacy",source.getJSONObject("dns").getString("final"))
            assertEquals("legacy",compile(source,state,strict=false).getJSONObject("dns").getString("final"))
        }
    }

    @Test fun earlierServerProxyRuleWinsOverDirectAndUsesItsOwnEgress() {
        val source=profile()
        source.getJSONObject("route").put("rules",JSONArray("""
            [{"domain":["proxied.example"],"outbound":"alternate"},
             {"domain_suffix":["example"],"outbound":"direct"}]
        """))
        val state=RouteRules.defaults().put("globalDns",DnsConfig.defaults().put("provider","Quad9"))
        val dns=compile(source,state).getJSONObject("dns")
        val rules=dns.getJSONArray("rules")
        val alternate=server(dns,rules.getJSONObject(0).getString("server"))
        assertEquals("alternate",alternate.getString("detour"))
        assertEquals("9.9.9.9",alternate.getString("server"))
        assertEquals("mcrf-dns-direct",rules.getJSONObject(1).getString("server"))
    }

    @Test fun conditionalProfileActionsCannotSuppressStrictDnsInterception() {
        val source = profile()
        val conditionalRules = JSONArray("""
            [{"port":853,"action":"sniff"},
             {"inbound":["other"],"protocol":"dns","action":"hijack-dns"}]
        """)
        source.getJSONObject("route").put("rules", conditionalRules)
        val state = RouteRules.defaults().put("defaultTarget", "direct")
        for (native in listOf(false, true)) {
            val route = compile(source, state, nativeBs = native).getJSONObject("route")
            val rules = route.getJSONArray("rules")
            val portGuard = rules.getJSONObject(0)
            assertEquals(2, portGuard.length())
            assertEquals("hijack-dns", portGuard.getString("action"))
            assertEquals(53, portGuard.getInt("port"))
            val sniff = rules.getJSONObject(1)
            assertEquals(1, sniff.length())
            assertEquals("sniff", sniff.getString("action"))
            if (!native) {
                val protocolGuard = rules.getJSONObject(2)
                assertEquals("hijack-dns", protocolGuard.getString("action"))
                assertEquals("dns", protocolGuard.getString("protocol"))
            }
            assertEquals("direct", route.getString("final"))

            val ordinary = compile(source, state, strict = false, nativeBs = native)
                .getJSONObject("route").getJSONArray("rules")
            assertEquals(853, ordinary.getJSONObject(0).getInt("port"))
            assertEquals("other", ordinary.getJSONObject(1).getJSONArray("inbound").getString(0))
        }
    }

    @Test fun uncertainIpProxyRuleCannotSendLaterDirectDnsToSystem() {
        val source=profile()
        source.getJSONObject("route").put("rules",JSONArray("""
            [{"ip_cidr":["192.0.2.0/24"],"outbound":"proxy"},
             {"domain_suffix":["example"],"outbound":"direct"}]
        """))
        val dns=compile(source,RouteRules.defaults().put("defaultTarget","direct")).getJSONObject("dns")
        assertEquals("mcrf-dns-remote",dns.getString("final"))
        assertEquals(1,dns.getJSONArray("rules").length())
    }

    @Test fun allDirectPolicyUsesConfiguredDirectDns() {
        val state=RouteRules.defaults().put("defaultTarget","direct")
        val dns=compile(profile(),state).getJSONObject("dns")
        assertEquals("mcrf-dns-direct",dns.getString("final"))
        assertEquals("local",server(dns,"mcrf-dns-direct").getString("type"))
    }

    @Test fun explicitSystemResolverForProxyUsesEffectiveGlobalResolver() {
        val state=RouteRules.defaults().put("globalDns",DnsConfig.defaults().put("provider","Quad9"))
        state.getJSONArray("rules").put(JSONObject().put("id","rule").put("name","Example")
            .put("text","DOMAIN,owned.example").put("target","proxy").put("mode","addresses").put("dns",system()))
        val dns=compile(profile(),state).getJSONObject("dns")
        val tag=dns.getJSONArray("rules").getJSONObject(0).getString("server")
        assertEquals("dns-list-rule",tag)
        assertEquals("proxy",server(dns,tag).getString("detour"))
        assertEquals("9.9.9.9",server(dns,tag).getString("server"))
    }

    @Test fun disablingStrictDnsRestoresSavedFakeIpPolicy() {
        val state=RouteRules.defaults().put("advancedDns",AdvancedDnsConfig.defaults()
            .put("enabled",true).put("fakeIp",true))
        val source=profile()
        source.remove("dns")
        val before=state.toString()
        val strict=compile(source,state).getJSONObject("dns").getJSONArray("servers")
        assertFalse((0 until strict.length()).any {strict.getJSONObject(it).getString("type")=="fakeip"})
        val ordinary=compile(source,state,strict=false).getJSONObject("dns")
        assertEquals("fakeip",server(ordinary,"mcrf-dns-fake").getString("type"))
        assertEquals(before,state.toString())
    }

    @Test fun parserRejectsSelectorThatCanSilentlySwitchToDirect() {
        val source=profile()
        source.getJSONArray("outbounds").put(JSONObject("""
            {"type":"selector","tag":"auto","outbounds":["proxy","direct"],"default":"proxy"}
        """))
        source.getJSONObject("route").put("final","auto")
        assertThrows(IllegalArgumentException::class.java){compile(source,RouteRules.defaults())}
    }

    @Test fun customResolverBootstrapsLocallyAndVerifiesOriginalTlsName() {
        val state=RouteRules.defaults().put("globalDns",JSONObject()
            .put("provider","Свой").put("protocol","DoH").put("custom","https://dns.example:8443/lookup"))
        val dns=compile(profile(),state).getJSONObject("dns")
        val remote=server(dns,dns.getString("final"))
        assertEquals("proxy",remote.getString("detour"))
        assertEquals("dns.example",remote.getJSONObject("tls").getString("server_name"))
        assertEquals("mcrf-dns-local",remote.getString("domain_resolver"))
        assertEquals(8443,remote.getInt("server_port"))
        assertEquals("/lookup",remote.getString("path"))
    }
}
