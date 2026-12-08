package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class ClientPrimaryProbeTest {
    private fun id(value: Int) = value.toString(16).padStart(64, '0')

    private fun config() = JSONObject().put("inbounds", JSONArray().put(JSONObject().put("type", "tun")))
        .put("experimental", JSONObject().put("clash_api", JSONObject().put("external_controller", "0.0.0.0:9090")))
        .put("ntp", JSONObject().put("enabled", true)).put("services", JSONArray().put(JSONObject().put("type", "ssm-api")))
        .put("dns", JSONObject().put("servers", JSONArray().put("unchanged.invalid")))
        .put("outbounds", JSONArray().put(JSONObject().put("type", "socks").put("tag", "carrier")
            .put("server", "127.0.0.1").put("server_port", 1).put("version", "5")
            .put("opaque", JSONObject().put("secret", "original-secret")))
            .put(JSONObject().put("type", "trojan").put("tag", "ordinary").put("password", "keep-original")
                .put("tls", JSONObject().put("server_name", "unchanged.invalid"))))

    @Test fun privateIngressPreservesAllOutboundDataAndNeverMutatesSource() {
        val original = config()
        val before = original.toString()
        val first = ClientPrimaryProbeConfig.isolated(original, 43210)
        val second = ClientPrimaryProbeConfig.isolated(original, 43211)
        assertEquals(before, original.toString())
        assertEquals(original.getJSONArray("outbounds").toString(), first.getJSONArray("outbounds").toString())
        assertEquals(original.getJSONObject("dns").toString(), first.getJSONObject("dns").toString())
        assertFalse(first.has("experimental")); assertFalse(first.has("services")); assertFalse(first.has("ntp"))
        val inbound = first.getJSONArray("inbounds").getJSONObject(0)
        assertEquals(1, first.getJSONArray("inbounds").length())
        assertEquals("mixed", inbound.getString("type")); assertEquals("127.0.0.1", inbound.getString("listen"))
        assertEquals(43210, inbound.getInt("listen_port"))
        val credentials = inbound.getJSONArray("users").getJSONObject(0)
        assertTrue(credentials.getString("password").isNotEmpty())
        assertNotEquals(credentials.toString(), second.getJSONArray("inbounds").getJSONObject(0).getJSONArray("users").getJSONObject(0).toString())
    }

    @Test fun eachCarrierStartsFromOriginalSnapshotAndOnlyItsOwnBridgeChanges() {
        val original = config()
        val before = original.toString()
        val first = ClientPrimaryProbeConfig.carrier(original, "carrier", 23456, "one", "secret-one")
        val second = ClientPrimaryProbeConfig.carrier(original, "carrier", 23457, "two", "secret-two")
        assertEquals(before, original.toString())
        assertEquals("one", first.getJSONArray("outbounds").getJSONObject(0).getString("username"))
        assertEquals("two", second.getJSONArray("outbounds").getJSONObject(0).getString("username"))
        assertEquals("original-secret", second.getJSONArray("outbounds").getJSONObject(0).getJSONObject("opaque").getString("secret"))
        assertEquals(original.getJSONArray("outbounds").getJSONObject(1).toString(), second.getJSONArray("outbounds").getJSONObject(1).toString())
        assertThrows(IllegalArgumentException::class.java) { ClientPrimaryProbeConfig.carrier(original, "ordinary", 10, "", "") }
        assertThrows(IllegalArgumentException::class.java) { ClientPrimaryProbeConfig.carrier(original, "missing", 10, "", "") }
    }

    @Test fun admissionIsolatesRejectedTransportsAndRetainsTheUnchangedValidBatch() {
        val source=config()
        val nodes=source.getJSONArray("outbounds")
        nodes.put(JSONObject().put("tag","bad-http").put("type","vless")
            .put("transport",JSONObject().put("type","xhttp")))
        nodes.put(JSONObject().put("tag","bad-reality").put("type","vless")
            .put("tls",JSONObject().put("reality",JSONObject().put("enabled",true))))
        nodes.put(JSONObject().put("tag","group").put("type","selector").put("default","bad-http")
            .put("outbounds",JSONArray(listOf("ordinary","carrier","bad-http","bad-reality"))))
        val original=source.toString()
        val admission=ClientPrimaryProbeConfig.admit(source,listOf("ordinary","bad-http","bad-reality")){candidate->
            val outbounds=candidate.getJSONArray("outbounds")
            val byTag=(0 until outbounds.length()).map(outbounds::getJSONObject).associateBy {it.getString("tag")}
            val members=byTag.getValue("group").getJSONArray("outbounds")
            assertTrue((0 until members.length()).all {members.getString(it) in byTag})
            byTag.keys.none {it.startsWith("bad-")}
        }
        assertEquals(setOf("ordinary"),admission.accepted)
        assertEquals(mapOf("bad-http" to "CONFIG_XHTTP","bad-reality" to "CONFIG_REALITY"),admission.rejected)
        val admitted=ClientPrimaryProbeConfig.subset(source,admission.rejected.keys).getJSONArray("outbounds")
        assertEquals(nodes.getJSONObject(0).toString(),admitted.getJSONObject(0).toString())
        assertEquals(nodes.getJSONObject(1).toString(),admitted.getJSONObject(1).toString())
        assertFalse(admitted.getJSONObject(2).has("default"))
        assertEquals(original,source.toString())
    }

    @Test fun xhttpExtraOptionsUseTheNativeSchemaWithoutLosingOriginalValues() {
        val original=JSONObject("""{"type":"vless","transport":{"type":"xhttp","path":"/outer","extra":{"path":"/ignored","xPaddingBytes":"100-750","scMaxEachPostBytes":800,"noGRPCHeader":true,"xmux":{"maxConnections":"1-3","hKeepAlivePeriod":12},"headers":{"Example":"value"}}}}""")
        val input=JSONObject().put("outbounds",JSONArray().put(original))
        val runtime=JSONObject(ClientPrimarySelection.envelope(input,false,false)).getJSONObject("config")
            .getJSONArray("outbounds").getJSONObject(0).getJSONObject("transport")
        assertFalse(runtime.has("extra"))
        assertEquals("/outer",runtime.getString("path"))
        assertEquals("100-750",runtime.getString("x_padding_bytes"))
        assertEquals("800",runtime.getString("sc_max_each_post_bytes"))
        assertTrue(runtime.getBoolean("no_grpc_header"))
        assertEquals("1-3",runtime.getJSONObject("xmux").getString("max_connections"))
        assertEquals(12,runtime.getJSONObject("xmux").getInt("h_keep_alive_period"))
        assertEquals("value",runtime.getJSONObject("headers").getString("Example"))
        assertTrue(original.getJSONObject("transport").has("extra"))
        val unsupported=JSONObject("""{"transport":{"type":"xhttp","extra":{"downloadSettings":{"address":"test.invalid"}}}}""")
        val before=unsupported.toString()
        SingBoxXhttpOptions.normalize(unsupported)
        assertEquals(before,unsupported.toString())
    }

    @Test fun xrayVisionUdp443UsesNativeVisionWithoutRewritingTheProfile() {
        val node=JSONObject().put("type","vless").put("flow","xtls-rprx-vision-udp443")
        val source=JSONObject().put("outbounds",JSONArray().put(node))
        val tuned=CoreTuningConfig.applyTransportOnly(source,CoreTuningSettings(muxDefault=true))
        val runtime=JSONObject(ClientPrimarySelection.envelope(tuned,false,false)).getJSONObject("config")
            .getJSONArray("outbounds").getJSONObject(0)
        assertEquals("xtls-rprx-vision",runtime.getString("flow"))
        assertFalse(runtime.has("multiplex"))
        assertEquals("xtls-rprx-vision-udp443",node.getString("flow"))
    }

    @Test fun quicGetsAnEarlySlotWithoutChangingTheRequestedServers(){
        val config=JSONObject("""{"outbounds":[{"tag":"a","type":"vless"},{"tag":"b","type":"hysteria2"},{"tag":"c","type":"trojan"},{"tag":"d","type":"tuic"}]}""")
        val scope=listOf("1" to "a","2" to "b","3" to "c","4" to "d","5" to "endpoint")
        assertEquals(listOf(scope[1],scope[3],scope[0],scope[2],scope[4]),
            ClientPrimaryProbeConfig.prioritizeHandshakes(config,scope))
    }

    @Test fun coldChecksStartMultiStageTransportsBeforePlainTls() {
        val config = JSONObject("""{"outbounds":[{"tag":"tls","type":"trojan"},{"tag":"xhttp","transport":{"type":"xhttp"}},{"tag":"reality","tls":{"reality":{"enabled":true}}},{"tag":"quic","type":"hysteria2"}]}""")
        val scope = listOf("1" to "tls", "2" to "xhttp", "3" to "reality", "4" to "quic")
        assertEquals(listOf(scope[1], scope[2], scope[3], scope[0]),
            ClientPrimaryProbeConfig.prioritizeHandshakes(config, scope))
    }

    @Test fun exactXrayFingerprintAliasesApplyOnlyToTheSingBoxRuntime() {
        val defaults = listOf("hellochrome_auto", "helloios_auto", "helloandroid_11_okhttp", "hellochrome_133")
        val outbounds = JSONArray(defaults.map { name ->
            JSONObject().put("type", "vless").put("tls", JSONObject().put("utls",
                JSONObject().put("enabled", true).put("fingerprint", name)))
        })
        val config = JSONObject().put("outbounds", outbounds)
        val runtime = JSONObject(ClientPrimarySelection.envelope(config, false, false))
            .getJSONObject("config").getJSONArray("outbounds")
        fun names(rows: JSONArray) = (0 until rows.length()).map { index ->
            rows.getJSONObject(index).getJSONObject("tls").getJSONObject("utls").getString("fingerprint")
        }
        assertEquals(listOf("chrome", "ios", "android", "hellochrome_133"), names(runtime))
        assertEquals(defaults, names(outbounds))
    }

    @Test fun indexedAdmissionUsesTheNewIndexAfterEachRemovalAndRejectsAmbiguousHints(){
        val source=JSONObject("""{"outbounds":[{"tag":"base"},{"tag":"a","transport":{"type":"xhttp"}},{"tag":"b","tls":{"reality":{"enabled":true}}},{"tag":"c"}]}""")
        val tags=listOf("a","b","c")
        var checks=0
        val rejected=ClientPrimaryProbeConfig.admitIndexed(source,tags,"outbound_1"){snapshot->
            val nodes=snapshot.getJSONArray("outbounds")
            if(++checks==1){
                assertEquals("b",nodes.getJSONObject(1).getString("tag"))
                "outbound_1"
            }else{
                assertEquals("c",nodes.getJSONObject(1).getString("tag"))
                null
            }
        }
        assertEquals(mapOf("a" to "CONFIG_XHTTP","b" to "CONFIG_REALITY"),rejected)
        assertEquals(2,checks)
        assertNull(ClientPrimaryProbeConfig.admitIndexed(source,tags,"outbound_0"){error("Unscoped node")})
        assertNull(ClientPrimaryProbeConfig.admitIndexed(source,tags,"outbound_1"){"config"})
    }

    @Test fun shortFailureDoesNotHidePreviousSlowHandshake() {
        val config = JSONObject("""{"outbounds":[]}""")
        val scope = listOf("a" to "one", "b" to "two")
        val hints = ClientPrimaryProbeConfig.mergeRecentDurations(mapOf("a" to 900L, "b" to 120L),
            mapOf("b" to 10_000L, "removed" to 8_000L))
        assertEquals(mapOf("a" to 900L, "b" to 10_000L), hints)
        assertEquals(scope.reversed(), ClientPrimaryProbeConfig.prioritizeHandshakes(config, scope, hints))
    }

    @Test fun recentSlowChecksGetAnEarlySlotWithoutSkippingAnyServers(){
        val config=JSONObject("""{"outbounds":[{"tag":"a","type":"vless"},{"tag":"b","type":"hysteria2"},{"tag":"c","type":"trojan"}]}""")
        val scope=listOf("1" to "a","2" to "b","3" to "c")
        assertEquals(listOf(scope[2],scope[1],scope[0]),
            ClientPrimaryProbeConfig.prioritizeHandshakes(config,scope,mapOf("1" to 100L,"3" to 10_000L)))
    }

    @Test fun xhttpIgnoresOnlyTheUnsupportedIntegerKeepAliveExtension(){
        val source=JSONObject("""{"keepAlivePeriod":19,"hKeepAlivePeriod":12,"maxConnections":"1-3"}""")
        val mapped=requireNotNull(SingBoxXhttpOptions.rewriteLegacyXmux(source))
        assertEquals(19,source.getInt("keepAlivePeriod"))
        assertFalse(mapped.has("keepAlivePeriod"))
        assertEquals(12,mapped.getInt("hKeepAlivePeriod"))
        assertEquals("1-3",mapped.getString("maxConnections"))
        val unknown=JSONObject("""{"keepAlivePeriod":"unexpected","otherOption":4}""")
        assertEquals(unknown.toString(),SingBoxXhttpOptions.rewriteLegacyXmux(unknown).toString())
    }

    @Test fun rawXhttpAdmissionChecksTheCombinedConfigAndEachSuspectInIsolation() {
        val source = JSONObject("""{"outbounds":[{"tag":"base"},
            {"tag":"good","transport":{"type":"xhttp","extra":{"sessionKey":"example"}}},
            {"tag":"bad1","transport":{"type":"xhttp","extra":{"unknownOption":1}}},
            {"tag":"bad2","transport":{"type":"xhttp","extra":{"unknownOption":2}}},
            {"tag":"ordinary"}]}""")
        val tags = listOf("good","bad1","bad2","ordinary")
        val normalized = JSONObject(ClientPrimarySelection.envelope(source,false,false)).getJSONObject("config")
        val validated = mutableListOf<List<String>>()
        val rejected = ClientPrimaryProbeConfig.admitRawXhttpExtra(source,normalized,tags) { snapshot ->
            val outbounds = snapshot.getJSONArray("outbounds")
            val selected = (0 until outbounds.length()).map { outbounds.getJSONObject(it).getString("tag") }
            validated.add(selected)
            selected.none { it.startsWith("bad") }
        }
        assertEquals(mapOf("bad1" to "CONFIG_XHTTP","bad2" to "CONFIG_XHTTP"),rejected)
        assertEquals(listOf(listOf("base","good","ordinary"),listOf("base","bad1"),listOf("base","bad2")),validated)
        assertEquals(5,source.getJSONArray("outbounds").length())
    }

    @Test fun rawXhttpAdmissionDefersWhenTheRetainedSetFailsOrASuspectIsNotProven() {
        val source = JSONObject("""{"outbounds":[
            {"tag":"suspect","transport":{"type":"xhttp","extra":{"unknownOption":1}}},
            {"tag":"ordinary"}]}""")
        val tags = listOf("suspect","ordinary")
        val normalized = JSONObject(ClientPrimarySelection.envelope(source,false,false)).getJSONObject("config")
        var checks = 0
        assertNull(ClientPrimaryProbeConfig.admitRawXhttpExtra(source,normalized,tags) {
            checks++
            false
        })
        assertEquals(1,checks)
        for (suspectResult in listOf(true,null)) {
            checks = 0
            assertNull(ClientPrimaryProbeConfig.admitRawXhttpExtra(source,normalized,tags) {
                if (++checks == 1) true else suspectResult
            })
            assertEquals(2,checks)
        }
    }

    @Test fun xhttpSessionAliasesKeepTheSamePlacementAndKeyInBothCores(){
        val node=JSONObject("""{"type":"vless","server":"example.invalid","server_port":443,"uuid":"11111111-1111-4111-8111-111111111111","transport":{"type":"xhttp","extra":{"sessionPlacement":"header","sessionKey":"Example"}}}""")
        val native=JSONObject(node.toString()).also(SingBoxXhttpOptions::normalize).getJSONObject("transport")
        assertEquals("header",native.getString("session_placement"))
        assertEquals("Example",native.getString("session_key"))
        val converted=XrayConfig.fromSingBox(node).getJSONObject("streamSettings")
            .getJSONObject("xhttpSettings").getJSONObject("extra")
        assertEquals("header",converted.getString("sessionIDPlacement"))
        assertEquals("Example",converted.getString("sessionIDKey"))
        assertFalse(converted.has("sessionPlacement"))
        val conflicting=JSONObject(node.toString())
        conflicting.getJSONObject("transport").getJSONObject("extra").put("sessionIDKey","Other")
        assertThrows(IllegalArgumentException::class.java){XrayConfig.fromSingBox(conflicting)}
        assertEquals("Example",node.getJSONObject("transport").getJSONObject("extra").getString("sessionKey"))
    }


    @Test fun xhttpLegacyXmuxLimitIsConvertedWithoutRoundingOrSilencingConflicts(){
        val limit=JSONObject("""{"cMaxLifetimeMs":12000,"maxConnections":3}""")
        val migrated=requireNotNull(SingBoxXhttpOptions.rewriteLegacyXmux(limit))
        assertEquals(12,migrated.getInt("hMaxReusableSecs"))
        assertEquals(3,migrated.getInt("maxConnections"))
        assertFalse(migrated.has("cMaxLifetimeMs"))
        assertTrue(limit.has("cMaxLifetimeMs"))
        val zero=JSONObject("""{"cMaxLifetimeMs":0,"hMaxReusableSecs":"1800-3000"}""")
        assertEquals("1800-3000",SingBoxXhttpOptions.rewriteLegacyXmux(zero)?.getString("hMaxReusableSecs"))
        assertNull(SingBoxXhttpOptions.rewriteLegacyXmux(JSONObject("""{"cMaxLifetimeMs":12500}""")))
        assertNull(SingBoxXhttpOptions.rewriteLegacyXmux(JSONObject("""{"cMaxLifetimeMs":12000,"hMaxReusableSecs":7}""")))
    }

    @Test fun all256ParallelResultsAreCoveredAndProgressIsExactlyOnceAndOrdered() {
        val ids = (0 until 256).map(::id)
        val events = mutableListOf<Triple<Int, String, Long>>()
        val results = ClientPrimaryProbeResults(ids) { count, key, delay -> events.add(Triple(count, key, delay)) }
        val workers = Executors.newFixedThreadPool(4)
        try {
            ids.forEachIndexed { index, key -> workers.submit { results.record(key, index.toLong()); results.record(key, -1) } }
            workers.shutdown()
            assertTrue(workers.awaitTermination(10, TimeUnit.SECONDS))
            val complete = results.finish()
            assertEquals(ids.toSet(), complete.keys)
            ids.forEachIndexed { index, key -> assertEquals(index.toLong(), complete.getValue(key)) }
            assertEquals((1..256).toList(), events.map { it.first })
            assertEquals(256, events.map { it.second }.toSet().size)
        } finally { workers.shutdownNow() }
    }

    @Test fun cancellationAndFailuresFillEveryUnmeasuredIdWithoutOverwritingSuccesses() {
        val ids = (0 until 256).map(::id)
        val events = mutableListOf<String>()
        val results = ClientPrimaryProbeResults(ids) { _, key, _ -> events.add(key) }
        results.record(id(0), 0); results.record(id(1), 37); results.record(id(2), -9)
        val complete = results.finish()
        assertEquals(256, complete.size); assertEquals(256, events.size)
        assertEquals(0L, complete[id(0)]); assertEquals(37L, complete[id(1)])
        assertTrue(ids.drop(2).all { complete[it] == -1L })
        results.finish(); results.record(id(0), -1)
        assertEquals(256, events.size)
        assertThrows(IllegalArgumentException::class.java) { results.record(id(256), 1) }
    }

    @Test fun incompleteBatchSnapshotNeverEmitsFakeFailedAttempts() {
        val events = mutableListOf<String>()
        val results = ClientPrimaryProbeResults(listOf(id(0), id(1), id(2))) { _, key, _ -> events.add(key) }
        results.record(id(0), 15)
        results.record(id(1), -1)
        assertEquals(mapOf(id(0) to 15L, id(1) to -1L), results.completedValues())
        assertEquals(listOf(id(0), id(1)), events)
    }

    @Test fun receiverFailureCannotInterruptFullCoverageAndInvalidRequestsFailClosed() {
        val results = ClientPrimaryProbeResults(listOf(id(0), id(1))) { _, _, _ -> throw IllegalStateException("receiver closed") }
        results.record(id(0), 1)
        assertEquals(mapOf(id(0) to 1L, id(1) to -1L), results.finish())
        for (ids in listOf(emptyList(), listOf(id(1), id(1)), (0..256).map(::id), listOf("secret-url"))) {
            val error = assertThrows(IllegalArgumentException::class.java) { ClientPrimaryProbeResults(ids) { _, _, _ -> } }
            assertEquals("PROBE_SERVER_IDS", error.message)
        }
    }

    @Test fun recreatedServiceQuiesceCancelsOriginalRunAndWaitsForItsNativeCleanup() {
        val lifetime = ClientPrimaryProbeLifecycle()
        var cancelled = false
        val run = requireNotNull(lifetime.begin { cancelled = true })
        var acknowledged = false
        var returned: Map<String, Long>? = null
        // A new service instance uses the same process-wide lifetime after stopService.
        lifetime.quiesce { cleaned, values -> acknowledged = cleaned; returned = values }
        assertTrue(cancelled); assertFalse(acknowledged)
        assertNull(lifetime.begin { fail("must not replace a still cleaning run") })
        val full = (0 until 256).associate { id(it) to if (it == 0) 17L else -1L }
        lifetime.finish(run, true, full)
        assertTrue(acknowledged); assertEquals(full, returned)
        lifetime.quiesce { cleaned, values -> assertTrue(cleaned); assertEquals(full, values) }
        assertNotNull(lifetime.begin { })
    }

    @Test fun failedNativeCleanupNeverBecomesAnIdleSuccessAcknowledgement() {
        val lifetime = ClientPrimaryProbeLifecycle()
        val run = requireNotNull(lifetime.begin { })
        val replies = mutableListOf<Boolean>()
        lifetime.quiesce { cleaned, _ -> replies.add(cleaned) }
        assertTrue(replies.isEmpty())
        lifetime.finish(run, false, mapOf(id(0) to -1L))
        lifetime.quiesce { cleaned, values -> replies.add(cleaned); assertEquals(setOf(id(0)), values.keys) }
        assertEquals(listOf(false, false), replies)
        assertNull(lifetime.begin { })
    }

    @Test fun multipleQuiesceWaitersAndDisconnectedReceiversCannotLoseCleanupAcknowledgement() {
        val lifetime = ClientPrimaryProbeLifecycle()
        var cancellations = 0
        val run = requireNotNull(lifetime.begin { cancellations++ })
        var delivered = false
        lifetime.quiesce { _, _ -> throw IllegalStateException("receiver disconnected") }
        lifetime.quiesce { cleaned, _ -> delivered = cleaned }
        assertEquals(2, cancellations); assertFalse(delivered)
        lifetime.finish(run, true, emptyMap())
        assertTrue(delivered)
        assertThrows(IllegalStateException::class.java) { lifetime.finish(run, true, emptyMap()) }
    }
}
