package org.mcrf.client

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64
import java.util.UUID

/** Explicit, additive exchange. Only an approved, current preview can replace the generation. */
internal object ConfigShare {
    enum class Scope(val title: String) {
        SERVERS("Серверы"),
        SUBSCRIPTIONS("Подписки"),
        NETWORK("Сетевые настройки"),
        ROUTING("Маршрутизация"),
        APPEARANCE("Настройки оформления"),
        ALL_SETTINGS("Все настройки")
    }

    const val LINK_PREFIX = "mcrf://share?key="
    const val MAX_LINK_CHARS = 192 * 1024
    private const val MAX_ENTRIES = 1000
    private const val MAX_JSON_BYTES = 4 * 1024 * 1024
    private const val PREFERENCES = "preferences.enc"
    private const val CONNECTIONS = "connections.enc"
    private const val ROUTING = "routing.enc"

    private val settingsScopes = setOf(Scope.NETWORK, Scope.ROUTING, Scope.APPEARANCE)
    private val payloadFields = setOf("version", "kind", "scopes", "servers", "subscriptions", "preferences", "networkDns", "routing")
    private val routingFields = setOf("rules", "defaultTarget", "excludedApps", "vpnApps", "appMode",
        "geoData", "remoteRouting", RoutingGroups.KEY, RoutingConnectionBinding.KEY, ExperienceRouting.KEY)
    private val networkPreferences = setOf("tun", "port", "dns", "subscriptionHours", VpnOwnerIsolation.KEY,
        PrimaryFallbackPolicy.KEY, PrimaryFallbackPolicy.ORDER_KEY, EngineUpdates.AUTOMATIC_PREFERENCE, "automatic", "autoPolicy", "interval", "tolerance",
        AutoSelectionDeviation.FAILURE_ONLY, BsDetectionMonitor.KEY, BsDetectionInterval.KEY, BsAutoSelectionPolicy.KEY) + BsDetectionSites.keys
    private val networkSections = setOf(ClientTunSettings.KEY, ClientBehaviorSettings.KEY, CoreTuningSettings.KEY,
        OptionalCoreSettings.KEY, SubscriptionOptions.SECTION, CarrierStreamDefaults.SECTION, WarpSettings.SECTION,
        BsWifiSettings.KEY, BsScreenOffSettings.KEY, AnubisNetworkSettings.KEY)
    private val tunRoutingFields = setOf("bypassPrivate", "privateRanges", "bypassDirectIps")
    private val privateFields = mapOf(
        CoreTuningSettings.KEY to setOf("apiSecret", "clashSecret", "apiEnabled", "clashEnabled"),
        ClientTunSettings.KEY to setOf("customInbounds"),
        WarpSettings.SECTION to setOf("termsAccepted"),
        SubscriptionOptions.SECTION to setOf("sendDeviceHeaders")
    )
    private val installationPreferences = setOf("selected", "catalogueProfile", BsAutoSelectionPolicy.LAST_VPN,
        BsAutoSelectionPolicy.LAST_BS, BsAutoSelectionPolicy.LAST_MODE, ExperienceFirstLaunch.PENDING,
        ClientPrimarySelection.DUAL_CONFIRMED, ClientPrimarySelection.DNS_MODEL_V2_ACCEPTED, "steerIpv4DnsAccepted",
        UsageFeatures.ASKED, HomeUiTheme.V2_DEFAULTS_APPLIED, ConnectionAppearance.MERGED_DEFAULT_APPLIED,
        ConnectionAppearance.MERGED_DEFAULT_210_APPLIED)

    fun isShareLink(value: String?): Boolean = ScopedLink.recognizes(value, LINK_PREFIX)

    private fun excludedServerIds(catalogue: ConnectionCatalogue, entries: List<ServerImport.Server>): Set<String> =
        catalogue.inviteEntries().mapTo(hashSetOf()) { it.id }.apply {
            entries.filter { catalogue.warpAccount(it.id) != null }.forEach { add(it.id) }
        }

    fun servers(catalogue: ConnectionCatalogue, entries: List<ServerImport.Server> = catalogue.entries()): List<ServerImport.Server> {
        val excluded = excludedServerIds(catalogue, entries)
        return entries.filterNot { it.id in excluded }
    }

    fun export(context: Context, scopes: Set<Scope>, serverIds: Set<String>? = null,
               subscriptionId: String? = null): String {
        val snapshot = synchronized(ProfileStore.storageLock) { ProfileStore.historySnapshot(context) }
        return encode(exportDocument(snapshot, scopes, serverIds, subscriptionId))
    }

    internal fun exportDocument(snapshot: Map<String, String>, scopes: Set<Scope>, serverIds: Set<String>? = null,
                                subscriptionId: String? = null): JSONObject {
        val chosen = if (Scope.ALL_SETTINGS in scopes) scopes - settingsScopes else scopes
        require(chosen.isNotEmpty()) { "Выберите данные для обмена." }
        require(serverIds == null || Scope.SERVERS in chosen)
        require(subscriptionId == null || Scope.SUBSCRIPTIONS in chosen)
        val document = JSONObject().put("version", 1).put("kind", "mcrf-share")
            .put("scopes", JSONArray(Scope.entries.filter { it in chosen }.map { it.name }))
        if (Scope.SERVERS in chosen || Scope.SUBSCRIPTIONS in chosen) {
            val stored = snapshot.getValue(CONNECTIONS)
            val catalogue = ConnectionCatalogue(stored)
            val raw = JSONObject(catalogue.serialize())
            val entries = catalogue.entries()
            val blocked = excludedServerIds(catalogue, entries)
            if (Scope.SERVERS in chosen) {
                val eligible = entries.filterNot { it.id in blocked }
                require(serverIds == null || serverIds.isNotEmpty() && eligible.count { it.id in serverIds } == serverIds.size) {
                    "Часть выбранных серверов недоступна для обмена. Обновите список."
                }
                val selected = eligible.filter { serverIds == null || it.id in serverIds }
                require(selected.isNotEmpty()) { "Нет серверов, доступных для обмена." }
                val rows = selected.map { entry ->
                    JSONObject().put("source", entry.original).apply {
                        raw.optJSONObject("edits")?.optJSONObject(entry.id)?.let { put("edit", it) }
                        raw.optJSONObject(ServerSectionChoice.KEY)?.optString(entry.id)?.takeIf(String::isNotEmpty)
                            ?.let { put("section", it) }
                    }
                }
                require(rows.size <= MAX_ENTRIES) { "Можно передать до 1000 серверов за раз." }
                document.put("servers", JSONArray(rows))
            }
            if (Scope.SUBSCRIPTIONS in chosen) {
                val rows = catalogue.subscriptions().filter { subscriptionId == null || it.getString("id") == subscriptionId }
                    .map { subscription ->
                        val servers = exportCache(subscription.getJSONArray("servers")).filterNot { it.id in blocked }
                        require(servers.size <= MAX_ENTRIES) { "В одной подписке можно передать до 1000 серверов." }
                        select(subscription, setOf("url", "title", "hidden", "userAgent")).put("servers", JSONArray(
                            servers.map { it.original }
                        ))
                    }
                require(rows.isNotEmpty()) { "Нет подписок, доступных для обмена." }
                document.put("subscriptions", JSONArray(rows))
            }
        }
        if (chosen.any { it in settingsScopes || it == Scope.ALL_SETTINGS }) {
            val expanded = expand(chosen)
            val prefs = objectValue(snapshot.getValue(PREFERENCES))
            val selected = select(prefs, preferenceKeys(expanded))
            privateFields.forEach { (key, fields) -> selected.optJSONObject(key)?.let { section ->
                selected.put(key, excluding(section, fields))
            } }
            selected.optJSONObject(ClientTunSettings.KEY)?.let { tun ->
                if (Scope.NETWORK !in expanded) selected.put(ClientTunSettings.KEY, select(tun, tunRoutingFields))
                if (Scope.ROUTING !in expanded) selected.put(ClientTunSettings.KEY, excluding(tun, tunRoutingFields))
            }
            selected.optJSONObject(ClientBehaviorSettings.KEY)?.takeIf { Scope.ALL_SETTINGS !in expanded }?.let {
                selected.put(ClientBehaviorSettings.KEY, excluding(it, setOf("hideRecents")))
            }
            document.put("preferences", selected)

            val routing = JSONObject(snapshot.getValue(ROUTING))
            val ordinary = ordinaryDns(routing)
            if (Scope.NETWORK in expanded) {
                val network = select(ordinary, setOf("globalDns"))
                ordinary.optJSONObject("advancedDns")?.let { advanced ->
                    val keys = setOf("custom") + if (advanced.optString("custom").isNotBlank()) setOf("enabled") else emptySet()
                    network.put("advancedDns", excluding(advanced, keys))
                }
                document.put("networkDns", network)
            }
            if (Scope.ROUTING in expanded) {
                val policy = select(routing, routingFields)
                policy.optJSONObject(RoutingGroups.KEY)?.remove("ordinaryDns")
                if (ordinary !== routing) policy.put("profileDns", select(routing, setOf("globalDns", "advancedDns")))
                ordinary.optJSONObject("advancedDns")?.let { advanced ->
                    val custom = advanced.optString("custom")
                    policy.put("customDns", custom)
                    if (custom.isNotBlank()) policy.put("customDnsEnabled", advanced.optBoolean("enabled"))
                }
                document.put("routing", policy)
            }
        }
        return document
    }

    fun prepareImport(context: Context, link: String): ChangePreview {
        val document = decode(link)
        val before = synchronized(ProfileStore.storageLock) { ProfileStore.historySnapshot(context) }
        val merged = validated { mergeDocument(before, document) }
        if (!ChangeHistoryStore.equivalent(before.getValue(ROUTING), merged.stores.getValue(ROUTING))) {
            validated { PresetAssets.validate(context, JSONObject(merged.stores.getValue(ROUTING))) }
        }
        return if (merged.skippedBindings) {
            ChangePreview.preparePolicy(before, merged.stores, emptyList(), listOf("Пропущены привязки к отсутствующим серверам."))
        } else ChangePreview.prepare(before, merged.stores)
    }

    fun applyImport(context: Context, preview: ChangePreview) = synchronized(ProfileStore.storageLock) {
        ConfigShareImportRuntime.requireIdle()
        preview.apply({ ProfileStore.historySnapshot(context) }, { stores ->
            validateStores(stores)
            if (stores.getValue(ROUTING) != ProfileStore.historySnapshot(context).getValue(ROUTING)) {
                PresetAssets.validate(context, JSONObject(stores.getValue(ROUTING)))
            }
        }) { stores ->
            if (!preview.hasChanges) return@apply
            val before = ProfileStore.historySnapshot(context)
            require(ChangeHistoryStore.local(context).checkpoint(before)) { "Текущие данные слишком велики для безопасного отката." }

            // History intentionally omits this runtime target. Keep the current local
            // value across the generation switch, outside the shared document.
            val currentPreferences = objectValue(ProfileStore(context, PREFERENCES).read())
            val preferences = JSONObject(stores.getValue(PREFERENCES))
            currentPreferences.optJSONObject(AutoVpnReturn.KEY)?.let { preferences.put(AutoVpnReturn.KEY, it) }
            AndroidBackup.validatePreferences(preferences)
            val generation = ProfileStore.generation(context)
            val catalogue = ConnectionCatalogue(stores.getValue(CONNECTIONS))
            preview.checkCurrent(ProfileStore.historySnapshot(context))
            ConfigShareImportRuntime.requireIdle()
            ProfileStore.withoutHistory { ProfileStore.replaceAll(context, stores + (PREFERENCES to preferences.toString())) }
            ReceivedServerRouting.rebindSettingsReset(context, generation, catalogue.entries())
        }
    }

    internal class MergeResult(val stores: Map<String, String>, val skippedBindings: Boolean)

    internal fun mergeDocument(before: Map<String, String>, document: JSONObject): MergeResult {
        checkKeys(document, payloadFields)
        require(document.get("version") == 1 && document.get("kind") == "mcrf-share")
        val declared = document.getJSONArray("scopes")
        require(declared.length() in 1..Scope.entries.size)
        val scopes = (0 until declared.length()).map { index -> Scope.valueOf(declared.get(index) as? String ?: invalid()) }.toSet()
        require(scopes.size == declared.length() && (Scope.ALL_SETTINGS !in scopes || scopes.intersect(settingsScopes).isEmpty()))
        val expanded = expand(scopes)
        val expected = setOf("version", "kind", "scopes") + listOfNotNull(
            "servers".takeIf { Scope.SERVERS in expanded }, "subscriptions".takeIf { Scope.SUBSCRIPTIONS in expanded },
            "preferences".takeIf { expanded.any { it in settingsScopes } },
            "networkDns".takeIf { Scope.NETWORK in expanded }, "routing".takeIf { Scope.ROUTING in expanded }
        )
        require(document.keys().asSequence().toSet() == expected)

        val result = before.toMutableMap()
        if (Scope.SERVERS in expanded || Scope.SUBSCRIPTIONS in expanded) {
            result[CONNECTIONS] = mergeConnections(before.getValue(CONNECTIONS), document)
        }
        if (document.has("preferences")) {
            result[PREFERENCES] = mergePreferences(JSONObject(before.getValue(PREFERENCES)),
                document.getJSONObject("preferences"), expanded).toString()
        }
        if (Scope.NETWORK in expanded) {
            val preferences = JSONObject(result.getValue(PREFERENCES))
            val tun = preferences.optJSONObject(ClientTunSettings.KEY)?.let(ClientTunSettings::fromJson)
            preferences.optJSONObject("localProxy")?.let { tun?.validate(it) }
        }
        var skippedBindings = false
        if (Scope.NETWORK in expanded || Scope.ROUTING in expanded) {
            val current = JSONObject(before.getValue(ROUTING))
            val policy = if (Scope.ROUTING in expanded) JSONObject(document.getJSONObject("routing").toString()) else null
            if (policy != null) {
                val ids = ConnectionCatalogue(result.getValue(CONNECTIONS)).entries().mapTo(hashSetOf()) { it.id }
                skippedBindings = dropMissingBindings(policy, ids)
            }
            val dns = if (Scope.NETWORK in expanded) document.getJSONObject("networkDns") else null
            result[ROUTING] = mergeRouting(current, dns, policy).toString()
        }
        validateStores(result)
        return MergeResult(result.toMap(), skippedBindings)
    }

    private fun expand(scopes: Set<Scope>) = if (Scope.ALL_SETTINGS in scopes) scopes + settingsScopes else scopes

    private fun preferenceKeys(scopes: Set<Scope>): Set<String> {
        val keys = when {
            Scope.ALL_SETTINGS in scopes -> AndroidBackup.preferenceKeys() + AndroidBackup.sectionKeys(BackupDefaults.Group.GENERAL) +
                AndroidBackup.sectionKeys(BackupDefaults.Group.ADVANCED) - AutoVpnReturn.KEY
            else -> buildSet {
                if (Scope.APPEARANCE in scopes) addAll(SettingsResetPlan.appearanceKeys)
                if (Scope.NETWORK in scopes) addAll(networkPreferences + networkSections)
                if (Scope.ROUTING in scopes) addAll(setOf("applyRoutes", ClientTunSettings.KEY))
            }
        }
        return keys - installationPreferences
    }

    private fun mergePreferences(current: JSONObject, incoming: JSONObject, scopes: Set<Scope>): JSONObject {
        val keys = preferenceKeys(scopes)
        checkKeys(incoming, keys)
        val sections = AndroidBackup.sectionKeys()
        val types = AndroidBackup.portablePreferenceTypes()
        incoming.keys().forEach { key ->
            val value = incoming.get(key)
            if (key in sections) {
                require(value is JSONObject)
                val forbidden = privateFields[key].orEmpty() + when (key) {
                    ClientTunSettings.KEY -> when {
                        Scope.NETWORK !in scopes -> value.keys().asSequence().toSet() - tunRoutingFields
                        Scope.ROUTING !in scopes -> tunRoutingFields
                        else -> emptySet()
                    }
                    ClientBehaviorSettings.KEY -> if (Scope.ALL_SETTINGS !in scopes) setOf("hideRecents") else emptySet()
                    else -> emptySet()
                }
                require(value.keys().asSequence().none { it in forbidden })
                val merged = current.optJSONObject(key) ?: JSONObject()
                copyFields(merged, value)
                current.put(key, merged)
            } else {
                require(types[key]?.isInstance(value) == true)
                if (key == "dns") require(value is String && value in setOf("Системный", "Cloudflare", "Google"))
                current.put(key, value)
            }
        }
        return current
    }

    private fun mergeConnections(before: String, document: JSONObject): String {
        val existing = ConnectionCatalogue(before)
        val root = JSONObject(existing.serialize())
        val known = existing.entries().mapTo(hashSetOf()) { it.id }
        if (document.has("servers")) document.getJSONArray("servers").let { rows ->
            require(rows.length() in 1..MAX_ENTRIES)
            val seen = hashSetOf<String>()
            repeat(rows.length()) { index ->
                val row = rows.getJSONObject(index)
                checkKeys(row, setOf("source", "edit", "section"))
                val entry = readServer(row.get("source"))
                require(seen.add(entry.id))
                val edit = if (row.has("edit")) row.getJSONObject("edit") else null
                val edited = ConnectionEdits.apply(entry, edit)
                val section = if (row.has("section")) row.get("section") else null
                if (section != null) {
                    require(section is String && section in setOf("bs", "vpn"))
                    ServerSectionChoice.apply(edited, mapOf(entry.id to (section == "bs")))
                }
                if (known.add(entry.id)) {
                    root.getJSONArray("servers").put(entry.original)
                    edit?.let { child(root, "edits").put(entry.id, it) }
                    section?.let { child(root, ServerSectionChoice.KEY).put(entry.id, it) }
                }
            }
        }
        if (document.has("subscriptions")) document.getJSONArray("subscriptions").let { rows ->
            require(rows.length() in 1..ConnectionCatalogue.MAX_SUBSCRIPTIONS)
            val target = root.getJSONArray("subscriptions")
            val byUrl = (0 until target.length()).map(target::getJSONObject)
                .associateBy { SubscriptionClient.address(it.getString("url")).toString() }
            val seen = hashSetOf<String>()
            repeat(rows.length()) { index ->
                val row = rows.getJSONObject(index)
                checkKeys(row, setOf("url", "title", "hidden", "userAgent", "servers"))
                val url = SubscriptionClient.address(row.get("url") as? String ?: invalid()).toString()
                require(seen.add(url))
                if (row.has("title")) require(row.get("title") is String &&
                    row.getString("title").let { it.length in 1..256 && it.none(Char::isISOControl) })
                if (row.has("hidden")) require(row.get("hidden") is Boolean)
                if (row.has("userAgent")) {
                    require(row.get("userAgent") is String)
                    SubscriptionOptions.header(row.getString("userAgent"))
                }
                val servers = rawServers(row.getJSONArray("servers"))
                val current = byUrl[url]
                if (current == null) {
                    require(target.length() < ConnectionCatalogue.MAX_SUBSCRIPTIONS)
                    target.put(select(row, setOf("title", "hidden", "userAgent"))
                        .put("url", url).put("id", UUID.randomUUID().toString())
                        .put("servers", JSONArray(servers.map { it.original })))
                } else {
                    val cached = current.getJSONArray("servers")
                    val cachedIds = exportCache(cached).mapTo(hashSetOf()) { it.id }
                    servers.filter { cachedIds.add(it.id) }.forEach { cached.put(it.original) }
                }
            }
        }
        return ConnectionCatalogue(root.toString()).serialize()
    }

    private fun readServer(value: Any): ServerImport.Server {
        require(value is String)
        return ServerImport.read(value).singleOrNull() ?: invalid()
    }

    private fun rawServers(values: JSONArray): List<ServerImport.Server> {
        require(values.length() <= MAX_ENTRIES)
        return (0 until values.length()).map { readServer(values.get(it)) }.also {
            require(it.distinctBy(ServerImport.Server::id).size == it.size)
        }
    }

    private fun exportCache(values: JSONArray): List<ServerImport.Server> =
        (0 until values.length()).flatMap { ServerImport.read(values.getString(it)) }.distinctBy(ServerImport.Server::id)

    private fun ordinaryDns(routing: JSONObject): JSONObject =
        routing.optJSONObject(RoutingGroups.KEY)?.optJSONObject("ordinaryDns") ?: routing

    private fun mergeRouting(current: JSONObject, network: JSONObject?, policy: JSONObject?): JSONObject {
        val previousOrdinary = ordinaryDns(current)
        val dns = select(previousOrdinary, setOf("globalDns", "advancedDns"))
        val advanced = dns.optJSONObject("advancedDns") ?: AdvancedDnsConfig.defaults()
        if (network != null) {
            checkKeys(network, setOf("globalDns", "advancedDns"))
            if (network.has("globalDns")) dns.put("globalDns", network.getJSONObject("globalDns"))
            if (network.has("advancedDns")) {
                val fields = network.getJSONObject("advancedDns")
                val defaults = AdvancedDnsConfig.defaults()
                checkKeys(fields, defaults.keys().asSequence().toSet() - "custom")
                fields.keys().forEach { key ->
                    require(defaults.get(key).javaClass.isInstance(fields.get(key)))
                    if (key != "enabled" || advanced.optString("custom").isBlank() || policy != null) advanced.put(key, fields.get(key))
                }
                dns.put("advancedDns", advanced)
            }
        }
        if (policy != null) {
            checkKeys(policy, routingFields + setOf("profileDns", "customDns", "customDnsEnabled"))
            require(!policy.has("customDnsEnabled") || policy.has("customDns"))
            if (policy.has("customDns")) {
                val custom = policy.get("customDns")
                require(custom is String)
                if (custom.isNotBlank()) {
                    CompatibilityImportFormats.validateJsonDepth(custom)
                    require(policy.get("customDnsEnabled") is Boolean)
                    advanced.put("enabled", policy.getBoolean("customDnsEnabled"))
                } else require(!policy.has("customDnsEnabled"))
                dns.put("advancedDns", advanced.put("custom", custom))
            }
            val routes = select(policy, routingFields)
            listOf("geoData", "remoteRouting", RoutingGroups.KEY, RoutingConnectionBinding.KEY, ExperienceRouting.KEY)
                .filter(routes::has).forEach(routes::getJSONObject)
            if (routes.has(RoutingGroups.KEY)) require(!routes.getJSONObject(RoutingGroups.KEY).has("ordinaryDns"))
            routingFields.forEach(current::remove)
            copyFields(current, routes)
            if (policy.has("profileDns")) {
                val profileDns = policy.getJSONObject("profileDns")
                checkKeys(profileDns, setOf("globalDns", "advancedDns"))
                require(profileDns.has("globalDns") && RoutingGroups.active(current).startsWith("profile-"))
                current.getJSONObject(RoutingGroups.KEY).put("ordinaryDns", dns)
                listOf("globalDns", "advancedDns").forEach(current::remove)
                copyFields(current, profileDns)
            } else {
                require(!RoutingGroups.active(current).startsWith("profile-"))
                listOf("globalDns", "advancedDns").forEach(current::remove)
                copyFields(current, dns)
            }
        } else if (network != null) {
            copyFields(previousOrdinary, dns)
        }
        return current
    }

    private fun dropMissingBindings(policy: JSONObject, ids: Set<String>): Boolean {
        var skipped = false
        fun visit(value: Any) {
            when (value) {
                is JSONObject -> {
                    if (value.has(RouteServerPlan.KEY) || value.has(RouteServerPlan.POOL) || value.has(RouteServerPlan.AUTO)) {
                        val selected = RouteServerPlan.ids(value)
                        if (selected.any { it !in ids }) {
                            listOf(RouteServerPlan.KEY, RouteServerPlan.POOL, RouteServerPlan.AUTO).forEach(value::remove)
                            skipped = true
                        }
                    }
                    value.optJSONObject(RoutingConnectionBinding.KEY)?.let { binding ->
                        RoutingConnectionBinding.validate(value)
                        for (key in listOf("vpn", "bs")) binding.optJSONArray(key)?.let { pool ->
                            val values = (0 until pool.length()).map(pool::getString)
                            val kept = values.filter(ids::contains)
                            if (kept.size != values.size) {
                                skipped = true
                                binding.put(key, JSONArray(kept))
                                if (kept.isEmpty()) binding.put("enabled", false)
                            }
                        }
                    }
                    value.keys().asSequence().toList().forEach { visit(value.get(it)) }
                }
                is JSONArray -> repeat(value.length()) { visit(value.get(it)) }
            }
        }
        visit(policy)
        return skipped
    }

    internal fun validateStores(stores: Map<String, String>) {
        val prefs = JSONObject(stores.getValue(PREFERENCES))
        AndroidBackup.validatePreferences(prefs)
        ConnectionCatalogue(stores.getValue(CONNECTIONS)).serialize()
        val routing = JSONObject(stores.getValue(ROUTING))
        validateEmbeddedDns(routing)
        RoutingStore.validate(routing)
        stores.values.forEach { require(it.toByteArray(Charsets.UTF_8).size <= ServerImport.MAX_BYTES) }
    }

    private fun validateEmbeddedDns(value: Any) {
        when (value) {
            is JSONObject -> {
                value.optJSONObject("advancedDns")?.optString("custom")?.takeIf(String::isNotBlank)
                    ?.let(CompatibilityImportFormats::validateJsonDepth)
                value.keys().forEach { validateEmbeddedDns(value.get(it)) }
            }
            is JSONArray -> repeat(value.length()) { validateEmbeddedDns(value.get(it)) }
        }
    }

    internal fun encode(document: JSONObject): String {
        val plain = document.toString().toByteArray(Charsets.UTF_8)
        val packed = try {
            require(plain.size in 1..MAX_JSON_BYTES) { "Слишком много данных для одной ссылки. Сократите выбор." }
            BackupCodec.pack(plain)
        } finally { plain.fill(0) }
        return try { ScopedLink.encode(LINK_PREFIX, packed, MAX_LINK_CHARS) } finally { packed.fill(0) }
    }

    internal fun decode(link: String): JSONObject = validated {
        val packed = ScopedLink.decode(LINK_PREFIX, link, MAX_LINK_CHARS)
        val plain = try { BackupCodec.unpack(packed, MAX_JSON_BYTES) } finally { packed.fill(0) }
        try { AndroidBackup.decodeDocument(plain) } finally { plain.fill(0) }
    }

    private fun child(objectValue: JSONObject, key: String): JSONObject =
        objectValue.optJSONObject(key) ?: JSONObject().also { objectValue.put(key, it) }

    private fun objectValue(raw: String) = JSONObject(raw.ifBlank { "{}" })

    private fun select(source: JSONObject, keys: Set<String>): JSONObject =
        JSONObject().also { result -> keys.filter(source::has).forEach { result.put(it, source.get(it)) } }

    private fun excluding(source: JSONObject, keys: Set<String>): JSONObject =
        select(source, source.keys().asSequence().toSet() - keys)

    private fun copyFields(into: JSONObject, from: JSONObject) =
        from.keys().forEach { key -> into.put(key, from.get(key)) }

    private fun checkKeys(value: JSONObject, allowed: Set<String>) =
        require(value.keys().asSequence().all(allowed::contains))

    private fun invalid(): Nothing = throw IllegalArgumentException("Некорректные данные ссылки обмена.")

    private inline fun <T> validated(action: () -> T): T = try {
        action()
    } catch (_: Exception) {
        invalid()
    }
}

/** Text transport for the existing password-free backup file. */
internal object BackupRestoreLink {
    const val LINK_PREFIX = "mcrf://restore?key="
    const val MAX_LINK_CHARS = ConfigShare.MAX_LINK_CHARS

    fun isRestoreLink(value: String?): Boolean = ScopedLink.recognizes(value, LINK_PREFIX)

    fun encode(file: ByteArray): String {
        require(BackupCodec.isPortable(file)) { "Для ссылки нужен переносимый бэкап MCRF." }
        BackupCodec.validateEnvelope(file)
        return ScopedLink.encode(LINK_PREFIX, file, MAX_LINK_CHARS)
    }

    fun decode(link: String): ByteArray {
        val file = ScopedLink.decode(LINK_PREFIX, link, MAX_LINK_CHARS)
        try {
            require(BackupCodec.isPortable(file)) { "Для ссылки нужен переносимый бэкап MCRF." }
            BackupCodec.validateEnvelope(file)
            return file
        } catch (error: Exception) {
            file.fill(0)
            throw error
        }
    }
}

private object ScopedLink {
    fun recognizes(value: String?, prefix: String): Boolean = value?.trim()?.startsWith(prefix, ignoreCase = true) == true

    fun encode(prefix: String, bytes: ByteArray, maximum: Int): String {
        require(prefix.length + (bytes.size.toLong() * 4 + 2) / 3 <= maximum) {
            "Данные слишком велики для ключа. Для полной резервной копии используйте файл."
        }
        return prefix + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    fun decode(prefix: String, text: String, maximum: Int): ByteArray {
        require(text.length <= maximum + 32) { "Ссылка слишком велика." }
        val link = text.trim()
        require(link.length in (prefix.length + 2)..maximum && link.startsWith(prefix, ignoreCase = true)) {
            "Некорректная ссылка MCRF."
        }
        val key = link.substring(prefix.length)
        require(key.length % 4 != 1 && key.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_' }) {
            "Некорректный ключ ссылки MCRF."
        }
        val bytes = Base64.getUrlDecoder().decode(key)
        if (Base64.getUrlEncoder().withoutPadding().encodeToString(bytes) != key) {
            bytes.fill(0)
            throw IllegalArgumentException("Некорректный ключ ссылки MCRF.")
        }
        return bytes
    }
}
