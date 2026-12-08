package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class XrayFullProfileTest {
    private fun profile(name:String)=JSONObject().put("remarks",name)
        .put("inbounds",JSONArray().put(JSONObject().put("protocol","socks").put("tag","socks")))
        .put("outbounds",JSONArray().put(JSONObject().put("protocol","freedom").put("tag","direct")))
        .put("dns",JSONObject().put("hosts",JSONObject().put("owned.invalid","192.0.2.1")))
        .put("routing",JSONObject().put("domainStrategy","IPIfNonMatch").put("rules",JSONArray()))

    @Test fun providerGraphsOver64KiBRoundTripAndProjectWithBoundedNativeEnvelope() {
        val raw=profile("large")
        val hosts=JSONObject()
        repeat(1000){hosts.put("fixture-$it.${"a".repeat(40)}.owned.invalid","192.0.2.1")}
        raw.getJSONObject("dns").put("hosts",hosts)
        val text=XrayFullProfile.canonical(raw)
        assertTrue(text.toByteArray().size in 65537..XrayFullProfile.MAX_PROFILE_BYTES)
        val entry=XrayFullProfile.fromJson(raw)
        val catalogue=JSONObject().put("servers",JSONArray().put(text))
        assertEquals(text,XrayFullProfile.expandCatalogue(XrayFullProfile.compactCatalogue(catalogue)).getJSONArray("servers").getString(0))
        val prepared=ClientXrayPrimaryProjection.prepareFull(XrayFullProfile.wrapper(entry.configuration)!!,1400,
            listOf(XrayFullProfile.DNS_TARGET),null,JSONArray(),null,0)
        assertEquals(1000,JSONObject(prepared.profileJson).getJSONObject("fullProfile").getJSONObject("dns").getJSONObject("hosts").length())
        raw.getJSONObject("dns").put("hosts",JSONObject().put("oversized.owned.invalid","a".repeat(XrayFullProfile.MAX_PROFILE_BYTES)))
        assertThrows(IllegalArgumentException::class.java){XrayFullProfile.fromJson(raw)}
    }

    @Test fun diskDedupRoundTripPreservesPublicProfilesAndRejectsTampering() {
        val first=XrayFullProfile.canonical(profile("first"));val second=XrayFullProfile.canonical(profile("second"))
        val catalogue=JSONObject().put("servers",JSONArray().put(first).put(second))
        val compact=XrayFullProfile.compactCatalogue(catalogue)
        assertEquals(1,compact.getJSONObject("xraySharedProfiles").length())
        assertEquals(first,catalogue.getJSONArray("servers").getString(0))
        val restored=XrayFullProfile.expandCatalogue(compact)
        assertEquals(first,restored.getJSONArray("servers").getString(0))
        assertEquals(second,restored.getJSONArray("servers").getString(1))
        val pool=compact.getJSONObject("xraySharedProfiles")
        pool.getJSONObject(pool.keys().next()).put("dns",JSONObject())
        assertThrows(IllegalArgumentException::class.java){XrayFullProfile.expandCatalogue(compact)}
    }

    @Test fun fullProfilesUseTheThirdPrimaryEngineAndKeepProviderDns() {
        val source=XrayFullProfile.fromJson(profile("fixture")).configuration!!
        val provider=XrayFullProfile.mode(source,"server")
        val prepared=ClientXrayPrimaryProjection.prepareFull(XrayFullProfile.wrapper(provider)!!,1400,
            listOf(XrayFullProfile.DNS_TARGET),null,JSONArray(),null,0)
        assertTrue(prepared.usesFullProfile);assertFalse(prepared.requiresBootstrap)
        assertEquals("192.0.2.1",JSONObject(prepared.profileJson).getJSONObject("fullProfile").getJSONObject("dns").getJSONObject("hosts").getString("owned.invalid"))
        assertEquals(setOf(ClientXrayPrimaryIdentity.KIND),ImportPlan.requiredEngines(listOf(XrayFullProfile.fromJson(profile("fixture")))))
        assertThrows(IllegalArgumentException::class.java){OptionalCorePlan(provider,OptionalCoreSettings())}
        assertFalse(source.has("dns"))
    }
    @Test fun mcrfModeBootstrapsServerAddressesWithoutChangingTlsNamesOrSource() {
        val raw=profile("fixture")
        val peer=JSONObject().put("address","transport.owned.invalid").put("port",443)
            .put("users",JSONArray().put(JSONObject().put("id","00112233-4455-6677-8899-aabbccddeeff")))
        raw.getJSONArray("outbounds").put(0,JSONObject().put("protocol","vless").put("tag","proxy")
            .put("settings",JSONObject().put("vnext",JSONArray().put(peer)))
            .put("streamSettings",JSONObject().put("security","tls")
                .put("tlsSettings",JSONObject().put("serverName","tls.owned.invalid"))))
        val source=XrayFullProfile.fromJson(raw).configuration!!
        val prepared=ClientXrayPrimaryProjection.prepareFull(XrayFullProfile.wrapper(XrayFullProfile.mode(source,"mcrf"))!!,
            1400,listOf("1.1.1.1"),null,JSONArray(),null,0)
        assertTrue(prepared.requiresBootstrap)
        val resolved=prepared.resolveHosts {assertEquals("transport.owned.invalid",it);"192.0.2.10"}
        assertFalse(resolved.requiresBootstrap)
        assertEquals("tls.owned.invalid",JSONObject(resolved.profileJson).getJSONObject("fullProfile")
            .getJSONArray("outbounds").getJSONObject(0).getJSONObject("streamSettings").getJSONObject("tlsSettings").getString("serverName"))
        assertEquals("192.0.2.10",JSONObject(resolved.profileJson).getJSONObject("fullProfile").getJSONArray("outbounds").getJSONObject(0).getJSONObject("settings").getJSONArray("vnext").getJSONObject(0).getString("address"))
        assertTrue(source.toString().contains("transport.owned.invalid"))
    }
}
