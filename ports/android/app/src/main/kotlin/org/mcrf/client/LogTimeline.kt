package org.mcrf.client

import java.time.Duration
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** Compact view of the journal. Each group keeps the original rows for details and export. */
internal object LogTimeline {
    data class Group(val summary:LogEntries.Entry,val events:List<LogEntries.Entry>) {
        fun matches(filter:LogEntries.Group):Boolean =
            if(filter==LogEntries.Group.PROBLEMS)LogEntries.matches(summary,filter)
            else events.any {LogEntries.matches(it,filter)}

    }

    data class DisplayRow(val group:Group,val detail:LogEntries.Entry?=null)

    fun displayRows(groups:List<Group>,expanded:Boolean):List<DisplayRow> = buildList {
        for(group in groups) {
            add(DisplayRow(group))
            if(expanded)for(event in group.events.asReversed())add(DisplayRow(group,event))
        }
    }

    private enum class Topic(val windowSeconds:Long) {
        INSTALL(180), CONNECTION(240), STOP(45), CARRIER_STOP(30), TRAFFIC(40), SETTINGS(12), UPDATES(15),
        ENGINE_OUTPUT(30), OTHER(5)
    }

    private data class Key(val topic:Topic,val identity:String="")
    private class Pending(val key:Key,var at:LocalDateTime?) {
        val events=mutableListOf<LogEntries.Entry>()
        var lastIndex=0
        var startSeen=false
        var engineLaunchSeen=false
        var connected=false
        var finished=false
        var routingSession:String?=null
    }

    private val clock=DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss",java.util.Locale.ROOT)
    private val request=Regex("""(?<![\p{L}\p{N}_])запрос=([0-9]{1,6})(?![0-9])""")
    private val engine=Regex("""^([a-z0-9][a-z0-9.-]{0,30}) · """,RegexOption.IGNORE_CASE)
    private val legacyInstallFailure=Regex("""^Android отклонил операцию с движком ([a-z0-9-]+)\.""")
    private val session=Regex("""^Сессия (\d+/\d+)/\d+ · """)
    private val connectionKey=Key(Topic.CONNECTION)
    private val stopKey=Key(Topic.STOP)
    private val connectionMarkers=listOf("Этап:","Ошибка подключения:","Системный VPN подключён","Системный VPN создан",
        "VPN подключён","Локальный прокси запущен","Прокси подключён","Автовыбор БС:")
    private val carrierMarker=Regex("""^[A-Z0-9-]+ · (?:\+\d+ мс|Остановка:|Подготовка транспорта|QWDTT|TURN:|WRAP|DTLS:)""")

    private fun Pending?.near(at:LocalDateTime?,seconds:Long):Boolean =
        at!=null && this?.at?.let {Duration.between(it,at).seconds in 0..seconds}==true

    private fun connected(body:String)=body.startsWith("CONNECTED ·")||body.startsWith("Системный VPN подключён")||
        body.startsWith("VPN подключён")||body.startsWith("Системный VPN создан")||
        body.startsWith("БС подключён самостоятельно")||body.startsWith("Локальный прокси запущен")||
        body.startsWith("Прокси подключён")||body.startsWith("Транспорт подключён через маршрутизацию БС")

    private fun failed(body:String)=body.startsWith("FAILED ·")||body.startsWith("Ошибка подключения:")

    fun build(rows:List<LogEntries.Entry>):List<Group> {
        val pending=mutableMapOf<Key,Pending>()
        val groups=mutableListOf<Pending>()
        val installs=mutableMapOf<String,Pending>()
        for((index,row) in rows.asReversed().withIndex()) {
            val body=LogEntries.detailParts(row.details).second
            val ownKey=key(row,body)
            val at=if(row.timestamp=="—")null else runCatching {LocalDateTime.parse(row.timestamp,clock)}.getOrNull()
            val connection=pending[connectionKey]
            val activeConnection=connection.near(at,Topic.CONNECTION.windowSeconds)
            val key=when(ownKey.topic) {
                Topic.ENGINE_OUTPUT -> when {
                    pending[stopKey].near(at,Topic.STOP.windowSeconds) -> stopKey
                    activeConnection&&connection!=null&&
                        (connection.startSeen||connection.engineLaunchSeen||connection.finished) -> connectionKey
                    else -> ownKey
                }
                Topic.TRAFFIC -> if(activeConnection&&connection?.connected==true)connectionKey else ownKey
                Topic.SETTINGS -> if(activeConnection&&
                    (connection?.routingSession==null||connection.routingSession==ownKey.identity))connectionKey else ownKey
                Topic.CARRIER_STOP -> when {
                    pending[stopKey].near(at,Topic.STOP.windowSeconds) -> stopKey
                    activeConnection&&connection?.finished!=true -> connectionKey
                    else -> ownKey
                }
                else -> ownKey
            }
            val requestId=if(key.topic==Topic.INSTALL)request.find(body)?.groupValues?.get(1) else null
            val current=requestId?.let(installs::get) ?: pending[key]
            val startsConnection=ownKey==connectionKey&&
                (body.startsWith("CONNECTING ·")||body.startsWith("RECONNECTING ·"))
            val startsAnother=key.topic==Topic.INSTALL &&
                (body.contains("Начата загрузка APK") && current?.events?.any {it.details.contains("Начата загрузка APK")}==true ||
                    body.contains("APK передан Android") && current?.events?.any {it.details.contains("APK передан Android")}==true)
                || key.topic==Topic.TRAFFIC && body.startsWith("Проверка передачи данных после запуска")
                || startsConnection&&(current?.finished==true||body.startsWith("CONNECTING ·")&&current?.startSeen==true)
                || key==stopKey&&current?.finished==true&&ownKey.topic==Topic.STOP
            val nearby=current.near(at,key.topic.windowSeconds)
            val group=if(current!=null && nearby && !startsAnother)current else Pending(key,at).also {
                groups.add(it)
                pending[key]=it
            }
            if(requestId!=null)installs[requestId]=group
            if(key==connectionKey&&ownKey.topic!=Topic.ENGINE_OUTPUT) {
                if(startsConnection)group.startSeen=true
                if(row.source=="Движки"&&body.startsWith("Запуск · MCRF"))group.engineLaunchSeen=true
                if(connected(body)){group.connected=true;group.finished=true}
                if(failed(body)){group.connected=false;group.finished=true}
                if(ownKey.topic==Topic.SETTINGS&&ownKey.identity.isNotEmpty())group.routingSession=ownKey.identity
                pending.remove(stopKey)
            }
            if(key==stopKey&&ownKey.topic!=Topic.ENGINE_OUTPUT) {
                pending.remove(connectionKey)
                if(body.startsWith("Соединение остановлено;"))group.finished=true
            }
            group.events.add(row)
            // Continuous engine output must not extend the lifecycle's association window.
            if(ownKey.topic!=Topic.ENGINE_OUTPUT||key==ownKey)group.at=at
            group.lastIndex=index
        }
        return groups.sortedByDescending {it.lastIndex}.map {group ->
            val events=group.events.asReversed()
            Group(summarize(group.key,events),events)
        }
    }

    private fun key(row:LogEntries.Entry,body:String):Key {
        val previousInstall=if(row.source=="Ошибка")legacyInstallFailure.find(body)?.groupValues?.get(1) else null
        return when {
            EngineOutputJournal.isOutput(row.source,body) ->
                Key(Topic.ENGINE_OUTPUT,row.source.substringAfter(": ").uppercase(java.util.Locale.ROOT))
            row.source=="Установка движка" -> Key(Topic.INSTALL,engine.find(body)?.groupValues?.get(1).orEmpty())
            previousInstall!=null -> Key(Topic.INSTALL,previousInstall)
            row.source=="Проверка трафика" -> Key(Topic.TRAFFIC)
            row.source=="Правила маршрутизации" || row.source=="Настройки подключения" ->
                Key(Topic.SETTINGS,session.find(body)?.groupValues?.get(1).orEmpty())
            (row.source=="Восстановление"&&body.startsWith("STOPPED ·")) ||
                body.startsWith("Остановка: очередь службы") || body.startsWith("Соединение остановлено;") -> stopKey
            row.source=="Движки"&&" · Остановка:" in body -> Key(Topic.CARRIER_STOP)
            row.source=="Восстановление" || row.source=="Тайминги" ||
                row.source=="Движки"&&(carrierMarker.containsMatchIn(body)||body.startsWith("Запуск · MCRF")||
                    body.startsWith("БС подключён самостоятельно")||body.startsWith("Транспорт подключён через маршрутизацию БС")||
                    body.startsWith("Туннель сохранён:")) ||
                row.source=="Ядро"&&row.level==LogEntries.Level.DEBUG ||
                row.source in setOf("Клиент","Ошибка")&&connectionMarkers.any(body::startsWith) -> connectionKey
            row.source=="Движки"&&body.startsWith("Проверка обновлений") -> Key(Topic.UPDATES)
            else -> Key(Topic.OTHER,"${row.source}|${row.level}|${row.message}")
        }
    }

    private fun summarize(key:Key,events:List<LogEntries.Entry>):LogEntries.Entry {
        val latest=events.first()
        val (output,lifecycle)=events.partition {EngineOutputJournal.isOutput(it.source,LogEntries.detailParts(it.details).second)}
        val bodies=lifecycle.map {LogEntries.detailParts(it.details).second}
        fun has(mark:String)=bodies.any {it.contains(mark)}
        val failure=lifecycle.any {it.level==LogEntries.Level.ERROR}
        val outputProblem=when {
            output.any {it.level==LogEntries.Level.ERROR} -> LogEntries.Level.ERROR
            output.any {it.level==LogEntries.Level.WARNING} -> LogEntries.Level.WARNING
            else -> null
        }
        val summary=when(key.topic) {
            Topic.INSTALL -> {
                val engineName=key.identity.takeIf(String::isNotEmpty)?.uppercase(java.util.Locale.ROOT)
                val title=when {
                    has("Успешно: нужный движок доступен") -> "Движок установлен" to LogEntries.Level.SUCCESS
                    has("Неизвестный результат Android") -> "Не удалось подтвердить установку движка" to LogEntries.Level.ERROR
                    failure || has("Android не выдал разрешение") ||
                        has("Android отклонил операцию с движком") -> "Не удалось установить движок" to LogEntries.Level.ERROR
                    has("Android вернул отмену") -> "Установка отменена" to LogEntries.Level.INFO
                    has("APK передан Android") -> "Движок передан установщику Android" to LogEntries.Level.INFO
                    else -> "Подготовка движка к установке" to LogEntries.Level.INFO
                }
                (title.first+(engineName?.let {" · $it"}?:"")) to title.second
            }
            Topic.CONNECTION -> connectionSummary(bodies,failure)
            Topic.STOP -> when {
                has("ANDROID_REVOKE") -> "Android отключил VPN" to LogEntries.Level.WARNING
                has("Соединение остановлено;") -> "Соединение отключено" to LogEntries.Level.INFO
                else -> "Отключаем соединение" to LogEntries.Level.INFO
            }
            Topic.CARRIER_STOP -> when {
                has("принудительное завершение=да") -> "Движок остановлен принудительно" to LogEntries.Level.WARNING
                has("завершение процесса подтверждено") -> "Движок остановлен" to LogEntries.Level.INFO
                else -> "Останавливаем движок" to LogEntries.Level.INFO
            }
            Topic.TRAFFIC -> when {
                has("системный VPN передал HTTPS-запрос и получил ответ") -> "Проверка сайтов через VPN прошла" to LogEntries.Level.SUCCESS
                has("Итог проверки сайтов: ошибка через системный VPN") -> "Сайты через VPN не ответили на проверку" to LogEntries.Level.ERROR
                has("не завершена") || has("истекло общее время") -> "Проверка сайтов не завершилась" to LogEntries.Level.WARNING
                has("ответ получен") || has("выход по умолчанию: успех") -> "Проверка через движок прошла" to LogEntries.Level.SUCCESS
                failure -> "Не удалось проверить доступ к сайтам" to LogEntries.Level.ERROR
                has("проверка пропущена") -> "Системный VPN не удалось проверить" to LogEntries.Level.INFO
                else -> "Проверяем доступ к сайтам" to LogEntries.Level.INFO
            }
            Topic.SETTINGS -> "Правила и настройки VPN" to LogEntries.Level.INFO
            Topic.ENGINE_OUTPUT -> "Вывод движка · ${key.identity}" to (outputProblem?:LogEntries.Level.INFO)
            Topic.UPDATES -> if(failure)"Не удалось проверить обновления движков" to LogEntries.Level.ERROR
                else "Проверены обновления движков" to LogEntries.Level.INFO
            Topic.OTHER -> latest.message to latest.level
        }
        val category=when(key.topic) {
            Topic.INSTALL,Topic.UPDATES,Topic.CARRIER_STOP,Topic.ENGINE_OUTPUT -> LogEntries.Kind.ENGINE
            Topic.CONNECTION,Topic.STOP,Topic.TRAFFIC -> LogEntries.Kind.CONNECTION
            Topic.SETTINGS -> LogEntries.Kind.ROUTING
            Topic.OTHER -> latest.kind
        }
        if(outputProblem!=null&&summary.second!=LogEntries.Level.ERROR&&summary.second!=outputProblem) {
            val suffix=if(outputProblem==LogEntries.Level.ERROR)"ошибки движка" else "предупреждения движка"
            return latest.copy(message="${summary.first} · $suffix",level=outputProblem,kind=category)
        }
        return latest.copy(message=summary.first,level=summary.second,kind=category)
    }

    private fun connectionSummary(bodies:List<String>,failure:Boolean):Pair<String,LogEntries.Level> {
        val proxy=bodies.any {it.startsWith("Локальный прокси запущен")||it.startsWith("Прокси подключён")||
            it.startsWith("Запуск · MCRF")&&"; режим=прокси;" in it}
        val status=bodies.firstOrNull {connected(it)||failed(it)||it.startsWith("BACKOFF ·")||it.startsWith("RECONNECTING ·")}
        val sites=bodies.firstOrNull {it.startsWith("Итог проверки сайтов:")}
        return when {
            status?.startsWith("BACKOFF ·")==true -> "Повторим подключение" to LogEntries.Level.WARNING
            status?.startsWith("RECONNECTING ·")==true -> "Переподключаемся" to LogEntries.Level.INFO
            status?.let(::failed)==true||status==null&&failure ->
                (if(proxy)"Не удалось запустить прокси"else"Не удалось подключиться") to LogEntries.Level.ERROR
            status!=null -> when {
                sites?.contains("ошибка через системный VPN")==true ->
                    "VPN подключён, сайты не ответили на проверку" to LogEntries.Level.ERROR
                sites?.contains("системный VPN передал HTTPS-запрос и получил ответ")==true ->
                    "VPN подключён, сайты отвечают" to LogEntries.Level.SUCCESS
                proxy -> "Прокси запущен" to LogEntries.Level.SUCCESS
                status.startsWith("Системный VPN создан") -> "VPN запущен, проверяем сайты" to LogEntries.Level.INFO
                else -> "VPN подключён" to LogEntries.Level.SUCCESS
            }
            bodies.all {it.startsWith("IDLE · READY")} -> "Служба VPN готова" to LogEntries.Level.INFO
            else -> "Подключаемся" to LogEntries.Level.INFO
        }
    }
}
