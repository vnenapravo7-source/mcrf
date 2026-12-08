package org.mcrf.client

import org.json.JSONObject

/** Bounded failure-only stderr, never a raw native output/configuration dump. */
internal class CarrierFailureDetail(private val engine:String,profile:JSONObject,extraSecrets:List<String> = emptyList()) {
    companion object {
        private val secretKey=Regex("(?i)password|passwd|token|secret|hash|private|device.?id|salt|credential|authorization|cookie|uuid|username|^user$|socks_user|encryption_key")
        private val privateOutput=Regex("(?i)(?:^|\\s)(?:MCRF_)?CONFIG[:=]|private[_ ]?key|BEGIN.*PRIVATE")
        private val failure=Regex("(?i)error|invalid|fatal|failed|failure|panic|exception|unexpected|unknown (?:flag|argument)|denied|not found|cannot|can't|unavailable|refused|timed? ?out|ошиб|фатал|не удалось")
        private val ansi=Regex("\u001B\\[[0-?]*[ -/]*[@-~]")
        private val infoLevel=Regex("""(?i)^(?:info:\s+|\[info]\s+)""")
        private val controls=Regex("[\\p{Cc}\\p{Cf}]")
        private val vkAuthMarker = Regex("""(?i)\bVK\b[^\r\n]*?\b(?:error_)?code\s*[=:]\s*980\b|\bcall requires auth\b|\banonymous calls are disabled\b|\bANON_BLOCKED\b""")
        private val wdttLegacyBootstrap = Regex("""^(?:\d{4}/\d{2}/\d{2} \d{2}:\d{2}:\d{2}(?:\.\d+)? )?\[ГРУППА #\d+] Стартовые креды не получены:""")
        private val qwdttLegacyRequest = Regex("""(\[ГРУППА #\d+] Запрос кредов) \(хеш: [^\r\n]*""")
        private val vkLegacyPayload = Regex("""(?i) \(resp: |, body: """)
        internal const val GUEST_VK_REFUSAL = "VK требует авторизацию для этого звонка. Гостевой вход отключён."
        private const val ACCOUNT_VK_REFUSAL = "VK отклонил авторизацию для звонка. Проверьте вход в VK."
        internal fun isVkAuthRefusal(text:String) = vkAuthMarker.containsMatchIn(text)
        internal fun hasVkAuthenticationDenial(text:String) = GUEST_VK_REFUSAL in text || ACCOUNT_VK_REFUSAL in text || isVkAuthRefusal(text)
        internal fun privateVkAccountOutput(text:String):Boolean = text.startsWith(VkCallTurnWire.REQUEST) ||
            text.startsWith(VkCallTurnWire.RESPONSE) || ("[VK Auth]" in text &&
            ("Waiting for account TURN creds (link=" in text || "Account TURN creds received for link " in text ||
                "TURN_CREDS rejected: empty fields for link " in text))
        internal fun qwdttDiagnosticText(text:String):String {
            if("[VKCalls] captcha error response:" in text)return "[VKCalls] captcha requested"
            val payload=vkLegacyPayload.find(text)?.range?.first ?: text.length
            return qwdttLegacyRequest.replace(text.take(payload),"\$1")
        }
        internal fun wdttStage(text:String): WdttStage? = when(text) {
            "MCRF_WDTT_STAGE|config-accepted" -> WdttStage("Профиль принят движком")
            "MCRF_WDTT_STAGE|wireguard-config-received" -> WdttStage("Параметры WireGuard получены")
            "MCRF_WDTT_STAGE|workers-ended" -> WdttStage("Все рабочие потоки завершились")
            "MCRF_WDTT_STAGE|stdin-read-failed" -> WdttStage("Ошибка чтения канала управления", true)
            "MCRF_WDTT_STAGE|stdin-closed" -> WdttStage("Канал управления был закрыт", true)
            "MCRF_WDTT_STAGE|stop-requested" -> WdttStage("Движок получил команду остановки", true)
            "MCRF_WDTT_STAGE|parent-exited" -> WdttStage("Родительский процесс завершился", true)
            "MCRF_WDTT_STAGE|turn-bootstrap-failed" -> WdttStage("Не удалось получить данные TURN для запуска", true)
            "MCRF_WDTT_STAGE|wireguard-init-failed" -> WdttStage("Не удалось запустить WireGuard", true)
            else -> if(wdttLegacyBootstrap.containsMatchIn(text)) WdttStage("Не удалось получить данные TURN для запуска", true) else null
        }
    }
    internal data class WdttStage(val summary:String, val terminal:Boolean=false)
    private val vkAuthMode = profile.optString("vk_auth_mode")
    private val profileUsesLegacyAccount = profile.optString("vk_anon_path") == "auto_js"
    private val singleGuestCall = engine in CsqttGenerations.engines + setOf("wdtt", "qwdtt") &&
        vkAuthMode != "auto_js" && !profileUsesLegacyAccount &&
        SwgProfile.callFields(profile).distinct().size == 1
    private var vkAuthFailure: String? = null
    private var csqttConfigUnconfirmed = false

    @Synchronized fun terminalSingleGuestRefusal(): String? =
        vkAuthFailure?.takeIf { singleGuestCall && it == GUEST_VK_REFUSAL }

    @Synchronized fun observedVkRefusal(): String? = vkAuthFailure

    @Synchronized fun observedCsqttConfigTimeout(): Boolean = csqttConfigUnconfirmed

    private fun vkCallRefusal(text: String): String? {
        if (engine !in CsqttGenerations.engines && engine != "wdtt" && engine != "qwdtt") return null
        if (!hasVkAuthenticationDenial(text)) return null
        return if (vkAuthMode == "auto_js" || vkAuthMode.isEmpty() && profileUsesLegacyAccount) {
            ACCOUNT_VK_REFUSAL
        } else {
            GUEST_VK_REFUSAL
        }
    }
    private val secrets=mutableSetOf<String>().apply {
        addAll(extraSecrets.filter(String::isNotEmpty))
        // Traverse lists of outbounds too: optional-core secrets are often nested there.
        val pending=java.util.ArrayDeque<Pair<Any?,Boolean>>()
        pending.add(profile to false)
        while(pending.isNotEmpty()) {
            val (value,sensitive)=pending.removeLast()
            when(value){
                is JSONObject->value.keys().forEach {key->pending.add(value.opt(key) to (sensitive||secretKey.containsMatchIn(key)||engine=="olcrtc"&&key in setOf("key","room","channel")||engine=="xray-primary"&&key=="id"))}
                is org.json.JSONArray->repeat(value.length()){pending.add(value.opt(it) to sensitive)}
                is String->if(sensitive&&value.isNotEmpty())add(value)
            }
        }
    }.sortedByDescending(String::length)
    private val lines=java.util.ArrayDeque<String>()
    private var phaseDetail:String?=null
    private var wdttStopReason:String?=null
    @Synchronized fun offer(raw:String) {
        if(raw.length>4096)return
        // IPC may carry complete profiles, challenge URLs or process-owner tickets.
        // It is not a user-facing diagnostic, even when a payload contains "error".
        val text=diagnosticText(raw)
        if(text.contains(privateOutput)||privateVkAccountOutput(text))return
        if(engine=="wdtt")wdttStage(text)?.let { stage ->
            if(stage.terminal)wdttStopReason=wdttStopReason?:stage.summary else phaseDetail=stage.summary
            vkCallRefusal(text)?.let { vkAuthFailure = it }
            return
        }
        DnsCarrierFailure.stage(engine,text)?.let {phase->phaseDetail=phase;return}
        (OpenFluxFailure.describe(engine,text)?:DnsCarrierFailure.describe(engine,text)?:SstpFailure.describe(engine,text)?:MasterDnsFailure.describe(engine,text)?:CompactProtocolFailure.describe(engine,text))?.let {known->
            if(lines.lastOrNull()!=known){lines.addLast(known);while(lines.size>3)lines.removeFirst()}
            return
        }
        if(text.startsWith("MCRF_")||text.startsWith("CAPTCHA_")||text.startsWith("{")||text.startsWith("[{")||text.startsWith("CONFIG|"))return
        vkCallRefusal(text)?.let { refusal -> vkAuthFailure = refusal; return }
        if (engine in CsqttGenerations.legacyEngines &&
            "FATAL_HANDSHAKE: сервер не подтвердил конфигурацию" in text) {
            csqttConfigUnconfirmed = true
        }
        if(!text.contains(failure))return
        var clean=text
        secrets.forEach {clean=clean.replace(it,"[скрыто]")}
        clean=ClientEvents.redact(clean).replace(controls," ").take(400)
        if(clean.isBlank()||lines.lastOrNull()==clean)return
        lines.addLast(clean);while(lines.size>3)lines.removeFirst()
    }
    @Synchronized fun journalLine(raw:String,allowInfo:Boolean=false):String? {
        if(raw.length>4096)return null
        val text=diagnosticText(raw)
        if(text.contains(privateOutput)||privateVkAccountOutput(text))return null
        if(engine=="wdtt")wdttStage(text)?.let { return listOfNotNull(it.summary, vkCallRefusal(text)).joinToString(" · ") }
        if(text.startsWith("MCRF_")||text.startsWith("CAPTCHA_")||text.startsWith("{")||text.startsWith("[{")||text.startsWith("CONFIG|"))return null
        vkCallRefusal(text)?.let { return it }
        if(!text.contains(failure)&&!text.contains("warning",true)&&!(allowInfo&&infoLevel.containsMatchIn(text)))return null
        var clean=text
        secrets.forEach {clean=clean.replace(it,"[скрыто]")}
        return ClientEvents.redact(clean).replace(controls," ").take(400).takeIf {it.isNotBlank()}
    }
    private fun diagnosticText(raw:String):String = raw.replace(ansi,"").trim().let {
        if(engine=="qwdtt")qwdttDiagnosticText(it) else it
    }
    @Synchronized fun describe(stage:String,exit:Int?):String {
        val code=exit?.let {"код завершения=$it"}?:"код завершения ещё недоступен"
        val reason=if(lines.isEmpty())phaseDetail?.let {"последний этап: $it"}?:"дочерний процесс не сообщил причину"else lines.joinToString(" | ")+phaseDetail?.let {" | последний этап: $it"}.orEmpty()
        val mainReasons = listOfNotNull(vkAuthFailure, wdttStopReason)
        val details = if (mainReasons.isEmpty()) reason else (mainReasons + listOfNotNull(reason.takeIf { lines.isNotEmpty() || phaseDetail != null })).joinToString(" | ")
        return "${engine.uppercase(java.util.Locale.ROOT)} · $stage · $code · $details"
    }
}
