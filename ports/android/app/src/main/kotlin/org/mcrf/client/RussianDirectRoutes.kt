package org.mcrf.client

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.zip.GZIPInputStream

/** Shared rule order for the invite and the RU-app notification. */
internal object RussianDirectRoutes {
    private const val CHECKERS_RULE_ID="ip-checkers-direct"
    internal const val CHECKERS_MIGRATION="ipCheckersDirectMigration"

    /** Run once on existing routing settings, preserving order and manual choices. */
    fun migrateCheckers(state:JSONObject):Boolean {
        if(state.optBoolean(CHECKERS_MIGRATION))return false
        migrateBuiltInGroups(state)
        state.optJSONObject(ExperienceRouting.KEY)?.let {banks->
            for(mode in ExperienceMode.entries)banks.optJSONObject(mode.id)?.let(::migrateBuiltInGroups)
        }
        state.put(CHECKERS_MIGRATION,true)
        return true
    }

    private fun migrateBuiltInGroups(state:JSONObject) {
        val active=RoutingGroups.active(state)
        if(active in RoutingGroups.ids)insertCheckersAfterDirectRules(state)
        state.optJSONObject(RoutingGroups.KEY)?.optJSONArray("groups")?.let {groups->
            for(index in 0 until groups.length()) {
                val group=groups.getJSONObject(index)
                if(group.optString("id") in RoutingGroups.ids&&group.optString("id")!=active)
                    group.optJSONObject("data")?.let(::insertCheckersAfterDirectRules)
            }
        }
    }

    private fun insertCheckersAfterDirectRules(state:JSONObject) {
        val rules=state.optJSONArray("rules")?:return
        val rows=(0 until rules.length()).map(rules::getJSONObject)
        val apps=rows.indexOfLast {it.optBoolean("enabled",true)&&RoutingDefaultsRussianAppsPolicy.systemRule(it)}
        val country=rows.indexOfLast {it.optBoolean("enabled",true)&&it.optString("target")=="direct"&&
            it.optString("builtinPreset")==RouteRules.COUNTRY_DIRECT&&it.optString("mode")=="addresses"&&!it.optBoolean("invert")}
        val exists=rows.any {row->
            row.optString("id")==CHECKERS_RULE_ID||PresetRules.IP_CHECKERS in PresetRules.ids(row)||
                row.optString("text").contains("category-ip-geo-detect",ignoreCase=true)&&row.optString("text").lineSequence().any {
                    it.substringBefore('#').trim().equals("geosite:category-ip-geo-detect",ignoreCase=true)
                }
        }
        if(apps>=0&&country>=0&&!exists) {
            val updated=JSONArray()
            for((index,row) in rows.withIndex()) {
                updated.put(row)
                if(index==maxOf(apps,country))updated.put(checkersRule())
            }
            state.put("rules",updated)
        }
    }

    private fun checkersRule()=direct(JSONObject().put("id",CHECKERS_RULE_ID).put("text","")
        .put("mode","addresses").put("presetIds",JSONArray().put(PresetRules.IP_CHECKERS)),PresetRules.IP_CHECKERS_NAME)

    fun countryList(context:Context):String = GZIPInputStream(context.assets.open("russia-routes.bin"))
        .use {String(ImportIO.read(it),Charsets.UTF_8)}

    fun apply(state:JSONObject,country:String,fromNotice:Boolean) {
        val current=state.getJSONArray("rules")
        val old=(0 until current.length()).map(current::getJSONObject)
        val legacy=old.firstOrNull {it.optString("id")==RoutingDefaultsRussianAppsPolicy.INVITE_RULE_ID}
        require(legacy==null||RoutingDefaultsRussianAppsPolicy.systemRule(legacy)) {
            "Идентификатор правила инвайта уже занят. Существующее правило сохранено."
        }
        val legacyApps=legacy?.let {RouteRules.parse(it.getString("text")).getValue("package_name")}.orEmpty()
        require(legacyApps.all(RoutingDefaultsRussianApps.byPackage::containsKey)) {
            "Старое правило инвайта содержит приложения вне RU-app. Существующее правило сохранено."
        }
        val selected=RoutingDefaultsRussianApps.byPackage.keys
        val updated=RoutingDefaultsRussianAppsPolicy.apply(state,selected,selected,fromNotice)
        val remaining=updated.getJSONArray("vpnApps")
        require(state.optString("appMode","all")!="include" || remaining.length()>0) {
            "В текущем списке VPN нет приложений за пределами RU-app. Проверьте список вручную."
        }
        val prepared=updated.getJSONArray("rules")
        val before=(0 until prepared.length()).map(prepared::getJSONObject)
        val apps=before.single {it.optString("id")==RoutingDefaultsRussianAppsPolicy.RULE_ID}
        val matchingCheckers=before.firstOrNull {
            it.optString("mode")=="addresses"&&it.optString("text").isBlank()&&!it.has("nativeMatch") &&
                PresetRules.ids(it)==listOf(PresetRules.IP_CHECKERS)
        }
        require(before.none {it.optString("id")==CHECKERS_RULE_ID && it!==matchingCheckers}) {
            "Идентификатор пресета «Чекеры IP» уже занят."
        }
        val checkers=matchingCheckers?.let {direct(it,PresetRules.IP_CHECKERS_NAME)}?:checkersRule()
        val matchingCountry=before.firstOrNull(RouteRules::countryPreset)
        require(before.none {it.optString("id")==RouteRules.COUNTRY_DIRECT && it!==matchingCountry}) {
            "Идентификатор пресета «РФ напрямую» уже занят."
        }
        val russia=direct(matchingCountry?:RouteRules.russiaDirect(country),RouteRules.COUNTRY_NAME)
            .put("builtinPreset",RouteRules.COUNTRY_DIRECT)

        val rules=JSONArray().put(apps)
        before.filterNot {it===apps||it===matchingCheckers||
            it.optString("id")==RoutingDefaultsRussianAppsPolicy.INVITE_RULE_ID}.forEach {
            rules.put(it)
            if(it===matchingCountry)rules.put(checkers)
        }
        if(matchingCountry==null)rules.put(russia).put(checkers)
        state.put("rules",rules).put("vpnApps",remaining)
        if(fromNotice)state.put("defaultTarget","proxy")
    }

    private fun direct(rule:JSONObject,name:String):JSONObject = rule.apply {
        put("name",name).put("enabled",true).put("target","direct").put("invert",false)
        remove(RouteServerPlan.KEY)
        remove(RouteServerPlan.POOL)
        remove(RouteServerPlan.AUTO)
        remove(RouteServerPlan.VIA_CURRENT)
    }
}
