package org.mcrf.client

import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import java.net.URI
import java.net.URL
import java.util.Base64
import java.security.cert.Certificate
import javax.net.ssl.HttpsURLConnection

class SwgExternalSubscriptionTest {
    private val key=Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32){it.toByte()})
    private val token="abcdefghijklmnop"
    private fun supported()=JSONObject().put("type","wdtt").put("wdtt",JSONObject().put("fork","qwdtt")
        .put("endpoint_host","fixture.invalid").put("password","fixture-only").put("vk_hash","abcdefghijklmnop"))
    private fun body(vararg targets:Any)=JSONObject().put("ok",true).put("data",JSONObject().put("peers",JSONArray()
        .put(JSONObject().put("targets",JSONArray(targets.toList())))))
    private class Wire(url:URI,val bytes:ByteArray,val code:Int=200,val advertised:Long=bytes.size.toLong(),val redirect:String="https://other.invalid/leak"):HttpsURLConnection(url.toURL()) {
        var closed=false
        override fun disconnect(){closed=true}
        override fun usingProxy()=false
        override fun connect(){}
        override fun getResponseCode()=code
        override fun getContentLengthLong()=advertised
        override fun getInputStream()=bytes.inputStream()
        override fun getCipherSuite()="TLS_TEST"
        override fun getLocalCertificates():Array<Certificate>?=null
        override fun getServerCertificates():Array<Certificate> = emptyArray()
        override fun getHeaderField(name:String?):String?=if(name=="Location")redirect else null
    }
    @Test fun arbitraryOriginsPortsAndPrefixesPreserveOriginAndApiPath(){
        for(origin in listOf("https://operator.example","https://operator.example:443","https://operator.example:8444","https://192.0.2.5:8444","https://[2001:db8::1]:8444")){
            for(prefix in listOf("","/wd/sub","/wdtt/sub","/nested/subscription","/nested%20prefix")){
                val source="$origin$prefix/$token#$key"
                assertEquals(source,SwgInviteSubscription.address(source))
                assertEquals(URI("$origin$prefix/api/$token"),SwgInviteSubscription.endpoint(source))
                assertEquals(source,SubscriptionClient.address(source).toString())
                assertEquals(listOf(source),ImportPlan.subscriptionAddresses(source))
            }
        }
        assertEquals("https://operator.example/$token#$key=",SwgInviteSubscription.address("https://operator.example/$token#$key="))
    }
    @Test fun badKeysTokensAndAmbiguousUrlsAreRejectedBeforeOpening(){
        val sources=listOf("http://operator.example/$token#$key","https://u:p@operator.example/$token#$key",
            "https://operator.example:0/$token#$key","https://operator.example:65536/$token#$key",
            "https://operator.example/$token?leak=1#$key","https://operator.example/$token/keep/#$key",
            "https://operator.example/#$key","https://operator.example/path/../$token#$key",
            "https://operator.example/%2e%2e/$token#$key","https://operator.example/path%2Fhidden/$token#$key",
            "https://operator.example/$token#bad","https://operator.example/$token#$key==",
            "https://operator.example/$token#${Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(31))}")
        sources.forEach {source->
            assertThrows(source,IllegalArgumentException::class.java){SwgInviteSubscription.fetch(source,{error("Must not open")})}
            if(source.startsWith("https://"))assertThrows(source,IllegalArgumentException::class.java){ImportPlan.prepare(source){error("Must not fetch")}}
        }
    }
    @Test fun commonImportReallyFetchesSwgApiWithoutKeyAndUsesSelectedAgent(){
        val source="https://operator.example:8444/nested/$token#$key"
        var wire:Wire?=null;var requests=0
        val plan=ImportPlan.prepare(source){url->SubscriptionClient.fetch(url,SubscriptionClient.Opener {endpoint->
            requests++;assertEquals("https://operator.example:8444/nested/api/$token",endpoint.toString())
            assertNull(endpoint.rawFragment);assertFalse(endpoint.toString().contains(key))
            Wire(endpoint,body(supported(),JSONObject().put("type","wireguard")).toString().toByteArray()).also {wire=it}
        },options=SubscriptionOptions(userAgent="Happ"))}
        assertEquals(1,requests);assertEquals(1,plan.entries.size);assertEquals("qwdtt",plan.entries.single().protocol)
        assertEquals("Happ",wire!!.getRequestProperty("User-Agent"));assertEquals("application/json",wire!!.getRequestProperty("Accept"))
        assertNull(wire!!.getRequestProperty("Referer"));assertNull(wire!!.getRequestProperty("x-hwid"))
        assertFalse(wire!!.instanceFollowRedirects);assertTrue(wire!!.closed)
        assertEquals(source,plan.subscriptions.keys.single())
    }
    @Test fun redirectTlsFailureAndOversizeNeverFallbackOrRelaxSecurity(){
        val source="https://operator.example:8444/$token#$key";val endpoint=SwgInviteSubscription.endpoint(source)
        for(code in listOf(301,302,307,308,404)){
            val wire=Wire(endpoint,ByteArray(0),code);var opens=0
            assertThrows(IllegalArgumentException::class.java){SwgInviteSubscription.fetch(source,{opens++;wire})}
            assertEquals(1,opens);assertFalse(wire.instanceFollowRedirects);assertTrue(wire.closed)
        }
        val wire=Wire(endpoint,ByteArray(1024*1024+1){32},advertised=-1)
        val verifier=wire.hostnameVerifier;val factory=wire.sslSocketFactory
        assertThrows(IllegalArgumentException::class.java){SwgInviteSubscription.fetch(source,{wire})}
        assertSame(verifier,wire.hostnameVerifier);assertSame(factory,wire.sslSocketFactory);assertTrue(wire.closed)
        val failure=assertThrows(IllegalArgumentException::class.java){SwgInviteSubscription.fetch(source,{throw javax.net.ssl.SSLHandshakeException("invalid certificate")})}
        assertTrue(failure.cause is javax.net.ssl.SSLHandshakeException);assertFalse(failure.message.orEmpty().contains(key))
    }
    @Test fun mixedTargetsSkipUnsupportedButRejectMalformedSupported(){
        val mixed=body(JSONObject().put("type","wireguard"),supported(),JSONObject().put("type","amneziawg"))
        assertEquals(1,ServerImport.read(SwgInviteSubscription.links(mixed)).size)
        val unsupported=assertThrows(IllegalArgumentException::class.java){SwgInviteSubscription.links(body(JSONObject().put("type","wireguard")))}
        assertTrue(unsupported.message.orEmpty().contains("WDTT/CSQTT"))
        for(bad in listOf(JSONObject().put("wdtt",JSONObject.NULL),JSONObject().put("csqtt","broken"),JSONObject().put("wdtt",JSONObject()),JSONObject().put("type","csqtt"))){
            assertThrows(Exception::class.java){SwgInviteSubscription.links(body(supported(),bad))}
        }
    }
    @Test fun legacyInviteManifestAndSnapshotStillUseExactOperatorUrl(){
        for(origin in listOf("https://179.254.154.28/wd/sub","https://vnenapravo7.ru/wdtt/sub","https://outright7.site/wdtt/sub","https://operator.example:8444/custom")){
            val source="$origin/$token#$key"
            val manifest=InviteCodeSync.parseManifest(JSONObject().put("schema",1).put("subscriptionUrl","https://vpn.example/sub").put("bypassUrl",source))
            val effectiveOrigin=origin.replace("https://179.254.154.28/","https://kotopopo.shop/")
            assertEquals("$effectiveOrigin/$token#$key",manifest.bypass)
            var bypassCalls=0
            val prepared=InviteCodeSync.prepareAvailable(manifest,{ImportPlan.prepare("socks://127.0.0.1:1080"){error("Unexpected fetch")}}){
                bypassCalls++
                val text=SwgInviteSubscription.fetch(requireNotNull(manifest.bypass),{endpoint->
                    assertEquals("$effectiveOrigin/api/$token",endpoint.toString());assertNull(endpoint.rawFragment)
                    Wire(endpoint,body(JSONObject().put("type","amneziawg"),supported()).toString().toByteArray())
                })
                ImportPlan.prepare(text){error("Already fetched")}
            }
            assertEquals(1,bypassCalls);assertEquals(2,prepared.entries.size)
            var committed=false
            assertThrows(Exception::class.java){
                InviteCodeSync.prepareAvailable(manifest,{prepared}){
                    ImportPlan.prepare(SwgInviteSubscription.links(body(supported(),JSONObject().put("csqtt",JSONObject())))){error("Unexpected fetch")}
                };committed=true
            }
            assertFalse(committed)
        }
    }

    @Test fun ordinarySubscriptionRedirectCannotInjectAnSwgKey(){
        var opens=0
        val wire=Wire(URI("https://vpn.example/sub"),ByteArray(0),302,redirect="https://other.example/$token#$key")
        assertThrows(IllegalArgumentException::class.java){SubscriptionClient.fetch("https://vpn.example/sub",SubscriptionClient.Opener {opens++;wire})}
        assertEquals(1,opens);assertTrue(wire.closed)
    }
    @Test fun emptyBypassStillAllowsTheVpnPartOfAnInvite(){
        val source="https://179.254.154.28/wd/sub/$token#$key"
        val manifest=InviteCodeSync.parseManifest(JSONObject().put("schema",1).put("subscriptionUrl","https://vpn.example/sub").put("bypassUrl",source))
        val plan=InviteCodeSync.prepareAvailable(manifest,{ImportPlan.prepare("socks://127.0.0.1:1080"){error("No network")}}){
            val text=SwgInviteSubscription.fetch(source,{Wire(it,JSONObject("{\"ok\":true,\"data\":{\"peers\":[]}}").toString().toByteArray())})
            assertEquals("",text);ImportPlan.empty()
        }
        assertEquals(1,plan.entries.size);assertEquals("socks",plan.entries.single().protocol)
    }
}
