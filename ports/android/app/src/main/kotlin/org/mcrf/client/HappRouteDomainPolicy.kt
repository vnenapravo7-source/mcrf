package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject
import java.util.IdentityHashMap

/** HAPP's routing-time DNS policy. These fields belong to the saved app rules only. */
internal object HappRouteDomainPolicy {
    const val STRATEGY="happDomainStrategy"
    const val SCOPE="happRoutingScope"
    enum class Strategy { AsIs, IPOnDemand, IPIfNonMatch }
    data class Policy(val strategy:Strategy,val scope:String)
    private val outcomes=setOf("action","outbound","reject_method","no_drop")

    fun imported(document:JSONObject):Strategy?=strategy(document,"DomainStrategy")
    fun saved(settings:JSONObject):Strategy?=strategy(settings,STRATEGY)
    fun rule(row:JSONObject):Policy? {
        val strategy=saved(row)?:return null
        val scope=row.optString(SCOPE,"provider")
        require(scope in setOf("local","provider")){"Неверная область правил Happ / Incy."}
        return Policy(strategy,scope)
    }
    private fun strategy(document:JSONObject,key:String):Strategy? {
        if(!document.has(key))return null
        val value=document.get(key)
        return Strategy.entries.firstOrNull {it.name==value}
            ?:throw IllegalArgumentException("Стратегия доменов Happ / Incy должна быть AsIs, IPOnDemand или IPIfNonMatch.")
    }

    // The core assigns ip_version from the inbound address before routing.
    // Its resolve action populates DestinationAddresses without changing it.
    private fun addressType(literal:Boolean)=JSONObject().put("type","logical").put("mode","or")
        .put("rules",JSONArray().put(JSONObject().put("ip_version",4)).put(JSONObject().put("ip_version",6)))
        .apply {if(!literal)put("invert",true)}

    internal fun isAddressTypeGuard(value: JSONObject?): Boolean {
        val guard = value ?: return false
        if (guard.opt("type") != "logical" || guard.opt("mode") != "or") return false
        if (guard.length() != 3 && !(guard.length() == 4 && guard.opt("invert") == true)) return false
        val children = guard.optJSONArray("rules") ?: return false
        return children.length() == 2 && (0..1).all { index ->
            children.optJSONObject(index)?.let { it.length() == 1 && it.opt("ip_version") == 4 + 2 * index } == true
        }
    }

    private fun addressRule(row:JSONObject,literal:Boolean):JSONObject {
        val match=JSONObject()
        val result=JSONObject().put("type","logical").put("mode","and").put("rules",JSONArray().put(addressType(literal)).put(match))
        row.keys().forEach {key->if(key in outcomes)result.put(key,row.get(key))else match.put(key,row.get(key))}
        return result
    }

    fun resolve(
        source:JSONArray,
        policies:IdentityHashMap<JSONObject,Policy>,
        deferredDns:JSONObject?,
        essential:(JSONObject)->Boolean,
        destinationIp:(JSONObject)->Boolean
    ):JSONArray {
        val result=JSONArray()
        var resolved=false
        fun autoResolve(onlyDomains:Boolean=false){
            if(resolved)return
            val action=deferredDns?:JSONObject().put("action","resolve")
            result.put(if(onlyDomains)addressType(false).apply {action.keys().forEach {put(it,action.get(it))}}else action)
            resolved=true
        }
        var index=0
        while(index<source.length()){
            val row=source.getJSONObject(index)
            val policy=policies[row]
            if(policy==null){
                if(row.optString("action")=="resolve"&&row.keys().asSequence().all {it in setOf("action","strategy")})resolved=true
                if(!resolved&&!essential(row)&&destinationIp(row))autoResolve()
                result.put(row)
                index++
                continue
            }
            when(policy.strategy){
                Strategy.AsIs -> {
                    result.put(if(destinationIp(row))addressRule(row,true)else row)
                    index++
                }
                Strategy.IPOnDemand -> {
                    if(destinationIp(row))autoResolve(onlyDomains=true)
                    result.put(row)
                    index++
                }
                Strategy.IPIfNonMatch -> {
                    val secondPass=ArrayList<JSONObject>()
                    // Only destination-IP matches can change after DNS. Complete this
                    // scope's first pass before reaching the fallback or a later source.
                    while(index<source.length()){
                        val candidate=source.getJSONObject(index)
                        if(policies[candidate]!=policy)break
                        if(destinationIp(candidate)){
                            result.put(addressRule(candidate,true))
                            secondPass.add(candidate)
                        }else result.put(candidate)
                        index++
                    }
                    if(secondPass.isNotEmpty()){
                        autoResolve(onlyDomains=true)
                        secondPass.forEach {result.put(addressRule(it,false))}
                    }
                }
            }
        }
        return result
    }
}
