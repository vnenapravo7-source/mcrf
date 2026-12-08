package org.mcrf.client

import org.junit.Assert.*
import org.junit.Test

class CarrierStartupFailureTest {
    private fun rotation(step: String, cohort: Int = 1, size: Int = 10) =
        "[TURN][RETRY] Квота Allocate у креда #$cohort; обновляем cohort до $size потоков через $step"

    private fun reuse(step: String) =
        "[TURN][RETRY] VK вернул прежний credential после 486; новый запрос через $step"

    private fun quotaBudget() = checkNotNull(
        CarrierStartupFailure.TurnQuotaStartupBudget.create("csqtt25", true, 1, 3),
    )

    @Test fun startupQuotaDiagnosticsOnlyExposeBoundedPhaseCodes() {
        val events = mutableListOf<BsStartupTimeline>()
        val budget = checkNotNull(
            CarrierStartupFailure.TurnQuotaStartupBudget.createWithDiagnostics("csqtt25", true, 1, 3) { events.add(it) },
        )
        assertFalse(budget.observe(reuse("100ms")))
        assertFalse(budget.observe(rotation("100ms") + " forbidden suffix"))
        assertFalse(budget.observe(rotation("100ms")))
        assertFalse(budget.observe(reuse("300ms")))
        assertFalse(budget.observe(reuse("300ms")))
        assertTrue(budget.observe(rotation("500ms")))
        assertEquals(
            listOf(
                BsStartupTimeline.QUOTA_REUSE_WITHOUT_ROTATION,
                BsStartupTimeline.QUOTA_ROTATION_ACCEPTED, BsStartupTimeline.QUOTA_REUSE_ACCEPTED,
                BsStartupTimeline.QUOTA_ROTATION_ACCEPTED, BsStartupTimeline.QUOTA_BUDGET_EXHAUSTED,
            ),
            events,
        )
    }

    @Test fun startupQuotaRequiresThreeDistinctModernNativeSteps() {
        val budget = quotaBudget()
        assertFalse(budget.observe(reuse("100ms")))
        assertFalse(budget.observe("TURN allocate: STUN error 486: Allocation Quota Reached"))
        assertFalse(budget.observe("VK API error code=486"))
        assertFalse(budget.observe(rotation("100ms") + " (x4)"))
        assertFalse(budget.observe(rotation("100ms")))
        assertFalse(budget.observe(reuse("300ms")))
        assertFalse(budget.observe(reuse("300ms") + " (x4)"))
        assertFalse(budget.observe(reuse("500ms") + " arbitrary suffix"))
        assertTrue(budget.observe(rotation("500ms")))
        assertFalse(budget.observe(reuse("800ms")))
    }

    @Test fun nativeResetAndUnexpectedCohortsCannotSpendOldRotations() {
        val reset = quotaBudget()
        assertFalse(reset.observe(rotation("100ms")))
        assertFalse(reset.observe(rotation("300ms")))
        assertFalse(reset.observe(rotation("100ms")))
        assertFalse(reset.observe(rotation("300ms")))
        assertTrue(reset.observe(rotation("500ms")))

        val mixed = quotaBudget()
        assertFalse(mixed.observe(rotation("100ms")))
        assertFalse(mixed.observe(rotation("300ms", cohort = 2)))
        assertFalse(mixed.observe(reuse("500ms")))
        assertFalse(mixed.observe(rotation("800ms")))
    }

    @Test fun quotaBudgetIsRestrictedToOneAuthorizedModernCohort() {
        val create = CarrierStartupFailure.TurnQuotaStartupBudget.Companion::create
        assertNotNull(create("csqtt25", true, 1, 10))
        assertNull(create("csqtt25", true, 1, 11))
        assertNull(create("csqtt25", true, 1, 0))
        assertNull(create("csqtt25", true, 2, 3))
        assertNull(create("csqtt25", false, 1, 3))
        assertNull(create("csqtt", true, 1, 27))
        assertNotNull(create("csqtt", true, 1, 18))
        for (kind in listOf("csqtt20", "csqtt215", "wdtt", "qwdtt")) {
            assertNull(create(kind, true, 1, 3))
        }
    }

    @Test fun legacy219ObservesOnlyItsSignedNativeCohortSize() {
        val create = CarrierStartupFailure.TurnQuotaStartupBudget.Companion::create
        val legacy = checkNotNull(create("csqtt", true, 1, 9))
        assertFalse(legacy.observe(rotation("100ms", size = 18)))
        assertFalse(legacy.observe(reuse("300ms")))
        assertTrue(legacy.observe(rotation("500ms", size = 18)))
        val wrongSize = checkNotNull(create("csqtt", true, 1, 18))
        assertFalse(wrongSize.observe(rotation("100ms")))
        assertFalse(wrongSize.observe(rotation("300ms", size = 18)))
        assertFalse(wrongSize.observe(rotation("500ms", size = 18)))
        assertFalse(wrongSize.observe(rotation("800ms", size = 18)))
    }

    @Test fun qwdttRequiresVerifiedQuotaFromEveryInitialWorkerWithoutAnAllocation() {
        val create = CarrierStartupFailure.TurnQuotaStartupBudget.Companion::create
        val budget = checkNotNull(create("qwdtt", true, 1, 9))
        val withAllocation = checkNotNull(create("qwdtt", true, 1, 9))
        val unknownGroup = checkNotNull(create("qwdtt", true, 1, 9))
        assertNotNull(create("qwdtt", true, 1, 18))
        assertNull(create("qwdtt", true, 1, 0))
        val group = "2026/12/03 17:05:00.123456 [КЛИЕНТ] Воркеров: 4 (групп: 1, по 9)"
        assertFalse(budget.observe(group))
        assertFalse(withAllocation.observe(group))
        assertFalse(withAllocation.observe("2026/12/03 17:05:00.123456 [СЕССИЯ #1] Relay: fixture"))
        fun rejected(worker: Int, reason: String = "STUN error 486: Allocation Quota Reached") =
            "2026/12/03 17:05:00.123456 [ВОРКЕР #$worker] [TURN] Квота relay исчерпана (один аккаунт VK = мало слотов), ждём: $reason"
        (1..3).forEach { worker ->
            assertFalse(budget.observe(rejected(worker)))
            assertFalse(withAllocation.observe(rejected(worker)))
        }
        assertFalse(budget.observe(rejected(3)))
        assertFalse(budget.observe(rejected(5)))
        assertFalse(budget.observe(rejected(4, "STUN error 4860")))
        assertTrue(budget.observe(rejected(4, "TURN квота: Allocate error response (error 486: Allocation Quota Reached)")))
        assertFalse(withAllocation.observe(rejected(4)))
        (1..4).forEach { worker -> assertFalse(unknownGroup.observe(rejected(worker))) }
    }

    @Test fun turnAllocationQuotaIsDistinctFromVkLoginAndStopsAutomaticRetry() {
        assertTrue(CarrierStartupFailure.isTurnQuota("STUN error 486: Allocation Quota Reached"))
        assertTrue(CarrierStartupFailure.isTurnQuota("TURN квота: Allocate error response (error 486: Allocation Quota Reached)"))
        assertFalse(CarrierStartupFailure.isTurnQuota("VK API error code=486"))
        assertFalse(CarrierStartupFailure.isTurnQuota("STUN error 4860"))
        assertEquals(RecoveryReason.POLICY_DISABLED, RecoveryPolicy.classify(CarrierStartupFailure.TurnQuota()))
        assertFalse(RecoveryPolicy().retryable(RecoveryReason.POLICY_DISABLED))
    }
    @Test fun probeSignalMustBeExactAndCannotSmuggleNativeOutput(){
        assertTrue(CarrierStartupFailure.isVerificationSignal("MCRF_CAPTCHA_REQUIRED"))
        for(line in listOf(" MCRF_CAPTCHA_REQUIRED","MCRF_CAPTCHA_REQUIRED|https://fixture.invalid/token","prefix MCRF_CAPTCHA_REQUIRED","MCRF_CAPTCHA_REQUIRED\n","CAPTCHA_SOLVE|auto|url|secret")) {
            assertFalse(CarrierStartupFailure.isVerificationSignal(line))
        }
        assertTrue(CarrierStartupFailure.verificationRequired.contains("вручную"))
        assertFalse(CarrierStartupFailure.verificationRequired.contains("://"))
    }
    @Test fun missingReadyDoesNotInventServerFailure(){
        val message=CarrierStartupFailure.timeout(false,false)
        assertTrue(message.contains("не сообщил о готовности транспорта"))
        assertTrue(message.contains("Причина не установлена"))
        assertFalse(message.contains("VK"))
    }
    @Test fun readyTransportSeparatesLocalProxyFailure(){
        for(verification in listOf(false,true)){
            val message=CarrierStartupFailure.timeout(true,verification)
            assertTrue(message.contains("локальный прокси"))
            assertFalse(message.contains("VK"))
            assertTrue(message.contains("не установлено"))
        }
    }
    @Test fun verificationIsAnObservationNotAClaimOfWrongPassword(){
        val message=CarrierStartupFailure.timeout(false,true)
        assertTrue(message.contains("VK запрашивал проверку"))
        assertTrue(message.contains("не доказывает причину"))
        assertFalse(message.contains("парол"))
    }
    @Test fun allStatesHaveDistinctBoundedMessages(){
        val messages=setOf(CarrierStartupFailure.timeout(false,false),CarrierStartupFailure.timeout(false,true),CarrierStartupFailure.timeout(true,false))
        assertEquals(3,messages.size)
        assertTrue(messages.all {it.length<=300&&!it.contains("://")&&!it.contains('\n')})
    }
    @Test fun unconfirmedWrapHandshakeIsNotAnAuthenticationRejection() {
        val detail = "WRAP_AUTH_TIMEOUT: DTLS timeout"
        val message = CarrierStartupFailure.timeout(false, false, wrapTimeoutSeen = true)
        assertTrue(message.contains("WRAP/DTLS"))
        assertEquals(RecoveryReason.SERVER_FAILURE, RecoveryPolicy.classify(IllegalArgumentException("$message $detail")))
        assertEquals(RecoveryReason.NETWORK_LOSS, RecoveryPolicy.classify(IllegalArgumentException(detail), networkAvailable = false))
        assertEquals(RecoveryReason.AUTHENTICATION, RecoveryPolicy.classify(SecurityException("invalid password")))
    }
    @Test fun knownVkDenialDoesNotRetryAfterRedactionOrNetworkLoss() {
        for(message in listOf(CarrierFailureDetail.GUEST_VK_REFUSAL,"VK API error code=980 Call requires auth")) {
            val error=java.io.IOException("QWDTT не получил учётные данные TURN. $message")
            assertFalse(PrimaryFallbackPolicy.canRetryFailure(java.io.IOException("startup",error)))
            for(network in listOf(true,false)) {
                val reason=RecoveryPolicy.classify(error,network)
                assertEquals(RecoveryReason.AUTHENTICATION,reason)
                assertFalse(RecoveryPolicy().retryable(reason))
            }
        }
    }
}
