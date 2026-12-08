package org.mcrf.client

import java.util.Base64
import java.util.Locale
import java.util.TreeMap

/** PQ VLESS belongs to the primary Xray graph contract, never a lossy sing-box node. */
internal object VlessXrayUri {
    class UnsupportedEncryption:IllegalArgumentException("Шифрование VLESS не поддерживается: нужен none или корректный mlkem768x25519plus для основного Xray.")
    fun validateEncryption(value:String) {
        val fields=value.split('.')
        val valid=fields.size>=4&&fields[0]=="mlkem768x25519plus"&&
            fields[1] in setOf("native","xorpub","random")&&fields[2] in setOf("1rtt","0rtt")&&
            fields.drop(3).any {it.length>=20}&&
            fields.drop(3).all {part->part.length<20||runCatching {
                part.matches(Regex("[A-Za-z0-9_-]+"))&&Base64.getUrlDecoder().decode(part).size in setOf(32,1184)
            }.getOrDefault(false)}
        if(!valid)throw UnsupportedEncryption()
    }

    fun convert(source:ServerImport.Server,query:Map<String,String>):ServerImport.Server {
        val q=TreeMap<String,String>(String.CASE_INSENSITIVE_ORDER).apply {
            query.forEach {(key,value)->
                require(!containsKey(key)||get(key)==value) {"В ссылке повторён параметр с разными значениями."}
                put(key,value)
            }
        }
        val encryption=requireNotNull(q["encryption"])
        validateEncryption(encryption)
        val transport=ServerLinkOptions.transport(q["type"]?:q["network"]?:"tcp")
        val security=q["security"]?:"none"
        val common=setOf("encryption","type","network","security","flow")
        val protection=if(security=="none")emptySet() else setOf("sni","servername","fp","fingerprint","alpn","insecure","allowinsecure")+
            if(security=="reality")setOf("pbk","sid","spx","mldsa65verify")else emptySet()
        val options=when(transport){
            "tcp"->setOf("headertype")
            "ws","httpupgrade"->setOf("host","path")
            "grpc"->setOf("servicename","authority","mode")
            "xhttp"->setOf("host","path","mode","extra")
            else->emptySet()
        }
        require(q.keys.all {it.lowercase(Locale.ROOT) in common+protection+options}) {
            "Основной Xray не может сохранить все параметры этой ссылки VLESS."
        }
        q["headerType"]?.let {require(it.equals("none",true)) {"Заголовок TCP этой ссылки VLESS не поддерживается."}}
        q["flow"]?.let {require(it in setOf("","xtls-rprx-vision","xtls-rprx-vision-udp443")) {"Поток VLESS не поддерживается основным Xray."}}
        val outbound=XrayConfig.fromSingBox(requireNotNull(source.outbound)).put("tag","proxy")
        outbound.getJSONObject("settings").getJSONArray("vnext").getJSONObject(0)
            .getJSONArray("users").getJSONObject(0).put("encryption",encryption)
        val stream=outbound.getJSONObject("streamSettings")
        if(transport=="grpc") {
            val settings=stream.getJSONObject("grpcSettings")
            q["authority"]?.let {settings.put("authority",it)}
            q["mode"]?.let {mode->
                require(mode in setOf("gun","multi")) {"Режим gRPC этой ссылки VLESS не поддерживается."}
                settings.put("multiMode",mode=="multi")
            }
        }
        if(security=="reality") {
            val settings=stream.getJSONObject("realitySettings")
            q["spx"]?.let {settings.put("spiderX",it)}
            q["mldsa65Verify"]?.let {settings.put("mldsa65Verify",it)}
        }
        val configuration=XrayFullProfile.standaloneOutbound(outbound,source.name)
        return ServerImport.Server(source.original,source.name,"xray-profile",source.host,source.port,
            null,null,configuration,profileDns=source.profileDns)
    }
}
