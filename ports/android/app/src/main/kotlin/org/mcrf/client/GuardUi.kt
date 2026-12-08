package org.mcrf.client

import android.app.AlertDialog
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputFilter
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import org.json.JSONObject
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** Local, read-only snapshot for the Assistant. It never probes a server or public-IP service. */
internal object GuardDiagnostics {
    data class Row(val title: String, val detail: String, val concern: Boolean = false, val positive: Boolean = false)
    data class Section(val title: String, val rows: List<Row>)
    class MaskingVersion private constructor(private val digest:List<Byte>) {
        override fun equals(other:Any?)=other is MaskingVersion&&digest==other.digest
        override fun hashCode()=digest.hashCode()
        override fun toString()="GuardMaskingVersion(redacted)"
        companion object {
            fun of(context:Context,entry:ServerImport.Server):MaskingVersion {
                val data=ConnectionEdits.snapshot(entry).put("engine",ClientPrimarySelection.selected(context).orEmpty())
                return MaskingVersion(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(data.toString().toByteArray(Charsets.UTF_8)).toList())
            }
        }
    }
    data class Report(val sections: List<Section>, val selectedRdapIp: String? = null, val profileId:String? = null,
                      val profileTcpPort:Int?=null,val maskingVersion:MaskingVersion?=null,val serverHost:String?=null)

    fun collect(context: Context): Report {
        val app = context.applicationContext
        val active = McrfVpnService.guardRouteContext()
        val endpoint = selectedEndpoint(app,active)
        return Report(listOf(routing(app, endpoint,active), Section("Маскировка", endpoint.profile.rows.filter {
            it.title in setOf("TLS / REALITY", "Проверка сертификата")
        }.ifEmpty {listOf(Row("TLS", "Этот формат подключения не предоставляет параметры TLS для оценки."))} +
            Row("mTLS", "Проверка клиентского сертификата сервера этим замером не подтверждается."))),
            endpoint.rdapIp,endpoint.profileId,endpoint.profileTcpPort,endpoint.maskingVersion,endpoint.host)
    }

    fun selectedProfileId(context:Context):String =
        McrfVpnService.guardRouteContext()?.serverId?:savedProfileId(context)

    private fun savedProfileId(context:Context):String =
        context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE).getString("selected", "").orEmpty()

    private data class SelectedEndpoint(
        val row: Row,
        val profile: Section,
        val rdapIp: String?,
        val literal: InetAddress? = null,
        val projectRouting: ((JSONObject,List<String>)->JSONObject)? = null,
        val profileId:String? = null,
        val profileTcpPort:Int?=null,
        val maskingVersion:MaskingVersion?=null,
        val host:String?=null,
    )

    private fun selectedEndpoint(context: Context, active:McrfVpnService.Companion.GuardRouteContext?): SelectedEndpoint {
        val id = active?.serverId ?: savedProfileId(context)
        val addressTitle = if(active!=null) "Адрес в профиле текущего подключения" else "Адрес выбранного профиля"
        if (id.isBlank()) {
            val message=if(active==null)"Профиль не выбран." else "Служба ещё не сообщила, какой профиль используется."
            return SelectedEndpoint(Row(addressTitle,message,active!=null),
                Section("Параметры выбранного профиля", listOf(Row("Сводка",message))),null)
        }
        val (catalogue,entries)=runCatching {Connections(context).apply {load()}.let {it to it.entries()}}.getOrElse {
            return SelectedEndpoint(
                Row(addressTitle, "Не удалось прочитать сохранённые подключения.", true),
                Section("Параметры выбранного профиля", listOf(Row("Сводка", "Сохранённые подключения недоступны.", true))), null,
            )
        }
        val projectRouting:(JSONObject,List<String>)->JSONObject={saved,pool->
            SubscriptionRouting.projectPool(saved,pool.ifEmpty {listOf(id)},catalogue.subscriptions(),entries)
        }
        val selected = entries.firstOrNull { it.id == id }
            ?: return SelectedEndpoint(
                Row(addressTitle, "Подключение не найдено в сохранённом каталоге.", true),
                Section("Параметры выбранного профиля", listOf(Row("Сводка", "Подключение не найдено.", true))), null,
                projectRouting=projectRouting,
            )
        val host = selected.host.trim().removeSurrounding("[", "]")
        val literal = runCatching { RouteRules.literal(host) }.getOrNull()
        val description = when {
            host.isBlank() -> "В сохранённом профиле нет адреса."
            literal == null -> "Имя хоста: $host · DNS не выполнялся."
            literal is Inet4Address && privateV4(literal.address) -> "Частный IPv4-литерал: $host."
            literal is Inet6Address && uniqueLocalV6(literal.address) -> "Частный IPv6 ULA-литерал: $host."
            specialAddress(literal) -> "Специальный/локальный IP-литерал: $host."
            literal is Inet4Address -> "Внешний IPv4-диапазон в профиле: $host · глобальная доступность не проверялась."
            else -> "Внешний IPv6-диапазон в профиле: $host · глобальная доступность не проверялась."
        }
        return SelectedEndpoint(
            Row(addressTitle, description +
                " Префикс/ASN не хранится в профиле; регистрационный префикс можно получить отдельно через RDAP."),
            profileSummary(selected),
            literal?.takeIf(RdapRegistryLookup::isCandidate)?.hostAddress?.substringBefore('%'),
            literal,
            projectRouting,
            selected.id,
            selected.outbound?.takeIf {outbound->
                selected.protocol in setOf("vless","vmess","trojan","socks","http","https","ssh","anytls")&&
                    outbound.optString("network")!="udp"&&
                    outbound.optString("transport")!="quic"&&
                    outbound.optJSONObject("transport")?.optString("type")!="quic"&&
                    outbound.optInt("server_port")==selected.port&&
                    outbound.optString("server").trim().removeSurrounding("[", "]").equals(host,true)
            }?.let {selected.port.takeIf {port->port in 1..65535}},
            MaskingVersion.of(context,selected),
            host,
        )
    }

    /** Reads only non-secret fields from the saved outbound; never resolves the host or starts an engine. */
    private fun profileSummary(server: ServerImport.Server): Section {
        fun token(value: String, fallback: String = "другой") =
            value.takeIf { it.length in 1..32 && it.all { c -> c.isLetterOrDigit() || c in "._+-" } }
                ?.uppercase(java.util.Locale.ROOT) ?: fallback
        val rows = mutableListOf(
            Row("Протокол", token(server.protocol)),
        )
        val outbound = server.outbound
        if (outbound == null) {
            val engine = when {
                server.carrier != null -> "Профиль обслуживается отдельным адаптером."
                server.endpoint != null -> "Профиль типа ${token(server.protocol)}; транспортные поля представлены endpoint-структурой."
                server.configuration != null -> "Пользовательская конфигурация движка; её внутренние параметры Guard не раскрывает."
                else -> "У сохранённого профиля нет доступного outbound-снимка."
            }
            rows += Row("Транспорт и TLS", engine)
            rows += Row("Локальная согласованность", "Сверка параметров недоступна для этого формата профиля.")
            return Section("Параметры выбранного профиля", rows)
        }

        val transport = outbound.optJSONObject("transport")
        val transportType = transport?.optString("type")?.takeIf(String::isNotBlank)
            ?: if (server.protocol in setOf("hysteria", "hysteria2", "tuic")) "quic" else "tcp"
        rows += Row("Транспорт", token(transportType))

        val tls = outbound.optJSONObject("tls")
        val tlsEnabled = tls?.optBoolean("enabled", false) == true
        val reality = tls?.optJSONObject("reality")?.optBoolean("enabled", false) == true
        rows += Row("TLS / REALITY", when {
            reality -> "REALITY включён в сохранённых параметрах."
            tlsEnabled -> "TLS включён в сохранённых параметрах."
            else -> "TLS/REALITY не включён в сохранённых параметрах."
        })
        if(tlsEnabled&&tls?.optBoolean("insecure")==true)
            rows+=Row("Проверка сертификата","В профиле разрешён TLS без проверки сертификата сервера.",true)
        if(tlsEnabled&&server.port in 1..65535&&server.port!=443)
            rows += Row("Порт TLS в профиле","Указан порт ${server.port}. Чтобы проверить публичный HTTPS на этом порту, нужен отдельный сетевой замер.")

        val profileHost = server.host.trim().removeSurrounding("[", "]")
        val outboundHost = outbound.optString("server").trim().removeSurrounding("[", "]")
        val outboundPort = outbound.optInt("server_port", -1)
        val hostConsistent = outboundHost.isNotBlank() && profileHost.equals(outboundHost, ignoreCase = true)
        val portConsistent = outboundPort in 1..65535 && outboundPort == server.port
        rows += Row("Адрес и порт", when {
            outboundHost.isBlank() || outboundPort !in 1..65535 -> "В outbound нет полного адреса и порта для локальной сверки."
            hostConsistent && portConsistent -> "Поля outbound совпадают с адресом и портом карточки профиля."
            !hostConsistent && !portConsistent -> "Адрес и порт outbound отличаются от карточки профиля."
            !hostConsistent -> "Адрес outbound отличается от карточки профиля."
            else -> "Порт outbound отличается от карточки профиля."
        }, outboundHost.isNotBlank() && outboundPort in 1..65535 && (!hostConsistent || !portConsistent))

        val serverName = tls?.optString("server_name")?.trim().orEmpty()
            .ifBlank { tls?.optString("serverName")?.trim().orEmpty() }
        val profileHostIsLiteral = RouteRules.literal(profileHost) != null
        val sniHostRelation = when {
            !tlsEnabled -> "Для TLS-сверки имя не применяется."
            serverName.isBlank() -> "Имя TLS/SNI не задано явно; проверьте, как его выбирает движок."
            profileHost.isBlank() -> "Задано имя TLS/SNI, но адрес профиля для локального сравнения пуст."
            profileHostIsLiteral -> "Задано отдельное имя TLS/SNI; автоматически сравнить его с IP нельзя."
            serverName.equals(profileHost, ignoreCase = true) -> "Имя TLS/SNI совпадает с доменным адресом профиля."
            else -> "Имя TLS/SNI отличается от доменного адреса профиля; это может быть намеренной настройкой."
        }
        rows += Row("Имя TLS / SNI", sniHostRelation,
            tlsEnabled && serverName.isBlank())

        transport?.let { node ->
            when (transportType.lowercase(java.util.Locale.ROOT)) {
                "grpc" -> rows += Row("Параметр gRPC", if (node.optString("service_name").isBlank())
                    "Имя сервиса не задано." else "Имя сервиса задано.")
                "xhttp", "splithttp" -> rows += Row("Параметр XHTTP", if (node.optString("mode").isBlank())
                    "Режим не задан явно; движок применит своё значение по умолчанию." else "Режим задан.")
                "ws" -> rows += Row("Параметры WebSocket", "Путь ${if (node.optString("path").isBlank()) "не задан" else "задан"}; Host ${if (node.optJSONObject("headers")?.optString("Host").isNullOrBlank()) "не задан" else "задан"}.")
                "httpupgrade" -> rows += Row("Параметры HTTP Upgrade", "Путь ${if (node.optString("path").isBlank()) "не задан" else "задан"}; Host ${if (node.optString("host").isBlank()) "не задан" else "задан"}.")
            }
        }
        rows += Row("Ограничение", "Это сравнение сохранённых полей. Guard не строит итоговую конфигурацию движка, не запускает профиль и не проверяет сервер.")
        return Section("Параметры выбранного профиля", rows)
    }

    private fun privateV4(bytes: ByteArray): Boolean {
        val first = bytes[0].toInt() and 0xff
        val second = bytes[1].toInt() and 0xff
        return first == 10 || first == 172 && second in 16..31 || first == 192 && second == 168
    }

    private fun uniqueLocalV6(bytes: ByteArray): Boolean =
        bytes.size == 16 && (bytes[0].toInt() and 0xfe) == 0xfc

    private fun specialAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress || address.isMulticastAddress || address.isSiteLocalAddress) return true
        val bytes = address.address
        if (address is Inet4Address) {
            val first = bytes[0].toInt() and 0xff
            val second = bytes[1].toInt() and 0xff
            val third = bytes[2].toInt() and 0xff
            return first == 0 || first == 100 && second in 64..127 ||
                first == 192 && (second == 0 || second == 88 && third == 99 || second == 0 && third == 2) ||
                first == 198 && (second == 18 || second == 19 || second == 51 && third == 100) ||
                first == 203 && second == 0 && third == 113 || first >= 224
        }
        if (address is Inet6Address) {
            return uniqueLocalV6(bytes) || (bytes[0].toInt() and 0xff) == 0x20 &&
                (bytes[1].toInt() and 0xff) == 0x01 && (bytes[2].toInt() and 0xff) == 0x0d &&
                (bytes[3].toInt() and 0xff) == 0xb8
        }
        return true
    }

    private fun routing(context: Context, endpoint: SelectedEndpoint, active:McrfVpnService.Companion.GuardRouteContext?): Section {
        val raw = runCatching { ProfileStore(context, "routing.enc").read() }.getOrNull()
            ?: return Section("Маршрутизация", listOf(Row("Настройки", "Не удалось прочитать локальный снимок маршрутов.", true)))
        if (raw.isBlank()) return Section("Маршрутизация", listOf(Row("Настройки", "Сохранённые маршруты ещё не найдены.")))
        return runCatching {
            val mode=ExperienceModeStore(context).load()
            val saved=ExperienceRouting.project(JSONObject(raw),mode)
            val policy=ProfilePolicyRuntime.active(context)?.takeIf {it.configuration!=null&&(active==null||it.id==active.policyOwner)}
            val projected=if(policy==null)endpoint.projectRouting?.let {project->
                runCatching {project(JSONObject(saved.toString()),active?.pool.orEmpty())}
            }
                else runCatching {policy.routing {saved}}
            val evaluated=(projected?.getOrNull()?:saved).let {if(active?.manual==true)RoutingConnectionBinding.forManualVpn(it)else it}
            val preferences=ProfilePolicyRuntime.preferences(context)
            val engine=if(active!=null)active.engine else runCatching {ClientPrimarySelection.selected(context)}.getOrNull()
            val assessment = routingAssessment(evaluated,
                core=engine,
                vpn=active?.vpn ?: preferences.getBoolean("tun",true),
                dnsViaProxy=runCatching { ClientBehaviorStore.load(context).dnsViaProxy }.getOrNull(),
                context=context)
            val engineLabel=when(engine){
                "singbox"->"sing-box"
                "steer"->"Steer"
                ClientXrayPrimaryIdentity.KIND->"Xray"
                WgAddonPolicy.KIND->"WG/AWG"
                BsNativeContract.CHOICE->"БС"
                else->"Не определён"
            }
            val contextRows=listOf(Row("Движок подключения",engineLabel))
            assessment.copy(rows = contextRows+assessment.rows)

        }.getOrElse {
            Section("Маршрутизация", listOf(Row("Настройки", "Не удалось разобрать сохранённый снимок маршрутов.", true)))
        }
    }

    internal fun endpointBlockAssessment(state: JSONObject, endpoint: InetAddress?): Row {
        val title = "IP профиля в правилах блокировки"
        if (endpoint == null) return Row(title, "Для сравнения нужен числовой IP в профиле. DNS не выполнялся.")
        val address = ClientTunCidr.parse("${endpoint.hostAddress}/${endpoint.address.size * 8}")
        val rules = state.optJSONArray("rules")
        val positions = mutableListOf<Int>()
        var skipped = false
        repeat(rules?.length() ?: 0) { index ->
            val rule = rules?.optJSONObject(index) ?: return@repeat
            if (!rule.optBoolean("enabled", true) || rule.optString("target") != "block") return@repeat
            val mode = rule.optString("mode", "addresses")
            if (mode == "apps") return@repeat
            if (mode != "addresses" || rule.has("nativeMatch") || rule.optBoolean("invert")) {
                skipped = true
                return@repeat
            }
            val parsed = runCatching { RouteRules.parse(rule.optString("text")) }.getOrElse {
                skipped = true
                return@repeat
            }
            if (rule.has("presetIds") || parsed.getValue("geoip").isNotEmpty()) skipped = true
            if (parsed.getValue("ip_cidr").any { cidr ->
                    val range = runCatching { ClientTunCidr.parse(cidr) }.getOrNull()
                    if (range == null) skipped = true
                    range?.overlaps(address) == true
                }
            ) positions += index + 1
        }
        val match = if (positions.isEmpty()) {
            "Совпадений с явными IP/CIDR нет."
        } else {
            val remaining = if (positions.size > 5) " и ещё в ${positions.size - 5}" else ""
            "Явные IP/CIDR совпали в правилах № ${positions.take(5).joinToString()}$remaining."
        }
        val scope = if (skipped) " Часть правил с дополнительными условиями или списками не проверена." else ""
        return Row(title, "$match$scope Сравнение сохранённых адресов. Действие правил и доступность сервера не проверялись.",
            positions.isNotEmpty())
    }

    internal fun appTimeoutAssessment(state: JSONObject, core: String?, vpn: Boolean?, dnsViaProxy: Boolean?): Row {
        val title = AppDestinationTimeout.LABEL
        return runCatching {
            val rules = AppDestinationTimeout.active(state)
            if (rules.isEmpty()) return Row(title, "Включённых правил нет.")
            rules.forEach(AppDestinationTimeout::validate)
            val packages = rules.flatMapTo(linkedSetOf(), AppDestinationTimeout::packages)
            val scope = RoutingAppPolicies.systemScope(state)
            val included = state.optString("appMode") == "include"
            val outside = packages.count { it in scope.direct || included && it !in scope.forced }
            val requiresDomainDns = rules.any { rule ->
                val selectors = RouteRules.parse(rule.getString("text"))
                PresetRules.ids(rule).isNotEmpty() || selectors.getValue("domain").isNotEmpty() ||
                    selectors.getValue("domain_suffix").isNotEmpty()
            }
            val issues = mutableListOf<String>()
            if (vpn == false) issues += "В сохранённых настройках выбран режим прокси. Подмена требует системного VPN."
            if (core != null && core != "singbox") issues += "Выбранный основной движок не поддерживает это действие."
            if (outside > 0) issues += "Вне системного VPN по локальным правилам: $outside из ${packages.size} выбранных приложений."
            if (requiresDomainDns) {
                val dns = state.optJSONObject("advancedDns")
                val custom = dns?.optString("custom")?.isNotBlank() == true
                val hasFakeFamily = dns != null && (dns.optString("strategy") != "ipv6_only" ||
                    !dns.optBoolean("fakeNoAAAA",true) && !dns.optBoolean("remoteNoAAAA"))
                when {
                    dnsViaProxy == true -> issues += "Режим DNS через прокси отключает FakeIP для этих правил."
                    dns == null || !dns.optBoolean("enabled") -> issues += "Для доменных условий нужен включённый расширенный DNS с FakeIP."
                    custom -> issues += "FakeIP в собственном DNS JSON проверяется при запуске."
                    !dns.optBoolean("fakeIp") || dns.optString("final") == "direct" || state.optString("defaultTarget") == "direct" || !hasFakeFamily ->
                        issues += "Сохранённые условия DNS не дают FakeIP для доменных правил."
                }
            }
            val details = listOf("Правил: ${rules.size} · приложений: ${packages.size}.") + issues +
                "Результат по сохранённым настройкам. Ответы DNS и трафик не проверялись."
            Row(title, details.joinToString(" "), issues.isNotEmpty())
        }.getOrElse { Row(title, "Не удалось оценить сохранённые правила подмены.", true) }
    }

    internal fun countryDirectAssessment(state:JSONObject,core:String?,xraySupportsPolicy:Boolean?=null):Row {
        val saved=state.optJSONArray("rules")
        val marked=(0 until (saved?.length()?:0)).mapNotNull {saved?.optJSONObject(it)}
            .filter {it.optString("builtinPreset")==RouteRules.COUNTRY_DIRECT}
        val active=marked.filter {it.optBoolean("enabled",true)}
        val direct=active.any {it.optString("mode")=="addresses"&&it.optString("target")=="direct"&&
            !it.optBoolean("invert")&&!it.has("nativeMatch")&&it.optString("text").isNotBlank()}
        val message=when {
            direct&&core==ClientXrayPrimaryIdentity.KIND&&xraySupportsPolicy!=true ->
                "Правило сохранено. Для этого набора маршрутов совместимость с Xray не подтверждена."
            direct -> "Есть включённое прямое правило РФ. Порядок совпадения и прохождение трафика проверяются отдельно."
            active.isNotEmpty() -> "Сохранённый пресет РФ изменён и не задаёт однозначный прямой маршрут."
            marked.isNotEmpty() -> "Пресет «РФ напрямую» выключен."
            else -> "Явный пресет отсутствует. Российские адреса могут покрываться другими правилами."
        }
        return Row("Сервисы РФ",message,!direct||(core==ClientXrayPrimaryIdentity.KIND&&xraySupportsPolicy!=true))
    }

    /** Inspects saved routing and bundled rule data. It never starts an engine. */
    internal fun routingAssessment(state: JSONObject, core: String? = null, vpn: Boolean? = null,
                                   dnsViaProxy: Boolean? = null, context: Context? = null): Section {
        return runCatching {
            val xraySupportsPolicy = if (core == ClientXrayPrimaryIdentity.KIND)
                ClientXrayPrimaryRuntime.supportsRoutingPolicy(state, context) else null
            val rules = state.optJSONArray("rules")
            val enabledRules = rules?.let { values ->
                (0 until values.length()).count { values.optJSONObject(it)?.optBoolean("enabled", true) == true }
            }
            val appMode = when (state.optString("appMode", "all")) {
                "include" -> "Только список VPN"
                "exclude" -> "Все, кроме списка исключений"
                else -> "Все приложения"
            }
            val excluded = state.optJSONArray("excludedApps")?.length() ?: 0
            val vpnApps = state.optJSONArray("vpnApps")?.length() ?: 0
            val defaultExit = when (state.optString("defaultTarget")) {
                "direct" -> "напрямую"
                "proxy" -> "через прокси"
                "block" -> "блокировать"
                else -> "не определён по сохранённому значению"
            }
            val ruPackages = runCatching { RoutingDefaultsRussianAppsPolicy.systemPackages(state) }.getOrDefault(emptySet())
            val ruConflictSet = if (rules != null) runCatching {
                RoutingDefaultsRussianAppsPolicy.conflicts(state, ruPackages)
            }.getOrNull() else null
            val overlaps = ruConflictSet?.size ?: -1
            val checkerRules = rules?.let { values ->
                (0 until values.length()).mapNotNull(values::optJSONObject)
                    .filter { rule -> runCatching { PresetRules.IP_CHECKERS in PresetRules.ids(rule) }.getOrDefault(false) }
            }.orEmpty()
            val (checkerRows, compoundCheckers) = checkerRules.partition { rule ->
                rule.optString("mode", "addresses") == "addresses" && rule.optString("text").isBlank() &&
                    !rule.has("nativeMatch") && !rule.optBoolean("invert") && PresetRules.ids(rule) == listOf(PresetRules.IP_CHECKERS)
            }
            val activeCheckers = checkerRows.filter { it.optBoolean("enabled", true) }
            val compoundCount = compoundCheckers.count { it.optBoolean("enabled", true) }
            val checkerTargets = activeCheckers.map { it.optString("target", "proxy") }.distinct()
            val checkerConflict = checkerTargets.size > 1

            val globalDns = state.optJSONObject("globalDns")
            val globalDnsValid = globalDns?.let { runCatching { DnsConfig.build(it, "guard-dns", "guard-bootstrap") }.isSuccess } == true
            val globalDnsDetail = when {
                globalDns == null -> "Параметры основного резолвера не найдены."
                !globalDnsValid -> "Сохранённые параметры основного резолвера не проходят локальную проверку."
                else -> {
                    val provider = when (globalDns.optString("provider")) {
                        "Системный" -> "Системный"
                        "Свой" -> "Свой резолвер"
                        else -> globalDns.optString("provider").take(24).ifBlank { "Провайдер не задан" }
                    }
                    val protocol = globalDns.optString("protocol").take(16).ifBlank { "протокол не задан" }
                    "$provider · $protocol"
                }
            }
            val advancedDns = state.optJSONObject("advancedDns")
            val advancedEnabled = advancedDns?.optBoolean("enabled", false) == true
            val advancedDnsValid = advancedDns?.let { runCatching { AdvancedDnsConfig.validate(it) }.isSuccess } ?: true
            val advancedFinal = when (advancedDns?.optString("final")) {
                "direct" -> "напрямую"
                "remote" -> "через выбранный выход"
                else -> "не задан"
            }
            val enabledDnsOverrides = rules?.let { values ->
                (0 until values.length()).count { i -> values.optJSONObject(i)?.let { it.optBoolean("enabled", true) && it.optJSONObject("dns") != null } == true }
            } ?: 0
            val invalidDnsOverrides = rules?.let { values ->
                (0 until values.length()).count { i ->
                    val node = values.optJSONObject(i)
                    val override = node?.optJSONObject("dns")
                    node?.optBoolean("enabled", true) == true && override != null &&
                        runCatching { DnsConfig.build(override, "guard-rule-dns", "guard-bootstrap") }.isFailure
                }
            } ?: 0

            Section("Маршрутизация", listOf(
                Row("Правила", enabledRules?.let { "$it включено из ${rules?.length() ?: 0}" } ?: "Список правил недоступен"),
                Row("Маршрут приложений", "$appMode · VPN: $vpnApps · исключения: $excluded"),
                countryDirectAssessment(state, core, xraySupportsPolicy),
                Row("RU-app", if (ruPackages.isEmpty()) "Нет выбранных приложений в управляемом прямом правиле."
                    else "Выбрано приложений: ${ruPackages.size} · возможных пересечений с другими правилами: ${if (overlaps < 0) "неизвестно" else overlaps}",
                    overlaps > 0),
                appTimeoutAssessment(state, core, vpn, dnsViaProxy),
                Row("Чекеры IP", (when {
                    activeCheckers.isEmpty() && checkerRows.isNotEmpty() -> "Пресет найден, но все его точные правила выключены."
                    activeCheckers.isEmpty() -> "Точное правило пресета не найдено."
                    checkerConflict -> "Одинаковый селектор включён с разными выходами (${
                        checkerTargets.joinToString { target -> when (target) { "direct" -> "напрямую"; "block" -> "блок"; else -> "через выбранный выход" } }
                    }). Срабатывает первое совпадение сверху."
                    else -> "Точных активных правил: ${activeCheckers.size} · выход: ${when (checkerTargets.singleOrNull()) { "direct" -> "напрямую"; "block" -> "блок"; "proxy" -> "через выбранный выход"; else -> "не определён" }}."
                }) + if (compoundCount > 0) " Включённых составных правил с пресетом: $compoundCount. Их приоритет требует проверки." else "",
                    activeCheckers.isEmpty() || checkerTargets.singleOrNull() !in setOf("direct","block") || checkerConflict || compoundCount > 0),
                Row("Выход по умолчанию", defaultExit),
                Row("DNS", listOf(globalDnsDetail,
                    when {
                        !advancedDnsValid -> "Расширенные настройки содержат ошибку."
                        advancedEnabled -> "Дополнительная политика: $advancedFinal."
                        else -> "Дополнительная политика выключена."
                    },
                    when {
                        invalidDnsOverrides > 0 -> "Ошибки DNS в правилах: $invalidDnsOverrides."
                        enabledDnsOverrides > 0 -> "Отдельный DNS задан в $enabledDnsOverrides правилах."
                        else -> "Правила используют общий DNS."
                    }).joinToString("\n"),
                    globalDns == null || !globalDnsValid || !advancedDnsValid || invalidDnsOverrides > 0),
            ) + listOfNotNull(
                xraySupportsPolicy?.let { xrayRoutingFinding(state, it) },
                if(state.has(RouteServerPlan.DEFAULT_EXIT)) separateExitFinding(state) else null,
            ))
        }.getOrElse {
            Section("Маршрутизация", listOf(Row("Настройки", "Не удалось разобрать сохранённый снимок маршрутов.", true)))
        }
    }

    private fun xrayRoutingFinding(state:JSONObject,supportsPolicy:Boolean):Row? {
        if(!supportsPolicy)
            return Row("Маршрутизация Xray",
                "Набор правил несовместим с Xray. Доступны поддерживаемые доменные правила, IP-подсети и совместимые пресеты; остальные правила нужно изменить.",true)
        val dns = AdvancedDnsConfig.value(state)
        val fakeIp = if (dns.optBoolean("enabled") && dns.optBoolean("fakeIp"))
            " С FakeIP домены могут идти напрямую, через прокси или блокироваться. IP-подсети сопоставляются с числовыми адресами назначения." else ""
        if(state.optString("appMode")=="include")
            return Row("Маршрутизация Xray","В VPN входят выбранные приложения. MCRF также подключается к этому VPN, чтобы проверить прохождение трафика.$fakeIp")
        return fakeIp.takeIf(String::isNotBlank)?.let { Row("Маршрутизация Xray", it.trim()) }
    }

    private fun separateExitFinding(state:JSONObject):Row =
        if(runCatching {RouteServerPlan.defaultExitId(state)}.getOrNull()!=null)
            Row("Отдельный сервер выхода","Выход сохранён. Совместимость входа и выхода проверяется при подключении.")
        else Row("Отдельный сервер выхода","Сохранённое значение или привязка маршрутов несовместимы. Проверьте выбор сервера выхода.",true)

    internal fun anubisLaunchAssessment(read: (AppLaunchGroupsUi.Mode) -> String): Row {
        val title = "Правила запуска"
        val groups = runCatching {
            AppLaunchGroupsUi.Mode.entries.associateWith { mode ->
                val values = org.json.JSONArray(read(mode))
                (0 until values.length()).map { index ->
                    (values.get(index) as? String)?.takeIf(String::isNotBlank)
                        ?: error("Invalid Anubis group entry")
                }.toSet()
            }
        }.getOrElse { return Row(title, "Не удалось прочитать сохранённые группы запуска.", true) }
        val withVpn = groups.getValue(AppLaunchGroupsUi.Mode.WITH_VPN)
        val withoutVpn = groups.getValue(AppLaunchGroupsUi.Mode.WITHOUT_VPN)
        val vpnOnly = groups.getValue(AppLaunchGroupsUi.Mode.ONLY_VPN)
        val overlaps = (withVpn intersect withoutVpn) + (withVpn intersect vpnOnly) + (withoutVpn intersect vpnOnly)
        val counts = "С VPN: ${withVpn.size} · без VPN: ${withoutVpn.size} · только с VPN: ${vpnOnly.size}"
        if (overlaps.isEmpty()) return Row(title, counts)
        return Row(title, "$counts. В нескольких группах одновременно: ${overlaps.size}. Проверьте группы запуска Anubis.", true)
    }
}

internal object GuardUi {
    private val main = Handler(Looper.getMainLooper())
    private val latestObservation = GuardTlsObservation.Latest()

    fun show(activity: MainActivity, openReachabilityCheck: () -> Unit) {
        val executor = Executors.newSingleThreadExecutor { task ->
            Thread(task, "mcrf-guard-snapshot").apply { isDaemon = true }
        }
        var snapshotTask: Future<*>? = null
        var lookupTask: Future<*>? = null
        var snapshotRevision = 0L
        var lookupRevision = 0L
        var busy = false
        var lastReport: GuardDiagnostics.Report? = null
        var banResult: GuardDiagnostics.Row? = null
        var resultIp: String? = null
        var resultPort: Int? = null
        var observationDetail: android.widget.TextView? = null
        var displayedObservation: GuardTlsObservation.Status? = null
        val expanded = linkedSetOf("Маршрутизация")
        lateinit var dialog: AlertDialog
        lateinit var refresh: () -> Unit
        lateinit var confirmBlocklist: (GuardDiagnostics.Report) -> Unit
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(18), activity.dp(8), activity.dp(18), activity.dp(12))
        }
        val scroll = object : ScrollView(activity) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val maximum = (resources.displayMetrics.heightPixels * .62f).toInt()
                val available = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) maximum
                    else minOf(maximum, MeasureSpec.getSize(heightMeasureSpec))
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(available, MeasureSpec.AT_MOST))
            }
        }.apply {
            isVerticalScrollBarEnabled = true
            addView(content)
        }
        fun line(parent: LinearLayout, row: GuardDiagnostics.Row) {
            val color = when {
                row.concern -> Loft.ERROR
                row.positive -> Loft.pingColor(0)
                else -> Loft.MUTED
            }
            parent.addView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(activity.text(row.title, 13, if (row.concern) Loft.ERROR else Loft.INK).apply {
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                })
                addView(activity.text(row.detail, 12, color), activity.space(3, 0))
            }, activity.space(0, 10))
        }
        fun updateMasking() {
            val view = observationDetail ?: return
            val status = latestObservation.status(observationScope(), SystemClock.elapsedRealtime())
            if (displayedObservation == status) return
            displayedObservation = status
            view.text = observationDescription(status)
            view.setTextColor(when ((status as? GuardTlsObservation.Status.Current)?.report?.finding) {
                GuardTlsObservation.Finding.INNER_VISIBLE -> Loft.ERROR
                GuardTlsObservation.Finding.OUTER_ONLY -> Loft.pingColor(0)
                else -> Loft.MUTED
            })
        }
        val maskingRefresh = object : Runnable {
            override fun run() {
                if (!dialog.isShowing || activity.isDestroyed) return
                updateMasking()
                main.postDelayed(this, 1_000L)
            }
        }
        fun render(report: GuardDiagnostics.Report) {
            val port = report.profileTcpPort ?: 443
            if (lastReport?.maskingVersion != report.maskingVersion || lastReport?.profileId != report.profileId || resultIp != report.selectedRdapIp || resultPort != port) {
                lookupRevision++
                lookupTask?.cancel(true)
                busy = false
                banResult = null
            }
            resultIp = report.selectedRdapIp
            resultPort = port
            lastReport = report
            val savedScroll = scroll.scrollY
            content.removeAllViews()
            observationDetail = null
            displayedObservation = null
            val reasons = when {
                report.profileId == null -> "Выберите сервер для проверки."
                report.serverHost.isNullOrBlank() -> "В профиле не найден адрес сервера."
                else -> "Проверка списков блокировки и доступности через два сервиса."
            }
            content.addView(activity.button(if (busy) "Проверяю…" else "Бан IP", true).apply {
                tag = "guard-blocklist-lookup"
                isEnabled = !busy
                setOnClickListener { confirmBlocklist(report) }
            }, activity.space(0, 8))
            line(content, banResult ?: GuardDiagnostics.Row("Бан IP", reasons))
            report.sections.sortedBy { it.title != "Маскировка" }.forEach { section ->
                val body = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    visibility = if (section.title in expanded) android.view.View.VISIBLE else android.view.View.GONE
                    setPadding(activity.dp(12), activity.dp(8), activity.dp(12), activity.dp(4))
                }
                section.rows.forEach { line(body, it) }
                if (section.title == "Маскировка") {
                    body.addView(activity.text("", 12, Loft.MUTED).apply {
                        tag = "guard-external-tls-status"
                        observationDetail = this
                    }, activity.space(0, 10))
                    body.addView(activity.button("Проверка TLS", false).apply {
                        tag = "guard-external-tls-observation"
                        setOnClickListener { showObservation(activity, ::updateMasking) }
                    }, activity.space(0, 8))
                }
                val heading = activity.button(section.title, false).apply {
                    tag = "guard-section-${section.title}"
                    isAccessibilityHeading = true
                    contentDescription = "${section.title}. ${if (section.title in expanded) "Свернуть" else "Развернуть"}"
                    setOnClickListener {
                        val opened = body.visibility != android.view.View.VISIBLE
                        body.visibility = if (opened) android.view.View.VISIBLE else android.view.View.GONE
                        if (opened) expanded += section.title else expanded -= section.title
                        contentDescription = "${section.title}. ${if (opened) "Свернуть" else "Развернуть"}"
                        if (android.os.Build.VERSION.SDK_INT >= 30) stateDescription = if (opened) "Развёрнуто" else "Свёрнуто"
                    }
                }
                content.addView(LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    background = Loft.glass(activity)
                    addView(heading)
                    addView(body)
                }, activity.space(0, 12))
            }
            updateMasking()
            scroll.post { scroll.scrollTo(0, savedScroll) }
        }
        fun checkBlocklist(report: GuardDiagnostics.Report) {
            val host = report.serverHost?.takeIf(String::isNotBlank) ?: return
            val port = report.profileTcpPort ?: 443
            if (busy || report.profileId != lastReport?.profileId) return
            busy = true
            val stamp = ++lookupRevision
            banResult = GuardDiagnostics.Row("Бан IP", "Проверяю списки и доступность…")
            render(report)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = false
            lookupTask = executor.submit {
                val result = runCatching {
                    val literal = RouteRules.literal(host)
                    // Android chooses the resolver and current network. Do not bind a physical
                    // interface or replace the user's active VPN DNS policy for this lookup.
                    val addresses = (literal?.let { listOf(it) } ?: InetAddress.getAllByName(host).toList())
                        .distinctBy { it.hostAddress }.filter(RdapRegistryLookup::isCandidate)
                    require(addresses.isNotEmpty()) { "DNS не вернул публичный IP для проверки." }
                    val checked = addresses.take(8).map { address ->
                        if (Thread.currentThread().isInterrupted) throw InterruptedException()
                        val ip = requireNotNull(address.hostAddress).substringBefore('%')
                        val lists = runCatching { GuardBlocklistLookup.lookup(ip, ip) }
                        if (Thread.currentThread().isInterrupted) throw InterruptedException()
                        val points = runCatching { GuardBlocklistLookup.probe(ip, port) }
                        GuardBlocklistLookup.assessment(lists, points)
                    }
                    val concern = checked.any { it.concern } || addresses.size > checked.size
                    GuardDiagnostics.Row("Бан IP", checked.mapIndexed { index, row ->
                        "IP ${index + 1}\n${row.detail}"
                    }.joinToString("\n\n") + if (addresses.size > checked.size)
                        "\nПроверено ${checked.size} из ${addresses.size} адресов. Остальные не проверены." else "",
                        concern, !concern)
                }.getOrElse { failure ->
                    GuardDiagnostics.Row("Бан IP", if (failure is java.net.UnknownHostException)
                        "Android не смог получить IP сервера. Проверьте DNS и повторите."
                    else if (failure is IllegalArgumentException) failure.message ?: "Адрес сервера не подходит для проверки."
                    else "Проверка не завершена. Повторите позже.", true)
                }
                if (Thread.currentThread().isInterrupted) return@submit
                val unchanged = runCatching {
                    val selected = Connections(activity.applicationContext).apply { load() }.entries()
                        .firstOrNull { it.id == report.profileId }
                    selected != null && GuardDiagnostics.selectedProfileId(activity) == report.profileId &&
                        GuardDiagnostics.MaskingVersion.of(activity, selected) == report.maskingVersion
                }.getOrDefault(false)
                main.post {
                    if (stamp == lookupRevision && dialog.isShowing && !activity.isDestroyed) {
                        busy = false
                        banResult = if (unchanged) result else GuardDiagnostics.Row("Бан IP", "Сервер или движок изменился. Обновите Guard и повторите.", true)
                        render(report)
                        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = true
                    }
                }
            }
        }
        confirmBlocklist = { report ->
            if (report.serverHost.isNullOrBlank()) {
                ThemedDialogBuilder(activity).setTitle("Бан IP")
                    .setMessage(if (report.profileId == null) "Сначала выберите сервер." else
                        "В профиле не найден адрес сервера.")
                    .setPositiveButton("Понятно", null).show()
            } else {
                ThemedDialogBuilder(activity).setTitle("Проверить бан IP?")
                    .setMessage("Guard получит IP сервера через DNS Android и передаст только IP в Cheburcheck и побрили.рф. Будут проверены списки блокировки и доступность TCP ${report.profileTcpPort ?: 443} с внешних точек.")
                    .setNegativeButton("Отмена", null)
                    .setPositiveButton("Проверить") { _, _ -> checkBlocklist(report) }.show()
            }
        }
        refresh = {
            if (!busy) {
                snapshotTask?.cancel(true)
                val stamp = ++snapshotRevision
                dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = false
                snapshotTask = executor.submit {
                    val report = runCatching { GuardDiagnostics.collect(activity.applicationContext) }.getOrElse {
                        GuardDiagnostics.Report(listOf(GuardDiagnostics.Section("Маршрутизация", listOf(
                            GuardDiagnostics.Row("Настройки", "Не удалось прочитать настройки. Повторите обновление.", true)))))
                    }
                    main.post {
                        if (stamp == snapshotRevision && dialog.isShowing && !activity.isDestroyed) {
                            render(report)
                            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = true
                        }
                    }
                }
            }
        }
        dialog = ThemedDialogBuilder(activity).setTitle("Guard").setView(scroll)
            .setNegativeButton("Закрыть", null).setPositiveButton("Обновить", null).create()
        dialog.setOnDismissListener {
            main.removeCallbacks(maskingRefresh)
            observationDetail = null
            snapshotRevision++
            lookupRevision++
            snapshotTask?.cancel(true)
            lookupTask?.cancel(true)
            executor.shutdownNow()
        }
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener { refresh() }
        dialog.window?.setLayout(minOf(activity.dp(520), activity.resources.displayMetrics.widthPixels - activity.dp(32)),
            WindowManager.LayoutParams.WRAP_CONTENT)
        line(content, GuardDiagnostics.Row("Guard", "Читаю настройки…"))
        refresh()
        main.post(maskingRefresh)
    }

    private fun observationScope(): GuardTlsObservation.Scope? {
        val session = McrfVpnService.liveConnectionSession() ?: return null
        val route = McrfVpnService.guardRouteContext()?.takeIf { it.vpn && it.serverId.isNotBlank() } ?: return null
        return GuardTlsObservation.Scope(route.serverId, session)
            .takeIf { McrfVpnService.liveConnectionSession() == session }
    }

    private fun observationDescription(status: GuardTlsObservation.Status): String = when (status) {
        GuardTlsObservation.Status.Missing ->
            "TLS ещё не проверен. Для результата нужна сводка с вашего сервера и шлюза."
        GuardTlsObservation.Status.Stale ->
            "Сводка устарела. Для текущего подключения нужен новый замер снаружи VPN."
        is GuardTlsObservation.Status.Current -> {
            val report = status.report
            val finding = when (report.finding) {
                GuardTlsObservation.Finding.OUTER_ONLY ->
                    "Контрольный HTTPS-запрос прошёл. В точке наблюдения был виден только TLS туннеля."
                GuardTlsObservation.Finding.INNER_VISIBLE ->
                    "В точке наблюдения был виден открытый начальный запрос HTTPS (ClientHello) внутри туннеля."
                GuardTlsObservation.Finding.INCONCLUSIVE ->
                    "По этому замеру нельзя определить, был ли виден начальный запрос HTTPS."
            }
            "$finding Сводка внешнего наблюдения. Проверено потоков — ${report.samples}."
        }
    }

    private fun showObservation(activity: MainActivity, onAccepted: () -> Unit) {
        val scope = observationScope()
        if (scope == null) {
            ThemedDialogBuilder(activity)
                .setTitle("Маскировка TLS")
                .setMessage("Подключите VPN, затем повторите проверку маскировки TLS.")
                .setPositiveButton("Закрыть", null)
                .show()
            return
        }
        val request = GuardTlsObservation.Request(UUID.randomUUID(), scope, SystemClock.elapsedRealtime())
        val input = activity.editor("Сводка наблюдения").apply {
            setSingleLine()
            filters = arrayOf(InputFilter.LengthFilter(GuardTlsObservation.maxInputLength + 1))
            importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO
        }
        val result = activity.text("", 14, Loft.INK)
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(18), 0, activity.dp(18), activity.dp(12))
            addView(activity.text(
                "Откройте через активный VPN контрольный HTTPS-адрес на своём сервере, добавив код в путь. Сопоставьте запрос на сервере с потоком на своём шлюзе. Введите сводку без адресов и пакетов. Код действует 15 минут в этой VPN-сессии.",
                14, Loft.INK
            ), activity.space(0, 8))
            addView(activity.button("Скопировать код", false).apply {
                setOnClickListener {
                    activity.getSystemService(android.content.ClipboardManager::class.java)?.setPrimaryClip(
                        android.content.ClipData.newPlainText("Код наблюдения Guard", request.id.toString())
                    )
                }
            }, activity.space(0, 8))
            addView(activity.text(
                "MCRF-TLS1 <код> <итог> <число потоков>\nOUTER_ONLY — внутренний HTTPS подтверждён на цели, на шлюзе виден только внешний TLS. INNER_VISIBLE — на шлюзе виден ClientHello внутреннего TLS. INCONCLUSIVE — данных недостаточно.",
                13, Loft.INK
            ), activity.space(0, 8))
            addView(input, activity.space(0, 8))
            addView(result)
        }
        val dialog = ThemedDialogBuilder(activity)
            .setTitle("Маскировка TLS")
            .setView(ScrollView(activity).apply { addView(body) })
            .setNegativeButton("Закрыть", null)
            .setPositiveButton("Принять сводку", null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val current = observationScope()
            val now = SystemClock.elapsedRealtime()
            when {
                !request.accepts(current, now) ->
                    result.text = "VPN-сессия изменилась или код истёк. Откройте наблюдение снова."
                !latestObservation.accept(input.text.toString(), request, current, now) ->
                    input.error = "Проверьте код, формат итога и число потоков от 1 до 999."
                else -> {
                    onAccepted()
                    dialog.dismiss()
                }
            }
        }
    }
}
