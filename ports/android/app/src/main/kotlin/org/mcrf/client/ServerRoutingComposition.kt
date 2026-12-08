package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject

/** One session snapshot for every primary/transport. Never mutates saved groups or provider metadata. */
internal object ServerRoutingComposition {
    const val MODE="runtimeServerRoutingMode"
    fun compose(local:JSONObject,provider:JSONObject?,mode:String,rawSourceRules:Boolean=false):JSONObject {
        require(ServerRoutingMode.valid(mode))
        if(mode=="mcrf")return JSONObject(local.toString()).put(MODE,mode)
        if(provider==null&&mode!="server")return (if(rawSourceRules)ServerRoutingMode.engineLocal(local,mode)else JSONObject(local.toString())).put(MODE,mode)
        val first=if(mode=="mcrf_first")local else provider
        val next=if(mode=="server")RouteRules.defaults()else ServerRoutingMode.engineLocal(local,mode)
        val geo=GeoDataConfig.defaults();val selectors=JSONArray();val providers=JSONArray();val all=JSONArray()
        fun append(source:JSONObject?,label:String) {
            if(source==null)return
            val origin=GeoDataConfig.value(source)
            val domainStrategy=HappRouteDomainPolicy.saved(origin)
            if(domainStrategy!=null)geo.put(HappRouteDomainPolicy.STRATEGY,domainStrategy.name)
            val old=origin.getJSONArray("selectors");val offset=selectors.length()
            val sourceSettings=JSONObject().also {s->listOf("source","geoipUrl","geositeUrl","cacheNamespace").forEach {key->if(origin.has(key))s.put(key,origin.get(key))}}
            repeat(old.length()){i->selectors.put(JSONObject(old.getJSONObject(i).toString()).apply {
                put("sourceSettings",optJSONObject("sourceSettings")?:sourceSettings);remove("bound");put("managedRule",true)
            })}
            val tags=mutableMapOf<String,String>()
            repeat(old.length()){i->tags["mcrf-geo-$i"]="mcrf-geo-${offset+i}"}
            ImportedRuleProviders.rows(origin).forEach {row->
                val tag="mcrf-import-${providers.length()}";tags[row.getString("tag")]=tag
                providers.put(JSONObject(row.toString()).put("tag",tag))
            }
            fun rewrite(node:Any?) {
                when(node){
                    is JSONObject->{
                        if(node.has("rule_set"))when(val value=node.get("rule_set")){
                            is String->node.put("rule_set",tags[value]?:value)
                            is JSONArray->repeat(value.length()){i->val tag=value.getString(i);value.put(i,tags[tag]?:tag)}
                        }
                        node.keys().asSequence().toList().forEach {rewrite(node.get(it))}
                    }
                    is JSONArray->repeat(node.length()){rewrite(node.get(it))}
                }
            }
            val rows=GeoDataConfig.orderedRules(source);val effective=JSONArray();var legacyAdded=false
            fun legacy(){if(legacyAdded)return;legacyAdded=true
                repeat(old.length()){i->val selector=old.getJSONObject(i)
                    if(!selector.optBoolean("bound")&&!selector.optBoolean("managedRule"))effective.put(JSONObject()
                        .put("id","geo-$i").put("name","Geo ${selector.getString("code")}").put("text","").put("mode","addresses")
                        .put("target",selector.getString("target")).put("enabled",true)
                        .put("nativeMatch",JSONObject().put("rule_set",JSONArray().put("mcrf-geo-$i"))))
                }
            }
            repeat(rows.length()){i->val row=rows.getJSONObject(i);if(RouteRules.countryPreset(row))legacy();effective.put(row)};legacy()
            repeat(effective.length()){i->val row=JSONObject(effective.getJSONObject(i).toString())
                if(HappRouteDomainPolicy.rule(row)!=null)row.put(HappRouteDomainPolicy.SCOPE,label)
                row.put("id","runtime-$label-$i");row.optJSONObject("nativeMatch")?.let(::rewrite);all.put(row)
            }
        }
        if(mode=="mcrf_first"){append(ServerRoutingMode.engineLocal(local,mode),"local");append(provider,"provider")}
        else {append(provider,"provider");if(mode!="server")append(ServerRoutingMode.engineLocal(local,mode),"local")}
        geo.put("selectors",selectors)
        if(providers.length()>0){geo.put("ruleProviders",providers)
            // Reindexing providers must never reuse another source's last-good cache slot.
            val hash=java.security.MessageDigest.getInstance("SHA-256").digest(providers.toString().toByteArray(Charsets.UTF_8))
                .take(16).joinToString(""){"%02x".format(it.toInt()and 255)}
            geo.put("cacheNamespace","profile-$hash")}
        next.put("rules",all).put("geoData",geo).put(MODE,mode)
        for(key in listOf("globalDns","advancedDns","remoteRouting","defaultTarget")){
            next.remove(key)
            (first?:RouteRules.defaults()).takeIf {it.has(key)}?.let {next.put(key,it.get(key))}
        }
        if(!next.has("globalDns"))next.put("globalDns",DnsConfig.defaults())
        if(!next.has("defaultTarget"))next.put("defaultTarget","proxy")
        for(key in listOf(RoutingConnectionBinding.KEY,RoutingConnectionBinding.RUNTIME,RoutingConnectionBinding.DEFAULT))next.remove(key)
        GeoDataConfig.validate(geo);RoutingStore.validate(next)
        return next
    }
}
