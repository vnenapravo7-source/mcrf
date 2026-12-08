package org.mcrf.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class GuardTlsObservationTest {
    private val session = LiveConnectionSession(owner = 1, epoch = 2, generation = 3)
    private val scope = GuardTlsObservation.Scope("test", session)
    private val request = GuardTlsObservation.Request(UUID.randomUUID(), scope, startedAtMs = 100)

    @Test
    fun acceptsDeclaredFindingsOnlyForTheCurrentObservation() {
        for (finding in GuardTlsObservation.Finding.entries) {
            assertEquals(
                GuardTlsObservation.Report(finding, 2),
                GuardTlsObservation.read("MCRF-TLS1 ${request.id} $finding 2", request, scope, 102),
            )
        }
    }

    @Test
    fun rejectsChangedProfileAndSessionExpiry() {
        val declaration = "MCRF-TLS1 ${request.id} OUTER_ONLY 1"
        assertNull(GuardTlsObservation.read(declaration, request, scope.copy(profileId = "other"), 101))
        assertNull(GuardTlsObservation.read(declaration, request, scope.copy(session = session.copy(generation = 4)), 101))
        assertNull(GuardTlsObservation.read(declaration, request, null, 101))
        assertNull(GuardTlsObservation.read(declaration, request, scope, 99))
        assertNull(GuardTlsObservation.read(declaration, request, scope, 900_101))
    }

    @Test
    fun showsMissingThenCurrentAndExpiresAtTheRequestDeadline() {
        val latest = GuardTlsObservation.Latest()
        assertEquals(GuardTlsObservation.Status.Missing, latest.status(scope, 100))
        assertTrue(latest.accept("MCRF-TLS1 ${request.id} OUTER_ONLY 2", request, scope, 102))
        val result = GuardTlsObservation.Status.Current(
            GuardTlsObservation.Report(GuardTlsObservation.Finding.OUTER_ONLY, 2),
        )
        assertEquals(result, latest.status(scope, 900_100))
        assertEquals(GuardTlsObservation.Status.Stale, latest.status(scope, 900_101))
    }

    @Test
    fun invalidatesOnDisconnectOrSessionChangeAndAcceptsAReplacement() {
        val newScope = scope.copy(session = session.copy(generation = 4))
        for (nextScope in listOf(null, newScope, scope.copy(profileId = "other"))) {
            val latest = GuardTlsObservation.Latest()
            val declaration = "MCRF-TLS1 ${request.id} INNER_VISIBLE 1"
            assertTrue(latest.accept(declaration, request, scope, 110))
            assertFalse(latest.accept(declaration, request, nextScope, 112))
            assertEquals(GuardTlsObservation.Status.Stale, latest.status(nextScope, 112))
            assertEquals(GuardTlsObservation.Status.Stale, latest.status(scope, 113))
            val replacement = GuardTlsObservation.Request(UUID.randomUUID(), newScope, 114)
            assertTrue(latest.accept("MCRF-TLS1 ${replacement.id} INCONCLUSIVE 3", replacement, newScope, 120))
            assertEquals(
                GuardTlsObservation.Status.Current(
                    GuardTlsObservation.Report(GuardTlsObservation.Finding.INCONCLUSIVE, 3),
                ),
                latest.status(newScope, 121),
            )
        }
    }

    @Test
    fun rejectsUnmatchedCodesAndContentOtherThanTheBoundedSummary() {
        val expected = "MCRF-TLS1 ${request.id}"
        val rejected = listOf(
            "MCRF-TLS1 ${UUID.randomUUID()} OUTER_ONLY 1",
            "$expected OUTER_ONLY 0",
            "$expected OUTER_ONLY 1000",
            "$expected HTTPS_OK 1",
            "$expected OUTER_ONLY 1 packet-data",
            "$expected OUTER_ONLY 1\n$expected INNER_VISIBLE 1",
            " ".repeat(101),
        )
        for (declaration in rejected) {
            assertNull(GuardTlsObservation.read(declaration, request, scope, 102))
        }
    }
}
