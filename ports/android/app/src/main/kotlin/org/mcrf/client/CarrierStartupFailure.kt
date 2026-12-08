package org.mcrf.client

/** Only observed startup markers; never includes native output, links or credentials. */
object CarrierStartupFailure {
    const val verificationRequired = "VK просит подтверждение. Открой подключение вручную и пройди проверку."
    fun isVerificationSignal(line:String):Boolean = line=="MCRF_CAPTCHA_REQUIRED"
    const val wrapTimeoutCode = "WRAP_AUTH_TIMEOUT"
    internal const val TURN_QUOTA_WIRE = "PRIMARY_BS_TURN_QUOTA"
    private val turnQuota = Regex("""\b(?:STUN error\s+486\b|Allocate error response \(error 486: Allocation Quota Reached\))""")
    internal fun isTurnQuota(line: String): Boolean = turnQuota.containsMatchIn(line)

    internal interface TurnQuotaStartupBudget {
        fun observe(line: String): Boolean

        companion object {
            fun create(moduleKind: String, existingCall: Boolean, callCount: Int, effectiveWorkers: Int): TurnQuotaStartupBudget? {
                return createWithDiagnostics(moduleKind, existingCall, callCount, effectiveWorkers, null)
            }

            fun createWithDiagnostics(
                moduleKind: String, existingCall: Boolean, callCount: Int, effectiveWorkers: Int,
                diagnostic: ((BsStartupTimeline) -> Unit)?,
            ): TurnQuotaStartupBudget? {
                if (!existingCall || callCount != 1) return null
                return when {
                    moduleKind == "csqtt25" && effectiveWorkers in 3..10 -> CsqttQuotaStartupBudget(10, diagnostic)
                    moduleKind == "csqtt" && effectiveWorkers in listOf(9, 18) -> CsqttQuotaStartupBudget(18, diagnostic)
                    moduleKind == "qwdtt" && effectiveWorkers in 9..162 step 9 -> QwdttQuotaStartupBudget()
                    else -> null
                }
            }
        }
    }

    /** Bounds repeated native 486 recovery before readiness for one CSQTT credential cohort. */
    private class CsqttQuotaStartupBudget(
        private val workersPerCohort: Int,
        private val diagnostic: ((BsStartupTimeline) -> Unit)?,
    ) : TurnQuotaStartupBudget {
        private var cohort = 0
        private var lastStep = -1
        private var blockedAttempts = 0
        private var finished = false

        override fun observe(line: String): Boolean {
            if (finished) return false
            val rotation = quotaRotation.matchEntire(line)
            val observed: BsStartupTimeline
            val step = if (rotation != null) {
                val currentCohort = rotation.groupValues[1].toInt()
                if (rotation.groupValues[2].toInt() != workersPerCohort || (cohort != 0 && currentCohort != cohort)) {
                    finished = true
                    diagnostic?.invoke(BsStartupTimeline.QUOTA_BUDGET_SCOPE_MISMATCH)
                    return false
                }
                cohort = currentCohort
                observed = BsStartupTimeline.QUOTA_ROTATION_ACCEPTED
                delays.indexOf(rotation.groupValues[3])
            } else {
                val reused = rejectedReuse.matchEntire(line) ?: return false
                if (cohort == 0) {
                    diagnostic?.invoke(BsStartupTimeline.QUOTA_REUSE_WITHOUT_ROTATION)
                    return false
                }
                observed = BsStartupTimeline.QUOTA_REUSE_ACCEPTED
                delays.indexOf(reused.groupValues[1])
            }
            // Buffered native diagnostics can collapse or repeat a line. Count
            // its delay step once. A lower step means the native budget restarted.
            if (step == lastStep) return false
            if (step < lastStep) {
                blockedAttempts = 0
                diagnostic?.invoke(BsStartupTimeline.QUOTA_BUDGET_RESET)
            }
            lastStep = step
            blockedAttempts++
            finished = blockedAttempts >= 3
            diagnostic?.invoke(observed)
            if (finished) diagnostic?.invoke(BsStartupTimeline.QUOTA_BUDGET_EXHAUSTED)
            return finished
        }

        companion object {
            private val delays = listOf("100ms", "300ms", "500ms", "800ms", "1.5s")
            private const val delayPattern = """(100ms|300ms|500ms|800ms|1\.5s)(?: \(x[0-9]{1,6}\))?"""
            private val quotaRotation = Regex(
                """\[TURN]\[RETRY] Квота Allocate у креда #([1-9][0-9]{0,2}); обновляем cohort до (10|18) потоков через """ + delayPattern,
            )
            private val rejectedReuse = Regex(
                """\[TURN]\[RETRY] VK вернул прежний credential после 486; новый запрос через """ + delayPattern,
            )

        }
    }

    /** Signed QWDTT caps the authenticated path to four workers. Verify the actual group before counting. */
    private class QwdttQuotaStartupBudget : TurnQuotaStartupBudget {
        private val denied = mutableSetOf<Int>()
        private var allowEarlyFailure = true
        private var confirmedAccountGroup = false

        override fun observe(line: String): Boolean {
            if (!allowEarlyFailure) return false
            if (accountGroup.matches(line)) {
                confirmedAccountGroup = true
                return false
            }
            if (relayAllocated.containsMatchIn(line)) {
                allowEarlyFailure = false
                return false
            }
            if (!confirmedAccountGroup) return false
            val worker = quota.matchEntire(line)?.groupValues?.get(1)?.toIntOrNull() ?: return false
            if (worker !in 1..4 || !isTurnQuota(line)) return false
            return denied.add(worker) && denied.size == 4
        }

        companion object {
            private const val timestamp = """(?:\d{4}/\d{2}/\d{2} \d{2}:\d{2}:\d{2}\.\d{6} )?"""
            private val accountGroup = Regex(timestamp + """\[КЛИЕНТ] Воркеров: 4 \(групп: 1, по 9\)""")
            private val relayAllocated = Regex(timestamp + """\[СЕССИЯ #[1-9][0-9]{0,2}] Relay: """)
            private val quota = Regex(timestamp + """\[ВОРКЕР #([1-9][0-9]{0,2})] \[TURN] Квота relay исчерпана \(один аккаунт VK = мало слотов\), ждём: .+""")
        }
    }

    internal class TurnQuota : java.io.IOException(
        "TURN отклонил выделение каналов по квоте (486). Подключение не установлено. Повторите позже.")
    fun timeout(
        transportReady: Boolean,
        verificationSeen: Boolean,
        wrapTimeoutSeen: Boolean = false,
        csqttConfigUnconfirmed: Boolean = false,
    ): String = when {
        transportReady -> "Транспорт сообщил о готовности, но локальный прокси движка не прошёл проверку вовремя. Подключение не установлено."
        wrapTimeoutSeen -> "$wrapTimeoutCode · Сервер не завершил согласование WRAP/DTLS вовремя. Проверьте доступность адреса и порта из этой сети и совпадение параметров WRAP."
        csqttConfigUnconfirmed -> "Сервер CSQTT не подтвердил параметры туннеля вовремя. Проверьте доступность адреса и порта, а также совместимость поколений клиента и сервера."
        verificationSeen -> "Движок не сообщил о готовности вовремя. Во время запуска VK запрашивал проверку; это не доказывает причину таймаута. Подключение не установлено."
        else -> "Движок не сообщил о готовности транспорта вовремя. Причина не установлена: проверь сервер, параметры и доступность сервиса."
    }
}
