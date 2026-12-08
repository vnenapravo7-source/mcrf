package org.mcrf.client

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VpnLinkHandoverTest {
    @Test fun previousTunCannotConfirmTheNewSession() {
        val previous=mapOf(42L to "tun0")
        assertFalse(VpnLinkHandover.fresh(previous,42L,"tun0"))
        assertTrue(VpnLinkHandover.fresh(previous,42L,"tun1"))
        assertTrue(VpnLinkHandover.fresh(previous,43L,"tun0"))
        assertFalse(VpnLinkHandover.fresh(previous,43L,null))
        assertFalse(VpnLinkHandover.fresh(mapOf(42L to null),42L,"tun1"))
    }

    @Test fun xrayProbeWaitsUntilTheNewLinkIsTheAppsDefaultNetwork() {
        val previous = mapOf(42L to "tun0")
        assertFalse(VpnLinkHandover.readyForProbe(previous, 43L, null, "tun1"))
        assertFalse(VpnLinkHandover.readyForProbe(previous, 43L, 42L, "tun1"))
        assertFalse(VpnLinkHandover.readyForProbe(previous, 43L, 44L, "tun1"))
        assertFalse(VpnLinkHandover.readyForProbe(previous, 42L, 42L, "tun0"))
        assertTrue(VpnLinkHandover.readyForProbe(previous, 43L, 43L, "tun1"))
    }
}
