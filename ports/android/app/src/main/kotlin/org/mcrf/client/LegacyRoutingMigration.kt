package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject

/** Versioned, exact legacy-template migration. Never infer intent from Direct alone. */
internal object LegacyRoutingMigration {
    const val KEY="legacyDefaultRouteMigration"
    const val VPN_FALLBACK_KEY="allGroupsVpnFallbackMigration"
    fun apply(state:JSONObject,countryText:String):Boolean {
        if(state.optInt(KEY,0)>=1)return false
        val expected=template(state,countryText)
        if(state.has(RoutingGroups.KEY)) {RoutingGroups.ensure(expected);RoutingGroups.synchronize(expected)}
        if(equal(state,expected))upgradeTemplate(state)
        state.put(KEY,1)
        return true
    }
    /** Only the untouched bundled template has a known equivalent with VPN fallback. */
    fun replaceCountryRules(root: JSONObject,countryText:String): Boolean {
        if(root.optBoolean(VPN_FALLBACK_KEY))return false
        val metadata=setOf(KEY,VPN_FALLBACK_KEY,RoutingGroups.KEY,ExperienceRouting.KEY)
        fun migrate(data: JSONObject,group:Boolean=false) {
            if(data.optString("defaultTarget")=="direct") {
                val values=JSONObject()
                data.keys().asSequence().filterNot(metadata::contains).forEach {values.put(it,data.get(it))}
                val fullTemplate=template(data,countryText)
                val expected=if(group)JSONObject().put("defaultTarget","direct").put("rules",fullTemplate.getJSONArray("rules"))
                    else fullTemplate
                if(equal(values,expected))upgradeTemplate(data)
            }
            data.optJSONObject(RoutingGroups.KEY)?.optJSONArray("groups")?.let { groups ->
                for (i in 0 until groups.length()) {
                    val entry=groups.getJSONObject(i)
                    if(entry.getString("id") in RoutingGroups.ids)migrate(entry.getJSONObject("data"),group=true)
                }
            }
        }
        migrate(root)
        root.optJSONObject(ExperienceRouting.KEY)?.let { banks ->
            for (mode in ExperienceMode.entries) banks.optJSONObject(mode.id)?.let(::migrate)
        }
        root.put(VPN_FALLBACK_KEY,true)
        return true
    }

    private fun template(state:JSONObject,countryText:String)=RouteRules.defaults().put("defaultTarget","direct").apply {
        getJSONArray("rules").put(RouteRules.outsideRussia(countryText))
        // A saved DNS provider is independent of the routing template.
        state.optJSONObject("globalDns")?.let {put("globalDns",it)}
        if(state.has("appMode"))put("appMode","all")
    }

    private fun upgradeTemplate(state:JSONObject) {
        state.put("defaultTarget","proxy")
        state.getJSONArray("rules").getJSONObject(0)
            .put("builtinPreset",RouteRules.COUNTRY_DIRECT).put("name",RouteRules.COUNTRY_NAME)
            .put("target","direct").put("invert",false)
    }

    private fun equal(a:Any?,b:Any?):Boolean=when {
        a is JSONObject&&b is JSONObject->a.keys().asSequence().toSet()==b.keys().asSequence().toSet()&&a.keys().asSequence().all {equal(a.get(it),b.get(it))}
        a is JSONArray&&b is JSONArray->a.length()==b.length()&&(0 until a.length()).all {equal(a.get(it),b.get(it))}
        else->a==b
    }
}
