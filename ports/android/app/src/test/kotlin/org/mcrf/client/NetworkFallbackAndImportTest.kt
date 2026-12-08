package org.mcrf.client

import java.net.InetAddress
import org.junit.Assert.*
import org.junit.Test

class NetworkFallbackAndImportTest {
    @Test fun physicalSelectionKeepsActiveUsableNetworkAndFallsBackWhenSuspended() {
        val states = listOf(false, true).flatMap { suspended ->
            listOf(false, true).map { validated -> suspended to validated }
        }
        var checked = 0
        for (cell in states) for (wifi in states) for (ethernet in states) {
            val input = linkedMapOf(
                "cell" to PhysicalNetworkSelection.Candidate(cell.first, cell.second, 0),
                "Wi-Fi" to PhysicalNetworkSelection.Candidate(wifi.first, wifi.second, 10),
                "Ethernet" to PhysicalNetworkSelection.Candidate(ethernet.first, ethernet.second, 20)
            )
            for (active in listOf("cell", "Wi-Fi", "Ethernet", "VPN", null)) {
                val selected = requireNotNull(PhysicalNetworkSelection.choose(active, input))
                val choice = input.getValue(selected)
                val hasUsable = input.values.any { !it.suspended }
                if (hasUsable) assertFalse(choice.suspended)
                assertEquals(selected.takeIf { hasUsable },
                    PhysicalNetworkSelection.choose(active, input, allowSuspended = false))
                if (active != null && active in input && (!input.getValue(active).suspended || !hasUsable)) {
                    assertEquals(active, selected)
                } else {
                    val eligible = input.values.filter { it.suspended == choice.suspended }
                    if (eligible.any { it.validated }) assertTrue(choice.validated)
                    val bestTransport = eligible.filter { it.validated == choice.validated }.maxOf { it.transportPriority }
                    assertEquals(bestTransport, choice.transportPriority)
                }
                checked++
            }
        }
        assertEquals(320, checked)
        assertNull(PhysicalNetworkSelection.choose("VPN", emptyMap()))
    }

    @Test fun splitGlobalRoutesCountButLocalAndNat64OnlyRoutesDoNot() {
        val samples = listOf(
            Triple("::",0,true), Triple("::",2,true), Triple("::",3,false),
            Triple("2000::",3,true), Triple("2001:db8:5::",48,true), Triple("3fff::",128,true),
            Triple("4000::",3,false), Triple("fe80::",64,false), Triple("fd00::",8,false),
            Triple("64:ff9b::",96,false), Triple("192.0.2.0",0,false), Triple("::ffff:192.0.2.0",96,false)
        )
        for ((address, prefix, expected) in samples) {
            assertEquals("$address/$prefix", expected, DirectDnsFamily.canRouteGlobalIpv6(InetAddress.getByName(address), prefix))
        }
    }

    @Test fun hysteria2ImportPreservesMultiplePortsAndCredentials() {
        for (scheme in listOf("hysteria2", "hy2")) {
            for ((authority, expectedHost) in listOf("owned.invalid" to "owned.invalid", "192.0.2.1" to "192.0.2.1", "[2001:db8::1]" to "2001:db8::1")) {
                val entry = ServerImport.read("$scheme://user:pass%40word@$authority:1234,5000-6000,65535/?sni=tls.invalid#Test%20HY2").single()
                val outbound = requireNotNull(entry.outbound)
                assertEquals("Test HY2", entry.name)
                assertEquals("hysteria2", entry.protocol)
                assertEquals(expectedHost, outbound.getString("server"))
                assertEquals("user:pass@word", outbound.getString("password"))
                assertEquals("tls.invalid", outbound.getJSONObject("tls").getString("server_name"))
                assertFalse(outbound.has("server_port"))
                assertEquals("[\"1234:1234\",\"5000:6000\",\"65535:65535\"]", outbound.getJSONArray("server_ports").toString())
                val range = requireNotNull(ServerImport.read("$scheme://test@$authority:5000-6000").single().outbound)
                assertEquals("5000:6000", range.getJSONArray("server_ports").getString(0))
                val legacy = requireNotNull(ServerImport.read("$scheme://test@$authority").single().outbound)
                assertEquals(443, legacy.getInt("server_port"))
                assertFalse(legacy.has("server_ports"))
            }
        }
    }

    @Test fun overlappingPortRangesNeverAmplifyEngineAllocation() {
        val repeated = List(1200) { "1-65535" }.joinToString(",")
        val entry = ServerImport.read("hy2://fixture@owned.invalid:5000,$repeated").single()
        assertEquals(5000, entry.port)
        val outbound = requireNotNull(entry.outbound)
        assertEquals("[\"1:65535\"]", outbound.getJSONArray("server_ports").toString())
    }

    @Test fun portsDoNotFallBackToAnUnrequestedDefault() {
        for (bad in listOf("0","1-0","0-100","5-1","1-65536","1,65536","1,","1--2","1,,2")) {
            assertTrue(bad, runCatching { ServerImport.read("hy2://test@owned.invalid:$bad").single() }.isFailure)
        }
        for (prefix in listOf("socks5://","https://","trojan://fixture@","ssh://fixture@")) {
            assertTrue(prefix, runCatching { ServerImport.read(prefix + "owned.invalid:0").single() }.isFailure)
        }
    }
}
