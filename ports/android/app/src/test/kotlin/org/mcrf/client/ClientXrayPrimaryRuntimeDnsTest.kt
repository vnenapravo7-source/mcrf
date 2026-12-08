package org.mcrf.client

import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class ClientXrayPrimaryRuntimeDnsTest {
    private val entry=ServerImport.read("vless://11111111-2222-4333-8444-555555555555@192.0.2.80:443?security=tls&sni=proxy.example.test#owned").single()
    private val source=ServerImport.build(listOf(entry),entry.id,false,60,0,"Cloudflare")

    private fun prepare(resolver:JSONObject,includeSource:Boolean=true,advanced:JSONObject?=null,
                        strict:Boolean=false)=ClientXrayPrimaryRuntime.prepareSnapshot(
        source.takeIf {includeSource},RouteRules.defaults().put("globalDns",resolver).apply {
            if(advanced!=null)put("advancedDns",advanced)
        },true,false,
        ClientTunSettings(mtu=1380,mixedEnabled=false),ClientBehaviorSettings(dnsViaProxy=strict),OptionalCoreSettings(),CoreTuningSettings())

    @Test fun selectingEngineBeforeImportDoesNotRequireAProfileDnsPlan() {
        assertNull(prepare(DnsConfig.defaults(),includeSource=false))
    }

    @Test fun xrayAcceptsAndroidDirectExceptionsAndKeepsEngineRulesFailClosed() {
        val routing=RouteRules.defaults().put("excludedApps",JSONArray(listOf("org.example.direct")))
        assertTrue(ClientXrayPrimaryRuntime.supportsRoutingPolicy(routing))
        assertEquals(listOf("org.example.direct"),ClientXrayPrimaryRuntime.androidAppScope(routing).direct)
        assertNotNull(ClientXrayPrimaryRuntime.prepareSnapshot(source,routing,true,false,
            ClientTunSettings(mtu=1380,mixedEnabled=false),ClientBehaviorSettings(),OptionalCoreSettings(),CoreTuningSettings()))

        routing.put("vpnApps",JSONArray(listOf("org.example.forced")))
        assertTrue(ClientXrayPrimaryRuntime.supportsRoutingPolicy(routing))
        assertTrue(ClientXrayPrimaryRuntime.androidAppScope(routing).selected.isEmpty())
        routing.remove("vpnApps")
        routing.put("appMode","include")
        assertFalse(ClientXrayPrimaryRuntime.supportsRoutingPolicy(routing))
        routing.put("appMode","all")
        routing.getJSONArray("rules").put(RouteRules.russiaDirect("geosite:ru"))
        assertFalse(ClientXrayPrimaryRuntime.supportsRoutingPolicy(routing))
    }

    @Test fun xrayCanPrepareSelectedAppScopeWithoutSilentlyReadmittingDirectApps() {
        val routing=RouteRules.defaults().put("appMode","include")
            .put("vpnApps",JSONArray(listOf("org.example.tunneled","org.example.direct")))
            .put("excludedApps",JSONArray(listOf("org.example.direct")))
        val scope=ClientXrayPrimaryRuntime.androidAppScope(routing)
        assertEquals(listOf("org.example.tunneled"),scope.selected)
        assertEquals(listOf("org.example.direct"),scope.direct)
        assertTrue(ClientXrayPrimaryRuntime.supportsRoutingPolicy(routing))
        assertNotNull(ClientXrayPrimaryRuntime.prepareSnapshot(source,routing,true,false,
            ClientTunSettings(mtu=1380,mixedEnabled=false),ClientBehaviorSettings(),OptionalCoreSettings(),CoreTuningSettings()))

        routing.put("vpnApps",JSONArray(listOf("org.example.direct")))
        assertFalse(ClientXrayPrimaryRuntime.supportsRoutingPolicy(routing))
    }

    @Test fun xrayRejectsBindingBeforeRoutingMetadataIsRemoved() {
        val routing=RouteRules.defaults().put(RoutingConnectionBinding.KEY,JSONObject().put("enabled",true))
        assertFalse(ClientXrayPrimaryRuntime.supportsRoutingPolicy(routing))
        assertThrows(IllegalArgumentException::class.java){
            ClientXrayPrimaryRuntime.prepareSnapshot(source,routing,true,false,ClientTunSettings(mtu=1380,mixedEnabled=false),
                ClientBehaviorSettings(),OptionalCoreSettings(),CoreTuningSettings())
        }
    }

    @Test fun addressRulesKeepPriorityAndPreserveDomainMatchKinds() {
        val routing=RouteRules.defaults()
        val rules=routing.getJSONArray("rules")
        fun rule(id:String,target:String,text:String)=JSONObject().put("id",id).put("mode","addresses")
            .put("target",target).put("text",text)
        rules.put(rule("specific","block","192.0.2.18"))
        rules.put(rule("broader","direct","192.0.2.0/24\n2001:db8::/32"))
        rules.put(rule("mixed","block","192.0.2.20\nDOMAIN,exact.example.test\nfixture.example.test"))
        val prepared=requireNotNull(ClientXrayPrimaryRuntime.prepareSnapshot(source,routing,true,false,
            ClientTunSettings(mtu=1380,mixedEnabled=false),ClientBehaviorSettings(),OptionalCoreSettings(),CoreTuningSettings()))
        val projected=JSONObject(prepared.settingsJson).getJSONArray("addressRules")
        assertEquals("block",projected.getJSONObject(0).getString("target"))
        assertEquals("192.0.2.18/32",projected.getJSONObject(0).getJSONArray("cidrs").getString(0))
        assertEquals("direct",projected.getJSONObject(1).getString("target"))
        val mixed=projected.getJSONObject(2)
        assertEquals("192.0.2.20/32",mixed.getJSONArray("cidrs").getString(0))
        assertEquals("full:exact.example.test",mixed.getJSONArray("domains").getString(0))
        assertEquals("domain:fixture.example.test",mixed.getJSONArray("domains").getString(1))
        rules.put(rule("preset","block","geosite:ru"))
        assertFalse(ClientXrayPrimaryRuntime.supportsRoutingPolicy(routing))
    }

    @Test fun fakeIpKeepsOrderedDirectDomainAndNumericRules() {
        val advanced=AdvancedDnsConfig.defaults().put("enabled",true).put("fakeIp",true)
        val routing=RouteRules.defaults().put("advancedDns",advanced).put("globalDns",DnsConfig.defaults().put("protocol","UDP"))
        val rule=JSONObject().put("id","domain").put("mode","addresses").put("target","direct").put("text","fixture.example.test")
        val literal=JSONObject().put("id","cidr").put("mode","addresses").put("target","block").put("text","192.0.2.0/24")
        routing.getJSONArray("rules").put(rule).put(literal)
        assertTrue(ClientXrayPrimaryRuntime.supportsRoutingPolicy(routing))
        val prepared=requireNotNull(ClientXrayPrimaryRuntime.prepareSnapshot(source,routing,true,false,
            ClientTunSettings(mtu=1380,mixedEnabled=false),ClientBehaviorSettings(),OptionalCoreSettings(),CoreTuningSettings()))
        val settings=JSONObject(prepared.settingsJson)
        assertTrue(settings.getBoolean("fakeIp"))
        val routes=settings.getJSONArray("addressRules")
        assertEquals("direct",routes.getJSONObject(0).getString("target"))
        assertEquals("domain:fixture.example.test",routes.getJSONObject(0).getJSONArray("domains").getString(0))
        assertEquals("192.0.2.0/24",routes.getJSONObject(1).getJSONArray("cidrs").getString(0))
        assertTrue(ClientXrayAddressRoutes.needsNewContract(routes,true))
        assertFalse(ClientXrayAddressRoutes.needsNewContract(routes,false))
    }

    @Test fun verifiedPresetJoinsManualAlternativesAndPreservesEarlierRule() {
        val presetId=PresetRules.IP_CHECKERS
        val preset=javaClass.getResourceAsStream("/presets/$presetId.srs")!!.use {it.readBytes()}
        val routing=RouteRules.defaults()
        routing.getJSONArray("rules")
            .put(JSONObject().put("id","first").put("mode","addresses").put("target","block")
                .put("text","192.0.2.1"))
            .put(JSONObject().put("id","preset").put("mode","addresses").put("target","direct")
                .put("text","192.0.2.0/24").put("presetIds",JSONArray(listOf(presetId))))
        val prepared=requireNotNull(ClientXrayPrimaryRuntime.prepareSnapshot(source,routing,true,false,
            ClientTunSettings(mtu=1380,mixedEnabled=false),ClientBehaviorSettings(),OptionalCoreSettings(),
            CoreTuningSettings(),readPreset={id,_->
                assertEquals(presetId,id)
                preset
            }))
        val rules=JSONObject(prepared.settingsJson).getJSONArray("addressRules")
        assertEquals("block",rules.getJSONObject(0).getString("target"))
        val combined=rules.getJSONObject(1)
        assertEquals("direct",combined.getString("target"))
        assertEquals("192.0.2.0/24",combined.getJSONArray("cidrs").getString(0))
        assertTrue(combined.getJSONArray("domains").length()>0)
    }

    @Test fun presetWithUnsupportedConditionsIsRejectedWhole() {
        val fixture=JSONArray(javaClass.getResourceAsStream("/bs-srs-reference.json")!!
            .bufferedReader().use {it.readText()})
        val bytes=java.util.Base64.getDecoder().decode(fixture.getJSONObject(0).getString("binary"))
        val rules=JSONArray().put(JSONObject().put("mode","addresses").put("target","direct")
            .put("text","192.0.2.0/24").put("presetIds",JSONArray(listOf(PresetRules.IP_CHECKERS))))
        assertThrows(IllegalArgumentException::class.java) {
            ClientXrayAddressRoutes.compile(rules) {_,_->bytes}
        }
    }

    @Test fun builtInRussiaPresetRetainsTopLevelSuffixesAndMoreThanLegacyCidrLimit() {
        val text=java.util.zip.GZIPInputStream(javaClass.getResourceAsStream("/russia-routes.bin")!!)
            .bufferedReader().use {it.readText()}
        val compiled=ClientXrayAddressRoutes.compile(JSONArray().put(RouteRules.russiaDirect(text)))
        val route=compiled.getJSONObject(0)
        assertEquals("direct",route.getString("target"))
        assertTrue(route.getJSONArray("cidrs").length()>4096)
        assertEquals("domain:ru",route.getJSONArray("domains").getString(0))
        assertTrue(ClientXrayAddressRoutes.needsNewContract(compiled,false))
    }

    @Test fun defaultDohKeepsBothNumericBootstrapAndCertificateName() {
        val settings=JSONObject(requireNotNull(prepare(DnsConfig.defaults())).settingsJson)
        assertEquals("1.1.1.1",settings.getJSONArray("dns").getString(0))
        assertEquals("https://cloudflare-dns.com/dns-query",settings.getString("dohUrl"))
    }

    @Test fun strictDnsUsesRemoteDnsWhenTheSelectedResolverIsSystem() {
        val resolver=JSONObject().put("provider","Системный").put("protocol","Системный")
        val settings=JSONObject(requireNotNull(prepare(resolver,strict=true)).settingsJson)
        assertEquals("1.1.1.1",settings.getJSONArray("dns").getString(0))
        assertEquals("https://cloudflare-dns.com/dns-query",settings.getString("dohUrl"))
        assertEquals("Системный",resolver.getString("provider"))
        assertThrows(IllegalArgumentException::class.java){prepare(resolver)}
    }

    @Test fun customDohDoesNotReplaceItsPortOrPathWithProviderDefaults() {
        val dns=JSONObject().put("provider","Свой").put("protocol","DoH")
            .put("custom","https://resolver.example.test:8443/dns/wire").put("endpointIp","192.0.2.53")
        val settings=JSONObject(requireNotNull(prepare(dns)).settingsJson)
        assertEquals("192.0.2.53",settings.getJSONArray("dns").getString(0))
        assertEquals("https://resolver.example.test:8443/dns/wire",settings.getString("dohUrl"))
        dns.remove("endpointIp")
        assertThrows(IllegalArgumentException::class.java){prepare(dns)}
    }

    @Test fun fakeIpPreservesIpv6ToggleAndDoesNotDowngradeEncryptedDns() {
        val advanced=AdvancedDnsConfig.defaults().put("enabled",true).put("fakeIp",true).put("fakeNoAAAA",false)
        val udp=DnsConfig.defaults().put("protocol","UDP")
        val settings=JSONObject(requireNotNull(prepare(udp,advanced=advanced)).settingsJson)
        assertTrue(settings.getBoolean("fakeIp"))
        assertTrue(settings.getBoolean("fakeIpv6"))
        assertFalse(settings.has("dohUrl"))
        assertThrows(IllegalArgumentException::class.java){prepare(DnsConfig.defaults(),advanced=advanced)}
        advanced.put("final","direct")
        assertThrows(IllegalArgumentException::class.java){prepare(udp,advanced=advanced)}
    }
}
