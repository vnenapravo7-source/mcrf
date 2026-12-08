package org.mcrf.client

import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder
import java.util.Base64
import javax.net.ssl.HttpsURLConnection

/** Converts the SWG panel's public, self-contained WDTT/CSQTT targets into app import links. */
internal object SwgInviteSubscription {
    private const val MAX_BYTES=1024*1024

    fun address(value:String):String {
        try {
            require(value.length<=8192)
            val uri=URI(value.trim());val fragment=uri.rawFragment.orEmpty()
            require(Regex("[A-Za-z0-9_-]{43}=?").matches(fragment))
            val key=Base64.getUrlDecoder().decode(fragment)
            require(key.size==32&&Base64.getUrlEncoder().withoutPadding().encodeToString(key)==fragment.removeSuffix("="))
            require(uri.scheme.equals("https",true)&&!uri.host.isNullOrBlank()&&uri.rawUserInfo==null&&
                uri.port in -1..65535&&uri.port!=0&&!uri.rawAuthority.endsWith(":" )&&uri.rawQuery==null)
            val path=uri.rawPath.orEmpty()
            require(path.startsWith('/')&&Regex("[A-Za-z0-9_-]{1,256}").matches(path.substringAfterLast('/')))
            require(uri.path.split('/').none {it=="."||it==".."}&&!Regex("%2[fF]|%5[cC]").containsMatchIn(path))
            return uri.toASCIIString()
        }catch(_:Exception){throw IllegalArgumentException("Некорректная ссылка набора обхода.")}
    }

    /** Preserve the operator's origin and prefix. The fragment is local-only, never part of a request. */
    internal fun endpoint(value:String):URI {
        val source=URI(address(value));val path=source.rawPath
        return URI("${source.scheme}://${source.rawAuthority}${path.substringBeforeLast('/')}/api/${path.substringAfterLast('/')}")
    }

    fun fetch(value:String,open:(URI)->HttpsURLConnection={it.toURL().openConnection() as HttpsURLConnection},userAgent:String="MCRF-Android",deviceHeaders:Map<String,String> = emptyMap()):String {
        val destination=endpoint(value)
        SubscriptionOptions.header(userAgent)
        val deadline=System.nanoTime()+30_000_000_000L
        fun remaining():Int {
            if(Thread.currentThread().isInterrupted)throw InterruptedException("Загрузка набора обхода отменена.")
            val left=(deadline-System.nanoTime())/1_000_000
            if(left<=0)throw java.net.SocketTimeoutException()
            return left.coerceAtMost(20_000).toInt()
        }
        remaining()
        val connection=try{open(destination)}catch(error:java.io.IOException){throw IllegalArgumentException("Не удалось загрузить набор обхода. Проверьте адрес и HTTPS-соединение.",error)}
        try {
            connection.instanceFollowRedirects=false;connection.useCaches=false;connection.connectTimeout=15_000;connection.readTimeout=remaining()
            connection.setRequestProperty("Accept","application/json");connection.setRequestProperty("Accept-Encoding","identity");connection.setRequestProperty("User-Agent",userAgent)
            require(deviceHeaders.keys.all {it in setOf("x-hwid","x-device-model","x-device-os","x-ver-os")})
            deviceHeaders.forEach {(key,value)->SubscriptionOptions.header(value);connection.setRequestProperty(key,value)}
            require(connection.responseCode==200){"Набор обхода временно недоступен."}
            require(connection.contentLengthLong<=MAX_BYTES){"Набор обхода слишком большой."}
            val data=java.io.ByteArrayOutputStream();val buffer=ByteArray(8192)
            connection.inputStream.use {input->while(true){
                connection.readTimeout=remaining()
                val count=input.read(buffer);if(count<0)break
                require(data.size()+count<=MAX_BYTES){"Набор обхода слишком большой."}
                data.write(buffer,0,count)
            }}
            val text=Charsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(data.toByteArray())).toString()
            return links(JSONObject(text))
        }catch(error:java.io.IOException){throw IllegalArgumentException("Не удалось загрузить набор обхода. Проверьте адрес и HTTPS-соединение.",error)}
        finally {connection.disconnect()}
    }

    internal fun links(response:JSONObject):String {
        require(response.optBoolean("ok")){"Набор обхода не готов."}
        val data=response.getJSONObject("data");val vk=mutableListOf<String>()
        data.optJSONArray("vk_links")?.let {array->for(i in 0 until array.length())stripVk(array.optString(i)).takeIf {it.isNotBlank()}?.let(vk::add)}
        val result=mutableListOf<String>();var unsupported=0;val peers=data.getJSONArray("peers")
        for(i in 0 until peers.length()){
            val targets=peers.getJSONObject(i).getJSONArray("targets")
            for(j in 0 until targets.length()){
                val target=targets.getJSONObject(j)
                val declared=target.optString("type")
                require(declared !in setOf("wdtt","csqtt")||target.has(declared)){"Повреждено поддерживаемое подключение набора обхода. Старые подключения сохранены."}
                if(!target.has("wdtt")&&!target.has("csqtt")){unsupported++;continue}
                for(kind in listOf("wdtt","csqtt"))if(target.has(kind))require(target.get(kind) is JSONObject){"Повреждено поддерживаемое подключение набора обхода. Старые подключения сохранены."}
                target.optJSONObject("wdtt")?.let {wd->
                    val hashes=hashes(wd.optString("vk_hash"),vk)
                    if(wd.optString("fork")=="qwdtt")result+=qwdtt(wd,hashes) else result+=wdtt(wd,hashes)
                }
                target.optJSONObject("csqtt")?.let {cs->result+=csqtt(cs,hashes(cs.optString("vk_hash"),vk))}
                require(result.size<=100){"Слишком много подключений набора обхода. Старые подключения сохранены."}
            }
        }
        require(result.size<=100){"Слишком много подключений набора обхода. Старые подключения сохранены."}
        if(result.isEmpty()){
            require(unsupported==0){"В наборе нет поддерживаемых подключений WDTT/CSQTT. Старые подключения сохранены."}
            return ""
        }
        return org.json.JSONArray().apply {result.distinct().forEach {item->put(if(item.startsWith('{'))JSONObject(item)else item)}}.toString()
    }

    private fun hashes(primary:String,links:List<String>)=(listOf(stripVk(primary))+links).filter {it.isNotBlank()}.distinct()
    private fun stripVk(value:String)=value.trim().substringAfterLast('/').substringBefore('?')
    private fun enc(value:Any?)=URLEncoder.encode(value?.toString().orEmpty(),Charsets.UTF_8.name()).replace("+","%20")
    private fun qwdtt(w:JSONObject,hashes:List<String>):String=buildString {
        append("qwdtt://config?peer=").append(enc(w.getString("endpoint_host")+":"+w.optInt("dtls_port",56000)))
        if(hashes.isNotEmpty())append("&hashes=").append(enc(hashes.joinToString(",")))
        append("&port=").append(enc(w.optInt("tun_port",9000))).append("&pass=").append(enc(w.getString("password")))
    }
    private fun wdtt(w:JSONObject,hashes:List<String>):String=buildString {
        append("wdtt://connect?v=1&host=").append(enc(w.getString("endpoint_host"))).append("&dtls=").append(enc(w.optInt("dtls_port",56000)))
        append("&wg=").append(enc(w.optInt("wg_port",56001))).append("&local=").append(enc(w.optInt("tun_port",9000))).append("&password=").append(enc(w.getString("password")))
        if(hashes.isNotEmpty())append("&hashes=").append(enc(hashes.joinToString(",")))
    }
    private fun csqtt(c:JSONObject,hashes:List<String>):String {
        if(c.optString("version").startsWith("2.5"))return JSONObject().put("type","csqtt").put("csqtt_generation","2.5")
            .put("csqtt_implementation","swg-panel-2.5.1").put("server",c.getString("endpoint_host")).put("server_port",c.getInt("port"))
            .put("password",c.getString("password")).put("hashes",org.json.JSONArray(hashes.take(6)))
            .put("workers",(hashes.size.coerceAtLeast(1)*10).coerceAtMost(20)).toString()
        return buildString {
        append("csqtt://connect?v=2&host=").append(enc(c.getString("endpoint_host"))).append("&peer=").append(c.getInt("port")).append("&password=").append(enc(c.getString("password")))
        if(hashes.isNotEmpty())append("&hashes=").append(hashes.take(6).joinToString("+"){enc(it)})
        }
    }
}
