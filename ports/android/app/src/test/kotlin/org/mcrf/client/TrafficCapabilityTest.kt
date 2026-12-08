package org.mcrf.client

import org.junit.Assert.*
import org.junit.Test

class TrafficCapabilityTest {
    @Test fun unsupportedConnectedCountersNeverLookLikeMeasuredZero() {
        val state=TrafficState.Snapshot(0,0,0,0,"WG",false,false)
        assertEquals("↓ —\n↑ —",TrafficState.homeSpeed(state,true))
        assertEquals("↓ —\n↑ —",TrafficState.homeTraffic(state,true))
        assertEquals("Счётчики трафика недоступны",TrafficState.notificationTraffic(state))
        assertEquals("↓ 0 Б\n↑ 0 Б",TrafficState.homeTraffic(state,false))
    }
    @Test fun ordinaryPendingCountersKeepExistingZeroPresentation() {
        val state=TrafficState.Snapshot(0,0,0,0,"pending",false)
        assertTrue(state.countersSupported)
        assertEquals("↓ 0 Б/с\n↑ 0 Б/с",TrafficState.homeSpeed(state,true))
        assertEquals("Трафик за подключение: —",TrafficState.notificationTraffic(state))
    }
    @Test fun capabilitySurvivesRenameAndStopButDoesNotDisableNextCore() {
        val before=TrafficState.current
        try {
            TrafficState.reset("WG",false)
            TrafficState.update(50,100,1000)
            assertFalse(TrafficState.current.available)
            assertEquals(0L,TrafficState.current.sent)
            TrafficState.server("renamed");TrafficState.stop()
            assertFalse(TrafficState.current.countersSupported)
            TrafficState.reset("sing-box")
            TrafficState.update(50,100,2000)
            assertTrue(TrafficState.current.countersSupported)
            assertTrue(TrafficState.current.available)
            assertEquals(50L,TrafficState.current.sent)
        } finally {TrafficState.reset("");TrafficState.current=before}
    }

    @Test fun rateHistoryCoversOnlyTheCurrentSessionAndItsLastFifteenMinutes() {
        val before=TrafficState.current
        try {
            TrafficState.reset("first")
            TrafficState.update(0,0,1_000)
            TrafficState.update(10,10,2_000)
            TrafficState.update(20,30,3_000)
            assertEquals(listOf(1_000L,3_000L),TrafficState.rateHistory().map {it.at})

            TrafficState.handover("second")
            TrafficState.update(1,2,5_000)
            assertEquals(listOf(1_000L,3_000L,5_000L),TrafficState.rateHistory().map {it.at})

            val latest=3_000+TrafficState.RATE_WINDOW_MS
            TrafficState.update(1,2,latest)
            val remaining=listOf(3_000L,5_000L,latest)
            assertEquals(remaining,TrafficState.rateHistory().map {it.at})
            TrafficState.stop()
            assertEquals(remaining,TrafficState.rateHistory().map {it.at})
            TrafficState.reset("next session")
            assertTrue(TrafficState.rateHistory().isEmpty())
        } finally {TrafficState.reset("");TrafficState.current=before}
    }
}
