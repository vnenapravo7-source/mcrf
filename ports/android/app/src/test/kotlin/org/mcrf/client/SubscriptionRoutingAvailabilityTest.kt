package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SubscriptionRoutingAvailabilityTest {
    private val fixtureUrl="https://fixture.invalid/sub"
    private fun fetchFixture(profile:JSONObject,nodeLabel:String="Node",viaResource:Boolean=false):SubscriptionClient.Downloaded {
        val document=profile.toString()
        val resource="https://routes.fixture.invalid/profile.json"
        val header="happ://routing/onadd/"+if(viaResource)resource else java.util.Base64.getEncoder().encodeToString(document.toByteArray())
        val body=(1..5).joinToString("\n"){index->
            "vless://11111111-1111-4111-8111-111111111111@node-$index.fixture.invalid:443?security=tls#$nodeLabel-$index"
        }
        return SubscriptionClient.fetch(fixtureUrl,SubscriptionClient.Opener {uri->
            val isSubscription=uri.toString()==fixtureUrl
            if(!isSubscription)assertEquals(resource,uri.toString())
            object:java.net.HttpURLConnection(uri.toURL()) {
                override fun connect()=Unit
                override fun disconnect()=Unit
                override fun usingProxy()=false
                override fun getResponseCode()=200
                override fun getContentLengthLong()=-1L
                override fun getHeaderField(name:String?)=if(isSubscription&&name=="routing")header else null
                override fun getInputStream()=(if(isSubscription)body else document).byteInputStream()
            }
        })
    }
    private fun largeProfile():JSONObject {
        fun geo(kind:String,first:Int,count:Int)=List(count){"$kind:test-${first+it}"}
        return JSONObject().put("Name","Large fixture").put("RouteOrder","direct-block-proxy").put("DomainStrategy","AsIs")
            .put("DirectSites",JSONArray(List(49){"direct-$it.fixture.invalid"}+geo("geosite",0,4)))
            .put("DirectIp",JSONArray(List(2){"192.0.2.${it+1}/32"}+geo("geoip",4,1)))
            .put("BlockSites",JSONArray(geo("geosite",5,4)))
            .put("ProxySites",JSONArray(List(689){"proxy-$it.fixture.invalid"}+geo("geosite",9,162)))
            .put("ProxyIp",JSONArray(List(995){"10.0.${it/256}.${it%256}/32"}+geo("geoip",171,9)))
    }

    @Test fun largeHappSubscriptionKeepsAllProviderRoutingOnImportAndLaunch() {
        val downloaded=fetchFixture(largeProfile())
        assertEquals(5,downloaded.servers.size)
        assertNull(SubscriptionRouting.unavailable(downloaded.metadata))
        val geo=downloaded.metadata.getJSONObject("routing").getJSONObject("settings").getJSONObject("geoData")
        assertEquals(180,geo.getJSONArray("selectors").length())
        val rules=geo.getJSONArray("providerRules")
        val ordered=(0 until rules.length()).flatMap {index->
            val rule=rules.getJSONObject(index)
            val match=rule.getJSONObject("nativeMatch")
            val field=match.keys().next()
            val values=match.getJSONArray(field)
            (0 until values.length()).map {"${rule.getString("target")}:$field:${values.getString(it)}"}
        }
        val expected=List(49){"direct:domain_suffix:direct-$it.fixture.invalid"}+
            List(4){"direct:rule_set:mcrf-geo-$it"}+List(2){"direct:ip_cidr:192.0.2.${it+1}/32"}+
            "direct:rule_set:mcrf-geo-4"+List(4){"block:rule_set:mcrf-geo-${it+5}"}+
            List(689){"proxy:domain_suffix:proxy-$it.fixture.invalid"}+List(162){"proxy:rule_set:mcrf-geo-${it+9}"}+
            List(995){"proxy:ip_cidr:10.0.${it/256}.${it%256}/32"}+List(9){"proxy:rule_set:mcrf-geo-${it+171}"}
        assertEquals(expected,ordered)
        assertEquals(16,rules.length())
        val plan=ImportPlan.prepare(fixtureUrl){downloaded}
        val configured=plan.withRoutingChoices(plan.entries.associate {it.id to "server"},emptySet())
        val catalogue=ConnectionCatalogue("")
        catalogue.replaceSubscription(fixtureUrl,downloaded.servers,downloaded.metadata)
        val entry=configured.entries.first()
        for(mode in listOf("server","server_first","mcrf_first")){
            val profile=ConnectionEdits.apply(entry,JSONObject().put(ServerRoutingMode.KEY,mode))
            val settings=SubscriptionRouting.projectPool(RouteRules.defaults(),listOf(entry.id),catalogue.subscriptions(),listOf(profile))
            assertEquals((0 until 180).toSet(),GeoDataConfig.neededSelectors(settings))
            val source=ServerImport.build(listOf(entry),entry.id,false,60,50,"Cloudflare")
            val routed=RouteRules.apply(source,settings,true,(0 until 180).associate {"geo-$it" to "/fixtures/$it.json"})
            val ruleSets=routed.getJSONObject("route").getJSONArray("rule_set")
            assertTrue((0 until ruleSets.length()).any {ruleSets.getJSONObject(it).optString("tag")=="mcrf-geo-179"})
            val routeRules=routed.getJSONObject("route").getJSONArray("rules")
            assertFalse((0 until routeRules.length()).any {routeRules.getJSONObject(it).optString("action")=="resolve"})
        }
    }

    @Test fun reusableGeodataKeepsBothOrderedTargetsAndRejectsInvalidReferences() {
        val profile=GeoDataConfig.fromProvider(JSONObject().put("DirectSites",JSONArray().put("geosite:fixture"))
            .put("ProxySites",JSONArray().put("geosite:fixture")))
        assertEquals(1,profile.getJSONArray("selectors").length())
        val rows=profile.getJSONArray("providerRules")
        assertEquals(setOf("proxy","direct"),(0 until rows.length()).map {rows.getJSONObject(it).getString("target")}.toSet())
        val tags=rows.getJSONObject(0).getJSONObject("nativeMatch").getJSONArray("rule_set")
        for(tag in listOf("mcrf-geo-099","mcrf-geo-2048","mcrf-geo-+15","mcrf-geo-9999")){
            tags.put(0,tag)
            assertThrows(IllegalArgumentException::class.java){GeoDataConfig.validate(profile)}
        }
    }

    @Test fun oversizedProviderRulesRequireExplicitLocalModeAndAreNeverSavedAsEffectiveRules() {
        val downloaded=fetchFixture(JSONObject().put("ProxySites",JSONArray(List(2049){"geosite:test-$it"})))
        assertEquals(5,downloaded.servers.size)
        assertEquals(GeoDataConfig.ProviderLimit.SELECTORS,SubscriptionRouting.unavailable(downloaded.metadata))
        assertFalse(downloaded.metadata.has("routing"))
        assertTrue(SubscriptionRouting.status(downloaded.metadata).orEmpty().contains("2048"))
        val ids=downloaded.servers.mapTo(linkedSetOf()){it.id}
        val plan=ImportPlan.prepare(fixtureUrl){downloaded}
        assertThrows(ServerRoutingMode.Required::class.java){plan.withRoutingChoices(emptyMap(),ids)}
        assertThrows(ServerRoutingMode.Required::class.java){plan.withRoutingChoices(ids.associateWith {"server"},emptySet())}
        val approved=plan.withRoutingChoices(ids.associateWith {"mcrf"},ids)
        assertTrue(approved.entries.all {it.routingRules=="mcrf"})

        val catalogue=ConnectionCatalogue("")
        catalogue.replaceSubscription(fixtureUrl,downloaded.servers,downloaded.metadata)
        catalogue.replaceSubscription(fixtureUrl,downloaded.servers,JSONObject())
        val subscriptions=catalogue.subscriptions()
        val saved=subscriptions.single().getJSONObject("metadata")
        assertFalse(saved.has("routing"))
        assertEquals(GeoDataConfig.ProviderLimit.SELECTORS,SubscriptionRouting.unavailable(saved))
        val first=catalogue.entries().first()
        for(mode in listOf(null,"server","server_first","mcrf_first")){
            val entry=ConnectionEdits.apply(first,mode?.let {JSONObject().put(ServerRoutingMode.KEY,it)})
            val error=assertThrows(IllegalArgumentException::class.java) {
                SubscriptionRouting.projectPool(RouteRules.defaults(),listOf(first.id),subscriptions,listOf(entry))
            }
            assertTrue(error.message.orEmpty().contains("Только правила MCRF"))
        }
        catalogue.useLocalRouting(first.id)
        val local=catalogue.entries().first()
        assertEquals("mcrf",local.routingRules)
        RoutingStore.validate(SubscriptionRouting.projectPool(RouteRules.defaults(),listOf(local.id),subscriptions,listOf(local)))
    }

    @Test fun alternatingDomainAndGeoMatchesKeepEveryEntryWithoutExhaustingRuleGroups() {
        val matches=JSONArray()
        repeat(2048) {index->
            matches.put("full:domain-$index.fixture.invalid")
                .put("geosite:alternating-$index")
                .put("domain:suffix-$index.fixture.invalid")
                .put("keyword:word-$index")
        }
        val downloaded=fetchFixture(JSONObject().put("ProxySites",matches).put("DomainStrategy","AsIs"))
        assertEquals(5,downloaded.servers.size)
        assertNull(SubscriptionRouting.unavailable(downloaded.metadata))
        val rows=providerRules(downloaded)
        val values=(0 until rows.length()).map {rows.getJSONObject(it).getJSONObject("nativeMatch")}
        assertEquals(56,rows.length())
        assertEquals(8192,values.sumOf(RemoteRoutingImports::recordCount))
        for((field,expected)in mapOf(
            "domain" to List(2048){"domain-$it.fixture.invalid"},
            "rule_set" to List(2048){"mcrf-geo-$it"},
            "domain_suffix" to List(2048){"suffix-$it.fixture.invalid"},
            "domain_keyword" to List(2048){"word-$it"}
        )){
            val entries=values.mapNotNull {it.optJSONArray(field)}.flatMap {a->(0 until a.length()).map(a::getString)}
            assertEquals(expected,entries)
        }
    }

    @Test fun groupingMixedProviderListKeepsTheFirstIpLookupBetweenDomainChecks() {
        val mixed=JSONArray(listOf("full:before.fixture.invalid","geoip:one","full:after.fixture.invalid","geoip:two","full:last.fixture.invalid"))
        val downloaded=fetchFixture(JSONObject().put("ProxySites",mixed).put("DomainStrategy","IPOnDemand"))
        val rows=providerRules(downloaded)
        assertEquals(3,rows.length())
        fun conditions(index:Int,field:String):List<String> {
            val values=rows.getJSONObject(index).getJSONObject("nativeMatch").getJSONArray(field)
            return (0 until values.length()).map(values::getString)
        }
        assertEquals(listOf("before.fixture.invalid"),conditions(0,"domain"))
        assertEquals(listOf("mcrf-geo-0","mcrf-geo-1"),conditions(1,"rule_set"))
        assertEquals(listOf("after.fixture.invalid","last.fixture.invalid"),conditions(2,"domain"))
    }

    private fun stressProfile(order:String,name:String)=JSONObject().put("RouteOrder",order).put("Name",name)
        .put("DirectSites",JSONArray(List(6001){"d$it.fixture.invalid"}+List(255){"geosite:direct-$it"}+"geosite:category-test-!ru@!xx"))
        .put("BlockSites",JSONArray(List(2001){"b$it.fixture.invalid"}+List(256){"geosite:block-$it"}))
        .put("ProxySites",JSONArray(List(12001){"p$it.fixture.invalid"}+List(256){"geosite:proxy-$it"}))
        .put("ProxyIp",JSONArray(List(22001){"10.23.${it/256}.${it%256}/32"}+List(256){"geoip:ip-$it"}))

    private fun providerRules(download:SubscriptionClient.Downloaded)=download.metadata
        .getJSONObject("routing").getJSONObject("settings").getJSONObject("geoData").getJSONArray("providerRules")

    @Test fun largeImportAndRefreshKeepProviderRulesAndAbortBadReplacement() {
        val before=fetchFixture(stressProfile("proxy-direct-block","Original"))
        assertEquals(5,before.servers.size)
        val rules=providerRules(before)
        val rows=(0 until rules.length()).map(rules::getJSONObject)
        assertEquals(181,rows.size)
        assertEquals(listOf("proxy","direct","block"),rows.map {it.getString("target")}.distinct())
        val matches=rows.map {it.getJSONObject("nativeMatch")}
        assertEquals(43028,matches.sumOf(RemoteRoutingImports::recordCount))
        assertEquals(16,matches.count {it.optJSONArray("rule_set")?.length()==64})
        val catalogue=ConnectionCatalogue("")
        val plan=ImportPlan.prepare(fixtureUrl){before}
        val accepted=plan.withRoutingChoices(plan.entries.associate {it.id to "server_first"},emptySet())
        assertTrue(accepted.entries.all {it.routingRules=="server_first"})
        catalogue.replaceSubscription(fixtureUrl,before.servers,before.metadata)
        val oldFirst=catalogue.entries().first()
        catalogue.edit(oldFirst.id,JSONObject().put(ServerRoutingMode.KEY,"server_first"))
        val subscriptionId=catalogue.subscriptions().single().getString("id")
        val after=fetchFixture(stressProfile("block-direct-proxy","Updated"),"Updated",viaResource=true)
        val changes=catalogue.refreshFetched(mapOf(fixtureUrl to after),true,mapOf(fixtureUrl to subscriptionId))
        assertEquals(5,changes.updated)
        val first=catalogue.entries().first()
        assertEquals("Updated-1",first.name)
        assertEquals("server_first",first.routingRules)
        assertEquals("Updated",catalogue.subscriptions().single().getJSONObject("metadata").getJSONObject("routing").getString("name"))
        val updatedRules=providerRules(after)
        assertEquals(listOf("block","direct","proxy"),(0 until updatedRules.length()).map {updatedRules.getJSONObject(it).getString("target")}.distinct())
        val projected=SubscriptionRouting.projectPool(RouteRules.defaults(),listOf(first.id),catalogue.subscriptions(),listOf(first))
        assertEquals((0 until 1024).toSet(),GeoDataConfig.neededSelectors(projected))
        val selectors=GeoDataConfig.value(projected).getJSONArray("selectors")
        assertTrue((0 until selectors.length()).any {selectors.getJSONObject(it).getString("code")=="category-test-!ru@!xx"})
        val serialized=catalogue.serialize()
        val malformed=stressProfile("direct-proxy-block","Malformed").apply {getJSONArray("ProxyIp").put(JSONObject())}
        assertThrows(IllegalArgumentException::class.java){
            catalogue.refreshFetched(mapOf(fixtureUrl to fetchFixture(malformed,"Broken",viaResource=true)),true,mapOf(fixtureUrl to subscriptionId))
        }
        assertEquals(serialized,catalogue.serialize())
        val oversized=fetchFixture(JSONObject().put("ProxySites",JSONArray(List(2049){"geosite:extra-$it"})),"Oversized")
        assertThrows(IllegalArgumentException::class.java){
            catalogue.refreshFetched(mapOf(fixtureUrl to oversized),true,mapOf(fixtureUrl to subscriptionId))
        }
        assertEquals(serialized,catalogue.serialize())
    }

    @Test fun acceptsLastProviderSelectorAndPreservesGeoKindBoundariesForDns() {
        val limit=GeoDataConfig.MAX_PROVIDER_SELECTORS
        val profile=GeoDataConfig.fromProvider(JSONObject().put("ProxySites",JSONArray(List(limit){"geosite:cap-$it"})))
        val groups=profile.getJSONArray("providerRules")
        assertEquals(32,groups.length())
        assertEquals("mcrf-geo-2047",groups.getJSONObject(31).getJSONObject("nativeMatch").getJSONArray("rule_set").getString(63))
        val fixture=JSONObject().put("DirectSites",JSONArray(listOf("geosite:one","geoip:two","geosite:three","geosite:four")))
        val download=fetchFixture(fixture)
        val rows=providerRules(download)
        assertEquals(listOf(1,1,2),(0 until rows.length()).map {rows.getJSONObject(it).getJSONObject("nativeMatch").getJSONArray("rule_set").length()})
        val catalogue=ConnectionCatalogue("")
        catalogue.replaceSubscription(fixtureUrl,download.servers,download.metadata)
        val server=catalogue.entries().first()
        val chosen=ConnectionEdits.apply(server,JSONObject().put(ServerRoutingMode.KEY,"server"))
        val state=SubscriptionRouting.project(RouteRules.defaults(),server.id,catalogue.subscriptions(),chosen)
        val source=ServerImport.build(listOf(server),server.id,false,60,50,"Cloudflare")
        val compiled=RouteRules.apply(source,state,true,(0..3).associate {"geo-$it" to "/fixtures/$it.json"})
        val dns=compiled.getJSONObject("dns").getJSONArray("rules")
        val tags=(0 until dns.length()).mapNotNull {dns.getJSONObject(it).optJSONArray("rule_set")}
        assertEquals(listOf(listOf("mcrf-geo-0"),listOf("mcrf-geo-2","mcrf-geo-3")),
            tags.map {a->(0 until a.length()).map(a::getString)})
    }

    @Test fun routingConstructorPageIsDiagnosedInsteadOfImportedAsRules() {
        val opener=SubscriptionClient.Opener {uri->object:java.net.HttpURLConnection(uri.toURL()) {
            override fun connect()=Unit
            override fun disconnect()=Unit
            override fun usingProxy()=false
            override fun getResponseCode()=200
            override fun getContentLengthLong()=-1L
            override fun getInputStream()="<!DOCTYPE html><html><title>Routing generator</title></html>".byteInputStream()
        }}
        val error=assertThrows(IllegalArgumentException::class.java){SubscriptionRouting.fetch("happ://routing/onadd/https://fixture.invalid/generator.html",opener,System.nanoTime()+1_000_000_000L)}
        assertTrue(error.message.orEmpty().contains("адрес конструктора"))
    }
    @Test fun actualSubscriptionPipelineAcceptsHappInlineAndRemoteFormsWithoutLeakingIdentity() {
        val profile="""{"Name":"fixture","DirectSites":["geosite:ru"],"BlockSites":["geosite:category-ads-all"],"ProxySites":["domain:example.test"]}"""
        val encoded=java.util.Base64.getEncoder().encodeToString(profile.toByteArray())
        val node="vless://11111111-1111-4111-8111-111111111111@fixture.invalid:443?security=tls#fixture"
        for(header in listOf("happ://routing/onadd/$encoded",profile,"https://rules.invalid/routes","happ://routing/onadd/https%3A%2F%2Frules.invalid%2Froutes")) {
            val opener=SubscriptionClient.Opener {uri->object:java.net.HttpURLConnection(uri.toURL()) {
                override fun connect()=Unit
                override fun disconnect()=Unit
                override fun usingProxy()=false
                override fun getResponseCode():Int {
                    if(uri.host=="rules.invalid") {
                        assertNull(getRequestProperty("x-hwid"));assertNull(getRequestProperty("x-device-model"));assertNull(getRequestProperty("Authorization"))
                    }
                    return 200
                }
                override fun getContentLengthLong()=-1L
                override fun getHeaderField(name:String?)=if(uri.host=="fixture.invalid")when(name){"routing"->header;"routing-enable"->"true";else->null}else null
                override fun getInputStream()=(if(uri.host=="rules.invalid")profile else java.util.Base64.getEncoder().encodeToString(node.toByteArray())).byteInputStream()
            }}
            val downloaded=SubscriptionClient.fetch("https://fixture.invalid/sub",opener,hwid="test-identity",options=SubscriptionOptions(sendDeviceHeaders=true),model="test-model")
            assertEquals(1,downloaded.servers.size)
            val received=downloaded.metadata.getJSONObject("routing")
            assertEquals("fixture",received.getString("name"))
            val geo=received.getJSONObject("settings").getJSONObject("geoData")
            assertEquals(3,geo.getJSONArray("providerRules").length())
            assertEquals(2,geo.getJSONArray("selectors").length())
        }
    }
    @Test fun enableFlagNeverClaimsRulesWereReceived() {
        val metadata=JSONObject().put("routingExpected",true)
        assertTrue(SubscriptionRouting.status(metadata)!!.contains("не получены"))
        metadata.put("routing",JSONObject().put("name","fixture"))
        assertEquals("Правила подписки: fixture",SubscriptionRouting.status(metadata))
        metadata.put("routingUsingSaved",true)
        assertTrue(SubscriptionRouting.status(metadata)!!.contains("сохранённая версия"))
        metadata.put("routingDisabled",true)
        assertTrue(SubscriptionRouting.status(metadata)!!.contains("отключены"))
        assertNull(SubscriptionRouting.status(JSONObject()))
    }
    @Test fun serverOnlyCannotSilentlyRunWithoutPromisedRules() {
        val entry=ServerImport.read("socks://127.0.0.1:1080").single()
        val catalogue=ConnectionCatalogue("")
        catalogue.replaceSubscription("https://fixture.invalid/sub",listOf(entry),JSONObject().put("routingExpected",true))
        catalogue.edit(entry.id,JSONObject().put(ServerRoutingMode.KEY,"server"))
        val server=catalogue.entries().single()
        assertTrue(SubscriptionRouting.missingExpected(server.id,catalogue.subscriptions()))
        assertThrows(IllegalArgumentException::class.java){SubscriptionRouting.project(RouteRules.defaults(),server.id,catalogue.subscriptions(),server)}
        for(mode in listOf("mcrf","mcrf_first","server_first")) {
            catalogue.edit(entry.id,JSONObject().put(ServerRoutingMode.KEY,mode))
            RoutingStore.validate(SubscriptionRouting.project(RouteRules.defaults(),server.id,catalogue.subscriptions(),catalogue.entries().single()))
        }
    }
}
