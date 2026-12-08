package org.mcrf.client

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class KaringBackupTransferTest {
    private val app = "org.mcrf.fixture"
    private fun snapshot() = mapOf(
        "profile.enc" to "",
        "connections.enc" to ConnectionCatalogue("").serialize(),
        "preferences.enc" to JSONObject().put(HomeUiTheme.MODE_KEY, "expressive-light").toString(),
        "routing.enc" to RouteRules.defaults().apply {
            getJSONArray("rules").put(JSONObject().put("id", "existing").put("name", "Existing route")
                .put("target", "direct").put("text", "existing.example").put("mode", "addresses"))
        }.toString(),
    )

    private fun archive(vararg entries: Pair<String, String>): ByteArray = ByteArrayOutputStream().apply {
        ZipOutputStream(this).use { zip ->
            for ((name, value) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(value.toByteArray())
                zip.closeEntry()
            }
        }
    }.toByteArray()

    private val nodes = """{"items":[{"groupid":"profile-1","servers":[{"type":"socks","tag":"Named server","server":"fixture.invalid","server_port":1080,"version":"5"}]}]}"""
    private val settings = """{
      "ui":{"theme":"dark","exclude_from_recent":true},
      "tun":{"enable":true,"mtu":1450,"ipv4_address":"10.22.0.1/30"},
      "proxy":{"host":"127.0.0.1","mixed_port":13067},
      "dns":{"direct_addresses":["udp://1.1.1.1"],"proxy_addresses":["https://dns.example/dns-query"],"resolver_addresses":["local"]},
      "ip_strategy":"prefer_ipv6",
      "perapp":{"enable":true,"is_include":true,"list_android":["org.example.test"]},
      "auto_select":{"interval":600,"tolerance":30},
      "auto_connect_after_launch":true,"webdav":{"password":"opaquepassword"}
    }""".trimIndent()
    private val routing = """{"items":[{"groupid":"custom","groups":[
     {"groupid":"custom","name":"First","type":"","or":false,"domain_suffix":["first.example"],"domain_keyword":["allowed"]},
     {"groupid":"custom","name":"Unsafe partial","or":true,"domain_suffix":["narrow.example"],"rule_set_build_in":["acl:unsupported"]},
     {"groupid":"custom","name":"Second","type":"","ip_cidr":["10.0.0.0/8"]}
     ]}],"rule_set_items":[{"tag":"foreign","url":"https://fixture.invalid/rules.srs"}]}"""
    private val use = """{"select_default":"Named server","diversion_group":[
      {"diversion_groupid":"custom","diversion_name":"Second","server_groupid":"profile-1","server_name":"Named server"},
      {"diversion_groupid":"custom","diversion_name":"First","server_groupid":"direct","server_name":"direct_out","dns_servers":["udp://9.9.9.9"]},
      {"diversion_groupid":"custom","diversion_name":"Unsafe partial","server_groupid":"block","server_name":"block_out"},
      {"diversion_groupid":"final","diversion_name":"Final","server_groupid":"block","server_name":"block_out"}
    ]}"""

    @Test fun completeArchiveUsesOneDetachedPlanAndAccountsForNonPortableMembers() {
        val preview = KaringBackupLink.read(archive(
            "karing_subscribe.json" to nodes,
            "karing_setting.json" to settings,
            "karing_routing_group.json" to routing,
            "karing_subscribe_use.json" to use,
            "isp_config.json" to "{\"home\":\"https://fixture.invalid/opaque\"}",
            "something.png" to "opaque",
        ))
        assertEquals(1, preview.entries.size)
        assertTrue(preview.sections.hasProviderPanel)
        assertEquals(1, preview.sections.unsupportedFiles)
        assertFalse(preview.summary.contains("fixture.invalid"))
        val before = snapshot()
        val draft = KaringBackupTransfer.merge(before, preview, app)
        val prefs = JSONObject(draft.stores.getValue("preferences.enc"))
        assertEquals("expressive-dark", prefs.getString(HomeUiTheme.MODE_KEY))
        assertEquals(13067, ClientTunSettings.fromJson(prefs.getJSONObject(ClientTunSettings.KEY)).mixedPort)
        assertEquals(1450, ClientTunSettings.fromJson(prefs.getJSONObject(ClientTunSettings.KEY)).mtu)
        assertEquals("10.22.0.1/30", ClientTunSettings.fromJson(prefs.getJSONObject(ClientTunSettings.KEY)).address4)
        assertEquals(600, prefs.getInt("interval"))
        assertEquals(30, prefs.getInt("tolerance"))
        assertEquals(preview.entries.single().id, prefs.getString("selected"))
        assertFalse(prefs.has("webDavBackup"))
        assertFalse(prefs.toString().contains("opaquepassword"))
        val installedRoutes = JSONObject(draft.stores.getValue("routing.enc"))
        val rules = installedRoutes.getJSONArray("rules")
        assertEquals(listOf("First", "Second"), (0 until rules.length()).map { rules.getJSONObject(it).getString("name") })
        val first = rules.getJSONObject(0)
        assertEquals("and", RouteRules.matches(first).getJSONObject(0).getString("mode"))
        assertEquals("udp://9.9.9.9", first.getJSONObject("dns").getString("custom"))
        assertEquals(preview.entries.single().id, rules.getJSONObject(1).getString(RouteServerPlan.KEY))
        assertEquals("block", installedRoutes.getString("defaultTarget"))
        assertEquals("include", installedRoutes.getString("appMode"))
        assertEquals("org.example.test", installedRoutes.getJSONArray("vpnApps").getString(0))
        assertEquals("https://dns.example/dns-query", installedRoutes.getJSONObject("globalDns").getString("custom"))
        assertEquals("prefer_ipv6", installedRoutes.getJSONObject("advancedDns").getString("strategy"))
        assertTrue(draft.notes.any { it.contains("Правила или привязки без точного соответствия: 1") })
        assertTrue(draft.notes.any { it.contains("Внешние наборы правил Karing: 1") })
        assertEquals(1, draft.imported)
        assertTrue(ChangePreview.prepare(before, draft.stores).hasChanges)
        val repeated = KaringBackupTransfer.merge(draft.stores, preview, app)
        assertFalse(ChangePreview.prepare(draft.stores, repeated.stores).hasChanges)
        assertEquals(0, repeated.imported)
        RoutingGroups.select(installedRoutes, "vpn")
        assertEquals("existing", installedRoutes.getJSONArray("rules").getJSONObject(0).getString("id"))
    }

    @Test fun settingsOnlyArchiveCanRestoreDnsWithoutReplacingActiveRouteList() {
        val preview = KaringBackupLink.read(archive("karing_setting.json" to settings))
        assertTrue(preview.entries.isEmpty())
        val draft = KaringBackupTransfer.merge(snapshot(), preview, app)
        val routes = JSONObject(draft.stores.getValue("routing.enc"))
        assertEquals("existing", routes.getJSONArray("rules").getJSONObject(0).getString("id"))
        assertEquals("https://dns.example/dns-query", routes.getJSONObject("globalDns").getString("custom"))
        assertEquals("vpn", RoutingGroups.active(routes))
    }

    @Test fun appListSkipsBadRowsAndKeepsValidPackagesInOrder() {
        val input = """{"perapp":{"enable":true,"is_include":true,"list_android":
          ["org.example.first","",null,12,"bad package","org.mcrf.fixture","org.example.second","org.example.first"]}}"""
        val preview = KaringBackupLink.read(archive("karing_setting.json" to input))
        val draft = KaringBackupTransfer.merge(snapshot(), preview, app)
        val route = JSONObject(draft.stores.getValue("routing.enc"))
        assertEquals("include", route.getString("appMode"))
        assertEquals("[\"org.example.first\",\"org.example.second\"]", route.getJSONArray("vpnApps").toString())
        assertEquals(0, route.getJSONArray("excludedApps").length())
        assertTrue(draft.notes.any { it == "Пропущено строк списка приложений Karing: 5." })
    }

    @Test fun entirelyInvalidAppListsPreserveLocalScopeWhileOtherSettingsImport() {
        val before = snapshot().toMutableMap()
        before["routing.enc"] = JSONObject(before.getValue("routing.enc"))
            .put("appMode", "include").put("vpnApps", JSONArray().put("org.example.existing")).toString()
        for (include in listOf(true, false)) {
            val input = """{"ui":{"theme":"dark"},"perapp":{"enable":true,"is_include":$include,"list":["",null]}}"""
            val preview = KaringBackupLink.read(archive("karing_setting.json" to input))
            val draft = KaringBackupTransfer.merge(before, preview, app)
            val route = JSONObject(draft.stores.getValue("routing.enc"))
            assertEquals("include", route.getString("appMode"))
            assertEquals("org.example.existing", route.getJSONArray("vpnApps").getString(0))
            assertEquals("expressive-dark", JSONObject(draft.stores.getValue("preferences.enc")).getString(HomeUiTheme.MODE_KEY))
        }
    }

    @Test fun unsupportedOnlyArchiveHasNoCandidateWrites() {
        val preview = KaringBackupLink.read(archive("isp_config.json" to "{}", "wallpaper.jpg" to "opaque"))
        val before = snapshot()
        val draft = KaringBackupTransfer.merge(before, preview, app)
        assertFalse(ChangePreview.prepare(before, draft.stores).hasChanges)
        assertTrue(preview.summary.contains("isp_config.json"))
        assertTrue(preview.summary.contains("Дополнительные файлы ZIP"))
    }

    @Test fun legacyDnsFieldsAreUsedOnlyWhenCurrentFieldsProvideNoAddress() {
        val settings = """{"dns":{"resolver":"local","outbound":"local","direct":"udp://9.9.9.9",
            "proxy_addresses":["https://new.example/dns-query"],"dns_proxy":"https://old.example/dns-query",
            "enable_fake_ip":true}}"""
        val preview = KaringBackupLink.read(archive("karing_setting.json" to settings))
        val draft = KaringBackupTransfer.merge(snapshot(), preview, app)
        val routes = JSONObject(draft.stores.getValue("routing.enc"))
        assertEquals("https://new.example/dns-query", routes.getJSONObject("globalDns").getString("custom"))
        assertEquals("udp://9.9.9.9", routes.getJSONObject("advancedDns").getJSONObject("direct").getString("custom"))
        assertTrue(routes.getJSONObject("advancedDns").getBoolean("fakeIp"))
    }

    @Test fun karingDisabledServersAreCountedAndDoNotEnterTheCatalogue() {
        val preview = KaringBackupLink.read(archive("karing_subscribe.json" to nodes,
            "karing_subscribe_use.json" to """{"disable":["socks;fixture.invalid;1080"]}"""))
        assertEquals(1, preview.disabledNodes)
        assertEquals(0, preview.skippedNodes)
        assertTrue(preview.entries.isEmpty())
        assertTrue(preview.summary.contains("В Karing отключено"))
        assertEquals(0, KaringBackupTransfer.merge(snapshot(), preview, app).imported)
    }

    @Test fun bundledRulesPreserveAndroidPackageAndAndOrConditions() {
        val routing = """{"items":[{"groupid":"custom","groups":[
          {"name":"Conjunction","or":false,"package":["org.example.test"],"process_name_windows":["fixture.exe"],
           "rule_set_build_in":["geosite:apple","acl:BanAD"],"domain_suffix":["gold.example"]},
          {"name":"Alternatives","or":true,"package":["org.example.second"],"process_dir_windows":["unused"],
           "rule_set_build_in":["geoip:ru"],"port":[443]}
        ]}]}"""
        val use = """{"diversion_group":[
          {"diversion_groupid":"custom","diversion_name":"Conjunction","server_groupid":"direct"},
          {"diversion_groupid":"custom","diversion_name":"Alternatives","server_groupid":"block"}
        ]}"""
        val tags = listOf("geosite:apple", "acl:BanAD", "geoip:ru").map { requireNotNull(KaringRuleSets.tag(it)) }.toSet()
        val archive = KaringBackupLink.read(archive("karing_routing_group.json" to routing, "karing_subscribe_use.json" to use))
        val draft = KaringBackupTransfer.merge(snapshot(), archive, app, tags)
        val state = JSONObject(draft.stores.getValue("routing.enc"))
        val rules = state.getJSONArray("rules")
        val first = rules.getJSONObject(0).getJSONObject("nativeMatch")
        val second = rules.getJSONObject(1).getJSONObject("nativeMatch")
        assertEquals("and", first.getString("mode"))
        assertEquals("or", second.getString("mode"))
        assertTrue(first.toString().contains("package_name"))
        assertFalse(draft.stores.getValue("routing.enc").contains("fixture.exe"))
        assertEquals(tags, KaringRuleSets.needed(state))
        val config = JSONObject().put("route", JSONObject())
        assertThrows(IllegalArgumentException::class.java) { KaringRuleSets.attach(config, state, emptyMap()) }
        val runtime = JSONObject().put("route", JSONObject())
        KaringRuleSets.attach(runtime, state, tags.associateWith { "/fixture/$it.srs" })
        val files = runtime.getJSONObject("route").getJSONArray("rule_set")
        assertEquals(tags, (0 until files.length()).map { files.getJSONObject(it).getString("tag") }.toSet())
        assertTrue((0 until files.length()).all { files.getJSONObject(it).getString("type") == "local" })
        assertTrue(draft.notes.any { it.contains("только для Windows") })
    }

    @Test fun missingOrRemotelyConfiguredKaringDataNeverWeakensAnAndRule() {
        val routing = """{"items":[{"groupid":"custom","groups":[{"name":"Both","or":false,
            "domain":["fixture.example"],"rule_set_build_in":["geosite:apple"]}]}]}"""
        val use = """{"diversion_group":[{"diversion_groupid":"custom","diversion_name":"Both","server_groupid":"block"}]}"""
        val backup = KaringBackupLink.read(archive("karing_routing_group.json" to routing, "karing_subscribe_use.json" to use,
            "karing_setting.json" to """{"rule_sets":{"use_remote_geosite":true}}"""))
        val draft = KaringBackupTransfer.merge(snapshot(), backup, app, setOf(requireNotNull(KaringRuleSets.tag("geosite:apple"))))
        val state = JSONObject(draft.stores.getValue("routing.enc"))
        assertFalse(state.toString().contains("fixture.example"))
        assertTrue(draft.notes.any { it.contains("Правила или привязки без точного соответствия: 1") })
        assertNull(KaringRuleSets.tag("geosite:../../private"))
    }
}
