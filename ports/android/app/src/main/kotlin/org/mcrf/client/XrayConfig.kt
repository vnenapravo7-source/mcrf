package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject

/** Exact single-hop VLESS conversion. Unsupported source options fail rather than disappear. */
object XrayConfig {
    fun vision(xray: JSONObject): Boolean = xray.optJSONObject("settings")?.optJSONArray("vnext")?.optJSONObject(0)
        ?.optJSONArray("users")?.optJSONObject(0)?.optString("flow")=="xtls-rprx-vision"
    private val diagnosticKeys=setOf("multiplex","packet_encoding","network","fragment","record_fragment",
        "certificate","certificate_public_key_sha256","min_version","max_version","tls_tricks","early_data_header_name",
        "max_early_data","udp_over_tcp","dialer_proxy","server_ports","connect_timeout","domain_strategy","ech",
        "inet4_bind_address","inet6_bind_address","bind_interface","tcp_fast_open","tcp_multi_path",
        "routing_mark","reuse_addr","udp_fragment","fallback_network_type")

    private fun only(node:JSONObject,allowed:Set<String>,section:String) {
        val unexpected=node.keys().asSequence().filterNot(allowed::contains).toList()
        if(unexpected.isEmpty())return
        val known=unexpected.filter(diagnosticKeys::contains).sorted()
        val unknown=unexpected.size-known.size
        val details=(known+listOfNotNull(unknown.takeIf {it>0}?.let {"неизвестных полей: $it"})).joinToString(", ")
        throw IllegalArgumentException("Xray не может сохранить параметры профиля ($section): $details.")
    }
    fun fromSingBox(source: JSONObject): JSONObject {
        val out=JSONObject(source.toString());only(out,setOf("type","tag","server","server_port","uuid","flow","tls","transport"),"VLESS")
        require(out.getString("type")=="vless");require(out.getInt("server_port") in 1..65535)
        val user=JSONObject().put("id",out.getString("uuid")).put("encryption","none")
        out.optString("flow").takeIf { it.isNotEmpty() }?.let { user.put("flow",it) }
        val stream=JSONObject().put("network","raw").put("security","none")
        out.optJSONObject("transport")?.let { tr ->
            val type=tr.getString("type");only(tr,when(type){"xhttp"->setOf("type","host","path","mode","extra");"ws"->setOf("type","path","headers");"httpupgrade"->setOf("type","path","host","headers");"grpc"->setOf("type","service_name");else->emptySet()},"транспорт")
            stream.put("network",type)
            val mapped=JSONObject(tr.toString())
            ServerLinkOptions.normalizeHttpUpgradeHost(mapped)
            mapped.remove("type")
            if(type=="xhttp")mapped.optJSONObject("extra")?.let {extra->
                xhttpAlias(extra,"sessionPlacement","sessionIDPlacement")
                xhttpAlias(extra,"sessionKey","sessionIDKey")
                extra.optJSONObject("xmux")?.let {xmux->
                    val converted=SingBoxXhttpOptions.rewriteLegacyXmux(xmux)
                    if(converted!=null)extra.put("xmux",converted)
                }
            }
            if(type=="grpc") {val name=mapped.getString("service_name");mapped.remove("service_name");mapped.put("serviceName",name)}
            stream.put(when(type){"xhttp"->"xhttpSettings";"ws"->"wsSettings";"httpupgrade"->"httpupgradeSettings";"grpc"->"grpcSettings";else->error("transport")},mapped)
        }
        applyTls(out,stream)
        return JSONObject().put("protocol","vless").put("settings",JSONObject().put("vnext",JSONArray().put(JSONObject()
            .put("address",out.getString("server")).put("port",out.getInt("server_port")).put("users",JSONArray().put(user)))))
            .put("streamSettings",stream)
    }

    /** Bound to the private SOCKS entry by the worker. Plain TLS and raw TCP only. */
    internal fun trojanChain(source:JSONObject):JSONObject {
        only(source,setOf("type","tag","server","server_port","password","tls"),"Trojan")
        require(source.getString("type")=="trojan" && source.getInt("server_port") in 1..65535)
        val password=source.getString("password")
        require(password.isNotBlank() && password.toByteArray(Charsets.UTF_8).size<=1024) {"Некорректный пароль Trojan."}
        val stream=JSONObject().put("network","raw").put("security","none")
        applyTls(source,stream)
        require(stream.optString("security")=="tls") {"Выход Trojan требует TLS."}
        val peer=JSONObject().put("address",source.getString("server")).put("port",source.getInt("server_port")).put("password",password)
        return JSONObject().put("protocol","trojan").put("settings",JSONObject().put("servers",JSONArray().put(peer)))
            .put("streamSettings",stream)
    }

    /** VMess AEAD only. Keep the chosen body cipher and reject removed alter IDs. */
    internal fun vmessChain(source:JSONObject):JSONObject {
        only(source,setOf("type","tag","server","server_port","uuid","security","alter_id","tls"),"VMess")
        require(source.getString("type")=="vmess" && source.getInt("server_port") in 1..65535)
        require(!source.has("alter_id") || source.opt("alter_id") == 0) {"Выход VMess требует Alter ID 0."}
        val id=source.getString("uuid")
        require(java.util.UUID.fromString(id).toString().equals(id,true)) {"Некорректный UUID VMess."}
        val cipher=source.optString("security","auto")
        require(cipher in setOf("auto","aes-128-gcm","chacha20-poly1305")) {"Шифр выхода VMess не поддерживается."}
        val stream=JSONObject().put("network","raw").put("security","none")
        applyTls(source,stream)
        require(stream.optString("security")=="tls") {"Выход VMess требует TLS."}
        val user=JSONObject().put("id",id).put("security",cipher)
        val peer=JSONObject().put("address",source.getString("server")).put("port",source.getInt("server_port"))
            .put("users",JSONArray().put(user))
        return JSONObject().put("protocol","vmess").put("settings",JSONObject().put("vnext",JSONArray().put(peer)))
            .put("streamSettings",stream)
    }

    private fun applyTls(out:JSONObject,stream:JSONObject) {
        out.optJSONObject("tls")?.let { tls ->
            only(tls,setOf("enabled","server_name","insecure","alpn","utls","reality"),"TLS")
            if(tls.optBoolean("enabled")) {
                val reality=tls.optJSONObject("reality")?.takeIf { it.optBoolean("enabled") }
                val settings=JSONObject().put("serverName",tls.optString("server_name",out.getString("server")))
                tls.optJSONObject("utls")?.let { utls -> only(utls,setOf("enabled","fingerprint"),"uTLS");if(utls.optBoolean("enabled")) settings.put("fingerprint",utls.getString("fingerprint")) }
                if(reality!=null) {
                    only(reality,setOf("enabled","public_key","short_id"),"REALITY");require(!tls.optBoolean("insecure")) { "REALITY не использует insecure TLS." }
                    require(!tls.has("alpn")) { "Явный ALPN профиля нельзя перенести в Xray REALITY без потери параметра." }
                    settings.put("password",reality.getString("public_key")).put("shortId",reality.optString("short_id"));if(!settings.has("fingerprint"))settings.put("fingerprint","chrome")
                    stream.put("security","reality").put("realitySettings",settings)
                } else {
                    require(!tls.optBoolean("insecure")) { "Закреплённое ядро Xray удалило allowInsecure; этот TLS профиль требует проверки сертификата или certificate pins." }
                    settings.put("allowInsecure",tls.optBoolean("insecure"));tls.optJSONArray("alpn")?.let { settings.put("alpn",JSONArray(it.toString())) }
                    stream.put("security","tls").put("tlsSettings",settings)
                }
            }
        }
    }

    private fun xhttpAlias(extra:JSONObject,alias:String,canonical:String){
        if(!extra.has(alias))return
        val value=extra.get(alias)
        require(!extra.has(canonical)||extra.get(canonical)==value) {"В XHTTP заданы разные параметры сессии."}
        extra.put(canonical,value)
        extra.remove(alias)
    }
}
