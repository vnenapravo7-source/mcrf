package org.mcrf.client

import org.junit.Assert.assertEquals
import org.junit.Test

class LinkProbeHistoryTest {
    private val request=DiagnosticRequest(checkNotNull(ServiceTestCatalog.find("google-site")),DiagnosticPath.DIRECT)
    private fun result(state:DiagnosticState,issue:DiagnosticIssue=DiagnosticIssue.NONE)=
        DiagnosticResult.of(request,state,issue)

    @Test fun onlyCompletedChecksOnTheBoundPathAffectTheLossRate() {
        val history=LinkProbeHistory()
        history.record(10,result(DiagnosticState.AVAILABLE).copy(elapsedMs=46))
        history.record(20,result(DiagnosticState.ERROR,DiagnosticIssue.TIMEOUT))
        history.record(30,result(DiagnosticState.CANCELLED,DiagnosticIssue.CANCELLED))
        history.record(40,result(DiagnosticState.ERROR,DiagnosticIssue.PATH_CHANGED))
        history.record(50,result(DiagnosticState.ERROR,DiagnosticIssue.INTERNAL))
        history.record(60,result(DiagnosticState.UNAVAILABLE,DiagnosticIssue.NO_DIRECT_NETWORK))
        val retained=history.recent(60)
        assertEquals(listOf(LinkProbeHistory.Sample(10,false,46),LinkProbeHistory.Sample(20,true,null)),retained)
        assertEquals(50,LinkProbeHistory.percent(retained))
    }

    @Test fun theWindowDropsOldChecksAndRemainsBounded() {
        val history=LinkProbeHistory()
        repeat(70){history.record(it*15_000L,result(DiagnosticState.AVAILABLE))}
        assertEquals(60,history.recent(69*15_000L).size)
        assertEquals(emptyList<LinkProbeHistory.Sample>(),history.recent(70*15_000L+LinkProbeHistory.WINDOW_MS))
    }

    @Test fun returningToTheSameSessionKeepsHistoryAndNewRouteClearsIt() {
        val history=LinkProbeHistory()
        val route=StatisticsRoute(1,1,1,"fixture",DiagnosticPath.DIRECT)
        history.select(route)
        history.record(10,result(DiagnosticState.AVAILABLE))
        history.select(null)
        history.select(route)
        assertEquals(1,history.recent(10).size)
        history.select(route.copy(ownerId=2))
        assertEquals(0,history.recent(10).size)
    }
}
