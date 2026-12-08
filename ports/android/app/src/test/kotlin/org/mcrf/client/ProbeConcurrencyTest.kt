package org.mcrf.client

import org.junit.Assert.*
import org.junit.Test

class ProbeConcurrencyTest {
    @Test fun liveConnectionControlBudgetStaysIndependent(){
        assertEquals(4,ProbeConcurrency.controls(false));assertEquals(28,ProbeConcurrency.controls(true))
        assertTrue(ProbeConcurrency.ORDINARY<32) // verified sing-box command-client limit
    }
    @Test fun batchDeadlineMatchesParallelismWithoutOverflow(){
        assertEquals(0,ProbeConcurrency.budgetMillis(0));assertEquals(14000,ProbeConcurrency.budgetMillis(28))
        assertEquals(28000,ProbeConcurrency.budgetMillis(29));assertEquals(84000,ProbeConcurrency.budgetMillis(150))
        assertTrue(ProbeConcurrency.budgetMillis(1)>ProbeConcurrency.NATIVE_HEALTH_MILLIS+ProbeConcurrency.HEALTH_REPLY_MARGIN_MILLIS)
        assertTrue(ProbeConcurrency.budgetMillis(Int.MAX_VALUE)>0)
    }
    @Test fun independentCarrierBudgetUsesFourWorkersEvenInMixedBatches(){
        assertEquals(0,ProbeConcurrency.carrierBudgetMillis(0))
        assertEquals(90000,ProbeConcurrency.carrierBudgetMillis(1))
        assertEquals(90000,ProbeConcurrency.carrierBudgetMillis(4))
        assertEquals(180000,ProbeConcurrency.carrierBudgetMillis(5))
    }
    @Test fun pairingMessagesNeverAskForNewCodeAfterTheHelperStage(){
        assertTrue(AnubisPairingStage.PAIRING.progress.contains("код"))
        assertTrue(AnubisPairingStage.HELPER.failure.contains("без нового кода"))
        assertFalse(AnubisPairingStage.CONNECTING.failure.contains("новое окно"))
        val failure=AnubisPairingFailure(AnubisPairingStage.HELPER,java.io.IOException("sensitive-test-payload"))
        assertFalse(failure.message!!.contains("sensitive"))
    }
}
