package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.net.URLEncoder
import java.util.Base64

class VlessXrayUriTest {
    private val id="11111111-1111-4111-8111-111111111111"
    private val encryption="mlkem768x25519plus.native.0rtt."+Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32){7})
    private val prefix="vless://$id@fixture.invalid:443?encryption=$encryption"
    private fun graph(entry:ServerImport.Server)=requireNotNull(XrayFullProfile.wrapper(entry.configuration)).getJSONObject("profile")
    private fun outbound(entry:ServerImport.Server)=graph(entry).getJSONArray("outbounds").getJSONObject(0)
    private fun user(entry:ServerImport.Server)=outbound(entry).getJSONObject("settings").getJSONArray("vnext")
        .getJSONObject(0).getJSONArray("users").getJSONObject(0)

    @Test fun pqUriPreservesIdentityAndUsesPrimaryFullProfileWithLocalRouting() {
        val uri="$prefix&type=tcp&security=none&headerType=none#PQ%20fixture"
        val entry=ServerImport.read(uri).single()
        assertEquals(uri,entry.original)
        assertEquals("PQ fixture",entry.name)
        assertEquals("fixture.invalid",entry.host)
        assertEquals(443,entry.port)
        assertEquals("xray-profile",entry.protocol)
        assertNull(entry.outbound)
        assertEquals(id,user(entry).getString("id"))
        assertEquals(encryption,user(entry).getString("encryption"))
        assertEquals("mcrf",XrayFullProfile.wrapper(entry.configuration)!!.getString("routing_mode"))
        val built=ServerImport.build(listOf(entry),entry.id,false,300,0,"9.9.9.9")
        assertEquals("mcrf",XrayFullProfile.wrapper(built)!!.getString("routing_mode"))
        assertFalse(graph(entry).has("dns"))
        assertFalse(graph(entry).has("routing"))
        val catalogue=ConnectionCatalogue("")
        catalogue.add(JSONArray().put(uri).toString())
        val restored=ConnectionCatalogue(catalogue.serialize()).entries().single()
        assertEquals(entry.id,restored.id)
        assertEquals(uri,restored.original)
        assertEquals(XrayFullProfile.canonical(entry.configuration),XrayFullProfile.canonical(restored.configuration))
    }

    @Test fun pqXhttpRetainsEncryptionTlsAndEveryExtraOption() {
        val extra=JSONObject().put("noGRPCHeader",true).put("xmux",JSONObject().put("maxConcurrency","8-16"))
        val entry=ServerImport.read("$prefix&type=xhttp&security=tls&sni=tls.invalid&fp=firefox&alpn=h2,http%2F1.1&host=front.invalid&path=%2Fstream&mode=packet-up&extra="+
            URLEncoder.encode(extra.toString(),"UTF-8")).single()
        val stream=outbound(entry).getJSONObject("streamSettings")
        assertEquals(encryption,user(entry).getString("encryption"))
        assertEquals("tls",stream.getString("security"))
        val tls=stream.getJSONObject("tlsSettings")
        assertEquals("tls.invalid",tls.getString("serverName"))
        assertEquals("firefox",tls.getString("fingerprint"))
        assertEquals(listOf("h2","http/1.1"),(0 until tls.getJSONArray("alpn").length()).map {tls.getJSONArray("alpn").getString(it)})
        val xhttp=stream.getJSONObject("xhttpSettings")
        assertEquals("front.invalid",xhttp.getString("host"))
        assertEquals("/stream",xhttp.getString("path"))
        assertEquals("packet-up",xhttp.getString("mode"))
        assertEquals(XrayFullProfile.canonical(extra),XrayFullProfile.canonical(xhttp.getJSONObject("extra")))
    }

    @Test fun pqRealityGrpcRetainsSecurityAndTransportOptions() {
        val entry=ServerImport.read("$prefix&type=grpc&security=reality&sni=front.invalid&fp=chrome&pbk=fixture-key&sid=abcd&spx=%2Fprobe&mldsa65Verify=fixture-verify&serviceName=rpc&authority=rpc.invalid&mode=multi").single()
        val stream=outbound(entry).getJSONObject("streamSettings")
        val reality=stream.getJSONObject("realitySettings")
        assertEquals("reality",stream.getString("security"))
        assertEquals("fixture-key",reality.getString("password"))
        assertEquals("abcd",reality.getString("shortId"))
        assertEquals("/probe",reality.getString("spiderX"))
        assertEquals("fixture-verify",reality.getString("mldsa65Verify"))
        val grpc=stream.getJSONObject("grpcSettings")
        assertEquals("rpc",grpc.getString("serviceName"))
        assertEquals("rpc.invalid",grpc.getString("authority"))
        assertTrue(grpc.getBoolean("multiMode"))
    }

    @Test fun unknownEncryptionIsExplicitForManualImportAndCountedInPartialSubscriptions() {
        val plain="vless://$id@fixture.invalid:443?encryption=none"
        for(value in listOf("custom","mlkem768x25519plus","mlkem768x25519plus.native.0rtt."+"x".repeat(32))) {
            val invalid=plain.substringBefore("?encryption=")+"?encryption=$value"
            val failure=runCatching {ServerImport.read(invalid)}.exceptionOrNull()
            assertTrue(failure is VlessXrayUri.UnsupportedEncryption)
            assertTrue(failure!!.message.orEmpty().contains("Шифрование VLESS"))
            val partial=ServerImport.readSubscription("$plain\n$invalid")
            assertEquals(1,partial.servers.size)
            assertEquals(1,partial.skipped)
        }
    }

    @Test fun mixedCasePqOptionsCannotBeAcceptedAndThenDiscarded() {
        val entry=ServerImport.read("$prefix&TyPe=grpc&SeCuRiTy=reality&SNI=front.invalid&FP=firefox&PBK=fixture-key&SID=ab&SPX=%2Fprobe&MLDSA65VERIFY=fixture-verify&SERVICENAME=rpc&AUTHORITY=rpc.invalid&MODE=multi").single()
        val stream=outbound(entry).getJSONObject("streamSettings")
        assertEquals("/probe",stream.getJSONObject("realitySettings").getString("spiderX"))
        assertEquals("fixture-verify",stream.getJSONObject("realitySettings").getString("mldsa65Verify"))
        assertEquals("rpc.invalid",stream.getJSONObject("grpcSettings").getString("authority"))
        assertTrue(stream.getJSONObject("grpcSettings").getBoolean("multiMode"))
    }

    @Test fun pqConversionRejectsOptionsItCannotPreserve() {
        for(option in listOf("unknown=1","type=tcp&headerType=http","type=ws&mode=multi","security=none&pbk=fixture")) {
            assertTrue(runCatching {ServerImport.read("$prefix&$option")}.isFailure)
        }
    }

    @Test fun savedAndGlobalServerChoiceCannotEnableProviderModeForStandaloneUri() {
        val uri="$prefix&type=tcp&security=none"
        val entry=ServerImport.read(uri).single()
        assertTrue(XrayFullProfile.localRoutingOnly(entry.configuration))
        assertEquals(setOf("mcrf"),ServerRoutingMode.choices(entry).keys)
        val forced=XrayFullProfile.mode(requireNotNull(entry.configuration),"server")
        assertEquals("mcrf",XrayFullProfile.wrapper(forced)!!.getString("routing_mode"))
        assertFalse(graph(entry).has("standalone_uri"))
        val saved=ConnectionEdits.apply(entry,JSONObject().put(ServerRoutingMode.KEY,"server"))
        val built=ServerImport.build(listOf(saved),saved.id,false,300,0,"9.9.9.9")
        assertEquals("mcrf",XrayFullProfile.wrapper(built)!!.getString("routing_mode"))
        assertEquals(entry.id,saved.id)
        assertEquals(uri,saved.original)
        val imported=ImportPlan.prepare(uri){error("No network")}.withRoutingChoices(mapOf(entry.id to "server"),emptySet()).entries.single()
        assertEquals("mcrf",imported.routingRules)
        assertEquals(uri,imported.original)
        assertEquals(entry.id,imported.id)
    }
}
