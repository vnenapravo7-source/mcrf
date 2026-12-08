package org.mcrf.client

import org.junit.Assert.*
import org.junit.Test

class AnubisNetworkPolicyTest {
    private val names=setOf("Home","Work")
    @Test fun alwaysPreservesExistingBehaviourWithoutNetwork(){
        AnubisNetworkPolicy.Transport.entries.forEach {transport->assertTrue(AnubisNetworkPolicy.active(AnubisNetworkPolicy.Mode.ALWAYS,AnubisNetworkPolicy.Network(transport),emptySet()))}
    }
    @Test fun mobileStopsWhenWifiBecomesThePhysicalNetwork(){
        val mode=AnubisNetworkPolicy.Mode.MOBILE
        assertTrue(AnubisNetworkPolicy.active(mode,AnubisNetworkPolicy.Network(AnubisNetworkPolicy.Transport.MOBILE),names))
        assertFalse(AnubisNetworkPolicy.active(mode,AnubisNetworkPolicy.Network(AnubisNetworkPolicy.Transport.WIFI,"Home"),names))
        assertFalse(AnubisNetworkPolicy.active(mode,AnubisNetworkPolicy.Network(AnubisNetworkPolicy.Transport.NONE),names))
    }
    @Test fun selectedWifiFailsClosedWhenSsidIsHiddenAndMatchesExactly(){
        val mode=AnubisNetworkPolicy.Mode.SELECTED_WIFI
        fun active(name:String?)=AnubisNetworkPolicy.active(mode,AnubisNetworkPolicy.Network(AnubisNetworkPolicy.Transport.WIFI,name),names)
        assertTrue(active("Home"));assertTrue(active("Work"))
        assertFalse(active(null));assertFalse(active("home"));assertFalse(active("Home-guest"));assertFalse(active("Home "))
        assertFalse(AnubisNetworkPolicy.active(mode,AnubisNetworkPolicy.Network(AnubisNetworkPolicy.Transport.MOBILE,"Home"),names))
    }
    @Test fun wifiAndMobileDoNotTreatOtherTransportsAsEquivalent(){
        for(mode in listOf(AnubisNetworkPolicy.Mode.WIFI,AnubisNetworkPolicy.Mode.MOBILE))
            assertFalse(AnubisNetworkPolicy.active(mode,AnubisNetworkPolicy.Network(AnubisNetworkPolicy.Transport.OTHER),names))
    }
    @Test fun missingLegacyPreferenceRetainsAlways(){
        assertEquals(AnubisNetworkPolicy.Mode.ALWAYS,AnubisNetworkPolicy.decode(null))
        assertEquals(AnubisNetworkPolicy.Mode.ALWAYS,AnubisNetworkPolicy.decode("unknown"))
    }
}
