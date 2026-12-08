package org.mcrf.client

import org.junit.Assert.*
import org.junit.Test

class PrimaryFallbackPolicyTest {
    @Test fun idleChecksRespectTheFirstCheckAndRecheckBoundaries() {
        assertFalse(PrimaryFallbackPolicy.idleCheckDue(1_999, 0, null, false))
        assertTrue(PrimaryFallbackPolicy.idleCheckDue(2_000, 0, null, false))
        assertFalse(PrimaryFallbackPolicy.idleCheckDue(6_999, 0, 2_000, false))
        assertTrue(PrimaryFallbackPolicy.idleCheckDue(7_000, 0, 2_000, false))
        assertFalse(PrimaryFallbackPolicy.idleCheckDue(7_000, 6_000, 2_000, false))
        assertFalse(PrimaryFallbackPolicy.idleCheckDue(2_999, 0, null, true))
        assertTrue(PrimaryFallbackPolicy.idleCheckDue(3_000, 0, null, true))
    }

    @Test fun existingPreferencesKeepLegacyPairWithoutEnrollingXray() {
        assertEquals(listOf("singbox","steer"),PrimaryFallbackPolicy.order("singbox",""))
        assertEquals(listOf("steer","singbox"),PrimaryFallbackPolicy.order("steer","wrong"))
        assertEquals(listOf("xray-primary"),PrimaryFallbackPolicy.order("xray-primary","singbox,singbox"))
    }

    @Test fun explicitOrderSupportsEitherReserveOrBothWithoutRepeatingPrimary() {
        assertEquals(listOf("singbox","xray-primary"),PrimaryFallbackPolicy.order("singbox","xray-primary"))
        assertEquals(listOf("steer","xray-primary","singbox"),PrimaryFallbackPolicy.order("steer","xray-primary,singbox"))
        assertEquals(listOf("xray-primary","steer","singbox"),PrimaryFallbackPolicy.order("xray-primary","steer,singbox"))
        assertEquals(listOf("xray-primary","singbox"),PrimaryFallbackPolicy.order("xray-primary","xray-primary,singbox"))
    }

    @Test fun explicitNoReserveOverridesLegacyDefaultsForEveryPrimary() {
        for(core in ClientPrimaryCorePolicy.Core.values()) {
            assertEquals(listOf(core.id),PrimaryFallbackPolicy.order(core.id,PrimaryFallbackPolicy.NO_RESERVE))
        }
    }

    @Test fun xrayIdentityFailureAndRetiredStartCannotSwitchToAnotherEngine() {
        for(code in listOf("XRAY_PRIMARY_APK_HASH","XRAY_PRIMARY_INSTALLED_RECEIPT",
            "XRAY_PRIMARY_EXTRACTED_LIBRARY_HASH","RECOVERY_ENGINE_IDENTITY_CHANGED","XRAY_START_RETIRED","XRAY_VPN_NETWORK_REQUIRED")) {
            assertFalse(PrimaryFallbackPolicy.canRetryFailure(IllegalStateException(code)))
        }
        assertTrue(PrimaryFallbackPolicy.canRetryFailure(IllegalStateException("PRIMARY_CORE_EXITED_BEFORE_RUNNING")))
    }

    @Test fun replacementStartsOnlyAfterRetirementAndCancellationCheck() {
        val order=mutableListOf<String>()
        val result=PrimaryFallbackPolicy.handover({order+="retire"},{order+="check";false},{order+="start";42})
        assertEquals(42,result)
        assertEquals(listOf("retire","check","start"),order)
    }
    @Test fun pendingRetirementNeverStartsReplacement() {
        var started=false
        val original=IllegalStateException("owned retirement pending")
        val actual=assertThrows(IllegalStateException::class.java) {
            PrimaryFallbackPolicy.handover({throw original},{false},{started=true})
        }
        assertSame(original,actual);assertFalse(started)
    }
    @Test fun cancellationDuringRetirementPreventsReplacement() {
        var cancelled=false;var started=false
        assertThrows(IllegalStateException::class.java) {
            PrimaryFallbackPolicy.handover({cancelled=true},{cancelled},{started=true})
        }
        assertFalse(started)
    }
    @Test fun replacementFailureIsNotRetriedOrHidden() {
        var starts=0;var retires=0
        val original=IllegalArgumentException("incompatible settings")
        val actual=assertThrows(IllegalArgumentException::class.java) {
            PrimaryFallbackPolicy.handover({retires++},{false},{starts++;throw original})
        }
        assertSame(original,actual);assertEquals(1,starts);assertEquals(1,retires)
    }
    @Test fun explicitOptInSelectsOtherCoreOnly() {
        assertEquals("singbox",PrimaryFallbackPolicy.alternate("steer",true,false,false,false,false))
        assertEquals("steer",PrimaryFallbackPolicy.alternate("singbox",true,false,false,false,false))
    }
    @Test fun noRetryWithoutConsentOrAfterCancellation() {
        assertNull(PrimaryFallbackPolicy.alternate("steer",false,false,false,false,false))
        assertNull(PrimaryFallbackPolicy.alternate("steer",true,false,false,true,false))
        assertNull(PrimaryFallbackPolicy.alternate("steer",true,false,false,false,true))
    }
    @Test fun wireGuardAndFixturesNeverFallback() {
        for(primary in listOf("singbox","steer")) {
            assertNull(PrimaryFallbackPolicy.alternate(primary,true,true,false,false,false))
            assertNull(PrimaryFallbackPolicy.alternate(primary,true,false,true,false,false))
        }
    }

    @Test fun threeCandidatesFollowSessionOrderAndStopAfterExhaustion() {
        val order = listOf("steer", "xray-primary", "singbox")
        fun next(attempted: List<String>) =
            PrimaryFallbackPolicy.next(order, attempted, enabled = true, wireGuard = false, fixture = false, cancelled = false)

        assertEquals("xray-primary", next(order.take(1)))
        assertEquals("singbox", next(order.take(2)))
        assertNull(next(order))
    }

    @Test fun rejectsDuplicateCandidatesAndOutOfOrderAttempts() {
        val order = listOf("singbox", "steer", "xray-primary")
        fun next(candidates: List<String>, attempted: List<String>) =
            PrimaryFallbackPolicy.next(candidates, attempted, enabled = true, wireGuard = false, fixture = false, cancelled = false)

        assertThrows(IllegalArgumentException::class.java) { next(listOf("singbox", "steer", "singbox"), order.take(1)) }
        assertThrows(IllegalArgumentException::class.java) { next(listOf("singbox", "xray"), order.take(1)) }
        assertThrows(IllegalArgumentException::class.java) { next(order, listOf("singbox", "xray-primary")) }
        assertThrows(IllegalArgumentException::class.java) { next(order, order + "steer") }
        assertNull(next(order.take(1), order.take(1)))
    }
}
