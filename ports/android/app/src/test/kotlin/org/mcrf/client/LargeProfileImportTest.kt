package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LargeProfileImportTest {
    private val url="https://subscription.owned.invalid/profiles"
    private fun entry(name:String,large:Boolean):ServerImport.Server {
        val hosts=JSONObject()
        if(large)repeat(1000){hosts.put("fixture-$it.${"a".repeat(40)}.owned.invalid","192.0.2.1")}
        return XrayFullProfile.fromJson(JSONObject().put("remarks",name)
            .put("inbounds",JSONArray().put(JSONObject().put("protocol","socks").put("tag","socks")))
            .put("outbounds",JSONArray().put(JSONObject().put("protocol","freedom").put("tag","direct")))
            .put("dns",JSONObject().put("hosts",hosts)))
    }
    @Test fun noImplicitApprovalAndSkippingPreservesOtherProfilesAndProviderMetadata() {
        val small=entry("small",false);val large=entry("large",true)
        val metadata=JSONObject().put("title","provider").put("skippedServers",2)
        val plan=ImportPlan.prepare(url){SubscriptionClient.Downloaded(listOf(small,large),metadata,"Happ")}
        assertThrows(LargeProfileImport.Required::class.java){plan.withLargeProfileChoices(emptyMap())}
        val skip=plan.withLargeProfileChoices(mapOf(large.id to false))
        assertEquals(listOf(small.id),skip.entries.map {it.id})
        assertEquals(listOf(small.id),skip.subscriptions.getValue(url).servers.map {it.id})
        assertEquals("Happ",skip.subscriptions.getValue(url).userAgent)
        assertEquals("provider",skip.subscriptions.getValue(url).metadata.getString("title"))
        assertEquals(3,skip.subscriptions.getValue(url).metadata.getInt("skippedServers"))
        assertEquals(2,metadata.getInt("skippedServers"))
        assertEquals(2,plan.entries.size)
        assertEquals(2,plan.withLargeProfileChoices(mapOf(large.id to true)).entries.size)
    }
    @Test fun allSkippedDoesNotCreateAnEmptySubscriptionAndManualDuplicatesCannotReappear() {
        val large=entry("large",true)
        val only=ImportPlan.prepare(url){SubscriptionClient.Downloaded(listOf(large),JSONObject())}
        assertThrows(LargeProfileImport.Empty::class.java){only.withLargeProfileChoices(mapOf(large.id to false))}
        val small=entry("small",false)
        val manual=ImportPlan.combine(listOf(ImportPlan.prepare(large.original){error("No fetch")},
            ImportPlan.prepare(url){SubscriptionClient.Downloaded(listOf(small,large),JSONObject())}))
        val skipped=manual.withLargeProfileChoices(mapOf(large.id to false))
        assertTrue(skipped.manual.isBlank())
        assertEquals(listOf(small.id),skipped.entries.map {it.id})
    }
    @Test fun refreshPreservesExplicitSkipAndRequiresConsentForNewLargeProfiles() {
        val small=entry("small",false);val skipped=entry("skipped",true);val newLarge=entry("new",true)
        val catalogue=ConnectionCatalogue("")
        catalogue.replaceSubscription(url,listOf(small),JSONObject(),true,"Happ",mapOf(skipped.id to false))
        val restored=ConnectionCatalogue(catalogue.serialize())
        val spoofed=JSONObject().put(LargeProfileImport.KEY,JSONObject().put(skipped.id,true).put(newLarge.id,true))
        val changes=restored.refreshFetched(mapOf(url to SubscriptionClient.Downloaded(listOf(small,skipped,newLarge),spoofed,"Happ")),true)
        assertEquals(listOf(small.id),restored.entries().map {it.id})
        assertEquals(1,changes.pendingLargeProfiles)
        assertTrue(changes.summary().contains("ждут выбора: 1"))
        restored.replaceSubscription(url,listOf(small,skipped),JSONObject(),true,"Happ",mapOf(skipped.id to true))
        assertTrue(restored.entries().any {it.id==skipped.id})
    }
}
