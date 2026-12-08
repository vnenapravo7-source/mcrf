package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject

/** Explicit reset boundaries. A setting reset never deletes connection/account data. */
internal object SettingsResetPlan {
    enum class Choice(val title:String,val description:String) {
        APPEARANCE("Только оформление","Тема, цвета, шрифты, анимации и расположение элементов. Сеть и маршруты сохранятся."),
        NETWORK("Только сетевые настройки","TUN, порты, общий DNS, параметры ядер и обновления подписок. Списки маршрутов, правила приложений и полученные правила сохранятся."),
        ROUTING("Только маршрутизацию","Локальные правила, группы и исключения приложений вернутся к начальным в простом и экспертном режимах. DNS и подключения сохранятся. Полученные правила подписок останутся данными источника."),
        ALL_SETTINGS("Все настройки","Оформление, сеть, поведение и локальная маршрутизация вернутся к начальным. Подключения, подписки и сохранённые аккаунты останутся."),
        ALL_WITH_ENGINES("Все настройки и удалить движки","Сначала сброс настроек с сохранением подключений, подписок и аккаунтов. Затем Android предложит удалить каждый установленный движок. История изменений настроек и бэкапы сохранятся."),
        CONNECTION_DATA("Удалить подключения, подписки и аккаунты","Будут удалены подключения, подписки, токены VK, WARP/MASQUE и привязка инвайта. Оформление, локальные списки маршрутов, данные деплоя, доверенные SSH-ключи и движки сохранятся. Бэкапы и история могут содержать прежние данные.")
    }

    val appearanceKeys:Set<String> get()=setOf("theme",RandomAppearance.KEY,ColdLaunchSwarm.KEY,
        AppearanceMotion.SLIDER,AppearanceMotion.MATH,AppearanceMotion.MATH_BODY,AppearanceMotion.GRID,AppearanceMotion.EYE,
        GlitchAnimationSpeed.KEY,BottomNavigationStyle.POSITION,HomeUiTheme.LEGACY_LAYOUT_KEY,ConnectionAppearance.MERGED,
        ConnectionAppearance.MERGED_DEFAULT_APPLIED,ConnectionAppearance.MERGED_DEFAULT_210_APPLIED,
        ConnectionAppearance.STYLE,ConnectionAppearance.TOGGLE_MAIN_ONLY,ConnectionAppearance.COMPACT,ConnectionAppearance.SERVER_ORBIT,
        ConnectionAppearance.EXIT,ConnectionIndicator.KEY,AppTypography.ENABLED,AppTypography.DISPLAY,AppTypography.INTERFACE,
        HomeUiTheme.GRADIENT_KEY,HomeUiTheme.MODE_KEY,HomeUiTheme.V2_DEFAULTS_APPLIED,EdgePanelAppearance.ORBIT_COLLAPSED,ExpressiveWallpaper.ENABLED,
        ExpressiveWallpaper.GRAYSCALE_OFFLINE,ExpressiveWallpaper.MATCH_COLORS,ExpressiveBackdrop.ENABLED,ExpressiveBackdrop.INTENSITY,
        UiConstructor.KEY,ConnectionControlsDock.HIDDEN,EdgePanelAppearance.HIDDEN,EdgePanelAppearance.PINNED,EdgePanelAppearance.CLASSIC_PINNED,
        PatternWallpaper.KEY)+EdgePanelAppearance.items.keys+UserThemeColors.keys+DashboardUi.themeColorKeys(true)+
        DashboardUi.themeColorKeys(false)+NotificationTrafficSettings.keys+
        ExpressiveWallpaper.Option.entries.map {it.key}

    private val networkKeys=setOf("tun","port","dns","subscriptionHours")
    private val networkSections=setOf(CoreTuningSettings.KEY,OptionalCoreSettings.KEY,SubscriptionOptions.SECTION,
        CarrierStreamDefaults.SECTION,WarpSettings.SECTION,BsWifiSettings.KEY,BsScreenOffSettings.KEY)
    private val tunRouteKeys=setOf("bypassPrivate","privateRanges","bypassDirectIps")
    private val accountSections=setOf(WdttMasqueStore.SECTION,WarpRegistrationStore.SECTION,"inviteCode","inviteDeviceId","webDavBackup","localProxy")

    fun information(choice:Choice):String=when(choice) {
        Choice.APPEARANCE->"Сбросятся:\n• Светлая/тёмная/AMOLED-тема, цвета и узор фона.\n• Выбор шрифтов и визуальных эффектов.\n• Анимации, индикатор соединения и оформление карточек.\n• Расположение навигации, боковой панели и элементов управления.\n• Вид и частота счётчиков в уведомлении.\n\nСохранятся: сеть, оба набора маршрутов, подключения, подписки, аккаунты и движки. Режим «Простой/Экспертный» сохраняется."
        Choice.NETWORK->"Сбросятся:\n• MTU, адреса и IPv6 TUN, локальные порты, LAN и системный HTTP-прокси.\n• Общий DNS, кэш и стандартные параметры DNS.\n• MUX, фрагментация, uTLS, тайм-ауты, NTP и настройки дополнительных ядер.\n• Интервал и параметры обновления подписок, число потоков, параметры WARP и БС Wi-Fi/экрана.\n• Переподключение, автовосстановление и политики экономии трафика/батареи.\n\nСохранятся: правила и группы в простом/экспертном режимах, выходы правил, списки приложений, исключения TUN, DNS отдельных правил, произвольные DNS-правила и полученные серверные правила. Подключения, аккаунты, выбранный движок и оформление сохраняются."
        Choice.ROUTING->"Сбросятся:\n• Ручные правила, группы, выход по умолчанию и привязки к серверам — в обоих режимах интерфейса.\n• Исключения и VPN-списки приложений, временные правила, локальные геосписки и приоритет источника правил.\n• Сохранённые маршруты внутри сетевых профилей расписания.\n\nВернутся начальные правила приложения. Сохранятся: сетевые параметры, DNS, оформление, подключения, подписки, аккаунты и движки. Правила, полученные от провайдера, остаются данными источника. На сервере ничего не изменяется."
        Choice.ALL_SETTINGS,Choice.ALL_WITH_ENGINES->"Сбросятся:\n• Всё перечисленное в оформлении, сети и маршрутизации.\n• Автовыбор, поведение приложения, видимость разделов и выбор основного движка.\n• Настройки Anubis, сетевые профили и расписание автоприменения.\n\nСохранятся: подключения и подписки, их данные доступа, аккаунты VK/WARP/MASQUE, инвайт, авторизация прокси, данные деплоя и доверенные SSH-ключи. Бэкапы и история сохраняются.\n\n"+if(choice==Choice.ALL_WITH_ENGINES)"Дополнительно откроется системное удаление всех найденных пакетов движков. Их список будет показан перед подтверждением. Каждый пакет удаляется только после подтверждения Android; отменённые пакеты останутся."else"Установленные движки остаются."
        Choice.CONNECTION_DATA->"Удалятся:\n• Все подключения и подписки с их сохранёнными паролями/ключами.\n• Выбранный сервер, пулы и серверные привязки правил.\n• Токены VK, аккаунты WARP/MASQUE, привязка инвайта и сохранённые данные локальной авторизации прокси.\n• Сетевые профили и расписания со ссылками на удаляемые подключения.\n\nЛокальные API-контроллеры и LAN/HTTP-раздача отключатся, чтобы не остаться без авторизации.\n\nСохранятся: оформление, ручные доменные/IP/приложенные правила, остальные сетевые параметры, движки, данные деплоя и доверенные SSH-ключи. Это не удаление удалённых аккаунтов. Бэкапы и история могут восстановить прежние данные."
    }

    fun includesRouting(choice:Choice)=choice in setOf(Choice.ROUTING,Choice.ALL_SETTINGS,Choice.ALL_WITH_ENGINES)
    fun values(source:Map<String,String>,choice:Choice,initialRouting:JSONObject):Map<String,String> {
        require(source.keys==setOf("profile.enc","connections.enc","routing.enc","preferences.enc"))
        val next=source.toMutableMap()
        var prefs=JSONObject(source.getValue("preferences.enc").ifBlank {"{}"})
        val controllerAuth=prefs.optJSONObject(CoreTuningSettings.KEY)?.let {old->JSONObject().apply {
            for(key in listOf("apiSecret","clashSecret"))if(old.has(key))put(key,old.get(key))
        }}
        val routing=JSONObject(source.getValue("routing.enc"))
        when(choice) {
            Choice.APPEARANCE->appearanceKeys.forEach(prefs::remove)
            Choice.NETWORK->{
                networkKeys.forEach(prefs::remove);networkSections.forEach(prefs::remove)
                prefs.optJSONObject(ClientTunSettings.KEY)?.let {old->
                    val tun=JSONObject();tunRouteKeys.filter(old::has).forEach {tun.put(it,old.get(it))}
                    if(tun.length()==0)prefs.remove(ClientTunSettings.KEY)else prefs.put(ClientTunSettings.KEY,tun)
                }
                prefs.optJSONObject(ClientBehaviorSettings.KEY)?.let {old->
                    val retained=JSONObject();if(old.has("hideRecents"))retained.put("hideRecents",old.getBoolean("hideRecents"))
                    prefs.put(ClientBehaviorSettings.KEY,retained)
                }
                routing.put("globalDns",DnsConfig.defaults())
                // Custom DNS rules are route policy: retain that complete document and its tags.
                val custom=routing.optJSONObject("advancedDns")?.optString("custom").orEmpty()
                val customEnabled=routing.optJSONObject("advancedDns")?.optBoolean("enabled")==true
                val preserveCustom=custom.isNotBlank()&&JSONObject(custom).optJSONArray("rules")?.length()?.let {it>0}==true
                routing.put("advancedDns",AdvancedDnsConfig.defaults().apply {if(preserveCustom)put("custom",custom).put("enabled",customEnabled)})
                next["routing.enc"]=routing.toString()
            }
            Choice.ROUTING->Unit
            Choice.ALL_SETTINGS,Choice.ALL_WITH_ENGINES->{
                prefs=BackupDefaults.settingsForReset(prefs,BackupDefaults.Scope.ALL_SETTINGS)
                // Schedules/profile snapshots are settings, not accounts. Do not let an old
                // approved snapshot silently bring the reset routes back on the next network event.
                prefs.remove(ConditionProfiles.KEY);prefs.remove(BehaviorSchedule.KEY)
            }
            Choice.CONNECTION_DATA->{
                next["profile.enc"]="";next["connections.enc"]=ConnectionCatalogue("").serialize()
                accountSections.forEach(prefs::remove)
                prefs.optJSONObject(AndroidDeployBackupSettings.SECTION)?.remove("vk")
                prefs.optJSONObject(CoreTuningSettings.KEY)?.apply {remove("apiSecret");remove("clashSecret");put("apiEnabled",false);put("clashEnabled",false)}
                prefs.optJSONObject(ClientTunSettings.KEY)?.apply {put("httpProxy",false);put("shareLan",false)}
                listOf("selected","catalogueProfile",AutoVpnReturn.KEY,BsAutoSelectionPolicy.LAST_VPN,BsAutoSelectionPolicy.LAST_BS).forEach(prefs::remove)
                // These snapshots also carry pools and credentials to deleted connections.
                prefs.remove(ConditionProfiles.KEY);prefs.remove(BehaviorSchedule.KEY)
                clearServerReferences(routing)
                next["routing.enc"]=routing.toString()
            }
        }
        if(choice in setOf(Choice.NETWORK,Choice.ALL_SETTINGS,Choice.ALL_WITH_ENGINES)&&controllerAuth!=null&&controllerAuth.length()>0)
            prefs.put(CoreTuningSettings.KEY,controllerAuth)
        if(includesRouting(choice)) {
            val reset=resetRouting(routing,initialRouting,choice==Choice.ROUTING)
            next["routing.enc"]=reset.toString()
            if(choice==Choice.ROUTING)resetProfileRoutes(prefs,initialRouting)
            val catalogue=JSONObject(next.getValue("connections.enc"))
            catalogue.optJSONObject("edits")?.let {edits->edits.keys().forEach {id->edits.optJSONObject(id)?.remove(ServerRoutingMode.KEY)}}
            next["connections.enc"]=catalogue.toString()
        }
        next["preferences.enc"]=prefs.toString()
        return next.toMap()
    }
    private fun resetRouting(old:JSONObject,defaults:JSONObject,keepDns:Boolean)=JSONObject(defaults.toString()).apply {
        if(keepDns)for(key in listOf("globalDns","advancedDns"))old.opt(key)?.let {put(key,it)}
        ExperienceRouting.ensure(this)
    }
    private fun resetProfileRoutes(prefs:JSONObject,defaults:JSONObject) {
        val profiles=prefs.optJSONObject(ConditionProfiles.KEY)?:return
        fun reset(config:JSONObject?){config?.optJSONObject("routing")?.let {config.put("routing",resetRouting(it,defaults,true))}}
        reset(profiles.optJSONObject("fallback"))
        profiles.optJSONArray("profiles")?.let {rows->repeat(rows.length()){reset(rows.getJSONObject(it).optJSONObject("configuration"))}}
    }
    private fun clearServerReferences(root:JSONObject) {
        // Remove only server-selection attachments; keep domain/IP/app conditions.
        fun visit(value:Any) {
            when(value) {
                is JSONObject->{
                    value.remove(RouteServerPlan.KEY);value.remove(RouteServerPlan.POOL);value.remove(RouteServerPlan.AUTO);value.remove(RouteServerPlan.VIA_CURRENT)
                    if(value.has("rules")){value.remove(RoutingConnectionBinding.KEY)}
                    value.keys().asSequence().toList().forEach {visit(value.get(it))}
                }
                is JSONArray->repeat(value.length()){visit(value.get(it))}
            }
        }
        visit(root)
    }
}
