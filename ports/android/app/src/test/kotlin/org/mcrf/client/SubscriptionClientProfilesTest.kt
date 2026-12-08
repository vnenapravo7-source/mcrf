package org.mcrf.client

import org.junit.Assert.*
import org.junit.Test

class SubscriptionClientProfilesTest {
    @Test fun presetsApplyToExistingHeaderPathWithoutChangingOtherSettingsOrIdentityConsent() {
        val saved=SubscriptionOptions(intervalMinutes=45,clearOnSuccess=false,sendDeviceHeaders=false)
        for ((index,profile) in SubscriptionClientProfiles.presets.withIndex()) {
            val changed=saved.copy(userAgent=profile.userAgent)
            assertEquals(index,SubscriptionClientProfiles.selected(changed.userAgent))
            assertEquals(profile.title,SubscriptionClientProfiles.title(changed.userAgent))
            assertEquals(mapOf("User-Agent" to profile.userAgent),changed.headers("id","phone","16"))
            assertEquals(45,changed.intervalMinutes);assertFalse(changed.clearOnSuccess)
            assertEquals(changed,SubscriptionOptions.from(changed.json()))
        }
        assertFalse(SubscriptionClientProfiles.presets.any {it.title.contains("sing-box",true)})
    }
    @Test fun customAgentsAndPreviousDefaultsArePreserved() {
        assertEquals(0,SubscriptionClientProfiles.selected(SubscriptionOptions.DEFAULT_USER_AGENT))
        assertEquals(SubscriptionClientProfiles.presets.size,SubscriptionClientProfiles.selected("Custom/9"))
        assertEquals("Свой User-Agent",SubscriptionClientProfiles.title("Custom/9"))
        val headers=SubscriptionOptions(userAgent="Custom/9").headers(null,null,null)
        assertEquals("Custom/9",headers.getValue("User-Agent"))
    }
}
