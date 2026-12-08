package org.mcrf.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.mcrf.engine.spi.v1.Engine

class WorkerPreparedStartTest {
    @Test fun consumesOnlyTheExactTokenAndModeOnce() {
        val retained = WorkerPreparedStart<String>()
        retained.put("input", Engine.Mode.VPN, "payload")
        assertEquals("payload", retained.take("input", Engine.Mode.VPN))
        assertNull(retained.take("input", Engine.Mode.VPN))

        retained.put("input", Engine.Mode.VPN, "payload")
        assertNull(retained.take("input", Engine.Mode.PROXY))
        assertNull(retained.take("input", Engine.Mode.VPN))

        retained.put("input", Engine.Mode.VPN, "payload")
        assertNull(retained.take("different", Engine.Mode.VPN))
        assertNull(retained.take("input", Engine.Mode.VPN))
    }

    @Test fun ordinaryStartClearsAndShutdownPreventsLateRetention() {
        val retained = WorkerPreparedStart<String>()
        retained.put("input", Engine.Mode.PROXY, "payload")
        retained.clear()
        assertNull(retained.take("input", Engine.Mode.PROXY))

        retained.put("input", Engine.Mode.PROXY, "payload")
        retained.close()
        assertNull(retained.take("input", Engine.Mode.PROXY))
        retained.put("late", Engine.Mode.PROXY, "late payload")
        assertNull(retained.take("late", Engine.Mode.PROXY))
    }

    @Test fun eachWorkerRetainsOnlyItsOwnLatestInput() {
        val first = WorkerPreparedStart<String>()
        val second = WorkerPreparedStart<String>()
        first.put("old", Engine.Mode.VPN, "old payload")
        first.put("new", Engine.Mode.VPN, "new payload")
        assertNull(second.take("new", Engine.Mode.VPN))
        assertEquals("new payload", first.take("new", Engine.Mode.VPN))
        assertNull(first.take("old", Engine.Mode.VPN))
    }
}
