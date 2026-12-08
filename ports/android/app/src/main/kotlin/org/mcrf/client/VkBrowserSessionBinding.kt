package org.mcrf.client

import android.webkit.CookieManager
import androidx.webkit.CookieManagerCompat
import androidx.webkit.WebViewFeature
import java.net.HttpCookie
import java.security.MessageDigest

/** Bind the confirmed OAuth identity to this app's browser session, without storing cookies. */
internal object VkBrowserSessionBinding {
    private val hosts=listOf("https://vk.ru/","https://vk.com/","https://login.vk.ru/","https://login.vk.com/")
    data class Snapshot(val proof:String,val expiresAt:Long)
    fun capture():Snapshot? {
        val cookies=CookieManager.getInstance()
        val binding=current()?:return null
        val expiry=if(WebViewFeature.isFeatureSupported(WebViewFeature.GET_COOKIE_INFO))
            expiry(hosts.associateWith {CookieManagerCompat.getCookieInfo(cookies,it)},System.currentTimeMillis()) else 0L
        return Snapshot(binding,expiry)
    }
    fun current():String? {
        val cookies=CookieManager.getInstance()
        return proof(hosts.associateWith(cookies::getCookie))
    }
    /** Zero means the provider/browser did not expose a persistent expiry, never a made-up year. */
    internal fun expiry(cookies:Map<String,List<String>>,now:Long):Long {
        val expiries=mutableListOf<Long>()
        for((host,headers) in cookies)for(header in headers) {
            val names=if(host in setOf("https://vk.ru/","https://vk.com/"))setOf("remixsid","remixsid6")else setOf("p")
            if(header.substringBefore('=').trim() !in names)continue
            val parsed=runCatching {HttpCookie.parse(header).single()}.getOrNull()?:return 0L
            if(parsed.maxAge<0)return 0L
            val millis=parsed.maxAge.coerceAtMost((Long.MAX_VALUE-now)/1000)*1000
            expiries+=now+millis
        }
        return expiries.minOrNull()?:0L
    }
    internal fun proof(cookies:Map<String,String?>):String? {
        var session=false
        val selected=cookies.toSortedMap().mapNotNull {(host,header)->
            val names=if(host in setOf("https://vk.ru/","https://vk.com/"))setOf("remixsid","remixsid6")else setOf("p")
            val values=header.orEmpty().split(';').map {it.trim().split('=',limit=2)}
                .filter {it.size==2&&it[0] in names&&it[1].isNotEmpty()}.sortedBy {it[0]}
            if(values.isEmpty())null else {
                if(names.contains("remixsid"))session=true
                host+"\n"+values.joinToString("\n") {"${it[0]}=${it[1]}"}
            }
        }
        if(!session)return null
        return MessageDigest.getInstance("SHA-256").digest(selected.joinToString("\n").toByteArray(Charsets.UTF_8))
            .joinToString(""){"%02x".format(it.toInt()and 255)}
    }
    fun matches(expected:String)=current()?.let {
        MessageDigest.isEqual(expected.toByteArray(Charsets.US_ASCII),it.toByteArray(Charsets.US_ASCII))
    }?:false
}
