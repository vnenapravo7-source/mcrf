package org.mcrf.client

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class TrafficStartupDiagnosticsTest {
    private fun await(latch:CountDownLatch) {assertTrue("diagnostic worker completion",latch.await(5,TimeUnit.SECONDS))}
    @Test fun twoFailuresOnTheBoundVpnRequestFallbackOnce() {
        for(vpnOnly in listOf(false,true)) {
            val calls=CopyOnWriteArrayList<String>()
            val bothStarted=CountDownLatch(2)
            val fallback=CountDownLatch(1)
            val probe=ServiceProbe {request,_->
                calls.add(request.target.id)
                bothStarted.countDown()
                await(bothStarted)
                DiagnosticResult(request.target.id,request.path,request.family,DiagnosticState.ERROR,DiagnosticIssue.TIMEOUT,
                    evidence=listOf(DiagnosticEvidence(DiagnosticStage.CONNECT,DiagnosticState.ERROR,DiagnosticIssue.TIMEOUT)))
            }
            TrafficStartupDiagnostics({true},{if(vpnOnly)fail("periodic probe must be quiet")},null,{null},0,
                systemVpn={probe},onVpnTrafficFailure={fallback.countDown()},vpnOnly=vpnOnly).use {await(fallback)}
            assertEquals(listOf("cloudflare-site","google-site"),calls.sorted())
        }
    }

    @Test fun anAnswerCancelsTheOtherProbeWithoutSwitching() {
        val started = CountDownLatch(1)
        val released = CountDownLatch(1)
        val fallback = CountDownLatch(1)
        val probe = ServiceProbe { request, token ->
            if (request.target.id == "google-site") {
                token.attach(AutoCloseable { released.countDown() })
                started.countDown()
                await(released)
                token.check()
            } else await(started)
            DiagnosticResult.of(request, DiagnosticState.AVAILABLE)
        }
        TrafficStartupDiagnostics({ true }, { fail("periodic probe must be quiet") }, null, { null }, 0,
            systemVpn = { probe }, onVpnTrafficFailure = { fallback.countDown() }, vpnOnly = true).use {
            await(released)
        }
        assertEquals(1L, fallback.count)
    }
    @Test fun fallbackRequiresNetworkFailuresAndEvidenceOnBothControlSites() {
        fun result(id:String, issue:DiagnosticIssue, stage:DiagnosticStage?, state:DiagnosticState=DiagnosticState.ERROR) =
            DiagnosticResult(id,DiagnosticPath.DIRECT,DiagnosticFamily.AUTOMATIC,state,issue,
                evidence=listOfNotNull(stage?.let { DiagnosticEvidence(it,state,issue) }))
        val dns=result("google-site",DiagnosticIssue.DNS_FAILED,DiagnosticStage.DNS)
        val connect=result("cloudflare-site",DiagnosticIssue.CONNECT_FAILED,DiagnosticStage.CONNECT)
        assertTrue(PrimaryFallbackPolicy.failedVpnTraffic(listOf(dns,connect)))
        assertFalse(PrimaryFallbackPolicy.failedVpnTraffic(listOf(dns,dns)))
        assertFalse(PrimaryFallbackPolicy.failedVpnTraffic(listOf(dns,result("cloudflare-site",DiagnosticIssue.TIMEOUT,null))))
        for(issue in listOf(DiagnosticIssue.TLS_FAILED,DiagnosticIssue.HTTP_REJECTED,DiagnosticIssue.PATH_CHANGED)) {
            assertFalse(PrimaryFallbackPolicy.failedVpnTraffic(listOf(dns,result("cloudflare-site",issue,DiagnosticStage.TLS))))
        }
        assertFalse(PrimaryFallbackPolicy.failedVpnTraffic(listOf(dns,result("cloudflare-site",DiagnosticIssue.NONE,DiagnosticStage.HTTP,DiagnosticState.AVAILABLE))))
    }
    @Test fun failedNativeControlRetriesAnotherHostAndExplainsLegacyWithoutDirectFallback() {
        val urls=CopyOnWriteArrayList<String>();val lines=CopyOnWriteArrayList<String>();val done=CountDownLatch(1)
        TrafficStartupDiagnostics({true},{lines.add(it)}, {url,timeout->
            assertTrue(timeout in 1..5000);urls.add(url)
            TrafficProbeOutcome(if(urls.size==1)"DNS" else "LEGACY")
        },{done.countDown();null},0).use {
            await(done)
        }
        assertEquals(2,urls.size);assertNotEquals(urls[0],urls[1])
        assertTrue(lines.any {it.contains("ошибка DNS")})
        assertTrue(lines.any {it.contains("не передаёт категорию")})
        assertFalse(lines.any {it.contains("успех")})
    }
    @Test fun nativeSuccessStopsRetriesButDoesNotClaimTunOrSelectedServerProof() {
        val lines=CopyOnWriteArrayList<String>();val done=CountDownLatch(1);var attempts=0
        TrafficStartupDiagnostics({true},{lines.add(it)}, {_,_->attempts++;TrafficProbeOutcome("OK",45)}, {done.countDown();null},0).use {await(done)}
        assertEquals(1,attempts)
        assertTrue(lines.any {it.contains("45 мс")})
        assertTrue(lines.any {it.contains("не проверка входа TUN")})
    }
    @Test fun proxyChecksUseOnlyCurrentMcrfAndPreserveTlsFailureStage() {
        val lines=CopyOnWriteArrayList<String>();val done=CountDownLatch(1);val paths=CopyOnWriteArrayList<DiagnosticPath>()
        val probe=ServiceProbe {request,_->
            paths.add(request.path)
            DiagnosticResult(request.target.id,request.path,request.family,DiagnosticState.ERROR,DiagnosticIssue.TLS_FAILED,
                evidence=listOf(DiagnosticEvidence(DiagnosticStage.TLS,DiagnosticState.ERROR,DiagnosticIssue.TLS_FAILED)))
        }
        TrafficStartupDiagnostics({true},{line->lines.add(line);if(line.contains("cloudflare-site"))done.countDown()},null,{probe},0).use {await(done)}
        assertEquals(listOf(DiagnosticPath.CURRENT_MCRF,DiagnosticPath.CURRENT_MCRF),paths)
        assertTrue(lines.any {it.contains("TLS=ERROR/TLS_FAILED")})
        assertFalse(lines.any {it.contains("успех")})
    }
    @Test fun missingPublicListenerCanStillPinpointTheSelectedCarrier() {
        val lines=CopyOnWriteArrayList<String>()
        val done=CountDownLatch(1)
        TrafficStartupDiagnostics({true},{line->
            lines.add(line)
            if(line.contains("SOCKS транспорта"))done.countDown()
        },null,{null},0,carrier={timeout->
            assertTrue(timeout in 1..4000)
            "контроль не прошёл · сбой TLS"
        }).use {await(done)}
        assertTrue(lines.any {it.contains("контроль не прошёл · сбой TLS")})
    }

    @Test fun bsHttpsByIpAfterVpnDnsFailureReportsTheTwoResultsSeparately() {
        val lines=CopyOnWriteArrayList<String>()
        val done=CountDownLatch(1)
        val vpn=ServiceProbe {request,_->
            DiagnosticResult(request.target.id,request.path,request.family,DiagnosticState.ERROR,DiagnosticIssue.DNS_FAILED,
                evidence=listOf(DiagnosticEvidence(DiagnosticStage.DNS,DiagnosticState.ERROR,DiagnosticIssue.DNS_FAILED)))
        }
        TrafficStartupDiagnostics({true},{lines.add(it)},null,{done.countDown();null},0,systemVpn={vpn},
            nativeCarrierCheck={timeout->assertTrue(timeout in 1..4000);210L}).use {await(done)}
        assertTrue(lines.any {it.contains("DNS=ERROR/DNS_FAILED")})
        assertTrue(lines.any {it.contains("HTTPS по IP ответил за 210 мс")})
        assertFalse(lines.any {it.contains("системный VPN передал HTTPS-запрос")})
    }

    @Test fun closeInterruptsPendingControlAndDoesNotPublishItsResult() {
        val entered=CountDownLatch(1);val stopped=CountDownLatch(1);val lines=CopyOnWriteArrayList<String>()
        val task=TrafficStartupDiagnostics({true},{lines.add(it)}, {_,_->
            entered.countDown()
            try {CountDownLatch(1).await();TrafficProbeOutcome("OK",1)} finally {stopped.countDown()}
        },{fail("proxy must not start after close");null},0)
        await(entered);task.close();await(stopped)
        assertFalse(lines.any {it.contains("Контрольный узел")})
    }
    @Test fun retiredGenerationNeverPublishesLateSuccess() {
        val lines=CopyOnWriteArrayList<String>();val stopped=CountDownLatch(1);var live=true
        TrafficStartupDiagnostics({live},{lines.add(it)}, {_,_->live=false;stopped.countDown();TrafficProbeOutcome("OK",1)},
            {fail("retired proxy");null},0).use {await(stopped)}
        assertFalse(lines.any {it.contains("Контрольный узел")})
    }
}
