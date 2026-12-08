package org.mcrf.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionStartupProbeTest {
    @Test fun aFailedControlOriginDoesNotRejectWorkingOutbound() {
        for (failedProbeTime in listOf(0L, 1000L, 5000L)) {
            var clock = 0L
            var usedSecondary = false
            val requests = mutableListOf<Pair<String, Int>>()
            val result = ConnectionStartupProbe.measure(ConnectionStartupProbe.PRIMARY, 10_000, { clock }, { false }, { url, budget ->
                requests += url to budget
                if (requests.size == 1) {
                    clock += failedProbeTime
                    -1L
                } else 82L
            }) { usedSecondary = true }
            assertEquals(82L, result)
            assertEquals(listOf(ConnectionStartupProbe.PRIMARY to 5000,
                ConnectionStartupProbe.SECONDARY to (10_000 - failedProbeTime.toInt())), requests)
            assertTrue(usedSecondary)
        }
    }

    @Test fun testEndpointsAndSmallBudgetsNeverSwitchToThePublicBackup() {
        for ((url, budget) in listOf("http://127.0.0.1:1234" to 10_000, ConnectionStartupProbe.PRIMARY to 1500)) {
            val calls = mutableListOf<Pair<String, Int>>()
            val result = ConnectionStartupProbe.measure(url, budget, { 0L }, { false }, { endpoint, ms ->
                calls += endpoint to ms
                -1L
            })
            assertEquals(-1L, result)
            assertEquals(listOf(url to budget), calls)
        }
    }

    @Test fun successfulPrimaryAndCancelledGenerationNeverStartBackup() {
        for (cancelAfterFirst in listOf(false, true)) {
            var checked = false
            val result = ConnectionStartupProbe.measure(ConnectionStartupProbe.PRIMARY, 10_000, { 0L },
                { cancelAfterFirst && checked }, { url, _ ->
                    assertFalse(checked)
                    assertEquals(ConnectionStartupProbe.PRIMARY, url)
                    checked = true
                    42L
                })
            assertEquals(if (cancelAfterFirst) -1L else 42L, result)
        }
    }

    @Test fun expiryAndTwoFailuresAreNeverReportedAsSuccessful() {
        for (firstTakes in listOf(100L, 10_000L)) {
            var clock = 0L
            var calls = 0
            val result = ConnectionStartupProbe.measure(ConnectionStartupProbe.PRIMARY, 10_000, { clock }, { false }, { _, _ ->
                if (++calls == 1) clock += firstTakes
                -1L
            }) { error("No successful request") }
            assertEquals(-1L, result)
            assertEquals(if (firstTakes == 100L) 2 else 1, calls)
        }
    }
}
