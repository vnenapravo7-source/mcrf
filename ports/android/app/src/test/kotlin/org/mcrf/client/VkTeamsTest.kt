package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class VkTeamsTest {
    @Test fun ownedRelayCaptureAcceptsOnlyAnExactNativeAllocation() {
        val line = "2026/12/06 03:00:00.123 [СЕССИЯ #1] Relay: 192.0.2.10:49152"
        assertEquals("1 192.0.2.10:49152", QwdttConnectionTrace.fixtureRelayAllocation(line))
        assertNull(QwdttConnectionTrace.fixtureRelayAllocation("$line suffix"))
        assertNull(QwdttConnectionTrace.fixtureRelayAllocation(line.replace("192.0.2.10", "256.0.2.10")))
        assertNull(QwdttConnectionTrace.fixtureRelayAllocation(line.replace("192.0.2.10", "127.0.0.1")))
        assertNull(QwdttConnectionTrace.fixtureRelayAllocation(line.replace("49152", "65536")))
    }

    @Test fun wdttRelayCaptureUsesAllocationBeforeTurnEndpoint() {
        val line = "2026/12/06 03:00:00 [СЕССИЯ #2] Relay: 192.0.2.10:49152"
        val wdtt = "$line через TURN 192.0.2.20:3478"
        assertEquals("2 192.0.2.10:49152", QwdttConnectionTrace.fixtureRelayAllocation(wdtt, wdtt = true))
        assertEquals("2 192.0.2.10:49152", QwdttConnectionTrace.fixtureRelayAllocation(
            "$wdtt внутри MASQUE 192.0.2.30:443 ✓", wdtt = true))
        assertNull(QwdttConnectionTrace.fixtureRelayAllocation(wdtt))
        assertNull(QwdttConnectionTrace.fixtureRelayAllocation(line, wdtt = true))
        assertNull(QwdttConnectionTrace.fixtureRelayAllocation("$wdtt unrelated", wdtt = true))
    }
    private fun profile(kind:String) = JSONObject().put("type",kind).put("name","Teams fixture")
        .put("server","192.0.2.10").put("server_port",56000).put("password","fixture-password")
        .put(VkTeamsProfile.KEY,"teams")
    private fun turn()=JSONObject().put("username","fixture-user").put("credential","fixture-password")
        .put("urls",JSONArray(listOf("turn:192.0.2.1:3478?transport=udp")))

    @Test fun allFamiliesAcceptTeamsWithoutAccountOrCallAndPreserveSource() {
        for(kind in listOf("wdtt","qwdtt","csqtt")) {
            val saved=SwgProfile.fromJson("teams-fixture",profile(kind)).carrier!!
            assertTrue(VkTeamsProfile.uses(saved))
            assertEquals(0,saved.getJSONArray("hashes").length())
            assertTrue(VkTeamsProfile.uses(SwgProfile.fromJson(SwgProfile.share(saved),JSONObject(SwgProfile.share(saved))).carrier!!))
            val runtime=SwgProfile.privateConfig(saved,19001,19002,"local-user","local-password","installation")
            assertFalse(runtime.has(VkTeamsProfile.KEY))
            assertEquals(1,runtime.getJSONArray("hashes").length())
        }
        val source=profile("csqtt").put("csqtt_generation","2.5")
        val saved=Csqtt25Profile.fromJson("teams-fixture",source).carrier!!
        for(generation in listOf("2.5","legacy","2.1.5","2.0")) {
            assertTrue(VkTeamsProfile.uses(CsqttGenerations.select(saved,generation)))
        }
        assertFalse(Csqtt25Profile.privateConfig(saved,19001,19002,"user","password","installation").has(VkTeamsProfile.KEY))
    }

    @Test fun existingCallsArePreservedAndRuntimeSlotsNeverChangeSavedProfile() {
        val source=profile("qwdtt").put("hashes",JSONArray(listOf("fixture_original_call_1234")))
        val original=source.toString()
        val runtime=VkTeamsProfile.runtime(source)
        assertEquals(original,source.toString())
        assertFalse(runtime.toString().contains("fixture_original_call_1234"))
        assertFalse(VkTeamsProfile.uses(JSONObject().put("type","qwdtt")))
        assertThrows(IllegalArgumentException::class.java) { VkTeamsProfile.uses(JSONObject().put(VkTeamsProfile.KEY,"unknown")) }
    }

    @Test fun mixedImportDoesNotApplyVkCallOptionsToTeamsProfiles() {
        val originalCall = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { 1 })
        val newCall = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { 2 })
        val teams = profile("qwdtt")
        val calls = profile("qwdtt").apply {
            remove(VkTeamsProfile.KEY)
            put("name", "VK Calls fixture").put("server", "192.0.2.11")
            put("hashes", JSONArray().put(originalCall))
        }
        val plan = ImportPlan.prepare(JSONArray().put(teams.toString()).put(calls.toString()).toString()) {
            error("No subscription expected")
        }
        val routes = plan.entries.associate { it.id to "mcrf_first" }
        val anonymous = plan.withRoutingChoices(routes, emptySet(), anonymousVk = true).entries
        val preserved = anonymous.single { it.name == "Teams fixture" }.carrier!!
        assertTrue(VkTeamsProfile.uses(preserved))
        assertFalse(preserved.has(VkRelayRuntime.EXPLICIT_GUEST))
        assertTrue(anonymous.single { it.name == "VK Calls fixture" }.carrier!!.getBoolean(VkRelayRuntime.EXPLICIT_GUEST))

        val generated = plan.withRoutingChoices(routes, emptySet()).withGeneratedVkCalls(listOf(newCall), emptySet())
        val imported = ServerImport.read(generated.manual)
        val importedTeams = imported.single { it.name == "Teams fixture" }.carrier!!
        assertTrue(VkTeamsProfile.uses(importedTeams))
        assertTrue(SwgProfile.callFields(importedTeams).isEmpty())
        assertEquals(listOf(newCall), SwgProfile.callFields(imported.single { it.name == "VK Calls fixture" }.carrier!!))
    }

    @Test fun guestChainUsesOnlyFixedEndpointsAndNoAccount() {
        val paths=mutableListOf<String>()
        val provider=VkTeamsCredentials(running={true},request={url,type,body,headers->
            paths.add(url)
            when(paths.size) {
                1->{assertTrue(body.contains("calls/probe"));JSONObject("{\"response\":{\"token\":\"guest-token\",\"sn\":\"guest-id\"}}")}
                2->{assertEquals("application/x-www-form-urlencoded",type);assertTrue(body.contains("guest-token"));JSONObject("{\"response\":{\"data\":{\"aimsid\":\"fixture-session\"}}}")}
                3->{assertEquals("fixture-session",headers["X-Teams-Aimsid"]);JSONObject("{\"token\":\"calls-token\"}")}
                4->{assertTrue(body.contains("auth.anonymLogin"));JSONObject("{\"session_key\":\"fixture-key\"}")}
                5->{assertTrue(body.contains("vchat.startConversation"));JSONObject().put("turn_server",turn())}
                else->error("unexpected request")
            }
        })
        provider.use { assertEquals(turn().toString(),it.mint().toString()) }
        assertEquals(5,paths.size)
        assertTrue(paths.all {it.startsWith("https://u.myteam.vmailru.net/api/v149/")||it=="https://calls.okcdn.ru/fb.do"})
    }

    @Test fun cancellationAndFailureNeverExposeTokens() {
        var requests=0
        val stopped=VkTeamsCredentials(running={false},request={_,_,_,_->requests++;JSONObject()})
        assertThrows(java.io.IOException::class.java) { stopped.mint() }
        assertEquals(0,requests)
        val broken=VkTeamsCredentials(running={true},request={_,_,_,_->throw IllegalStateException("private-token-value")})
        val failure=assertThrows(java.io.IOException::class.java) { broken.mint() }
        assertFalse(failure.toString().contains("private-token-value"))
        assertNull(failure.cause)
    }

    @Test fun teamsReplyRetainsNativeNonceAndValidatesUrls() {
        val hash="mcrfTeamsLocalSlot0000"
        val nonce="0123456789abcdef0123456789abcdef"
        val request=VkCallTurnWire.Request.parse("VK_AUTH_REQUIRED|$hash|$nonce",setOf(hash))!!
        assertTrue(request.teamsCredentials(turn())!!.decodeToString().startsWith("TURN_CREDS|$hash|$nonce|"))
        assertNull(request.teamsCredentials(turn().put("urls",JSONArray(listOf("https://192.0.2.1:443")))))
        assertFalse(VkCallTurnWire.validCredentials(turn().put("credential","bad\nvalue")))
    }

    @Test fun reconnectReusesScopedCacheButRepeatedNativeRequestRefreshesIt() {
        var requests=0
        val exchange: (String,String,String,Map<String,String>)->JSONObject = { url,_,body,_ ->
            requests++
            when {
                url.endsWith("/guest")->JSONObject("{\"token\":\"guest\",\"sn\":\"guest-id\"}")
                url.endsWith("/startSession")->JSONObject("{\"aimsid\":\"session\"}")
                url.endsWith("/getAuthToken")->JSONObject("{\"token\":\"auth\"}")
                body.contains("auth.anonymLogin")->JSONObject("{\"session_key\":\"session-key\"}")
                else->JSONObject().put("turn_server",turn())
            }
        }
        val key=java.util.UUID.randomUUID().toString()
        VkTeamsCredentials(running={true},request=exchange).use { it.mint(key) }
        assertEquals(5,requests)
        VkTeamsCredentials(running={true},request=exchange).use {
            it.mint(key)
            assertEquals(5,requests)
            it.mint(key)
            assertEquals(10,requests)
        }
    }

    @Test fun guestSlotsFollowWorkerCohorts() {
        val qwdtt=CarrierStreamDefaults.apply(profile("qwdtt"),JSONObject().put("qwdtt",162))
        assertEquals(6,VkTeamsProfile.runtime(qwdtt).getJSONArray("hashes").length())
        val modern=Csqtt25Profile.fromJson("teams",profile("csqtt").put("csqtt_generation","2.5")).carrier!!
        val full=CarrierStreamDefaults.apply(modern,JSONObject().put("csqtt25",100))
        assertEquals(10,VkTeamsProfile.runtime(full).getJSONArray("hashes").length())
    }
}
