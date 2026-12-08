package org.mcrf.client

import java.net.URI
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NextReleaseFixesTest {
    @Test fun skippedReleaseNotesAreCompleteOrderedAndAndroidOnly() {
        fun row(tag:String,body:String,draft:Boolean=false)=JSONObject().put("tag_name",tag).put("body",body).put("draft",draft)
        val found=AppRelease(EnginePackage("arm64-v8a","android-v0.8",URI("https://github.com/fixture"),1,"a".repeat(64)),false,"Latest")
        val data=JSONArray().put(row("android-v0.7","Middle\n"+"detail ".repeat(100)))
            .put(row("v9.0","Windows")).put(row("android-v0.6.1","Installed"))
            .put(row("android-v0.9","Future")).put(row("android-v0.8","Latest"))
            .put(row("android-v0.7.1","Draft",true)).put(row("android-v0.7","Duplicate"))
        val notes=AppRelease.withHistory(found,data,"0.6.1").notes
        assertTrue(notes.startsWith("v0.8\nLatest\n\nv0.7\nMiddle"))
        assertTrue(notes.length>600)
        for(excluded in listOf("Windows","Installed","Future","Draft","Duplicate"))assertFalse(notes.contains(excluded))
    }
    @Test fun newQwdttPreservesProviderTransportAndPeer() {
        val original = "qwdtt://config?peer=192.0.2.1%3A55111&pass=owned-fixture&hashes=" + "A".repeat(32)
        val old = ServerImport.read(original).single()
        val fresh = ImportPlan.prepareNew(original, { error("Unexpected download") }) {
            error("Manual calls must not generate VK calls")
        }.entries.single()
        assertEquals(old.id, fresh.id)
        assertEquals("wg", fresh.carrier!!.getString("mode"))
        assertEquals("192.0.2.1:55111", SwgProfile.privateConfig(fresh.carrier, 23000, 23001, "u", "p", "fixture").getString("peer"))

        val raw = ImportPlan.prepareNew("$original&mode=raw&raw_port=55113", { error("Unexpected download") }) { it }.entries.single()
        assertEquals("raw", raw.carrier!!.getString("mode"))
        assertEquals("192.0.2.1:55113", SwgProfile.privateConfig(raw.carrier, 23000, 23001, "u", "p", "fixture").getString("peer"))
    }
    @Test fun wakeSignalsCoalesceWithoutResurrectingManualStop() {
        val gate=WakeTunnelCheck()
        assertFalse(gate.admit(0,true,false));assertFalse(gate.admit(1,false,true))
        assertTrue(gate.admit(2,true,true));gate.complete(2,true);assertFalse(gate.admit(5000,true,true))
        assertTrue(gate.admit(15002,true,true));gate.complete(15002,true);assertFalse(gate.admit(40000,true,false))
        assertTrue(gate.admit(40001,true,true))
    }
    @Test fun wakeProbeFailureUsesSecondEndpointBeforeDecidingToReconnect() {
        val seen=mutableListOf<String>()
        val outcome=WakeTunnelCheck.verify(listOf("first","second"),{true}) {url->seen.add(url);if(url=="first")error("owned failure")else true}
        assertEquals(listOf("first","second"),seen)
        assertEquals(WakeTunnelCheck.Result.HEALTHY,outcome)
    }
    @Test fun manualStopDuringWakeProbeCancelsRecoveryAndSecondRequest() {
        var active=true;var calls=0
        val outcome=WakeTunnelCheck.verify(listOf("first","second"),{active}) {calls++;active=false;false}
        assertEquals(1,calls);assertEquals(WakeTunnelCheck.Result.CANCELLED,outcome)
    }
    @Test fun wakeRecoveryIsRequiredOnlyAfterBothEndpointsFailForCurrentSession() {
        var calls=0
        assertEquals(WakeTunnelCheck.Result.FAILED,WakeTunnelCheck.verify(listOf("first","second"),{true}) {calls++;false})
        assertEquals(2,calls)
        assertEquals(WakeTunnelCheck.Result.CANCELLED,WakeTunnelCheck.verify(listOf("first"),{false}) {error("must not probe stopped session")})
    }
    @Test fun rawDeploymentDefaultsReserveItsPortAcrossAllProtocolChoices() {
        val drafts=AndroidDeploySwg.drafts(JSONObject())
        for(i in 0 until drafts.length()) {
            val row=drafts.getJSONObject(i)
            assertNotEquals("56003",row.getString("relay_port"))
            assertNotEquals("56003",row.getString("wg_port"))
        }
    }
    @Test fun newSubscriptionKeepsQwdttProviderIdentityAndMode() {
        for ((suffix, mode) in listOf("" to "wg", "&mode=raw&raw_port=55113" to "raw")) {
            val link = "qwdtt://config?peer=192.0.2.1%3A55111&pass=owned-fixture&hashes=" + "A".repeat(32) + suffix
            val row = ServerImport.read(link).single()
            val fresh = ImportPlan.prepare("https://example.invalid/owned-sub") {
                SubscriptionClient.Downloaded(listOf(row), JSONObject())
            }.resolveCsqtt(emptyMap()).entries.single()
            assertEquals(row.id, fresh.id)
            assertEquals(link, fresh.original)
            assertEquals(mode, fresh.carrier!!.getString("mode"))
        }
    }
    @Test fun disabledCountryRuleDoesNotEnterCompiledTrafficOrDnsPolicy() {
        fun source()=JSONObject("""{"inbounds":[],"outbounds":[{"type":"direct","tag":"direct"},{"type":"socks","tag":"proxy","server":"127.0.0.1","server_port":12345}],"route":{"rules":[],"final":"proxy"}}""")
        val state=RouteRules.defaults()
        val rule=RouteRules.outsideRussia("ru\nyandex.ru\n77.88.0.0/18").put("enabled",false)
        state.getJSONArray("rules").put(rule)
        val off=RouteRules.apply(source(),state,true).getJSONObject("route").getJSONArray("rules")
        assertFalse(off.toString().contains("77.88."));assertFalse(off.toString().contains("yandex.ru"))
        rule.put("enabled",true)
        val on=RouteRules.apply(source(),state,true).getJSONObject("route").getJSONArray("rules")
        assertTrue(on.toString().contains("77.88."));assertTrue(on.toString().contains("yandex.ru"))
        assertTrue(on.length()>off.length())
    }
}
