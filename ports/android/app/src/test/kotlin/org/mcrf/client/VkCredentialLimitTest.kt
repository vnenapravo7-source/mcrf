package org.mcrf.client

import org.junit.Assert.*
import org.junit.Test

class VkCredentialLimitTest {
    @Test fun afterFloodOnlySuccessfulProbeFromCurrentEpochIsAdmitted() {
        assertTrue(VkCredentialBackoffStore.acceptsPing("current","current",false))
        assertFalse(VkCredentialBackoffStore.acceptsPing("current","current",true))
        assertFalse(VkCredentialBackoffStore.acceptsPing("old","current",false))
        assertFalse(VkCredentialBackoffStore.acceptsPing(null,"current",false))
    }
    @Test fun postFloodPingAppliesOnlyToSameNormalizedServerAndPort() {
        fun key(host:String,port:Int)=VkCredentialBackoffStore.serverKey(org.json.JSONObject().put("server",host).put("server_port",port))
        assertEquals(key("EXAMPLE.test.",443),key("example.test",443))
        assertNotEquals(key("example.test",443),key("example.test",444))
        assertNotEquals(key("example.test",443),key("another.test",443))
    }
    @Test fun installedNativeFloodAndRateLimitHaveConciseSecretFreeFeedback() {
        val flood="[КРЕД #6] Ошибка: Ваш IP-адрес сети получил Flood ограничение (error_code=9) — режимы работы Капча и Авто временно заблокированы VK. Пауза 60 секунд до следующей попытки. (Flood control). Повторяем через 30s..."
        val rate="[КРЕД #2] Ошибка: Превышен лимит запросов VK (Rate limit: error_code=6). Пауза 30 секунд до следующей попытки. (Rate limit exceeded)"
        for(line in listOf(flood,rate)) {
            val result=requireNotNull(VkCredentialLimit.read(line))
            assertEquals(result,VkCredentialLimit.read("[CSQTT] child error: $line"))
            assertEquals(VkCredentialLimit.NETWORK_MESSAGE,VkCredentialLimit.Blocked(result).message)
            assertFalse(result.explanation().contains("#"))
            assertFalse(result.explanation().contains("ready"))
        }
        assertEquals(60,VkCredentialLimit.read(flood)!!.seconds)
        assertEquals(VkCredentialLimit.Kind.RATE,VkCredentialLimit.read(rate)!!.kind)
    }
    @Test fun allGenerationsShareTypedEventsAndLegacyVkApiCodes() {
        for(kind in VkCredentialLimit.Kind.values())assertEquals(kind,VkCredentialLimit.read("MCRF_VK_LIMIT|${kind.name}|60")!!.kind)
        assertEquals(VkCredentialLimit.Kind.FLOOD,VkCredentialLimit.read("[CSQTT] child error: MCRF_VK_LIMIT|FLOOD|60")!!.kind)
        assertEquals(VkCredentialLimit.Kind.FLOOD,VkCredentialLimit.read("[STREAM 100] [VK Auth] Failed: VK API error: error_code=9 Flood control")!!.kind)
        for(code in listOf(6,29))assertEquals(VkCredentialLimit.Kind.RATE,VkCredentialLimit.read("[КРЕД #2] Ошибка: VK returns error: Rate limit exceeded (error_code=$code)")!!.kind)
    }
    @Test fun neverTurnsUnrelatedProtocolOrHttpErrorsIntoVkCooldown() {
        for(line in listOf("HTTP 429","HTTP 503", "FATAL_PROTOCOL: 9", "error_code=9", "[КРЕД #2] Ошибка: handshake rejected", "[КРЕД #2] Ошибка: VK API error: error_code=951", "MCRF_VK_LIMIT|RATE|3601", "MCRF_VK_LIMIT|RATE|0", "MCRF_VK_LIMIT|UNKNOWN|60"))assertNull(line,VkCredentialLimit.read(line))
    }
    @Test fun syntheticLocalLockoutCannotSlideCooldownForward() {
        for(message in listOf("активна глобальная пауза лимита запросов", "активна общая пауза VK; новый запрос не отправлен"))
            assertNull(VkCredentialLimit.read("[КРЕД #2] Ошибка: Превышен лимит запросов VK (Rate limit: error_code=0). Пауза 30 секунд до следующей попытки. ($message)"))
        val pause=VkCredentialPause.start(VkCredentialLimit(VkCredentialLimit.Kind.FLOOD,60),100000,1000)
        assertEquals(30,pause.remaining(130000,31000)!!.seconds)
        assertNull(pause.remaining(160000,61000))
        assertEquals(61,pause.remaining(170000,10)!!.seconds) // Store must rebase a changed boot; wall alone cannot expire it.
    }
    @Test fun deadlineRoundsUpAndCannotGrowOnClockRollback() {
        val pause=VkCredentialPause.start(VkCredentialLimit(VkCredentialLimit.Kind.RATE,30),100000,1000)
        assertEquals(1,pause.remaining(129999,30999)!!.seconds)
        assertEquals(10,pause.remaining(90000,21000)!!.seconds)
        assertEquals(10,pause.remaining(90000000,21000)!!.seconds)
        assertNull(pause.remaining(90000,31000))
    }
}
