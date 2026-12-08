package org.mcrf.client

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject
import org.json.JSONArray

class VkRelayTest {
    @Test fun expiredApiTokenDoesNotExpireTheConfirmedBrowserSessionOrGrantProfiles() {
        val memory=Memory();val account=VkRelayAccount(memory)
        account.link(VkRelayProtocol.Authorization("fixture","42",3600),false,"a".repeat(64))
        memory.update("vk"){it.put("expires",1)}
        assertEquals(VkRelayAccount.Status.LINKED,account.status())
        assertEquals("42",account.callSessionOwner())
        assertTrue(account.browserSessionAllowed())
        assertThrows(IllegalStateException::class.java){account.runtimeToken()}
        assertFalse(account.defaultExistingCallAccount())
        account.requireBrowserLogin("another-owner")
        assertTrue(account.browserSessionAllowed())
        account.requireBrowserLogin("42")
        assertFalse(account.browserSessionAllowed())
        assertEquals(VkRelayAccount.Status.SIGN_IN_REQUIRED,account.status())
        assertEquals("42",account.callSessionOwner()) // Retain identity for the pending login, not admission.
        account.link(VkRelayProtocol.Authorization("renewed","77",3600),false)
        assertNull(account.browserSessionProof())
        assertEquals("77",account.callSessionOwner())
        account.unlink();assertNull(account.callSessionOwner())
    }
    @Test fun browserExpiryAndReconfirmationAreIndependentOfTheApiGrant() {
        val memory=Memory();val account=VkRelayAccount(memory)
        account.link(VkRelayProtocol.Authorization("fixture","42",3600),false,"a".repeat(64),System.currentTimeMillis()+86400000)
        memory.update("vk"){it.put("expires",1)}
        account.requireBrowserLogin("42")
        assertThrows(IllegalStateException::class.java){account.confirmBrowserSession("77","a".repeat(64))}
        assertThrows(IllegalStateException::class.java){account.confirmBrowserSession("42","b".repeat(64))}
        assertFalse(account.browserSessionAllowed())
        account.confirmBrowserSession("42","a".repeat(64))
        assertTrue(account.browserSessionAllowed())
        memory.update("vk"){it.put("browserExpires",1)}
        assertFalse(account.browserSessionAllowed());assertNull(account.callSessionOwner())
        assertEquals(VkRelayAccount.Status.SIGN_IN_REQUIRED,account.status())
        assertThrows(IllegalStateException::class.java){account.confirmBrowserSession("42","a".repeat(64))}
    }
    @Test fun cookieExpiryComesFromTheProviderWithoutInventingAYear() {
        val now=System.currentTimeMillis()
        val cookies=mapOf("https://vk.ru/" to listOf("remixsid=fixture; Max-Age=31536000; Path=/; Secure; HttpOnly"),
            "https://login.vk.ru/" to listOf("p=fixture; Max-Age=20000000; Path=/; Secure; HttpOnly"))
        assertEquals(now+20000000000L,VkBrowserSessionBinding.expiry(cookies,now))
        assertEquals(0,VkBrowserSessionBinding.expiry(mapOf("https://vk.ru/" to listOf("remixsid=fixture; Path=/")),now))
        assertEquals(0,VkBrowserSessionBinding.expiry(emptyMap(),now))
        assertEquals(now,VkBrowserSessionBinding.expiry(mapOf("https://vk.ru/" to listOf("remixsid=fixture; Max-Age=0")),now))
    }
    @Test fun browserBindingTracksOnlyTheActualSessionAndRejectsCookieReplacement() {
        val cookie=mapOf("https://vk.ru/" to "remixsid=fixture-session; other=one", "https://login.vk.ru/" to "p=fixture-auth")
        val proof=VkBrowserSessionBinding.proof(cookie)
        assertNotNull(proof)
        assertEquals(proof,VkBrowserSessionBinding.proof(cookie+mapOf("https://vk.ru/" to "other=changed; remixsid=fixture-session")))
        assertNotEquals(proof,VkBrowserSessionBinding.proof(cookie+mapOf("https://vk.ru/" to "remixsid=different-account")))
        assertNull(VkBrowserSessionBinding.proof(mapOf("https://vk.ru/" to "unrelated=fixture")))
        val root=JSONObject().put("vk",JSONObject().put("user","42").put("token","fixture").put("browserSessionProof",proof).put("browserLoginRequired",false))
        AndroidDeployBackupSettings.validate(root)
        root.getJSONObject("vk").put("browserSessionProof","bad")
        assertThrows(IllegalArgumentException::class.java){AndroidDeployBackupSettings.validate(root)}
    }
    @Test fun loginRequestsLongAccessWithoutAdditionalDataPermissionsAndHasOrdinaryFallback() {
        val state="long-access-state-123456"
        fun scope(long:Boolean)=java.net.URI(VkRelayProtocol.authorizeUrl(state,long)).rawQuery.split('&')
            .single {it.startsWith("scope=")}.substringAfter('=').split(',').toSet()
        assertEquals(setOf("messages","offline"),scope(true))
        assertEquals(setOf("messages"),scope(false))
        val callback="https://oauth.vk.com/blank.html#state=$state&error="
        assertTrue(VkRelayProtocol.longAccessUnavailable(callback+"invalid_scope",state))
        assertTrue(VkRelayProtocol.longAccessUnavailable(callback+"unsupported_scope",state))
        assertFalse(VkRelayProtocol.longAccessUnavailable(callback+"access_denied",state))
        assertFalse(VkRelayProtocol.longAccessUnavailable(callback+"invalid_scope","different-state"))
        assertFalse(VkRelayProtocol.longAccessUnavailable((callback+"invalid_scope").replace("oauth.vk.com","untrusted.invalid"),state))
        assertFalse(VkRelayProtocol.longAccessUnavailable(callback+"invalid_scope&access_token=fixture",state))
        assertFalse(VkRelayProtocol.longAccessUnavailable(callback+"invalid_scope&state=$state",state))
    }
    @Test fun providerSuppliedNonExpiringAndYearLongGrantsKeepTheirActualExpiry() {
        val store=Memory();val account=VkRelayAccount(store)
        account.link(VkRelayProtocol.Authorization("fixture","42",0),enableExistingCallDefault=false)
        assertEquals(Long.MAX_VALUE,store.get("vk").getLong("expires"))
        val before=System.currentTimeMillis()
        account.link(VkRelayProtocol.Authorization("fixture-year","42",31_536_000),enableExistingCallDefault=false)
        val expires=store.get("vk").getLong("expires")
        assertTrue(expires in before+31_536_000_000L..System.currentTimeMillis()+31_536_000_000L)
        assertFalse(account.defaultExistingCallAccount())
    }
    @Test fun scopedLoginGrantsOnlyChosenCallsAndPreservesPreviousConsent() {
        val account=VkRelayAccount(Memory())
        val first=JSONObject().put("type","qwdtt").put("hashes",JSONArray().put(hash))
        val second=JSONObject(first.toString()).put("name","second")
        account.link(VkRelayProtocol.Authorization("fixture","42",3600),enableExistingCallDefault=false)
        assertFalse(account.joinsExistingCall(first));assertFalse(account.joinsExistingCall(second))
        account.grantExistingCalls(listOf(first))
        assertTrue(account.joinsExistingCall(first));assertFalse(account.joinsExistingCall(second))
        account.link(VkRelayProtocol.Authorization("fixture-renewed","42",3600),enableExistingCallDefault=false)
        assertTrue(account.joinsExistingCall(first));assertFalse(account.joinsExistingCall(second))
        val old=VkRelayAccount(Memory());old.link(VkRelayProtocol.Authorization("fixture","42",3600))
        old.link(VkRelayProtocol.Authorization("fixture-renewed","42",3600),enableExistingCallDefault=false)
        assertTrue(old.joinsExistingCall(first))
    }
    @Test fun scopedLoginDoesNotSaveTokenIfConsentBoundaryCannotBeSaved() {
        val backing=Memory()
        val failing=object:VkRelayPersistence {
            override fun get(section:String)=backing.get(section)
            override fun remove(section:String)=backing.remove(section)
            override fun update(section:String,change:(JSONObject)->Unit) {
                check(section!="vkSettings") {"fixture write failure"}
                backing.update(section,change)
            }
        }
        val account=VkRelayAccount(failing)
        assertThrows(IllegalStateException::class.java) {
            account.link(VkRelayProtocol.Authorization("fixture","42",3600),enableExistingCallDefault=false)
        }
        assertFalse(account.linked())
    }
    @Test fun invalidBatchConsentDoesNotPartiallyGrant() {
        val account=VkRelayAccount(Memory())
        val first=JSONObject().put("type","qwdtt").put("hashes",JSONArray().put(hash))
        assertThrows(IllegalArgumentException::class.java) {account.grantExistingCalls(listOf(first,JSONObject()))}
        assertFalse(account.joinsExistingCall(first))
    }
    @Test fun linkedDefaultAndExplicitGuestSurviveRestoreWithoutFallback() {
        val memory=Memory()
        val account=VkRelayAccount(memory)
        val profile=JSONObject().put("type","qwdtt").put("hashes",JSONArray().put(hash))
        val inherited=JSONObject(profile.toString()).put("name","second")
        assertFalse(account.joinsExistingCall(profile))
        account.link(VkRelayProtocol.Authorization("fixture","42",3600))
        assertTrue(account.joinsExistingCall(profile))
        account.setExistingCallConsent(profile,false)
        assertTrue(VkRelayRuntime.prepare(profile,account).getBoolean(VkRelayRuntime.EXPLICIT_GUEST))
        assertTrue(account.joinsExistingCall(inherited))
        account.setDefaultExistingCallAccount(false)
        assertFalse(account.joinsExistingCall(inherited))
        account.setExistingCallConsent(inherited,true)
        account.unlink()
        AndroidDeployBackupSettings.validate(memory.snapshot())
        val restored=VkRelayAccount(Memory(memory.snapshot()))
        assertTrue(restored.joinsExistingCall(inherited))
        assertEquals(false,restored.existingCallMode(profile))
    }

    @Test fun explicitManualGenerationAppendsAndRetainsPartialUntilAcknowledged() {
        val memory=Memory();var requests=0
        val account=VkRelayAccount(memory,{
            requests++
            if(requests==3)JSONObject().put("error",JSONObject().put("error_code",6))
            else JSONObject().put("response",JSONObject().put("join_link","A".repeat(42)+requests))
        },{})
        account.link(VkRelayProtocol.Authorization("fixture","42",3600))
        account.setManualDefaults(listOf("Z".repeat(43)))
        val result=account.generatedManual(5)
        assertEquals(2,result.calls.size);assertNotNull(result.problem);assertEquals(3,requests)
        assertEquals(1,account.pendingManual().size)
        assertEquals(1,account.manualDefaults().size)
        account.preserveGenerated(result.calls)
        account.preserveGenerated(result.calls)
        account.acknowledgeManual(listOf(result.group))
        assertEquals(3,account.manualDefaults().size);assertTrue(account.pendingManual().isEmpty())
        AndroidDeployBackupSettings.validate(memory.snapshot())
    }
    @Test fun sharedManualSupplementIsOptInOrderedDedupedAndBackedUp() {
        val memory=Memory();val account=VkRelayAccount(memory,{error("No implicit VK request")},{})
        account.setManualDefaults(listOf(hash,"B".repeat(43)))
        val raw=JSONObject().put("type","qwdtt").put("hashes",JSONArray().put(hash))
        val before=raw.toString()
        assertEquals(before,VkRelayRuntime.withManualSupplements(raw,account).toString())
        assertFalse(VkRelayRuntime.defaultsForNewQwdtt(JSONObject().put("type","qwdtt"),account).has("hashes"))
        account.setSupplementAll(true)
        assertEquals(2,VkRelayRuntime.withManualSupplements(raw,account).getJSONArray("hashes").length())
        assertEquals(before,raw.toString())
        assertEquals(2,VkRelayRuntime.defaultsForNewQwdtt(JSONObject().put("type","qwdtt"),account).getJSONArray("hashes").length())
        AndroidDeployBackupSettings.validate(memory.snapshot())
        assertTrue(VkRelayAccount(Memory(memory.snapshot())).supplementAll())
    }
    private class Memory(source: JSONObject=JSONObject()) : VkRelayPersistence {
        private val root=JSONObject(source.toString())
        fun snapshot()=JSONObject(root.toString())
        override fun get(section: String)=JSONObject(root.optJSONObject(section)?.toString() ?: "{}")
        override fun update(section: String,change: (JSONObject) -> Unit) { val s=get(section);change(s);root.put(section,s) }
        override fun remove(section: String) { root.remove(section) }
    }
    private val hash="A".repeat(43)
    @Test fun selectedCountReachesRuntimeAfterRealSwgShareAndImportWithoutNewProbeCalls() {
        val memory=Memory();var requests=0
        val account=VkRelayAccount(memory,{requests++;JSONObject().put("response",JSONObject().put("join_link",hash+requests))},{})
        account.link(VkRelayProtocol.Authorization("fixture-token","42",3600))
        account.setDefaultSource(VkRelayProtocol.HashSource.AUTOMATIC);account.setDefaultCount(2)
        // Previously saved automatic profiles stay compatible; the editor no
        // longer creates new profiles in this mode.
        val raw=JSONObject().put("type","qwdtt").put("server","fixture.invalid").put("server_port",56000).put("password","fixture")
            .put("hash_source","auto").put("vk_call_count",2)
        val normalized=SwgProfile.fromJson("fixture",raw).carrier!!
        val imported=ServerImport.read(SwgProfile.share(normalized)).single().carrier!!
        val before=imported.toString()
        val prepared=VkRelayRuntime.prepare(imported,account)
        assertEquals(2,requests);assertEquals(2,prepared.getJSONArray("hashes").length())
        assertEquals(2,VkRelayRuntime.prepareForProbe(imported,account).getJSONArray("hashes").length())
        assertEquals(2,requests);assertEquals(before,imported.toString())
        assertEquals("manual",SwgProfile.fromJson("runtime",prepared).carrier!!.getString("hash_source"))
        assertFalse(SwgProfile.privateConfig(prepared,22300,22301,"user","pass","fixture-install").has("vk_call_count"))
    }
    @Test fun callbackGateConsumesAllEventsOnceAndNeverSavesForeignOrMissingState() {
        val state=VkRelayProtocol.newState()
        val url="https://oauth.vk.ru/blank.html#access_token=fixture&user_id=42&state=$state"
        var writes=0
        val gate=VkRelayCallback { writes++;assertEquals("fixture",it.token);assertEquals("42",it.user) }
        assertEquals(VkRelayCallback.Result.IGNORE,gate.accept(url,state,false));assertEquals(0,writes)
        assertEquals(VkRelayCallback.Result.IGNORE,gate.accept(url.replace("oauth.vk.ru","evil.test"),state,true))
        for(bad in listOf(url.substringBefore("&state="),url+"&state=$state",url.replace(state,"wrong"),"https://oauth.vk.ru/blank.html")) {
            assertEquals(VkRelayCallback.Result.REJECT,gate.accept(bad,state,true))
        }
        assertEquals(0,writes)
        assertEquals(VkRelayCallback.Result.SAVED,gate.accept(url,state,true))
        // Navigation followed by page/history/error delivery must not save a second time.
        repeat(7) { assertEquals(VkRelayCallback.Result.ALREADY_SAVED,gate.accept(url,state,true)) }
        assertEquals(1,writes)
        assertEquals(VkRelayCallback.Result.IGNORE,gate.accept("https://vk.ru/",state,true))
    }
    @Test fun callbackSaveFailureIsGenericAndDoesNotCompleteBinding() {
        val state=VkRelayProtocol.newState();var fail=true;var writes=0
        val gate=VkRelayCallback { writes++;if(fail) throw IllegalStateException("fixture secret must not become result") }
        val url="https://oauth.vk.com/blank.html#access_token=fixture&user_id=42&state=$state"
        assertEquals(VkRelayCallback.Result.SAVE_FAILED,gate.accept(url,state,true));fail=false
        assertEquals(VkRelayCallback.Result.SAVED,gate.accept(url,state,true))
        assertEquals(VkRelayCallback.Result.ALREADY_SAVED,gate.accept(url,state,true));assertEquals(2,writes)
    }
    @Test fun callbackRecognitionNeverWeakensAuthorization() {
        val state=VkRelayProtocol.newState()
        val good="https://oauth.vk.ru/blank.html#access_token=fixture&user_id=42&expires_in=10&state=$state"
        assertTrue(VkRelayProtocol.isCallback(good));assertNotNull(VkRelayProtocol.authorization(good,state))
        for(url in listOf(good.replace("oauth.vk.ru","evil.test"),good.replace("/blank.html","/other"),good.replace("https:","http:"),good.replace("oauth.vk.ru","oauth.vk.ru.evil.test"))) {
            assertFalse(VkRelayProtocol.isCallback(url));assertNull(VkRelayProtocol.authorization(url,state))
        }
        for(url in listOf(good.replace("state=$state","state=wrong"),good+"&state=$state",good.substringBefore("&state="),good.replace("user_id=42","user_id=0"))) {
            assertTrue(VkRelayProtocol.isCallback(url));assertNull(VkRelayProtocol.authorization(url,state))
        }
    }
    @Test fun authorizationIsRedactedInDiagnostics() {
        val auth=VkRelayProtocol.Authorization("fixture-access-token","8259048091",3600)
        assertFalse(auth.toString().contains(auth.token))
        assertFalse(auth.toString().contains(auth.user))
    }
    @Test fun selectedCountsAreScopedCachedAndBackedUp() {
        val memory=Memory();var requests=0
        val account=VkRelayAccount(memory,{ requests++;JSONObject().put("response",JSONObject().put("join_link",hash+requests)) },{})
        account.link(VkRelayProtocol.Authorization("fixture","42",3600))
        account.setDefaultCount(32);assertEquals(32,account.defaultCount())
        assertEquals(2,account.callsFor("selected","qwdtt",2).size)
        assertEquals(2,account.cachedFor("selected","qwdtt",2).size);assertEquals(2,requests)
        assertThrows(IllegalStateException::class.java) { account.callsFor("selected","qwdtt",3) };assertEquals(2,requests)
        assertEquals(32,account.callsFor("max","qwdtt",32).size);assertEquals(34,requests)
        AndroidDeployBackupSettings.validate(memory.snapshot())
        val restored=VkRelayAccount(Memory(memory.snapshot()),{ error("No API on restore") },{})
        assertEquals(32,restored.cachedFor("max","qwdtt",32).size)
        assertEquals(7,VkRelayProtocol.count(7,"wdtt"))
        assertThrows(IllegalArgumentException::class.java) { account.setDefaultCount(0) }
        assertEquals(1,account.resolveCountFor("manual",listOf(hash),true,"qwdtt",32).size)
    }
    @Test fun protocolCountsAndRuntimeDefaultsKeepManualAndProbeSemantics() {
        for(kind in listOf("qwdtt","wdtt","csqtt")) {
            val memory=Memory();var requests=0
            val account=VkRelayAccount(memory,{ requests++;JSONObject().put("response",JSONObject().put("join_link",java.util.Base64.getUrlEncoder().encodeToString(ByteArray(32) { requests.toByte() }))) },{})
            account.link(VkRelayProtocol.Authorization("fixture","42",3600))
            assertEquals(1,account.callsFor("one",kind,1).size)
            assertEquals(12,account.callsFor("max",kind,12).size)
            AndroidDeployBackupSettings.validate(memory.snapshot())
        }
        val memory=Memory();var requests=0
        val account=VkRelayAccount(memory,{ requests++;JSONObject().put("response",JSONObject().put("join_link",hash+requests)) },{})
        account.link(VkRelayProtocol.Authorization("fixture","42",3600));account.setDefaultSource(VkRelayProtocol.HashSource.AUTOMATIC);account.setDefaultCount(2)
        val raw=VkRelayRuntime.defaultsForNewQwdtt(JSONObject().put("type","qwdtt"),account)
        assertEquals("manual",raw.getString("hash_source"));assertFalse(raw.has("vk_call_count"))
        assertThrows(IllegalArgumentException::class.java) { VkRelayRuntime.prepareForProbe(raw,account) };assertEquals(0,requests)
        assertThrows(IllegalArgumentException::class.java) { VkRelayRuntime.prepare(raw,account) };assertEquals(0,requests)
        assertFalse(raw.has("hashes"))
    }
    @Test fun startsWithMainVkHome() { assertEquals("https://vk.ru/",VkRelayProtocol.LOGIN_URL) }
    @Test fun manualCallsBypassUnlinkedAccount() {
        val account=VkRelayAccount(Memory(),{ error("VK must never be called") },{})
        assertEquals(listOf("https://vk.ru/call/join/$hash"),account.resolve(listOf(hash),true,"qwdtt"))
    }
    @Test fun automaticCreatesExactlySixAndUsesCache() {
        val memory=Memory();var requests=0
        val account=VkRelayAccount(memory,{ requests++;JSONObject().put("response",JSONObject().put("join_link","https://vk.ru/call/join/"+hash+requests)) },{})
        account.link(VkRelayProtocol.Authorization("fixture-token","42",3600))
        assertEquals(6,account.sixCalls("qwdtt").size);assertEquals(6,requests)
        assertEquals(6,account.sixCalls("qwdtt").size);assertEquals(6,requests)
    }
    @Test fun partialSuccessResumesWithoutRepeatingCalls() {
        val memory=Memory();var requests=0;var fail=true
        val account=VkRelayAccount(memory,{ requests++;if(requests==3 && fail) { fail=false;throw java.io.IOException("network") };JSONObject().put("response",JSONObject().put("join_link","https://vk.ru/call/join/"+hash+requests)) },{})
        account.link(VkRelayProtocol.Authorization("fixture-token","42",3600))
        assertThrows(java.io.IOException::class.java) { account.sixCalls("qwdtt") }
        assertEquals(2,memory.get("vkCallGroups").getJSONObject("legacy-runtime").getJSONArray("hashes").length())
        assertEquals(6,account.sixCalls("qwdtt").size);assertEquals(7,requests)
    }
    @Test fun rateLimitPreventsRepeatedMutatingRequests() {
        val memory=Memory();var requests=0
        val account=VkRelayAccount(memory,{ requests++;JSONObject().put("error",JSONObject().put("error_code",29)) },{})
        account.link(VkRelayProtocol.Authorization("fixture-token","42",3600))
        assertThrows(IllegalStateException::class.java) { account.sixCalls("qwdtt") }
        assertThrows(IllegalStateException::class.java) { account.sixCalls("qwdtt") };assertEquals(1,requests)
    }
    @Test fun unlinkDuringRequestNeverResurrectsCredentials() {
        val memory=Memory();val account=VkRelayAccount(memory,{ memory.remove("vk");JSONObject().put("response",JSONObject().put("join_link","https://vk.ru/call/join/$hash")) },{})
        account.link(VkRelayProtocol.Authorization("fixture-token","42",3600))
        assertThrows(IllegalStateException::class.java) { account.sixCalls("qwdtt") };assertFalse(account.linked())
    }
    @Test fun cancelPreventsNewRequests() {
        val account=VkRelayAccount(Memory(),{ error("must not run") },{})
        account.link(VkRelayProtocol.Authorization("fixture-token","42",3600))
        assertThrows(IllegalStateException::class.java) { account.sixCalls("qwdtt") { true } }
    }
    @Test fun callbackRequiresTrustedHostExactStateAndUniqueFields() {
        val good="https://oauth.vk.com/blank.html#access_token=fixture&user_id=42&state=state&expires_in=3600"
        assertNotNull(VkRelayProtocol.authorization(good,"state"))
        assertNull(VkRelayProtocol.authorization(good,"wrong"))
        assertNull(VkRelayProtocol.authorization(good.replace("oauth.vk.com","oauth.vk.com.evil.example"),"state"))
        assertNull(VkRelayProtocol.authorization(good+"&state=state","state"))
        assertFalse(VkRelayProtocol.trusted("http://vk.ru/"));assertFalse(VkRelayProtocol.trusted("https://user@vk.ru/"))
    }
    @Test fun manualHashesArePreservedWhenUnlinking() {
        val account=VkRelayAccount(Memory());account.setManualDefaults(listOf(hash));account.setDefaultSource(VkRelayProtocol.HashSource.AUTOMATIC)
        account.unlink();assertEquals(listOf("https://vk.ru/call/join/$hash"),account.manualDefaults());assertEquals(VkRelayProtocol.HashSource.MANUAL,account.defaultSource())
    }
    @Test fun runtimeManualPrecedenceNeverRequiresVk() {
        val account=VkRelayAccount(Memory(),{ error("must not run") },{})
        val raw=JSONObject().put("type","qwdtt").put("hash_source","auto").put("hashes",JSONArray(listOf(hash)))
        val runtime=VkRelayRuntime.prepare(raw,account)
        assertEquals("manual",runtime.getString("hash_source"));assertEquals("auto",raw.getString("hash_source"))
    }
    @Test fun newProfileDefaultsDoNotOverrideImportedManualCalls() {
        val account=VkRelayAccount(Memory());account.setDefaultSource(VkRelayProtocol.HashSource.AUTOMATIC)
        val raw=JSONObject().put("type","qwdtt").put("hashes",JSONArray(listOf(hash)))
        assertEquals("manual",VkRelayRuntime.defaultsForNewQwdtt(raw,account).getString("hash_source"))
        assertEquals("manual",VkRelayRuntime.defaultsForNewQwdtt(JSONObject().put("type","qwdtt"),account).getString("hash_source"))
    }
    @Test fun csqttRejectsWrongHashSizeAndDedupesCalls() {
        assertThrows(IllegalArgumentException::class.java) { VkRelayProtocol.hash("A".repeat(20),"csqtt") }
        assertEquals(1,VkRelayProtocol.calls(listOf(hash,hash),"qwdtt").size)
        assertEquals(hash,VkRelayProtocol.hash(hash,"wdtt"))
    }
    @Test fun newDeploymentGetsNewSixWhileSameOperationIsIdempotent() {
        val memory=Memory();var requests=0
        val account=VkRelayAccount(memory,{ requests++;JSONObject().put("response",JSONObject().put("join_link","https://vk.ru/call/join/"+hash+requests)) },{})
        account.link(VkRelayProtocol.Authorization("fixture-token","42",3600))
        val first=account.sixCallsFor("deploy:first","qwdtt")
        val second=account.sixCallsFor("deploy:second","qwdtt")
        assertEquals(12,requests);assertTrue(first.intersect(second.toSet()).isEmpty())
        assertEquals(first,account.sixCallsFor("deploy:first","qwdtt"));assertEquals(12,requests)
    }
    @Test fun operationRetryResumesItsPartialGroupAfterBackupRoundTrip() {
        val memory=Memory();var requests=0
        val account=VkRelayAccount(memory,{ requests++;if(requests==3) throw java.io.IOException("fixture");JSONObject().put("response",JSONObject().put("join_link","https://vk.ru/call/join/"+hash+requests)) },{})
        account.link(VkRelayProtocol.Authorization("fixture-token","42",3600))
        assertThrows(java.io.IOException::class.java) { account.sixCallsFor("deploy:retry","qwdtt") }
        val restored=Memory(memory.snapshot());AndroidDeployBackupSettings.validate(restored.snapshot())
        val retry=VkRelayAccount(restored,{ requests++;JSONObject().put("response",JSONObject().put("join_link","https://vk.ru/call/join/"+hash+requests)) },{})
        assertEquals(6,retry.sixCallsFor("deploy:retry","qwdtt").size);assertEquals(7,requests)
        assertEquals(2,memory.get("vkCallGroups").getJSONObject("deploy:retry").getJSONArray("hashes").length())
    }
    @Test fun scopedManualCallsNeedNeitherLoginNorGroupMutation() {
        val memory=Memory();val account=VkRelayAccount(memory,{ error("No API") },{})
        assertEquals(listOf("https://vk.ru/call/join/$hash"),account.resolveFor("deploy:manual",listOf(hash),true,"qwdtt"))
        assertEquals(0,memory.get("vkCallGroups").length());assertFalse(account.linked())
    }
    @Test fun differentRuntimeConnectionsDoNotShareAutomaticGroup() {
        val memory=Memory();var requests=0
        val account=VkRelayAccount(memory,{ requests++;JSONObject().put("response",JSONObject().put("join_link","https://vk.ru/call/join/"+hash+requests)) },{})
        account.link(VkRelayProtocol.Authorization("fixture-token","42",3600))
        val raw=JSONObject().put("type","qwdtt").put("hash_source","auto").put("server","192.0.2.1").put("password","fixture")
        val first=VkRelayRuntime.prepareForConnection("connection:first",raw,account)
        val second=VkRelayRuntime.prepareForConnection("connection:second",raw,account)
        assertNotEquals(first.getJSONArray("hashes").toString(),second.getJSONArray("hashes").toString());assertEquals(12,requests)
        VkRelayRuntime.prepareForConnection("connection:first",raw,account);assertEquals(12,requests)
    }
    @Test fun providerCannotReuseOldCallInNewDeployment() {
        val memory=Memory();var requests=0
        val account=VkRelayAccount(memory,{ requests++;val n=if(requests<=6) requests else 1;JSONObject().put("response",JSONObject().put("join_link","https://vk.ru/call/join/"+hash+n)) },{})
        account.link(VkRelayProtocol.Authorization("fixture-token","42",3600));account.sixCallsFor("deploy:old","qwdtt")
        assertThrows(IllegalStateException::class.java) { account.sixCallsFor("deploy:new","qwdtt") };assertEquals(7,requests)
        assertEquals(0,memory.get("vkCallGroups").getJSONObject("deploy:new").getJSONArray("hashes").length())
    }
    @Test fun anotherOperationsRateLimitDoesNotBlockCompletedGroups() {
        val memory=Memory();var requests=0
        val account=VkRelayAccount(memory,{ requests++;if(requests>6) JSONObject().put("error",JSONObject().put("error_code",29)) else JSONObject().put("response",JSONObject().put("join_link","https://vk.ru/call/join/"+hash+requests)) },{})
        account.link(VkRelayProtocol.Authorization("fixture-token","42",3600))
        val completed=account.sixCallsFor("deploy:complete","qwdtt")
        assertThrows(IllegalStateException::class.java) { account.sixCallsFor("deploy:new","qwdtt") }
        assertEquals(completed,account.sixCallsFor("deploy:complete","qwdtt"));assertEquals(7,requests)
        assertThrows(IllegalStateException::class.java) { account.sixCallsFor("deploy:retry","qwdtt") };assertEquals(7,requests)
    }
    @Test fun deploymentCallPoolsRespectActualAndroidImportLimits() {
        val hashes=(0 until 64).map { n -> java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { i -> if(i==0) n.toByte() else 0 }) }
        for(kind in listOf("qwdtt","wdtt","csqtt"))for(count in listOf(7,33,64)) {
            assertEquals(count,VkRelayProtocol.calls(hashes.take(count),kind).size)
            val target=AndroidDeployTarget("192.0.2.1",sshPassword="fixture",options=JSONObject().put("relay_kind",kind).put("vk_calls",JSONArray(hashes.take(count))))
            AndroidDeployPlan.validate("swg",target)
            assertEquals(count,AndroidDeployPlan.normalizedOptions(target).getJSONArray("vk_calls").length())
        }
    }
    @Test fun manualProbeReadsOnlyGlobalChoiceAndWritesNothing() {
        val persistence=object : VkRelayPersistence {
            override fun get(section: String): JSONObject =
                if(section=="vkSettings")JSONObject()else error("No account credential reads")
            override fun update(section: String,change: (JSONObject) -> Unit) = error("No writes")
            override fun remove(section: String) = error("No writes")
        }
        val raw=JSONObject().put("type","qwdtt").put("hash_source","auto").put("hashes",JSONArray(listOf(hash)))
        val ready=VkRelayRuntime.prepareForProbe(raw,VkRelayAccount(persistence,{ error("No API") },{}))
        assertEquals("manual",ready.getString("hash_source"));assertEquals("auto",raw.getString("hash_source"))
    }
    @Test fun missingAndPartialAutoProbeNeverCreateOrMutateCalls() {
        val memory=Memory();val account=VkRelayAccount(memory,{ error("No API") },{})
        account.link(VkRelayProtocol.Authorization("fixture-token","42",3600))
        val raw=JSONObject().put("type","qwdtt").put("hash_source","auto")
        val before=memory.snapshot().toString()
        val missing=assertThrows(IllegalStateException::class.java) { VkRelayRuntime.prepareForProbeConnection("connection:probe",raw,account) }
        assertTrue(missing.message.orEmpty().contains("Сначала включите подключение"));assertEquals(before,memory.snapshot().toString())
        memory.update("vkCallGroups") { it.put("connection:probe",JSONObject().put("owner","42").put("kind","qwdtt").put("createdAt",1).put("hashes",JSONArray(listOf(hash)))) }
        val partial=memory.snapshot().toString()
        assertThrows(IllegalStateException::class.java) { VkRelayRuntime.prepareForProbeConnection("connection:probe",raw,account) };assertEquals(partial,memory.snapshot().toString())
    }
    @Test fun completedAutoProbeUsesSameConnectionGroupReadOnly() {
        val memory=Memory();var calls=0
        val account=VkRelayAccount(memory,{ calls++;JSONObject().put("response",JSONObject().put("join_link","https://vk.ru/call/join/"+hash+calls)) },{})
        account.link(VkRelayProtocol.Authorization("fixture-token","42",3600))
        val raw=JSONObject().put("type","qwdtt").put("server","192.0.2.1").put("password","fixture").put("hash_source","auto")
        val connection=VkRelayRuntime.prepare(raw,account);val before=memory.snapshot().toString()
        val readOnly=object : VkRelayPersistence {
            override fun get(section: String)=memory.get(section)
            override fun update(section: String,change: (JSONObject) -> Unit)=error("Probe writer")
            override fun remove(section: String)=error("Probe writer")
        }
        val probe=VkRelayRuntime.prepareForProbe(raw,VkRelayAccount(readOnly,{error("Probe API")},{}))
        assertEquals(connection.getJSONArray("hashes").toString(),probe.getJSONArray("hashes").toString());assertEquals(6,calls);assertEquals(before,memory.snapshot().toString())
        memory.update("vk") { it.put("user","another-owner") }
        val changed=memory.snapshot().toString()
        assertThrows(IllegalStateException::class.java) { VkRelayRuntime.prepareForProbe(raw,VkRelayAccount(readOnly,{error("Probe API")},{})) };assertEquals(changed,memory.snapshot().toString())
    }
    @Test fun probeCannotFallBackToDefaultSourceOrUnrelatedCompleteGroup() {
        val memory=Memory();val account=VkRelayAccount(memory,{error("No API")},{})
        account.link(VkRelayProtocol.Authorization("fixture-token","42",3600));account.setDefaultSource(VkRelayProtocol.HashSource.AUTOMATIC)
        memory.update("vkCallGroups") { it.put("connection:other",JSONObject().put("owner","42").put("kind","qwdtt").put("createdAt",1).put("hashes",JSONArray((1..6).map { hash+it }))) }
        val before=memory.snapshot().toString()
        assertThrows(IllegalStateException::class.java) { VkRelayRuntime.prepareForProbeConnection("connection:missing",JSONObject().put("type","qwdtt").put("hash_source","auto"),account) }
        assertThrows(IllegalArgumentException::class.java) { VkRelayRuntime.prepareForProbe(JSONObject().put("type","qwdtt"),account) }
        assertEquals(before,memory.snapshot().toString())
    }
    @Test fun missingOwnerCannotBeLinkedOrAllocateAutomaticGroups() {
        val callback="https://oauth.vk.com/blank.html#access_token=fixture&state=state"
        assertNull(VkRelayProtocol.authorization(callback,"state"))
        assertNull(VkRelayProtocol.authorization(callback+"&user_id=not-a-vk-id","state"))
        val memory=Memory();val account=VkRelayAccount(memory,{error("No API")},{})
        assertThrows(IllegalArgumentException::class.java) { account.link(VkRelayProtocol.Authorization("fixture-token","",3600)) }
        assertEquals(0,memory.snapshot().length())
        memory.update("vk") { it.put("token","fixture-token").put("user","").put("expires",Long.MAX_VALUE) }
        val before=memory.snapshot().toString()
        assertThrows(IllegalStateException::class.java) { account.sixCallsFor("connection:unbound","qwdtt") }
        assertThrows(IllegalStateException::class.java) { account.cachedSixFor("connection:unbound","qwdtt") }
        assertEquals(before,memory.snapshot().toString())
    }
}
