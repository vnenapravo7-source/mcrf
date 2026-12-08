package org.mcrf.client

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SubscriptionPerSourceTest {
    private val source="vless://11111111-1111-4111-8111-111111111111@127.0.0.1:443?security=tls#Fixture"
    private val first="https://first.example/sub"
    private val second="https://second.example/sub"
    @Test fun choicesAreIndependentAndSurviveReloadAndUrlEdit(){
        val data=ConnectionCatalogue("");val entries=ServerImport.read(source)
        data.replaceSubscription(first,entries,userAgent="Happ")
        data.replaceSubscription(second,entries,userAgent="INCY/4.0.3/android")
        val restored=ConnectionCatalogue(data.serialize());val id=restored.subscriptions().first().getString("id")
        restored.editSubscription(id,"https://changed.example/sub",entries)
        assertEquals(listOf("Happ","INCY/4.0.3/android"),restored.subscriptions().map {it.getString("userAgent")})
        restored.removeSubscription(id)
        restored.replaceSubscription(first,entries)
        assertFalse(restored.subscriptions().last().has("userAgent"))
    }
    @Test fun refreshCannotOverwriteChoiceSavedWhileDownloadWasRunning(){
        val data=ConnectionCatalogue("");val entries=ServerImport.read(source)
        data.replaceSubscription(first,entries,userAgent="Happ")
        val id=data.subscriptions().single().getString("id")
        val response=SubscriptionClient.Downloaded(entries,JSONObject(),"Happ")
        data.configureSubscription(id,"Local title","clash.meta")
        data.refreshFetched(mapOf(first to response),true,mapOf(first to id))
        assertEquals("clash.meta",data.subscriptions().single().getString("userAgent"))
        assertEquals("Local title",data.subscriptions().single().getString("title"))
    }
    @Test fun staleAgentCannotReplaceServersWhileSameAgentAndTitleEditsCan() {
        val data = ConnectionCatalogue("")
        val initial = ServerImport.read(source)
        val replacement = ServerImport.read(source.replace("127.0.0.1", "192.0.2.2"))
        data.replaceSubscription(first, initial, userAgent = "Happ")
        val id = data.subscriptions().single().getString("id")
        val response = SubscriptionClient.Downloaded(replacement, JSONObject(), "Happ")
        data.configureSubscription(id, "Local title", "clash.meta")
        val before = data.serialize()
        assertEquals(SubscriptionChanges(), data.refreshFetched(mapOf(first to response), true, mapOf(first to id)))
        assertEquals(before, data.serialize())
        data.configureSubscription(id, "Another title", "Happ")
        data.refreshFetched(mapOf(first to response), true, mapOf(first to id))
        assertEquals(replacement.single().id, data.entries().single().id)
        assertEquals("Another title", data.subscriptions().single().getString("title"))
    }

    @Test fun globalAgentChangesInvalidateOnlySubscriptionsUsingThatDefault() {
        val data = ConnectionCatalogue("")
        val initial = ServerImport.read(source)
        val replacement = ServerImport.read(source.replace("127.0.0.1", "192.0.2.3"))
        data.replaceSubscription(first, initial)
        data.replaceSubscription(second, initial, userAgent = "Happ")
        val expected = data.subscriptions().associate { it.getString("url") to it.getString("id") }
        val response = SubscriptionClient.Downloaded(replacement, JSONObject(), "Happ")
        data.refreshFetched(mapOf(first to response, second to response), true, expected, defaultUserAgent = "clash.meta")
        val subs = data.subscriptions().associateBy { it.getString("url") }
        assertEquals(initial.single().original, subs.getValue(first).getJSONArray("servers").getString(0))
        assertEquals(replacement.single().original, subs.getValue(second).getJSONArray("servers").getString(0))
    }

    @Test fun invalidAgentDoesNotMutateTheCatalogue(){
        val data=ConnectionCatalogue("");data.replaceSubscription(first,ServerImport.read(source),userAgent="Happ")
        val before=data.serialize();val id=data.subscriptions().single().getString("id")
        try{data.configureSubscription(id,"Changed","Bad\r\nHeader");fail()}catch(_:IllegalArgumentException){}
        assertEquals(before,data.serialize())
        val invalid=JSONObject(before);invalid.getJSONArray("subscriptions").getJSONObject(0).put("userAgent",3)
        try{ConnectionCatalogue(invalid.toString());fail()}catch(_:IllegalArgumentException){}
    }
    @Test fun importFindsEachUrlBeforeFetchingAndSkipsManualAndJson(){
        assertEquals(listOf(first,second),ImportPlan.subscriptionAddresses("$first\n$source\n$second\n$first"))
        assertTrue(ImportPlan.subscriptionAddresses("{\"outbounds\":[]}").isEmpty())
    }
    @Test fun groupedThemeControlsRoundTripAllExistingModes(){
        assertEquals(listOf("Классическая","AMOLED Орбита","Material 3 Expressive","Terminal","Brutalist","Swiss"),
            HomeUiTheme.Family.entries.map {it.title})
        HomeUiTheme.Mode.entries.forEach {mode->
            assertEquals(mode,HomeUiTheme.variant(mode.family,mode.alternate))
            assertEquals(mode.family,HomeUiTheme.variant(mode.family,!mode.alternate).family)
        }
    }
    @Test fun materialThemeKeepsBrightnessAcrossClassicAndLegacySelections(){
        val classic=HomeUiTheme.Family.CLASSIC
        val material=HomeUiTheme.Family.EXPRESSIVE
        assertEquals(HomeUiTheme.Mode.EXPRESSIVE_LIGHT,HomeUiTheme.changeFamily(HomeUiTheme.Mode.LIGHT,material))
        assertEquals(HomeUiTheme.Mode.LIGHT,HomeUiTheme.changeFamily(HomeUiTheme.Mode.EXPRESSIVE_LIGHT,classic))
        assertEquals(HomeUiTheme.Mode.EXPRESSIVE_DARK,HomeUiTheme.changeFamily(HomeUiTheme.Mode.AMOLED_BACKGROUND,material))
        assertEquals(HomeUiTheme.Mode.EXPRESSIVE_LIGHT,HomeUiTheme.resolve("light",null,false,false,true))
        assertEquals(HomeUiTheme.Mode.EXPRESSIVE_DARK,HomeUiTheme.resolve("amoled-background",null,false,false,true))
        assertEquals(HomeUiTheme.Mode.EXPRESSIVE_DARK,HomeUiTheme.resolve("expressive-dark","light",false,false,true))
        assertEquals(HomeUiTheme.Mode.AMOLED_BACKGROUND,HomeUiTheme.resolve("amoled-background","dark",false,false,false))
        assertEquals(HomeUiTheme.Mode.EXPRESSIVE_LIGHT,HomeUiTheme.resolve("expressive-light",null,false,false,false))
    }
}
