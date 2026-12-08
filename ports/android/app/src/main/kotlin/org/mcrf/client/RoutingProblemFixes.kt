package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject

/** Explicit, repeatable repair of the selected group's country rule. Global DNS stays untouched. */
internal object RoutingProblemFixes {
    fun russiaYandexDns(original:JSONObject,countryText:String):JSONObject {
        require(countryText.isNotBlank()){"Встроенный список РФ пуст."}
        val state=JSONObject(original.toString())
        val rules=state.getJSONArray("rules")
        val entries=(0 until rules.length()).map(rules::getJSONObject)
        val existing=entries.firstOrNull {it.optString("builtinPreset")==RouteRules.COUNTRY_DIRECT}
        val rule=if(existing!=null)existing else {
            require(entries.none {it.optString("id")==RouteRules.COUNTRY_DIRECT}) {
                "Идентификатор правила РФ занят другим маршрутом. Он сохранён без изменений."
            }
            RouteRules.russiaDirect(countryText).also {rules.put(it)}
        }
        rule.put("enabled",true).put("target","direct").put("invert",false)
            .put("dns",DnsConfig.defaults().put("provider","Яндекс").put("protocol","DoH"))
        RouteRules.matches(rule)
        return state
    }
}
