package org.mcrf.client

import java.io.IOException
import java.net.InetAddress
import java.net.SocketTimeoutException
import org.junit.Assert.*
import org.junit.Test

class Ipv6DiagnosticsTest {
    @Test fun answersAndFamilySelectionDoNotPerformNameResolution() {
        val v4 = InetAddress.getByAddress(byteArrayOf(1, 1, 1, 1))
        val v6 = InetAddress.getByAddress(ByteArray(16).apply { this[15] = 1 })
        val addresses = listOf(v4, v6)
        assertEquals(Ipv6Diagnostics.Answers(1, 1), Ipv6Diagnostics.answers(addresses))
        assertEquals(listOf(v6), Ipv6Diagnostics.select(addresses, DiagnosticFamily.IPV6))
        assertEquals(listOf(v4), Ipv6Diagnostics.select(addresses, DiagnosticFamily.IPV4))
        assertEquals(addresses, Ipv6Diagnostics.select(addresses, DiagnosticFamily.AUTOMATIC))
    }
    @Test fun aaaaAndAutomaticSuccessCannotCertifyIpv6Https() {
        val request = DiagnosticRequest(ServiceTestCatalog.find("github-site")!!, DiagnosticPath.DIRECT, DiagnosticFamily.IPV6)
        val dnsOnly = DiagnosticResult.of(request, DiagnosticState.AVAILABLE).copy(evidence = listOf(
            DiagnosticEvidence(DiagnosticStage.DNS, DiagnosticState.AVAILABLE, ipv6Answers = 2)))
        assertEquals(Ipv6Diagnostics.Verdict.INCONCLUSIVE, Ipv6Diagnostics.verdict(dnsOnly))
        val https = dnsOnly.copy(evidence = dnsOnly.evidence + DiagnosticEvidence(DiagnosticStage.HTTP, DiagnosticState.AVAILABLE, httpStatus = 200))
        assertEquals(Ipv6Diagnostics.Verdict.REACHABLE, Ipv6Diagnostics.verdict(https))
        assertEquals(Ipv6Diagnostics.Verdict.NOT_MEASURED, Ipv6Diagnostics.verdict(https.copy(family = DiagnosticFamily.AUTOMATIC)))
    }

    @Test fun aStalledFirstAddressLeavesTimeForAWorkingAaaa() {
        val addresses = (1..3).map(::ipv6)
        val tried = mutableListOf<InetAddress>()
        val result = Ipv6Diagnostics.tryAddresses(addresses, DiagnosticCancellation(6000)) { address, child ->
            tried.add(address)
            if (address == addresses.first()) {
                assertTrue(child.remainingMs() in 1..2000)
                throw SocketTimeoutException()
            }
            200
        }
        assertEquals(200, result)
        assertEquals(addresses.take(2), tried)
    }

    @Test fun retriesAtMostFourDistinctAddressesAndStopsOnPathOrProxyAuthFailure() {
        val addresses = (1..6).map(::ipv6)
        val tried = mutableListOf<InetAddress>()
        assertThrows(IOException::class.java) {
            Ipv6Diagnostics.tryAddresses(listOf(addresses.first()) + addresses, DiagnosticCancellation(6000)) { address, _ ->
                tried.add(address)
                throw IOException()
            }
        }
        assertEquals(addresses.take(4), tried)
        for (error in listOf(DiagnosticsPathChanged(), DiagnosticProxyException(DiagnosticProxyFailure.AUTHENTICATION))) {
            tried.clear()
            assertSame(error, assertThrows(error.javaClass) {
                Ipv6Diagnostics.tryAddresses(addresses, DiagnosticCancellation(6000)) { address, _ ->
                    tried.add(address)
                    throw error
                }
            })
            assertEquals(addresses.take(1), tried)
        }
    }

    private fun ipv6(suffix: Int) = InetAddress.getByAddress(ByteArray(16).apply {
        this[0] = 0x20
        this[15] = suffix.toByte()
    })
}
