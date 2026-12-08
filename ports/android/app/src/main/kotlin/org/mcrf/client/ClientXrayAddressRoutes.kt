package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject

/** Ordered matches against packet addresses or protocol-reported destination names. */
internal object ClientXrayAddressRoutes {
    private const val MAX_RULES=256
    private const val LEGACY_MAX_CONDITIONS=4096
    private const val MAX_CONDITIONS=16384
    private const val MAX_ENCODED_CHARS=1024*1024
    private val targets=setOf("proxy","direct","block")
    private val fields=setOf("ip_cidr","domain","domain_suffix")
    private val dnsLabel=Regex("[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?")
    private const val UNSUPPORTED="Xray поддерживает списки IP, подсетей и доменов без дополнительных условий."

    fun compile(rules:JSONArray, readPreset:((String,Int)->ByteArray)?=null):JSONArray {
        val result=JSONArray()
        var remaining=MAX_CONDITIONS
        val presets=mutableMapOf<String,JSONObject>()
        repeat(rules.length()){index->
            val rule=rules.getJSONObject(index)
            if(!rule.optBoolean("enabled",true))return@repeat
            require(rule.optString("mode","any") in setOf("any","addresses")&&
                !rule.has("nativeMatch")&&!rule.has("dns")&&!rule.optBoolean("invert")) {UNSUPPORTED}
            val groups=RouteRules.parse(rule.getString("text"))
            require(groups.none {it.key !in fields&&it.value.isNotEmpty()}) {UNSUPPORTED}
            val cidrs=groups.getValue("ip_cidr").toMutableSet()
            val domains=(groups.getValue("domain").map {"full:$it"}+
                groups.getValue("domain_suffix").map {"domain:$it"}).toMutableSet()
            PresetRules.ids(rule).forEach {id->
                requireNotNull(readPreset) {"Для проверки готового списка Xray нужны его файлы."}
                val preset=presets.getOrPut(id) {
                    BsRuleSetBinary.decode(readPreset(id,remaining)).getJSONArray("rules").let(::mergePreset)
                }
                addSelectors(preset,"ip_cidr",cidrs)
                addSelectors(preset,"domain",domains,"full:")
                addSelectors(preset,"domain_suffix",domains,"domain:")
                require(cidrs.size+domains.size<=remaining) {"Слишком много условий маршрутов для Xray."}
            }
            remaining-=cidrs.size+domains.size
            require(remaining>=0&&result.length()<MAX_RULES) {"Слишком много условий маршрутов для Xray."}
            result.put(JSONObject().put("target",rule.optString("target","proxy")).apply {
                if(cidrs.isNotEmpty())put("cidrs",JSONArray(cidrs))
                if(domains.isNotEmpty())put("domains",JSONArray(domains))
            })
        }
        return validate(result)
    }

    private fun mergePreset(rules:JSONArray):JSONObject {
        val selectors=fields.associateWith {linkedSetOf<String>()}
        require(rules.length()>0) {UNSUPPORTED}
        repeat(rules.length()) {index->
            val row=rules.getJSONObject(index)
            require(row.length()>0&&row.keys().asSequence().all {it in fields}) {UNSUPPORTED}
            selectors.forEach { (field, values)->addSelectors(row,field,values) }
            require(selectors.values.sumOf {it.size}<=MAX_CONDITIONS) {"Слишком много условий маршрутов для Xray."}
        }
        return JSONObject().apply {selectors.forEach { (field, values)->put(field,JSONArray(values)) }}
    }

    private fun addSelectors(row:JSONObject, field:String, result:MutableSet<String>, prefix:String="") {
        if(!row.has(field))return
        val values=row.getJSONArray(field)
        repeat(values.length()) {result.add(prefix+values.getString(it))}
    }

    fun validate(rules:JSONArray):JSONArray {
        require(rules.length()<=MAX_RULES) {"Слишком много правил адресов для Xray."}
        var count=0
        return JSONArray().apply {
            repeat(rules.length()){index->
                val rule=rules.getJSONObject(index)
                require(rule.keys().asSequence().all {it in setOf("target","cidrs","domains")}&&rule.get("target") in targets) {UNSUPPORTED}
                val cidrs=if(rule.has("cidrs"))rule.getJSONArray("cidrs")else JSONArray()
                val domains=if(rule.has("domains"))rule.getJSONArray("domains")else JSONArray()
                val conditions=cidrs.length()+domains.length()
                require(conditions in 1..(MAX_CONDITIONS-count)) {"Список условий Xray пуст или слишком большой."}
                count+=conditions
                put(JSONObject().put("target",rule.getString("target")).apply {
                    if(cidrs.length()>0)put("cidrs",JSONArray((0 until cidrs.length()).map {
                        ClientTunCidr.parse(cidrs.getString(it)).toString()
                    }.distinct()))
                    if(domains.length()>0)put("domains",JSONArray((0 until domains.length()).map {
                        val selector=domains.getString(it)
                        val host=selector.substringAfter(':',"")
                        val kind=selector.substringBefore(':')
                        require(kind in setOf("full","domain")&&host.length<=253&&
                            (kind=="domain"||'.' in host)&&RouteRules.literal(host)==null&&
                            host.split('.').all(dnsLabel::matches)) {UNSUPPORTED}
                        selector.lowercase(java.util.Locale.ROOT)
                    }.distinct()))
                })
            }
        }.also {require(it.toString().length<=MAX_ENCODED_CHARS) {"Списки маршрутов Xray превышают допустимый размер."}}
    }

    fun needsNewContract(rules:JSONArray,fakeIp:Boolean):Boolean {
        var conditions=0
        repeat(rules.length()) {index->
            val rule=rules.getJSONObject(index)
            val domains=rule.optJSONArray("domains")?:JSONArray()
            conditions+=(rule.optJSONArray("cidrs")?.length()?:0)+domains.length()
            if(conditions>LEGACY_MAX_CONDITIONS||fakeIp&&(rule.has("cidrs")||rule.getString("target")=="direct"))return true
            repeat(domains.length()) {domain->if('.' !in domains.getString(domain))return true}
        }
        return false
    }
}
