package org.mcrf.client

import java.net.InetAddress
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfigShareLanTest {
    @Test fun acceptsOnlyPrivatePeersOnTheLocalSubnet() {
        val source = ip("192.168.4.31")
        assertTrue(ConfigShareLan.isOnLink(source, 26, ip("192.168.4.62")))
        assertFalse(ConfigShareLan.isOnLink(source, 26, ip("192.168.4.70")))
        assertFalse(ConfigShareLan.isOnLink(source, 26, ip("192.168.4.0")))
        assertFalse(ConfigShareLan.isOnLink(source, 26, ip("192.168.4.63")))
        assertFalse(ConfigShareLan.isOnLink(source, 26, source))
        assertFalse(ConfigShareLan.isOnLink(source, 26, ip("127.0.0.1")))
        assertFalse(ConfigShareLan.isOnLink(source, 26, ip("2001:db8::8")))
        assertFalse(ConfigShareLan.isOnLink(ip("8.8.8.8"), 24, ip("8.8.8.9")))
    }

    @Test fun handlesTwoHostPrefixAndRejectsAnAddressWithoutAnOnLinkPeer() {
        val source = ip("10.0.0.10")
        val peer = ip("10.0.0.11")
        assertTrue(ConfigShareLan.isOnLink(source, 31, peer))
        assertFalse(ConfigShareLan.isOnLink(source, 32, peer))
        assertFalse(ConfigShareLan.isOnLink(source, 0, peer))
    }

    private fun ip(value: String) = InetAddress.getByName(value)
}
