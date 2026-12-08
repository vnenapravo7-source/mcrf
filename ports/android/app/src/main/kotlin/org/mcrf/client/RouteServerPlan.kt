package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject

/** One dispatcher/TUN, multiple explicitly selected saved SERVER profiles.
 * No per-rule engine choice, automatic fallback, preference or catalogue write. */
internal class RouteServerPlan(
    settings: JSONObject,
    catalogue: List<ServerImport.Server>,
    private val carrierEntry: CarrierEntry? = null,
    private val nativeExitId: String? = null,
    private val xrayPrimary: Boolean = false,
    private val singBoxPacketExit: Boolean = false,
    private val xrayPacketExit: Boolean = false,
) {
    internal class CarrierEntry(tag: String, port: Int, username: String? = null, password: String? = null) {
        val tag: String = tag
        private val expected = JSONObject().put("type", "socks").put("server", "127.0.0.1")
            .put("version", "5").put("server_port", port).put("tag", tag)
            .put("inet4_bind_address", "127.0.0.1").put("inet6_bind_address", "::1").apply {
                put("username", username)
                put("password", password)
            }

        init {
            require(tag.matches(Regex("node-[0-9a-f]{16}")))
            require(if (port == 1) username == null && password == null else
                port in 1024..65535 && !username.isNullOrBlank() && !password.isNullOrBlank())
        }

        fun matches(node: JSONObject): Boolean = equivalent(
            JSONObject(node.toString()).apply { remove("domain_resolver") }, expected,
        )
    }
    private val ruleSources=GeoDataConfig.orderedRules(settings).let {rules->(0 until rules.length()).map {rules.getJSONObject(it)}}+listOfNotNull(settings.optJSONObject(RoutingConnectionBinding.DEFAULT))
    private val defaultExit = defaultExitId(settings)
    val defaultOutbound: String? get() = defaultExit?.let { if (it == nativeExitId) tag(it) else viaTag(it) }
    private val chained=ruleSources.filter {it.optBoolean("enabled",true)&&it.optBoolean(VIA_CURRENT)}
        .flatMap(::ids).toSet() + listOfNotNull(defaultExit?.takeUnless { it == nativeExitId })
    private val separatelyAssigned=ruleSources.filter {it.optBoolean("enabled",true)&&!it.optBoolean(VIA_CURRENT)}
        .flatMap(::ids).toSet()+settings.optJSONObject(RoutingConnectionBinding.DEFAULT)?.let(::ids).orEmpty()
    private val standalone=separatelyAssigned + listOfNotNull(nativeExitId)
    private val chainUpstreams=if(chained.isEmpty())emptyList() else catalogue.filter {
        chainEligible(it,xrayPrimary)||singBoxPacketExit&&!xrayPrimary&&wireGuardExitEligible(it)
    }.map(::copy)
    private val bound=RoutingConnectionBinding.enabled(settings)&&settings.has(RoutingConnectionBinding.RUNTIME)
    private data class Pool(val ids:List<String>,val interval:Int,val tolerance:Int,val tag:String,val managed:Boolean)
    private val pools=ruleSources.let {rules->rules
        .filter {it.optBoolean("enabled",true)&&it.has(POOL)}.map {Pool(ids(it).sorted(),interval(it),tolerance(it),outbound(it,""),bound||it.has(AUTO))}.distinct()}
    private val supervised=settings.has(RoutingConnectionBinding.RUNTIME)
    private val poolInitial=if(supervised)pools.filter {it.managed}.associateWith{RoutingConnectionBinding.initial(settings,it.ids,it.tag)}else emptyMap()
    private val fixed=ruleSources.let {rules->rules
        .filter {it.optBoolean("enabled",true)&&it.has(KEY)}.map {it.getString(KEY)}.toSet()}
    fun poolOnly(id:String)=id !in fixed&&pools.any {id in it.ids}
    private val captured:List<ServerImport.Server>
    val entries:List<ServerImport.Server> get()=java.util.Collections.unmodifiableList(captured.map {copy(it)})
    val requiresProtocolDispatcher:Boolean get()=captured.any {it.carrier==null}
    init {
        require(nativeExitId == null || nativeExitId == defaultExit && !hasChainedRule(settings) && nativeExitId !in separatelyAssigned) { CHAIN_SCOPE }
        val ids=activeIds(settings)
        require(chained.isEmpty()||!RoutingConnectionBinding.enabled(settings)) {
            "Выход через текущий VPN требует ручных назначений серверов в правилах."
        }
        val available=catalogue.filter {it.id in ids}.groupBy {it.id}
        captured=ids.map {id->
            val entry=available[id]?.singleOrNull()
                ?:throw IllegalArgumentException("Сервер правила удалён или изменён. Выберите его заново в правиле маршрутизации.")
            require(selectable(entry)||bound&&RoutingConnectionBinding.eligible(entry,entry.whitelists)) {"Сервер «${entry.name}» нельзя использовать отдельно в правиле: нужен одиночный профиль без собственной конфигурации маршрутов."}
            require(id !in chained||chainEligible(entry,xrayPrimary)||usesCorePacketExit(entry)) {CHAIN_SCOPE}
            require(id != nativeExitId || entry.endpoint == null || wireGuardExitEligible(entry)) { CHAIN_SCOPE }
            copy(entry)
        }
        require(captured.count {it.carrier!=null}<=8) {"В правилах допускается до 8 дополнительных транспортов одновременно."}
    }
    val hasChainedRoutes:Boolean get()=chained.isNotEmpty()
    private fun usesCorePacketExit(entry:ServerImport.Server)=entry.id==defaultExit&&entry.id!=nativeExitId&&
        entry.id !in separatelyAssigned&&(if(xrayPrimary)xrayPacketExit&&xrayPrimaryWireGuardExitEligible(entry)
        else singBoxPacketExit&&wireGuardExitEligible(entry))

    fun append(source:JSONObject):JSONObject {
        val config=JSONObject(source.toString())
        if(captured.isEmpty())return config
        val outputs=config.getJSONArray("outbounds")
        val endpoints=config.optJSONArray("endpoints")?:JSONArray()
        val tags=linkedSetOf<String>()
        for(nodes in listOf(outputs,endpoints))repeat(nodes.length()){i->
            require(tags.add(nodes.getJSONObject(i).getString("tag"))) {"Теги выходов маршрутизации повторяются."}
        }
        val upstream=if(chained.isEmpty())null else chainUpstream(source,chainUpstreams,carrierEntry,xrayPrimary,
            singBoxPacketExit&&!xrayPrimary&&defaultExit!=null&&chained==setOf(defaultExit))
        captured.forEach {entry->
            if(entry.id in chained) {
                val first=requireNotNull(upstream)
                val entryTag=first.getString("tag")
                require(entryTag!=ServerImport.tag(entry)) {"Текущий VPN и выход правила должны быть разными серверами."}
                val chainTag=viaTag(entry.id)
                require(tags.add(chainTag)) {"Тег выхода через текущий VPN занят исходным профилем."}
                if(usesCorePacketExit(entry)) {
                    endpoints.put(coreWireGuardExit(entry,first,carrierEntry!=null))
                }else {
                    val egress=requireNotNull(entry.outbound)
                    require(!sameChainPeer(first,egress.getString("server"),egress.getInt("server_port"))||
                        usesUdpTransport(first)!=usesUdpTransport(egress)) {
                        "Серверы входа и выхода используют один адрес, порт и транспорт TCP/UDP."
                    }
                    requireChainTransport(first, egress, carrierEntry != null)
                    outputs.put(chainNode(egress, chainTag).put("detour", entryTag))
                }
            }
            if(entry.id !in standalone)return@forEach
            val tag=tag(entry.id);require(tags.add(tag)) {"Тег сервера правила занят исходным профилем."}
            val namedPacketExit=entry.id==nativeExitId&&wireGuardExitEligible(entry)
            val node=if(entry.carrier!=null||namedPacketExit)JSONObject().put("type","socks").put("server","127.0.0.1")
                .put("server_port",1).put("version","5").put("username",java.util.UUID.randomUUID().toString())
                .put("password",java.util.UUID.randomUUID().toString())
                else JSONObject(requireNotNull(entry.outbound?:entry.endpoint).toString())
            node.optJSONObject("transport")?.let(ServerLinkOptions::normalizeHttpUpgradeHost)
            node.put("tag",tag)
            if(entry.endpoint!=null&&entry.carrier==null&&!namedPacketExit)endpoints.put(node)else outputs.put(node)
        }
        pools.forEach {pool->
            val ids=pool.ids
            val tag=pool.tag;require(tags.add(tag)) {"Тег группы серверов правила занят исходным профилем."}
            outputs.put(if(supervised&&poolInitial.containsKey(pool))JSONObject().put("type","selector").put("tag",tag).put("outbounds",JSONArray(ids.map{RouteServerPlan.tag(it)})).put("default",RouteServerPlan.tag(poolInitial.getValue(pool))).put("interrupt_exist_connections",false)
                else JSONObject().put("type","urltest").put("tag",tag).put("outbounds",JSONArray(ids.map {RouteServerPlan.tag(it)}))
                    .put("url","https://www.gstatic.com/generate_204").put("interval",if(pool.interval==60)"1m"else"${pool.interval}s").put("tolerance",pool.tolerance).put("interrupt_exist_connections",false))
        }
        if(endpoints.length()>0)config.put("endpoints",endpoints)
        return config
    }
    fun chainedTag(id:String):String? = if(id in chained)viaTag(id) else null

    fun requireChainedTopology(config:JSONObject,mainTag:String,xrayEntry:JSONObject?=null) {
        if(chained.isEmpty())return
        val outputs=config.getJSONArray("outbounds")
        val nodes=(0 until outputs.length()).map(outputs::getJSONObject)
        val endpoints=config.optJSONArray("endpoints")?:JSONArray()
        val main=nodes.singleOrNull {it.optString("tag")==mainTag}?:
            (0 until endpoints.length()).map(endpoints::getJSONObject).singleOrNull {it.optString("tag")==mainTag}
        val wgInput=singBoxPacketExit&&!xrayPrimary&&defaultExit!=null&&chained==setOf(defaultExit)&&
            main?.let(::cleanWireGuardEntry)==true
        require(main!=null&&(chainOutbound(main,false,xrayPrimary)||wgInput)&&carrierEntry?.matches(main)!=false) {CHAIN_SCOPE}
        require(xrayEntry==null||carrierEntry==null&&equivalent(main,xrayEntry)) {CHAIN_SCOPE}
        for(id in chained){
            val stored=captured.single {it.id==id}
            if(usesCorePacketExit(stored)) {
                val actual=(0 until endpoints.length()).map(endpoints::getJSONObject).single {it.optString("tag")==viaTag(id)}
                require(nodes.none {it.optString("tag")==viaTag(id)}&&
                    equivalent(actual,coreWireGuardExit(stored,main,carrierEntry!=null))) {CHAIN_SCOPE}
                continue
            }
            val exit=nodes.singleOrNull {it.optString("tag")==viaTag(id)}
            val expected=stored.outbound
            require(exit!=null&&exit.optString("type")==expected?.optString("type")&&
                chainOutbound(exit,true,xrayPrimary)&&exit.optString("detour")==mainTag) {CHAIN_SCOPE}
            requireChainTransport(main, exit, carrierEntry != null||xrayEntry != null)
        }
    }

    override fun toString()="RouteServerPlan(servers=${captured.size})"
    companion object {
        const val KEY="serverId"
        const val POOL="serverIds"
        const val AUTO="serverAuto"
        const val VIA_CURRENT="serverViaCurrent"
        const val DEFAULT_EXIT = "separateVpnExit"
        const val CHAIN_SCOPE = "Сервер выхода требует системный VPN и совместимую связку серверов входа и выхода."
        const val WIREGUARD_CHAIN_UNSUPPORTED = "Сервер выхода через текущий VPN пока не поддерживает подключение WG/AWG."
        private const val CHAIN_TAG_PREFIX="mcrf-route-via-"
        private val quicChainTypes = setOf("hysteria", "hysteria2", "tuic")
        private val tcpChainTypes = setOf("trojan", "vless", "vmess", "shadowsocks", "socks", "http", "anytls", "ssh")
        private val nativeChainTransports = setOf("ws", "grpc", "http", "httpupgrade", "quic")
        private val xrayChainTransports = setOf("ws", "grpc", "xhttp")

        private fun chainOutbound(node: JSONObject, detoured: Boolean, xrayPrimary: Boolean): Boolean {
            val type = node.optString("type")
            val transport = node.optJSONObject("transport")
            return (type in tcpChainTypes || type in quicChainTypes) && node.has("detour") == detoured &&
                (!node.has("transport") || if(xrayPrimary) type=="vless" && transport?.optString("type") in xrayChainTransports
                    else type in setOf("trojan", "vless", "vmess") && transport?.optString("type") in nativeChainTransports) &&
                !node.has("plugin") &&
                node.optString("network") in setOf("", "tcp", "udp") && node.optString("server").isNotBlank() &&
                node.optInt("server_port") in 1..65535 && !node.has("server_ports")
        }

        private fun requireChainTransport(entry: JSONObject, exit: JSONObject, carrier: Boolean) {
            val requiresUdp = usesUdpTransport(exit)
            require(supportsChainTransport(entry, exit, carrier)) {
                if (requiresUdp) "Выбранному серверу выхода нужен UDP через сервер входа."
                else "Выбранному серверу выхода нужен TCP через сервер входа."
            }
        }

        private fun supportsChainTransport(entry: JSONObject, exit: JSONObject, carrier: Boolean): Boolean =
            if (usesUdpTransport(exit)) !carrier && canRelayUdp(entry) else entry.optString("network") != "udp"

        internal fun usesUdpTransport(node: JSONObject): Boolean = node.optString("type") in quicChainTypes || node.optString("type")=="wireguard" ||
            node.optJSONObject("transport")?.optString("type") == "quic"

        private fun chainNode(node: JSONObject, tag: String): JSONObject = JSONObject(node.toString()).apply {
            put("tag", tag)
            optJSONObject("transport")?.let(ServerLinkOptions::normalizeHttpUpgradeHost)
        }

        fun chainEligible(entry:ServerImport.Server):Boolean = chainEligible(entry,false)

        fun singBoxDefaultExitEligible(entry:ServerImport.Server?, exit:ServerImport.Server):Boolean {
            if(!chainEligible(exit))return false
            val outbound=requireNotNull(exit.outbound)
            if(entry?.carrier!=null)return !usesUdpTransport(outbound)
            val first=entry?.outbound?:return true
            return supportsChainTransport(first,outbound,false)
        }

        fun xrayPrimaryChainEligible(entry:ServerImport.Server):Boolean =
            chainEligible(entry,true)&&entry.outbound?.let(ClientXrayPrimaryProjection::supportsChainPeer)==true

        fun xrayNativeXhttpEligible(entry:ServerImport.Server):Boolean =
            entry.outbound?.let {it.optString("type")=="vless"&&it.optJSONObject("transport")?.optString("type")=="xhttp"}==true&&
                chainEligible(entry,true)

        fun wireGuardExitEligible(entry:ServerImport.Server):Boolean =
            !entry.whitelists&&WgAddonPolicy.isWireGuard(entry.protocol)&&entry.endpoint!=null&&selectable(entry)

        fun singBoxWireGuardEntryEligible(entry:ServerImport.Server):Boolean = chainEligible(entry)&&
            entry.outbound?.let(::canRelayUdp)==true

        fun xrayPrimaryWireGuardExitEligible(entry:ServerImport.Server):Boolean = wireGuardExitEligible(entry)&&
            entry.endpoint?.let(ClientXrayPrimaryProjection::supportsWireGuardEndpoint)==true

        /** The per-engine preflight still verifies the actual installed module and selected routes. */
        fun primaryBackupChainEligible(entry:ServerImport.Server,exit:ServerImport.Server):Boolean {
            if(entry.id==exit.id||!xrayPrimaryChainEligible(entry))return false
            if(xrayPrimaryChainEligible(exit))return true
            val outbound=entry.outbound?:return false
            return outbound.optString("type")=="vless"&&singBoxWireGuardEntryEligible(entry)&&
                (xrayPrimaryWireGuardExitEligible(exit)||ClientXrayPrimaryRuntime.awgExitEligible(exit))&&
                (exit.port!=443||outbound.optString("flow")!="xtls-rprx-vision")
        }

        private fun canRelayUdp(node:JSONObject):Boolean = node.optString("network")!="tcp"&&
            node.optString("type") !in setOf("http","ssh")&&
            (node.optString("type")!="socks"||node.optString("version","5")=="5")

        private fun cleanWireGuardEntry(node:JSONObject)=node.optString("type")=="wireguard"&&
            !node.has("detour")&&!node.optBoolean("system")&&node.optInt("listen_port")==0&&
            node.optJSONArray("peers")?.length()==1

        private fun sameChainPeer(first:JSONObject,host:String,port:Int):Boolean {
            val peer=if(first.optString("type")=="wireguard")first.getJSONArray("peers").getJSONObject(0)else first
            val address=if(peer===first)peer.getString("server")else peer.getString("address")
            val firstPort=if(peer===first)peer.getInt("server_port")else peer.getInt("port")
            return firstPort==port&&(address.trimEnd('.').equals(host.trimEnd('.'),true)||RouteRules.literal(address)?.let {it==RouteRules.literal(host)}==true)
        }

        private fun coreWireGuardExit(entry:ServerImport.Server,first:JSONObject,carrier:Boolean):JSONObject {
            require(!carrier&&canRelayUdp(first)) {"Выбранному серверу выхода WG/AWG нужен UDP через сервер входа."}
            val dial=NativeDefaultExit.wireGuardExitDial(entry)
            require(!usesUdpTransport(first)||!sameChainPeer(first,dial,entry.port)) {
                "Серверы входа и выхода используют один адрес и UDP-порт."
            }
            val node=JSONObject(requireNotNull(entry.endpoint).toString())
            require(!node.has("detour")&&!node.optBoolean("system")&&node.optInt("listen_port")==0) {CHAIN_SCOPE}
            return node.put("tag",viaTag(entry.id)).put("detour",first.getString("tag"))
        }

        private fun chainEligible(entry:ServerImport.Server, xrayPrimary:Boolean):Boolean {
            val node=entry.outbound?:return false
            return !entry.whitelists&&entry.carrier==null&&entry.endpoint==null&&entry.configuration==null&&
                chainOutbound(node,false,xrayPrimary)
        }

        fun defaultExitId(settings: JSONObject): String? {
            if (!settings.has(DEFAULT_EXIT)) return null
            val id = settings.get(DEFAULT_EXIT)
            require(id is String && id.matches(Regex("[0-9a-f]{64}"))) { "Выберите сохранённый сервер выхода." }
            require(!RoutingConnectionBinding.enabled(settings)) { "Сервер выхода доступен без привязки группы маршрутов к VPN." }
            return id
        }

        fun hasChain(settings:JSONObject):Boolean {
            if (defaultExitId(settings) != null) return true
            return hasChainedRule(settings)
        }

        fun hasChainedRule(settings:JSONObject):Boolean {
            val rules=GeoDataConfig.orderedRules(settings)
            return (0 until rules.length()).map(rules::getJSONObject).any {it.optBoolean("enabled",true)&&it.optBoolean(VIA_CURRENT)}
        }

        fun requireNoChain(settings:JSONObject) {
            require(!hasChain(settings)) {CHAIN_SCOPE}
        }
        fun requireNoWireGuardChain(settings:JSONObject) {
            require(!hasChain(settings)) {WIREGUARD_CHAIN_UNSUPPORTED}
        }

        fun usesChainTag(tag:String)=tag.startsWith(CHAIN_TAG_PREFIX)&&
            tag.removePrefix(CHAIN_TAG_PREFIX).matches(Regex("[0-9a-f]{64}"))
        fun viaTag(id:String)=tag(id).replace("mcrf-route-",CHAIN_TAG_PREFIX)

        private fun chainUpstream(source:JSONObject,catalogue:List<ServerImport.Server>,carrier:CarrierEntry?,xrayPrimary:Boolean,
                                  allowWgInput:Boolean):JSONObject {
            val outputs=source.getJSONArray("outbounds")
            val nodes=(0 until outputs.length()).map(outputs::getJSONObject)
            val tag=source.getJSONObject("route").getString("final")
            val main=catalogue.singleOrNull {chainEligible(it,xrayPrimary)&&ServerImport.tag(it)==tag}
            val wg=catalogue.singleOrNull {allowWgInput&&wireGuardExitEligible(it)&&ServerImport.tag(it)==tag}
            val route=source.getJSONObject("route")
            val rules=route.optJSONArray("rules")?:JSONArray()
            require((main!=null||carrier?.tag==tag||wg!=null)&&
                !source.has("mcrf_carrier")&&!source.has("mcrf_bs")&&(0 until rules.length()).all {index->
                    val rule=rules.getJSONObject(index)
                    rule.optString("action") in setOf("sniff","hijack-dns")||
                        rule.optString("outbound").startsWith("mcrf-loopback")
                }) {CHAIN_SCOPE}
            val endpoints=source.optJSONArray("endpoints")?:JSONArray()
            if(wg!=null){
                require(carrier==null&&endpoints.length()==1&&nodes.all {it.optString("type")=="direct"}) {CHAIN_SCOPE}
                val actual=endpoints.getJSONObject(0)
                val baseline=ServerImport.build(listOf(wg),wg.id,false,60,50,"Cloudflare").getJSONArray("endpoints").getJSONObject(0)
                require(cleanWireGuardEntry(actual)&&equivalent(actual,baseline)) {CHAIN_SCOPE}
                return actual
            }
            require(endpoints.length()==0) {CHAIN_SCOPE}
            val actual=nodes.singleOrNull {it.optString("tag")==tag}
            require(actual!=null&&nodes.all {it===actual||it.optString("type")=="direct"}&&
                (carrier?.matches(actual) ?: equivalent(JSONObject(actual.toString()).apply { remove("domain_resolver") },
                    chainNode(requireNotNull(main?.outbound), tag)))) {CHAIN_SCOPE}
            return actual
        }

        private fun equivalent(a:Any,b:Any):Boolean=when {
            a is JSONObject&&b is JSONObject -> a.length()==b.length()&&a.keys().asSequence().all {key->
                b.has(key)&&equivalent(a.get(key),b.get(key))
            }
            a is JSONArray&&b is JSONArray -> a.length()==b.length()&&(0 until a.length()).all {equivalent(a.get(it),b.get(it))}
            else -> a==b
        }
        private fun interval(rule:JSONObject)=rule.optJSONObject(AUTO)?.getInt("interval")?:60
        private fun tolerance(rule:JSONObject)=rule.optJSONObject(AUTO)?.getInt("tolerance")?:0
        fun fastestEntries(entries:List<ServerImport.Server>,bs:Boolean)=entries.filter {
            selectable(it)&&ConnectionSections.belongs(it,bs)&&it.protocol !in AutoSelection.AUTOMATIC_EXCLUDED
        }.distinctBy {it.id}
        private fun copy(entry:ServerImport.Server)=ServerImport.Server(entry.original,entry.name,entry.protocol,entry.host,entry.port,
            entry.outbound?.let {JSONObject(it.toString())},entry.endpoint?.let {JSONObject(it.toString())},
            entry.configuration?.let {JSONObject(it.toString())},entry.carrier?.let {JSONObject(it.toString())},entry.profileDns.toList(),entry.whitelists)
        fun validate(rule:JSONObject) {
            if(rule.has(VIA_CURRENT)) {
                require(rule.get(VIA_CURRENT)==true&&rule.has(KEY)&&!rule.has(POOL)&&!rule.has(AUTO)&&
                    !RoutingDefaultsRussianAppsPolicy.systemRule(rule)) {
                    "Для выхода через текущий VPN выберите один сервер в правиле VPN."
                }
            }
            if(rule.has(AUTO)) {
                require(rule.has(POOL)){"Автовыбор правила требует группу серверов."}
                val settings=rule.getJSONObject(AUTO)
                require(settings.keys().asSequence().all {it in setOf("interval","tolerance","mode","failureOnly","preferred")}){"Некорректные настройки автовыбора правила."}
                require(settings.getInt("interval") in 5..86400&&settings.getInt("tolerance") in 0..10000){"Неверный интервал или отклонение автовыбора правила."}
                require(settings.optString("mode",BsAutoSelectionPolicy.FASTEST) in RouteEditorAuto.modes){"Неизвестный режим автовыбора правила."}
                if(settings.has("failureOnly"))require(settings.get("failureOnly") is Boolean)
                if(settings.has("preferred"))require(settings.getString("preferred") in (0 until rule.getJSONArray(POOL).length()).map {rule.getJSONArray(POOL).getString(it)}){"Предпочтительный сервер отсутствует в правиле."}
            }
            if(!rule.has(KEY)&&!rule.has(POOL))return
            require(!(rule.has(KEY)&&rule.has(POOL))) {"Выберите один сервер или группу, не оба варианта сразу."}
            val values=if(rule.has(POOL))rule.getJSONArray(POOL).let {a->
                require(a.length() in 2..32) {"Группа правила: от 2 до 32 серверов."}
                (0 until a.length()).map {a.get(it)}
            }else listOf(rule.get(KEY))
            require(values.all {it is String&&it.matches(Regex("[0-9a-f]{64}"))}&&values.distinct().size==values.size) {"Некорректные или повторяющиеся серверы правила маршрутизации."}
            require(rule.optString("target","proxy")=="proxy") {"Отдельный сервер выбирается только для выхода VPN / прокси."}
        }
        fun activeIds(settings:JSONObject):List<String> {
            val ids=linkedSetOf<String>();val rules=GeoDataConfig.orderedRules(settings)
            repeat(rules.length()){index->val rule=rules.getJSONObject(index);validate(rule)
                if(rule.optBoolean("enabled",true))ids.addAll(RouteServerPlan.ids(rule))
            }
            settings.optJSONObject(RoutingConnectionBinding.DEFAULT)?.let {
                require(!it.has(VIA_CURRENT)) {CHAIN_SCOPE}
                ids.addAll(RouteServerPlan.ids(it))
            }
            defaultExitId(settings)?.let(ids::add)
            require(ids.size<=32) {"В правилах допускается до 32 разных серверов."}
            return ids.toList()
        }
        fun tag(id:String):String {require(id.matches(Regex("[0-9a-f]{64}")));return "mcrf-route-$id"}
        fun ids(rule:JSONObject):List<String> {
            validate(rule)
            return rule.optJSONArray(POOL)?.let {a->(0 until a.length()).map {a.getString(it)}}
                ?:rule.optString(KEY).takeIf(String::isNotEmpty)?.let(::listOf)?:emptyList()
        }
        internal fun poolTag(ids:List<String>,interval:Int=60,tolerance:Int=0):String {
            require(ids.size in 2..32)
            ids.forEach(::tag)
            val identity=ids.sorted().joinToString(",")+if(interval==60&&tolerance==0)""else"|$interval|$tolerance"
            val hash=java.security.MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8))
                .joinToString(""){"%02x".format(it.toInt() and 255)}
            return "mcrf-route-pool-$hash"
        }
        fun outbound(rule:JSONObject,default:String):String {
            validate(rule)
            if(rule.has(POOL)) {
                val tag=poolTag(ids(rule),interval(rule),tolerance(rule))
                val auto=rule.optJSONObject(AUTO)?:return tag
                val identity=listOf(auto.optString("mode",BsAutoSelectionPolicy.FASTEST),auto.optBoolean("failureOnly",false).toString(),auto.optString("preferred"),if(auto.optString("mode")==AutoSelection.SEQUENTIAL)ids(rule).joinToString(",")else"").joinToString("|")
                val suffix=java.security.MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8)).take(8).joinToString(""){"%02x".format(it.toInt() and 255)}
                return "$tag-$suffix"
            }
            return if(rule.optBoolean(VIA_CURRENT))viaTag(rule.getString(KEY))
                else if(rule.has(KEY))tag(rule.getString(KEY))else default
        }
        fun selectable(entry:ServerImport.Server):Boolean {
            if(entry.protocol=="openflux"||entry.configuration!=null)return false
            // A saved SERVER must be self-contained. A selector/detour could
            // otherwise resolve against an unrelated main-profile tag and send
            // this rule through a different server without the user's choice.
            if(listOf(entry.carrier,entry.outbound,entry.endpoint).count {it!=null}!=1)return false
            entry.outbound?.let {node->
                if(node.optString("type") in setOf("","direct","block","dns","selector","urltest")||node.has("detour"))return false
            }
            entry.endpoint?.let {node->
                // Route endpoints are userspace only: no additional system TUN.
                if(node.optString("type")!="wireguard"||node.optBoolean("system")||node.has("detour"))return false
            }
            return true
        }
        fun requireSingleServerCore(settings:JSONObject) {
            require(activeIds(settings).isEmpty()) {"Для отдельных серверов правил нужен установленный внешний диспетчер sing-box. Основной выбор и правила не изменены; для WG/AWG действует заданный приоритет работы через установленный sing-box."}
        }
    }
}
