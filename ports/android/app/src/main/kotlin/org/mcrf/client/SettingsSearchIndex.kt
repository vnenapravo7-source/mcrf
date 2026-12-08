package org.mcrf.client

/** Searchable fixed UI labels. Anchors are the tags of controls or their owning editors. */
internal object SettingsSearchIndex {
    data class Context(
        val mode: ExperienceMode = ExperienceMode.EXPERT,
        val features: Set<UsageFeatures.Feature> = UsageFeatures.all,
        val tv: Boolean = false,
        val expressive: Boolean = false,
        val orbit: Boolean = false,
        val wallpaper: Boolean = false,
        val blurSupported: Boolean = false,
        val blurEnabled: Boolean = true,
        val trafficCounters: Boolean = true,
        val edgePinned: Boolean = false,
        val customConnectionSwitch: Boolean = false,
        val configuredFakeIp: Boolean = false,
        val configuredHttpProxy: Boolean = false,
    ) {
        val expert get() = mode == ExperienceMode.EXPERT
        val vpn get() = UsageFeatures.usesVpn(features)
        val proxy get() = UsageFeatures.Feature.PROXY in features
        val turn get() = UsageFeatures.Feature.WHITELIST in features
        val openFlux get() = UsageFeatures.Feature.OPENFLUX in features
        val tuning get() = UsageFeatures.visible(ClientSettingsNavigation.XRAY, features)
    }

    private class Page(
        val id: String,
        val icon: String,
        val enabled: Context.() -> Boolean,
        val entries: MutableList<AssistantDestinations.Destination>,
    ) {
        fun row(title: String, anchor: String?, vararg aliases: String, visible: Context.() -> Boolean = { true }) {
            entries += AssistantDestinations.Destination(title, id, icon, aliases.toList(), anchor, { enabled() && visible() })
        }
        fun setting(key: String, title: String, vararg aliases: String, visible: Context.() -> Boolean = { true }) =
            row(title, "setting.$key", *aliases, visible = visible)
        fun dns(key: String, title: String, vararg aliases: String, visible: Context.() -> Boolean = { true }) =
            row(title, "dns-setting.$key", *aliases, visible = visible)
        fun reset(title: String, keys: List<String>, dns: Boolean = false, visible: Context.() -> Boolean = { true }) =
            row("Сбросить настройки группы «$title»", "reset-group:${if (dns) "dns:" else ""}${keys.sorted().joinToString(",")}",
                "сброс $title", visible = visible)
    }

    val entries: List<AssistantDestinations.Destination> = with(ClientSettingsNavigation) {
        buildList {
            fun page(id: String, icon: String, enabled: Context.() -> Boolean = { true }, content: Page.() -> Unit) =
                Page(id, icon, enabled, this).content()

            page(ROOT, "gear") {
                row("Бэкап и восстановление", "backup-settings", "резервная копия", "backup") { expert }
                row("Создать бэкап", "backup-create", "экспорт настроек", "сохранить резервную копию") { expert }
                row("Восстановить бэкап", "backup-restore", "открыть бэкап", "импорт бэкапа", "восстановить настройки") { expert }
                row("Передать или получить конфигурацию", "config-share", "share", "обмен конфигурацией", "передача настроек") { expert }
                row("Сброс настроек", "backup-reset", "сбросить", "сброс", "восстановить настройки по умолчанию", "сброс сети", "сброс маршрутов") { expert }
                row("Показывать автоопределение БС", TvUi.SHOW_AUTO_BS, "автоопределение бс тв") { tv }
                row("Показывать VK Turn", TvUi.SHOW_VK_TURN, "vk turn тв") { tv }
                row("Сообщество MCRF в Telegram", "mcrf-community-settings", "телеграм чат", "сообщество") { !tv }
            }
            page(INVITE, "mail") {
                // Invite is opened in a dialog through navigate().
                row(INVITE, null, "инвайт", "invite", "пригласительный код", "привязать подписку по коду", "отвязать инвайт", "обновить инвайт")
            }
            page(APPEARANCE, "sun") { appearance() }
            page(ROUTES, "routes") {
                row("Маршруты", null, ROUTES, "правила", "правила маршрутизации", "группы маршрутов", "группы правил", "список правил", "добавить правило")
            }
            page(DIAGNOSTICS, "settings") { row(DIAGNOSTICS, null, "проверить подключение", "диагностика сети") }
            page(DEPLOY, "deploy") {
                row(DEPLOY, null, "автодеплой ssh", "развёртывание сервера", "установка на VPS")
                row("Серверы и панели", "deploy-servers-and-panels", "настройки ssh сервера", "доступ к панели", "сертификат панели")
                row("Новая установка", "deploy-new-installation", "выбрать панель для установки", "установить свою панель")
                row("Установить 3x-ui", "deploy-new-installation", "панель 3x-ui") { UsageFeatures.deployRecipe("3xui", features) }
                row("Установить SWG Panel", "deploy-new-installation", "установка SWG") { UsageFeatures.deployRecipe("swg", features) }
                row("Установить OpenFlux", "deploy-new-installation", "развёртывание OpenFlux") { UsageFeatures.deployRecipe("openflux", features) }
                row("Установить S3 Bypass", "deploy-new-installation", "развёртывание S3 Bypass") { UsageFeatures.deployRecipe(S3BypassProfile.KIND, features) }
                row("Установить olcRTC · DION", "deploy-new-installation", "DION relay VPS") { UsageFeatures.deployRecipe(AndroidDeployOlcDion.RECIPE, features) }
            }
            page(VPN, "proxy", { expert }) {
                row(VPN, null, "vpn proxy", "настройки VPN")
                row("Kill switch", "vpn-kill-switch", "kill", "kill-switch", "килл свитч", "киллсвитч", "кил свич", "блокировка трафика", "блокировать трафик при обрыве")
                row("Режим нестабильной сети", "unstable-network-settings", "отказов подряд", "интервал проверок", "нестабильная сеть", "отказы интервал")
                row("Сайты для проверки БС", "bs-sites-section", "сайты автоопределения БС", "проверочные сайты", "сохранить сайты")
                row("Изоляция VPN от приложений", "routing-vpn-owner-isolation", "скрывать VPN от приложений", "доступ к туннелю", "изоляция владельца VPN") { vpn }
                setting("ipv4Compatibility", "Совместимость IPv4", "только ipv4", "ipv4 compatibility")
                setting("ipv6", "IPv6 в VPN", "ipv6 в tun", "включить ipv6") { vpn }
                setting("bypassPrivate", "Локальные сети напрямую", "обход локальных сетей", "роутер", "частные сети") { vpn }
                setting("mixedEnabled", "Включить локальный прокси", "mixed listener", "локальный прокси", "HTTP SOCKS прокси") { proxy }
                setting("mixedPort", "Фиксированный локальный порт", "порт локального прокси", "mixed port", "порт socks5") { proxy }
                row("Скопировать SOCKS5 прокси", "copy-proxy-socks5", "ссылка socks", "ссылка socks5") { proxy }
                row("Скопировать HTTP прокси", "copy-proxy-http", "ссылка http прокси") { proxy }
                row("Авторизация локального прокси", "proxy-auth", "аутентификация прокси", "proxy auth") { proxy }
                row("Изменить логин и пароль прокси", "proxy-edit-auth", "авторизация пароль", "логин прокси", "пароль прокси") { proxy }
                row("Скопировать логин прокси", "proxy-copy-username", "копировать логин") { proxy }
                row("Скопировать пароль прокси", "proxy-copy-password", "копировать пароль") { proxy }
                row(SHARING, "lan-sharing-page", "раздача VPN", "wifi hotspot", "прокси для других устройств") { proxy }
                setting("shareLan", "Разрешить подключения других устройств", "доступ через LAN", "включить раздачу") { proxy }
                setting("lanPort", "Порт для других устройств", "порт раздачи", "lan port") { proxy }
                row("Настройка точки доступа", "lan-hotspot-settings", "hotspot", "wifi точка доступа") { proxy }
                row("Адрес телефона для раздачи", "lan-sharing-addresses", "hotspot адрес телефона", "копировать адрес телефона", "ip телефона") { proxy }
            }
            page(DNS, "globe", { expert }) {
                row(DNS, null, "DNS", "настройка DNS", "DNS и домены", "настройки DNS домены", "резолвер")
                row("DNS трафика VPN", "dns-settings", "сервер DNS", "DoH", "DoT", "DoQ", "UDP DNS", "Cloudflare DNS", "DNS Google")
                row("Провайдер DNS трафика VPN", "dns-settings-provider", "провайдер DNS", "свой DNS", "выбрать DNS")
                row("Протокол DNS трафика VPN", "dns-settings-protocol", "протокол DNS", "изменить протокол DNS")
                row("Отправлять DNS через прокси", "dns-via-proxy", "dns через прокси", "dns внутри vpn", "dns без утечки")
                row("DNS прямого выхода", "dns-direct", "прямой DNS", "direct DNS", "DNS напрямую")
                row("Провайдер прямого DNS", "dns-direct-provider", "провайдер DNS прямого выхода", "свой прямой dns")
                row("Протокол прямого DNS", "dns-direct-protocol", "протокол DNS прямого выхода")
                row("DNS для подключения к серверам", "dns-bootstrap", "bootstrap", "bootstrap подключение серверов", "DNS запуска подключения", "DNS загрузки", "системный DNS")
                row("Провайдер DNS запуска подключения", "dns-bootstrap-provider", "провайдер bootstrap", "свой dns для запуска")
                row("Протокол DNS запуска подключения", "dns-bootstrap-protocol", "протокол bootstrap")
                row("DNS по умолчанию", "dns-default", "резолвер по умолчанию", "через VPN или напрямую")
            }
            page(BEHAVIOR, "power") { behavior() }
            page(UPDATES, "download") { updates() }
            page(VK, "vk") { vk() }
            page(ADVANCED, "settings", { expert }) { advanced() }
        }
    }

    private fun Page.appearance() = with(ClientSettingsNavigation) {
        row(APPEARANCE, null, "оформление приложения", "дизайн интерфейса")
        row("Тема", "appearance-theme", "темы", "сменить тему", "amoled", "орбита", "классическая тема") { !tv }
        row("Светлая и тёмная тема", "appearance-theme-brightness", "светлая тема", "темная тема", "яркость темы") { !tv }
        row(EXPERIENCE, "experience-mode", "простой режим", "экспертный режим", "режим приложения") { !tv }
        row("Цвета темы", "theme-colors-settings", "цвета", "палитра", "цветовая схема", "стандартные цвета") { !tv && (expressive || !orbit) }
        row("Фон", "expressive-wallpaper-choose", "выбрать изображение", "картинка на фон", "обои") { expressive && !tv }
        row("Подстраивать цвета под обои", ExpressiveWallpaper.MATCH_COLORS, "цвета обоев", "палитра фона", "подстраивать цвета под фон") { expressive && wallpaper && !tv }
        row("Убрать фон", "expressive-wallpaper-remove", "удалить изображение фона") { expressive && wallpaper && !tv }
        ExpressiveWallpaper.Option.entries.forEach { option ->
            row(option.title, option.key, "фон ${option.title}") { expressive && wallpaper && !tv }
        }
        row("Чёрно-белый фон без подключения", ExpressiveWallpaper.GRAYSCALE_OFFLINE, "серый фон без vpn", "монохромный фон") { expressive && wallpaper && !tv }
        row("Размытие под плавающей панелью", ExpressiveBackdrop.ENABLED, "размытие навигации", "blur") { expressive && blurSupported && !tv }
        row("Интенсивность размытия", ExpressiveBackdrop.INTENSITY, "сила размытия") { expressive && blurSupported && blurEnabled && !tv }
        row("Фон и узор", "manual-wallpaper", "svg узор", "прозрачность узора", "фон классический") { !expressive && !orbit && !tv }
        row("Расположение разделов", "section-navigation-position", "положение навигации", "верхние вкладки", "нижние вкладки") { !expressive && !tv }
        row("Оформление навигации", "bottom-navigation-style", "стиль нижней панели", "внешний вид вкладок") { !expressive && !tv }
        row("Включить свайпы разделов", "sectionSwipesEnabled", "свайпы", "жесты переключения разделов") { expressive && !tv }
        row("Включить свайпы разделов", "section-swipes-enabled", "свайпы", "жесты переключения разделов") { !expressive && !tv }
        row("Рандомное оформление каждый раз", "random-appearance-on-open", "случайное оформление", "рандомная тема при открытии") { !expressive && !tv }
        row("Применить рандомное оформление", "random-appearance-now", "случайная тема сейчас") { !expressive && !tv }
        row("Анимация запуска Swarm", "cold-launch-swarm", "заставка приложения", "анимация холодного запуска") { !expressive && !tv }
        row("Шрифт интерфейса", "appearance-interface-font", "шрифт", "типографика интерфейса", "свой ttf otf")
        row("Шрифт акцентов", "appearance-display-font", "заголовочный шрифт", "дисплейный шрифт")
        row("Glitch effect шрифта интерфейса", AppearanceMotion.MATH_BODY, "эффект glitch интерфейс") { !tv }
        row("Glitch effect шрифта акцентов", AppearanceMotion.MATH, "эффект glitch заголовок") { !tv }
        row("Скорость Glitch", "appearance-glitch-speed", "скорость анимации glitch") { !tv }
        row("Скрыть разделы", "usage-features-settings", "выбор функций", "минимализм", "отображение функционала") { !tv }
        UsageFeatures.Feature.entries.forEach { feature ->
            row("Показывать ${feature.title}", "usage-feature-${feature.id}", "отображать ${feature.title}", "скрыть ${feature.title}") { !tv }
        }
        row("Настройки бокового меню", "edge-appearance-settings", "боковая панель", "боковой переключатель") { !tv }
        row("Заменить боковую панель блоком управления", EdgePanelAppearance.HOME_CONTROLS, "свернуть боковую панель") { !tv }
        row("Закрепить боковую панель", EdgePanelAppearance.PINNED, "закрепить боковое меню") { !tv }
        row("Сторона закреплённой панели", "edge-pinned-side", "боковое меню слева", "боковое меню справа") { !tv && edgePinned }
        EdgePanelAppearance.items.forEach { (tag, title) ->
            row("$title в боковой панели", tag, "боковое меню $title") { !tv && (tag != EdgePanelAppearance.TELEGRAM || UsageFeatures.telegram(features)) }
        }
        row("Помощник", AppearanceMotion.EYE, "показывать помощник", "глаз помощника") { !tv }
        row("Единый экран подключения", "connection-pages-merged", "объединить vpn и бс", "разделить vpn и бс") { !expressive && !orbit && !tv }
        row("Оформление окна подключения", "connection-window-style", "вид окна подключения", "стиль окна подключения") { !expressive && !tv }
        row("Анимация отключения", "connection-exit-style", "оформление кнопки выхода", "кнопка выхода на экране подключения") { !expressive && !orbit && !tv }
        row("Сжать окно подключения", "connection-window-compact", "компактное окно подключения") { !expressive && !orbit && !tv }
        row("Показывать названия соседних серверов", "amoled-neighbor-server-names", "названия серверов орбита") { !expressive && orbit && !tv }
        row("Кастомный переключатель только на главном экране", "appearance-toggle-main-only", "переключатель только vpn", "кнопка подключения только главная") { !expressive && !tv && customConnectionSwitch }
        row("Индикатор подключения", "appearance-connection-indicator", "индикатор vpn", "анимация подключения") { !expressive }
        row("Регулятор потоков TURN", "appearance-turn-slider-style", "jelly слайдер", "стиль ползунка потоков") { !expressive && !tv }
        row("Пиксельная загрузка AMOLED", AppearanceMotion.GRID, "пиксельная анимация загрузки") { !expressive && !tv }
        row("Конструктор интерфейса", "open-layout-constructor", "порядок элементов", "расположение элементов", "layout constructor") { expert && !tv }
    }

    private fun Page.behavior() = with(ClientSettingsNavigation) {
        row(BEHAVIOR, null, "работа в фоне", "настройки подключения", "поведение подключения")
        row("Предупреждение RuApp", "ru-app-tunnel-notice-settings", "российские приложения через vpn", "уведомление ruapp")
        row("Восстанавливать подключение", "behavior.recovery", "автовосстановление", "автопереподключение", "восстановление vpn", "автозапуск vpn")
        row("Обновлять соединения при смене сети", "behavior.network", "переподключение при смене wifi", "смена сети", "роуминг")
        row("Проверять туннель после пробуждения", "behavior.wake", "переподключение после сна", "проверка после разблокировки")
        row("Скрывать из недавних во время работы", "behavior.recents", "скрыть из недавних", "убрать из списка приложений") { !tv }
        row("Системные настройки VPN", "system-vpn-settings", "постоянный VPN", "always on", "блокировать без VPN", "android vpn")
        row("Разрешить работу в фоне", "background-settings", "работа в фоне без ограничений", "оптимизация батареи", "разрешение android батарея")
        row("Открывать MCRF при запуске телевизора", "tv-autostart-settings", "автозапуск тв", "разрешение для автозапуска", "поверх других приложений") { tv }
        row("Энергосбережение MCRF", "bs-screen-off-mode", "экономия заряда", "энергосбережение бс", "при выключенном экране", "beta энергосбережение") { !tv }
        row("По заряду батареи", "bs-energy-battery-enabled", "режим на низком заряде", "экономия по уровню заряда") { !tv }
        row("Порог заряда батареи", "bs-energy-battery-threshold", "процент энергосбережения", "порог заряда") { !tv }
        row("Также на зарядке", "bs-energy-battery-charging", "энергосбережение на зарядке") { !tv }
        row("Уведомления MCRF", "notification-settings", "разрешить уведомления", "настройки уведомлений")
        row("Счётчики в уведомлении", "notification-traffic-enabled", "статистика подключения в уведомлении", "скорость в уведомлении", "трафик в уведомлении")
        row("Частота счётчиков при открытом приложении", NotificationTrafficSettings.FOREGROUND, "интервал уведомления приложение открыто", "частота обновления в приложении") { trafficCounters }
        row("Частота счётчиков в фоне", NotificationTrafficSettings.BACKGROUND, "интервал уведомления в фоне", "частота обновления в фоне") { trafficCounters }
    }

    private fun Page.updates() = with(ClientSettingsNavigation) {
        row(UPDATES, "updates-engine-inventory-flat", "движки", "модули", "обновления", "обновить движки", "инвентарь движков")
        row("Проверить обновления", "app-update-check", "версия приложения", "обновление приложения", "проверить новую версию")
        row("Бета-версии приложения и движков", "mobile-beta-updates", "бета обновления", "beta канал", "стабильный канал")
        row(CORE, "primary-core-summary", "основной движок", "основное ядро", "выбрать основное ядро")
        row("Основное ядро sing-box", "primary-choice-card-sing-box", "sing-box", "singbox", "установить sing-box")
        row("Основное ядро Steer", "primary-choice-card-steer", "steer", "установить steer")
        row("Использовать запасной при сбое", "primary-fallback-switch", "запасное ядро", "резервное ядро", "fallback движок") { tuning }
        row("Остановить все движки", "stop-all-engines", "остановить все", "завершить процессы движков")
        row("Удалить дополнительные движки", "remove-additional-engines", "удалить доп движки", "удалить модули")
        row("Удалить все движки", "remove-all-engines", "удалить все")
        row("Обновление движка OpenFlux", "openflux-update-check", "обновить OpenFlux", "openflux") { expert && openFlux }
        row("Модуль OpenFlux", "additional-engine-openflux", "установить модуль OpenFlux", "openflux") { !expert && openFlux }
        row("Модуль CSQTT и QWDTT", "additional-engine-bs", "csqtt", "qwdtt", "wl_csqtt_qwdtt", "движок БС")
        row("Модуль WDTT", "additional-engine-wdtt", "wdtt", "движок wdtt") { turn }
        row("Модуль Telegram WS", "additional-engine-tgws", "tgws", "движок Telegram WS") { !tv && UsageFeatures.telegram(features) }
        row("Модуль Xray", "additional-engine-xray", "установить Xray", "движок xray") { tuning }
        row("Модуль TLS", "additional-engine-tls-core", "установить TLS", "tls-core") { tuning }
        row("Модуль WARP Scanner", "additional-engine-warpscout", "warpscout", "движок warp scanner") { expert && UsageFeatures.Feature.WARP in features }
        row("Модуль S3 Bypass", "additional-engine-${S3BypassProfile.KIND}", "движок s3") { UsageFeatures.Feature.S3_BYPASS in features }
        for (kind in listOf("olcrtc", "dnstt", VayDnsProfile.KIND, SlipstreamProfile.KIND, SstpProfile.KIND, MasterDnsProfile.KIND)) {
            row("Модуль ${kind.uppercase(java.util.Locale.ROOT)}", "additional-engine-$kind", "установить $kind", "движок $kind") { turn }
        }
    }

    private fun Page.vk() = with(ClientSettingsNavigation) {
        row("VK Turn", null, VK, "звонки VK", "аккаунт VK", "настройки вк")
        row("Как входить в VK звонки", "vk-call-entry-mode", "vk teams", "правила сервера", "аккаунт vk")
        row("Вход в аккаунт VK", "vk-account-content", "привязать vk", "отвязать vk", "гостевой режим вк", "войти vk")
        row("Выбор капчи VK", "captcha-mode-switch", "ручная капча", "автоматическая капча", "captcha", "пуш капча")
        row("Подсеть TURN", "vk-turn-subnet-row", "turn subnet", "подсеть csqtt", "ip turn")
        row("Общие ручные звонки VK", "vk-calls-content", "хеши звонков", "ручные хэши", "создать звонок", "сгенерировать хэши")
        row("Дополнять для всех Turn-подключений", "vk-manual-supplement-all", "добавить общие хеши", "звонки для всех серверов")
        row("Настройки потоков БС", "vk-turn-stream-defaults", "число потоков", "csqtt потоки", "qwdtt потоки", "wdtt потоки") { expert }
        row("Автопауза БС на любом Wi-Fi", "bs-wifi-pause", "автопауза wifi", "бс на вайфае") { expert }
        row("Автопауза в доверенных сетях", "bs-wifi-trusted-enabled", "выключать бс в доверенной сети") { expert }
        row("Доверенные сети", "bs-wifi-trusted-list", "список wifi ssid", "доверенный вайфай") { expert }
        row("Разрешить определение имени Wi-Fi", "bs-wifi-name-permission", "разрешение геолокации для wifi") { expert }
        row("Настройки геолокации Android", "bs-wifi-location-settings", "геолокация для бс") { expert }
        row("Доверенные Wi-Fi в фоне · разрешения Android", "bs-wifi-background-permission", "wifi разрешение в фоне") { expert }
        row("Разрешить Cloudflare MASQUE", "wdtt-masque-settings", "резерв masque", "wdtt masque") { expert }
    }

    private fun Page.advanced() = with(ClientSettingsNavigation) {
        row(ADVANCED, null, "расширенные", "экспертные настройки")
        row("Параметры основного ядра", "advanced-core", "multiplex", "quic", "параметры http2") { tuning }
        setting("certificateStore", "Набор доверенных сертификатов", "хранилище сертификатов", "mozilla сертификаты") { tuning }
        setting("insecure", "Пропускать проверку TLS сертификатов", "проверка сертификата", "allow insecure", "skip cert verify") { tuning }
        setting("muxDefault", "Объединять потоки по умолчанию", "multiplex по умолчанию", "включить multiplex") { tuning }
        setting("muxProtocol", "Способ объединения потоков", "smux", "yamux", "h2mux") { tuning }
        setting("muxConcurrency", "Потоков на соединение", "multiplex параллельность") { tuning }
        setting("muxPadding", "Дополнять объединённые потоки данными", "mux padding", "multiplex padding") { tuning }
        setting("fragmentDefault", "Разбивать начало TLS-соединения на части", "встроенная tls фрагментация", "tls.fragment") { tuning }
        setting("fragmentDelay", "Пауза встроенного фрагментирования", "встроенный fragment delay") { tuning }
        setting("fingerprint", "Маскировка TLS под браузер · uTLS", "отпечаток браузера", "utls fingerprint") { tuning }
        setting("idleTimeout", "Закрывать простаивающее соединение через", "idle timeout", "таймаут простоя") { tuning }
        setting("keepAlive", "Как часто поддерживать соединение", "keepalive", "интервал keep alive") { tuning }
        setting("streamWindow", "Данных без подтверждения на один поток · байты", "stream window", "окно потока quic") { tuning }
        setting("connectionWindow", "Данных без подтверждения на соединение · байты", "connection window", "окно соединения quic") { tuning }
        setting("maxStreams", "Одновременных потоков HTTP/2 / QUIC", "max streams", "максимум потоков quic") { tuning }
        setting("initialPacketSize", "Начальный размер пакета QUIC · байты", "quic initial packet size") { tuning }
        setting("disablePmtu", "Отключить подбор размера пакета QUIC", "pmtu", "disable pmtud") { tuning }
        reset("Проверка защищённых соединений", listOf("certificateStore", "insecure")) { tuning }
        reset("Объединение потоков · Multiplex", listOf("muxDefault", "muxProtocol", "muxConcurrency", "muxPadding")) { tuning }
        reset("Маскировка TLS", listOf("fragmentDefault", "fragmentDelay", "fingerprint")) { tuning }
        reset("Тонкая настройка HTTP/2 и QUIC", listOf("idleTimeout", "keepAlive", "streamWindow", "connectionWindow", "maxStreams", "initialPacketSize", "disablePmtu")) { tuning }
        row("Параметры Xray", "advanced-xray", "xray", "reality", "xhttp", XRAY) { tuning }
        setting("xrayVlessDefault", "Использовать Xray для VLESS", "xray для vless по умолчанию") { tuning }
        setting("xrayMuxDefault", "Объединять потоки Xray (MUX)", "xray mux") { tuning }
        setting("xrayMuxConcurrency", "Число потоков Xray MUX", "xray mux concurrency") { tuning }
        reset("Xray · VLESS / REALITY / XHTTP", listOf("xrayVlessDefault")) { tuning }
        reset("Xray · объединение потоков MUX", listOf("xrayMuxDefault", "xrayMuxConcurrency")) { tuning }
        row("Параметры TLS", "advanced-tls", "tls", "tls фрагментация", "sni", TLS) { tuning }
        setting("customFragmentDefault", "Разбивать TLS ClientHello на записи", "отдельный tls модуль", "tls clienthello") { tuning }
        setting("fragmentSize", "Размер фрагментов · байты", "tls fragment size", "размер tls фрагмента") { tuning }
        setting("fragmentSleep", "Пауза между группами · мс", "tls fragment sleep", "задержка tls фрагментов") { tuning }
        setting("mixedCaseSniDefault", "Менять регистр букв имени TLS-сервера", "mixed case sni", "регистр sni") { tuning }
        reset("Отдельный TLS-модуль · фрагментация", listOf("customFragmentDefault", "fragmentSize", "fragmentSleep")) { tuning }
        reset("Отдельный TLS-модуль · имя сервера SNI", listOf("mixedCaseSniDefault")) { tuning }
        row("Виртуальный интерфейс VPN · TUN", "advanced-tun", "tun", "дополнительный vpn", "внутренние адреса vpn") { vpn || proxy }
        setting("dnsPort", "Порт DNS для других программ", "локальный порт dns", "127.0.0.1 dns") { proxy }
        setting("privateRanges", "Сети для прямого доступа", "список локальных сетей", "собственные диапазоны", "private ranges") { vpn }
        setting("mtu", "Размер пакета VPN · MTU", "mtu", "tun mtu", "размер пакета tun") { vpn }
        setting("address4", "Внутренний IPv4-адрес VPN", "адрес IPv4 TUN", "подсеть ipv4") { vpn }
        setting("address6", "Внутренний IPv6-адрес VPN", "адрес IPv6 TUN", "подсеть ipv6") { vpn }
        setting("randomPort", "Менять локальный порт при каждом запуске", "случайный порт прокси", "random port") { proxy }
        setting("httpProxy", "Сообщать Android о локальном HTTP-прокси", "системный HTTP-прокси Android", "android http proxy") { UsageFeatures.showAndroidHttpProxy(features, configuredHttpProxy) }
        setting("httpBypass", "Не использовать системный HTTP-прокси для доменов", "исключения системного прокси", "http bypass") { UsageFeatures.showAndroidHttpProxy(features, configuredHttpProxy) }
        setting("customInbounds", "Дополнительные локальные прокси · JSON", "custom inbounds", "локальный json прокси") { proxy }
        reset("DNS для других программ", listOf("dnsPort")) { proxy }
        reset("Локальная сеть · собственные диапазоны", listOf("privateRanges")) { vpn }
        reset("Размер пакета и внутренние адреса VPN · TUN", listOf("mtu", "address4", "address6")) { vpn }
        reset("Особые способы использования локального прокси", listOf("randomPort")) { proxy }
        reset("Системный HTTP-прокси Android · VPN", listOf("httpProxy", "httpBypass")) { UsageFeatures.showAndroidHttpProxy(features, configuredHttpProxy) }
        reset("Дополнительные входы для приложений телефона", listOf("customInbounds")) { proxy }
        row("Расширенные настройки DNS", "advanced-dns", "расширенные dns", "параметры dns")
        dns("remoteNoAAAA", "Не выдавать IPv6-адреса через DNS VPN", "dns ipv6 aaaa", "фильтрация ipv6 ответов vpn", "aaaa vpn")
        dns("directNoAAAA", "Не выдавать IPv6-адреса через прямой DNS", "aaaa прямой dns", "фильтрация ipv6 ответов напрямую")
        dns("fakeIp", "Выдавать виртуальные IP-адреса", "FakeIP", "виртуальные адреса dns") { UsageFeatures.showFakeIp(features, configuredFakeIp) }
        dns("fakeNoAAAA", "FakeIP без IPv6", "fakeip ipv6", "fakeip aaaa") { UsageFeatures.showFakeIp(features, configuredFakeIp) }
        dns("hosts", "Учитывать системный hosts-файл", "hosts", "системный hosts")
        dns("answers", "Предопределённые ответы", "собственные ответы DNS", "записи hosts", "статический dns")
        dns("cache", "Кэш DNS", "кэш", "dns cache", "кеш dns")
        dns("capacity", "Ёмкость кэша", "размер кэша dns", "dns cache capacity")
        dns("optimistic", "Оптимистичный кэш", "optimistic cache", "оптимистичный кеш")
        dns("optimisticTimeout", "Срок устаревшего ответа", "срок оптимистичного кэша", "optimistic timeout")
        dns("timeout", "Таймаут DNS", "таймаут ДНС", "время ожидания dns", "dns timeout")
        dns("strategy", "Разрешение доменов", "порядок ip адресов", "dns strategy", "сначала ipv4", "сначала ipv6")
        reset("Фильтрация IPv6-ответов DNS", listOf("remoteNoAAAA", "directNoAAAA"), dns = true)
        reset("Виртуальные адреса · FakeIP", listOf("fakeIp", "fakeNoAAAA"), dns = true) { UsageFeatures.showFakeIp(features, configuredFakeIp) }
        reset("Собственные ответы DNS", listOf("hosts", "answers"), dns = true)
        reset("Кэш DNS", listOf("cache", "capacity", "optimistic", "optimisticTimeout"), dns = true)
        reset("Время ожидания DNS", listOf("timeout"), dns = true)
        reset("Порядок IP-адресов в ответах", listOf("strategy"), dns = true)
        row(GEO, "geo-databases-card", "геобазы", "geoip", "geosite", "базы стран", "базы доменов")
        row("Источник баз GeoIP и GeoSite", "routing-setting.source", "источник геобаз", "Loyalsoldier", "v2fly")
        row("Обновить базу GeoIP · IP-сети", "geo-download-geoip", "скачать geoip", "обновить геоайпи")
        row("Обновить базу GeoSite · домены", "geo-download-geosite", "скачать geosite", "обновить геосайт")
        row("Собственные адреса геобаз", "geo-custom-card", "свои адреса geoip geosite", "url геобаз")
        row("Свой адрес GeoIP", "routing-setting.geoipUrl", "geoip.dat", "ссылка geoip")
        row("Свой адрес GeoSite", "routing-setting.geositeUrl", "geosite.dat", "ссылка geosite")
        row("Сбросить адреса геобаз", "reset-group:geo:geoipUrl,geositeUrl", "сброс адресов geoip geosite")
    }
}
