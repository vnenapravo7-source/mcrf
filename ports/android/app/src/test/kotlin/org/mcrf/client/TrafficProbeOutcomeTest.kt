package org.mcrf.client

import org.junit.Assert.*
import org.junit.Test

class TrafficProbeOutcomeTest {
    @Test fun debugLabelsOnlyUseKnownCategories() {
        assertEquals("OK", TrafficProbeOutcome.debugCategory("OK"))
        assertEquals("TIMEOUT", TrafficProbeOutcome.debugCategory("TIMEOUT"))
        assertEquals("TLS", TrafficProbeOutcome.debugCategory("TLS"))
        assertEquals("UNKNOWN", TrafficProbeOutcome.debugCategory("TLS token=secret"))
        assertEquals("UNKNOWN", TrafficProbeOutcome.debugCategory("OK:123"))
    }

    @Test fun strictReplyNeverIncludesNativeSecrets() {
        for(raw in listOf("DNS token=secret", "OK:-1", "OK:1\npassword=secret", "OK:999999999999999999999", "OK:1.5", "OK:")) {
            val outcome=TrafficProbeOutcome.parse(raw)
            assertEquals("UNKNOWN",outcome.code)
            assertFalse(outcome.description.contains("secret"))
            assertNull(outcome.delayMs)
        }
        assertEquals(TrafficProbeOutcome("OK",12),TrafficProbeOutcome.parse("OK:12"))
        for(code in listOf("DNS","TLS","NETWORK","REFUSED","TIMEOUT","CLOSED","AUTH","HTTP","UNKNOWN","LEGACY"))
            assertEquals(code,TrafficProbeOutcome.parse(code).code)
    }
    @Test fun categoriesRemainInTheExportedLog() {
        val entry=LogEntries.parse("2026-11-25 20:00:00 [Проверка трафика] Контрольный узел 1: ошибка · ошибка DNS: движок не смог разрешить имя при контрольном запросе.")
        assertEquals(LogEntries.Kind.CONNECTION,entry.kind)
        assertEquals(LogEntries.Level.ERROR,entry.level)
        assertTrue(entry.message.contains("контрольном запросе"))
        assertTrue(LogEntries.export(listOf(entry),"test").contains("ошибка DNS"))
    }
    @Test fun createdTunDoesNotClaimSuccess() {
        val entry=LogEntries.parse("2026-11-25 20:00:00 [Клиент] Системный VPN создан; передача данных ещё не подтверждена")
        assertEquals(LogEntries.Level.INFO,entry.level)
    }
}
