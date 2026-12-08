package org.mcrf.client

import org.junit.Assert.*
import org.junit.Test

class LogTimelineTest {
    @Test fun groupsAnInstallationWithItsResultAndKeepsRetriesSeparate() {
        val text="""
            2026-11-26 12:00:00 [Установка движка] steer · APK 18 · Начата загрузка APK
            2026-11-26 12:00:01 [Движки] Проверка обновлений · версия каталога 1
            2026-11-26 12:00:02 [Установка движка] steer · APK 18 · APK передан Android · запрос=36000
            2026-11-26 12:00:03 [Установка движка] Ошибка установки · запрос=36000 · INSTALL_RESULT=-22
            2026-11-26 12:00:04 [Ошибка] Android отклонил операцию с движком steer. Повторная установка доступна.
            2026-11-26 12:00:05 [Установка движка] steer · APK 18 · Начата загрузка APK
            2026-11-26 12:00:06 [Установка движка] steer · APK 18 · APK передан Android · запрос=36001
            2026-11-26 12:00:07 [Установка движка] steer · APK 18 · Успешно: нужный движок доступен · запрос=36001
        """.trimIndent()
        val raw=LogEntries.read(text)
        val groups=LogTimeline.build(raw)
        assertEquals(listOf("Движок установлен · STEER","Не удалось установить движок · STEER","Проверены обновления движков"),
            groups.map {it.summary.message})
        assertEquals(listOf(3,4,1),groups.map {it.events.size})
        assertTrue(groups[1].matches(LogEntries.Group.PROBLEMS))
        val export=LogEntries.exportSelection(raw,LogEntries.Group.PROBLEMS,"Android 17")
        assertTrue(export.contains("Начата загрузка APK"))
        assertTrue(export.contains("INSTALL_RESULT=-22"))
        assertFalse(export.contains("36001"))
    }

    @Test fun groupsAnUnknownAndroidResultWithItsExactRequestAsAProblem() {
        val raw = LogEntries.read("""
            2026-11-26 12:00:01 [Установка движка] steer · APK передан Android · запрос=36000
            2026-11-26 12:00:02 [Установка движка] Неизвестный результат Android · запрос=36000 · ActivityResult=42
        """.trimIndent())
        val group = LogTimeline.build(raw).single()
        assertEquals("Не удалось подтвердить установку движка · STEER",group.summary.message)
        assertEquals(2,group.events.size)
        assertTrue(group.matches(LogEntries.Group.PROBLEMS))
    }

    @Test fun groupsTransferAttemptsAndUsesTheConfirmedOutcome() {
        val raw=LogEntries.read("""
            2026-11-26 12:00:00 [Восстановление] CONNECTING · READY · попытка 0
            2026-11-26 12:00:01 [Тайминги] worker_validate=9ms
            2026-11-26 12:00:02 [Клиент] Системный VPN создан; передача данных ещё не подтверждена
            2026-11-26 12:00:02 [Клиент] Системный VPN подключён
            2026-11-26 12:00:04 [Проверка трафика] Проверка передачи данных после запуска
            2026-11-26 12:00:05 [Проверка трафика] Вход системного VPN · google-site · ошибка · TLS=ERROR
            2026-11-26 12:00:06 [Проверка трафика] Вход системного VPN · cloudflare-site · ответ получен · HTTP 200
            2026-11-26 12:00:07 [Проверка трафика] Итог проверки сайтов: системный VPN передал HTTPS-запрос и получил ответ.
            2026-11-26 12:00:08 [Восстановление] STOPPED · MANUAL_STOP · попытка 0
            2026-11-26 12:00:09 [Клиент] Соединение остановлено; очередь пройдена за 4 мс
        """.trimIndent())
        val groups=LogTimeline.build(raw)
        assertEquals(listOf("Соединение отключено","VPN подключён, сайты отвечают"),groups.map {it.summary.message})
        assertEquals(raw.size,groups.sumOf {it.events.size})
        assertFalse(groups[1].matches(LogEntries.Group.PROBLEMS))
        assertTrue(groups[1].events.any {it.details.contains("TLS=ERROR")})
    }

    @Test fun groupsRealStartupAndStopDiagnosticsWhileKeepingRawEvidence() {
        val raw=LogEntries.read("""
            2026-11-26 12:00:00 [Восстановление] IDLE · READY · попытка 0
            2026-11-26 12:00:00 [Восстановление] CONNECTING · READY · попытка 0
            2026-11-26 12:00:01 [Движки] Запуск · MCRF 2.0.2; API 37; основной=sing-box; режим=VPN; маршруты=true
            2026-11-26 12:00:02 [Движки] QWDTT · +20 мс · Подготовка транспорта; лимит сети 60000 мс; замер=false
            2026-11-26 12:00:03 [Настройки подключения] Сессия 667/1/51 · сохранённые настройки
            2026-11-26 12:01:01 [Тайминги] carrier_start=59000ms
            2026-11-26 12:01:03 [Клиент] Системный VPN создан; передача данных ещё не подтверждена
            2026-11-26 12:01:04 [Восстановление] CONNECTED · READY · попытка 0
            2026-11-26 12:01:05 [Проверка трафика] Проверка передачи данных после запуска
            2026-11-26 12:01:06 [Проверка трафика] Итог проверки сайтов: ошибка через системный VPN; уточняем этап на входе и выходе движка.
            2026-11-26 12:01:07 [Проверка трафика] Контрольный узел 1, выход по умолчанию: успех · HTTP 204.
            2026-11-26 12:04:01 [Восстановление] STOPPED · MANUAL_STOP · попытка 0
            2026-11-26 12:04:01 [Клиент] Остановка: очередь службы пройдена за 2 мс
            2026-11-26 12:04:02 [Движки] QWDTT · Остановка: процесс ещё работает; мягкий лимит 10 с.
            2026-11-26 12:04:04 [Движки] QWDTT · Остановка: завершение процесса подтверждено за 2000 мс
            2026-11-26 12:04:04 [Клиент] Соединение остановлено; ресурсы освобождены
        """.trimIndent())
        val groups=LogTimeline.build(raw)
        assertEquals(listOf("Соединение отключено","VPN подключён, сайты не ответили на проверку"),groups.map {it.summary.message})
        assertEquals(raw.size,groups.sumOf {it.events.size})
        assertTrue(groups.last().matches(LogEntries.Group.PROBLEMS))
        assertTrue(LogEntries.exportSelection(raw,LogEntries.Group.PROBLEMS,"fixture").contains("лимит сети 60000 мс"))
        assertEquals("на подключение отведено 60 с; ждём завершения до 10 с.",
            LogMessagePresentation.detail("лимит сети 60000 мс; мягкий лимит 10 с."))
    }

    @Test fun reconnectAndRapidManualStopsRemainSeparateAndDoNotInventSuccess() {
        val raw=LogEntries.read("""
            2026-11-26 12:00:00 [Восстановление] CONNECTING · READY · попытка 0
            2026-11-26 12:00:01 [Восстановление] CONNECTED · READY · попытка 0
            2026-11-26 12:00:02 [Восстановление] RECONNECTING · NETWORK_CHANGED · попытка 1
            2026-11-26 12:00:03 [Восстановление] FAILED · TIMEOUT · попытка 1
            2026-11-26 12:00:04 [Восстановление] STOPPED · MANUAL_STOP · попытка 0
            2026-11-26 12:00:05 [Клиент] Соединение остановлено; ресурсы освобождены
            2026-11-26 12:00:06 [Клиент] Остановка: очередь службы пройдена за 2 мс
        """.trimIndent())
        val groups=LogTimeline.build(raw)
        assertEquals(listOf("Отключаем соединение","Соединение отключено","Не удалось подключиться","VPN подключён"),
            groups.map {it.summary.message})
    }

    @Test fun snapshotsOfOneConnectionShareOneGroup() {
        val rows=LogEntries.read("""
            2026-11-26 12:00:00 [Настройки подключения] Сессия 667/1/51 · сохранённые настройки
            2026-11-26 12:00:00 [Правила маршрутизации] Сессия 667/1/52 · фактические правила
            2026-11-26 12:00:04 [Настройки подключения] Сессия 667/2/88 · новые настройки
        """.trimIndent())
        val groups=LogTimeline.build(rows)
        assertEquals(listOf(1,2),groups.map {it.events.size})
        assertEquals("Правила и настройки VPN",groups.last().summary.message)
    }

    @Test fun engineOutputUsesLifecycleGroupsAndPreservesProblemDetails() {
        val rows=LogEntries.read("""
            2026-11-26 12:00:00 [Восстановление] CONNECTING · READY · попытка 0
            2026-11-26 12:00:01 [Движок: QWDTT] fixture transport initialized
            2026-11-26 12:00:02 [Восстановление] CONNECTED · READY · попытка 0
            2026-11-26 12:00:03 [Движок: SING-BOX] FAILED · fixture internal dial
            2026-11-26 12:00:04 [Восстановление] STOPPED · MANUAL_STOP · попытка 0
            2026-11-26 12:00:05 [Движок: SING-BOX] warn: fixture cleanup timeout
            2026-11-26 12:00:06 [Клиент] Соединение остановлено; ресурсы освобождены
        """.trimIndent())
        val groups=LogTimeline.build(rows)
        assertEquals(2,groups.size)
        val (stop,connection)=groups
        assertEquals(rows,stop.events+connection.events)
        assertEquals("Соединение отключено · предупреждения движка",stop.summary.message)
        assertEquals("VPN подключён · ошибки движка",connection.summary.message)
        assertEquals(LogEntries.Level.WARNING,stop.summary.level)
        assertEquals(LogEntries.Level.ERROR,connection.summary.level)
        assertTrue(connection.matches(LogEntries.Group.PROBLEMS))
        val output=LogEntries.filter(rows,LogEntries.Group.RAW_ENGINE)
        assertEquals(3,output.size)
        val problems=LogEntries.exportSelection(rows,LogEntries.Group.PROBLEMS,"fixture")
        output.forEach {assertTrue(problems.contains(it.details))}
        assertEquals(output.joinToString("\n"){it.details},LogEntries.exportSelection(rows,LogEntries.Group.RAW_ENGINE,""))
    }

    @Test fun engineOutputWithoutLifecycleIsGroupedByEngineAndPreservesEachRow() {
        val rows=LogEntries.read("""
            2026-11-26 12:00:00 [Восстановление] IDLE · READY · попытка 0
            2026-11-26 12:00:01 [Движок: SING-BOX] error: fixture failed
            2026-11-26 12:00:02 [Xray] fixture legacy output
            2026-11-26 12:00:03 [Движок: SING-BOX] fixture next line
            2026-11-26 12:00:04 [Движок: XRAY] fixture current output
        """.trimIndent())
        val groups=LogTimeline.build(rows)
        assertEquals(listOf("Вывод движка · XRAY","Вывод движка · SING-BOX","Служба VPN готова"),
            groups.map {it.summary.message})
        assertEquals(listOf(LogEntries.Level.INFO,LogEntries.Level.ERROR,LogEntries.Level.INFO),
            groups.map {it.summary.level})
        assertEquals(rows.toSet(),groups.flatMap {it.events}.toSet())
        assertEquals(rows.size,groups.sumOf {it.events.size})
    }
}
