package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SubscriptionRoutingPresentationTest {
    @Test fun fullClientConfigurationIsAnIndependentOrderedSourceWithoutCredentials() {
        val imported=ServerImport.read("""{"outbounds":[{"type":"vless","tag":"vpn","server":"fixture.invalid","server_port":443,"uuid":"00000000-0000-4000-8000-000000000001"},{"type":"direct","tag":"bypass"}],"route":{"final":"vpn","rules":[{"domain_suffix":["direct.test"],"outbound":"bypass"}]}}""").single()
        assertEquals("direct",SubscriptionRoutingPresentation.sources(emptyList(),listOf(imported)).single().rows.single().target)
        val config=JSONObject("""{"outbounds":[{"type":"vless","tag":"vpn","server":"private.test","uuid":"do-not-show"},{"type":"direct","tag":"bypass"}],"route":{"final":"vpn","rule_set":[{"type":"inline","tag":"inline-sites","rules":[{"domain_suffix":["local.test"]}]}],"rules":[{"type":"logical","mode":"and","rules":[{"domain_suffix":["a.test"]},{"rule_set":["inline-sites"]}],"outbound":"bypass"},{"geosite":["ru"],"action":"reject"},{"protocol":"dns","action":"hijack-dns"}]},"dns":{"servers":[{"type":"https","server":"https://user:secret@dns.test/private/path","password":"hide-me"}]}}""")
        val before=config.toString()
        val entry=ServerImport.Server("fixture-config","Standalone","csqtt","",0,null,null,config)
        val sub=subscription("meta",metadata(JSONObject().put("rules",JSONArray().put(rule("from-sub","sub.test")))))
        val sources=SubscriptionRoutingPresentation.sources(listOf(sub,sub),listOf(entry,entry))
        assertEquals(2,sources.size)
        val source=sources.last();assertEquals("connection:"+entry.id,source.id);assertEquals("Подключение",source.originLabel)
        assertEquals(listOf("direct","block","unspecified"),source.rows.map {it.target})
        assertTrue(source.rows[0].condition.contains("И (")&&source.rows[0].condition.contains("inline-sites"))
        assertTrue(source.rows[1].condition.contains("ru"));assertTrue(source.rows[2].condition.contains("hijack-dns"))
        assertTrue(source.lists.single().content.contains("local.test"))
        assertEquals("vpn",source.defaultTarget)
        val output=source.toString();listOf("do-not-show","secret","private/path","hide-me").forEach {assertFalse(output.contains(it))}
        assertEquals(before,config.toString())
        val carrierOnly=ServerImport.Server("carrier","Carrier","csqtt","",0,null,null,null,JSONObject().put("type","csqtt"))
        assertTrue(SubscriptionRoutingPresentation.sources(emptyList(),listOf(carrierOnly)).isEmpty())
    }

    @Test fun nativeReceiptRetainsScopeModesAndIsNeverAnApplicationClaim() {
        val policy=JSONObject("""{"mode":"whitelist","packages":["org.example.app"],"domains_mode":"blacklist","domains":["direct.test"],"ip_mode":"whitelist","ips":["192.0.2.0/24"],"template_domains":true}""")
        val snapshot=JSONObject().put("id","owner").put("title","Native").put("policy",policy).put("updatedAt",17).put("stale",true)
        val source=SubscriptionRoutingPresentation.sources(emptyList(),snapshots=listOf(snapshot,snapshot)).single()
        assertEquals("Сервер",source.originLabel);assertTrue(source.status.contains("Устаревшие"));assertFalse(source.status.contains("примен"))
        assertEquals(listOf("direct","direct","proxy"),source.rows.map {it.target})
        assertEquals(listOf("Кроме перечисленных:\norg.example.app","direct.test","192.0.2.0/24"),source.rows.map {it.condition})
        assertEquals("direct",source.defaultTarget)
        assertTrue(source.detailsSummary.contains("не передано"))
        assertTrue(SubscriptionRoutingPresentation.sources(emptyList(),snapshots=listOf(JSONObject(snapshot.toString()).put("policy",JSONObject()))).isEmpty())
    }

    @Test fun receiptValidatorRejectsCredentialsLimitsAndBadTypesAndFingerprintTracksEdits() {
        assertThrows(IllegalArgumentException::class.java){ReceivedServerRouting.validate(JSONObject().put("password","secret"))}
        assertThrows(IllegalArgumentException::class.java){ReceivedServerRouting.validate(JSONObject().put("domains",JSONArray().put(3)))}
        assertThrows(IllegalArgumentException::class.java){ReceivedServerRouting.validate(JSONObject().put("domains",JSONArray((0..4096).map {"a.test"})))}
        val input=JSONObject().put("domains",JSONArray().put("a.test"));val copy=ReceivedServerRouting.validate(input)
        input.getJSONArray("domains").put(0,"changed.test");assertEquals("a.test",copy.getJSONArray("domains").getString(0))
        val a=ServerImport.Server("same","A","csqtt","",0,null,null,JSONObject().put("route",JSONObject().put("final","one")))
        val b=ServerImport.Server("same","A","csqtt","",0,null,null,JSONObject().put("route",JSONObject().put("final","two")))
        assertEquals(a.id,b.id);assertNotEquals(ReceivedServerRouting.fingerprint(a),ReceivedServerRouting.fingerprint(b))
    }
    private fun subscription(id:String,metadata:JSONObject)=JSONObject().put("id",id).put("url","https://fixture.invalid/private-subscription-token")
        .put("servers",JSONArray()).put("updatedAt",123456L).put("metadata",metadata)
    private fun profile(settings:JSONObject,name:String="fixture")=JSONObject().put("name",name).put("settings",settings)
    private fun rule(id:String,text:String,target:String="direct")=JSONObject().put("id",id).put("name",id)
        .put("text",text).put("mode","addresses").put("target",target).put("enabled",true)
    private fun metadata(settings:JSONObject)=JSONObject().put("routing",profile(settings))

    @Test fun repeatedProviderReferencesKeepOneCompleteImmutableInlineList() {
        val payload=JSONArray((0 until 1000).map {"inline-$it.test"})
        val provider=JSONObject().put("tag","mcrf-import-0").put("behavior","domain").put("format","text").put("payload",payload)
        val rules=JSONArray((0 until 100).map {index->rule("reference-$index","").put("nativeMatch",JSONObject().put("rule_set",JSONArray().put("mcrf-import-0")))})
        val settings=JSONObject().put("rules",rules).put("geoData",GeoDataConfig.defaults().put("ruleProviders",JSONArray().put(provider)))
        val source=SubscriptionRoutingPresentation.sources(listOf(subscription("lists",metadata(settings)))).single()
        assertEquals(100,source.rows.size)
        assertTrue(source.rows.all {it.condition.contains("mcrf-import-0")&&it.condition.contains("1000 записей")&&!it.condition.contains("inline-999.test")})
        assertTrue(source.rows.sumOf {it.condition.length}<20000)
        val list=source.lists.single()
        assertEquals("mcrf-import-0",list.id)
        assertEquals((0 until 1000).joinToString("\n"){"inline-$it.test"},list.content)
        payload.put(0,"changed.test")
        assertTrue(list.content.startsWith("inline-0.test\n"))
        assertThrows(UnsupportedOperationException::class.java){(source.lists as MutableList).clear()}
    }

    @Test fun happOrderAndCustomGeoOriginsArePresentedWithoutApplyingOrMutating() {
        val document="""{"Name":"fixture","RouteOrder":"direct-block-proxy","Geositeurl":"https://custom.invalid/private-dataset/sites.dat","DirectSites":["geosite:ru","full:local.test"],"BlockSites":["geosite:category-ads-all"],"ProxySites":["keyword:video"]}"""
        val parsed=ImportedRoutingProfile.parse(document)
        val sub=subscription("happ",JSONObject().put("routing",profile(parsed.settings,parsed.name)))
        val before=sub.toString()
        val source=SubscriptionRoutingPresentation.sources(listOf(sub)).single()
        assertEquals(listOf("direct","direct","block","proxy"),source.rows.map {it.target})
        assertTrue(source.rows[0].condition.contains("geosite:ru"))
        assertFalse(source.rows[0].condition.contains("category-ru"))
        assertTrue(source.rows[0].condition.contains("custom.invalid"))
        assertTrue(source.rows[2].condition.contains("geosite:category-ads-all"))
        assertTrue(source.rows[3].condition.contains("video"))
        assertEquals("Получены",source.status)
        assertEquals("fixture.invalid",source.title)
        assertEquals(123456L,source.updatedAt)
        assertFalse(source.toString().contains("private-subscription-token"))
        assertFalse(source.toString().contains("private-dataset"))
        assertEquals(before,sub.toString())
    }

    @Test fun happGeoRowsUseCategoryNamesWithoutOverridingManualNames() {
        val parsed=ImportedRoutingProfile.parse("""{"Name":"fixture","DirectSites":["geosite:riot","geosite:steam"]}""")
        val sub=subscription("happ",metadata(parsed.settings))
        val geo=parsed.settings.getJSONObject("geoData")
        val storedRule=geo.getJSONArray("providerRules").getJSONObject(0)
        val before=storedRule.getJSONObject("nativeMatch").toString()
        val rows=SubscriptionRoutingPresentation.sources(listOf(sub)).single().rows
        assertEquals(listOf("Riot Games","Steam"),rows.map {it.title})
        assertEquals(listOf("geosite:riot","geosite:steam"),rows.map {it.condition})
        assertEquals(listOf("mcrf-geo-0","mcrf-geo-1"),rows.map {it.reference})
        assertTrue(rows.all {it.sharedConditions==2&&it.target=="direct"&&it.ruleId==storedRule.getString("id")})

        storedRule.put("name","Игры дома")
        assertEquals(listOf("Игры дома","Игры дома"),SubscriptionRoutingPresentation.sources(listOf(sub)).single().rows.map {it.title})
        assertEquals(before,storedRule.getJSONObject("nativeMatch").toString())
    }

    @Test fun geoConditionLineEditorResolvesAliasesWithoutChangingBindingsOrNativeShape() {
        val parsed=ImportedRoutingProfile.parse("""{"Name":"fixture","DirectSites":["geosite:riot","geosite:steam"],"DirectIp":["geoip:private"]}""")
        val geo=parsed.settings.getJSONObject("geoData")
        val original=geo.getJSONArray("providerRules").getJSONObject(0).getJSONObject("nativeMatch")
        val draft=requireNotNull(NativeRouteConditionDraft.prepare(original,geo,"mcrf-geo-1"))
        assertEquals(listOf("geosite:riot\ngeosite:steam"),draft.pages)
        assertSame(original,draft.match(draft.pages))
        assertEquals("""["mcrf-geo-1"]""",draft.match(listOf("geosite:steam")).getJSONArray("rule_set").toString())
        assertThrows(IllegalArgumentException::class.java){draft.match(listOf("geoip:private"))}
        assertThrows(IllegalArgumentException::class.java){draft.match(listOf(""))}

        val selectors=geo.getJSONArray("selectors")
        selectors.put(JSONObject(selectors.getJSONObject(0).toString()))
        val scalar=JSONObject("""{"type":"default","invert":true,"rule_set":"mcrf-geo-0"}""")
        val duplicate=requireNotNull(NativeRouteConditionDraft.prepare(scalar,geo))
        assertEquals(listOf("geosite:riot [mcrf-geo-0]"),duplicate.pages)
        assertThrows(IllegalArgumentException::class.java){duplicate.match(listOf("geosite:riot"))}
        val changed=duplicate.match(listOf("geosite:riot [mcrf-geo-3]"))
        assertEquals("mcrf-geo-3",changed.getString("rule_set"))
        assertEquals("default",changed.getString("type"))
        assertTrue(changed.getBoolean("invert"))
    }

    @Test fun lineEditorKeepsValueOrderAcrossPagesAndComplexRulesUseExactEditor() {
        val values=(0 until 40).map {"^${"x".repeat(300)}.$it$"}
        val original=JSONObject().put("domain_regex",JSONArray(values))
        val geo=GeoDataConfig.defaults()
        val draft=requireNotNull(NativeRouteConditionDraft.prepare(original,geo))
        assertTrue(draft.pages.size>1)
        assertSame(original,draft.match(draft.pages))
        val edits=draft.pages.toMutableList()
        edits[0]="^replacement$\n"+edits[0].substringAfter('\n')
        assertEquals(JSONArray(listOf("^replacement$")+values.drop(1)).toString(),draft.match(edits).getJSONArray("domain_regex").toString())
        val logical=JSONObject().put("type","logical").put("mode","and").put("rules",JSONArray().put(original))
        assertNull(NativeRouteConditionDraft.prepare(logical,geo))
    }

    @Test fun textLogicalConditionsDisabledRowsDnsAndFinalTargetAreRetained() {
        val text=(0 until 500).joinToString("\n"){"domain-$it.test"}
        val match=JSONObject().put("type","logical").put("mode","or").put("invert",true).put("rules",JSONArray()
            .put(JSONObject().put("domain_suffix",JSONArray().put("native.test")))
            .put(JSONObject().put("type","logical").put("mode","and").put("rules",JSONArray()
                .put(JSONObject().put("ip_cidr",JSONArray().put("192.0.2.0/24")))
                .put(JSONObject().put("port",443)))))
        val exact=rule("native","","block").put("nativeMatch",match).put("enabled",false)
        val settings=JSONObject().put("rules",JSONArray().put(rule("text",text)).put(exact)).put("defaultTarget","direct")
            .put("globalDns",JSONObject().put("provider","Свой").put("protocol","UDP").put("custom","1.1.1.1"))
        val sub=subscription("logical",metadata(settings));val source=SubscriptionRoutingPresentation.sources(listOf(sub)).single()
        assertEquals(2,source.rows.size)
        assertTrue(source.rows[0].condition.contains(text))
        assertTrue(source.rows[0].condition.length>4000)
        val condition=source.rows[1].condition
        for(part in listOf("НЕ", "ИЛИ", "И (", "native.test", "192.0.2.0/24", "443"))assertTrue(condition,condition.contains(part))
        assertFalse(source.rows[1].enabled)
        assertEquals("direct",source.defaultTarget)
        assertTrue(source.dnsSummary.contains("1.1.1.1"))
        assertEquals("Блок",SubscriptionRoutingPresentation.targetLabel(source.rows[1].target))
        settings.getJSONArray("rules").remove(0)
        assertEquals(2,source.rows.size)
        assertThrows(UnsupportedOperationException::class.java){(source.rows as MutableList).clear()}
    }

    @Test fun missingDisabledSavedAndEmptyProfilesHaveDistinctNonAppliedStates() {
        val settings=JSONObject().put("rules",JSONArray()).put("globalDns",DnsConfig.defaults()).put("defaultTarget","proxy")
        val sources=SubscriptionRoutingPresentation.sources(listOf(
            subscription("none",JSONObject()),
            subscription("missing",JSONObject().put("routingExpected",true)),
            subscription("off",JSONObject().put("routingDisabled",true)),
            subscription("saved",metadata(settings).put("routingUsingSaved",true).apply {getJSONObject("routing").put("updatedAt",17L)}),
            subscription("empty",metadata(settings))))
        assertEquals(listOf("missing","off","saved","empty"),sources.map {it.id})
        assertTrue(sources[0].status.contains("Не получены"))
        assertEquals("Отключены провайдером",sources[1].status)
        assertEquals("Сохранённая версия",sources[2].status)
        assertEquals(17L,sources[2].updatedAt)
        assertEquals(123456L,sources[3].updatedAt)
        assertEquals("Получены",sources[3].status)
        assertTrue(sources.all {it.rows.isEmpty()&&!it.status.contains("примен",true)})
        assertEquals("",sources[0].defaultTarget)
        assertThrows(UnsupportedOperationException::class.java){(sources as MutableList).clear()}
    }

    @Test fun legacyUnboundGeoIsKeptBeforeTheCountryFallback() {
        val settings=JSONObject().put("rules",JSONArray().put(rule("first","first.test")).put(RouteRules.russiaDirect("ru.test")))
            .put("globalDns",DnsConfig.defaults()).put("defaultTarget","proxy")
            .put("geoData",GeoDataConfig.defaults().put("selectors",JSONArray().put(JSONObject().put("kind","geoip").put("code","ru").put("target","block"))))
        val source=SubscriptionRoutingPresentation.sources(listOf(subscription("legacy",metadata(settings)))).single()
        assertEquals(listOf("direct","block","direct"),source.rows.map {it.target})
        assertEquals("geoip:ru",source.rows[1].condition)
    }

    @Test fun privateUrlsAreNotExposedAndOneDamagedProfileDoesNotHideOthers() {
        val good=subscription("good",metadata(JSONObject().put("rules",JSONArray().put(rule("safe","example.test")))))
            .put("title","https://login:password@title.invalid/private-title?secret=1")
        good.getJSONObject("metadata").getJSONObject("routing").put("name","https://name.invalid/private-name")
        val broken=subscription("broken",metadata(JSONObject().put("rules","not an array")))
        val before=good.toString() to broken.toString()
        val sources=SubscriptionRoutingPresentation.sources(listOf(broken,good))
        assertEquals(2,sources.size)
        assertTrue(sources[0].status.contains("Не удалось"))
        assertEquals("Получены",sources[1].status)
        assertEquals("title.invalid",sources[1].title)
        assertEquals("name.invalid",sources[1].profileName)
        val rendered=sources.toString()
        for(secret in listOf("password","private-title","secret=1","private-name","private-subscription-token"))assertFalse(rendered,rendered.contains(secret))
        assertEquals(before,good.toString() to broken.toString())
    }
}
