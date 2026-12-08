package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RoutingPresetWorkflowTest {
    private fun state()=RouteRules.defaults()
    private fun base()=JSONObject("""{"route":{"rules":[],"final":"proxy"},"outbounds":[{"type":"direct","tag":"direct"},{"type":"socks","tag":"proxy","server":"127.0.0.1","server_port":1080}],"inbounds":[]}""")
    private fun google()=GeoDataPresets.items.single {it.kind=="geosite"&&it.code=="google"}
    @Test fun geoCatalogueHasRussiaOnlyAndOverFiftyDomainOptions(){
        assertEquals(listOf("ru"),GeoDataPresets.items.filter {it.kind=="geoip"}.map {it.code})
        assertTrue(GeoDataPresets.items.count {it.kind=="geosite"}>=50)
        assertEquals(GeoDataPresets.items.size,GeoDataPresets.items.distinctBy {it.kind+":"+it.code}.size)
    }
    @Test fun searchCrossesTypeBoundaryButEmptyQueryRespectsDropdown(){
        assertTrue(RoutingPresetSearch.includes("GOOGLE",true,0,"Google geosite:google"))
        assertTrue(RoutingPresetSearch.includes("google",false,1,"Google сервис"))
        assertFalse(RoutingPresetSearch.includes("",true,0,"Google"))
        assertTrue(RoutingPresetSearch.includes("",true,1,"Google"))
        assertFalse(RoutingPresetSearch.includes("google microsoft",true,0,"Google"))
    }
    @Test fun geoChoiceCreatesVisibleRuleAndRepeatedChoiceUpdatesWithoutDuplicates(){
        val s=state();GeoDataPresets.addRules(s,listOf(google()),"direct");RoutingStore.validate(s)
        assertEquals(1,s.getJSONArray("rules").length());assertEquals("direct",s.getJSONArray("rules").getJSONObject(0).getString("target"))
        GeoDataPresets.addRules(s,listOf(google()),"block");RoutingStore.validate(s)
        assertEquals(1,s.getJSONArray("rules").length());assertEquals(1,GeoDataConfig.value(s).getJSONArray("selectors").length())
        assertEquals("block",s.getJSONArray("rules").getJSONObject(0).getString("target"))
    }
    @Test fun disabledAndDeletedGeoRulesDoNotHaveHiddenRoutingFallback(){
        val s=state();GeoDataPresets.addRules(s,listOf(google()),"proxy")
        s.getJSONArray("rules").getJSONObject(0).put("enabled",false)
        for(deleted in listOf(false,true)){
            if(deleted)s.put("rules",JSONArray())
            assertTrue(GeoDataConfig.neededSelectors(s).isEmpty())
            val c=base();GeoDataConfig.attach(c,s,mapOf("geo-0" to "/fixture/google.json"),"proxy","direct")
            assertEquals(0,c.getJSONObject("route").getJSONArray("rules").length())
        }
    }
    @Test fun visibleGeoRuleCompilesExactlyOnceAndBlockUsesReject(){
        val s=state();GeoDataPresets.addRules(s,listOf(google()),"block")
        val c=RouteRules.apply(base(),s,true,mapOf("geo-0" to "/fixture/google.json"))
        val matches=c.getJSONObject("route").getJSONArray("rules")
        val geoRules=(0 until matches.length()).map {matches.getJSONObject(it)}.filter {it.optJSONArray("rule_set")?.toString()?.contains("mcrf-geo-0")==true}
        assertEquals(1,geoRules.size);assertEquals("reject",geoRules.single().getString("action"))
    }
    @Test fun emptyGeoSelectionDoesNotTouchSettings(){val s=state();val before=s.toString();GeoDataPresets.addRules(s,emptyList(),"direct");assertEquals(before,s.toString())}
    @Test fun addingGeoKeepsImportedBindingsAndSource(){
        val original=GeoDataConfig.fromProvider(JSONObject("""{"ProxySites":["geosite:yandex"]}"""))
        val s=state().put("geoData",original);val bindings=original.getJSONArray("providerRules").toString()
        GeoDataPresets.addRules(s,listOf(google()),"direct");RoutingStore.validate(s)
        assertEquals(bindings,GeoDataConfig.value(s).getJSONArray("providerRules").toString())
        assertEquals("mcrf-geo-1",s.getJSONArray("rules").getJSONObject(0).getJSONObject("nativeMatch").getJSONArray("rule_set").getString(0))
    }
    @Test fun geoPresetCannotAddChinaIp(){assertThrows(IllegalArgumentException::class.java){GeoDataPresets.addRules(state(),listOf(GeoDataPresets.Item("geoip","cn","China","proxy")),"proxy")}}
    @Test fun serviceButtonsCreateAndRetargetVisibleRuleWithoutDuplicates(){
        val item=PresetAssets.Item("1234567890abcdef","Google","Домены",1,1,0,1,"0".repeat(64),"fixture")
        for(target in listOf("direct","proxy","block")){
            val s=state();RoutingDefaults.addSelected(s,listOf(item),setOf(item.id),target=target);RoutingStore.validate(s)
            assertEquals(target,s.getJSONArray("rules").getJSONObject(0).getString("target"))
            RoutingDefaults.addSelected(s,listOf(item),setOf(item.id),target="block")
            assertEquals(1,s.getJSONArray("rules").length())
        }
    }

    @Test fun inviteAndRuAppNoticeApplyTheSameThreeDirectRulesInOrder(){
        for (notice in listOf(false,true)) {
            val s=state()
            repeat(2) { RussianDirectRoutes.apply(s,"example.ru",notice) }
            RoutingStore.validate(s)
            val rules=s.getJSONArray("rules")
            assertEquals(3,rules.length())
            assertEquals("RU-app · напрямую",rules.getJSONObject(0).getString("name"))
            assertEquals(RouteRules.COUNTRY_NAME,rules.getJSONObject(1).getString("name"))
            assertEquals(PresetRules.IP_CHECKERS_NAME,rules.getJSONObject(2).getString("name"))
            assertEquals(listOf(PresetRules.IP_CHECKERS),PresetRules.ids(rules.getJSONObject(2)))
            for (index in 0 until rules.length()) assertEquals("direct",rules.getJSONObject(index).getString("target"))
            assertEquals(RoutingDefaultsRussianApps.byPackage.keys,RoutingDefaultsRussianAppsPolicy.systemPackages(s))
        }
    }

    @Test fun upgradeAddsCheckersAfterTheExistingPairOnlyOnce() {
        val s=state()
        RussianDirectRoutes.apply(s,"example.ru",true)
        val rows=s.getJSONArray("rules")
        rows.remove(2)
        val pair=listOf(rows.getJSONObject(0).toString(),rows.getJSONObject(1).toString())
        assertTrue(RussianDirectRoutes.migrateCheckers(s))
        val updated=s.getJSONArray("rules")
        assertEquals(pair,listOf(updated.getJSONObject(0).toString(),updated.getJSONObject(1).toString()))
        assertEquals(listOf(PresetRules.IP_CHECKERS),PresetRules.ids(updated.getJSONObject(2)))
        assertEquals("direct",updated.getJSONObject(2).getString("target"))
        RoutingStore.validate(s)
        assertFalse(RoutingGroups.runtime(s).has(RussianDirectRoutes.CHECKERS_MIGRATION))
        updated.remove(2)
        assertFalse(RussianDirectRoutes.migrateCheckers(s))
        assertEquals(2,s.getJSONArray("rules").length())
    }

    @Test fun upgradePreservesAnExistingCheckersRuleAndRequiresTwoEnabledDirectRules() {
        for(existing in listOf(true,false)) {
            val s=state()
            RussianDirectRoutes.apply(s,"example.ru",true)
            val rows=s.getJSONArray("rules")
            if(existing)rows.getJSONObject(2).put("target","block")
            else {
                rows.remove(2)
                rows.getJSONObject(0).put("enabled",false)
            }
            val before=rows.toString()
            RussianDirectRoutes.migrateCheckers(s)
            assertEquals(before,s.getJSONArray("rules").toString())
        }
    }

    @Test fun upgradeFindsThePairInAnInactiveExperienceAndRoutingGroup() {
        val s=state()
        RoutingGroups.select(s,"bs")
        RussianDirectRoutes.apply(s,"example.ru",true)
        s.getJSONArray("rules").remove(2)
        RoutingGroups.select(s,"vpn")
        ExperienceRouting.select(s,ExperienceMode.SIMPLE)
        assertTrue(RussianDirectRoutes.migrateCheckers(s))
        assertEquals(0,s.getJSONArray("rules").length())
        ExperienceRouting.select(s,ExperienceMode.EXPERT)
        RoutingGroups.select(s,"bs")
        val rows=s.getJSONArray("rules")
        assertEquals(3,rows.length())
        assertEquals(PresetRules.IP_CHECKERS,PresetRules.ids(rows.getJSONObject(2)).single())
        RoutingStore.validate(s)
    }

    @Test fun inviteDoesNotOverwriteAnEditedLegacyRuleOrWidenTheVpnScope(){
        val unrelated="org.example.local"
        val legacy=JSONObject().put("id",RoutingDefaultsRussianAppsPolicy.INVITE_RULE_ID)
            .put("name","RU-app · напрямую").put("text","app:$unrelated").put("mode","apps").put("target","direct")
        val variants=listOf(state().put("rules",JSONArray().put(legacy)),
            state().put("appMode","include").put("vpnApps",JSONArray().put(unrelated)))
        for (s in variants) {
            val before=s.toString()
            assertThrows(IllegalArgumentException::class.java) {
                RussianDirectRoutes.apply(s,"example.ru",false)
            }
            assertEquals(before,s.toString())
        }
    }

}
