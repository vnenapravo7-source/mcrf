package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.mcrf.steerprep.SteerGeoProjection

class ProviderRoutingModesTest {
    @Test fun chosenSourceOwnsDnsAndFinalRouteWithoutMutatingStoredSettings() {
        val local=state("local","direct").put("defaultTarget","block")
            .put("globalDns",JSONObject().put("provider","Свой").put("protocol","UDP").put("custom","9.9.9.9"))
        val provider=state("provider","block").put("defaultTarget","direct")
            .put("globalDns",JSONObject().put("provider","Свой").put("protocol","UDP").put("custom","1.0.0.1"))
        val before=local.toString() to provider.toString()
        for(mode in ServerRoutingMode.choices.keys) {
            val composed=ServerRoutingComposition.compose(local,provider,mode)
            val localWins=mode in setOf("mcrf","mcrf_first")
            assertEquals(if(localWins)"9.9.9.9"else"1.0.0.1",composed.getJSONObject("globalDns").getString("custom"))
            assertEquals(if(localWins)"block"else"direct",composed.getString("defaultTarget"))
            val compiled=RouteRules.apply(base(),composed,true)
            assertEquals("direct",compiled.getJSONObject("route").getString("final"))
            val rules=compiled.getJSONObject("route").getJSONArray("rules")
            if(localWins)assertEquals("reject",rules.getJSONObject(rules.length()-1).getString("action"))
        }
        assertEquals(before,local.toString() to provider.toString())
    }
    @Test fun serverOnlyPoolChecksMissingRulesForEveryCandidateInEitherOrder() {
        val first=ServerImport.read("socks://127.0.0.1:1080").single()
        val second=ServerImport.read("socks://127.0.0.1:1081").single()
        val catalogue=ConnectionCatalogue("")
        catalogue.replaceSubscription("https://first.invalid/sub",listOf(first))
        catalogue.replaceSubscription("https://second.invalid/sub",listOf(second),JSONObject().put("routingExpected",true))
        for(mode in listOf("server","mcrf","mcrf_first","server_first")) {
            listOf(first,second).forEach {catalogue.edit(it.id,JSONObject().put(ServerRoutingMode.KEY,mode))}
            for(ids in listOf(listOf(first.id,second.id),listOf(second.id,first.id))) {
                if(mode=="server")assertThrows(IllegalArgumentException::class.java){SubscriptionRouting.projectPool(RouteRules.defaults(),ids,catalogue.subscriptions(),catalogue.entries())}
                else RoutingStore.validate(SubscriptionRouting.projectPool(RouteRules.defaults(),ids,catalogue.subscriptions(),catalogue.entries()))
            }
        }
    }
    @Test fun reorderedProviderSlotsCannotReuseAnotherOriginsCache() {
        fun source(host:String)=RouteRules.defaults().put("geoData",GeoDataConfig.defaults()
            .put("ruleProviders",JSONArray().put(JSONObject().put("tag","mcrf-import-0").put("behavior","domain").put("format","text").put("url","https://$host.invalid/list")))
            .put("cacheNamespace","profile-"+"1".repeat(32)))
        val local=source("local");val provider=source("provider")
        val a=ServerRoutingComposition.compose(local,provider,"mcrf_first").getJSONObject("geoData").getString("cacheNamespace")
        val b=ServerRoutingComposition.compose(local,provider,"server_first").getJSONObject("geoData").getString("cacheNamespace")
        assertNotEquals(a,b)
        assertEquals(a,ServerRoutingComposition.compose(local,provider,"mcrf_first").getJSONObject("geoData").getString("cacheNamespace"))
    }
    private fun row(id:String,target:String)=JSONObject().put("id",id).put("name",id).put("text","example.test").put("mode","addresses").put("target",target).put("enabled",true)
    private fun state(id:String,target:String)=RouteRules.defaults().put("rules",JSONArray().put(row(id,target)))
    private fun base()=JSONObject("""{"inbounds":[],"outbounds":[{"type":"socks","tag":"proxy","server":"127.0.0.1","server_port":1080},{"type":"direct","tag":"direct"}],"route":{"final":"proxy","rules":[]}}""")
    private fun targets(s:JSONObject)=s.getJSONArray("rules").let {a->(0 until a.length()).map {a.getJSONObject(it).getString("target")}}
    @Test fun allFourModesOrderBothSourcesWithoutEditingEither() {
        val local=state("local","direct");val provider=state("remote","block").put("defaultTarget","direct")
        val before=local.toString() to provider.toString()
        for((mode,expected) in mapOf("mcrf" to listOf("direct"),"server" to listOf("block"),"mcrf_first" to listOf("direct","block"),"server_first" to listOf("block","direct"))){
            val composed=ServerRoutingComposition.compose(local,provider,mode)
            assertEquals(expected,targets(composed));RoutingStore.validate(composed)
            val compiled=RouteRules.apply(base(),composed,true)
            val conditions=compiled.getJSONObject("route").getJSONArray("rules").let {a->(0 until a.length()).map(a::getJSONObject).filter {it.has("domain_suffix")}}
            assertEquals(expected.map {if(it=="block")"reject"else"route"},conditions.map {it.getString("action")})
        }
        assertEquals(before,local.toString() to provider.toString())
    }
    @Test fun sourceProfileRulesFollowTheSameChoice() {
        val source=base().apply {getJSONObject("route").getJSONArray("rules").put(JSONObject().put("domain_suffix",JSONArray().put("source.test")).put("action","reject"))}
        for(mode in ServerRoutingMode.choices.keys){
            val config=RouteRules.apply(source,ServerRoutingComposition.compose(state("local","direct"),null,mode),true)
            val domains=config.getJSONObject("route").getJSONArray("rules").let {a->(0 until a.length()).map(a::getJSONObject).filter {it.has("domain_suffix")}.map {it.getJSONArray("domain_suffix").getString(0)}}
            assertEquals(when(mode){"mcrf"->listOf("example.test");"server"->listOf("source.test");"server_first"->listOf("source.test","example.test");else->listOf("example.test","source.test")},domains)
        }
    }
    @Test fun vlessChoiceSurvivesCatalogueReloadAndRefresh() {
        val original=ServerImport.read("vless://11111111-1111-4111-8111-111111111111@fixture.invalid:443?security=tls&type=tcp#fixture").single()
        val catalogue=ConnectionCatalogue("");val url="https://fixture.invalid/sub"
        catalogue.replaceSubscription(url,listOf(original));catalogue.edit(original.id,JSONObject().put(ServerRoutingMode.KEY,"server_first"))
        val restored=ConnectionCatalogue(catalogue.serialize());restored.replaceSubscription(url,listOf(original))
        val entry=restored.entries().single();assertEquals("server_first",entry.routingRules);assertEquals(original.original,entry.original)
        val profile=JSONObject().put("name","provider").put("settings",JSONObject().put("rules",JSONArray().put(row("remote","block"))).put("defaultTarget","proxy").put("globalDns",DnsConfig.defaults()))
        restored.replaceSubscription(url,listOf(original),JSONObject().put("routing",profile))
        val composed=SubscriptionRouting.projectPool(state("local","direct"),listOf(entry.id),restored.subscriptions(),restored.entries())
        assertEquals(listOf("block","direct"),targets(composed))
    }
    @Test fun combinedGeoSourcesKeepIndependentUrlsAndRebindNestedTags() {
        fun geoState(url:String,code:String,target:String)=RouteRules.defaults().put("geoData",GeoDataConfig.fromProvider(JSONObject().put("Geositeurl",url).put(if(target=="block")"BlockSites"else"DirectSites",JSONArray().put("geosite:$code"))))
        val composed=ServerRoutingComposition.compose(geoState("https://local.invalid/sites.dat","local","direct"),geoState("https://provider.invalid/sites.dat","remote@ads","block"),"server_first")
        val geo=composed.getJSONObject("geoData");assertEquals(2,geo.getJSONArray("selectors").length())
        val groups=GeoDataConfig.sourceGroups(geo,GeoDataConfig.neededSelectors(composed))
        assertEquals(setOf("https://local.invalid/sites.dat","https://provider.invalid/sites.dat"),groups.map {it.settings.getString("geositeUrl")}.toSet())
        val plan=SteerGeoProjection.plan(composed);assertEquals(setOf(0,1),plan.neededSelectors)
        assertEquals(listOf("block","direct"),targets(composed))
        val tags=composed.getJSONArray("rules").let {a->(0 until a.length()).map {a.getJSONObject(it).getJSONObject("nativeMatch").getJSONArray("rule_set").getString(0)}}
        assertEquals(listOf("mcrf-geo-0","mcrf-geo-1"),tags)
    }
    @Test fun bothGeoConvertersFilterAttributesAndKeepAnEmptySelectionEmpty() {
        fun blob(field:Int,value:ByteArray)=byteArrayOf((field*8+2).toByte(),value.size.toByte())+value
        fun domain(value:String,vararg attrs:String)=blob(2,byteArrayOf(8,2)+blob(2,value.toByteArray())+attrs.flatMap {blob(3,blob(1,it.toByteArray())+byteArrayOf(16,1)).toList()}.toByteArray())
        val bytes=blob(1,blob(1,"TEST".toByteArray())+domain("plain.test")+domain("ads.test","ads")+domain("both.test","ads","!cn"))
        for(code in listOf("test","test@ads","test@ads@!cn","test@missing")){
            val ordinary=GeoDataConfig.convert(bytes,"geosite",code);val steer=SteerGeoDat.convert(bytes,"geosite",code)
            assertEquals(ordinary.toString(),steer.toString())
        }
        assertEquals(1,GeoDataConfig.convert(bytes,"geosite","test@ads@!cn").getJSONArray("rules").getJSONObject(0).getJSONArray("domain_suffix").length())
        assertEquals(0,GeoDataConfig.convert(bytes,"geosite","test@missing").getJSONArray("rules").length())
        for(code in listOf("test@","test@@ads","test@ads/evil"))assertThrows(IllegalArgumentException::class.java){GeoDataConfig.convert(bytes,"geosite",code)}
    }
    @Test fun routingHeadersAcceptDirectUrlsAndJsonAndNeverTreatTheEnableFlagAsRules() {
        val text="socks://127.0.0.1:1080"
        assertEquals("happ://routing/onadd/https://fixture.invalid/routes.json",SubscriptionRouting.extract(text,"https://fixture.invalid/routes.json",null).request)
        val json="""{"Name":"fixture","DirectSites":["domain:example.test"]}"""
        assertTrue(SubscriptionRouting.extract(text,json,null).request!!.startsWith("happ://routing/onadd/"))
        assertNull(SubscriptionRouting.extract(text,null,null).request)
        assertThrows(IllegalArgumentException::class.java){SubscriptionRouting.extract(text,"http://fixture.invalid/routes",null)}
    }
    @Test fun missingRemoteProfileDoesNotEraseTheLastUsableRulesButOffDoes() {
        val entry=ServerImport.read("socks://127.0.0.1:1080").single();val catalogue=ConnectionCatalogue("");val url="https://fixture.invalid/sub"
        val profile=JSONObject().put("name","fixture").put("settings",state("remote","block"))
        catalogue.replaceSubscription(url,listOf(entry),JSONObject().put("routing",profile))
        catalogue.replaceSubscription(url,listOf(entry),JSONObject().put("routingExpected",true))
        assertEquals("fixture",catalogue.subscriptions().single().getJSONObject("metadata").getJSONObject("routing").getString("name"))
        catalogue.replaceSubscription(url,listOf(entry),JSONObject().put("routingExpected",true).put("routingDisabled",true))
        assertFalse(catalogue.subscriptions().single().getJSONObject("metadata").has("routing"))
    }
}
