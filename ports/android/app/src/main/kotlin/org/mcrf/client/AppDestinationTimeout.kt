package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject

/** A TUN-only drop before TCP acceptance, scoped to a known Android owner and destination. */
internal object AppDestinationTimeout {
    const val KEY = "appDestinationTimeout"
    const val DIRECT_REST = "appDestinationDirectRest"
    const val LABEL = "Подмена ответов для ru-app"
    const val HELP = "Выбранные сервисы не ответят этим приложениям. IP-адреса они тоже не получат."
    const val CONFLICT_HELP = "Отключите «ru-app напрямую» для этих приложений, иначе подмена не сработает."
    fun selected(rule: JSONObject) = rule.optBoolean(KEY)

    fun active(state: JSONObject): List<JSONObject> {
        val rows = state.getJSONArray("rules")
        return (0 until rows.length()).map(rows::getJSONObject)
            .filter { it.optBoolean("enabled", true) && selected(it) }
    }

    fun requireSupported(state: JSONObject, supported: Boolean) {
        require(supported || active(state).isEmpty()) {
            "Подмена ответов доступна в системном VPN sing-box. Отключите правило или выберите sing-box."
        }
    }

    fun validate(rule: JSONObject) {
        if (rule.has(DIRECT_REST)) require(selected(rule) && rule.opt(DIRECT_REST) is Boolean) {
            "Некорректный маршрут остального трафика."
        }
        if (!rule.has(KEY)) return
        require(rule.opt(KEY) is Boolean) { "Некорректное действие «$LABEL»." }
        if (!selected(rule)) return
        val packages = packages(rule)
        require(rule.optString("target") == "block" && rule.optString("mode") == "in-apps" &&
            !rule.optBoolean("invert") && !rule.has("nativeMatch") && !rule.has("dns") &&
            !rule.has("reject_method") && !rule.has("no_drop") && RouteServerPlan.ids(rule).isEmpty() &&
            packages.size in 1..512 && packages.all { it.length <= 255 }) {
            "Для подмены ответов выберите приложения и хотя бы одно назначение."
        }
    }

    fun packages(rule: JSONObject): List<String> =
        RouteRules.parse(rule.getString("text")).getValue("package_name")

    fun appendDirectRest(ordered: JSONArray, rules: List<JSONObject>, directTag: String) {
        val packages = rules.filter { it.optBoolean(DIRECT_REST) }.flatMap(::packages).distinct()
        if (packages.isNotEmpty()) ordered.put(owner(packages).put("action", "route").put("outbound", directTag))
    }

    fun apply(config: JSONObject, rules: List<JSONObject>, ipPresetTags: Set<String>) {
        if (rules.isEmpty()) return
        val inbounds = config.getJSONArray("inbounds")
        val tun = (0 until inbounds.length()).map(inbounds::getJSONObject).singleOrNull {
            it.optString("tag") == "tun-in" && it.optString("type") == "tun" && it.optString("stack") == "gvisor"
        }
        require(tun != null) { "Для подмены ответов нужен системный VPN sing-box со стеком gVisor." }
        val included = tun.optJSONArray("include_package")?.strings().orEmpty()
        val excluded = tun.optJSONArray("exclude_package")?.strings().orEmpty()
        val dns = config.optJSONObject("dns")
        val dnsServers = dns?.optJSONArray("servers") ?: JSONArray()
        val fakeIpTags = (0 until dnsServers.length()).map(dnsServers::getJSONObject)
            .filter { it.optString("type") == "fakeip" }.mapTo(hashSetOf()) { it.getString("tag") }
        val dnsRules = dns?.optJSONArray("rules") ?: JSONArray()
        val fakeIp = dns?.optString("final")?.let(fakeIpTags::contains) == true ||
            (0 until dnsRules.length()).any { dnsRules.getJSONObject(it).optString("server") in fakeIpTags }
        val dnsDrops = JSONArray()
        val cacheGuards = JSONArray()
        val dnsOwners = JSONArray()
        val drops = rules.map { rule ->
            validate(rule)
            val packages = packages(rule)
            require(packages.none(excluded::contains) && (included.isEmpty() || included.containsAll(packages))) {
                "Подмена ответов требует доступа выбранных приложений к системному VPN."
            }
            val groups = RouteRules.parse(rule.getString("text"))
            if (PresetRules.ids(rule).isNotEmpty() ||
                groups.getValue("domain").isNotEmpty() || groups.getValue("domain_suffix").isNotEmpty()) {
                require(fakeIp && dns?.optBoolean("reverse_mapping") != true) {
                    "Подмена ответов для доменов и доменных пресетов требует FakeIP без обратного сопоставления общих IP."
                }
            }
            // IP-only or mixed rule sets must not trigger an upstream DNS lookup.
            val domainMatch = RouteRules.listDnsMatch(rule, groups, ipPresetTags)?.takeIf { it.length() != 0 }
            if (domainMatch != null) {
                dnsDrops.put(and(JSONArray().put(domainMatch).put(owner(packages))
                    .put(JSONObject().put("inbound", JSONArray().put("tun-in"))))
                    .put("action", "reject").put("method", "drop"))
                // Android shares a DNS cache within the VPN network. An
                // allowed lookup must not leave a reusable answer for another UID.
                cacheGuards.put(and(JSONArray().put(JSONObject(domainMatch.toString()))
                    .put(JSONObject().put("inbound", JSONArray().put("tun-in"))))
                    .put("action", "route-options").put("disable_cache", true).put("rewrite_ttl", 0))
                dnsOwners.put(owner(packages))
            }
            val match = RouteRules.matches(rule).getJSONObject(0)
            drop(match, packages)
        }
        val dnsIntercept = if (dnsDrops.length() == 0) null else {
            repeat(cacheGuards.length()) { dnsDrops.put(cacheGuards.getJSONObject(it)) }
            repeat(dnsRules.length()) { dnsDrops.put(dnsRules.getJSONObject(it)) }
            requireNotNull(dns).put("rules", dnsDrops)
            and(JSONArray().put(logical("or", dnsOwners))
                .put(JSONObject().put("inbound", JSONArray().put("tun-in")))
                .put(JSONObject().put("port", JSONArray().put(53))))
                .put("action", "hijack-dns")
        }
        val route = config.getJSONObject("route")
        val old = route.getJSONArray("rules")
        val ordered = JSONArray()
        var inserted = false
        repeat(old.length()) { index ->
            val rule = old.getJSONObject(index)
            if (!inserted && !rule.optString("outbound").startsWith("mcrf-loopback")) {
                dnsIntercept?.let(ordered::put)
                drops.forEach(ordered::put)
                inserted = true
            }
            ordered.put(rule)
        }
        if (!inserted) {
            dnsIntercept?.let(ordered::put)
            drops.forEach(ordered::put)
        }
        route.put("rules", ordered)
    }

    private fun JSONArray.strings() = (0 until length()).map(::getString)

    private fun logical(mode: String, rules: JSONArray) =
        JSONObject().put("type", "logical").put("mode", mode).put("rules", rules)

    private fun and(rules: JSONArray) = logical("and", rules)

    // A shared UID only qualifies if all of its identified packages are selected.
    private fun owner(packages: List<String>) = and(JSONArray()
        .put(JSONObject().put("package_name", JSONArray(packages)))
        .put(JSONObject().put("package_name_regex", JSONArray().put(unselectedPackages(packages))).put("invert", true)))

    internal fun drop(match: JSONObject, packages: List<String>): JSONObject {
        val conditions = JSONArray().put(match)
            .put(JSONObject().put("inbound", JSONArray().put("tun-in")).put("network", JSONArray().put("tcp").put("udp")))
            .put(JSONObject().put("port", JSONArray().put(53)).put("invert", true))
            // Native package_name matches any package of the UID. Reject ambiguous
            // owners unless every package reported for that UID is selected.
            .put(JSONObject().put("package_name_regex", JSONArray().put(unselectedPackages(packages))).put("invert", true))
        return and(conditions)
            .put("action", "reject").put("method", "drop")
    }

    /** A Go regexp for the complement of a finite set of validated package names. */
    internal fun unselectedPackages(packages: List<String>): String {
        fun suffixes(values: List<String>): String {
            val next = values.filter(String::isNotEmpty).groupBy(String::first)
            if (next.isEmpty()) return ".+"
            val branches = mutableListOf("[^${next.keys.joinToString("")}].*")
            if (values.none(String::isEmpty)) branches.add("")
            next.forEach { (letter, names) ->
                val literal = if (letter == '.') "\\." else letter.toString()
                branches.add(literal + suffixes(names.map { it.substring(1) }))
            }
            return branches.joinToString("|", "(", ")")
        }
        return "^${suffixes(packages)}$"
    }
}
