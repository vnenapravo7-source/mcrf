package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject

/** Runtime contract for DNS carried by the same proxy outbound as user traffic. */
internal object StrictProxyDns {
    const val REQUIRES_ROUTER = "DNS через прокси требует движок с маршрутизацией DNS через выбранный выход."

    fun prepare(config:JSONObject,settings:JSONObject) {
        // A raw DNS document can contain direct detours or fallback rules.
        // Rebuild it for this connection using the effective profile settings.
        config.remove("dns")
        val mode=settings.optString(ServerRoutingComposition.MODE,"mcrf_first")
        val sourceRules=config.getJSONObject("route").optJSONArray("rules") ?: return
        if(mode=="mcrf")return
        require((0 until sourceRules.length()).none {index->
            val rule=sourceRules.getJSONObject(index)
            rule.optString("action")=="resolve"&&rule.has("server")
        }){"Серверный профиль содержит собственные правила разрешения DNS. Выберите маршрутизацию MCRF для DNS через прокси."}
    }

    /** Project the compiled traffic order. If a decision needs information a
     * DNS query does not carry, later Direct rules cannot safely resolve it. */
    fun applyRouting(config:JSONObject,state:JSONObject,proxy:String,nativeBs:Boolean) {
        val dns=config.getJSONObject("dns")
        val route=config.getJSONObject("route")
        val outputs=config.getJSONArray("outbounds")
        val direct=(0 until outputs.length()).map(outputs::getJSONObject).filter {it.optString("type")=="direct"}
            .mapTo(hashSetOf()) {it.getString("tag")}
        val routeRules=route.getJSONArray("rules")
        val decisions=(0 until routeRules.length()).map(routeRules::getJSONObject).filter {
            it.optString("action","route") in setOf("route","reject")&&!it.optString("outbound").startsWith("mcrf-loopback")
        }
        val servers=dns.getJSONArray("servers")
        val existingRules=dns.getJSONArray("rules")
        val listDetours=(0 until servers.length()).map(servers::getJSONObject)
            .filter {it.getString("tag").startsWith("dns-list-")}
            .associate {it.getString("tag") to it.optString("detour")}
        val listRules=(0 until existingRules.length()).map(existingRules::getJSONObject)
            .filter {it.optString("server").startsWith("dns-list-")}
        val rules=JSONArray()
        (0 until existingRules.length()).map(existingRules::getJSONObject)
            .filter {it.optString("server")=="mcrf-dns-hosts"}.forEach(rules::put)
        val advanced=AdvancedDnsConfig.value(state)
        val chosen=state.getJSONObject("globalDns")
        val remote=linkedMapOf<String,String>()
        fun resolver(outbound:String):String {
            if(outbound in direct)return "mcrf-dns-direct"
            return remote.getOrPut(outbound) {
                val tag=if(outbound==proxy)"mcrf-dns-remote" else "mcrf-dns-egress-${remote.size}"
                servers.put(server(config,chosen,chosen,tag,"mcrf-dns-local",outbound,nativeBs))
                tag
            }
        }
        fun append(match:JSONObject,outbound:String,explicit:String?=null) =
            AdvancedDnsConfig.append(rules,match,explicit?:resolver(outbound),
                advanced.optBoolean(if(outbound in direct)"directNoAAAA" else "remoteNoAAAA"))

        val finalOutbound=route.getString("final")
        val possibleProxy=(listOf(finalOutbound)+decisions.map {it.optString("outbound")})
            .firstOrNull {it.isNotEmpty()&&it !in direct}
        var ambiguous=false
        for(rule in decisions) {
            val match=match(rule)
            if(match==null){ambiguous=true;break}
            val catchAll=match.length()==0
            if(rule.optString("action")=="reject"){
                rules.put(match.put("action","predefined").put("rcode","NXDOMAIN"))
            }else {
                val outbound=rule.getString("outbound")
                val explicit=listRules.firstOrNull {candidate->
                    val candidateMatch=JSONObject(candidate.toString()).apply {remove("server");remove("action")}
                    val detour=listDetours[candidate.getString("server")]
                    detour==(if(outbound in direct)"" else outbound)&&RoutingDefaultsEdits.equivalent(candidateMatch,match)
                }?.getString("server")
                append(match,outbound,explicit)
            }
            if(catchAll)break
        }
        val fallback=if(ambiguous&&possibleProxy!=null) {
            // IP and connection-only conditions can be decided only after DNS.
            // Use the main VPN output when it is available for this policy.
            if(proxy in direct)possibleProxy else proxy
        }else finalOutbound
        append(JSONObject(),fallback)
        val finalResolver=resolver(fallback)
        dns.put("rules",rules).put("final",finalResolver)
        route.getJSONObject("default_domain_resolver").put("server",
            if(possibleProxy==null)"mcrf-dns-direct" else resolver(if(proxy in direct)possibleProxy else proxy))
    }

    /** Keep DNS-pre-match predicates with the same interpretation in both engines.
     * Mixed transport/context/IP rules are deliberately ambiguous. */
    private fun match(rule:JSONObject):JSONObject? {
        val result=JSONObject()
        val matchFields=setOf("domain","domain_suffix","domain_keyword","domain_regex","package_name","invert")
        for(key in rule.keys().asSequence()){
            when {
                key in setOf("action","outbound","method","no_drop") -> Unit
                key in matchFields -> result.put(key,rule.get(key))
                key=="type"&&rule.optString("type")=="logical" -> result.put(key,"logical")
                key=="mode"&&rule.optString("type")=="logical" -> result.put(key,rule.get(key))
                key=="rules"&&rule.optString("type")=="logical" -> {
                    val rows=rule.getJSONArray("rules")
                    val children=JSONArray()
                    repeat(rows.length()){children.put(match(rows.getJSONObject(it))?:return null)}
                    result.put(key,children)
                }
                else -> return null
            }
        }
        return result
    }

    fun server(config:JSONObject,preferred:JSONObject,global:JSONObject,tag:String,bootstrap:String,outbound:String,nativeBs:Boolean):JSONObject {
        val settings=when {
            preferred.optString("provider")!="Системный" -> preferred
            global.optString("provider")!="Системный" -> global
            else -> DnsConfig.defaults()
        }
        val outputs=linkedMapOf<String,JSONObject>()
        for(key in listOf("outbounds","endpoints"))config.optJSONArray(key)?.let {rows->
            repeat(rows.length()){index->rows.getJSONObject(index).let {outputs[it.getString("tag")]=it}}
        }
        val active=hashSetOf<String>()
        val checked=hashSetOf<String>()
        fun check(tag:String):Boolean {
            if(tag in checked)return true
            val node=outputs[tag]?:return false
            if(!active.add(tag))return false
            val allowed=when(node.optString("type")){
                "selector","urltest" -> node.optJSONArray("outbounds")?.let {members->
                    members.length()>0&&(0 until members.length()).all {check(members.getString(it))}
                }==true
                "", "direct","block","dns" -> false
                else -> true
            }
            active.remove(tag)
            if(allowed)checked.add(tag)
            return allowed
        }
        require(check(outbound)){"Выбранный выход DNS допускает прямое соединение или не поддерживает DNS через прокси."}
        return DnsConfig.build(settings,tag,bootstrap).apply {
            require(!nativeBs||optString("type") in setOf("udp","https","tls")){
                "Встроенный БС поддерживает DNS через прокси по UDP, DoH и DoT."
            }
            put("detour",outbound)
        }
    }
}
