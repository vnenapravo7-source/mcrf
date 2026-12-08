package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ClientXrayPrimaryProjectionTest {
    private val id = "00112233-4455-6677-8899-aabbccddeeff"
    private val dnsServers = """["192.0.2.53","2001:db8::53"]"""

    private fun snapshot() = JSONObject(
        """
        {
          "mode": "vpn",
          "inbounds": [{
            "type": "tun", "stack": "gvisor",
            "address": ["10.89.0.2/32","fd00:89::2/128"], "mtu": 1400,
            "auto_route": true, "strict_route": true,
            "route_address": ["0.0.0.0/0","::/0"], "dns_mode": "passthrough"
          }],
          "outbounds": [{
            "type": "vless", "tag": "selected", "server": "2001:db8::80", "server_port": 8443, "uuid": "$id",
            "tls": { "enabled": true, "insecure": false, "server_name": "peer.example.test" }
          }],
          "route": { "final": "selected", "rules": [] },
          "dns": { "mode": "passthrough", "outbound": "selected", "servers": $dnsServers }
        }
        """.trimIndent(),
    )

    private fun nativePlan() = JSONObject(
        """
        {"schema":1,"mtu":1400,"addresses":["10.89.0.2/32","fd00:89::2/128"],
        "routes":["0.0.0.0/0","::/0"],"dns":$dnsServers,"excludedApps":[]}
        """.trimIndent(),
    )

    @Test fun preservesEndpointCaptureAndDns() {
        val source = snapshot()
        val before = source.toString()
        val prepared = ClientXrayPrimaryProjection.prepare(source, requiresOwnerIsolation = false)
        assertEquals(before, source.toString())
        val profile = JSONObject(prepared.profileJson)
        assertEquals("2001:db8::80", profile.getString("address"))
        assertEquals(8443, profile.getInt("port"))
        assertEquals(id, profile.getString("id"))
        assertEquals("peer.example.test", profile.getString("serverName"))
        val settings = JSONObject(prepared.settingsJson)
        assertEquals(1400, settings.getInt("mtu"))
        assertEquals(dnsServers, settings.getJSONArray("dns").toString())
        prepared.verifyTunPlan(nativePlan())
        assertFalse(prepared.toString().contains(id))
    }

    @Test fun checkedXrayInputCannotBeReusedAfterChangingResolverOrPeer() {
        val source=snapshot()
        val checked=ClientXrayPrimaryProjection.prepare(source,false)
        assertTrue(checked.sameInput(ClientXrayPrimaryProjection.prepare(JSONObject(source.toString()),false)))
        source.getJSONObject("dns").put("servers",JSONArray().put("192.0.2.54"))
        assertFalse(checked.sameInput(ClientXrayPrimaryProjection.prepare(source,false)))
        source.getJSONObject("dns").put("servers",JSONArray(dnsServers))
        source.getJSONArray("outbounds").getJSONObject(0).put("server_port",8444)
        assertFalse(checked.sameInput(ClientXrayPrimaryProjection.prepare(source,false)))
    }

    @Test fun trojanTcpTlsKeepsItsOwnCredentialsAndRejectsOtherTransports() {
        val source=snapshot()
        val peer=source.getJSONArray("outbounds").getJSONObject(0)
        peer.remove("uuid")
        peer.put("type","trojan").put("password","owned-only-password")
        val prepared=ClientXrayPrimaryProjection.prepare(source,false)
        assertTrue(prepared.usesTrojan)
        val payload=JSONObject(prepared.profileJson)
        assertEquals("trojan",payload.getString("protocol"))
        assertEquals("owned-only-password",payload.getString("password"))
        assertFalse(payload.has("id"))
        assertFalse(prepared.toString().contains("owned-only-password"))
        peer.put("transport",JSONObject().put("type","ws").put("path","/relay"))
        assertRejected("XRAY_PROFILE_UNSUPPORTED",source)
    }

    @Test fun vmessAeadPreservesCipherAndRejectsLegacyAlterId() {
        val source=snapshot()
        val peer=source.getJSONArray("outbounds").getJSONObject(0)
        peer.put("type","vmess").put("security","chacha20-poly1305").put("alter_id",0)
        val tls=peer.getJSONObject("tls")
        tls.remove("insecure")
        assertTrue(ClientXrayPrimaryProjection.supportsChainPeer(peer))
        val prepared=ClientXrayPrimaryProjection.prepare(source,false)
        assertTrue(prepared.usesVmess)
        assertEquals("chacha20-poly1305",JSONObject(prepared.profileJson).getString("cipher"))
        tls.put("insecure",true)
        assertRejected("XRAY_PROFILE_UNSUPPORTED",source)
        tls.remove("insecure")
        peer.put("alter_id",1)
        assertFalse(ClientXrayPrimaryProjection.supportsChainPeer(peer))
        assertRejected("XRAY_PROFILE_UNSUPPORTED",source)
    }

    @Test fun encryptedDnsRetainsResolverIdentityAndNumericTunAddress() {
        val source=snapshot()
        val endpoint="https://dns.example.test/dns-query"
        val dns=source.getJSONObject("dns").put("servers",JSONArray(listOf("192.0.2.53"))).put("dohUrl",endpoint)
        val prepared=ClientXrayPrimaryProjection.prepare(source,false)
        assertEquals(endpoint,JSONObject(prepared.settingsJson).getString("dohUrl"))
        assertEquals(listOf("192.0.2.53"),prepared.verifyTunPlan(nativePlan().put("dns",JSONArray(listOf("192.0.2.53")))).dns)
        for(invalid in listOf("http://dns.example.test/dns-query","https://user@dns.example.test/dns-query",
            "https://dns.example.test/dns-query?token=fixture","https://dns.example.test/dns-query#",
            "https://192.0.2.53/dns-query","https://dns.example.test:0/dns-query")) {
            dns.put("dohUrl",invalid)
            assertRejected("XRAY_DNS_UNSUPPORTED",source)
        }
        dns.put("dohUrl",endpoint).put("servers",JSONArray(dnsServers))
        assertRejected("XRAY_DNS_UNSUPPORTED",source)
    }

    @Test fun plainWireGuardExitIsProjectedWithoutAcceptingAwgOrBrokenDetour() {
        val source=snapshot()
        val key=java.util.Base64.getEncoder().encodeToString(ByteArray(32){42})
        val wgPeer=JSONObject().put("address","192.0.2.14").put("port",51820).put("public_key",key)
            .put("allowed_ips",JSONArray(listOf("0.0.0.0/0","::/0")))
            .put("persistent_keepalive_interval",25).put("reserved",JSONArray(listOf(1,2,3)))
        val wg=JSONObject().put("type","wireguard").put("tag","wg-exit").put("detour","selected")
            .put("private_key",key).put("address",JSONArray(listOf("10.13.0.2/32")))
            .put("peers",JSONArray().put(wgPeer)).put("mtu",1400)
        source.getJSONArray("outbounds").put(wg)
        source.getJSONObject("route").put("final","wg-exit")
        source.getJSONObject("dns").put("outbound","wg-exit")
        val prepared=ClientXrayPrimaryProjection.prepare(source,false)
        val exit=JSONObject(prepared.profileJson).getJSONObject("wgExit")
        assertTrue(prepared.usesWireGuardExit)
        assertEquals("192.0.2.14",exit.getString("peerAddress"))
        assertEquals(51820,exit.getInt("peerPort"))
        assertEquals(25,exit.getInt("keepAlive"))
        assertEquals("[1,2,3]",exit.getJSONArray("reserved").toString())
        assertFalse(prepared.toString().contains(key))
        wg.put("jc",4)
        assertRejected("XRAY_WG_EXIT_UNSUPPORTED",source)
        wg.remove("jc")
        val entry=source.getJSONArray("outbounds").getJSONObject(0)
        wgPeer.put("address",entry.getString("server")).put("port",entry.getInt("server_port"))
        assertTrue(ClientXrayPrimaryProjection.prepare(source,false).usesWireGuardExit)
        wg.put("detour","direct")
        assertRejected("XRAY_WG_EXIT_UNSUPPORTED",source)
    }

    @Test fun versionedFingerprintAndRealityXhttpReachTheNativeModuleTogether() {
        val source=snapshot()
        val outbound=source.getJSONArray("outbounds").getJSONObject(0)
        val tls=outbound.getJSONObject("tls")
        val key=java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32){42})
        tls.put("utls",JSONObject().put("enabled",true).put("fingerprint","HelloFirefox_120"))
        tls.put("reality",JSONObject().put("enabled",true).put("public_key",key).put("short_id","cafe"))
        outbound.put("transport",JSONObject().put("type","xhttp").put("path","/split").put("mode","stream-one"))
        val peer=JSONObject(ClientXrayPrimaryProjection.prepare(source,false).profileJson)
        assertEquals("hellofirefox_120",peer.getString("fingerprint"))
        assertEquals(key,peer.getJSONObject("reality").getString("publicKey"))
        assertEquals("stream-one",peer.getJSONObject("transport").getString("mode"))
        assertEquals("HelloFirefox_120",tls.getJSONObject("utls").getString("fingerprint"))
    }

    @Test fun awgExitIsPrivateAndInvalidatesCachedAdmissionWhenPeerChanges() {
        fun awg(address:String, port:Int):ClientXrayPrimaryProjection.AwgExit {
            val stored=ServerImport.Server("fixture-awg","Fixture AWG","awg",address,port,null,
                JSONObject().put("private_key","fixture-key"),null)
            return ClientXrayPrimaryProjection.AwgExit(stored,address,port)
        }
        val ordinary=ClientXrayPrimaryProjection.prepare(snapshot(),false)
        val selected=ordinary.withAwgExit(awg("192.0.2.14",51820))
        val different=ordinary.withAwgExit(awg("192.0.2.15",51820))
        assertFalse(ordinary.sameInput(selected))
        assertFalse(selected.sameInput(different))
        assertTrue(selected.sameInput(ordinary.withAwgExit(awg("192.0.2.14",51820))))
        assertEquals(ordinary.profileJson,selected.profileJson)
        assertEquals(ordinary.settingsJson,selected.settingsJson)
        val admitted=JSONObject(selected.awgValidationSettings()).getJSONObject("awgRelay")
        assertEquals("192.0.2.14",admitted.getString("peerAddress"))
        assertEquals(51820,admitted.getInt("peerPort"))
        assertTrue(admitted.getJSONObject("relay").getString("username").startsWith(ClientXrayPrimaryIdentity.AWG_RELAY_USER_PREFIX))
        assertFalse(admitted.toString().contains("fixture-key"))
        val route=selected.diagnosticRoute()
        assertTrue(route.contains("VLESS/tcp/TLS [2001:db8::80]:8443"))
        assertTrue(route.contains("AWG 192.0.2.14:51820"))
        assertFalse(route.contains(id))
        assertFalse(route.contains("fixture-key"))
    }

    @Test fun rejectsRulesUnknownSettingsAndOwnerIsolation() {
        assertRejected("XRAY_VPN_OWNER_ISOLATION_UNSUPPORTED", snapshot(), isolation = true)
        assertRejected("XRAY_SNAPSHOT_UNSUPPORTED", snapshot().put("experimental", JSONObject()))
        assertRejected("XRAY_ROUTING_UNSUPPORTED", snapshot().apply {
            getJSONObject("route").getJSONArray("rules").put(JSONObject("""{"action":"reject"}"""))
        })
        assertRejected("XRAY_ROUTING_UNSUPPORTED", snapshot().apply {
            getJSONObject("route").put("final", "direct")
        })
        assertRejected("XRAY_TUN_UNSUPPORTED", snapshot().apply {
            getJSONArray("inbounds").getJSONObject(0).put("exclude_package", JSONArray().put("owned.example"))
        })
    }

    @Test fun twoVlessPeersRequireExplicitDetourAndDnsFollowsTheExit(){
        val source=snapshot()
        val outbounds=source.getJSONArray("outbounds")
        val exit=JSONObject(outbounds.getJSONObject(0).toString())
            .put("tag","final-exit").put("server","192.0.2.90").put("detour","selected")
        outbounds.put(exit)
        source.getJSONObject("route").put("final","final-exit")
        source.getJSONObject("dns").put("outbound","final-exit")
        val projected=JSONObject(ClientXrayPrimaryProjection.prepare(source,false).profileJson)
        assertEquals("2001:db8::80",projected.getString("address"))
        assertEquals("192.0.2.90",projected.getJSONObject("exit").getString("address"))
        exit.put("detour","final-exit")
        assertRejected("XRAY_PROFILE_UNSUPPORTED",source)
        exit.put("detour","selected").put("server","2001:db8::80")
        assertRejected("XRAY_PROFILE_UNSUPPORTED",source)
        exit.put("server","192.0.2.90")
        source.getJSONObject("dns").put("outbound","selected")
        assertRejected("XRAY_DNS_UNSUPPORTED",source)
    }

    @Test fun projectsNumericEndpointFromRealSubscriptionTemplate() {
        val entries = ServerImport.read("vless://$id@192.0.2.80:8443?security=tls&sni=peer.example.test#Test")
        val entry = entries.single()
        val template = ServerImport.build(entries, entry.id, false, 60, 0, "Cloudflare")
        val imported = template.getJSONArray("outbounds").getJSONObject(1)
        val tag = template.getJSONObject("route").getString("final")
        val source = snapshot().put("outbounds", JSONArray().put(imported))
        source.getJSONObject("route").put("final", tag)
        source.getJSONObject("dns").put("outbound", tag)
        val profile = JSONObject(ClientXrayPrimaryProjection.prepare(source, false).profileJson)
        assertEquals("192.0.2.80", profile.getString("address"))
        assertEquals("peer.example.test", profile.getString("serverName"))
        imported.getJSONObject("domain_resolver").put("strategy", "ipv4_only")
        assertRejected("XRAY_PROFILE_UNSUPPORTED", source)
        imported.getJSONObject("domain_resolver").put("strategy", "prefer_ipv4")
        imported.put("server", "unresolved.example.test")
        assertRejected("XRAY_PROFILE_UNSUPPORTED", source)
    }

    @Test fun hostnameBootstrapKeepsSniAndNeverExposesUnresolvedNativeProfile() {
        val source=snapshot()
        val entry=source.getJSONArray("outbounds").getJSONObject(0)
        val resolver=JSONObject().put("server","bootstrap").put("strategy","prefer_ipv4")
        entry.put("server","VPN.example.test").put("domain_resolver",resolver)
        val initial=source.toString()
        val projected=ClientXrayPrimaryProjection.prepare(source,false,allowHostnames=true)
        assertEquals(true,projected.requiresBootstrap)
        assertThrows(IllegalStateException::class.java) { projected.profileJson }
        val offline=JSONObject(projected.forValidation().profileJson)
        assertEquals("192.0.2.1",offline.getString("address"))
        assertEquals("peer.example.test",offline.getString("serverName"))
        val hosts=mutableListOf<String>()
        val resolved=JSONObject(projected.resolveHosts {host->
            hosts.add(host)
            "203.0.113.8"
        }.profileJson)
        assertEquals(listOf("vpn.example.test"),hosts)
        assertEquals("203.0.113.8",resolved.getString("address"))
        assertEquals("peer.example.test",resolved.getString("serverName"))
        assertEquals(initial,source.toString())
        assertThrows(ClientXrayPrimaryProjection.Rejected::class.java) { projected.resolveHosts { "127.0.0.1" } }
        assertThrows(ClientXrayPrimaryProjection.Rejected::class.java) { projected.resolveHosts { "2001:db8::8" } }
        resolver.put("server","unknown")
        assertThrows(ClientXrayPrimaryProjection.Rejected::class.java) {
            ClientXrayPrimaryProjection.prepare(source,false,allowHostnames=true)
        }
        entry.remove("domain_resolver")
        assertThrows(ClientXrayPrimaryProjection.Rejected::class.java) {
            ClientXrayPrimaryProjection.prepare(source,false,allowHostnames=true)
        }
    }

    @Test fun hostnameBootstrapRejectsADuplicateAddressAfterResolution() {
        val source=snapshot()
        val outbounds=source.getJSONArray("outbounds")
        outbounds.getJSONObject(0).put("server","192.0.2.1")
        val exit=JSONObject(outbounds.getJSONObject(0).toString())
            .put("server","exit.example.test").put("detour","selected").put("tag","exit")
            .put("domain_resolver",JSONObject().put("server","bootstrap").put("strategy","prefer_ipv4"))
        outbounds.put(exit)
        source.getJSONObject("route").put("final","exit")
        source.getJSONObject("dns").put("outbound","exit")
        val projected=ClientXrayPrimaryProjection.prepare(source,false,allowHostnames=true)
        assertEquals("192.0.2.2",JSONObject(projected.forValidation().profileJson).getJSONObject("exit").getString("address"))
        assertThrows(ClientXrayPrimaryProjection.Rejected::class.java) { projected.resolveHosts { "192.0.2.1" } }
    }

    @Test fun keepsImportedTlsTransportAndRealityVisionFields() {
        fun project(parameters:String):JSONObject {
            val entries=ServerImport.read("vless://$id@192.0.2.80:8443?sni=peer.example.test&$parameters#Test")
            val template=ServerImport.build(entries,entries.single().id,false,60,0,"Cloudflare")
            val source=snapshot().put("outbounds",JSONArray().put(template.getJSONArray("outbounds").getJSONObject(1)))
            val tag=template.getJSONObject("route").getString("final")
            source.getJSONObject("route").put("final",tag)
            source.getJSONObject("dns").put("outbound",tag)
            return JSONObject(ClientXrayPrimaryProjection.prepare(source,false).profileJson)
        }
        val websocket=project("security=tls&type=ws&path=%2Fsocket&host=front.example.test&alpn=http%2F1.1")
        val ws=websocket.getJSONObject("transport")
        assertEquals("/socket",ws.getString("path"))
        assertEquals("front.example.test",ws.getString("host"))
        assertEquals("http/1.1",websocket.getJSONArray("alpn").getString(0))
        val grpc=project("security=tls&type=grpc&serviceName=mcrf.service&alpn=h2")
        assertEquals("mcrf.service",grpc.getJSONObject("transport").getString("serviceName"))
        for(mode in listOf("auto","packet-up","stream-up","stream-one")){
            val xhttp=project("security=tls&type=xhttp&path=%2Fsplit&host=front.example.test&alpn=h2&mode=$mode")
            val transport=xhttp.getJSONObject("transport")
            assertEquals(mode,transport.getString("mode"))
            assertEquals("/split",transport.getString("path"))
            assertEquals("front.example.test",transport.getString("host"))
        }
        val publicKey="A".repeat(42)+"E"
        val padded=project("security=tls&type=xhttp&mode=packet-up&extra=%7B%22xPaddingBytes%22%3A%22100-1000%22%7D")
        assertEquals("100-1000",padded.getJSONObject("transport").getString("xPaddingBytes"))
        assertThrows(ClientXrayPrimaryProjection.Rejected::class.java) {
            project("security=tls&type=xhttp&extra=%7B%22xPaddingBytes%22%3A%221000-100%22%7D")
        }
        val reality=project("security=reality&fp=chrome&pbk=$publicKey&sid=cafe&flow=xtls-rprx-vision-udp443")
        assertEquals(publicKey,reality.getJSONObject("reality").getString("publicKey"))
        assertEquals("cafe",reality.getJSONObject("reality").getString("shortId"))
        assertEquals("chrome",reality.getString("fingerprint"))
        assertEquals("xtls-rprx-vision-udp443",reality.getString("flow"))
        for(parameters in listOf(
            "security=tls&type=ws&path=%2Fsocket%3Fed%3D2048",
            "security=tls&type=ws&alpn=h2",
            "security=tls&type=grpc&serviceName=a&flow=xtls-rprx-vision",
            "security=tls&type=xhttp&mode=unknown",
            "security=tls&type=xhttp&host=user%40front.example.test",
            "security=tls&type=xhttp&extra=%7B%22downloadSettings%22%3A%7B%7D%7D",
            "security=reality&fp=chrome&pbk=$publicKey&sid=abc",
        )){
            assertThrows(ClientXrayPrimaryProjection.Rejected::class.java) { project(parameters) }
        }
    }

    @Test fun localProxyAcceptsOnlyAnExactLoopbackPlanAndKeepsCredentialsOutOfPlanAndSummary() {
        val source=snapshot()
        val mixed=JSONObject().put("type","mixed").put("listen","127.0.0.1").put("port",19090)
            .put("auth",JSONObject().put("enabled",true).put("username","test-user").put("password","test-password"))
        source.getJSONArray("inbounds").put(mixed)
        val prepared=ClientXrayPrimaryProjection.prepare(source,false)
        val local=JSONObject(prepared.settingsJson).getJSONObject("localProxy")
        assertEquals("test-user",local.getString("username"))
        assertEquals("test-password",local.getString("password"))
        assertFalse(prepared.toString().contains("test-password"))
        val plan=nativePlan().put("localProxyPort",19090)
        assertEquals(19090,prepared.verifyTunPlan(plan).localProxyPort)
        assertThrows(ClientXrayPrimaryProjection.Rejected::class.java) {
            prepared.verifyTunPlan(plan.put("localProxyPort",19091))
        }
        mixed.put("listen","0.0.0.0")
        assertRejected("XRAY_LOCAL_PROXY_UNSUPPORTED",source)
    }

    @Test fun productionSnapshotKeepsSelectedEndpointAndRejectsUnsupportedUserPolicy() {
        val entries=ServerImport.read("vless://$id@192.0.2.80:8443?security=tls&sni=peer.example.test#Test")
        val template=ServerImport.build(entries,entries.single().id,false,60,0,"Cloudflare")
        val routing=RouteRules.defaults().apply {getJSONObject("globalDns").put("protocol","UDP")}
        val tun=ClientTunSettings(mtu=1380,mixedEnabled=false)
        fun prepare(source:JSONObject=template, state:JSONObject=routing, localTun:ClientTunSettings=tun) =
            ClientXrayPrimaryRuntime.prepareSnapshot(source,state,true,false,localTun,ClientBehaviorSettings(),
                OptionalCoreSettings(),CoreTuningSettings())
        val projected=requireNotNull(prepare())
        assertEquals("192.0.2.80",JSONObject(projected.profileJson).getString("address"))
        assertEquals(8443,JSONObject(projected.profileJson).getInt("port"))
        assertEquals(1380,JSONObject(projected.settingsJson).getInt("mtu"))
        assertEquals("1.1.1.1",JSONObject(projected.settingsJson).getJSONArray("dns").getString(0))
        val domainEntries=ServerImport.read("vless://$id@vpn.example.test:8443?security=tls&sni=front.example.test#Test")
        val domainTemplate=ServerImport.build(domainEntries,domainEntries.single().id,false,60,0,"Cloudflare")
        val domain=requireNotNull(prepare(source=domainTemplate))
        assertEquals(true,domain.requiresBootstrap)
        assertEquals("front.example.test",JSONObject(domain.forValidation().profileJson).getString("serverName"))

        val defaultDns=JSONObject(requireNotNull(prepare(state=RouteRules.defaults())).settingsJson)
        assertEquals("https://cloudflare-dns.com/dns-query",defaultDns.getString("dohUrl"))
        assertThrows(IllegalArgumentException::class.java) { prepare(localTun=tun.copy(mixedEnabled=true)) }
        assertThrows(IllegalArgumentException::class.java) {
            prepare(source=JSONObject(template.toString()).apply {
                getJSONObject("dns").getJSONArray("servers").getJSONObject(0).put("server","192.0.2.53")
            })
        }
        assertThrows(IllegalArgumentException::class.java) {
            prepare(state=JSONObject(routing.toString()).apply {
                getJSONArray("rules").put(JSONObject().put("id","r1").put("target","block").put("text","geosite:ru"))
            })
        }
    }

    @Test fun productionSnapshotProjectsConfiguredExitAndRejectsAnUnavailableExit() {
        val entry=ServerImport.read("vless://$id@192.0.2.80:8443?security=tls&sni=entry.example.test#Entry").single()
        val exit=ServerImport.read("vless://$id@192.0.2.81:443?security=tls&sni=exit.example.test#Exit").single()
        val template=ServerImport.build(listOf(entry),entry.id,false,60,0,"Cloudflare")
        val original=template.toString()
        val routing=RouteRules.defaults().apply {
            getJSONObject("globalDns").put("protocol","UDP")
            put(RouteServerPlan.DEFAULT_EXIT,exit.id)
        }
        fun prepare(catalogue:List<ServerImport.Server>) = ClientXrayPrimaryRuntime.prepareSnapshot(
            template,routing,true,false,ClientTunSettings(mtu=1380,mixedEnabled=false),ClientBehaviorSettings(),
            OptionalCoreSettings(),CoreTuningSettings(),catalogue=catalogue)

        val projected=JSONObject(requireNotNull(prepare(listOf(entry,exit))).profileJson)
        assertEquals("192.0.2.80",projected.getString("address"))
        assertEquals("192.0.2.81",projected.getJSONObject("exit").getString("address"))
        assertEquals(443,projected.getJSONObject("exit").getInt("port"))
        assertEquals(original,template.toString())
        assertThrows(IllegalArgumentException::class.java) { prepare(listOf(entry)) }
        routing.put(RouteServerPlan.DEFAULT_EXIT,entry.id)
        assertThrows(IllegalArgumentException::class.java) { prepare(listOf(entry,exit)) }
    }

    @Test fun productionXrayChainKeepsXhttpAtEitherHopWithoutAdmittingItToTheSingBoxPath() {
        val raw=ServerImport.read("vless://$id@192.0.2.80:8443?security=tls&sni=entry.example.test#TCP").single()
        val xhttp=ServerImport.read("vless://$id@192.0.2.81:443?security=tls&sni=exit.example.test&type=xhttp&path=%2Frelay&mode=stream-one#XHTTP").single()
        assertTrue(RouteServerPlan.xrayPrimaryChainEligible(xhttp))
        assertFalse(RouteServerPlan.chainEligible(xhttp))
        for((entry,exit) in listOf(raw to xhttp,xhttp to raw)) {
            val template=ServerImport.build(listOf(entry),entry.id,false,60,0,"Cloudflare")
            val routing=RouteRules.defaults().apply {
                getJSONObject("globalDns").put("protocol","UDP")
                put(RouteServerPlan.DEFAULT_EXIT,exit.id)
            }
            val prepared=ClientXrayPrimaryRuntime.prepareSnapshot(template,routing,true,false,
                ClientTunSettings(mtu=1380,mixedEnabled=false),ClientBehaviorSettings(),OptionalCoreSettings(),
                CoreTuningSettings(),catalogue=listOf(raw,xhttp))
            val profile=JSONObject(requireNotNull(prepared).profileJson)
            val xhttpHop=if(entry.id==xhttp.id)profile else profile.getJSONObject("exit")
            assertEquals("192.0.2.81",xhttpHop.getString("address"))
            val transport=xhttpHop.getJSONObject("transport")
            assertEquals("xhttp",transport.getString("type"))
            assertEquals("/relay",transport.getString("path"))
            assertEquals("stream-one",transport.getString("mode"))
        }
    }

    @Test fun optInFakeDnsIsExplicitInBothSnapshotsAndKeepsTunDns() {
        for (fakeIpv6 in listOf(false, true)) {
            val source = snapshot()
            source.getJSONArray("inbounds").getJSONObject(0).put("dns_mode", "fakeip")
            source.getJSONObject("dns").put("mode", "fakeip").put("fakeIpv6", fakeIpv6)
            val prepared = ClientXrayPrimaryProjection.prepare(source, requiresOwnerIsolation = false)
            val settings = JSONObject(prepared.settingsJson)
            assertEquals(true, settings.getBoolean("fakeIp"))
            assertEquals(fakeIpv6, settings.getBoolean("fakeIpv6"))
            assertEquals(dnsServers, settings.getJSONArray("dns").toString())
            prepared.verifyTunPlan(nativePlan())
        }
        assertRejected("XRAY_DNS_UNSUPPORTED", snapshot().apply {
            getJSONObject("dns").put("mode", "fakeip").put("fakeIpv6", true)
        })
    }

    @Test fun rejectsDnsOrTransportSemanticsTheNativeCandidateCannotPreserve() {
        assertRejected("XRAY_DNS_UNSUPPORTED", snapshot().apply {
            getJSONObject("dns").put("mode", "managed")
        })
        assertRejected("XRAY_DNS_UNSUPPORTED", snapshot().apply {
            getJSONObject("dns").put("servers", JSONArray().put("https://resolver.example.test/dns-query"))
        })
        assertRejected("XRAY_TUN_UNSUPPORTED", snapshot().apply {
            getJSONArray("inbounds").getJSONObject(0).put("dns_mode", "hijack")
        })
        assertRejected("XRAY_PROFILE_UNSUPPORTED", snapshot().apply {
            getJSONArray("outbounds").getJSONObject(0).put("server", "unresolved.example.test")
        })
        assertRejected("XRAY_PROFILE_UNSUPPORTED", snapshot().apply {
            getJSONArray("outbounds").getJSONObject(0).getJSONObject("tls").put("insecure", true)
        })
        assertRejected("XRAY_PROFILE_UNSUPPORTED", snapshot().apply {
            getJSONArray("outbounds").getJSONObject(0).put("transport", JSONObject("""{"type":"ws"}"""))
        })
    }

    @Test fun rejectsMismatchedNativePlanBeforeTunCreation() {
        val prepared = ClientXrayPrimaryProjection.prepare(snapshot(), requiresOwnerIsolation = false)
        val plans = listOf(
            nativePlan().put("mtu", "1400"),
            nativePlan().put("dns", JSONArray().put("192.0.2.54")),
            nativePlan().put("routes", JSONArray().put("0.0.0.0/0")),
            nativePlan().put("excludedApps", JSONArray().put("owned.example")),
            nativePlan().put("requiresVpnNetworkHandle", true),
        )
        for (plan in plans) {
            val error = assertThrows(ClientXrayPrimaryProjection.Rejected::class.java) { prepared.verifyTunPlan(plan) }
            assertEquals("XRAY_TUN_PLAN_MISMATCH", error.code)
        }
    }

    private fun assertRejected(code: String, snapshot: JSONObject, isolation: Boolean = false) {
        val rejected = assertThrows(ClientXrayPrimaryProjection.Rejected::class.java) {
            ClientXrayPrimaryProjection.prepare(snapshot, requiresOwnerIsolation = isolation)
        }
        assertEquals(code, rejected.code)
    }

    @Test fun rejectionExplainsKnownStageWithoutEchoingUnknownWorkerText() {
        assertTrue(ClientXrayPrimaryProjection.Rejected("XRAY_DNS_UNSUPPORTED").message.orEmpty().contains("DNS"))
        val unexpected="fixture private settings"
        assertFalse(ClientXrayPrimaryProjection.Rejected(unexpected).message.orEmpty().contains(unexpected))
    }
}
