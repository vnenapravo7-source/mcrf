package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject

/** Local classification only; transport options and connection identity stay unchanged. */
internal data class BsMethods(val protocols:Boolean=true,val manual:Boolean=false,val ids:Set<String> = emptySet(),
    val names:Boolean=false,val terms:List<String> = emptyList()) {
    fun json()=JSONObject().put("protocols",protocols).put("manual",manual).put("ids",JSONArray(ids.sorted()))
        .put("names",names).put("terms",JSONArray(terms))
    fun apply(entry:ServerImport.Server,overrides:Map<String,Boolean>):ServerImport.Server {
        val family=listOf(entry.protocol,entry.carrier?.optString("type"),entry.outbound?.optString("type"),
            entry.endpoint?.optString("type"),entry.configuration?.optString("type"))
            .any {it in setOf("wdtt","qwdtt","csqtt","csqtt25","openflux")}
        val target=overrides[entry.id] ?: ((if(family)protocols else entry.whitelists) ||
            manual&&entry.id in ids || names&&terms.any {entry.name.contains(it,ignoreCase=true)})
        return if(target==entry.whitelists)entry else ServerImport.Server(entry.original,entry.name,entry.protocol,entry.host,entry.port,
            entry.outbound,entry.endpoint,entry.configuration,entry.carrier,entry.profileDns,target,entry.routingRules)
    }
    companion object {
        const val KEY="bsMethods"
        fun parseTerms(text:String):List<String> = text.split('\n',',').map {it.trim()}.filter {it.isNotEmpty()}.distinct().also {
            require(it.size<=50&&it.all {term->term.length<=128&&term.none(Char::isISOControl)}) {"Не больше 50 значений по 128 символов."}
        }
        fun read(document:JSONObject):BsMethods {
            val legacy=ServerSectionChoice.assignments(document).filterValues {it}.keys
            if(!document.has(KEY))return BsMethods(manual=legacy.isNotEmpty(),ids=legacy)
            val value=document.getJSONObject(KEY)
            for(key in listOf("protocols","manual","names"))require(value.get(key) is Boolean) {"Некорректный метод определения БС."}
            val ids=value.getJSONArray("ids");require(ids.length()<=1000)
            val selected=(0 until ids.length()).map {ids.getString(it)}.toSet()
            require(selected.all {it.matches(Regex("[a-f0-9]{64}"))})
            val terms=value.getJSONArray("terms");require(terms.length()<=50)
            val values=(0 until terms.length()).map {terms.getString(it)}
            require(values.all {it.isNotBlank()&&it.length<=128&&it.none(Char::isISOControl)})
            return BsMethods(value.getBoolean("protocols"),value.getBoolean("manual"),selected+legacy,value.getBoolean("names"),values)
        }
    }
}
