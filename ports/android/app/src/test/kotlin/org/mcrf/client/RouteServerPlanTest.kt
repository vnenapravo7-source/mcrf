package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Source only until the WHOLE P2 batch is ready. No network, modules or TUN. */
class RouteServerPlanTest {
    private fun server(name:String,type:String="socks")=ServerImport.Server("owned-route-$name-$type",name,type,"$name.example.test",443,
        JSONObject().put("type",type).put("server","$name.example.test").put("server_port",443),null,null)
    private fun rule(id:String,host:String,entry:ServerImport.Server?=null)=JSONObject().put("id",id).put("name",id)
        .put("text",host).put("mode","addresses").put("target","proxy").put("enabled",true)
        .apply {entry?.let {put(RouteServerPlan.KEY,it.id)}}
    private fun state(vararg rules:JSONObject)=RouteRules.defaults().put("rules",JSONArray(rules.toList()))
    private fun base(main:ServerImport.Server):JSONObject {
        val config=ServerImport.build(listOf(main),main.id,false,60,50,"Cloudflare")
        DnsConfig.applyGenerated(config,DnsConfig.defaults())
        return ProfileConfig.build(config.toString(),true,10808)
    }
    private fun nodes(config:JSONObject,key:String)=config.optJSONArray(key)?.let {a->(0 until a.length()).map {a.getJSONObject(it)}}?:emptyList()
    private fun routed(config:JSONObject,host:String)=nodes(config.getJSONObject("route"),"rules")
        .single {it.optJSONArray("domain_suffix")?.optString(0)==host}

    private fun trojan(name:String,host:String="$name.example.test")=
        ServerImport.read("trojan://test-password@$host:443#$name").single()

    @Test fun packetExitIsOnlyCompiledForAnOwnedNativeBinding() {
        val key=java.util.Base64.getEncoder().encodeToString(ByteArray(32){(it+1).toByte()})
        fun wg(host:String)=ServerImport.read(WireGuardProfile.parse(
            "[Interface]\nPrivateKey=$key\nAddress=10.77.0.2/32\n[Peer]\nPublicKey=$key\nEndpoint=$host:51820\nAllowedIPs=0.0.0.0/0\n"
        ).link()).single()
        val entry=trojan("entry","192.0.2.10")
        val exit=wg("198.51.100.40")
        val routing=state().put(RouteServerPlan.DEFAULT_EXIT,exit.id)
        assertTrue(RouteServerPlan.wireGuardExitEligible(exit))
        assertFalse(RouteServerPlan.chainEligible(exit))
        assertThrows(IllegalArgumentException::class.java) { RouteServerPlan(routing,listOf(entry,exit)) }
        val plan=RouteServerPlan(routing,listOf(entry,exit),nativeExitId=exit.id)
        val compiled=plan.append(base(entry))
        val placeholder=nodes(compiled,"outbounds").single {it.optString("tag")==plan.defaultOutbound}
        assertEquals("socks",placeholder.getString("type"))
        assertEquals("127.0.0.1",placeholder.getString("server"))
        assertTrue(nodes(compiled,"endpoints").isEmpty())
        assertFalse(compiled.toString().contains(key))
        assertEquals("198.51.100.40",NativeDefaultExit.wireGuardExitDial(exit,entry))
        assertThrows(IllegalArgumentException::class.java) { NativeDefaultExit.wireGuardExitDial(wg("exit.example.test"),entry) }
        assertThrows(IllegalArgumentException::class.java) { NativeDefaultExit.wireGuardExitDial(exit,exit) }

        val singBox=RouteServerPlan(routing,listOf(entry,exit),singBoxPacketExit=true)
        val linked=singBox.append(base(entry))
        val endpoint=nodes(linked,"endpoints").single()
        assertEquals(singBox.defaultOutbound,endpoint.getString("tag"))
        assertEquals(ServerImport.tag(entry),endpoint.getString("detour"))
        singBox.requireChainedTopology(linked,ServerImport.tag(entry))
        endpoint.put("detour","direct")
        assertThrows(IllegalArgumentException::class.java) {singBox.requireChainedTopology(linked,ServerImport.tag(entry))}
        val tcpOnly=ServerImport.read("http://192.0.2.80:80#tcp-only").single()
        assertThrows(IllegalArgumentException::class.java) {RouteServerPlan(routing,listOf(tcpOnly,exit),singBoxPacketExit=true).append(base(tcpOnly))}
        val wgInput=wg("198.51.100.41")
        val wgChain=RouteServerPlan(routing,listOf(wgInput,exit),singBoxPacketExit=true)
        val twoPackets=wgChain.append(base(wgInput))
        assertEquals(2,nodes(twoPackets,"endpoints").size)
        assertEquals(ServerImport.tag(wgInput),nodes(twoPackets,"endpoints").single {it.optString("tag")==wgChain.defaultOutbound}.getString("detour"))
        wgChain.requireChainedTopology(twoPackets,ServerImport.tag(wgInput))
    }

    @Test fun unverifiedNamedSocksCannotBecomeThePacketRelay() {
        val id=trojan("entry").id
        val unknown=BsNativeRoutingSnapshot.Egress(id,12345,"owned-entry-user","owned-entry-password")
        assertThrows(IllegalArgumentException::class.java) { unknown.asPacketRelay("198.51.100.40:51820") }
        val verified=BsNativeRoutingSnapshot.Egress(id,12345,"owned-entry-user","owned-entry-password",verifiedUdpRelay=true)
        val relay=verified.asPacketRelay("198.51.100.40:51820")
        assertEquals(12345,relay.port)
        assertEquals("198.51.100.40:51820",relay.peerAddress())
        assertFalse(relay.toString().contains("owned-entry-password"))
        assertEquals(unknown.binding().toString(),verified.binding().toString())
    }

    @Test fun recoveryKeepsTheOriginalExitDecisionAndServerParameters() {
        val main=trojan("entry","192.0.2.10")
        val exit=trojan("exit","192.0.2.11")
        val servers=listOf(main,exit)
        val direct=state()
        val linked=state().put(RouteServerPlan.DEFAULT_EXIT,exit.id)
        val noExit=NativeDefaultExit.RecoverySelection.capture(direct,main,servers)
        noExit.requireCurrent(direct,main,servers)
        assertThrows(IllegalArgumentException::class.java) {noExit.requireCurrent(linked,main,servers)}
        val chain=NativeDefaultExit.RecoverySelection.capture(linked,main,servers)
        chain.requireCurrent(linked,main,servers)
        assertThrows(IllegalArgumentException::class.java) {chain.requireCurrent(direct,main,servers)}
        val externalEntry=NativeDefaultExit.RecoverySelection.capture(linked,null,servers)
        externalEntry.requireCurrent(linked,null,servers)
        requireNotNull(exit.outbound).put("password","changed")
        assertThrows(IllegalArgumentException::class.java) {chain.requireCurrent(linked,main,servers)}
        assertThrows(IllegalArgumentException::class.java) {externalEntry.requireCurrent(linked,null,servers)}
        requireNotNull(main.outbound).put("password","changed")
        assertThrows(NativeDefaultExit.RecoveryChanged::class.java) {noExit.requireCurrent(direct,main,servers)}
        assertThrows(NativeDefaultExit.RecoveryChanged::class.java) {noExit.requireCurrent(direct,null,listOf(exit))}
    }

    @Test fun reserveRejectsRouteChangesWithAndWithoutAnExit() {
        val main=trojan("entry","192.0.2.10")
        val exit=trojan("exit","192.0.2.11")
        val servers=listOf(main,exit)
        val routes=state()
        val directBackup=NativeDefaultExit.BackupRoutes(routes,main,servers)
        directBackup.requireCurrent(JSONObject(routes.toString()),main,servers)
        routes.put(RouteServerPlan.DEFAULT_EXIT,exit.id)
        val changed=assertThrows(NativeDefaultExit.RecoveryChanged::class.java) {directBackup.requireCurrent(routes,main,servers)}
        assertFalse(PrimaryFallbackPolicy.canRetryFailure(java.io.IOException(changed)))

        val chainedBackup=NativeDefaultExit.BackupRoutes(routes,main,servers)
        chainedBackup.requireCurrent(JSONObject(routes.toString()),main,servers)
        routes.put("fallback","block")
        assertThrows(NativeDefaultExit.RecoveryChanged::class.java) {chainedBackup.requireCurrent(routes,main,servers)}
    }

    @Test fun nativeExitRejectsAnotherProfileOfTheSameListener() {
        val main=trojan("first","192.0.2.10")
        val alias=trojan("other","192.0.2.10")
        val separate=trojan("third","192.0.2.11")
        assertNotEquals(main.id,alias.id)
        assertFalse(NativeDefaultExit.distinctPeers(main,alias))
        assertTrue(NativeDefaultExit.distinctPeers(main,separate))
    }

    @Test fun xrayAndSingBoxMayShareAWireGuardExitOnlyWithCompatibleVlessEntry() {
        val key=java.util.Base64.getEncoder().encodeToString(ByteArray(32){(it+1).toByte()})
        fun exit(port:Int,awg:String="")=ServerImport.read(WireGuardProfile.parse(
            "[Interface]\nPrivateKey=$key\nAddress=10.77.0.2/32\n$awg[Peer]\nPublicKey=$key\n"+
                "Endpoint=198.51.100.40:$port\nAllowedIPs=0.0.0.0/0\n"
        ).link()).single()
        val entry=ServerImport.read("vless://11111111-2222-4333-8444-555555555555@192.0.2.10:8443?security=tls&sni=entry.example.test#entry").single()
        assertTrue(RouteServerPlan.primaryBackupChainEligible(entry,exit(51820)))
        assertTrue(RouteServerPlan.primaryBackupChainEligible(entry,exit(51820,"Jc=4\nJmin=40\nJmax=70\n")))
        assertFalse(RouteServerPlan.primaryBackupChainEligible(trojan("entry","192.0.2.10"),exit(51820)))
        assertFalse(RouteServerPlan.primaryBackupChainEligible(entry,entry))
        requireNotNull(entry.outbound).put("flow","xtls-rprx-vision")
        assertFalse(RouteServerPlan.primaryBackupChainEligible(entry,exit(443)))
    }

    @Test fun chainedRuleUsesBThroughAAndKeepsOrdinaryBAndDirectSeparate() {
        val main=trojan("main")
        val egress=trojan("egress")
        val chain=rule("chain","chain.example.test",egress).put(RouteServerPlan.VIA_CURRENT,true)
        val ordinary=rule("ordinary","ordinary.example.test",egress)
        val direct=rule("direct","direct.example.test").put("target","direct")
        val source=base(main)
        val settings=state(chain,ordinary,direct)
        val beforeSettings=settings.toString()
        val beforeSource=source.toString()

        val config=RouteRules.apply(source,settings,true,routeServers=listOf(main,egress))
        val mainTag=ServerImport.tag(main)
        val chainTag=RouteServerPlan.viaTag(egress.id)
        val ordinaryTag=RouteServerPlan.tag(egress.id)
        val outputs=nodes(config,"outbounds").associateBy {it.getString("tag")}
        assertEquals(chainTag,routed(config,"chain.example.test").getString("outbound"))
        assertEquals(ordinaryTag,routed(config,"ordinary.example.test").getString("outbound"))
        assertEquals("direct",routed(config,"direct.example.test").getString("outbound"))
        assertEquals(mainTag,config.getJSONObject("route").getString("final"))
        assertEquals(mainTag,outputs.getValue(chainTag).getString("detour"))
        assertEquals(egress.host,outputs.getValue(chainTag).getString("server"))
        assertFalse(outputs.getValue(ordinaryTag).has("detour"))
        assertFalse(outputs.getValue(mainTag).has("detour"))
        assertEquals(beforeSettings,settings.toString())
        assertEquals(beforeSource,source.toString())
    }

    @Test fun separateExitUsesNormalEntryAndKeepsDirectAndExplicitRoutes() {
        val entry = trojan("main")
        val exit = trojan("exit")
        val explicit = server("third")
        val settings = state(rule("proxy", "proxy.example.test"), rule("direct", "direct.example.test").put("target", "direct"),
            rule("specific", "specific.example.test", explicit)).put(RouteServerPlan.DEFAULT_EXIT, exit.id)
        val catalogue = listOf(entry, exit, explicit)
        val config = RouteRules.apply(base(entry), settings, true, routeServers = catalogue)
        val via = RouteServerPlan.viaTag(exit.id)
        assertEquals(via, config.getJSONObject("route").getString("final"))
        assertEquals(via, routed(config, "proxy.example.test").getString("outbound"))
        assertEquals("direct", routed(config, "direct.example.test").getString("outbound"))
        assertEquals(RouteServerPlan.tag(explicit.id), routed(config, "specific.example.test").getString("outbound"))
        assertEquals(ServerImport.tag(entry), nodes(config, "outbounds").single { it.getString("tag") == via }.getString("detour"))
        RouteServerPlan(settings, catalogue).requireChainedTopology(config, ServerImport.tag(entry))
        assertThrows(IllegalArgumentException::class.java) { RouteRules.apply(base(entry), settings, false, routeServers = catalogue) }
        assertThrows(IllegalArgumentException::class.java) { RouteRules.apply(base(exit), settings, true, routeServers = catalogue) }
    }

    @Test fun chainedRuleRejectsMissingUnsupportedAndEquivalentEndpoints() {
        val main=trojan("main")
        val egress=trojan("egress")
        fun chain(server:ServerImport.Server)=rule("chain","chain.example.test",server).put(RouteServerPlan.VIA_CURRENT,true)
        val settings=state(chain(egress))
        assertThrows(IllegalArgumentException::class.java){RouteServerPlan(settings,listOf(main))}
        assertThrows(IllegalArgumentException::class.java){RouteServerPlan(settings,listOf(egress)).append(base(main))}
        assertThrows(IllegalArgumentException::class.java){RouteServerPlan(state(chain(main)),listOf(main)).append(base(main))}
        val alias=ServerImport.read("trojan://different-password@${main.host}:443#alias").single()
        assertThrows(IllegalArgumentException::class.java){RouteServerPlan(state(chain(alias)),listOf(main,alias)).append(base(main))}
        val unsupported=server("plugin", "shadowsocks").also { it.outbound!!.put("plugin", "v2ray-plugin") }
        assertThrows(IllegalArgumentException::class.java){RouteServerPlan(state(chain(unsupported)),listOf(main,unsupported))}
        assertThrows(IllegalArgumentException::class.java){RouteServerPlan(settings,listOf(egress,unsupported)).append(base(unsupported))}
        val tampered=base(main)
        nodes(tampered,"outbounds").single {it.getString("tag")==ServerImport.tag(main)}.put("detour","direct")
        assertThrows(IllegalArgumentException::class.java){RouteServerPlan(settings,listOf(main,egress)).append(tampered)}
    }

    @Test fun nativeExitTargetsTheOwnedNamedSocketAndKeepsDirectRules() {
        val main = trojan("entry")
        val exit = trojan("exit")
        val proxy = rule("proxy", "proxy.example.test")
        val direct = rule("direct", "direct.example.test").put("target", "direct")
        val settings = state(proxy, direct).put(RouteServerPlan.DEFAULT_EXIT, exit.id)
        val exitId = NativeDefaultExit.requireScope(settings, true, main.id)
        val plan = RouteServerPlan(settings, listOf(main, exit), nativeExitId = exitId)
        val config = RouteRules.applyWithPlan(base(main), settings, true, emptyMap(), emptySet(), false, plan,
            nativeBs = true, implicitBootstrapTags = emptySet())
        val tag = RouteServerPlan.tag(exitId)
        assertEquals(tag, config.getJSONObject("route").getString("final"))
        assertEquals(tag, routed(config, "proxy.example.test").getString("outbound"))
        assertEquals("direct", routed(config, "direct.example.test").getString("outbound"))
        assertFalse(nodes(config,"outbounds").any { it.optString("tag") == RouteServerPlan.viaTag(exitId) })
        assertThrows(IllegalArgumentException::class.java) {
            NativeDefaultExit.requireScope(settings, true, exit.id)
        }
        assertThrows(IllegalArgumentException::class.java) {
            NativeDefaultExit.requireScope(state(rule("explicit", "explicit.example.test", exit))
                .put(RouteServerPlan.DEFAULT_EXIT, exit.id), true, main.id)
        }
    }

    @Test fun steerDefaultExitAdmitsTheExactNativeProfileWithPinnedPhysicalAddress() {
        val entry = trojan("entry","192.0.2.20")
        val exit = ServerImport.read("vless://11111111-1111-4111-8111-111111111111@198.51.100.40:443?security=tls&sni=exit.example.test&type=tcp").single()
        val settings = state().put(RouteServerPlan.DEFAULT_EXIT,exit.id)
        val source = ServerImport.build(listOf(entry),entry.id,false,60,50,"Cloudflare")
        val plan = SteerDefaultExitPlan.capture(source,settings,entry,exit,true)
        assertEquals(entry.original,plan.profile)
        assertEquals("192.0.2.20",plan.dial)
        assertFalse(plan.toString().contains("test-password"))
        nodes(source,"outbounds").single {it.optString("tag")==ServerImport.tag(entry)}
            .put("server_port",8443)
        assertThrows(IllegalArgumentException::class.java) {
            SteerDefaultExitPlan.capture(source,settings,entry,exit,true)
        }
    }

    @Test fun steerPacketExitRequiresAnEntryThatCanRelayUdp() {
        val http=ServerImport.read("http://192.0.2.20:8080#owned-http").single()
        val socks=ServerImport.read("socks5://192.0.2.20:1080#owned-socks").single()
        val tcpOnly=trojan("entry","192.0.2.20").also { it.outbound!!.put("network","tcp") }
        assertTrue(SteerProbePlan.supports(http))
        assertFalse(SteerDefaultExitPlan.supportsPacketExitEntry(http))
        assertFalse(SteerDefaultExitPlan.supportsPacketExitEntry(tcpOnly))
        assertTrue(SteerDefaultExitPlan.supportsPacketExitEntry(socks))
    }

    @Test fun nativeExitUsesPrivateEntryCredentialsAndRejectsFallbackDNS() {
        val exit = ServerImport.read("vless://11111111-1111-4111-8111-111111111111@198.51.100.40:443?security=tls&sni=exit.example.test&type=tcp").single()
        val entry = trojan("entry")
        val egress = BsNativeRoutingSnapshot.Egress(entry.id, 12345, "owned-entry-user", "owned-entry-password")
        val request = NativeDefaultExit.request(exit, egress, CoreTuningSettings(), OptionalCoreSettings())
        assertEquals("xray", request.kind)
        assertEquals(12345, request.outbound.getJSONObject(NativeDefaultExit.FIELD).getInt("port"))
        assertNull(request.serverDns)
        assertFalse(request.toString().contains("owned-entry-password"))
        exit.outbound!!.put("server", "exit.example.test")
        assertThrows(IllegalArgumentException::class.java) { NativeDefaultExit.preflight(exit) }
    }

    @Test fun nativeVlessWebSocketExitRequiresItsOwnCapability() {
        val exit=ServerImport.read("vless://11111111-1111-4111-8111-111111111111@198.51.100.40:443?security=tls&sni=exit.example.test&type=ws&path=%2Frelay&host=cdn.example.test").single()
        val egress=BsNativeRoutingSnapshot.Egress(trojan("entry").id,12345,"owned-entry-user","owned-entry-password")
        val request=NativeDefaultExit.request(exit,egress,CoreTuningSettings(),OptionalCoreSettings())
        assertEquals(NativeDefaultExit.VLESS_WS_CAPABILITY,NativeDefaultExit.capability(request.outbound))
        val webSocket=request.outbound.getJSONObject("streamSettings").getJSONObject("wsSettings")
        assertEquals("/relay",webSocket.getString("path"))
        assertEquals("cdn.example.test",webSocket.getJSONObject("headers").getString("Host"))
    }

    @Test fun nativeVlessGrpcExitRequiresItsOwnCapabilityAndKeepsTheService() {
        val exit=ServerImport.read("vless://11111111-1111-4111-8111-111111111111@198.51.100.40:443?security=tls&sni=exit.example.test&type=grpc&serviceName=edge-relay").single()
        val egress=BsNativeRoutingSnapshot.Egress(trojan("entry").id,12345,"owned-entry-user","owned-entry-password")
        val request=NativeDefaultExit.request(exit,egress,CoreTuningSettings(),OptionalCoreSettings())
        assertEquals(NativeDefaultExit.VLESS_GRPC_CAPABILITY,NativeDefaultExit.capability(request.outbound))
        assertEquals("edge-relay",request.outbound.getJSONObject("streamSettings").getJSONObject("grpcSettings").getString("serviceName"))
        exit.outbound!!.getJSONObject("tls").put("alpn",JSONArray().put("http/1.1"))
        assertThrows(IllegalArgumentException::class.java) { NativeDefaultExit.preflight(exit) }
    }

    @Test fun nativeXhttpExitAdmitsOnlySingleTcpPathAndUsesNativeExitTag() {
        val exit=ServerImport.read("vless://11111111-1111-4111-8111-111111111111@198.51.100.40:443?security=tls&sni=exit.example.test&type=xhttp&path=%2Frelay&mode=stream-one&alpn=h2").single()
        val entry=trojan("entry")
        val state=RouteRules.defaults().put(RouteServerPlan.DEFAULT_EXIT,exit.id)
        val plan=RouteServerPlan(state,listOf(entry,exit),nativeExitId=exit.id)
        assertEquals(RouteServerPlan.tag(exit.id),plan.defaultOutbound)
        assertFalse(plan.hasChainedRoutes)
        val egress=BsNativeRoutingSnapshot.Egress(entry.id,12345,"owned-entry-user","owned-entry-password")
        val request=NativeDefaultExit.request(exit,egress,CoreTuningSettings(),OptionalCoreSettings())
        assertEquals(NativeDefaultExit.VLESS_XHTTP_CAPABILITY,NativeDefaultExit.capability(request.outbound))
        assertEquals("/relay",request.outbound.getJSONObject("streamSettings").getJSONObject("xhttpSettings").getString("path"))
        exit.outbound!!.getJSONObject("transport").put("extra",JSONObject().put("downloadSettings",JSONObject()))
        assertFalse(NativeDefaultExit.xhttpEligible(exit))
        assertThrows(IllegalArgumentException::class.java) { NativeDefaultExit.preflight(exit) }
    }

    @Test fun nativeExitRecoveryRejectsProfileEditsWithTheSameOriginalId() {
        val entry=trojan("entry","198.51.100.10")
        val exit=trojan("exit","198.51.100.20")
        val selected=NativeDefaultExit.Selection.capture(entry,exit)
        val renamed=ConnectionEdits.apply(exit,JSONObject().put("name","New label"))
        assertEquals(exit.id,renamed.id)
        selected.requireCurrent(entry,renamed)

        val replacement=ConnectionEdits.snapshot(exit)
        replacement.getJSONObject("outbound").put("server_port",8443)
        val edited=ConnectionEdits.apply(exit,replacement)
        assertEquals(exit.id,edited.id)
        assertThrows(NativeDefaultExit.RecoveryChanged::class.java) { selected.requireCurrent(entry,edited) }

        val entryReplacement=ConnectionEdits.snapshot(entry)
        entryReplacement.getJSONObject("outbound").put("server_port",8443)
        val editedEntry=ConnectionEdits.apply(entry,entryReplacement)
        assertEquals(entry.id,editedEntry.id)
        assertThrows(NativeDefaultExit.RecoveryChanged::class.java) { selected.requireCurrent(editedEntry,exit) }
        assertEquals("NativeDefaultExit.Selection(redacted)",selected.toString())
    }

    @Test fun oldOptionalModuleErrorNamesTheRequiredExitTransport() {
        val error=NativeDefaultExit.missingCapability(NativeDefaultExit.VLESS_XHTTP_CAPABILITY)
        assertTrue(error.contains("VLESS/XHTTP"))
        assertTrue(error.contains("Обновите модуль Xray"))
    }

    @Test fun nativeTrojanExitRequestsTheTrojanChainCapabilityAndRetainsTls() {
        val exit=ServerImport.read("trojan://owned-trojan-fixture@198.51.100.40:443?security=tls&sni=exit.example.test&type=tcp").single()
        val entry=trojan("entry")
        val egress=BsNativeRoutingSnapshot.Egress(entry.id,12345,"owned-entry-user","owned-entry-password")
        val request=NativeDefaultExit.request(exit,egress,CoreTuningSettings(),OptionalCoreSettings())
        assertEquals(NativeDefaultExit.TROJAN_CAPABILITY,NativeDefaultExit.capability(request.outbound))
        val peer=request.outbound.getJSONObject("settings").getJSONArray("servers").getJSONObject(0)
        assertEquals("198.51.100.40",peer.getString("address"))
        assertEquals("owned-trojan-fixture",peer.getString("password"))
        assertEquals("exit.example.test",request.outbound.getJSONObject("streamSettings")
            .getJSONObject("tlsSettings").getString("serverName"))
        assertFalse(request.toString().contains("owned-trojan-fixture"))
        exit.outbound!!.put("transport",JSONObject().put("type","grpc"))
        assertThrows(IllegalArgumentException::class.java) { NativeDefaultExit.preflight(exit) }
    }

    @Test fun nativeVMessExitPreservesAEADCipherAndRejectsLegacyAlterId() {
        val link=JSONObject().put("v","2").put("ps","exit").put("add","198.51.100.40").put("port","443")
            .put("id","11111111-1111-4111-8111-111111111111").put("aid","0").put("scy","aes-128-gcm")
            .put("net","tcp").put("tls","tls").put("sni","exit.example.test")
        val encoded=java.util.Base64.getEncoder().encodeToString(link.toString().toByteArray(Charsets.UTF_8))
        val exit=ServerImport.read("vmess://$encoded").single()
        val entry=trojan("entry")
        val egress=BsNativeRoutingSnapshot.Egress(entry.id,12345,"owned-entry-user","owned-entry-password")
        val request=NativeDefaultExit.request(exit,egress,CoreTuningSettings(),OptionalCoreSettings())
        assertEquals(NativeDefaultExit.VMESS_CAPABILITY,NativeDefaultExit.capability(request.outbound))
        val peer=request.outbound.getJSONObject("settings").getJSONArray("vnext").getJSONObject(0)
        val user=peer.getJSONArray("users").getJSONObject(0)
        assertEquals("198.51.100.40",peer.getString("address"))
        assertEquals("aes-128-gcm",user.getString("security"))
        assertFalse(user.has("alterId"))
        val raw=requireNotNull(exit.outbound)
        raw.put("alter_id",1)
        assertThrows(IllegalArgumentException::class.java) { NativeDefaultExit.preflight(exit) }
        raw.put("alter_id",0).put("security","none")
        assertThrows(IllegalArgumentException::class.java) { NativeDefaultExit.preflight(exit) }
    }

    @Test fun defaultExitAcceptsDifferentTcpOutboundTypes() {
        val entry=ServerImport.read("vless://11111111-1111-4111-8111-111111111111@entry.example.test:443?security=tls&type=tcp#entry").single()
        val exit=server("socks-exit")
        val settings=state().put(RouteServerPlan.DEFAULT_EXIT,exit.id)
        val plan=RouteServerPlan(settings,listOf(entry,exit))
        val config=plan.append(base(entry))
        val outbound=nodes(config,"outbounds").single {it.getString("tag")==RouteServerPlan.viaTag(exit.id)}
        assertEquals("socks",outbound.getString("type"))
        assertEquals(ServerImport.tag(entry),outbound.getString("detour"))
        plan.requireChainedTopology(config,ServerImport.tag(entry))
    }

    @Test fun nativeTransportsCanBeUsedOnEitherHop() {
        val id = "11111111-1111-4111-8111-111111111111"
        for (transport in listOf("ws", "grpc", "httpupgrade")) {
            val native = ServerImport.read("vless://$id@$transport.example.test:443?security=tls&type=$transport&host=cdn.example.test").single()
            val trojan = trojan("trojan")
            for ((entry, exit) in listOf(native to trojan, trojan to native)) {
                val settings = state().put(RouteServerPlan.DEFAULT_EXIT, exit.id)
                val plan = RouteServerPlan(settings, listOf(entry, exit))
                val config = plan.append(base(entry))
                plan.requireChainedTopology(config, ServerImport.tag(entry))
                val nativeTag = if (native == entry) ServerImport.tag(entry) else RouteServerPlan.viaTag(exit.id)
                val nativeOutbound = nodes(config, "outbounds").single { it.getString("tag") == nativeTag }
                assertEquals(transport, nativeOutbound.getJSONObject("transport").getString("type"))
            }
        }
    }

    @Test fun quicExitUsesPacketRelayAndRejectsTcpOnlyEntry() {
        val exit = ServerImport.read("hysteria2://test-password@quic.example.test:443#exit").single()
        val settings = state().put(RouteServerPlan.DEFAULT_EXIT, exit.id)
        val entry = trojan("entry")
        assertTrue(RouteServerPlan.singBoxDefaultExitEligible(entry,exit))
        assertTrue(RouteServerPlan.singBoxDefaultExitEligible(null,exit))
        val plan = RouteServerPlan(settings, listOf(entry, exit))
        val config = plan.append(base(entry))
        plan.requireChainedTopology(config, ServerImport.tag(entry))
        val main = nodes(config, "outbounds").single { it.getString("tag") == ServerImport.tag(entry) }
        main.put("network", "tcp")
        assertThrows(IllegalArgumentException::class.java) { plan.requireChainedTopology(config, ServerImport.tag(entry)) }
        for (unsupported in listOf(server("http", "http"), server("ssh", "ssh"),
            server("socks4").also { it.outbound!!.put("version", "4") },
            trojan("tcp-only").also { it.outbound!!.put("network", "tcp") })) {
            assertFalse(RouteServerPlan.singBoxDefaultExitEligible(unsupported,exit))
            assertTrue(RouteServerPlan.singBoxDefaultExitEligible(unsupported,trojan("tcp-exit")))
            assertThrows(IllegalArgumentException::class.java) {
                RouteServerPlan(settings, listOf(unsupported, exit)).append(base(unsupported))
            }
        }
        val udpOnly=trojan("udp-only").also { it.outbound!!.put("network", "udp") }
        assertFalse(RouteServerPlan.singBoxDefaultExitEligible(udpOnly,trojan("tcp-exit")))
    }

    @Test fun tcpAndUdpLegsMayShareAnAddressAndPort() {
        val entry = trojan("entry", "shared.example.test")
        val exit = ServerImport.read("hysteria2://test-password@shared.example.test:443#exit").single()
        val settings = state().put(RouteServerPlan.DEFAULT_EXIT, exit.id)
        for ((first, second) in listOf(entry to exit, exit to entry)) {
            settings.put(RouteServerPlan.DEFAULT_EXIT, second.id)
            val plan = RouteServerPlan(settings, listOf(first, second))
            plan.requireChainedTopology(plan.append(base(first)), ServerImport.tag(first))
        }
    }

    @Test fun carrierEntryRequiresTheExactServiceOwnedBridgeAndTcpExit() {
        val exit = trojan("exit")
        val settings = state().put(RouteServerPlan.DEFAULT_EXIT, exit.id)
        val bridge = server("bridge").also {
            it.outbound!!.put("server", "127.0.0.1").put("server_port", 12345)
                .put("version", "5").put("username", "fixture-user").put("password", "fixture-password")
        }
        val entryTag = ServerImport.tag(bridge)
        val owner = RouteServerPlan.CarrierEntry(entryTag, 12345, "fixture-user", "fixture-password")
        val plan = RouteServerPlan(settings, listOf(exit), owner)
        val source = base(bridge)
        val result = plan.append(source)
        plan.requireChainedTopology(result, entryTag)
        assertEquals(entryTag, nodes(result, "outbounds").single { it.getString("tag") == RouteServerPlan.viaTag(exit.id) }
            .getString("detour"))
        assertThrows(IllegalArgumentException::class.java) { RouteServerPlan(settings, listOf(exit)).append(source) }
        nodes(result, "outbounds").single { it.getString("tag") == entryTag }.put("password", "other")
        assertThrows(IllegalArgumentException::class.java) { plan.requireChainedTopology(result, entryTag) }
        val quicExit = ServerImport.read("hysteria2://test-password@quic.example.test:443#exit").single()
        settings.put(RouteServerPlan.DEFAULT_EXIT, quicExit.id)
        assertThrows(IllegalArgumentException::class.java) { RouteServerPlan(settings, listOf(quicExit), owner).append(source) }
    }

    @Test fun xrayMayRunTheFirstLegButCannotReplaceTheExit() {
        val first=ServerImport.read("vless://11111111-1111-4111-8111-111111111111@entry.example.test:443#entry").single()
        val second=trojan("exit")
        val settings=state().put(RouteServerPlan.DEFAULT_EXIT,second.id)
        val routePlan=RouteServerPlan(settings,listOf(first,second))
        val config=routePlan.append(base(first))
        val xraySettings=OptionalCoreSettings(xrayVlessDefault=true)
        val workers=OptionalCorePlan(config,xraySettings)
        val entryTag=ServerImport.tag(first)
        assertEquals(entryTag,workers.chainEntryTag)
        assertEquals("xray",workers.entries().single().request.kind)
        val bridge=OptionalCoreConfig.bridgeOutbound(entryTag,18080,"fixture-user","fixture-password","xray")
        val replaced=workers.replace(mapOf(entryTag to bridge))
        routePlan.requireChainedTopology(replaced,entryTag,bridge)
        assertThrows(IllegalArgumentException::class.java) {
            routePlan.requireChainedTopology(replaced,entryTag,JSONObject(bridge.toString()).put("server_port",18081))
        }
        val udp=ServerImport.read("hysteria2://test-password@quic.example.test:443#exit").single()
        settings.put(RouteServerPlan.DEFAULT_EXIT,udp.id)
        assertThrows(IllegalArgumentException::class.java) {
            OptionalCorePlan(RouteServerPlan(settings,listOf(first,udp)).append(base(first)),xraySettings)
        }
        settings.put(RouteServerPlan.DEFAULT_EXIT,first.id)
        assertThrows(IllegalArgumentException::class.java) {
            OptionalCorePlan(RouteServerPlan(settings,listOf(first,second)).append(base(second)),xraySettings)
        }
    }

    @Test fun chainedRuleRejectsProxyModeBindingPoolAndOptionalWorkerReplacement() {
        val main=trojan("main")
        val egress=trojan("egress")
        val chain=rule("chain","chain.example.test",egress).put(RouteServerPlan.VIA_CURRENT,true)
        val settings=state(chain)
        val catalogue=listOf(main,egress)
        assertThrows(IllegalArgumentException::class.java){RouteRules.apply(base(main),settings,false,routeServers=catalogue)}
        assertThrows(IllegalArgumentException::class.java){RouteServerPlan.requireNoChain(settings)}
        assertThrows(IllegalArgumentException::class.java){RouteServerPlan.validate(JSONObject(chain.toString()).put("target","direct"))}
        assertThrows(IllegalArgumentException::class.java){
            RouteServerPlan.validate(JSONObject(chain.toString()).put(RouteServerPlan.POOL,JSONArray(listOf(main.id,egress.id))))
        }
        assertThrows(IllegalArgumentException::class.java){
            RouteServerPlan(JSONObject(settings.toString()).put(RoutingConnectionBinding.KEY,JSONObject().put("enabled",true)),catalogue)
        }
        val config=RouteRules.apply(base(main),settings,true,routeServers=catalogue)
        assertFalse(OptionalCorePlan(config,OptionalCoreSettings()).requiresWorkers)
        assertThrows(IllegalArgumentException::class.java){
            OptionalCorePlan(config,OptionalCoreSettings(mixedCaseSniDefault=true))
        }
        chain.put("enabled",false)
        assertFalse(RouteServerPlan.hasChain(settings))
        assertTrue(RouteServerPlan(settings,emptyList()).entries.isEmpty())
    }

    @Test fun rulePoolUsesOnlyItsMembersAndDnsFollowsTheSameGroup() {
        val main=server("main");val first=server("first");val second=server("second")
        val pool=rule("pool","pool.example.test").put(RouteServerPlan.POOL,JSONArray().put(first.id).put(second.id))
        val same=rule("same","same.example.test").put(RouteServerPlan.POOL,JSONArray().put(second.id).put(first.id))
        val config=RouteRules.apply(base(main),state(pool,same),true,routeServers=listOf(main,first,second))
        val tag=RouteServerPlan.outbound(pool,"")
        assertEquals(tag,RouteServerPlan.outbound(same,""))
        val output=nodes(config,"outbounds").single {it.getString("tag")==tag}
        assertEquals("urltest",output.getString("type"))
        assertEquals(setOf(RouteServerPlan.tag(first.id),RouteServerPlan.tag(second.id)),output.getJSONArray("outbounds").let {a->(0 until a.length()).map {a.getString(it)}.toSet()})
        assertEquals(tag,routed(config,"pool.example.test").getString("outbound"))
        assertTrue(nodes(config.getJSONObject("dns"),"servers").any {it.optString("detour")==tag})
        assertEquals(1,nodes(config,"inbounds").count {it.optString("type")=="tun"})
    }
    @Test fun invalidPoolCannotFallbackToMainOrDirect() {
        val first=server("first");val second=server("second")
        val pool=rule("pool","pool.test").put(RouteServerPlan.POOL,JSONArray().put(first.id).put(second.id))
        assertThrows(IllegalArgumentException::class.java){RouteServerPlan(state(pool),listOf(first))}
        assertThrows(IllegalArgumentException::class.java){RouteServerPlan.validate(JSONObject(pool.toString()).put(RouteServerPlan.KEY,first.id))}
        assertThrows(IllegalArgumentException::class.java){RouteServerPlan.validate(JSONObject(pool.toString()).put("target","direct"))}
        assertThrows(IllegalArgumentException::class.java){RouteServerPlan.validate(JSONObject(pool.toString()).put(RouteServerPlan.POOL,JSONArray().put(first.id).put(first.id)))}
    }
    @Test fun preflightPlanCompilesTheSameRoutingAsCatalogueEntryPoint() {
        val main=server("main")
        val first=server("first")
        val second=server("second")
        val fixed=rule("fixed","fixed.example.test",first)
        val pool=rule("pool","pool.example.test").put(RouteServerPlan.POOL,JSONArray(listOf(first.id,second.id)))
        val settings=state(fixed,pool)
        val catalogue=listOf(main,first,second)
        val source=base(main)
        val plan=RouteServerPlan(settings,catalogue)
        val compiled=RouteRules.applyWithPlan(source,settings,true,emptyMap(),emptySet(),false,plan,
            implicitBootstrapTags=ServerBootstrapDns.implicitTags(catalogue))
        assertEquals(RouteRules.apply(source,settings,true,routeServers=catalogue).toString(),compiled.toString())
        assertEquals(RouteServerPlan.tag(first.id),routed(compiled,"fixed.example.test").getString("outbound"))
        assertEquals(RouteServerPlan.outbound(pool,""),routed(compiled,"pool.example.test").getString("outbound"))
    }
    @Test fun inactiveRuleGroupsNeverStartTheirAdditionalServers() {
        val first=server("first");val settings=state(rule("other","other.test",first))
        RoutingGroups.ensure(settings);RoutingGroups.select(settings,"bs")
        assertTrue(RouteServerPlan.activeIds(settings).isEmpty())
        assertTrue(RouteServerPlan(settings,emptyList()).entries.isEmpty())
        RoutingGroups.select(settings,"vpn")
        assertEquals(listOf(first.id),RouteServerPlan.activeIds(settings))
    }

    @Test fun onlyActiveNonCarrierRulesRequireTheProtocolDispatcher() {
        val carrier=ServerImport.Server("owned-carrier","carrier","wdtt","",0,null,null,null,JSONObject().put("type","wdtt"))
        val protocol=server("protocol")
        val carrierRule=rule("carrier","carrier.test",carrier)
        val protocolRule=rule("protocol","protocol.test",protocol)
        val entries=listOf(carrier,protocol)
        assertFalse(RouteServerPlan(state(carrierRule),entries).requiresProtocolDispatcher)
        assertTrue(RouteServerPlan(state(carrierRule,protocolRule),entries).requiresProtocolDispatcher)
        protocolRule.put("enabled",false)
        assertFalse(RouteServerPlan(state(carrierRule,protocolRule),entries).requiresProtocolDispatcher)
    }

    @Test fun includedAppUsesExplicitServerThenFallsBackToItsVpn() {
        val main=server("main")
        val other=server("other")
        val pkg="org.mcrf.owned.fixture"
        val explicit=rule("explicit","192.0.2.42/32",other)
        val direct=rule("direct","192.0.2.43/32").put("target","direct")
        val settings=state(direct,explicit).put("appMode","include").put("vpnApps",JSONArray().put(pkg))
        val config=RouteRules.apply(base(main),settings,true,routeServers=listOf(other))
        val rules=nodes(config.getJSONObject("route"),"rules")
        val serverTag=RouteServerPlan.tag(other.id)
        val priority=rules.indexOfFirst {it.optString("outbound")==serverTag}
        val fallback=rules.indexOfFirst {it.optJSONArray("package_name")?.optString(0)==pkg}
        val directIndex=rules.indexOfFirst {it.optString("outbound")=="direct"}
        assertTrue(priority>=0&&priority<fallback&&fallback<directIndex)
        val match=rules[priority].getJSONArray("rules")
        assertEquals("and",rules[priority].getString("mode"))
        assertEquals(pkg,match.getJSONObject(0).getJSONArray("package_name").getString(0))
        assertEquals("192.0.2.42/32",match.getJSONObject(1).getJSONArray("ip_cidr").getString(0))
        assertEquals(ServerImport.tag(main),rules[fallback].getString("outbound"))
        assertEquals(pkg,nodes(config,"inbounds").single {it.optString("type")=="tun"}.getJSONArray("include_package").getString(0))
    }

    @Test fun twoRulesUseDifferentServersAndKeepMainFinalAndOneTun() {
        val main=server("main");val first=server("first");val second=server("second","trojan")
        val settings=state(rule("a","a.example.test",first),rule("b","b.example.test",second),rule("default","rest.example.test"))
            .put(RoutingConnectionBinding.KEY,JSONObject().put("enabled",true))
            .put(RoutingConnectionBinding.DEFAULT,JSONObject().put(RouteServerPlan.KEY,second.id))
        val source=base(main);val beforeSource=source.toString();val beforeSettings=settings.toString()
        val config=RouteRules.apply(source,RoutingConnectionBinding.forManualVpn(settings),true,routeServers=listOf(first,main,second))
        assertEquals(RouteServerPlan.tag(first.id),routed(config,"a.example.test").getString("outbound"))
        assertEquals(RouteServerPlan.tag(second.id),routed(config,"b.example.test").getString("outbound"))
        assertEquals(source.getJSONObject("route").getString("final"),routed(config,"rest.example.test").getString("outbound"))
        assertEquals(source.getJSONObject("route").getString("final"),config.getJSONObject("route").getString("final"))
        assertEquals(1,nodes(config,"inbounds").count {it.optString("type")=="tun"})
        assertEquals(beforeSource,source.toString());assertEquals(beforeSettings,settings.toString())
        assertEquals(listOf("a.example.test","b.example.test","rest.example.test"),nodes(config.getJSONObject("route"),"rules")
            .mapNotNull {it.optJSONArray("domain_suffix")?.optString(0)})
    }
    @Test fun domainAndOriginalAppDnsUseTheSameSelectedServerNotGlobalProxy() {
        val main=server("main");val other=server("other")
        val app=rule("apps","app:org.mcrf.fixture.one",other).put("mode","apps")
        val config=RouteRules.apply(base(main),state(rule("domain","site.example.test",other),app),true,routeServers=listOf(other))
        val dns=config.getJSONObject("dns");val servers=nodes(dns,"servers").associateBy {it.getString("tag")}
        for(key in listOf("domain_suffix","package_name")) {
            val match=nodes(dns,"rules").single {it.has(key)}
            assertEquals(RouteServerPlan.tag(other.id),servers.getValue(match.getString("server")).getString("detour"))
        }
        assertEquals(1,servers.values.count {it.optString("detour")==RouteServerPlan.tag(other.id)})
    }
    @Test fun explicitListDnsFollowsItsServerAndDirectRuleNeverAcquiresIt() {
        val main=server("main");val other=server("other")
        val explicit=rule("dns","dns.example.test",other).put("dns",DnsConfig.defaults())
        val direct=rule("direct","direct.example.test").put("target","direct")
        val config=RouteRules.apply(base(main),state(explicit,direct),true,routeServers=listOf(other))
        val dns=config.getJSONObject("dns");val match=nodes(dns,"rules").single {it.optString("server").startsWith("dns-list-")}
        assertEquals(RouteServerPlan.tag(other.id),nodes(dns,"servers").single {it.getString("tag")==match.getString("server")}.getString("detour"))
        assertEquals("direct",routed(config,"direct.example.test").getString("outbound"))
        assertEquals("mcrf-dns-direct",nodes(dns,"rules").single {it.optJSONArray("domain_suffix")?.optString(0)=="direct.example.test"}.getString("server"))
    }
    @Test fun missingServerFailsClosedButDisabledReferenceDoesNotStartAnything() {
        val missing=server("missing");val settings=state(rule("a","a.example.test",missing))
        assertThrows(IllegalArgumentException::class.java){RouteServerPlan(settings,emptyList())}
        settings.getJSONArray("rules").getJSONObject(0).put("enabled",false)
        assertTrue(RouteServerPlan(settings,emptyList()).entries.isEmpty())
    }
    @Test fun sharedServerIsStartedOnceAndSnapshotsAreDefensive() {
        val entry=server("same");val settings=state(rule("a","a.test",entry),rule("b","b.test",entry))
        val plan=RouteServerPlan(settings,listOf(entry));assertEquals(1,plan.entries.size)
        entry.outbound!!.put("server","changed.invalid")
        plan.entries.single().outbound!!.put("server","caller.invalid")
        val config=plan.append(base(server("main")))
        assertEquals("same.example.test",nodes(config,"outbounds").single {it.optString("tag")==RouteServerPlan.tag(entry.id)}.getString("server"))
    }
    @Test fun fullStandaloneConfigAndExcludedEngineAreNotSilentlyFlattened() {
        val full=ServerImport.Server("owned-full","full","sing-box","",0,null,null,JSONObject().put("route",JSONObject()))
        val excluded=ServerImport.Server("owned-excluded","excluded","openflux","",0,null,null,null,JSONObject().put("type","openflux"))
        for(entry in listOf(full,excluded)) {
            assertFalse(RouteServerPlan.selectable(entry))
            assertThrows(IllegalArgumentException::class.java){RouteServerPlan(state(rule("a","a.test",entry)),listOf(entry))}
        }
    }
    @Test fun carrierHasOnlyPrivateSocksPlaceholderAndEndpointAddsNoTun() {
        val carrier=ServerImport.Server("owned-carrier","carrier","wdtt","",0,null,null,null,JSONObject().put("type","wdtt"))
        val wg=ServerImport.Server("owned-wg","wg","wireguard","192.0.2.1",443,null,JSONObject().put("type","wireguard").put("system",false),null)
        val plan=RouteServerPlan(state(rule("a","a.test",carrier),rule("b","b.test",wg)),listOf(carrier,wg))
        val config=plan.append(base(server("main")))
        val placeholder=nodes(config,"outbounds").single {it.optString("tag")==RouteServerPlan.tag(carrier.id)}
        assertEquals("127.0.0.1",placeholder.getString("server"));assertEquals(1,placeholder.getInt("server_port"))
        assertEquals("socks",placeholder.getString("type"));assertEquals("5",placeholder.getString("version"))
        assertTrue(placeholder.getString("username").isNotBlank());assertTrue(placeholder.getString("password").isNotBlank())
        assertEquals(RouteServerPlan.tag(wg.id),nodes(config,"endpoints").single().getString("tag"))
        assertEquals(1,nodes(config,"inbounds").count {it.optString("type")=="tun"})
    }
    @Test fun malformedIdAndDirectOrBlockServerOverridesAreRejected() {
        val entry=server("one")
        for(target in listOf("direct","block"))assertThrows(IllegalArgumentException::class.java){RouteServerPlan.validate(rule("a","a.test",entry).put("target",target))}
        for(value in listOf<Any>("",entry.id.uppercase(),true,7,JSONObject.NULL))
            assertThrows(IllegalArgumentException::class.java){RouteServerPlan.validate(rule("a","a.test").put(RouteServerPlan.KEY,value))}
    }
    @Test fun collidingTagFailsWithoutEditingInputAndSingleServerBackendsRefuseOverrides() {
        val entry=server("one");val settings=state(rule("a","a.test",entry));val source=base(server("main"))
        source.getJSONArray("outbounds").put(JSONObject().put("type","direct").put("tag",RouteServerPlan.tag(entry.id)))
        val before=source.toString()
        assertThrows(IllegalArgumentException::class.java){RouteServerPlan(settings,listOf(entry)).append(source)}
        assertEquals(before,source.toString())
        assertThrows(IllegalArgumentException::class.java){RouteServerPlan.requireSingleServerCore(settings)}
        RouteServerPlan.requireSingleServerCore(state(rule("normal","a.test")))
    }
    @Test fun referenceSurvivesJsonRoundtripAndDoesNotAlterGlobalPolicies() {
        val entry=server("one");val settings=state(rule("a","a.test",entry)).put("excludedApps",JSONArray().put("org.mcrf.fixture.direct"))
        val restored=JSONObject(settings.toString());RoutingStore.validate(restored)
        assertEquals(entry.id,restored.getJSONArray("rules").getJSONObject(0).getString(RouteServerPlan.KEY))
        assertEquals("org.mcrf.fixture.direct",restored.getJSONArray("excludedApps").getString(0))
        assertEquals("proxy",restored.getString("defaultTarget"))
    }
    @Test fun differentProtocolBackendsKeepTheirOwnRuleAndDnsAfterBridgeReplacement() {
        val main=server("main")
        val xray=ServerImport.Server("owned-native-xray","xray","xray","xray.example.test",443,
            JSONObject().put("type","xray").put("outbound",JSONObject()
                .put("protocol","socks").put("settings",JSONObject().put("servers",JSONArray().put(
                    JSONObject().put("address","xray.example.test").put("port",443))))),null,null)
        val tls=ServerImport.Server("owned-tls-core","tls","trojan","tls.example.test",443,
            JSONObject().put("type","trojan").put("server","tls.example.test").put("server_port",443)
                .put("password","owned-fixture-password").put("tls",JSONObject().put("enabled",true))
                .put("tls_fragment",JSONObject().put("enabled",true).put("size","10-20").put("sleep","0-1")),null,null)
        val ordinary=server("ordinary")
        val settings=state(rule("xray","xray.test",xray),rule("tls","tls.test",tls),rule("plain","plain.test",ordinary))
        val source=RouteRules.apply(base(main),settings,true,routeServers=listOf(xray,tls,ordinary))
        val before=source.toString()
        val optional=OptionalCorePlan(source,OptionalCoreSettings())
        assertEquals(mapOf(RouteServerPlan.tag(xray.id) to "xray",RouteServerPlan.tag(tls.id) to "tls-core"),
            optional.entries().associate {it.tag to it.request.kind})
        val replaced=optional.replace(optional.entries().associate {entry->entry.tag to
            OptionalCoreConfig.bridgeOutbound(entry.tag,1080,"owned-fixture-user","owned-fixture-password",entry.request.kind)})
        assertEquals(source.getJSONObject("route").toString(),replaced.getJSONObject("route").toString())
        assertEquals(source.getJSONObject("dns").toString(),replaced.getJSONObject("dns").toString())
        for((host,entry) in listOf("xray.test" to xray,"tls.test" to tls,"plain.test" to ordinary))
            assertEquals(RouteServerPlan.tag(entry.id),routed(replaced,host).getString("outbound"))
        assertEquals("ordinary.example.test",nodes(replaced,"outbounds").single {it.optString("tag")==RouteServerPlan.tag(ordinary.id)}.getString("server"))
        assertEquals(1,nodes(replaced,"inbounds").count {it.optString("type")=="tun"})
        assertEquals(before,source.toString())
    }
    @Test fun dependentOutputsAndSystemEndpointsCannotImpersonateAnIndependentServer() {
        val independent=server("one")
        for(type in listOf("direct","block","dns","selector","urltest")) {
            val invalid=server("one",type)
            assertFalse(RouteServerPlan.selectable(invalid))
        }
        independent.outbound!!.put("detour","main-profile-exit")
        assertFalse(RouteServerPlan.selectable(independent))
        val system=ServerImport.Server("owned-system-wg","wg","wireguard","192.0.2.1",443,null,
            JSONObject().put("type","wireguard").put("system",true),null)
        assertFalse(RouteServerPlan.selectable(system))
        val conflicting=ServerImport.Server("owned-conflicting","conflict","socks","one.example.test",443,
            server("one").outbound,JSONObject().put("type","wireguard"),null)
        assertFalse(RouteServerPlan.selectable(conflicting))
        assertThrows(IllegalArgumentException::class.java){RouteServerPlan(state(rule("a","a.test",system)),listOf(system))}
    }
}
