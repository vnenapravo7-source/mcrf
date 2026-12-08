package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SubscriptionRulePolicyTest {
    private val defaults = SubscriptionRulePolicy.Configuration()
    private val firstUrl = "https://one.fixture.invalid/sub"
    private val secondUrl = "https://two.fixture.invalid/sub"
    private fun server(host: String) =
        ServerImport.read("vless://11111111-1111-4111-8111-111111111111@$host:443?security=tls#Fixture")

    private fun settings(domain: String) = JSONObject().put("rules", JSONArray().put(JSONObject()
        .put("id","fixture").put("name","Fixture").put("text",domain)
        .put("mode","addresses").put("target","direct").put("enabled",true)))
        .put("defaultTarget","proxy").put("globalDns",DnsConfig.defaults()).put("advancedDns",AdvancedDnsConfig.defaults())

    private fun metadata(domain: String) = JSONObject().put("routing",JSONObject()
        .put("name","Provider route group").put("settings",settings(domain)))

    private fun profileFingerprint(profile: JSONObject) = SubscriptionRulePolicy.fingerprint(profile.getJSONObject("settings"))

    private fun localEdit(data: ConnectionCatalogue, id: String, current: JSONObject) {
        data.editSubscriptionRules(id,null,profileFingerprint(requireNotNull(SubscriptionRulePolicy.effective(current)))) {
            it.getJSONArray("rules").getJSONObject(0).put("text","local.fixture.invalid")
        }
    }

    private fun policyDomain(sub:JSONObject) = requireNotNull(SubscriptionRulePolicy.effective(sub))
        .getJSONObject("settings").getJSONArray("rules").getJSONObject(0).getString("text")

    @Test fun replaceKeepAndCopyHaveIndependentPersistentEffects() {
        for (decision in SubscriptionRulePolicy.Decision.entries) {
            val nodes=server("one.fixture.invalid")
            val data=ConnectionCatalogue("")
            data.replaceSubscription(firstUrl,nodes,metadata("baseline.fixture.invalid"))
            val sub=data.subscriptions().single()
            val id=sub.getString("id")
            localEdit(data,id,sub)
            data.replaceSubscription(firstUrl,nodes,metadata("provider-update.fixture.invalid"))
            val before=data.subscriptions().single()
            assertTrue(SubscriptionRulePolicy.pending(before))
            assertEquals("local.fixture.invalid",policyDomain(before))
            data.resolveSubscriptionRules(id,profileFingerprint(requireNotNull(SubscriptionRulePolicy.provider(before))),decision)
            val restored=ConnectionCatalogue(data.serialize())
            val after=restored.subscriptions().single()
            assertFalse(SubscriptionRulePolicy.pending(after))
            assertEquals(if(decision==SubscriptionRulePolicy.Decision.REPLACE) "provider-update.fixture.invalid" else "local.fixture.invalid",policyDomain(after))
            val copies=SubscriptionRulePolicy.copies(after)
            assertEquals(if(decision==SubscriptionRulePolicy.Decision.COPY_UPDATE) 1 else 0,copies.size)
            copies.firstOrNull()?.let {copy->
                val copyId=copy.getString("id")
                restored.configureSubscriptionPolicy(id,defaults.copy(choice=SubscriptionRulePolicy.COPY+copyId),defaults)
                val effective=SubscriptionRouting.project(RouteRules.defaults(),nodes.single().id,restored.subscriptions())
                assertEquals("provider-update.fixture.invalid",effective.getJSONArray("rules").getJSONObject(0).getString("text"))
            }
            restored.replaceSubscription(firstUrl,nodes,metadata("provider-update.fixture.invalid"))
            assertFalse(SubscriptionRulePolicy.pending(restored.subscriptions().single()))
        }
    }

    @Test fun staleReviewAndDuplicateMembershipFailWithoutChangingTheCatalogue() {
        val nodes=server("one.fixture.invalid")
        val data=ConnectionCatalogue("")
        data.replaceSubscription(firstUrl,nodes,metadata("baseline.fixture.invalid"))
        val sub=data.subscriptions().single()
        val id=sub.getString("id")
        localEdit(data,id,sub)
        data.replaceSubscription(firstUrl,nodes,metadata("first-update.fixture.invalid"))
        val stale=profileFingerprint(requireNotNull(SubscriptionRulePolicy.provider(data.subscriptions().single())))
        data.replaceSubscription(firstUrl,nodes,metadata("second-update.fixture.invalid"))
        val before=data.serialize()
        assertThrows(IllegalArgumentException::class.java) {
            data.resolveSubscriptionRules(id,stale,SubscriptionRulePolicy.Decision.REPLACE)
        }
        assertEquals(before,data.serialize())
        data.configureSubscriptionPolicy(id,defaults.copy(choice=SubscriptionRulePolicy.OWN),defaults)
        data.replaceSubscription(secondUrl,nodes)
        assertThrows(IllegalArgumentException::class.java) {
            SubscriptionRouting.project(RouteRules.defaults(),nodes.single().id,data.subscriptions())
        }
    }

    @Test fun activeKaringGroupKeepsItsRulesAndOtherSubscriptionsCanSelectIt() {
        val routes=RouteRules.defaults()
        val groupSettings=settings("karing.fixture.invalid")
        val rule=groupSettings.getJSONArray("rules").getJSONObject(0)
        rule.put("id","karing-0").put("text","").put("nativeMatch",JSONObject().put("domain_suffix",JSONArray().put("karing.fixture.invalid")))
        val group=RoutingGroups.add(routes,"Karing",groupSettings,origin="karing")
        RoutingGroups.select(routes,group)
        val before=routes.toString()
        val display=SubscriptionRoutingPresentation.sources(emptyList(),routes=routes).single()
        assertEquals("Karing",display.originLabel)
        assertEquals("Активная группа",display.status)
        assertEquals("karing-0",display.rows.single().ruleId)
        assertTrue(display.rows.single().condition.contains("karing.fixture.invalid"))
        assertEquals(before,routes.toString())

        val data=ConnectionCatalogue("")
        val nodes=server("one.fixture.invalid")
        data.replaceSubscription(firstUrl,nodes,metadata("baseline.fixture.invalid"))
        val id=data.subscriptions().single().getString("id")
        val entry=ConnectionEdits.apply(nodes.single(),JSONObject().put(ServerRoutingMode.KEY,"server"))
        val local = defaults.copy(choice=SubscriptionRulePolicy.MCRF)
        data.configureSubscriptionPolicy(id,local,defaults)
        assertEquals(0,SubscriptionRouting.project(routes,entry.id,data.subscriptions(),entry).getJSONArray("rules").length())
        data.configureSubscriptionPolicy(id,defaults.copy(choice=SubscriptionRulePolicy.GROUP+group,interval=30),local)
        val projected=SubscriptionRouting.project(routes,entry.id,data.subscriptions(),entry)
        assertEquals("karing-0",projected.getJSONArray("rules").getJSONObject(0).getString("id"))
        assertEquals(before,routes.toString())
    }

    @Test fun useAnotherSubscriptionsPolicyAndCheckIntervalsIndependently() {
        val data=ConnectionCatalogue("")
        val first=server("one.fixture.invalid")
        val second=server("two.fixture.invalid")
        data.replaceSubscription(firstUrl,first,metadata("first.fixture.invalid"))
        data.replaceSubscription(secondUrl,second,metadata("second.fixture.invalid"))
        val (one,two)=data.subscriptions()
        val group=SubscriptionRulePolicy.SUBSCRIPTION+two.getString("id")
        data.configureSubscriptionPolicy(one.getString("id"),defaults.copy(choice=group,interval=30),defaults)
        data.configureSubscriptionPolicy(two.getString("id"),defaults.copy(interval=0),defaults)
        val restored=ConnectionCatalogue(data.serialize()).subscriptions()
        val result=SubscriptionRouting.project(RouteRules.defaults(),first.single().id,restored)
        assertEquals("second.fixture.invalid",result.getJSONArray("rules").getJSONObject(0).getString("text"))
        assertEquals(30,SubscriptionSchedule.pollingMinutes(restored,360))
        val now=restored.maxOf {it.getLong("updatedAt")}
        assertTrue(SubscriptionSchedule.dueSubscriptions(restored,360,now).isEmpty())
        assertEquals(listOf(firstUrl),SubscriptionSchedule.dueSubscriptions(restored,360,now+1_800_000)
            .map {it.getString("url")})
        assertThrows(IllegalArgumentException::class.java) {
            SubscriptionRouting.projectPool(RouteRules.defaults(),listOf(first.single().id,second.single().id),restored,first+second)
        }
    }

    @Test fun storedActionsHandleDistinctProviderUpdatesAfterReload() {
        val actions=SubscriptionRulePolicy.UpdateAction.entries
        for (action in actions) {
            val original=ConnectionCatalogue("")
            val nodes=server("one.fixture.invalid")
            original.replaceSubscription(firstUrl,nodes,metadata("original.fixture.invalid"))
            val sub=original.subscriptions().single()
            val id=sub.getString("id")
            val configured=defaults.copy(updateAction=action)
            original.configureSubscriptionPolicy(id,configured,defaults)
            val data=ConnectionCatalogue(original.serialize())
            assertEquals(configured,SubscriptionRulePolicy.configuration(data.subscriptions().single()))
            localEdit(data,id,sub)
            data.replaceSubscription(firstUrl,nodes,metadata("original.fixture.invalid"))
            assertFalse(SubscriptionRulePolicy.pending(data.subscriptions().single()))
            data.replaceSubscription(firstUrl,nodes,metadata("updated.fixture.invalid"))
            val updated=data.subscriptions().single()
            assertEquals(action==SubscriptionRulePolicy.UpdateAction.ASK,SubscriptionRulePolicy.pending(updated))
            assertEquals(if(action==SubscriptionRulePolicy.UpdateAction.REPLACE) "updated.fixture.invalid" else "local.fixture.invalid",policyDomain(updated))
            assertEquals(if(action==SubscriptionRulePolicy.UpdateAction.COPY_UPDATE) 1 else 0,SubscriptionRulePolicy.copies(updated).size)
            data.replaceSubscription(firstUrl,nodes,metadata("updated.fixture.invalid"))
            assertEquals(SubscriptionRulePolicy.copies(updated).size,SubscriptionRulePolicy.copies(data.subscriptions().single()).size)
        }
    }

    @Test fun fullCopySlotsLeaveReviewPendingAndStillRefreshServers() {
        val data=ConnectionCatalogue("")
        val nodes=server("one.fixture.invalid")
        data.replaceSubscription(firstUrl,nodes,metadata("original.fixture.invalid"))
        val sub=data.subscriptions().single()
        val id=sub.getString("id")
        data.configureSubscriptionPolicy(id,defaults.copy(updateAction=SubscriptionRulePolicy.UpdateAction.COPY_UPDATE),defaults)
        localEdit(data,id,sub)
        repeat(8) { data.replaceSubscription(firstUrl,nodes,metadata("update-$it.fixture.invalid")) }
        val replacement=server("new.fixture.invalid")
        data.replaceSubscription(firstUrl,replacement,metadata("after-limit.fixture.invalid"))
        val updated=ConnectionCatalogue(data.serialize()).subscriptions().single()
        assertEquals(8,SubscriptionRulePolicy.copies(updated).size)
        assertTrue(SubscriptionRulePolicy.pending(updated))
        assertEquals("local.fixture.invalid",policyDomain(updated))
        assertEquals(replacement.single().original,updated.getJSONArray("servers").getString(0))
        data.resolveSubscriptionRules(id,profileFingerprint(requireNotNull(SubscriptionRulePolicy.provider(updated))),SubscriptionRulePolicy.Decision.KEEP)
        assertFalse(SubscriptionRulePolicy.pending(data.subscriptions().single()))
    }

    @Test fun catalogueCapacityLeavesCopyOnReviewWithoutRollingBackRefresh() {
        val data=ConnectionCatalogue("")
        val nodes=server("one.fixture.invalid")
        data.replaceSubscription(firstUrl,nodes,metadata("original.fixture.invalid"))
        val sub=data.subscriptions().single()
        val id=sub.getString("id")
        data.configureSubscriptionPolicy(id,defaults.copy(updateAction=SubscriptionRulePolicy.UpdateAction.COPY_UPDATE),defaults)
        localEdit(data,id,sub)
        val old=data.serialize()
        val padding=ServerImport.MAX_BYTES-old.toByteArray(Charsets.UTF_8).size-220
        val nearLimit=ConnectionCatalogue(JSONObject(old).put("fixturePadding","x".repeat(padding)).toString())
        val replacement=server("new.fixture.invalid")
        nearLimit.refreshFetched(mapOf(firstUrl to SubscriptionClient.Downloaded(replacement,metadata("updated.fixture.invalid"))),true)
        val restored=ConnectionCatalogue(nearLimit.serialize())
        val updated=restored.subscriptions().single()
        assertTrue(SubscriptionRulePolicy.pending(updated))
        assertTrue(SubscriptionRulePolicy.copies(updated).isEmpty())
        assertEquals(replacement.single().id,restored.entries().single().id)
        assertEquals("local.fixture.invalid",policyDomain(updated))
    }

    @Test fun staleActionSettingsAndUnknownValuesAreRejected() {
        val data=ConnectionCatalogue("")
        data.replaceSubscription(firstUrl,server("one.fixture.invalid"))
        val id=data.subscriptions().single().getString("id")
        val choice=defaults.copy(updateAction=SubscriptionRulePolicy.UpdateAction.KEEP)
        data.configureSubscriptionPolicy(id,choice,defaults)
        assertThrows(IllegalArgumentException::class.java) {
            data.configureSubscriptionPolicy(id,defaults.copy(interval=30),defaults)
        }
        assertEquals(choice,SubscriptionRulePolicy.configuration(data.subscriptions().single()))
        val malformed=JSONObject(data.serialize())
        malformed.getJSONArray("subscriptions").getJSONObject(0).put("routingUpdateAction","unknown")
        assertThrows(IllegalArgumentException::class.java) { ConnectionCatalogue(malformed.toString()) }
    }

    @Test fun lostProviderGeoReferencesRetainIndexWithoutAnImplicitFallbackRoute() {
        val imported=ImportedRoutingProfile.parse("""{"Name":"Fixture","DirectSites":["geosite:ru"]}""")
        val state=SubscriptionRulePolicy.state(imported.settings)
        val geo=state.getJSONObject("geoData")
        val selectors=geo.getJSONArray("selectors")
        val provider=geo.getJSONArray("providerRules")
        provider.getJSONObject(0).put("nativeMatch",JSONObject().put("domain_suffix",JSONArray().put("fixture.invalid")))
        GeoDataConfig.retireUnreferencedProviderSelectors(state)
        assertEquals(1,selectors.length())
        assertTrue(selectors.getJSONObject(0).optBoolean("managedRule"))
        assertTrue(GeoDataConfig.neededSelectors(state).isEmpty())
        RoutingStore.validate(state)
    }
}