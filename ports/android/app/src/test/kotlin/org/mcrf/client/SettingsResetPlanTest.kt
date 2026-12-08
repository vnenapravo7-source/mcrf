package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SettingsResetPlanTest {
    private val initial=RouteRules.defaults()
    private fun rule(id:String)=JSONObject().put("id",id).put("name",id).put("text","$id.test").put("mode","addresses").put("target","direct").put("enabled",true)
    private fun source():Map<String,String> {
        val routes=RouteRules.defaults().put("globalDns",JSONObject().put("provider","Google").put("protocol","DoH"))
        routes.getJSONArray("rules").put(rule("expert"));ExperienceRouting.ensure(routes)
        ExperienceRouting.select(routes,ExperienceMode.SIMPLE);routes.getJSONArray("rules").put(rule("simple"));ExperienceRouting.select(routes,ExperienceMode.EXPERT)
        val catalogue=ConnectionCatalogue("");catalogue.add("socks://127.0.0.1:18080#reset-fixture")
        catalogue.edit(catalogue.entries().single().id,JSONObject().put("name","renamed").put(ServerRoutingMode.KEY,"server_first"))
        val prefs=JSONObject().put("theme","dark").put(HomeUiTheme.MODE_KEY,"amoled").put("port",18080)
            .put(ClientTunSettings.KEY,ClientTunSettings(mtu=1500,bypassPrivate=true,bypassDirectIps=true).json())
            .put(CoreTuningSettings.KEY,JSONObject().put("apiSecret","fixture-api-secret-123").put("clashSecret","fixture-clash-secret-123").put("apiEnabled",true).put("muxConcurrency",16))
            .put("androidDeploy",JSONObject().put("vk",JSONObject().put("token","fixture-token").put("user","fixture-user").put("expires",0)).put("sshTrust",JSONObject().put("fixture.invalid:22","SHA256:"+"A".repeat(43))))
            .put("localProxy",LocalProxyConfig.generate()).put("inviteDeviceId","12345678-1234-1234-1234-123456789abc")
            .put("inviteCode",JSONObject().put("token","fixture-invite"))
        return mapOf("profile.enc" to "", "connections.enc" to catalogue.serialize(),"routing.enc" to routes.toString(),"preferences.enc" to prefs.toString())
    }
    private fun reset(source:Map<String,String>,choice:SettingsResetPlan.Choice)=SettingsResetPlan.values(source,choice,initial)

    @Test fun appearanceOnlyChangesPresentationAndNeverRoutesNetworkOrAccounts() {
        val before=source();val result=reset(before,SettingsResetPlan.Choice.APPEARANCE);val prefs=JSONObject(result.getValue("preferences.enc"))
        assertFalse(prefs.has("theme"));assertFalse(prefs.has(HomeUiTheme.MODE_KEY));assertEquals(18080,prefs.getInt("port"))
        for(key in listOf("profile.enc","routing.enc","connections.enc"))assertEquals(before[key],result[key])
        assertEquals(JSONObject(before.getValue("preferences.enc")).getJSONObject("androidDeploy").toString(),prefs.getJSONObject("androidDeploy").toString())
    }
    @Test fun networkResetKeepsBothRuleBanksTunBypassListsAndAccountSecrets() {
        val before=source();val result=reset(before,SettingsResetPlan.Choice.NETWORK)
        val prefs=JSONObject(result.getValue("preferences.enc"));assertFalse(prefs.has("port"));assertEquals("dark",prefs.getString("theme"))
        val tun=ClientTunSettings.fromJson(prefs.getJSONObject(ClientTunSettings.KEY))
        assertEquals(1400,tun.mtu);assertTrue(tun.bypassPrivate);assertTrue(tun.bypassDirectIps)
        for(mode in ExperienceMode.entries)assertEquals(ExperienceRouting.project(JSONObject(before.getValue("routing.enc")),mode).getJSONArray("rules").toString(),ExperienceRouting.project(JSONObject(result.getValue("routing.enc")),mode).getJSONArray("rules").toString())
        assertEquals(DnsConfig.defaults().toString(),JSONObject(result.getValue("routing.enc")).getJSONObject("globalDns").toString())
        assertEquals("fixture-api-secret-123",prefs.getJSONObject(CoreTuningSettings.KEY).getString("apiSecret"));assertFalse(prefs.getJSONObject(CoreTuningSettings.KEY).has("apiEnabled"))
        assertEquals(before["connections.enc"],result["connections.enc"])
    }
    @Test fun routingResetKeepsDnsAndAppearanceButResetsBothBanksAndSourcePriority() {
        val before=source();val result=reset(before,SettingsResetPlan.Choice.ROUTING)
        val routes=JSONObject(result.getValue("routing.enc"))
        for(mode in ExperienceMode.entries)assertEquals(0,ExperienceRouting.project(routes,mode).getJSONArray("rules").length())
        assertEquals(JSONObject(before.getValue("routing.enc")).getJSONObject("globalDns").toString(),routes.getJSONObject("globalDns").toString())
        assertEquals(before["preferences.enc"],result["preferences.enc"])
        val catalogue=ConnectionCatalogue(result.getValue("connections.enc"));assertNull(catalogue.entries().single().routingRules);assertEquals("renamed",catalogue.entries().single().name)
    }
    @Test fun allSettingsAndEngineChoiceHaveSameSettingsPlanAndRetainData() {
        val before=source();val all=reset(before,SettingsResetPlan.Choice.ALL_SETTINGS)
        assertEquals(all,reset(before,SettingsResetPlan.Choice.ALL_WITH_ENGINES))
        val prefs=JSONObject(all.getValue("preferences.enc"));assertFalse(prefs.has("theme"));assertFalse(prefs.has("port"))
        val original=JSONObject(before.getValue("preferences.enc"))
        for(key in listOf("androidDeploy","localProxy","inviteCode"))assertEquals(original.get(key).toString(),prefs.get(key).toString())
        assertEquals("fixture-api-secret-123",prefs.getJSONObject(CoreTuningSettings.KEY).getString("apiSecret"))
        assertEquals(1,ConnectionCatalogue(all.getValue("connections.enc")).entries().size)
    }
    @Test fun accountDeletionIsSeparateFromAllSettingsAndDisablesUnauthenticatedControllers() {
        val before=source();val result=reset(before,SettingsResetPlan.Choice.CONNECTION_DATA)
        assertTrue(ConnectionCatalogue(result.getValue("connections.enc")).entries().isEmpty())
        val prefs=JSONObject(result.getValue("preferences.enc"));assertFalse(prefs.has("inviteCode"));assertFalse(prefs.has("localProxy"));assertFalse(prefs.has("inviteDeviceId"))
        assertFalse(prefs.getJSONObject("androidDeploy").has("vk"));assertTrue(prefs.getJSONObject("androidDeploy").has("sshTrust"))
        assertEquals("dark",prefs.getString("theme"));assertFalse(prefs.getJSONObject(CoreTuningSettings.KEY).getBoolean("apiEnabled"))
        for(mode in ExperienceMode.entries)assertEquals(ExperienceRouting.project(JSONObject(before.getValue("routing.enc")),mode).getJSONArray("rules").length(),ExperienceRouting.project(JSONObject(result.getValue("routing.enc")),mode).getJSONArray("rules").length())
    }
    @Test fun everyChoiceIsDetachedAndProducesStructurallyValidPreferencesAndRoutes() {
        ClientSettingsRegistry.register()
        val original=source();val before=original.toMap()
        for(choice in SettingsResetPlan.Choice.entries) {
            val result=reset(original,choice)
            AndroidBackup.validatePreferences(JSONObject(result.getValue("preferences.enc")))
            RoutingStore.validate(JSONObject(result.getValue("routing.enc")))
            ConnectionCatalogue(result.getValue("connections.enc")).serialize()
            assertEquals(before,original)
        }
    }
    @Test fun customDnsRulesSurviveNetworkResetWithTheirServers() {
        val before=source().toMutableMap();val routes=JSONObject(before.getValue("routing.enc"))
        val custom=JSONObject().put("servers",JSONArray().put(JSONObject().put("tag","owned").put("address","1.1.1.1")))
            .put("final","owned").put("rules",JSONArray().put(JSONObject().put("domain",JSONArray().put("kept.test")).put("server","owned")))
        routes.put("advancedDns",AdvancedDnsConfig.defaults().put("enabled",true).put("custom",custom.toString()));before["routing.enc"]=routes.toString()
        val result=reset(before,SettingsResetPlan.Choice.NETWORK)
        assertEquals(custom.toString(),JSONObject(result.getValue("routing.enc")).getJSONObject("advancedDns").getString("custom"))
    }
    @Test fun removalNamesIncludeTheWholeLegacyBundleButNeverTheHostApplication() {
        assertEquals(EngineModules.LEGACY,EngineStorage.removalPackageId(EngineStorage.LEGACY_REMOVAL_KIND))
        for(kind in EngineModules.allKinds) {
            assertEquals(EngineModules.packageName(kind),EngineStorage.removalPackageId(kind))
            assertFalse(EngineStorage.removalPackageId(kind).startsWith("org.mcrf.client"))
        }
    }
    @Test fun networkResetDoesNotActivateSavedButDisabledDnsRouting() {
        val before=source().toMutableMap();val routes=JSONObject(before.getValue("routing.enc"))
        val custom="""{"servers":[{"tag":"owned","address":"1.1.1.1"}],"final":"owned","rules":[{"domain":["kept.test"],"server":"owned"}]}"""
        routes.put("advancedDns",AdvancedDnsConfig.defaults().put("enabled",false).put("custom",custom));before["routing.enc"]=routes.toString()
        val advanced=JSONObject(reset(before,SettingsResetPlan.Choice.NETWORK).getValue("routing.enc")).getJSONObject("advancedDns")
        assertFalse(advanced.getBoolean("enabled"));assertEquals(custom,advanced.getString("custom"))
    }
    @Test fun anubisRestoreIsResetOnlyWithGeneralSettings() {
        val source=source().toMutableMap()
        source["preferences.enc"]=JSONObject(source.getValue("preferences.enc")).put(AppLaunchGroupsUi.RESTORE_VPN_AFTER_EXIT,true).toString()
        assertTrue(JSONObject(reset(source,SettingsResetPlan.Choice.NETWORK).getValue("preferences.enc")).getBoolean(AppLaunchGroupsUi.RESTORE_VPN_AFTER_EXIT))
        assertFalse(JSONObject(reset(source,SettingsResetPlan.Choice.ALL_SETTINGS).getValue("preferences.enc")).has(AppLaunchGroupsUi.RESTORE_VPN_AFTER_EXIT))
    }
    @Test fun dashboardLayoutResetsWithAppearanceAndSurvivesNetworkReset() {
        val original=source().toMutableMap()
        original["preferences.enc"]=JSONObject(original.getValue("preferences.enc"))
            .put(HomeUiTheme.MODE_KEY,HomeUiTheme.Mode.EXPRESSIVE_LIGHT.key).put(HomeUiTheme.LEGACY_LAYOUT_KEY,true).toString()
        ClientSettingsRegistry.register()
        AndroidBackup.validatePreferences(JSONObject(original.getValue("preferences.enc")))
        val network=JSONObject(reset(original,SettingsResetPlan.Choice.NETWORK).getValue("preferences.enc"))
        assertEquals(HomeUiTheme.Mode.EXPRESSIVE_LIGHT.key,network.getString(HomeUiTheme.MODE_KEY))
        assertTrue(network.getBoolean(HomeUiTheme.LEGACY_LAYOUT_KEY))
        val appearance=JSONObject(reset(original,SettingsResetPlan.Choice.APPEARANCE).getValue("preferences.enc"))
        assertFalse(appearance.has(HomeUiTheme.MODE_KEY))
        assertFalse(appearance.has(HomeUiTheme.LEGACY_LAYOUT_KEY))
    }
}
