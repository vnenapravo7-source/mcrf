package org.mcrf.client

import org.junit.Assert.*
import org.junit.Test

class AnubisRestoreSessionTest {
    private val pending = AnubisRestoreSession("request", "target.app", "server")

    @Test
    fun restorationRequiresTheMatchingStopAndOpenedTarget() {
        assertNull(pending.stoppedBy(null))
        assertNull(pending.stoppedBy("previous"))
        assertSame(pending, pending.openedTarget("target.app"))
        val stopped = requireNotNull(pending.stoppedBy("request"))
        assertSame(stopped, stopped.openedTarget("other.app"))
        assertFalse(stopped.observesWindow(isActivity = true, isHome = false))
    }

    @Test
    fun returningToAnActivityOrTheLauncherCanRestoreTheSavedServer() {
        val armed = requireNotNull(pending.stoppedBy("request")).openedTarget("target.app")
        assertTrue(armed.observesWindow(isActivity = true, isHome = false))
        assertTrue(armed.observesWindow(isActivity = false, isHome = true))
        assertFalse(armed.observesWindow(isActivity = false, isHome = false))
        assertEquals("server", armed.server)
    }
}
