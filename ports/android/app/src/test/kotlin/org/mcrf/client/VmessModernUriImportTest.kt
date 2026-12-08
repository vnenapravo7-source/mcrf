package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.net.URLEncoder
import java.util.Base64

class VmessModernUriImportTest {
    private val id="11111111-2222-4333-8444-555555555555"
    private val base="vmess://$id@fixture.invalid:443"
    private fun parse(query:String)=ServerImport.read("$base?$query#Modern%20VMess").single()

    @Test fun modernPlainVmessPreservesIdentityCipherAndCatalogueRoundtrip() {
        for(cipher in listOf("auto","none","zero","aes-128-gcm","chacha20-poly1305")) {
            val uri="$base?encryption=$cipher&security=none&type=tcp#Modern%20VMess"
            val entry=ServerImport.read(uri).single();val out=requireNotNull(entry.outbound)
            assertEquals(uri,entry.original)
            assertEquals("Modern VMess",entry.name)
            assertEquals("vmess",entry.protocol)
            assertEquals(id,out.getString("uuid"))
            assertEquals(cipher,out.getString("security"))
            assertEquals(0,out.getInt("alter_id"))
            assertFalse(out.has("tls"))
            val catalogue=ConnectionCatalogue("");catalogue.add(JSONArray().put(uri).toString())
            val restored=ConnectionCatalogue(catalogue.serialize()).entries().single()
            assertEquals(entry.id,restored.id)
            assertEquals(uri,restored.original)
            assertEquals(out.toString(),restored.outbound.toString())
        }
    }

    @Test fun modernVmessRetainsTlsAndXhttpOptionsAcrossSpellingVariants() {
        val extra=JSONObject().put("noGRPCHeader",true).put("xPaddingBytes","100-200")
        val entry=parse("ENCRYPTION=aes-128-gcm&SeCuRiTy=TLS&TYPE=XHTTP&SNI=tls.invalid&FP=firefox&ALPN=h2,http%2F1.1&HOST=front.invalid&PATH=%2Fstream&MODE=packet-up&EXTRA="+URLEncoder.encode(extra.toString(),"UTF-8"))
        val out=requireNotNull(entry.outbound)
        assertEquals("aes-128-gcm",out.getString("security"))
        val tls=out.getJSONObject("tls")
        assertTrue(tls.getBoolean("enabled"))
        assertEquals("tls.invalid",tls.getString("server_name"))
        assertEquals("firefox",tls.getJSONObject("utls").getString("fingerprint"))
        assertEquals(2,tls.getJSONArray("alpn").length())
        val transport=out.getJSONObject("transport")
        assertEquals("xhttp",transport.getString("type"))
        assertEquals("front.invalid",transport.getString("host"))
        assertEquals("/stream",transport.getString("path"))
        assertEquals("packet-up",transport.getString("mode"))
        assertEquals(extra.toString(),transport.getJSONObject("extra").toString())
    }

    @Test fun legacyBase64JsonIsStillDecodedAsTheOriginalVmessFormat() {
        val json=JSONObject().put("add","fixture.invalid").put("id",id).put("port","443").put("aid","0")
            .put("scy","auto").put("net","tcp").put("ps","Legacy VMess")
        val uri="vmess://"+Base64.getEncoder().encodeToString(json.toString().toByteArray())
        val entry=ServerImport.read(uri).single()
        assertEquals(uri,entry.original)
        assertEquals("Legacy VMess",entry.name)
        assertEquals(id,entry.outbound!!.getString("uuid"))
    }

    @Test fun malformedModernAndLegacyVmessAreNotAcceptedByFallbackOrLossyParsing() {
        for(uri in listOf("vmess://not-base64","vmess://invalid@fixture.invalid:443?encryption=auto",base.replace(":443",":0")+"?encryption=auto",
            "$base?encryption=unknown","$base?encryption=","$base?security=reality","$base?aid=64","$base?type=tcp&headerType=http",
            "$base?security=none&sni=discarded.invalid","$base?encryption=auto&ENCRYPTION=none","$base?unknown=1")) {
            assertTrue(runCatching {ServerImport.read(uri)}.isFailure)
        }
        val valid="$base?encryption=auto&security=none&type=tcp"
        val partial=ServerImport.readSubscription("$valid\n$base?encryption=unknown")
        assertEquals(1,partial.servers.size)
        assertEquals(1,partial.skipped)
    }
}
