package org.mcrf.client

import android.app.Instrumentation
import android.os.Bundle
import android.widget.CheckBox
import java.net.URL
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import org.json.JSONObject

internal object SubscriptionHwidDeviceChecks {
    fun run(test:Instrumentation,host:MainActivity,args:Bundle):String {
        val context=test.targetContext
        val port=requireNotNull(args.getString("port")).toInt()
        val cert=CertificateFactory.getInstance("X.509").generateCertificate(android.util.Base64.decode(args.getString("cert"),0).inputStream())
        val keys=KeyStore.getInstance(KeyStore.getDefaultType()).apply {load(null);setCertificateEntry("qa",cert)}
        val trust=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {init(keys)}
        val tls=SSLContext.getInstance("TLS").apply {init(null,trust.trustManagers,null)}
        val oldFactory=HttpsURLConnection.getDefaultSSLSocketFactory()
        val store=ProfileStore(context,"connections.enc");val original=store.read()
        val defaults=SubscriptionOptionsStore.load(context)
        fun main(action:()->Unit){var error:Throwable?=null;test.runOnMainSync {try{action()}catch(e:Throwable){error=e}};error?.let {throw it};test.waitForIdleSync()}
        val source="vless://11111111-1111-4111-8111-111111111111@example.com:443?security=tls#HWID"
        val a="https://localhost:$port/hwid-a";val b="https://localhost:$port/hwid-b"
        val identity=SubscriptionUpdates.identity(context)
        fun digest(value:String)=MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString(""){"%02x".format(it.toInt()and 255)}
        fun verify(url:String,enabled:Boolean){
            // Real production fetch and real TLS socket; server returns only a digest/count, never raw identity.
            val name=SubscriptionUpdates.fetch(context,url).servers.single().name
            check(name==if(enabled)"${digest(identity)}:4"else"none:0") {"Actual HTTPS device headers disagree with consent"}
        }
        try {
            HttpsURLConnection.setDefaultSSLSocketFactory(tls.socketFactory)
            host.catalogue.importFetched("",mapOf(a to SubscriptionClient.Downloaded(ServerImport.read(source),JSONObject(),"Happ",sendDeviceHeaders=false),
                b to SubscriptionClient.Downloaded(ServerImport.read(source),JSONObject(),"Happ",sendDeviceHeaders=false)))
            verify(a,false);verify(b,false)
            val id=host.catalogue.subscriptions().single {it.getString("url")==a}.getString("id")
            fun dialog(value:Boolean,save:Boolean){
                lateinit var popup:android.app.AlertDialog
                main {
                val current=Connections(context).apply {load()}.subscriptions().single {it.getString("id")==id}
                popup=checkNotNull(SubscriptionCompatibilityUi.show(host,"Happ",SubscriptionDeviceConsent.allowed(current,false)){agent,allowed->
                    host.catalogue.configureSubscription(id,"HWID QA",agent,allowed)
                })
                }
                main {
                val checkbox=checkNotNull(popup.window?.decorView?.findViewWithTag<CheckBox>("subscription-send-hwid"))
                checkbox.isChecked=value
                check(popup.getButton(if(save)android.app.AlertDialog.BUTTON_POSITIVE else android.app.AlertDialog.BUTTON_NEGATIVE).performClick())
                }
                if(save)check(SubscriptionDeviceConsent.allowed(Connections(context).apply {load()}.subscriptions().single {it.getString("id")==id},false)==value) {"Checkbox save did not persist"}
            }
            dialog(true,false);verify(a,false)
            dialog(true,true);host.catalogue.load();verify(a,true);verify(b,false)
            val downloaded=SubscriptionUpdates.fetch(context,a)
            check(downloaded.sendDeviceHeaders==null) {"Background fetch pinned global consent"}
            host.catalogue.refreshFetched(mapOf(a to downloaded))
            host.catalogue.load();verify(a,true)
            // Cross-origin redirect must strip all four headers.
            check(SubscriptionUpdates.fetch(context,"https://localhost:$port/hwid-redirect",sendDeviceHeaders=true).servers.single().name=="none:0")
            dialog(false,true);host.catalogue.load();verify(a,false);verify(b,false)
            check(SubscriptionOptionsStore.load(context)==defaults)
            return "HWID_REAL_HTTPS_PASS: checkbox save/cancel, opt-in/out, persisted reload, sibling isolation, refresh preservation, redirect stripping"
        } finally {
            HttpsURLConnection.setDefaultSSLSocketFactory(oldFactory)
            store.write(original);host.catalogue.load()
        }
    }
}
