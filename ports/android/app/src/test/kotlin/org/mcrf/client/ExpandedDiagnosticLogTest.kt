package org.mcrf.client

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ExpandedDiagnosticLogTest {
    @Test fun pairedCopyAndFileUseOneSnapshotWhileTheLogContinues() {
        val cache=LogExportSnapshot()
        val entry="2026-11-26 12:00:00 [Клиент] Первое событие"
        val later="2026-11-26 12:00:01 [Клиент] Новое событие"
        val group=LogEntries.Group.ALL
        val clipboard=LogExportSnapshot.Destination.CLIPBOARD
        val txt=LogExportSnapshot.Destination.TXT
        val copied=cache.payload(entry,group,"system","settings","12:00:00",clipboard)
        assertEquals(copied,cache.payload("$entry\n$later",group,"system","changed","12:00:01",txt))
        val refreshed=cache.payload("$entry\n$later",group,"system","changed","12:00:02",clipboard)
        assertTrue(refreshed.contains("Новое событие"))
        cache.clearPair()
        assertTrue(cache.payload(later,group,"system","settings","12:00:03",txt).contains("12:00:03"))
    }

    @Test fun reportsPlatformCodesAndDistinguishesAnAbsentReason(){
        val refused=EngineImportPresentation.androidResult(36000,1,-22,2,1)
        assertTrue(refused.contains("INSTALL_RESULT=-22"))
        assertTrue(refused.contains("DeveloperVerification=1"))
        assertTrue(refused.contains("из-за отсутствия сети"))
        assertTrue(refused.contains("Ошибка"))
        assertTrue(EngineImportPresentation.androidResult(36000,0,null,null,null).contains("не передал код"))
        assertTrue(EngineImportPresentation.androidResult(36000,1,-22,3,null).contains("конкретная причина не передана"))
        assertTrue(EngineImportPresentation.androidResult(36000,1,null,3,2).contains("подтвердить разработчика"))
        assertTrue(EngineImportPresentation.androidResult(36000,1,null,6,null).contains("хранилище"))
    }

    @Test fun preservesEveryObservedTrafficStageAndConcreteStatus(){
        val result=DiagnosticResult("google-site",DiagnosticPath.DIRECT,DiagnosticFamily.IPV4,
            DiagnosticState.ERROR,DiagnosticIssue.HTTP_REJECTED,42,
            listOf(DiagnosticEvidence(DiagnosticStage.DNS,DiagnosticState.AVAILABLE,ipv4Answers=1,ipv6Answers=0),
                DiagnosticEvidence(DiagnosticStage.CONNECT,DiagnosticState.AVAILABLE),
                DiagnosticEvidence(DiagnosticStage.TLS,DiagnosticState.AVAILABLE),
                DiagnosticEvidence(DiagnosticStage.HTTP,DiagnosticState.ERROR,DiagnosticIssue.HTTP_REJECTED,httpStatus=403)))
        val text=TrafficStartupDiagnostics.diagnosticEvidence(result)
        for(piece in listOf("DNS=AVAILABLE A=1 AAAA=0","CONNECT=AVAILABLE","TLS=AVAILABLE","HTTP=ERROR/HTTP_REJECTED HTTP 403","42 мс")) {
            assertTrue(piece,text.contains(piece))
        }
    }

    @Test fun clipboardAndFileUseIdenticalPayloadForIdenticalEvidence(){
        val snapshot=LogExportSnapshot()
        val event="2026-11-26 22:00:00 [Установка движка] Ошибка установки · тест"
        val first=snapshot.payload(event,LogEntries.Group.ALL,"system\nСнимок версий движков: 0 с назад.","dns","one")
        val second=snapshot.payload(event,LogEntries.Group.ALL,"system\nСнимок версий движков: 7 с назад.","dns","two")
        assertArrayEquals(first.toByteArray(Charsets.UTF_8),second.toByteArray(Charsets.UTF_8))
        assertNotEquals(first,snapshot.payload(event,LogEntries.Group.ALL,"system","new settings","three"))
    }

    @Test fun logsOnlyEffectiveQwdttPeerAndFixedNativeStages(){
        val profile=JSONObject().put("type","qwdtt").put("peer","192.0.2.10:56000").put("password","do-not-log")
            .put("hashes",org.json.JSONArray().put("owned-fixture-01234567")).put("raw_port",56003)
        val wg=SwgProfile.privateConfig(profile,38748,10908,"owned-user","owned-password","owned-node")
        val raw=SwgProfile.privateConfig(profile.put("mode","raw"),38748,10908,"owned-user","owned-password","owned-node")
        val wgDetail=requireNotNull(QwdttConnectionTrace.prepared(wg))
        val rawDetail=requireNotNull(QwdttConnectionTrace.prepared(raw))
        assertTrue(wgDetail.contains("режим=WG")&&wgDetail.contains(":56000"))
        assertTrue(rawDetail.contains("режим=RAW")&&rawDetail.contains(":56003"))
        assertFalse((wgDetail+rawDetail).contains("owned"))
        assertFalse((wgDetail+rawDetail).contains("do-not-log"))
        val trace=QwdttConnectionTrace()
        assertNull(trace.observe("MCRF_CONFIG {\"secret\":\"WRAP_AUTH_TIMEOUT\"}"))
        val timeout=requireNotNull(trace.observe("2026/11/26 WRAP_AUTH_TIMEOUT secret=do-not-log"))
        assertTrue(timeout.contains("не доказывает неверный пароль"))
        assertFalse(timeout.contains("do-not-log"))
        assertNull(trace.observe("WRAP_AUTH_TIMEOUT"))
        val refusal=requireNotNull(trace.observe("TURN Allocate: error 403 forbidden token=do-not-log"))
        assertTrue(refusal.contains("STUN 403"))
        assertFalse(refusal.contains("do-not-log"))
        assertFalse(refusal.contains("таймаут"))
    }

    @Test fun logsQwdttBootstrapStagesWithoutCredentialPayload(){
        val trace=QwdttConnectionTrace()
        val secret="private-credential-marker"
        val stages=listOf(
            "[ГРУППА #1] Запрос кредов (хеш: $secret)" to "запрошены",
            "[ГРУППА #1] Ошибка кредов: HTTP 403 $secret" to "HTTP 403",
            "[ГРУППА #1] Ошибка кредов: dial tcp: lookup $secret: no such host" to "определить адрес",
            "[ГРУППА #2] Креды OK, TURN: $secret" to "получены",
            "[СЕССИЯ #3] TURN TCP ($secret)" to "соединение с сервером открыто",
            "[ВОРКЕР #3] подключение TURN TCP: $secret: i/o timeout" to "Истёк срок ожидания"
        )
        for((line,expected) in stages){
            val message=requireNotNull(trace.observe(line))
            assertTrue(message.contains(expected))
            assertFalse(message.contains(secret))
            assertNull(trace.observe(line))
        }
    }

    @Test fun qwdttDtlsSeparatesTimeoutFromReceivedRefusalAndKeepsPayloadPrivate(){
        val trace=QwdttConnectionTrace()
        val marker="do-not-log"
        val timeout=requireNotNull(trace.observe("DTLS хендшейк: peer=$marker i/o timeout"))
        val refusal=requireNotNull(trace.observe("DTLS хендшейк: peer=$marker alert fatal: handshake failure"))
        assertTrue(timeout.contains("срок ожидания"))
        assertTrue(refusal.contains("Получен ответ об отказе"))
        assertFalse((timeout+refusal).contains(marker))
    }

    @Test fun qwdttProbeOnlyTreatsFirstGroupFinalCredentialFailureAsTerminal(){
        val reason="VK API error: map[error_code:100 url:do-not-log]"
        val parse=QwdttConnectionTrace.Companion::initialCredentialFailure
        val failure=requireNotNull(parse("2026/11/28 18:20:00 [ГРУППА #1] Ошибка кредов: $reason"))
        assertTrue(failure.message.orEmpty().contains("ошибку API 100"))
        assertFalse(failure.message.orEmpty().contains("do-not-log"))
        assertNull(parse("[ГРУППА #2] Ошибка кредов: $reason"))
        assertNull(parse("MCRF_EVENT \"[ГРУППА #1] Ошибка кредов: $reason\""))
        assertNull(parse("[ГРУППА #1] Запрос кредов"))
        val unavailable=requireNotNull(parse("[ГРУППА #1] Ошибка кредов: VK returns error: do-not-log (error_code=954)"))
        assertTrue(unavailable.message.orEmpty().contains("звонок недоступен (код 954)"))
        assertFalse(unavailable.message.orEmpty().contains("do-not-log"))
    }
}
