package org.mcrf.client

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BsMethodsTest {
    private fun entry(protocol:String,name:String="Server",bs:Boolean=false)=ServerImport.Server("fixture:$protocol:$name",name,protocol,
        "example.com",443,null,null,null,whitelists=bs)
    @Test fun protocolGroupDefaultsOnAndCanBeDisabledAsOneChoice() {
        for(protocol in listOf("wdtt","qwdtt","csqtt","openflux")){
            val server=entry(protocol,bs=true)
            assertTrue(BsMethods().apply(server,emptyMap()).whitelists)
            assertFalse(BsMethods(protocols=false).apply(server,emptyMap()).whitelists)
        }
        assertFalse(BsMethods().apply(entry("vless"),emptyMap()).whitelists)
        assertTrue(BsMethods(protocols=false).apply(entry("s3-bypass",bs=true),emptyMap()).whitelists)
    }
    @Test fun manualAndNamesAreIndependentOrMethodsWithStableIdentity() {
        val server=entry("vless","My WHITE Server")
        val policy=BsMethods(protocols=false,manual=true,ids=setOf(server.id),names=true,terms=listOf("unmatched"))
        val changed=policy.apply(server,emptyMap())
        assertTrue(changed.whitelists);assertEquals(server.id,changed.id);assertEquals(server.original,changed.original)
        assertFalse(policy.copy(manual=false).apply(server,emptyMap()).whitelists)
        assertTrue(policy.copy(manual=false,terms=listOf("white")).apply(server,emptyMap()).whitelists)
        assertFalse(policy.copy(manual=false,names=false,terms=listOf("white")).apply(server,emptyMap()).whitelists)
        assertFalse(policy.apply(server,mapOf(server.id to false)).whitelists)
    }
    @Test fun catalogueRulesApplyToRefreshedSubscriptionAndSurviveRoundTrip() {
        val link="vless://11111111-1111-4111-8111-111111111111@example.com:443?security=tls#White"
        val catalogue=ConnectionCatalogue("")
        catalogue.configureBsMethods {it.copy(names=true,terms=listOf("WHITE"))}
        catalogue.replaceSubscription("https://example.com/sub",ServerImport.read(link))
        assertTrue(catalogue.entries().single().whitelists)
        val restored=ConnectionCatalogue(catalogue.serialize())
        assertEquals(catalogue.bsMethods(),restored.bsMethods())
        val previousId=restored.entries().single().id
        restored.configureBsMethods {it.copy(manual=true,ids=setOf(previousId))}
        restored.replaceSubscription("https://example.com/sub",ServerImport.read(link.substringBefore('#')+"#Renamed"))
        val renamed=restored.entries().single()
        assertTrue(renamed.id in restored.bsMethods().ids)
        assertFalse(previousId in restored.bsMethods().ids)
        assertTrue(renamed.whitelists)
        restored.configureBsMethods {it.copy(manual=false)}
        restored.configureBsMethods {it.copy(names=false)}
        assertFalse(restored.entries().single().whitelists)
        restored.remove(renamed.id)
        assertTrue(restored.bsMethods().ids.isEmpty())
    }
    @Test fun termsAreLiteralBoundedAndNotRegularExpressions() {
        assertEquals(listOf("БС","[A]"),BsMethods.parseTerms(" БС, [A]\nБС "))
        assertFalse(BsMethods(names=true,terms=listOf(".*")).apply(entry("vless","Any"),emptyMap()).whitelists)
        try {BsMethods.parseTerms("x".repeat(129));fail()}catch(_:IllegalArgumentException){}
        try {BsMethods.read(JSONObject().put(BsMethods.KEY,JSONObject().put("protocols","true")));fail()}catch(_:IllegalArgumentException){}
    }
    @Test fun iconAndManualPickerShareOneListAndManualToggleControlsLegacyMarks() {
        val link="socks://127.0.0.8:1080#Manual"
        val original=ConnectionCatalogue("").apply {add(link);configureBsMethods {it.copy(protocols=false)}}
        val id=original.entries().single().id
        val marked=ConnectionCatalogue(ServerSectionChoice.move(JSONObject(original.serialize()),id,true).toString())
        assertTrue(marked.bsMethods().manual);assertTrue(id in marked.bsMethods().ids);assertTrue(marked.entries().single().whitelists)
        marked.configureBsMethods {it.copy(manual=false)}
        assertFalse(marked.entries().single().whitelists)
        marked.configureBsMethods {it.copy(manual=true,ids=emptySet())}
        assertFalse(marked.entries().single().whitelists)
        val vpn=ConnectionCatalogue(ServerSectionChoice.move(JSONObject(marked.serialize()),id,false).toString())
        vpn.configureBsMethods {it.copy(manual=true,ids=setOf(id))}
        assertTrue(vpn.entries().single().whitelists);assertEquals(link,vpn.entries().single().original)
        val legacy=ConnectionCatalogue("").apply {add(link)}
        val restored=ConnectionCatalogue(ServerSectionChoice.move(JSONObject(legacy.serialize()),id,true).toString())
        assertTrue(restored.bsMethods().manual);assertTrue(id in restored.bsMethods().ids)
        restored.configureBsMethods {it.copy(manual=false)}
        assertFalse(restored.entries().single().whitelists)
    }
}
