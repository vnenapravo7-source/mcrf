package org.mcrf.client

import org.json.JSONObject

/** QWDTT journal contains only validated endpoint and fixed native stage labels. */
internal class QwdttConnectionTrace {
    internal class CredentialBootstrapFailed(reason:String):
        java.io.IOException("QWDTT не получил учётные данные TURN. $reason")

    private val reported=hashSetOf<String>()

    fun observe(line:String):String? {
        val label=when {
            line.length>4096 -> null
            line.startsWith("MCRF_") || line.startsWith("{") || line.startsWith("CAPTCHA_") -> null
            "WRAP_AUTH_TIMEOUT" in line -> "WRAP/DTLS: истёк срок рукопожатия; пароль не подтверждён. Таймаут не доказывает неверный пароль."
            relayAllocated.containsMatchIn(line) -> "TURN: relay выделен."
            "[КЛИЕНТ] TURN-транспорт: TCP" in line -> "TURN: выбран TCP."
            "[КЛИЕНТ] TURN-транспорт: UDP" in line -> "TURN: выбран UDP."
            "[WRAP] Ключ выведен" in line -> "WRAP: локальная защита подготовлена."
            credentialRequest.containsMatchIn(line) -> "TURN: запрошены учётные данные для звонка."
            credentialsReady.containsMatchIn(line) -> "TURN: учётные данные получены."
            credentialError.find(line)!=null -> "TURN: ошибка получения учётных данных. ${failureReason(line.substringAfter("Ошибка кредов:"))}"
            turnConnected.containsMatchIn(line) -> "TURN: соединение с сервером открыто."
            turnDialError.find(line)!=null -> "TURN: не удалось открыть соединение. ${failureReason(turnDialError.replaceFirst(line,""))}"
            "[DTLS] Рукопожатие" in line -> "DTLS: начато рукопожатие."
            "[DTLS] Соединение установлено" in line -> "DTLS: рукопожатие подтверждено."
            "TURN Allocate:" in line -> turnStatus.find(line)?.groupValues?.get(1)?.let { code ->
                "TURN: получен ответ об ошибке выделения relay (STUN $code)."
            } ?: "TURN: выделение relay не завершилось; код ответа не найден."
            "TURN квота:" in line -> "TURN: сервис исчерпал квоту relay."
            "DTLS хендшейк:" in line -> "DTLS: рукопожатие не завершилось. ${dtlsReason(line.substringAfter("DTLS хендшейк:"))}"
            else -> null
        }
        return label?.takeIf(reported::add)
    }

    companion object {
        private val fixtureRelayLine = Regex("""^(?:\d{4}/\d{2}/\d{2} \d{2}:\d{2}:\d{2}(?:\.\d+)? )?\[СЕССИЯ #(\d{1,6})] Relay: ((?:\d{1,3}\.){3}\d{1,3}):(\d{1,5})$""")
        private val wdttFixtureSuffix = Regex(""" через TURN [^\s]+(?: внутри MASQUE [^\s]+ ✓)?$""")

        internal fun fixtureRelayAllocation(line: String, wdtt: Boolean = false): String? {
            if (line.length > 128) return null
            val relayLine = if (wdtt) {
                val suffix = wdttFixtureSuffix.find(line) ?: return null
                line.substring(0, suffix.range.first)
            } else line
            val match = fixtureRelayLine.matchEntire(relayLine) ?: return null
            val address = RouteRules.literal(match.groupValues[2]) ?: return null
            if (address.address.size != 4 || address.isAnyLocalAddress || address.isLoopbackAddress ||
                address.isMulticastAddress || address.isLinkLocalAddress) return null
            val port = match.groupValues[3].toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            return "${match.groupValues[1]} ${address.hostAddress}:$port"
        }

        @Synchronized internal fun recordFixtureRelay(context: android.content.Context, line: String, wdtt: Boolean = false) {
            if (!BuildConfig.DEBUG || !BuildConfig.ISOLATED_UI_FIXTURE ||
                context.packageName != "org.mcrf.client.onboardingfixture") return
            val allocation = fixtureRelayAllocation(line, wdtt) ?: return
            val armed = java.io.File(context.cacheDir, "teams-relay-qa.armed")
            val output = java.io.File(context.cacheDir, "teams-relay-qa.tuples")
            runCatching {
                if (!armed.isFile || output.length() >= 4096) return
                output.appendText("${android.os.SystemClock.elapsedRealtime()} $allocation\n", Charsets.UTF_8)
            }
        }

        private val relayAllocated=Regex("""\[СЕССИЯ #\d+] Relay:""")
        private val turnStatus=Regex("""\berror\s+([3-6][0-9]{2})\b""",RegexOption.IGNORE_CASE)
        private val credentialRequest=Regex("""\[ГРУППА #\d+] Запрос кредов""")
        private val credentialsReady=Regex("""\[ГРУППА #\d+] Креды OK""")
        private val credentialError=Regex("""\[ГРУППА #\d+] Ошибка кредов:""")
        private val firstGroupCredentialError=Regex("""^(?:\d{4}/\d{2}/\d{2} \d{2}:\d{2}:\d{2}(?:\.\d+)? )?\[ГРУППА #1] Ошибка кредов:""")
        private val turnConnected=Regex("""\[СЕССИЯ #\d+] TURN (?:UDP|TCP) \(""")
        private val turnDialError=Regex("""^.*?подключение TURN (?:UDP|TCP):""",RegexOption.IGNORE_CASE)
        private val httpStatus=Regex("""\bHTTP(?:/\d(?:\.\d)?)?\s+([45]\d{2})\b""",RegexOption.IGNORE_CASE)
        private val vkApiCode=Regex("""\berror_code[:=]\s*(\d{1,5})\b""")

        private fun dtlsReason(reason:String):String {
            val error=reason.lowercase()
            return when {
                "deadline exceeded" in error||"timeout" in error -> "Истёк срок ожидания ответа."
                "connection refused" in error -> "Получен явный отказ в соединении."
                "no route to host" in error||"network is unreachable" in error -> "Нет маршрута до узла."
                "no shared cipher" in error||"no available cipher" in error -> "Стороны не согласовали алгоритм шифрования."
                "certificate" in error||"unknown authority" in error -> "Ошибка проверки сертификата."
                "alert" in error&&"handshake failure" in error -> "Получен ответ об отказе в рукопожатии."
                "connection reset" in error||"unexpected eof" in error -> "Соединение прервалось до завершения рукопожатия."
                else -> "Движок не сообщил точную причину."
            }
        }

        // Group 1 alone owns the initial config request. Its final credential
        // failure is logged only after all supplied reserve calls were tried.
        fun initialCredentialFailure(line:String):CredentialBootstrapFailed? =
            if(line.length<=4096 && firstGroupCredentialError.containsMatchIn(line))
                CredentialBootstrapFailed(failureReason(line.substringAfter("Ошибка кредов:"))) else null

        private fun failureReason(reason:String):String {
            val error=reason.lowercase()
            val status=httpStatus.find(error)?.groupValues?.get(1)
            val vkCode=vkApiCode.find(error)?.groupValues?.get(1)
            return when {
                CarrierFailureDetail.isVkAuthRefusal(reason) -> CarrierFailureDetail.GUEST_VK_REFUSAL
                status!=null -> "Сервис вернул HTTP $status."
                "vk returns error:" in error || "vk call is unavailable" in error ->
                    if(vkCode==null)"VK сообщил, что звонок недоступен."
                    else "VK сообщил, что звонок недоступен (код $vkCode)."
                "vk api error:" in error && vkCode!=null -> "VK вернул ошибку API $vkCode при запросе данных звонка."
                "unexpected anon token response" in error || "missing access_token in response" in error ->
                    "VK не выдал анонимный токен."
                "vk api error:" in error -> "VK вернул ошибку при запросе данных звонка."
                "getanonymoustoken response" in error || "missing token in response" in error ->
                    "VK не выдал токен для звонка."
                "missing session_key in response" in error -> "VK не открыл сессию звонка."
                "missing turn_server in response" in error || "missing username in turn_server" in error ||
                    "missing credential in turn_server" in error -> "VK вернул неполные данные TURN."
                "no valid turn addresses found" in error || "missing or empty urls in turn_server" in error ->
                    "VK не выдал адрес сервера TURN."
                "no such host" in error || "temporary failure in name resolution" in error ->
                    "Не удалось определить адрес сервиса."
                "certificate" in error -> "Не удалось проверить TLS-сертификат."
                "connection refused" in error -> "Сервис отклонил соединение."
                "timeout" in error || "deadline exceeded" in error -> "Истёк срок ожидания."
                else -> "Движок не сообщил точную причину."
            }
        }

        fun prepared(config:JSONObject):String? {
            if(config.optString("type")!="qwdtt")return null
            val mode=config.optString("mode").takeIf {it=="wg"||it=="raw"}?:return null
            val port=config.optInt(if(mode=="raw")"raw_port" else "server_port")
            val peer=config.optString("peer")
            if(port !in 1..65535||!peer.endsWith(":$port")||
                !peer.matches(Regex("""(?:\[[0-9A-Fa-f:.]+]|[A-Za-z0-9.-]{1,253}):\d{1,5}""")))return null
            return "QWDTT передан движку · режим=${mode.uppercase(java.util.Locale.ROOT)} · peer=$peer · порт=$port"
        }
    }
}
