package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class GuardRoutingAssessmentTest {
    @Test fun guardDistinguishesStoredCountryRuleFromActiveEngineSupport() {
        val rule=RouteRules.russiaDirect("geosite:ru")
        val state=RouteRules.defaults().put("rules",JSONArray().put(rule))
        assertFalse(GuardDiagnostics.countryDirectAssessment(state,"singbox").concern)
        assertTrue(GuardDiagnostics.countryDirectAssessment(state,ClientXrayPrimaryIdentity.KIND).concern)
        rule.put("target","proxy")
        assertTrue(GuardDiagnostics.countryDirectAssessment(state,"singbox").concern)
    }

    @Test fun guardUsesTheXrayRoutingAdmissionAndSeparatesProxyFromExit() {
        val state=RouteRules.defaults()
        fun rows()=GuardDiagnostics.routingAssessment(state,ClientXrayPrimaryIdentity.KIND).rows
        assertTrue(rows().none {it.title=="Маршрутизация Xray"||it.title=="Отдельный сервер выхода"})

        state.put(RouteServerPlan.DEFAULT_EXIT,"a".repeat(64))
        assertFalse(rows().single {it.title=="Отдельный сервер выхода"}.concern)
        state.put("defaultTarget","direct")
        assertTrue(rows().single {it.title=="Маршрутизация Xray"}.concern)
        state.put(RouteServerPlan.DEFAULT_EXIT,"invalid")
        assertTrue(rows().single {it.title=="Отдельный сервер выхода"}.concern)
    }

    @Test fun guardExternalVerdictsRequireTheRequestedTargetAndActualEvidence() {
        val result=JSONObject("""{"ip":"192.0.2.44","port":443,"verdict":"clean","ru":[]}""")
        assertTrue(GuardBlocklistLookup.parseProbe(result,"192.0.2.44").concern)
        val point=JSONObject("""{"icmp":{"alive":true},"tls":{"tcp_open":true,"handshake":true}}""")
        result.put("ru",JSONArray().put(point)).put("world",point)
        assertFalse(GuardBlocklistLookup.parseProbe(result,"192.0.2.44").concern)
        assertThrows(IllegalArgumentException::class.java){GuardBlocklistLookup.parseProbe(result,"192.0.2.45")}
        assertThrows(IllegalArgumentException::class.java){GuardBlocklistLookup.parseProbe(result,"192.0.2.44",8443)}
        result.put("port",8443).put("verdict","blocked_tls")
        val custom=GuardBlocklistLookup.parseProbe(result,"192.0.2.44",8443)
        assertTrue(custom.concern)
        assertTrue(custom.summary.contains("8443"))
    }

    @Test fun guardBlocklistNormalizesIpv6AndRequiresAnExplicitBooleanVerdict() {
        val result=JSONObject("""{"target":"2001:db8::/32","blocked":true,"blocked_subnets":["2001:db8::/32"]}""")
        assertTrue(GuardBlocklistLookup.parse(result,"2001:db8:0:0:0:0:0:0/32").listed)
        result.remove("blocked")
        assertThrows(java.io.IOException::class.java){GuardBlocklistLookup.parse(result,"2001:db8::/32")}
    }

    @Test fun anubisLaunchGroupsFlagOverlapsWithoutDisplayingPackages() {
        val app = "org.example.privateapp"
        val finding = GuardDiagnostics.anubisLaunchAssessment { mode ->
            when (mode) {
                AppLaunchGroupsUi.Mode.WITH_VPN -> JSONArray().put(app).put(app).toString()
                AppLaunchGroupsUi.Mode.WITHOUT_VPN -> JSONArray().put(app).toString()
                AppLaunchGroupsUi.Mode.ONLY_VPN -> "[]"
            }
        }

        assertTrue(finding.concern)
        assertTrue(finding.detail.contains("С VPN: 1"))
        assertTrue(finding.detail.contains("одновременно: 1"))
        assertFalse(finding.detail.contains(app))
    }

    @Test fun unavailableAnubisLaunchGroupsAreNotReportedAsEmpty() {
        val finding = GuardDiagnostics.anubisLaunchAssessment { "[42]" }

        assertTrue(finding.concern)
        assertTrue(finding.detail.contains("Не удалось прочитать"))
    }

    private fun blockRule(text: String, enabled: Boolean = true) = JSONObject()
        .put("text", text).put("mode", "addresses").put("target", "block").put("enabled", enabled)

    @Test fun endpointBlockAssessmentMatchesOnlyEnabledLiteralRulesAndKeepsSelectorsPrivate() {
        val state = RouteRules.defaults().put("rules", JSONArray()
            .put(blockRule("198.51.100.25", enabled = false))
            .put(blockRule("IP-CIDR,198.51.100.0/25,no-resolve"))
            .put(blockRule("2001:db8::/32"))
            .put(blockRule("198.51.100.0/24").put("invert", true)))

        val v4 = GuardDiagnostics.endpointBlockAssessment(state, RouteRules.literal("198.51.100.25"))
        val v6 = GuardDiagnostics.endpointBlockAssessment(state, RouteRules.literal("2001:db8::25"))
        val outside = GuardDiagnostics.endpointBlockAssessment(state, RouteRules.literal("198.51.100.200"))
        val host = GuardDiagnostics.endpointBlockAssessment(state, null)

        assertTrue(v4.concern)
        assertTrue(v4.detail.contains("№ 2."))
        assertFalse(v4.detail.contains("198.51.100"))
        assertTrue(v6.concern)
        assertTrue(v6.detail.contains("№ 3."))
        assertFalse(outside.concern)
        assertTrue(outside.detail.contains("Часть правил"))
        assertFalse(host.concern)
        assertTrue(host.detail.contains("DNS не выполнялся"))
    }

    private fun row(state: JSONObject, title: String): GuardDiagnostics.Row =
        GuardDiagnostics.routingAssessment(state).rows.single { it.title == title }

    private fun timeoutRule(selector: String, enabled: Boolean = true) = JSONObject()
        .put("id", "fixture-timeout").put("text", "app:org.example.privateapp\n$selector")
        .put("mode", "in-apps").put("target", "block").put("enabled", enabled)
        .put(AppDestinationTimeout.KEY, true)

    @Test fun appTimeoutFlagsLocalScopeAndDnsConflictsWithoutRevealingSelectors() {
        val state = RouteRules.defaults().put("excludedApps", JSONArray().put("org.example.privateapp"))
        state.getJSONArray("rules").put(timeoutRule("private.example.test"))

        val report = GuardDiagnostics.appTimeoutAssessment(state, core = "xray", vpn = false, dnsViaProxy = true)

        assertTrue(report.concern)
        assertTrue(report.detail.contains("выбран режим прокси"))
        assertTrue(report.detail.contains("движок не поддерживает"))
        assertTrue(report.detail.contains("по локальным правилам: 1 из 1"))
        assertTrue(report.detail.contains("DNS через прокси отключает FakeIP"))
        assertFalse(report.detail.contains("private.example.test"))
        assertFalse(report.detail.contains("org.example.privateapp"))
    }

    @Test fun literalAndDisabledTimeoutRulesDoNotRequireFakeIp() {
        val state = RouteRules.defaults()
        state.getJSONArray("rules").put(timeoutRule("198.51.100.10"))
            .put(timeoutRule("private.example.test", enabled = false).put("id", "disabled"))

        val report = GuardDiagnostics.appTimeoutAssessment(state, core = "singbox", vpn = true, dnsViaProxy = false)

        assertFalse(report.concern)
        assertTrue(report.detail.contains("Правил: 1"))
        assertFalse(report.detail.contains("FakeIP"))
    }

    @Test fun fakeIpFlagWithoutAnActiveAddressFamilyIsReported() {
        val state = RouteRules.defaults().put("defaultTarget", "proxy")
            .put("advancedDns", AdvancedDnsConfig.defaults().put("enabled", true).put("fakeIp", true)
                .put("final", "remote").put("strategy", "ipv6_only").put("fakeNoAAAA", true))
        state.getJSONArray("rules").put(timeoutRule("fixture.example.test"))
        assertTrue(GuardDiagnostics.appTimeoutAssessment(state, "singbox", true, false).concern)

        state.getJSONObject("advancedDns").put("fakeNoAAAA", false).put("remoteNoAAAA", false)
        assertFalse(GuardDiagnostics.appTimeoutAssessment(state, "singbox", true, false).concern)
    }

    private fun checker(id: String, target: String) = JSONObject()
        .put("id", id).put("name", "Чекеры IP").put("text", "")
        .put("mode", "addresses").put("target", target).put("enabled", true)
        .put("presetIds", JSONArray().put(PresetRules.IP_CHECKERS))

    @Test fun identicalCheckerSelectorsWithDifferentExitsAreReportedAsOrderedConflict() {
        val state = RouteRules.defaults()
        state.getJSONArray("rules").put(checker("checker-a", "direct")).put(checker("checker-b", "block"))

        val finding = row(state, "Чекеры IP")

        assertTrue(finding.concern)
        assertTrue(finding.detail.contains("разными выходами"))
        assertTrue(finding.detail.contains("первое совпадение"))
    }

    @Test fun compoundCheckerRulesAreVisibleWithoutClaimingAnExactMatch() {
        val state = RouteRules.defaults()
        state.getJSONArray("rules").put(checker("compound", "block").put("text", "example.test"))

        val finding = row(state, "Чекеры IP")

        assertTrue(finding.concern)
        assertTrue(finding.detail.contains("составных правил с пресетом: 1"))
        assertFalse(finding.detail.contains("example.test"))
    }

    @Test fun dnsAssessmentValidatesSavedPoliciesWithoutPrintingCustomResolver() {
        val privateValue = "udp://198.51.100.18:5353"
        val state = RouteRules.defaults()
            .put("globalDns", DnsConfig.defaults().put("provider", "Свой").put("protocol", "UDP").put("custom", privateValue))
            .put("advancedDns", AdvancedDnsConfig.defaults().put("enabled", true).put("final", "direct"))
        state.getJSONArray("rules").put(JSONObject()
            .put("id", "dns-rule").put("name", "DNS override").put("text", "example.test")
            .put("mode", "addresses").put("target", "proxy").put("enabled", true)
            .put("dns", DnsConfig.defaults()))

        val section = GuardDiagnostics.routingAssessment(state)
        val dns = section.rows.single { it.title == "DNS" }
        val rendered = section.rows.joinToString(" ") { it.detail }

        assertFalse(dns.concern)
        assertTrue(dns.detail.contains("Свой резолвер"))
        assertTrue(dns.detail.contains("напрямую"))
        assertTrue(dns.detail.contains("1"))
        assertFalse(rendered.contains("198.51.100.18"))
        assertFalse(rendered.contains("5353"))
    }

    @Test fun missingOrProxiedCheckerRuleNeedsAttention() {
        val state = RouteRules.defaults().put("rules", JSONArray())
        assertTrue(row(state, "Чекеры IP").concern)
        state.getJSONArray("rules").put(checker("checker", "proxy"))
        assertTrue(row(state, "Чекеры IP").concern)
        state.getJSONArray("rules").getJSONObject(0).put("target", "direct")
        assertFalse(row(state, "Чекеры IP").concern)
        state.getJSONArray("rules").getJSONObject(0).put("enabled", false)
        assertTrue(row(state, "Чекеры IP").concern)
    }

    @Test fun combinedBlocklistAssessmentDoesNotTreatPartialResultsAsClean() {
        val cleanLists = kotlin.Result.success(GuardBlocklistLookup.Result(false, 0))
        val cleanProbe = kotlin.Result.success(GuardBlocklistLookup.ProbeResult("Признаков блокировки нет.", false, emptyList()))
        val clean = GuardBlocklistLookup.assessment(cleanLists, cleanProbe)
        assertFalse(clean.concern)
        assertTrue(clean.positive)
        val partial = GuardBlocklistLookup.assessment(cleanLists, kotlin.Result.failure(java.net.SocketTimeoutException()))
        assertTrue(partial.concern)
        assertFalse(partial.positive)
        assertTrue(partial.detail.contains("частично"))
        assertTrue(GuardBlocklistLookup.assessment(kotlin.Result.success(GuardBlocklistLookup.Result(true, 0)), cleanProbe).concern)
    }

    @Test fun ruAppOverlapWithForcedVpnAndConflictingRuleIsFlagged() {
        val pkg = "ru.oneme.app"
        val state = RouteRules.defaults().put("vpnApps", JSONArray().put(pkg))
        state.getJSONArray("rules")
            .put(JSONObject().put("id", RoutingDefaultsRussianAppsPolicy.RULE_ID)
                .put("managedBy", "ru-app-picker").put("name", "RU-app · напрямую")
                .put("text", "app:$pkg").put("mode", "apps").put("target", "direct").put("enabled", true))
            .put(JSONObject().put("id", "manual-block").put("name", "Manual app block")
                .put("text", "app:$pkg").put("mode", "apps").put("target", "block").put("enabled", true))

        val finding = row(state, "RU-app")

        assertTrue(finding.concern)
        assertTrue(finding.detail.contains("пересечений"))
    }
}
