package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CarrierFailureDetailTest {
    @Test fun legacyCsqttConfigTimeoutRemainsSpecificAfterOtherWorkerErrors() {
        val detail = CarrierFailureDetail("csqtt", JSONObject())
        val line = "FATAL_HANDSHAKE: сервер не подтвердил конфигурацию после 3 попыток"
        detail.offer(line)
        repeat(4) { detail.offer("error: worker $it disconnected") }
        assertTrue(detail.observedCsqttConfigTimeout())
        val message = CarrierStartupFailure.timeout(false, false,
            csqttConfigUnconfirmed = detail.observedCsqttConfigTimeout())
        assertTrue(message.contains("Сервер CSQTT не подтвердил параметры туннеля"))
        assertFalse(message.contains("парол"))

        val modern = CarrierFailureDetail("csqtt25", JSONObject())
        modern.offer(line)
        assertFalse(modern.observedCsqttConfigTimeout())
    }

    @Test fun normalizedVkRefusalRemainsSpecificAtDeadlineWithoutStoppingAPoolEarly() {
        val profile = JSONObject().put("hashes", JSONArray().put("call-one").put("call-two"))
        val detail = CarrierFailureDetail("csqtt25", profile)
        detail.offer(CarrierFailureDetail.GUEST_VK_REFUSAL)
        assertNull(detail.terminalSingleGuestRefusal())
        assertEquals(CarrierFailureDetail.GUEST_VK_REFUSAL, detail.observedVkRefusal())
    }

    @Test fun normalizedSingleCallVkRefusalIsTerminalAndUnknownTimeoutIsNotAuth() {
        val detail = CarrierFailureDetail("csqtt25", JSONObject().put("hashes", JSONArray().put("call-one")))
        detail.offer("error: request timed out")
        assertNull(detail.observedVkRefusal())
        detail.offer(CarrierFailureDetail.GUEST_VK_REFUSAL)
        assertEquals(CarrierFailureDetail.GUEST_VK_REFUSAL, detail.terminalSingleGuestRefusal())
        val other = CarrierFailureDetail("xray", JSONObject())
        other.offer(CarrierFailureDetail.GUEST_VK_REFUSAL)
        assertNull(other.observedVkRefusal())
    }
    @Test fun oldQwdttModulePayloadNeverAppearsOrOverridesObservedFailure() {
        val detail=CarrierFailureDetail("qwdtt", JSONObject())
        val raw="[ГРУППА #1] Ошибка кредов: VK parse error (resp: call requires auth fixture-body)"
        detail.offer(raw)
        assertEquals("[ГРУППА #1] Ошибка кредов: VK parse error",detail.journalLine(raw))
        assertFalse(detail.describe("запуск",1).contains("VK требует авторизацию"))
        assertEquals("[ГРУППА #1] Запрос кредов",CarrierFailureDetail.qwdttDiagnosticText("[ГРУППА #1] Запрос кредов (хеш: private...)"))
        assertEquals("TURN: запрошены учётные данные для звонка.",QwdttConnectionTrace().observe("[ГРУППА #1] Запрос кредов"))
    }
    @Test fun privateVkAccountRecordsNeverEnterFailureTailOrRawJournal() {
        val detail=CarrierFailureDetail("qwdtt", JSONObject())
        val records=listOf("VK_AUTH_REQUIRED|fixture-secret-error", "TURN_CREDS|error:fixture-secret-error",
            "[VK Auth] Account TURN creds received for link fixture-secret-error (urls=1)",
            "[VK Auth] TURN_CREDS rejected: empty fields for link fixture-secret-error")
        records.forEach { detail.offer(it); assertNull(detail.journalLine(it,allowInfo=true)) }
        assertFalse(detail.describe("выход до готовности",1).contains("fixture-secret-error"))
    }
    @Test fun wdttKeepsExplicitStopReasonAndRejectsUnknownPrivateStatus() {
        val detail=CarrierFailureDetail("wdtt", JSONObject())
        detail.offer("MCRF_WDTT_STAGE|config-accepted")
        detail.offer("MCRF_WDTT_STAGE|stdin-closed")
        detail.offer("MCRF_WDTT_STAGE|workers-ended")
        detail.offer("MCRF_WDTT_STAGE|unknown|fixture-secret")
        assertNull(detail.journalLine("MCRF_WDTT_STAGE|unknown|fixture-secret", allowInfo=true))
        val report=detail.describe("выход до готовности", 0)
        assertTrue(report.contains("Канал управления был закрыт"))
        assertTrue(report.contains("Все рабочие потоки завершились"))
        assertFalse(report.contains("fixture-secret"))
    }
    @Test fun wdttLegacyBootstrapIsRecognizedEvenWithoutAnErrorKeyword() {
        val detail=CarrierFailureDetail("wdtt", JSONObject())
        val line="2026/12/02 17:00:00.123456 [ГРУППА #1] Стартовые креды не получены: fixture-secret; завершаем запуск для чистого повтора"
        detail.offer(line)
        assertTrue(detail.describe("выход до готовности", 0).contains("получить данные TURN для запуска"))
        assertFalse(requireNotNull(detail.journalLine(line)).contains("fixture-secret"))
    }
    @Test fun vkCallRefusalSurvivesLaterTransportErrorsWithoutLeakingTheNativeLine() {
        val detail = CarrierFailureDetail("csqtt25", JSONObject())
        val refusal = "[STREAM 100] VK API error code=980 Call requires auth: anonymous calls are disabled credential-data"
        detail.offer(refusal)
        repeat(4) { detail.offer("error: subsequent transport error $it") }
        assertTrue(detail.describe("запуск", 1).contains("VK требует авторизацию"))
        assertFalse(detail.describe("запуск", 1).contains("credential-data"))
        assertFalse(requireNotNull(detail.journalLine(refusal)).contains("credential-data"))
    }

    @Test fun vkCallRefusalOnlyExplainsExplicitEvidenceForCsqtt() {
        val detail = CarrierFailureDetail("csqtt25", JSONObject().put("vk_auth_mode", "auto_js"))
        detail.offer("error: request timed out")
        detail.offer("MCRF_CONFIG error code=980")
        assertFalse(detail.describe("запуск", 1).contains("VK отклонил"))
        detail.offer("error: Call requires auth")
        assertTrue(detail.describe("запуск", 1).contains("VK отклонил авторизацию"))
        val other = CarrierFailureDetail("wdtt", JSONObject())
        other.offer("error: code=980")
        assertFalse(other.describe("запуск", 1).contains("VK требует"))
        other.offer("error: VK returns error: provider response (error_code=980)")
        assertTrue(other.describe("запуск", 1).contains("VK требует авторизацию"))
        for (engine in CsqttGenerations.legacyEngines) {
            val legacy = CarrierFailureDetail(engine, JSONObject())
            legacy.offer("error: VK returns error: provider response (error_code=980)")
            assertTrue(legacy.describe("запуск", 1).contains("VK требует авторизацию"))
        }
    }

    @Test fun journalKeepsWarningsButRejectsPrivateProtocolAndRedactsAllConfiguredSecrets() {
        val detail=CarrierFailureDetail("xray",JSONObject().put("password","fixture-password"),listOf("fixture-user"))
        val warning=detail.journalLine("[Warning] dial failed fixture-password fixture-user")!!
        assertTrue(warning.contains("dial failed"))
        assertFalse(warning.contains("fixture-password"));assertFalse(warning.contains("fixture-user"))
        for(raw in listOf("MCRF_CONFIG=error: private", "CONFIG|error|private", "{\"error\":\"private\"}","x".repeat(4097)))assertNull(detail.journalLine(raw))
    }

    @Test fun diagnosticInfoKeepsItsTagButNeverExposesPrivateNativeRecords() {
        val detail=CarrierFailureDetail("vaydns",JSONObject().put("password","fixture-secret"))
        val info="\u001b[32m[INFO] transport ready for fixture-secret"
        assertNull(detail.journalLine(info))
        val clean=requireNotNull(detail.journalLine(info,allowInfo=true))
        assertTrue(clean.startsWith("[INFO] transport ready"))
        assertFalse(clean.contains("fixture-secret"))
        for(raw in listOf("\u001b[32mCONFIG:error transport payload","[INFO] CONFIG:error transport payload","MCRF_STARTUP_VERBOSE [INFO] private")) {
            assertNull(detail.journalLine(raw,allowInfo=true))
            detail.offer(raw)
        }
        assertFalse(detail.describe("startup",1).contains("payload"))
    }

    @Test fun xrayPrimaryJournalRedactsTheProjectedProfileId() {
        val profile = JSONObject().put("id", "fixture-private-id")
        val detail = CarrierFailureDetail("xray-primary", JSONObject().put("profile", profile))
        val line = requireNotNull(detail.journalLine("[Warning] rejected fixture-private-id"))
        assertTrue(line.contains("rejected"))
        assertFalse(line.contains("fixture-private-id"))
    }

    @Test fun preservesActualReasonEngineStageAndExitWithoutGuessing() {
        val detail=CarrierFailureDetail("csqtt25",JSONObject())
        detail.offer("error: permission denied loading transport")
        val message=detail.describe("выход до готовности",1)
        for(part in listOf("CSQTT25","выход до готовности","=1","permission denied"))assertTrue(message.contains(part))
        assertFalse(message.contains("проверь сервер"))
    }
    @Test fun missingReasonIsExplicitNotFabricated() {
        val message=CarrierFailureDetail("wdtt",JSONObject()).describe("запуск",null)
        assertTrue(message.contains("не сообщил причину"))
        assertTrue(message.contains("ещё недоступен"))
    }
    @Test fun replacesProfileAndOwnerSecretsBeforeTruncating() {
        val detail=CarrierFailureDetail("csqtt",JSONObject().put("password","fixture-password")
            .put("hashes",JSONArray().put("fixture-hash")).put("nested",JSONObject().put("vk_token","fixture-token")),listOf("fixture-socks"))
        detail.offer("error: fixture-password fixture-hash fixture-token fixture-socks https://fixture.invalid/?token=query-secret")
        val message=detail.describe("запуск",2)
        for(secret in listOf("fixture-password","fixture-hash","fixture-token","fixture-socks","query-secret"))assertFalse(message.contains(secret))
    }
    @Test fun ignoresPrivateProtocolRecordsAndLargeLines() {
        val detail=CarrierFailureDetail("csqtt25",JSONObject())
        for(line in listOf("CONFIG|error|private","MCRF_CONFIG=error-private","CAPTCHA_SOLVE|error|private","{\"error\":\"private\"}","error".repeat(1000)))detail.offer(line)
        assertTrue(detail.describe("запуск",1).contains("не сообщил причину"))
    }
    @Test fun optionalCoreSecretsInsideOutboundArraysAreRemoved() {
        val config=JSONObject().put("outbounds",JSONArray().put(JSONObject().put("password","nested-password").put("uuid","uuid-secret")))
        val detail=CarrierFailureDetail("xray",config)
        detail.offer("error: nested-password uuid=uuid-secret")
        val message=detail.describe("проверка профиля",2)
        assertFalse(message.contains("nested-password"));assertFalse(message.contains("uuid-secret"))
    }
    @Test fun boundsAndDeduplicatesFailureTailAndStripsTerminalControls() {
        val detail=CarrierFailureDetail("csqtt25",JSONObject())
        detail.offer("error: obsolete")
        repeat(3){detail.offer("error: reason-$it");detail.offer("error: reason-$it")}
        detail.offer("\u001b[31merror: final\u001b[0m\u202e"+"x".repeat(1000))
        val message=detail.describe("запуск",1)
        assertFalse(message.contains("obsolete"));assertFalse(message.contains("reason-0"))
        assertFalse(message.contains('\u001b'));assertFalse(message.contains('\u202e'))
        assertTrue(message.contains("final"));assertTrue(message.length<1300)
    }
}
