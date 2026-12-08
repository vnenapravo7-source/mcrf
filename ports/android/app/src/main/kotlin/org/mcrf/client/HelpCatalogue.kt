package org.mcrf.client

/** Curated hypotheses, not automatic diagnosis. Links point to existing app screens. */
internal object HelpCatalogue {
    data class Article(val id:String,val title:String,val symptoms:String,val advice:String,val page:String,val anchor:String?=null,val phrases:List<String> = emptyList())
    private const val DNS=ClientSettingsNavigation.DNS
    private const val ADV=ClientSettingsNavigation.ADVANCED
    private const val VPN=ClientSettingsNavigation.VPN
    private const val ROUTES=ClientSettingsNavigation.ROUTES
    private const val BG=ClientSettingsNavigation.BEHAVIOR
    private const val HOME="Главная"
    val articles=listOf(
        Article("website","Не грузится сайт","не грузит сайт не грузится не открывает страницу страница висит крутится загрузка ничего не грузит не пашет инет интернет пропал",
            "Один сайт или все? Проверьте другой сайт, затем этот же сайт без VPN. Если без VPN работает — попробуйте другой сервер. Если не работает нигде, причина может быть у сайта или вашей сети.",HOME),
        Article("browser","Не работает только браузер","chrome хром браузер не грузит сайт в приложениях работает err name not resolved dns probe finished nxdomain",
            "Проверьте тот же сайт в другом браузере. Если там работает, проверьте в первом браузере «Безопасный DNS»: у него может быть свой сервер DNS, отдельный от MCRF.",DNS,"dns-default"),
        Article("bootstrap","После смены DNS не подключается VPN","после смены dns vpn перестал подключаться bootstrap имя сервера doh запуск подключения",
            "Для запуска VPN сначала нужно найти адрес сервера. Откройте DNS запуска подключения. Обычно здесь подходит системный DNS. Этот запрос нельзя отправлять через VPN, который ещё не подключился.",DNS,"dns-bootstrap"),
        Article("site403","Сайт пишет «Доступ запрещён»","сайт 403 forbidden доступ запрещен капча постоянно сайт видит vpn блокирует адрес",
            "Сайт уже ответил: это не обязательно проблема DNS. Попробуйте другой сервер. Сервис может не принимать адрес выбранного VPN-сервера.",HOME),
        Article("empty-servers","Где серверы после установки","установил vpn где сервера пустой список ничего нет где взять ключ подписку",
            "MCRF подключается по вашим ссылкам и настройкам. Добавьте подписку или сервер от провайдера. Само приложение не выдаёт VPN-подписку.",HOME),
        Article("import-link","Не добавляется ссылка","импорт не добавляется ключ ссылка неправильная личный кабинет оплата страница",
            "Скопируйте ссылку подключения целиком. Адрес страницы оплаты или личного кабинета не подходит. Если ссылка предназначена только для другого клиента, попросите обычную ссылку подписки.",HOME),
        Article("import-format","В другом клиенте работает, здесь не импортируется","happ хапп incy другой клиент работает invalid subscription format неподдерживаемый формат clash конфиг",
            "Клиенты поддерживают разные форматы. Попросите у провайдера формат для MCRF. Выбор User-Agent меняет имя клиента в запросе, но не добавляет новый протокол.",HOME),
        Article("subscription403","Подписка пишет 401 или 403","подписка обновление 401 403 доступ запрещен провайдер happ incy useragent",
            "Проверьте срок подписки. Если провайдер требует Happ или INCY, выберите его у этой подписки и обновите список. Если отказ остался, уточните ограничения у провайдера.",HOME),
        Article("quota","Подписка оплачена, но пишет «Истекла»","оплатил купил оплачено expired истекла закончилась подписка ноль гигабайт трафик квота",
            "Обновите подписку и проверьте дату телефона. Сравните срок и остаток трафика с кабинетом провайдера. Если данные разные, обратитесь к провайдеру. Смена DNS здесь обычно не помогает.",HOME),
        Article("import-rules","Серверы перенеслись, правила — нет","после импорта пропали правила серверы перенеслись маршруты нет конфиг перенос",
            "Список серверов и правила — разные данные. Некоторые форматы переносят только серверы. Проверьте группу маршрутов отдельно.",ROUTES),
        Article("android-lockdown","Приложение напрямую осталось без Интернета","исключил приложение напрямую без vpn нет интернета блокировать соединения без vpn always on",
            "Откройте системные настройки VPN Android. Пункт «Блокировать соединения без VPN» может запрещать Интернет приложениям напрямую. Выберите, что вам нужно: строгая защита или прямой доступ. Автоматически этот запрет не отключается.",VPN,"setting.bypassPrivate"),
        Article("other-vpn","Мешает другой VPN или блокировщик","vpn занят adguard другой vpn отключает блокировщик фильтр постоянный always on",
            "Android даёт одно VPN-подключение в одном профиле телефона. Проверьте другой VPN или блокировщик рекламы. Для него также может быть включён «Постоянный VPN» в настройках Android.",VPN),
        Article("vpn-permission","Не нажимается разрешение VPN","кнопка ок серая не нажимается разрешить vpn плавающее окно фильтр экрана",
            "Закройте плавающие окна и фильтры цвета экрана. Потом снова нажмите подключение. Приложение поверх экрана может мешать подтверждению Android.",HOME),
        Article("ru-dns","Российские сайты не открываются с правилами","яндекс yandex ru российские приложения сайты не загружаются правила напрямую dns",
            "Без VPN Яндекс работает, а с правилами — нет? Попробуйте DNS Яндекса для «РФ напрямую». Откройте помощник → Частые проблемы → российские сайты. Там есть кнопка применения.",ROUTES),
        Article("dns-all","VPN подключён, но сайты не открываются","vpn подключен интернет сайты не открываются dns имена адреса резолвер",
            "1. Проверьте Интернет без VPN.\n2. Попробуйте другой сервер.\n3. Если не помогло, проверьте DNS: он помогает находить сайты по имени.",DNS,"dns-default"),
        Article("dns-provider","Как выбрать DNS","dns днс изменить сменить сервер резолвер cloudflare google яндекс",
            "Откройте DNS и выберите другого провайдера. Переподключите VPN и проверьте тот же сайт. Меняйте только одну настройку за раз.",DNS,"dns-default"),
        Article("dns-doh","Не работает DoH","dns doh https защищенный dns не работает таймаут bootstrap",
            "DoH — DNS через HTTPS. Проверьте адрес сервера DNS. Затем попробуйте другого провайдера. Если не помогает, сравните на другой сети.",DNS,"dns-default"),
        Article("dns-dot","Не работает DoT","dns dot tls порт 853 блокировка dns over tls",
            "DoT может не работать в вашей сети. Попробуйте DoH у того же DNS-провайдера. Если сайт открылся, проблема может быть в способе подключения к DNS.",DNS,"dns-default"),
        Article("dns-private","Android Private DNS мешает соединению","частный приватный private dns android системный dns конфликт",
            "У Android есть своя настройка «Частный DNS». Она находится в настройках телефона. Проверьте, не задан ли там недоступный сервер. DNS MCRF настраивается отдельно.",DNS),
        Article("dns-cache","Сайт открывает старый адрес","dns кеш кэш старый адрес после смены dns обновление",
            "Сайт мог запомнить старый адрес. Переподключите VPN и полностью закройте и откройте приложение. Не очищайте все его данные — сначала проверьте кэш DNS.",ADV,"dns-setting.cache"),
        Article("dns-fakeip","Проблема с FakeIP","fakeip фейк айпи адрес 198 18 локальные приложения не работают",
            "Проблема появилась после включения FakeIP? Временно выключите его и переподключите VPN. Если помогло, оставьте выключенным или настройте исключение для проблемного сайта.",ADV,"dns-setting.fakeIp"),
        Article("dns-leak","Проверка показывает другой DNS","утечка dns leak провайдер чужой резолвер",
            "Браузер может использовать свой DNS. Проверьте в нём «Безопасный DNS». Потом сравните результат с DNS MCRF. Один сайт проверки ещё не доказывает утечку.",DNS),
        Article("ipv6","Настройки IPv6","ipv6 айпиви6 ипв6 не работает включить отключить шестая версия протокола",
            "IPv6 — второй способ подключения к сайтам. Откройте «IPv6 в VPN». Если сайт не работает, проверьте другой сервер и другую сеть. Не выключайте IPv6 сразу везде.",VPN,"setting.ipv6"),
        Article("ipv6-aaaa","IPv4 работает, IPv6 не работает","ipv4 работает ipv6 не работает a aaaa dns ipv6 адрес недоступен",
            "DNS может выдавать IPv6-адрес, до которого сервер не может подключиться. Для проверки временно включите «Не выдавать IPv6-адреса через DNS VPN». Если не помогло — верните назад. В сети только с IPv6 так делать не нужно.",ADV,"dns-setting.remoteNoAAAA"),
        Article("ipv6-only","Не работает в IPv6-only сети","ipv6 only nat64 dns64 мобильная сеть только ipv6 без ipv4",
            "Некоторые мобильные сети работают только через IPv6. В такой сети не отключайте IPv6 и не включайте «Совместимость IPv4» без проверки. Сравните с Wi-Fi и другим сервером.",VPN,"setting.ipv4Compatibility"),
        Article("ipv6-leak","IPv6 идёт мимо VPN","ipv6 утечка leak реальный адрес наружу обход туннеля",
            "Откройте «IPv6 в VPN». При включении IPv6 идёт в туннель; при выключении MCRF его блокирует. Также проверьте, не добавлено ли приложение в исключения VPN.",VPN,"setting.ipv6"),
        Article("ipv6-delay","Долгая загрузка перед открытием сайта","ipv6 задержка перед открытием сайта долго aaaa happy eyeballs",
            "Сайт долго думает, а потом открывается? Попробуйте другой сервер и сеть. Причина может быть в DNS или IPv6. Проверяйте по одной настройке, чтобы понять, что помогло.",ADV,"dns-setting.remoteNoAAAA"),
        Article("mtu","Маленькие страницы работают, большие зависают","mtu большие сайты загрузки зависают пакеты фрагментация ipv6 pmtu",
            "Маленькие страницы работают, а большие файлы зависают? Проверьте размер пакета — MTU. Запомните исходное значение. Для IPv6 не ставьте меньше 1280. Если не помогло — верните назад.",ADV,"setting.mtu"),
        Article("lan","Не открывается роутер или локальное устройство","локальная сеть роутер принтер nas lan 192 168 mdns",
            "Не открывается роутер или принтер? Проверьте «Локальные сети напрямую». Телефон и устройство должны быть в одной Wi-Fi-сети. DNS для обычных сайтов здесь может не помочь.",VPN,"setting.bypassPrivate"),
        Article("connect","VPN не подключается","vpn впн не работает не пашет не подключается коннект соединение ошибка сервер таймаут",
            "1. Проверьте Интернет без VPN.\n2. Попробуйте другой сервер.\n3. Если ошибка повторяется, откройте логи сразу после попытки подключения.","Логи"),
        Article("tls","Ошибка сертификата или TLS","сертификат tls handshake sni reality время дата ошибка",
            "Проверьте дату и время телефона. Обновите подписку и попробуйте сервер ещё раз. Если ошибка осталась, уточните параметры у провайдера. Проверку сертификата не отключайте.",ADV,"advanced-tls"),
        Article("speed","Низкая скорость VPN","низкая медленная скорость тормозит загрузка мегабит upload download",
            "Сравните скорость без VPN и с VPN на одной сети. Затем попробуйте другой сервер. Во время проверки не запускайте массовый пинг и загрузки.",HOME),
        Article("ping","Высокий пинг или медленная проверка серверов","пинг задержка проверка серверов latency таймаут",
            "Пинг показывает задержку, а не скорость загрузки. Сравнивайте серверы одним видом проверки. Серверы, которые не отвечают, могут заметно замедлять общий замер.",HOME),
        Article("wifi","Работает на Wi-Fi, не работает на мобильной сети","wifi вайфай вафля вафле симка симке мобильный интернет не работает оператор 4g 5g",
            "Если на Wi-Fi работает, а на мобильной сети — нет, попробуйте другой сервер. Затем проверьте IPv6 и DNS. Ещё посмотрите, не переключает ли режим расписание.",ClientSettingsNavigation.SCHEDULE),
        Article("background","VPN отключается при блокировке экрана","фон заблокирован экран сон выключается vpn батарея оптимизация",
            "Проверьте, разрешена ли MCRF работа в фоне в настройках батареи Android. Посмотрите логи после отключения. Постоянное удержание CPU без необходимости не включайте.",BG),
        Article("battery","Нагрев и расход батареи","нагрев горячий температура батарея быстро разряжается расход cpu много батареи жрет батарейку сильно греется телефон температура процессора сколько градусов высокое потребление",
            "Сравните нагрев без передачи данных и во время загрузки. Остановите массовый пинг. Посмотрите нагрузку CPU. Температура процессора и батареи — разные показатели.",BG),
        Article("subscriptions","Не обновляется подписка","подписка не работает не грузит не грузится загрузка обновление импорт ссылка серверы список пустой useragent happ incy",
            "1. Проверьте, что ссылка скопирована целиком и подписка ещё действует.\n2. Подключите рабочий VPN и повторите обновление. Сервер подписки может быть недоступен без VPN. Проверьте, что MCRF не исключён из туннеля.\n3. Если провайдер требует конкретный клиент, выберите его в настройках этой подписки.",HOME),
        Article("swg","Не импортируется SWG","swg инвайт импорт ключ token wireguard amneziawg набор",
            "Нужна полная SWG-ссылка, включая часть после #. Эта часть — секретный ключ: никому его не отправляйте. Если ссылка не подходит, уточните формат у провайдера.",HOME),
        Article("rules","Правило маршрутизации не срабатывает","правила маршруты порядок приоритет напрямую сайт через vpn",
            "Проверьте активную группу и включён ли нужный маршрут. Правила читаются сверху вниз. Настройка для всего приложения важнее правила отдельного сайта.",ROUTES),
        Article("anubis-install","Как установить Anubis","установить anubis скачать анубис модуль apk настройка доступа",
            "Откройте «Маршруты» → Anubis → «Скачать пакет Anubis» и подтвердите установку Android. Затем выберите «Разрешите Anubis следить за запуском приложений» и включите службу «MCRF · Anubis» в специальных возможностях. Вернитесь в MCRF и выберите, какие приложения открывать с VPN или без него.",
            ClientSettingsNavigation.ANUBIS,null,listOf("поставить анубис","установка anubis","как скачать анубис","где взять пакет anubis","не установлен anubis")),
        Article("play-protect-install","Play Защита блокирует установку модуля","play protect play защита гугл плей блокирует установку anubis движок",
            "Загружайте модуль из MCRF: движки в «Обновления и движки», Anubis в «Маршруты» → Anubis. В Google Play откройте профиль → «Play Защита» и проверьте, какой пакет заблокирован. Если предупреждение говорит об опасном приложении или источник APK неизвестен, остановите установку. При блокировке штатного пакета запишите точный текст предупреждения и версию MCRF.",
            ClientSettingsNavigation.UPDATES,null,listOf("play protect блокирует анубис","гугл плей не дает установить модуль","play защита запретила установку","google play protect заблокировал движок","плей защита не дает установить анубис")),
        Article("unknown-apps-install","Android просит разрешить установку для MCRF","установка неизвестных приложений разрешить из этого источника модуль движок apk security android",
            "В системном окне выберите «Настройки» и разрешите установку из этого источника для MCRF. Вернитесь в приложение и подтвердите установку модуля Android. После установки разрешение можно отключить в настройках приложений Android.",
            ClientSettingsNavigation.UPDATES,null,listOf("разрешить установку из этого источника","android запретил установку неизвестных приложений","не могу разрешить установку движка")),
        Article("anubis","Anubis не переключает VPN","anubis анубис открывать без vpn с vpn запуск приложение не переключает",
            "Проверьте, выбрано ли приложение в нужном списке Anubis. Затем проверьте доступы в настройке Anubis. Для переключения VPN и заморозки нужны разные возможности.",ClientSettingsNavigation.ANUBIS),
        Article("freeze","Приложение не размораживается","anubis заморозка скрыто приложение разморозить системный компонент",
            "Откройте Anubis и проверьте его подключение. Системные приложения могут быть защищены от заморозки — для них выберите обычный маршрут. Не очищайте данные MCRF до восстановления приложений.",ClientSettingsNavigation.ANUBIS),
        Article("simple","Слишком много кнопок","много кнопок простой режим интерфейс сложно настроить",
            "Откройте помощник → Частые проблемы → «Слишком много кнопок». Подтвердите переход. Включится сохранённый набор простых маршрутов. Экспертные настройки сохранятся.",ClientSettingsNavigation.APPEARANCE,"experience-mode"),
        Article("expert","Не хватает функций","больше функций экспертный режим скрыты настройки функции найти",
            "Откройте помощник → Частые проблемы → «Мне нужно больше функций». Подтвердите переход. Откроются дополнительные настройки и включится сохранённый набор экспертных маршрутов.",ClientSettingsNavigation.APPEARANCE,"experience-mode"),
        Article("theme","Хочу обычную тёмную тему","amoled орбита обычная классическая темная тема интерфейс попроще",
            "Откройте помощник → Частые проблемы → «Мне нужен интерфейс попроще». Включится обычная тёмная тема. Простой или экспертный режим не изменится.",ClientSettingsNavigation.APPEARANCE,"appearance-theme-card"),
        Article("logs","Как отправить логи","логи журнал ошибка диагностика отправить файл копировать",
            "Повторите ошибку один раз и откройте логи. При отправке укажите время, сеть и сервер. Перед отправкой уберите секретные ссылки и ключи.","Логи")
    )+HelpCatalogueExtended.articles
    data class Hit(val article:Article,val score:Double)
    private data class Indexed(val article:Article,val title:SmartSearch.Document,val symptoms:SmartSearch.Document)
    private val index by lazy {articles.map {Indexed(it,SmartSearch.prepare(it.title),SmartSearch.prepare(it.symptoms))}}
    internal val frequent = listOf("connect", "dns-all", "clientx-engine-not-installed", "subscriptions", "background", "website")
    private val priority = (frequent + listOf("anubis-install", "play-protect-install", "unknown-apps-install"))
        .withIndex().associate { it.value to it.index }
    private fun priorityOf(article: Article) = priority[article.id] ?: Int.MAX_VALUE
    private val vocabulary by lazy {index.flatMap {it.title.words+it.symptoms.words}.toSet()}
    // Exact phrase lookup also handles omitted spaces and keyboard layouts. Keep the
    // fuzzy index small instead of scanning thousands of separate documents.
    private val phraseIndex by lazy {
        articles.flatMap {a->a.phrases.flatMap {listOf(SmartSearch.normalize(it).replace(" ",""),SmartSearch.normalize(it.replace(" ","")).replace(" ","")).distinct().map {key->key to a.id}}}
            .groupBy({it.first},{it.second}).mapValues {it.value.toSet()}
    }
    private val phraseWords by lazy {articles.flatMap {it.phrases}.flatMap {SmartSearch.normalize(it).split(' ')}.toSet()}
    private val titleIndex by lazy {index.groupBy {it.title.compact}}
    private val ipv6Problem=SmartSearch.prepare("не работает ipv6")
    private val subscriptionProblem=SmartSearch.prepare("подписка не работает")
    private val vpnProblem=SmartSearch.prepare("vpn не работает")
    fun search(query:String):List<Hit> {
        if(query.isBlank())return emptyList()
        val basic=SmartSearch.variants(query)
        fun repairWord(word:String):String {
            val variants=(SmartSearch.variants(word)+SmartSearch.variants(word.trim {it in ",.;:!?()[]\""})).distinct()
            return variants.firstOrNull {it in phraseWords}?:variants.first()
        }
        val mixed=query.take(512).split(Regex("\\s+")).joinToString(" "){word->
            val variants=SmartSearch.variants(word)
            if(variants.any {it in phraseWords})variants.first {it in phraseWords}
            else word.split('-').joinToString(" ",transform=::repairWord)
        }
        val topic=(basic+mixed).distinct()
        val exactTitles=topic.flatMap {titleIndex[it.replace(" ","")].orEmpty()}.distinctBy {it.article.id}
        if(exactTitles.isNotEmpty())return exactTitles.take(6).map {Hit(it.article,3.0)}
        val phraseMatches=topic.flatMap {phraseIndex[it.replace(" ","")].orEmpty()}.toSet()
        if(phraseMatches.isNotEmpty())return articles.filter {it.id in phraseMatches}.sortedBy(::priorityOf).take(6).map {Hit(it,2.0)}
        val forms=hashMapOf<String,List<String>>()
        val joined=topic.any {!it.contains(' ')}&&!SmartSearch.knownWord(topic,vocabulary)
        val broadSite=topic.any {it.replace(" ","") in setOf("негрузитсайт","негрузитсясайт","неоткрываетсясайт","неоткрываетсайт","ничегонегрузит","ничегонегрузится")}
        val broadIpv6=SmartSearch.score(topic,ipv6Problem,forms,joined)>=.68
        val broadSubscription=SmartSearch.score(topic,subscriptionProblem,forms,joined)>=.68
        val broadVpn=SmartSearch.score(topic,vpnProblem,forms,joined)>=.68
        val eligible=index.filter {i->i.article.id!="browser"||topic.any {v->listOf("chrome","хром","браузер","nxdomain","resolved").any(v::contains)}}
        return eligible.mapNotNull { entry ->
            val article = entry.article
            val title = SmartSearch.score(topic, entry.title, forms, joined)
            val symptoms = SmartSearch.score(topic, entry.symptoms, forms, joined)
            val relevance = maxOf(title, symptoms)
            if (relevance < .68) return@mapNotNull null
            val commonSymptom = when (article.id) {
                "dns-provider" -> "dns" in topic
                "ipv6" -> broadIpv6
                "website" -> broadSite
                "subscriptions" -> broadSubscription
                "connect" -> broadVpn
                else -> false
            }
            Hit(article, relevance + (if (commonSymptom) .15 else 0.0) + (if (title >= symptoms) .03 else 0.0))
        }.sortedWith(compareByDescending<Hit> { it.score }
            .thenBy { priorityOf(it.article) }.thenBy { it.article.id }).take(6)
    }
}
