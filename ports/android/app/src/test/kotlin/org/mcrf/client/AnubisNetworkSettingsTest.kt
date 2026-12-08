package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AnubisNetworkSettingsTest {
    @Test fun encryptedSectionRoundTripPreservesExactNames(){
        val value=AnubisNetworkSettings(AnubisNetworkPolicy.Mode.SELECTED_WIFI,setOf("Home"," home ","Сеть"))
        assertEquals(value,AnubisNetworkSettings.fromJson(value.json()))
    }
    @Test fun emptyLegacySectionRetainsAlways(){assertEquals(AnubisNetworkSettings(),AnubisNetworkSettings.fromJson(JSONObject()))}
    @Test fun invalidSavedScopeCannotSilentlyActivateAllNetworks(){
        for(raw in listOf(JSONObject().put("mode","all-typo"),JSONObject().put("ssids","Home"),JSONObject().put("ssids",JSONArray(listOf("Home","Home"))),JSONObject().put("ssids",JSONArray(listOf("<unknown ssid>")))))
            assertThrows(IllegalArgumentException::class.java){AnubisNetworkSettings.fromJson(raw)}
    }
    @Test fun rejectsOversizedAndControlCharacterNames(){
        for(name in listOf(" ","a".repeat(33),"Home\nGuest"))
            assertThrows(IllegalArgumentException::class.java){AnubisNetworkSettings.fromJson(JSONObject().put("ssids",JSONArray(listOf(name))))}
    }
}
