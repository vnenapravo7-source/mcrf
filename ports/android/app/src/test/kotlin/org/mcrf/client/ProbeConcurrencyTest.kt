package org.mcrf.client

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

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
    @Test fun steerBudgetMatchesFreshWorkerWavesAndLegacySerialMode() {
        val width = ProbeConcurrency.STEER
        assertEquals(8, width)
        assertEquals(0L, ProbeConcurrency.steerBudgetMillis(0, true))
        assertEquals(45_000L, ProbeConcurrency.steerBudgetMillis(width, true))
        assertEquals(90_000L, ProbeConcurrency.steerBudgetMillis(width + 1, true))
        assertEquals(45_000L * 32, ProbeConcurrency.steerBudgetMillis(256, true))
        assertEquals(45_000L * 256, ProbeConcurrency.steerBudgetMillis(256, false))
        assertEquals(45_000L * Int.MAX_VALUE, ProbeConcurrency.steerBudgetMillis(Int.MAX_VALUE, false))
        assertThrows(IllegalArgumentException::class.java) { ProbeConcurrency.steerBudgetMillis(-1, true) }
    }
    @Test fun steerSlotsOverlapAndRetireBeforeReuse() {
        val width = ProbeConcurrency.steerWorkers(true)
        val pool = Executors.newFixedThreadPool(width + 1)
        val firstWave = CyclicBarrier(width)
        val active = ConcurrentHashMap.newKeySet<Int>()
        val seen = ConcurrentHashMap.newKeySet<Int>()
        val items = (0 until width * 3 + 1).toList()
        try {
            ProbeConcurrency.runQueue(pool, items, width, { false }) { slot, item ->
                check(slot in 0 until width && active.add(slot))
                try {
                    check(seen.add(item))
                    if (item < width) firstWave.await(5, TimeUnit.SECONDS)
                } finally { active.remove(slot) }
            }
            assertEquals(items.toSet(), seen)
            assertTrue(active.isEmpty())
        } finally { pool.shutdownNow() }
    }

    @Test fun cancellationDrainsOnlyTheInFlightWave() {
        for (parallel in listOf(false, true)) {
            val width = ProbeConcurrency.steerWorkers(parallel)
            val pool = Executors.newFixedThreadPool(width)
            val stop = AtomicBoolean()
            val allStarted = CyclicBarrier(width) { stop.set(true) }
            val retired = ConcurrentHashMap.newKeySet<Int>()
            try {
                ProbeConcurrency.runQueue(pool, (0 until 40).toList(), width, stop::get) { _, item ->
                    try { allStarted.await(5, TimeUnit.SECONDS) }
                    finally { retired.add(item) }
                }
                assertEquals((0 until width).toSet(), retired)
            } finally { pool.shutdownNow() }
        }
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
