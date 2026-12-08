package org.mcrf.client

/** Strict module DTO: never retain/display arbitrary module replies. */
internal data class TrafficProbeOutcome(val code: String, val delayMs: Long? = null) {
    val successful get() = code == "OK"
    val description get() = when(code) {
        "OK" -> "контрольный HTTP(S)-запрос выполнен · $delayMs мс"
        "DNS" -> "ошибка DNS: движок не смог разрешить имя при контрольном запросе"
        "TLS" -> "ошибка TLS или проверки сертификата при контрольном запросе"
        "NETWORK" -> "сеть недоступна или отсутствует маршрут"
        "REFUSED" -> "соединение отклонено удалённым узлом или промежуточным выходом"
        "TIMEOUT" -> "истекло время контрольного запроса; точная причина не установлена"
        "CLOSED" -> "соединение закрыто или сброшено до завершения запроса"
        "AUTH" -> "ошибка авторизации в цепочке выхода; проверьте актуальность профиля"
        "HTTP" -> "контрольный узел или промежуточный выход вернул неподходящий HTTP-ответ"
        "CANCELLED" -> "движок отменил контрольный запрос; источник отмены не указан"
        "LEGACY" -> "ответ не получен; установленный движок не передаёт категорию ошибки"
        else -> "ответ не получен; движок не сообщил распознаваемую причину"
    }
    companion object {
        private val failures = setOf("DNS", "TLS", "NETWORK", "REFUSED", "TIMEOUT", "CLOSED", "AUTH", "HTTP", "CANCELLED", "UNKNOWN", "LEGACY")
        /** Diagnostic labels are a fixed vocabulary independent of the module's raw reply. */
        fun debugCategory(code: String): String = if (code == "OK" || code in failures) code else "UNKNOWN"
        fun parse(raw: String?): TrafficProbeOutcome {
            if(raw != null && raw.length <= 32 && raw.startsWith("OK:")) {
                val number = raw.substring(3)
                if(number.matches(Regex("[0-9]{1,10}"))) return TrafficProbeOutcome("OK", number.toLong())
            }
            return TrafficProbeOutcome(raw?.takeIf {it in failures} ?: "UNKNOWN")
        }
    }
}
