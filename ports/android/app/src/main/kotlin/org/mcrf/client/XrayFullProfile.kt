package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** Preserve the provider graph; do not approximate Xray balancers as sing-box urltest. */
internal object XrayFullProfile {
    const val PROTOCOL="mcrf-full-profile"
    const val CAPABILITY="full-profile-routing-v1"
    const val PACKAGE_CAPABILITY="org.mcrf.engines.xray-primary.full-profile"
    const val PRIMARY_CONTRACT="MCRF_XRAY_PRIMARY_FULL_PROFILE_V2"
    const val MAX_PROFILE_BYTES=128*1024
    const val DNS_TARGET="198.18.0.53"
    private const val POOL="xraySharedProfiles"
    private const val REF="mcrfSharedXray"
    private const val STANDALONE_URI="standalone_uri"
    private val sharedKeys=listOf("routing","dns","policy","stats","observatory","burstObservatory")
    fun moduleReady(context:android.content.Context)=runCatching {
        EngineModules.installation(context,ClientXrayPrimaryIdentity.KIND).metaData?.getString(PACKAGE_CAPABILITY)==PRIMARY_CONTRACT
    }.getOrDefault(false)
    fun isProfile(raw:JSONObject)=raw.optJSONArray("outbounds")?.let {a->
        (0 until a.length()).any {a.optJSONObject(it)?.has("protocol")==true}
    }==true
    fun isOutbound(out:JSONObject)=out.optString("protocol")==PROTOCOL
    fun contains(config:JSONObject?)=config?.optJSONArray("outbounds")?.let {a->
        (0 until a.length()).any {a.optJSONObject(it)?.optJSONObject("outbound")?.let(::isOutbound)==true}
    }==true
    fun wrapper(config:JSONObject?):JSONObject?=config?.optJSONArray("outbounds")?.let {a->
        (0 until a.length()).mapNotNull {a.optJSONObject(it)?.optJSONObject("outbound")?.takeIf(::isOutbound)}.singleOrNull()
    }
    fun localRoutingOnly(config:JSONObject?)=wrapper(config)?.optBoolean(STANDALONE_URI)==true
    fun standaloneUri(config:JSONObject):JSONObject=JSONObject(config.toString()).also {copy->
        requireNotNull(wrapper(copy)).put(STANDALONE_URI,true).put("routing_mode","mcrf")
    }
    fun standaloneOutbound(outbound:JSONObject,name:String="VLESS"):JSONObject {
        val peer=JSONObject(outbound.toString())
        if(!peer.has("tag"))peer.put("tag","proxy")
        require(peer.getString("tag").isNotBlank()&&peer.getString("tag").length<=256)
        val graph=JSONObject().put("remarks",name)
            .put("inbounds",JSONArray().put(JSONObject().put("tag","uri-input").put("protocol","socks")
                .put("listen","127.0.0.1").put("port",10808).put("settings",JSONObject().put("auth","noauth").put("udp",true))))
            .put("outbounds",JSONArray().put(peer))
        return standaloneUri(requireNotNull(fromJson(graph).configuration))
    }
    private fun addresses(graph:JSONObject):List<JSONObject> = buildList {
        fun scan(value:Any?){when(value){
            is JSONObject->{if(value.has("address")){require(value.opt("address") is String);add(value)};value.keys().forEach {scan(value.opt(it))}}
            is JSONArray->repeat(value.length()){scan(value.opt(it))}
        }}
        val outputs=graph.getJSONArray("outbounds")
        repeat(outputs.length()){scan(outputs.getJSONObject(it).optJSONObject("settings"))}
        require(size<=512){"Слишком много адресов в профиле Xray."}
    }
    fun needsBootstrap(graph:JSONObject)=addresses(graph).any {RouteRules.literal(it.getString("address"))==null}
    fun resolveAddresses(graph:JSONObject,resolve:(String)->String){
        val resolved=mutableMapOf<String,String>()
        addresses(graph).forEach {node->val address=node.getString("address")
            if(RouteRules.literal(address)==null)node.put("address",resolved.getOrPut(address){resolve(address)})
        }
    }
    fun ruleSetCount(entries:List<ServerImport.Server>):Int=entries.mapNotNull {entry->
        entry.configuration?.optJSONArray("outbounds")?.optJSONObject(0)?.optJSONObject("outbound")
            ?.takeIf(::isOutbound)?.optJSONObject("profile")?.let {profile->
                val context=JSONObject();sharedKeys.forEach {key->if(profile.has(key))context.put(key,profile.get(key))};digest(context)
            }
    }.distinct().size
    fun fromJson(raw:JSONObject):ServerImport.Server {
        val inputs=raw.optJSONArray("inbounds")
        if(inputs==null||inputs.length() !in 1..8)
            throw CompatibilityImportFormats.UnsupportedFormat("Полный профиль Xray должен содержать исходные входы SOCKS/HTTP для сохранения правил.")
        require(raw.keys().asSequence().all {it in setOf("remarks","ps","log","outbounds","inbounds")+sharedKeys}) {
            "Полный профиль Xray содержит неподдерживаемые разделы."
        }
        val source=canonical(raw)
        require(source.toByteArray().size<=MAX_PROFILE_BYTES){"Отдельный профиль Xray больше 128 КБ."}
        val outputs=raw.getJSONArray("outbounds");require(outputs.length() in 1..256)
        val name=raw.optString("remarks",raw.optString("ps","Профиль Xray")).ifBlank {"Профиль Xray"}
        require(name.length<=256&&name.none(Char::isISOControl))
        val graph=JSONObject(raw.toString()).apply {remove("remarks");remove("ps");remove("log")}
        val wrapper=JSONObject().put("protocol",PROTOCOL).put("profile",graph).put("routing_mode","server")
        val config=JSONObject().put("outbounds",JSONArray().put(JSONObject().put("type","xray-profile").put("tag","proxy").put("outbound",wrapper)))
            .put("route",JSONObject().put("final","proxy").put("rules",JSONArray()))
        return ServerImport.Server(source,name,"xray-profile","Конфигурация Xray",0,null,null,config)
    }
    fun mode(config:JSONObject,value:String?):JSONObject {
        val result=JSONObject(config.toString());val a=result.optJSONArray("outbounds")?:return result
        repeat(a.length()){i->a.getJSONObject(i).optJSONObject("outbound")?.takeIf(::isOutbound)?.let {outbound->
            outbound.put("routing_mode",if(outbound.optBoolean(STANDALONE_URI)||value=="mcrf")"mcrf"else"server")
        }}
        return result
    }
    /** Sorted keys make identities independent of JSONObject's map iteration. */
    fun canonical(value:Any?):String=when(value){
        null,JSONObject.NULL->"null"
        is JSONObject->value.keys().asSequence().sorted().joinToString(",","{","}"){JSONObject.quote(it)+":"+canonical(value.get(it))}
        is JSONArray->(0 until value.length()).joinToString(",","[","]"){canonical(value.get(it))}
        is String->JSONObject.quote(value)
        is Boolean->value.toString()
        is Number->JSONObject.numberToString(value)
        else->error("Неподдерживаемое значение JSON")
    }
    private fun digest(value:JSONObject)=MessageDigest.getInstance("SHA-256").digest(canonical(value).toByteArray())
        .joinToString(""){"%02x".format(it.toInt()and 255)}
    private fun lists(root:JSONObject):List<JSONArray> = buildList {
        root.optJSONArray("servers")?.let(::add);root.optJSONArray("inviteServers")?.let(::add)
        root.optJSONArray("subscriptions")?.let {a->repeat(a.length()){a.getJSONObject(it).optJSONArray("servers")?.let(::add)}}
    }
    /** Deduplicate on disk only. Public links and live entry identities remain self-contained. */
    fun compactCatalogue(source:JSONObject):JSONObject {
        val root=JSONObject(source.toString());val pool=JSONObject()
        lists(root).forEach {a->repeat(a.length()){i->
            val link=a.getString(i)
            if(link.trimStart().startsWith('{')){
                val profile=JSONObject(link)
                if(isProfile(profile)){
                    val shared=JSONObject();sharedKeys.forEach {key->if(profile.has(key))shared.put(key,profile.remove(key))}
                    val hash=digest(shared);pool.put(hash,shared);profile.put(REF,hash)
                    a.put(i,canonical(profile))
                }
            }
        }}
        if(pool.length()>0)root.put(POOL,pool)
        return root
    }
    fun expandCatalogue(source:JSONObject):JSONObject {
        if(!source.has(POOL))return source
        val root=JSONObject(source.toString());val pool=root.getJSONObject(POOL)
        require(pool.length()<=1000)
        pool.keys().forEach {hash->require(hash.matches(Regex("[a-f0-9]{64}"))&&digest(pool.getJSONObject(hash))==hash)}
        var expandedBytes=0
        lists(root).forEach {a->repeat(a.length()){i->
            val link=a.getString(i)
            if(link.trimStart().startsWith('{')){
                val profile=JSONObject(link)
                if(profile.has(REF)){
                    require(isProfile(profile));val shared=pool.getJSONObject(profile.getString(REF))
                    require(shared.keys().asSequence().all {it in sharedKeys})
                    profile.remove(REF)
                    shared.keys().forEach {key->require(!profile.has(key));profile.put(key,shared.get(key))}
                    val full=canonical(profile);require(full.toByteArray().size<=MAX_PROFILE_BYTES)
                    expandedBytes+=full.toByteArray().size;require(expandedBytes<=16*1024*1024)
                    a.put(i,full)
                }
            }
        }}
        root.remove(POOL);return root
    }
}
