package org.mcrf.client

import org.junit.Assert.*
import org.junit.Test

class AnubisSelectionPolicyTest {
    @Test fun mixedSelectionKeepsEligibleAndReasons(){
        val input=linkedSetOf("bank","keyboard","store","vpnOnly")
        val reasons=mapOf("keyboard" to "system component", "vpnOnly" to "conflicting rule")
        val split=AnubisSelectionPolicy.split(input,reasons::get)
        assertEquals(setOf("bank","store"),split.eligible)
        assertEquals(reasons,split.blocked)
        assertEquals(input,split.eligible+split.blocked.keys)
        assertEquals(4,input.size)
    }
    @Test fun whollyProtectedIsNotReportedAsImported(){
        val split=AnubisSelectionPolicy.split(setOf("keyboard")){"protected"}
        assertTrue(split.eligible.isEmpty())
        assertEquals(mapOf("keyboard" to "protected"),split.blocked)
    }
    @Test fun eligibleAndEmptySelections(){
        assertEquals(setOf("one","two"),AnubisSelectionPolicy.split(setOf("one","two")){null}.eligible)
        assertTrue(AnubisSelectionPolicy.split(emptySet()){error("must not evaluate")}.blocked.isEmpty())
    }
    @Test fun failureToCheckPermissionDoesNotBecomeEligible(){
        val split=AnubisSelectionPolicy.split(setOf("bank","unknown")){if(it=="unknown")"permission check failed" else null}
        assertEquals(setOf("bank"),split.eligible)
        assertEquals(setOf("unknown"),split.blocked.keys)
    }
}
