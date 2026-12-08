package org.mcrf.client

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SubscriptionDeviceConsentTest {
    private val url="https://example.com/sub"
    private val server="vless://11111111-1111-4111-8111-111111111111@example.com:443?security=tls#A"
    @Test fun explicitChoiceOverridesLegacyDefaultBothWays() {
        assertFalse(SubscriptionDeviceConsent.allowed(null,false))
        assertTrue(SubscriptionDeviceConsent.allowed(JSONObject(),true))
        assertFalse(SubscriptionDeviceConsent.allowed(JSONObject().put(SubscriptionDeviceConsent.KEY,false),true))
        assertTrue(SubscriptionDeviceConsent.allowed(JSONObject().put(SubscriptionDeviceConsent.KEY,true),false))
    }
    @Test fun permissionIsLocalAndSurvivesRefreshWithoutAffectingSibling() {
        val data=ConnectionCatalogue("")
        data.replaceSubscription(url,ServerImport.read(server),sendDeviceHeaders=true)
        data.replaceSubscription("https://other.example/sub",ServerImport.read(server),sendDeviceHeaders=false)
        val selected=data.subscriptions().first {it.getString("url")==url}
        data.configureSubscription(selected.getString("id"),"Private", "Custom/1",false)
        // Even a response metadata field named like the local consent cannot enable it.
        data.replaceSubscription(url,ServerImport.read(server),JSONObject().put(SubscriptionDeviceConsent.KEY,true))
        val restored=ConnectionCatalogue(data.serialize()).subscriptions()
        assertTrue(restored.all { !SubscriptionDeviceConsent.allowed(it,true) })
        data.configureSubscription(selected.getString("id"),"Private","Custom/2",true)
        val after=data.subscriptions()
        assertTrue(SubscriptionDeviceConsent.allowed(after.first {it.getString("url")==url},false))
        assertFalse(SubscriptionDeviceConsent.allowed(after.first {it.getString("url")!=url},true))
    }
    @Test fun malformedConsentCannotBeLoadedFromCatalogue() {
        val data=ConnectionCatalogue("")
        data.replaceSubscription(url,ServerImport.read(server))
        val json=JSONObject(data.serialize())
        json.getJSONArray("subscriptions").getJSONObject(0).put(SubscriptionDeviceConsent.KEY,"false")
        try {ConnectionCatalogue(json.toString());fail("String consent accepted")}catch(_:IllegalArgumentException){}
    }
    @Test fun encryptedSwgPanelRequestsUseTheSameExplicitHeaderPermission() {
        val key=java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32))
        for(enabled in listOf(false,true)) {
            lateinit var connection:javax.net.ssl.HttpsURLConnection
            val opener=SubscriptionClient.Opener {uri->
                assertEquals("/sub/api/fixture",uri.path);assertNull(uri.fragment)
                object:javax.net.ssl.HttpsURLConnection(uri.toURL()) {
                    override fun connect()=Unit
                    override fun disconnect()=Unit
                    override fun usingProxy()=false
                    override fun getCipherSuite()="TLS_AES_128_GCM_SHA256"
                    override fun getLocalCertificates():Array<java.security.cert.Certificate>?=null
                    override fun getServerCertificates():Array<java.security.cert.Certificate> = emptyArray()
                    override fun getResponseCode()=403
                }.also {connection=it}
            }
            try {SubscriptionClient.fetch("https://example.com/sub/fixture#$key",opener,"fixture-id",SubscriptionOptions(sendDeviceHeaders=enabled),"Phone","16");fail()}
            catch(_:IllegalArgumentException){}
            assertEquals(if(enabled)"fixture-id"else null,connection.getRequestProperty("x-hwid"))
            assertEquals(if(enabled)"Phone"else null,connection.getRequestProperty("x-device-model"))
            assertFalse(connection.instanceFollowRedirects)
        }
    }
}
