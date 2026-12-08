package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.util.Locale

/** Ordered Windows list semantics; Android package selection replaces process paths. */
object RouteRules {
    private val textCache=RouteTextCache.singleFlight(compile=::parseUncached)
    private val whitespace=Regex("[ \\t]+")
    private val domainPrefix=Regex("^[*.]+")
    private val domainTail=Regex("\\^+$")
    private val domainName=Regex("(?=.{1,253}$)[a-zA-Z0-9_-]+(?:\\.[a-zA-Z0-9_-]+)*")
    private val ipv4Literal=Regex("\\d{1,3}(?:\\.\\d{1,3}){3}")
    private val ipv6Literal=Regex("[0-9a-fA-F:.]+")
    private val addressKeys = arrayOf("domain", "domain_suffix", "ip_cidr")
    private val appKeys = arrayOf("package_name", "process_name", "process_path")
    @JvmStatic fun parse(text: String): Map<String, List<String>> {
        return textCache.parse(text)
    }
    private fun parseUncached(text:String):Map<String,List<String>> {
        require(text.toByteArray(Charsets.UTF_8).size <= ServerImport.MAX_BYTES) { "Список больше 4 МБ." }
        val groups = (addressKeys + appKeys + arrayOf("geoip", "geosite")).associateWithTo(linkedMapOf()) { linkedSetOf<String>() }
        for (raw in text.lineSequence()) {
            var line = raw.substringBefore('#').trim().removePrefix("\uFEFF")
            if (line.isEmpty() || line.startsWith('!') || line.startsWith('[')) continue
            // Country lists contain thousands of canonical CIDRs. Classify them
            // once, without regex/hosts splitting or allocating InetAddress objects.
            // Everything else retains the full validated parser below.
            if(CanonicalIpv4.cidr(line)){groups.getValue("ip_cidr").add(line);continue}
            if (line.startsWith("geoip:", true) || line.startsWith("geosite:", true)) {
                val kind = line.substringBefore(':').lowercase(Locale.ROOT)
                val code = line.substringAfter(':').trim().lowercase(Locale.ROOT)
                require(org.mcrf.steerprep.GeoSiteSelector.valid(kind,code)) { "Укажи геокатегорию, например geoip:ru, geosite:ru или geosite:google@ads." }
                groups.getValue(kind).add(code); continue
            }
            var domainKind = "domain_suffix"
            if (line.contains(',')) {
                val columns = line.split(','); val kind = columns[0].trim().uppercase(Locale.ROOT)
                require(columns.size in 2..3 && (columns.size != 3 || columns[2].trim().equals("no-resolve", true))) { "Некорректная запись списка." }
                require(kind in setOf("DOMAIN", "DOMAIN-SUFFIX", "IP-CIDR", "IP-CIDR6")) { "Неподдерживаемый тип записи списка." }
                line = columns[1].trim(); if (kind == "DOMAIN") domainKind = "domain"
            }
            if (line.startsWith("app:", true) || line.startsWith("pkg:", true)) {
                val value = line.substring(4).trim(); validatePackage(value); groups.getValue("package_name").add(value); continue
            }
            require(!line.startsWith("path:", true)) { "На Android вместо путей процессов выбери приложение." }
            val parts = line.split(whitespace)
            val candidates = if (parts.size > 1 && listLiteral(parts[0]) != null) parts.drop(1) else listOf(line)
            for (candidate in candidates) {
                var value = candidate.trim()
                if (value in setOf("localhost", "localhost.localdomain", "broadcasthost") || value.startsWith("ip6-") || value.endsWith(".local")) continue
                val address = listLiteral(value)
                if (address != null) {
                    if (!address.isLoopbackAddress && !address.isAnyLocalAddress) groups.getValue("ip_cidr").add(value.lowercase(Locale.ROOT) + if (value.contains(':')) "/128" else "/32")
                    continue
                }
                if (value.contains('/')) {
                    val cidr = value.split('/'); val bits = if (cidr.size == 2) cidr[1].toIntOrNull() ?: -1 else -1
                    require(cidr.size == 2 && listLiteral(cidr[0]) != null && bits in 0..if (cidr[0].contains(':')) 128 else 32) { "Некорректная IP-подсеть." }
                    groups.getValue("ip_cidr").add(value.lowercase(Locale.ROOT)); continue
                }
                value = value.replaceFirst(domainPrefix, "")
                if (value.startsWith("||")) value = value.substring(2).replaceFirst(domainTail, "")
                require(value.matches(domainName)) { "Некорректный домен списка." }
                groups.getValue(domainKind).add(value.lowercase(Locale.ROOT))
            }
        }
        return groups.mapValues { it.value.toList() }
    }
    /** Only list parsing uses the canonical fast path; all other callers retain literal(). */
    private fun listLiteral(value:String):InetAddress?=CanonicalIpv4.parse(value)?:literal(value)
    @JvmStatic fun literal(value: String): InetAddress? {
        if (value.contains('%') || !value.matches(if (value.contains(':')) ipv6Literal else ipv4Literal)) return null
        if (!value.contains(':') && value.split('.').any { it.toInt() > 255 }) return null
        return try { InetAddress.getByName(value) } catch (_: Exception) { null }
    }
    @JvmStatic fun validatePackage(value: String) { require(value.matches(Regex("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)+"))) { "Укажи пакет Android как app:org.example.client." } }
    private fun any(groups: Map<String, List<String>>, keys: Array<String>) = keys.any { groups.getValue(it).isNotEmpty() }
    private fun matchAny(groups: Map<String, List<String>>, keys: Array<String>): JSONObject {
        val children = JSONArray(); keys.filter { groups.getValue(it).isNotEmpty() }.forEach { children.put(JSONObject().put(it, JSONArray(groups.getValue(it)))) }
        return if (children.length() == 1) children.getJSONObject(0) else JSONObject().put("type", "logical").put("mode", "or").put("rules", children)
    }
    internal fun listDnsMatch(rule:JSONObject,groups:Map<String,List<String>>,ipPresetTags:Set<String>):JSONObject? {
        rule.optJSONObject("nativeMatch")?.let { return JSONObject(it.toString()).takeIf(RemoteRoutingImports::dnsSafe) }
        val ids=PresetRules.ids(rule)
        val domainPresets=ids.filter {PresetRules.tag(it) !in ipPresetTags}
        val invert=rule.optBoolean("invert",false)
        if(invert&&(groups.getValue("ip_cidr").isNotEmpty()||domainPresets.size!=ids.size))return null
        val parts=JSONArray()
        if(any(groups,arrayOf("domain","domain_suffix")))parts.put(matchAny(groups,arrayOf("domain","domain_suffix")))
        if(domainPresets.isNotEmpty())parts.put(PresetRules.match(domainPresets))
        if(parts.length()==0)return if(!invert&&groups.getValue("ip_cidr").containsAll(listOf("0.0.0.0/0","::/0")))JSONObject()else null
        val match=if(parts.length()==1)parts.getJSONObject(0)else JSONObject().put("type","logical").put("mode","or").put("rules",parts)
        if(invert)match.put("invert",true)
        return match
    }
    @JvmStatic fun matches(rule: JSONObject): JSONArray {
        if (!rule.has("nativeMatch") && TextGeoRules.hasGeo(rule)) return matches(TextGeoRules.single(rule))
        return matchesWithGeo(rule, null)
    }
    internal fun matchesWithGeo(rule: JSONObject, geoMatch: JSONObject?): JSONArray {
        rule.optJSONObject("nativeMatch")?.let { match ->
            require(rule.optString("text").isBlank()&&!rule.has("presetIds")&&!rule.optBoolean("invert")){"Импортированное точное условие нельзя смешивать с обычным редактором списка."}
            RemoteRoutingImports.validateMatch(match)
            require(!rule.has("dns")||RemoteRoutingImports.dnsSafe(match)){"Условие маршрута не поддерживается для отдельного DNS."}
            return JSONArray().put(JSONObject(match.toString()))
        }
        val presets = PresetRules.ids(rule)
        val groups = parse(rule.getString("text")); val addresses = any(groups, addressKeys) || presets.isNotEmpty() || geoMatch != null; val apps = any(groups, appKeys)
        fun addressMatch(): JSONObject {
            if (geoMatch != null) {
                val parts = JSONArray().put(JSONObject(geoMatch.toString()))
                if (any(groups, addressKeys)) parts.put(matchAny(groups, addressKeys))
                if (presets.isNotEmpty()) parts.put(PresetRules.match(presets))
                return if (parts.length() == 1) parts.getJSONObject(0) else JSONObject().put("type", "logical").put("mode", "or").put("rules", parts)
            }
            if (presets.isEmpty()) return matchAny(groups, addressKeys)
            if (!any(groups,addressKeys)) return PresetRules.match(presets)
            return JSONObject().put("type","logical").put("mode","or").put("rules",JSONArray().put(matchAny(groups,addressKeys)).put(PresetRules.match(presets)))
        }
        val mode = rule.optString("mode", "any"); val target = rule.optString("target", "proxy"); var result = JSONArray()
        when (mode) {
            "in-apps", "except-apps" -> {
                require(addresses && apps) { "Для этого условия нужны и приложения, и домены/IP." }
                val application = matchAny(groups, appKeys); if (mode == "except-apps") application.put("invert", true)
                result.put(JSONObject().put("type", "logical").put("mode", "and").put("rules", JSONArray().put(addressMatch()).put(application)))
            }
            "apps" -> { require(apps) { "В списке нет приложений." }; result.put(matchAny(groups, appKeys)) }
            "addresses" -> { require(addresses) { "В списке нет доменов/IP." }; result.put(addressMatch()) }
            "any" -> { if (addresses) result.put(addressMatch()); if (apps) result.put(matchAny(groups, appKeys)) }
            else -> throw IllegalArgumentException("Неизвестное условие маршрута.")
        }
        require(result.length() > 0) { "Список маршрута пуст." }
        if (rule.optBoolean("invert", false)) {
            require(mode == "addresses" && !apps && target == "proxy") { "Инверсия адресов доступна только для VPN и условия «Домены/IP»." }
            result = JSONArray().put(addressMatch().put("invert", true))
        }
        require(rule.optJSONObject("dns") == null || !(apps || mode in setOf("apps", "in-apps", "except-apps"))) { "Отдельный DNS списка доступен для доменных правил без условия по приложениям." }
        return result
    }
    @JvmStatic fun defaults(): JSONObject = JSONObject().put("version", 1).put("defaultTarget", "proxy").put("globalDns", DnsConfig.defaults())
        .put("excludedApps", JSONArray()).put("vpnApps", JSONArray()).put("rules", JSONArray())
    @JvmStatic fun outsideRussia(text: String): JSONObject = JSONObject().put("id", "outside-ru").put("name", "Всё кроме РФ")
        .put("text", text).put("mode", "addresses").put("target", "proxy").put("invert", true).put("enabled", true).put("builtinPreset", "outside-ru")
    const val COUNTRY_DIRECT = "ru-direct"
    const val COUNTRY_NAME = "РФ напрямую"
    fun russiaDirect(text: String): JSONObject = JSONObject().put("id", COUNTRY_DIRECT).put("name", COUNTRY_NAME)
        .put("text", text).put("mode", "addresses").put("target", "direct").put("invert", false)
        .put("enabled", true).put("builtinPreset", COUNTRY_DIRECT)

    internal fun countryPreset(rule: JSONObject): Boolean =
        rule.optString("builtinPreset") in setOf("outside-ru", COUNTRY_DIRECT)

    /** Apply to an editor draft only. */
    fun russiaDirectDraft(original: JSONObject, countryText: String): JSONObject {
        require(countryText.isNotBlank()) { "Встроенный список РФ пуст." }
        val result=JSONObject(original.toString())
        for(key in listOf("nativeMatch","geoPreset","presetIds","dns"))result.remove(key)
        val preset=russiaDirect(countryText)
        for(key in listOf("name","text","mode","target","invert","enabled","builtinPreset"))result.put(key,preset.get(key))
        matches(result)
        return result
    }
    /** The default catch-all remains after newly added specific lists. */
    fun insert(settings: JSONObject, rule: JSONObject) {
        val previous=settings.getJSONArray("rules");val values=JSONArray();var inserted=false
        repeat(previous.length()) { index -> val old=previous.getJSONObject(index)
            if(!inserted&&countryPreset(old)){values.put(rule);inserted=true};values.put(old)
        }
        if(!inserted)values.put(rule);settings.put("rules",values)
    }
    @JvmStatic @JvmOverloads fun apply(source: JSONObject, settings: JSONObject, tun: Boolean, presetPaths: Map<String, String> = emptyMap(),ipPresetTags:Set<String> = emptySet(),directIpv4Only:Boolean=false,routeServers:List<ServerImport.Server> = emptyList(),nativeBs:Boolean=false,dnsViaProxy:Boolean=false,singBoxPacketExit:Boolean=false): JSONObject =
        applyWithPlan(source,settings,tun,presetPaths,ipPresetTags,directIpv4Only,RouteServerPlan(settings,routeServers,singBoxPacketExit=singBoxPacketExit),nativeBs,dnsViaProxy,ServerBootstrapDns.implicitTags(routeServers))

    internal fun applyWithPlan(source:JSONObject,settings:JSONObject,tun:Boolean,presetPaths:Map<String,String>,
                               ipPresetTags:Set<String>,directIpv4Only:Boolean,plan:RouteServerPlan,nativeBs:Boolean=false,dnsViaProxy:Boolean=false,implicitBootstrapTags:Set<String>):JSONObject {
        require(!plan.hasChainedRoutes||tun&&!nativeBs) {RouteServerPlan.CHAIN_SCOPE}
        AppDestinationTimeout.requireSupported(settings, tun && !nativeBs)
        val appTimeouts = AppDestinationTimeout.active(settings)
        val config = plan.append(source); val route = config.getJSONObject("route"); val proxy = plan.defaultOutbound ?: settings.optJSONObject(RoutingConnectionBinding.DEFAULT)?.let{RouteServerPlan.outbound(it,route.getString("final"))}?:route.getString("final")
        val appDns=DnsConfig.appOwned(config)
        if(dnsViaProxy) StrictProxyDns.prepare(config,settings)
        PresetRules.attach(config,settings,presetPaths)
        KaringRuleSets.attach(config,settings,presetPaths)
        val outputs = config.getJSONArray("outbounds")
        var direct = (0 until outputs.length()).map { outputs.getJSONObject(it) }.firstOrNull { it.optString("type") == "direct" && !it.optString("tag").startsWith("mcrf-loopback") }?.getString("tag")
        if (direct == null) {
            direct = "mcrf-direct"; val tags = hashSetOf<String>()
            listOf("outbounds", "endpoints").forEach { key -> config.optJSONArray(key)?.let { list -> repeat(list.length()) { tags.add(list.getJSONObject(it).getString("tag")) } } }
            while (direct in tags) direct += "-1"
            outputs.put(JSONObject().put("type", "direct").put("tag", direct))
        }
        val directTag = direct
        val original = route.optJSONArray("rules") ?: JSONArray(); val ordered = JSONArray(); var sniff = false; var dnsHijack = false
        if (dnsViaProxy) {
            // A profile's conditional sniff/hijack rules cannot guarantee DNS interception.
            ordered.put(JSONObject().put("action", "hijack-dns").put("port", 53))
            ordered.put(JSONObject().put("action", "sniff"))
            if (!nativeBs) ordered.put(defaultDnsHijack(nativeBs))
        }
        repeat(original.length()) { i -> val item = original.getJSONObject(i)
            if (essential(item)) { ordered.put(JSONObject(item.toString())); sniff = sniff || item.optString("action") == "sniff"; dnsHijack = dnsHijack || item.optString("action") == "hijack-dns" }
        }
        if (!dnsViaProxy && !sniff) ordered.put(JSONObject().put("action", "sniff"))
        if (!dnsViaProxy && !dnsHijack) ordered.put(defaultDnsHijack(nativeBs))
        val appScope=RoutingAppPolicies.systemScope(settings)
        val forcedServerRules=mutableListOf<JSONObject>()
        val forcedRuleIndex=ordered.length()
        appScope.forced.takeIf {it.isNotEmpty()}?.let { effective ->
                require(tun) { "Приложения «только VPN» требуют системного VPN." }
                effective.forEach(::validatePackage)
                ordered.put(JSONObject().put("package_name",JSONArray(effective)).put("action","route").put("outbound",proxy))
        }
        var dns = config.optJSONObject("dns"); val dnsRules = JSONArray(); val rules = GeoDataConfig.orderedRules(settings)
        val happPolicies=java.util.IdentityHashMap<JSONObject,HappRouteDomainPolicy.Policy>()
        repeat(rules.length()) { i ->
            val rule = rules.getJSONObject(i)
            if (!rule.optBoolean("enabled", true)||AppDestinationTimeout.selected(rule)||RoutingDefaultsRussianAppsPolicy.systemRule(rule)||
                tun&&rule.getString("id") in appScope.projected) return@repeat
            val groups = parse(rule.getString("text"))
            require(tun || (groups.getValue("package_name").isEmpty()&&rule.optJSONObject("nativeMatch")?.let {RemoteRoutingImports.hasAppConditions(it)}!=true)) { "Маршруты по приложениям работают только с системным VPN." }
            val target = rule.optString("target", "proxy"); val compiled = matches(rule)
            val happPolicy=HappRouteDomainPolicy.rule(rule)
            val ruleProxy=RouteServerPlan.outbound(rule,proxy)
            repeat(compiled.length()) { j -> val match = compiled.getJSONObject(j); match.put("action", if (target == "block") "reject" else "route")
                if(target=="block")for(key in listOf("reject_method","no_drop"))if(rule.has(key))match.put(key,rule.get(key))
                if (target != "block") match.put("outbound", target(target, ruleProxy, directTag)); ordered.put(match)
                if(happPolicy!=null)happPolicies[match]=happPolicy
                if(target=="proxy"&&appScope.forced.isNotEmpty()&&(rule.has(RouteServerPlan.KEY)||rule.has(RouteServerPlan.POOL))){
                    val serverMatch=JSONObject(match.toString()).apply {remove("action");remove("outbound")}
                    val packages=JSONObject().put("package_name",JSONArray(appScope.forced))
                    forcedServerRules+=JSONObject().put("type","logical").put("mode","and")
                        .put("rules",JSONArray().put(packages).put(serverMatch)).put("action","route").put("outbound",ruleProxy)
                }
            }
            rule.optJSONObject("dns")?.takeIf { target != "block" }?.let { dnsSettings ->
                val dnsMatch=listDnsMatch(rule,groups,ipPresetTags)?:return@let
                val currentDns = dns ?: JSONObject().put("servers", JSONArray().put(JSONObject().put("type", "local").put("tag", "bootstrap"))).put("final", "bootstrap").also { config.put("dns", it); dns = it }
                val servers = currentDns.getJSONArray("servers")
                val bootstrap = (0 until servers.length()).map { servers.getJSONObject(it) }.firstOrNull { it.optString("type") == "local" }?.getString("tag")
                    ?: uniqueTag(servers, "mcrf-bootstrap").also { servers.put(JSONObject().put("type", "local").put("tag", it)) }
                val tag = uniqueTag(servers, "dns-list-${rule.getString("id")}"); val server = if(dnsViaProxy&&target=="proxy")
                    StrictProxyDns.server(config,dnsSettings,settings.getJSONObject("globalDns"),tag,bootstrap,ruleProxy,nativeBs)
                else DnsConfig.build(dnsSettings,tag,bootstrap)
                if (!dnsViaProxy&&target == "proxy") DnsConfig.applyDetour(server,config,ruleProxy)
                servers.put(server)
                dnsRules.put(dnsMatch.put("action","route").put("server",tag))
            }
        }
        val sourceMode=settings.optString(ServerRoutingComposition.MODE,"mcrf_first")
        val sourceRules=(0 until original.length()).map(original::getJSONObject).filterNot(::essential)
        if(sourceMode!="mcrf"){
            if(sourceMode in setOf("server","server_first")){
                val combined=JSONArray();var inserted=false
                repeat(ordered.length()){i->val row=ordered.getJSONObject(i)
                    if(!inserted&&!essential(row)){sourceRules.forEach {combined.put(JSONObject(it.toString()))};inserted=true};combined.put(row)}
                if(!inserted)sourceRules.forEach {combined.put(JSONObject(it.toString()))}
                while(ordered.length()>0)ordered.remove(ordered.length()-1)
                repeat(combined.length()){ordered.put(combined.getJSONObject(it))}
            }else sourceRules.forEach {ordered.put(JSONObject(it.toString()))}
        }
        val defaultTarget = settings.optString("defaultTarget", "proxy")
        val boundProxy=settings.optJSONObject(RoutingConnectionBinding.DEFAULT)?.let{RouteServerPlan.outbound(it,proxy)}?:proxy
        AppDestinationTimeout.appendDirectRest(ordered,appTimeouts,directTag)
        if(sourceMode in setOf("server","server_first")&&CsqttRoutingPrecedence.hasSourceRules(source))route.put("final",source.getJSONObject("route").getString("final"))
        else if (defaultTarget == "block") { ordered.put(JSONObject().put("action", "reject")); route.put("final", directTag) } else route.put("final", target(defaultTarget, boundProxy, directTag))
        route.put("rules",if(forcedServerRules.isEmpty())ordered else JSONArray().also {prioritized->
            repeat(ordered.length()){index->
                if(index==forcedRuleIndex)forcedServerRules.forEach {prioritized.put(it)}
                prioritized.put(ordered.getJSONObject(index))
            }
        })
        if (dnsRules.length() > 0) { dns?.optJSONArray("rules")?.let { old -> repeat(old.length()) { dnsRules.put(JSONObject(old.getJSONObject(it).toString())) } }; dns!!.put("rules", dnsRules) }
        val explicit=settings.getJSONArray("excludedApps")
        require(tun||explicit.length()==0) { "Исключения приложений работают только с системным VPN." }
        val excluded=if(tun)appScope.direct else emptySet()
        if(excluded.isNotEmpty()){
            excluded.forEach(::validatePackage)
            val inbounds=config.getJSONArray("inbounds")
            repeat(inbounds.length()){
                val inbound=inbounds.getJSONObject(it)
                if(inbound.getString("type")!="tun")return@repeat
                val included=inbound.optJSONArray("include_package")
                if(included!=null&&included.length()>0&&settings.optString("appMode","all")!="include"){
                    val effective=(0 until included.length()).map(included::getString).filterNot(excluded::contains)
                    require(effective.isNotEmpty()) {"После исключений в списке VPN должно остаться хотя бы одно приложение."}
                    inbound.put("include_package",JSONArray(effective))
                }else{
                    val inherited=inbound.optJSONArray("exclude_package")
                    val previous=if(inherited==null)emptyList() else (0 until inherited.length()).map(inherited::getString)
                    inbound.put("exclude_package",JSONArray((previous+excluded).distinct()))
                }
            }
        }
        val engineSettings=if(appScope.ru.isEmpty()&&appScope.projected.isEmpty())settings
            else RoutingAppPolicies.runtimeState(settings,tun,appScope)
        val explicitHapp=happPolicies.isNotEmpty()||HappRouteDomainPolicy.saved(GeoDataConfig.value(settings))!=null
        val deferredDns=AdvancedDnsConfig.apply(config,engineSettings,proxy,directTag,tun,ipPresetTags,directIpv4Only,
            implicitBootstrapTags,deferRouteResolve=explicitHapp,dnsViaProxy=dnsViaProxy)
        GeoDataConfig.attach(config, settings, presetPaths, proxy, directTag)
        RemoteRoutingConfig.apply(config, settings, proxy, directTag)
        RoutingDefaults.applyAppMode(config, settings, tun,appScope.ru)
        // Resolve once at the actual first destination-IP condition, after Geo
        // lists have been inserted. A rule_set can contain IPs without a literal
        // ip_cidr key; domain-only lists must keep their earlier DNS-free priority.
        val geoSelectors=GeoDataConfig.value(settings).getJSONArray("selectors")
        val ipSets=ipPresetTags+ImportedRuleProviders.ipTags(GeoDataConfig.value(settings))+(0 until geoSelectors.length()).filter {geoSelectors.getJSONObject(it).optString("kind")=="geoip"}.map {"mcrf-geo-$it"}
        val resolvedRules=HappRouteDomainPolicy.resolve(route.getJSONArray("rules"),happPolicies,deferredDns,::essential) {
            destinationIpMatch(it,ipSets)
        }
        route.put("rules",resolvedRules)
        if(dnsViaProxy)StrictProxyDns.applyRouting(config,engineSettings,proxy,nativeBs)
        if(directIpv4Only&&appDns)DirectDnsFamily.earlyReject(config,engineSettings)?.let {guard->
            // The native BS block verdict denies these flows before TUN TCP acceptance.
            // A synthetic reply is specific to the primary backend.
            if(nativeBs)guard.remove("method")
            val guarded=JSONArray();var added=false
            repeat(resolvedRules.length()){i->val rule=resolvedRules.getJSONObject(i)
                if(!added&&rule.optString("action")=="sniff"){guarded.put(guard);added=true};guarded.put(rule)
            }
            if(added)route.put("rules",guarded)
        }
        AppDestinationTimeout.apply(config, appTimeouts, ipPresetTags)
        return config
    }
    internal fun defaultDnsHijack(nativeBs:Boolean)=JSONObject().put("action","hijack-dns").apply {
        if(nativeBs)put("port",53)else put("protocol","dns")
    }
    private fun essential(item: JSONObject) = item.optString("action", "") in setOf("sniff", "hijack-dns") || item.optString("outbound", "").startsWith("mcrf-loopback")
    private fun destinationIpMatch(match:JSONObject,ipSets:Set<String>):Boolean {
        if(match.has("ip_cidr")||match.has("ip_is_private"))return true
        match.optJSONArray("rule_set")?.let {tags->if((0 until tags.length()).any {tags.optString(it) in ipSets})return true}
        if(match.opt("rule_set") is String&&match.getString("rule_set") in ipSets)return true
        val children=match.optJSONArray("rules")?:return false
        return (0 until children.length()).any {children.optJSONObject(it)?.let {child->destinationIpMatch(child,ipSets)}==true}
    }
    private fun target(target: String, proxy: String, direct: String): String = when (target) { "proxy" -> proxy; "direct" -> direct; else -> throw IllegalArgumentException("Неизвестный выход маршрута.") }
    private fun uniqueTag(servers: JSONArray, prefix: String): String {
        val tags = (0 until servers.length()).mapTo(hashSetOf()) { servers.getJSONObject(it).getString("tag") }; var tag = prefix
        while (tag in tags) tag += "-1"; return tag
    }
}
