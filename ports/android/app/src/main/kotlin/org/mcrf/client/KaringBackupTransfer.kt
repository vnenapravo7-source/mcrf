package org.mcrf.client

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

/** Converts the documented Karing backup sections into a detached MCRF generation. */
internal object KaringBackupTransfer {
    private const val CONNECTIONS = "connections.enc"
    private const val PREFERENCES = "preferences.enc"
    private const val ROUTING = "routing.enc"

    internal class Draft(val stores: Map<String, String>, val details: TransferNotes, val imported: Int) {
        val notes get() = details.lines
    }
    internal class Prepared(val change: ChangePreview, val summary: String, val imported: Int)

    internal class TransferNotes {
        val lines = mutableListOf<String>()
        var apps: Int? = null
        var skippedApps = 0
        var keepApps = false
        var rules: Int? = null
        var activateRoutes = false
        var disabledRoutes = false
        var ruleSets = 0
        val settings = linkedSetOf<String>()
        var skippedSettings = false

        operator fun plusAssign(line: String) { lines += line }
        fun skip(line: String) {
            lines += line
            skippedSettings = true
        }

        fun summary(source: KaringBackupLink.Preview, hasChanges: Boolean): String {
            val added = buildList {
                if (source.entries.isNotEmpty()) add("Серверы: ${source.entries.size}")
                if (source.subscriptions.isNotEmpty()) add("Подписки: ${source.subscriptions.size}")
                rules?.let { count ->
                    val status = when {
                        disabledRoutes -> " Правила выключены, как в копии."
                        activateRoutes -> " Группа «Karing» станет активной."
                        else -> ""
                    }
                    add("Маршруты: ${count}.$status")
                }
                apps?.let { add("Приложения Android: $it") }
                if (settings.isNotEmpty()) add("Настройки: ${settings.joinToString(", ")}")
            }
            val omitted = buildList {
                if (skippedApps > 0) add("Пропущено строк списка приложений: $skippedApps")
                if (keepApps) add("Останется текущий список приложений MCRF")
                val nodes = source.skippedNodes + source.disabledNodes
                if (nodes > 0) add("Серверы: $nodes")
                if (source.disabledGroups.isNotEmpty()) add("Отключённые группы: ${source.disabledGroups.size}")
                val subscriptions = source.skippedSubscriptions + source.existingSubscriptions
                if (subscriptions > 0) add("Неподдерживаемые или уже добавленные подписки: $subscriptions")
                if (skippedSettings || source.sections.hasProviderPanel || source.sections.unsupportedFiles > 0) {
                    add("Данные и параметры без аналога в MCRF")
                }
            }
            return buildList {
                if (!hasChanges) add("Совместимых изменений для добавления нет.")
                else if (added.isNotEmpty()) add(bullets("Будет добавлено", added))
                if (omitted.isNotEmpty()) add(bullets("Пропущено", omitted))
                val uncached = source.subscriptions.values.count { it.servers.isEmpty() }
                if (uncached > 0) add("Подписок без серверов: $uncached. Обновите их после импорта.")
                if (ruleSets > 0) add("Наборов правил к загрузке: $ruleSets. sing-box предложит загрузить их при подключении.")
            }.joinToString("\n\n")
        }

        private fun bullets(title: String, lines: List<String>) =
            lines.joinToString("\n", prefix = "$title\n") { "• $it" }
    }

    fun prepare(context: Context, source: KaringBackupLink.Preview): Prepared {
        val before = synchronized(ProfileStore.storageLock) { ProfileStore.historySnapshot(context) }
        val catalogue = if (source.sections.routing != null) KaringRuleSets.catalogue(context).keys else emptySet()
        val draft = try { merge(before, source, context.packageName, catalogue) } catch (_: org.json.JSONException) {
            throw IllegalArgumentException("Повреждены настройки или правила в архиве Karing.")
        }
        ConfigShare.validateStores(draft.stores)
        if (draft.stores.getValue(ROUTING) != before.getValue(ROUTING)) {
            PresetAssets.validate(context, JSONObject(draft.stores.getValue(ROUTING)))
        }
        val change = ChangePreview.preparePolicy(before, draft.stores, emptyList(), draft.notes)
        return Prepared(change, draft.details.summary(source, change.hasChanges), draft.imported)
    }

    internal fun merge(before: Map<String, String>, source: KaringBackupLink.Preview, packageName: String,
                       builtinSets: Set<String> = emptySet()): Draft {
        val catalogue = ConnectionCatalogue(before.getValue(CONNECTIONS))
        val previous = catalogue.entries().mapTo(hashSetOf()) { it.id }
        val existingUrls = catalogue.subscriptions().mapTo(hashSetOf()) { it.getString("url") }
        var imported = if (source.manual.isEmpty()) 0 else catalogue.add(JSONArray(source.manual.map { it.original }).toString())
        source.subscriptions.forEach { (url, snapshot) ->
            if (url !in existingUrls) {
                if (snapshot.servers.isEmpty()) catalogue.addSubscriptionAddress(url, snapshot.metadata)
                else catalogue.replaceSubscription(url, snapshot.servers, snapshot.metadata)
                imported += snapshot.servers.size
            }
        }
        val entries = catalogue.entries().associateBy { it.id }
        entries.keys.filterNot(previous::contains).forEach { id ->
            catalogue.edit(id, JSONObject().put(ServerRoutingMode.KEY, "mcrf"))
        }
        val prefs = JSONObject(before.getValue(PREFERENCES).ifBlank { "{}" })
        val route = JSONObject(before.getValue(ROUTING))
        val notes = TransferNotes()
        source.sections.settings?.let { applyPreferences(it, prefs, route, packageName, notes) }
        val use = source.sections.use
        val selected = use?.optNonBlank("select_default")
        selected?.let { tag ->
            val ids = source.serverRefs.filterKeys { it.name == tag }.values.distinct().filter(entries::containsKey)
            if (ids.size == 1) {
                prefs.put("selected", ids.single())
                notes += "Выбранное подключение Karing найдено в каталоге."
            } else notes.skip("Выбранное подключение Karing требует повторного выбора в MCRF.")
        }
        if (use?.let { usage -> usage.keys().asSequence().any {
            it !in setOf("select_default", "diversion_group", "routing_group") && meaningful(usage.opt(it))
        } } == true) {
            notes.skip("История, избранное, отключения отдельных серверов и списки интерфейса Karing не имеют полного соответствия в MCRF.")
        }
        val policy = routingPolicy(source, entries, prefs, route, notes, builtinSets)
        if (policy != null) {
            if (policy.has("rules")) {
                val groupName = "Karing"
                val id = RoutingGroups.findMatchingImport(route, groupName, policy)
                    ?: RoutingGroups.add(route, groupName, policy, origin = "karing")
                val switched = RoutingGroups.select(route, id)
                notes.rules = policy.getJSONArray("rules").length()
                notes.activateRoutes = switched
                prefs.put("applyRoutes", true)
                notes += if (switched) "Группа маршрутов Karing будет активирована. Прежние группы останутся доступны."
                    else "Такая группа маршрутов Karing уже активна."
                if (RoutingConnectionBinding.enabled(route)) notes.skip("Активная привязка VPN/БС MCRF имеет приоритет над назначениями отдельных серверов.")
            } else {
                route.put("globalDns", policy.getJSONObject("globalDns"))
                route.put("advancedDns", policy.getJSONObject("advancedDns"))
            }
        }
        RoutingStore.validate(route)
        return Draft(before + mapOf(CONNECTIONS to catalogue.serialize(), PREFERENCES to prefs.toString(), ROUTING to route.toString()), notes, imported)
    }

    private fun applyPreferences(source: JSONObject, prefs: JSONObject, route: JSONObject, app: String, notes: TransferNotes) {
        val accounted = mutableSetOf<String>()
        var appearance = false
        var network = false
        fun <T> copy(section: JSONObject, key: String, prefix: String, type: Class<T>, transform: (T) -> Boolean) {
            if (!section.has(key) || section.isNull(key)) return
            val field = section.get(key)
            if (type.isInstance(field) && transform(type.cast(field)!!)) accounted += "$prefix$key"
        }
        source.optJSONObject("ui")?.let { ui ->
            copy(ui, "theme", "ui.", String::class.java) { raw ->
                val light = when (raw) { "white", "light" -> true; "black", "dark" -> false; else -> return@copy false }
                val previous = prefs.optString(HomeUiTheme.MODE_KEY)
                val mode = if (previous.startsWith("expressive-")) {
                    if (light) HomeUiTheme.Mode.EXPRESSIVE_LIGHT else HomeUiTheme.Mode.EXPRESSIVE_DARK
                } else if (light) HomeUiTheme.Mode.LIGHT else HomeUiTheme.Mode.DARK
                prefs.put(HomeUiTheme.MODE_KEY, mode.key).put("theme", if (light) "light" else "dark")
                appearance = true
                true
            }
            copy(ui, "exclude_from_recent", "ui.", Boolean::class.javaObjectType) { hide ->
                val current = prefs.optJSONObject(ClientBehaviorSettings.KEY)?.let(ClientBehaviorSettings::fromJson) ?: ClientBehaviorSettings()
                prefs.put(ClientBehaviorSettings.KEY, current.copy(hideRecents = hide).json())
                appearance = true
                true
            }
        }
        val auth = prefs.optJSONObject("localProxy")
        var tun = prefs.optJSONObject(ClientTunSettings.KEY)?.let(ClientTunSettings::fromJson) ?: ClientTunSettings()
        fun validTun(next: ClientTunSettings): Boolean {
            return try { next.validate(auth); tun = next; network = true; true }
                catch (_: IllegalArgumentException) { false }
        }
        source.optJSONObject("tun")?.let { data ->
            copy(data, "enable", "tun.", Boolean::class.javaObjectType) { prefs.put("tun", it); network = true; true }
            copy(data, "mtu", "tun.", Int::class.javaObjectType) { validTun(tun.copy(mtu = it)) }
            copy(data, "ipv4_address", "tun.", String::class.java) { validTun(tun.copy(address4 = it)) }
            copy(data, "ipv6_address", "tun.", String::class.java) { validTun(tun.copy(address6 = it)) }
            copy(data, "append_http_proxy", "tun.", Boolean::class.javaObjectType) { enabled ->
                // Android handoff cannot use proxy authentication; preserve the destination's credentials.
                if (enabled && auth?.optBoolean("enabled", true) != false) false else validTun(tun.copy(httpProxy = enabled))
            }
        }
        source.optJSONObject("proxy")?.let { proxy ->
            copy(proxy, "mixed_port", "proxy.", Int::class.javaObjectType) { port ->
                if (proxy.optString("host", "127.0.0.1") !in setOf("127.0.0.1", "::1")) false
                else if (validTun(tun.copy(mixedPort = port, randomPort = false))) {
                    prefs.put("port", port); true
                } else false
            }
        }
        if (network) prefs.put(ClientTunSettings.KEY, tun.json())
        source.optJSONObject("auto_select")?.let { auto ->
            copy(auto, "interval", "auto_select.", Int::class.javaObjectType) { value ->
                if (value !in 5..86400) false else { prefs.put("interval", value); network = true; true }
            }
            copy(auto, "tolerance", "auto_select.", Int::class.javaObjectType) { value ->
                if (value !in 0..10000) false else { prefs.put("tolerance", value); network = true; true }
            }
        }
        source.optJSONObject("ntp")?.let { ntp ->
            val enable = ntp.opt("enable") as? Boolean
            val server = ntp.optNonBlank("server")
            if (enable != null || server != null) {
                val old = prefs.optJSONObject(CoreTuningSettings.KEY)?.let(CoreTuningSettings::fromJson) ?: CoreTuningSettings()
                val next = old.copy(ntpEnabled = enable ?: old.ntpEnabled, ntpServer = server ?: old.ntpServer)
                try {
                    prefs.put(CoreTuningSettings.KEY, next.validate().json())
                    if (enable != null) accounted += "ntp.enable"
                    if (server != null) accounted += "ntp.server"
                    network = true
                } catch (_: IllegalArgumentException) { /* outside the local setting's range */ }
            }
        }
        val perapp = source.optJSONObject("perapp")
        if (perapp != null && prefs.optBoolean("tun", true)) {
            val enable = perapp.opt("enable") as? Boolean
            val include = perapp.opt("is_include") as? Boolean
            val listKey = if (perapp.optJSONArray("list_android") != null) "list_android" else "list"
            val list = perapp.optJSONArray(listKey)
            val packages = linkedSetOf<String>()
            var skipped = 0
            if (enable == true && list != null && include != null) {
                for (index in 0 until list.length()) {
                    val name = list.opt(index) as? String
                    if (name == null || name.length !in 1..8192 || name == app || name == "com.nebula.karing" ||
                        runCatching { RouteRules.validatePackage(name) }.isFailure) {
                        skipped++
                    } else {
                        packages += name
                        if (packages.size > 256) break
                    }
                }
            }
            val usable = enable == true && include != null && list != null && packages.size <= 256 &&
                (packages.isNotEmpty() || include == false && list.length() == 0)
            if (enable == false || usable) {
                route.put("appMode", if (usable && include == true) "include" else "all")
                route.put("vpnApps", JSONArray(if (usable && include == true) packages.toList() else emptyList<String>()))
                route.put("excludedApps", JSONArray(if (usable && include == false) packages.toList() else emptyList<String>()))
                accounted += "perapp.enable"
                if (usable) {
                    accounted += "perapp.is_include"
                    accounted += "perapp.$listKey"
                    notes.apps = packages.size
                    notes += "Будет восстановлен список приложений Android: ${packages.size}."
                }
            } else if (enable == true && list != null && include != null) {
                notes.keepApps = true
                notes += if (packages.size > 256) "В списке приложений Karing больше 256 пакетов. Используем текущий список MCRF."
                    else "В списке Karing нет подходящих приложений. Используем текущий список MCRF."
            }
            if (skipped > 0 && packages.size <= 256) {
                notes.skippedApps = skipped
                notes += "Пропущено строк списка приложений Karing: $skipped."
            }
        }
        if (appearance) notes.settings += "оформление"
        if (appearance) notes += "К переносу готовы настройки оформления и экрана недавних приложений."
        if (network) notes.settings += "сеть"
        if (network) notes += "К переносу готовы совместимые параметры VPN, прокси и сети."
        val handledObjects = setOf("ui", "proxy", "tun", "perapp", "auto_select", "ntp")
        val missed = source.keys().asSequence().sumOf { key ->
            if (key == "dns" || key == "ip_strategy") 0
            else if (key in handledObjects) source.optJSONObject(key)?.let { section ->
                section.keys().asSequence().count { "$key.$it" !in accounted && meaningful(section.opt(it)) }
            } ?: 1 else if (meaningful(source.opt(key))) 1 else 0
        }
        if (missed > 0) notes.skip("Параметры Karing без совместимого применения: $missed. Сюда могут входить фон, учётные записи, автозапуск и параметры удалённого доступа.")
    }

    private class Target(val mode: String, val server: String? = null)

    private fun routingPolicy(source: KaringBackupLink.Preview, entries: Map<String, ServerImport.Server>, prefs: JSONObject,
                              current: JSONObject, notes: TransferNotes, builtinSets: Set<String>): JSONObject? {
        val config = source.sections.routing
        val use = source.sections.use
        val groups = config?.optJSONArray("items") ?: JSONArray()
        val links = use?.optJSONArray("diversion_group") ?: use?.optJSONArray("routing_group") ?: JSONArray()
        require(groups.length() <= 1024 && links.length() <= 1024) { "В ZIP-архиве Karing слишком много правил маршрутизации." }
        val mappings = (0 until links.length()).map(links::getJSONObject).groupBy { row ->
            (row.optNonBlank("diversion_groupid") ?: row.optString("routing_groupid")) to
                (row.optNonBlank("diversion_name") ?: row.optString("routing_name"))
        }
        val handled = mutableSetOf<Pair<String, String>>()
        fun target(row: JSONObject): Target? {
            val group = row.optString("server_groupid")
            val tag = row.optString("server_name")
            return when (group) {
                "direct" -> Target("direct")
                "block" -> Target("block")
                "currentSelected" -> Target("proxy")
                else -> source.serverRefs[KaringBackupLink.ServerRef(group, tag)]?.let(entries::get)
                    ?.takeIf { RouteServerPlan.selectable(it) }?.let { Target("proxy", it.id) }
            }
        }
        val rows = JSONArray()
        var skipped = 0
        var skippedDns = 0
        var windowsRows = 0
        val ordered = (0 until groups.length()).map(groups::getJSONObject).sortedBy { if (it.optString("groupid") == "custom") 0 else 1 }
        val boundServers = hashSetOf<String>()
        for (group in ordered) {
            val groupId = group.optString("groupid")
            val items = group.getJSONArray("groups")
            require(items.length() <= 1024 && rows.length() + skipped + items.length() <= 1024) {
                "В ZIP-архиве Karing слишком много правил маршрутизации."
            }
            for (index in 0 until items.length()) {
                val rule = items.getJSONObject(index)
                val name = rule.optNonBlank("name")?.takeIf { it.length <= 256 && it.none(Char::isISOControl) }
                val binding = mappings[groupId to name.orEmpty()]?.singleOrNull()
                if (binding != null) handled += groupId to name.orEmpty()
                val out = binding?.let(::target)
                if (windowsConditions.any { meaningful(rule.opt(it)) }) windowsRows++
                val match = match(rule, builtinSets, source.sections.settings?.optJSONObject("rule_sets"))
                val enabled = binding != null && rule.opt("switch") != false && groupId !in source.disabledGroups
                if (name == null || match == null || enabled && out == null ||
                    !prefs.optBoolean("tun", true) && RemoteRoutingImports.hasAppConditions(match) ||
                    (out?.server?.let { it !in boundServers && boundServers.size >= 32 } == true && enabled)) {
                    skipped++
                    continue
                }
                out?.server?.let(boundServers::add)
                val converted = JSONObject().put("id", "karing-${rows.length()}").put("name", name)
                    .put("nativeMatch", match).put("text", "").put("mode", "addresses").put("target", out?.mode ?: "proxy")
                    .put("enabled", enabled)
                out?.server?.let { converted.put(RouteServerPlan.KEY, it) }
                val dns = binding?.optJSONArray("dns_servers")
                if (dns != null && dns.length() > 0) {
                    val server = singleDns(dns)
                    if (out?.mode == "direct" && server != null && RemoteRoutingImports.dnsSafe(match) && !matchHasRuleSets(match)) converted.put("dns", server)
                    else skippedDns++
                }
                rows.put(converted)
            }
        }
        val finalBindings = mappings.filterKeys { it.first == "final" }.values.flatten()
        val final = finalBindings.singleOrNull()?.let(::target)
        if (finalBindings.isNotEmpty() && (final == null || final.server != null)) {
            notes.skip("Финальный выход Karing требует отдельного выбора в MCRF.")
        }
        val unmapped = mappings.keys.count { it.first != "final" && it !in handled }
        if (skipped > 0 || unmapped > 0) notes.skip("Правила или привязки без точного соответствия: ${skipped + unmapped}.")
        val sets = config?.optJSONArray("rule_set_items")?.length() ?: 0
        if (sets > 0) notes.skip("Внешние наборы правил Karing: $sets. Их адреса не запрашиваются и не переносятся.")
        if (windowsRows > 0) notes.skip("Условия только для Windows пропущены в $windowsRows правилах. Пакеты Android и остальные применимые условия сохранены.")
        val referenced = KaringRuleSets.needed(JSONObject().put("rules", rows), activeOnly = false)
        notes.ruleSets = referenced.size
        if (referenced.isNotEmpty()) notes += "Встроенные наборы Karing: ${referenced.size}. При первом подключении sing-box предложит загрузить проверенные данные Karing."
        if (skippedDns > 0) notes.skip("DNS отдельных правил без точного соответствия: $skippedDns.")
        val default = if (source.sections.settings?.optBoolean("proxy_all") == true) "proxy" else final?.mode ?: "proxy"
        if (final?.server != null && final.server in entries) prefs.put("selected", final.server)
        val changedRules = rows.length() > 0 || final?.mode in setOf("direct", "block")
        val fallback = current.getJSONObject("globalDns")
        val dns = dnsPolicy(source.sections.settings, fallback, AdvancedDnsConfig.value(current), prefs.optBoolean("tun", true), notes)
        if (!changedRules && dns == null) return null
        val useRows = source.sections.settings?.optBoolean("proxy_all") != true
        notes.disabledRoutes = !useRows && rows.length() > 0
        if (notes.disabledRoutes) notes += "Режим Karing «всё через прокси» будет восстановлен. Списки будут добавлены выключенными."
        if (!useRows) repeat(rows.length()) { rows.getJSONObject(it).put("enabled", false) }
        val result = JSONObject().put("globalDns", dns?.first ?: fallback)
            .put("advancedDns", dns?.second ?: current.optJSONObject("advancedDns") ?: AdvancedDnsConfig.defaults())
        if (changedRules) result.put("rules", rows).put("defaultTarget", default)
        return result
    }

    private val conditions = setOf("domain", "domain_suffix", "domain_keyword", "domain_regex", "ip_cidr", "source_ip_cidr",
        "package_name", "network", "network_type", "wifi_ssid", "wifi_bssid", "port", "port_range", "protocol")
    private val windowsConditions = setOf("process_name_windows", "process_path_windows", "process_dir_windows")
    private val builtinCondition = "rule_set_build_in"
    private val ruleMetadata = setOf("groupid", "name", "type", "or", "switch", "index", "remark")

    private fun matchHasRuleSets(rule: JSONObject): Boolean = rule.has("rule_set") ||
        rule.optJSONArray("rules")?.let { nested -> (0 until nested.length()).any { matchHasRuleSets(nested.getJSONObject(it)) } } == true

    private fun match(rule: JSONObject, available: Set<String>, choices: JSONObject?): JSONObject? {
        if (rule.keys().asSequence().any { it !in conditions && it !in ruleMetadata && it !in windowsConditions &&
                it != "package" && it != builtinCondition && meaningful(rule.opt(it)) }) return null
        if (rule.optString("type") !in setOf("", "custom")) return null
        val parts = JSONArray()
        for (key in conditions) {
            val value = if (key == "package_name" && !meaningful(rule.opt(key))) rule.opt("package") else rule.opt(key)
            if (key == "package_name" && meaningful(rule.opt(key)) && meaningful(rule.opt("package")) &&
                rule.opt(key).toString() != rule.opt("package").toString()) return null
            if (!meaningful(value)) continue
            val list = if (value is JSONArray) value else JSONArray().put(value)
            if (list.length() > 2048 || rule.has("or") && rule.opt("or") !is Boolean) return null
            if ((0 until list.length()).any { index ->
                val item = list.opt(index)
                if (key == "port") item !is Int && (item as? String)?.toIntOrNull() == null
                else item !is String || item.length !in 1..2048 || item.any(Char::isISOControl) ||
                    key == "domain_regex" && runCatching { java.util.regex.Pattern.compile(item) }.isFailure
            }) return null
            parts.put(JSONObject().put(key, list))
        }
        val builtin = rule.opt(builtinCondition)
        if (meaningful(builtin)) {
            val selectors = strings(builtin as? JSONArray ?: return null, 512) ?: return null
            val tags = selectors.map { selector ->
                val kind = selector.substringBefore(':')
                if (choices?.optBoolean("use_remote_$kind") == true) return null
                KaringRuleSets.tag(selector)?.takeIf(available::contains) ?: return null
            }.distinct()
            if (tags.isNotEmpty()) parts.put(JSONObject().put("rule_set", JSONArray(tags)))
        }
        val converted = when (parts.length()) {
            0 -> return null
            1 -> parts.getJSONObject(0)
            else -> {
                val or = rule.opt("or") as? Boolean ?: return null
                JSONObject().put("type", "logical").put("mode", if (or) "or" else "and").put("rules", parts)
            }
        }
        return try { RemoteRoutingImports.validateMatch(converted); converted } catch (_: IllegalArgumentException) { null }
    }

    private fun dnsPolicy(source: JSONObject?, fallback: JSONObject, fallbackAdvanced: JSONObject, tun: Boolean,
                          notes: TransferNotes): Pair<JSONObject, JSONObject>? {
        if (source == null) return null
        val dns = source.optJSONObject("dns") ?: JSONObject()
        val advanced = JSONObject(fallbackAdvanced.toString()).put("enabled", true)
        var global = fallback
        var count = 0
        var skipped = 0
        fun addresses(primary: String, aliases: List<String>, alternative: String? = null): JSONArray? {
            val current = if (!dns.isNull(primary)) dns.optJSONArray(primary) else alternative?.let(dns::optJSONArray)
            if (current != null && current.length() > 0) return current
            return aliases.firstNotNullOfOrNull { dns.optNonBlank(it) }?.let { JSONArray().put(it) }
        }
        val proxy = addresses("final_addresses", listOf("dns_proxy", "proxy", "dns_remote"), "proxy_addresses")
        val direct = addresses("direct_addresses", listOf("direct"))
        val resolver = addresses("resolver_addresses", listOf("resolver"))
        val outbound = addresses("outbound_addresses", listOf("outbound"))
        if (listOfNotNull(proxy, direct, resolver, outbound).any { strings(it, 10)?.distinct()?.size?.let { size -> size > 1 } == true }) {
            notes.skip("Параллельные группы DNS Karing требуют его движка. Для этих групп останутся текущие DNS MCRF.")
        }
        fun set(values: JSONArray?, bootstrap: Boolean = false, apply: (JSONObject) -> Unit) {
            if (values == null || values.length() == 0) return
            val value = singleDns(values)
            if (value == null || bootstrap && DnsConfig.build(value, "test", "local").has("domain_resolver")) skipped++
            else { apply(value); count++ }
        }
        set(proxy) { global = it }
        set(direct) { advanced.put("direct", it) }
        val bootstrap = if (outbound == null || outbound.length() == 0 || resolver == null || resolver.length() == 0 ||
            strings(resolver, 10) == strings(outbound, 10)) resolver?.takeIf { it.length() > 0 } ?: outbound else { skipped++; null }
        set(bootstrap, bootstrap = true) { advanced.put("local", it) }
        val mode = dns.optNonBlank("proxy_resolve_mode") ?: when {
            dns.opt("enable_fake_ip") == true -> "fakeip"
            (dns.opt("enable_final_resolve_by_proxy") ?: dns.opt("enable_proxy_resolve_by_proxy")) == true -> "proxy"
            else -> ""
        }
        when (mode) {
            "direct", "proxy" -> {
                advanced.put("final", if (mode == "direct") "direct" else "remote").put("fakeIp", false)
                count++
            }
            "fakeip" -> if (tun) { advanced.put("fakeIp", true); count++ }
                else notes.skip("FakeIP из Karing требует режима системного VPN в MCRF.")
        }
        source.optNonBlank("ip_strategy")?.takeIf { it in setOf("ipv4_only", "ipv6_only", "prefer_ipv4", "prefer_ipv6") }?.let {
            advanced.put("strategy", it); count++
        }
        val translated = setOf("final_addresses", "proxy_addresses", "direct_addresses", "resolver_addresses", "outbound_addresses",
            "proxy_resolve_mode", "dns_proxy", "proxy", "dns_remote", "direct", "resolver", "outbound") +
            if (mode.isNotEmpty()) setOf("enable_fake_ip", "enable_final_resolve_by_proxy", "enable_proxy_resolve_by_proxy") else emptySet()
        val other = dns.keys().asSequence().count { it !in translated && meaningful(dns.opt(it)) }
        if (count > 0) notes.settings += "DNS"
        if (count > 0) notes += "К переносу готовы совместимые DNS-серверы и политика разрешения Karing."
        if (count > 0 && advanced.optString("custom").isNotBlank()) notes.skip("Текущий пользовательский DNS-конфиг MCRF сохранится и имеет приоритет.")
        if (skipped + other > 0) notes.skip("DNS-настройки без точного соответствия: ${skipped + other}.")
        return if (count == 0) null else global to advanced
    }

    private fun singleDns(values: JSONArray): JSONObject? {
        val raw = strings(values, 10)?.distinct()?.singleOrNull() ?: return null
        if (raw == "local") return JSONObject().put("provider", "Системный").put("protocol", "Системный")
        val scheme = try { URI(raw).scheme } catch (_: java.net.URISyntaxException) { return null }
        val protocol = when (scheme) { "udp" -> "UDP"; "tls" -> "DoT"; "https" -> "DoH"; "h3" -> "DoH3"; "quic" -> "DoQ"; else -> return null }
        val dns = JSONObject().put("provider", "Свой").put("protocol", protocol).put("custom", raw)
        return try { DnsConfig.build(dns, "test", "bootstrap"); dns } catch (_: IllegalArgumentException) { null }
    }

    private fun JSONObject.optNonBlank(key: String) = (opt(key) as? String)?.takeIf(String::isNotBlank)
    private fun strings(array: JSONArray, limit: Int): List<String>? {
        if (array.length() > limit) return null
        return (0 until array.length()).map { (array.opt(it) as? String)?.takeIf { value ->
            value.length in 1..8192 && value.none(Char::isISOControl)
        } ?: return null }
    }
    private fun meaningful(value: Any?): Boolean = when (value) {
        null, JSONObject.NULL -> false
        is String -> value.isNotBlank()
        is JSONArray -> value.length() > 0
        is JSONObject -> value.length() > 0
        else -> true
    }
}
