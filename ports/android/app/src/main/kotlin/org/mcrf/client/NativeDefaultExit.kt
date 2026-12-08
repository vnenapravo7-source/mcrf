package org.mcrf.client

import org.json.JSONObject

/** A named BS router exit whose transport is reached only through the owned entry SOCKS5 listener. */
internal object NativeDefaultExit {
    const val FIELD = "mcrf_chain_entry"
    const val CAPABILITY = "authenticated-entry-chain-v1"
    const val TROJAN_CAPABILITY = "authenticated-entry-chain-trojan-v1"
    const val VMESS_CAPABILITY = "authenticated-entry-chain-vmess-v1"
    const val VLESS_WS_CAPABILITY = "authenticated-entry-chain-vless-ws-v1"
    const val VLESS_GRPC_CAPABILITY = "authenticated-entry-chain-vless-grpc-v1"
    const val VLESS_XHTTP_CAPABILITY = "authenticated-entry-chain-vless-xhttp-v1"

    fun capability(outbound:JSONObject):String? = if(!outbound.has(FIELD))null
        else when(outbound.optString("protocol")) {
            "trojan" -> TROJAN_CAPABILITY
            "vmess" -> VMESS_CAPABILITY
            else -> when(outbound.optJSONObject("streamSettings")?.optString("network")) {
                "ws" -> VLESS_WS_CAPABILITY
                "grpc" -> VLESS_GRPC_CAPABILITY
                "xhttp" -> VLESS_XHTTP_CAPABILITY
                else -> CAPABILITY
            }
        }
    fun missingCapability(capability: String): String {
        val transport=when(capability){
            VLESS_XHTTP_CAPABILITY -> "VLESS/XHTTP"
            VLESS_GRPC_CAPABILITY -> "VLESS/gRPC"
            VLESS_WS_CAPABILITY -> "VLESS/WebSocket"
            TROJAN_CAPABILITY -> "Trojan/TLS"
            VMESS_CAPABILITY -> "VMess/TLS"
            else -> "VLESS/TCP"
        }
        return "Установленный модуль Xray не поддерживает выход $transport через выбранный сервер входа. Обновите модуль Xray."
    }

    class Selection private constructor(private val entry: JSONObject, private val exit: JSONObject) {
        fun requireCurrent(entry: ServerImport.Server, exit: ServerImport.Server) {
            if(!RoutingDefaultsEdits.equivalent(this.entry,profileIdentity(entry))||
                !RoutingDefaultsEdits.equivalent(this.exit,profileIdentity(exit)))
                throw RecoveryChanged("Параметры входа или выхода изменились. Подключитесь заново, чтобы применить изменения.")
        }

        override fun toString() = "NativeDefaultExit.Selection(redacted)"

        companion object {
            fun capture(entry: ServerImport.Server, exit: ServerImport.Server) =
                Selection(profileIdentity(entry), profileIdentity(exit))
        }
    }

    private fun profileIdentity(server: ServerImport.Server): JSONObject = ConnectionEdits.snapshot(server).apply {
        remove("name")
        optJSONObject("carrier")?.remove("name")
        put("id", server.id)
    }

    class RecoveryChanged(message:String):IllegalArgumentException(message)

    /** Captures the presence or absence of an exit independently of engine fallback. */
    class RecoverySelection private constructor(private val exitId:String?,private val entryProfile:JSONObject?,
                                                 private val exitProfile:JSONObject?) {
        fun requireCurrent(routing:JSONObject?,entry:ServerImport.Server?,catalogue:List<ServerImport.Server>) {
            if(routing?.let(RouteServerPlan::defaultExitId)!=exitId)
                throw RecoveryChanged("Сервер выхода изменился после подключения. Подключитесь заново, чтобы применить изменение.")
            if(entryProfile!=null&&(entry==null||!RoutingDefaultsEdits.equivalent(entryProfile,profileIdentity(entry))))
                throw RecoveryChanged("Параметры сервера входа изменились. Подключитесь заново, чтобы применить изменение.")
            if(exitId!=null){
                val exit=catalogue.singleOrNull {it.id==exitId}
                    ?:throw RecoveryChanged("Сохранённый сервер выхода удалён. Выберите выход и подключитесь заново.")
                if(!RoutingDefaultsEdits.equivalent(requireNotNull(exitProfile),profileIdentity(exit)))
                    throw RecoveryChanged("Параметры сервера выхода изменились. Подключитесь заново, чтобы применить изменение.")
            }
        }

        companion object {
            fun capture(routing:JSONObject?,entry:ServerImport.Server?,catalogue:List<ServerImport.Server>):RecoverySelection {
                val exitId=routing?.let(RouteServerPlan::defaultExitId)
                val exitProfile=exitId?.let {id->
                    val exit=requireNotNull(catalogue.singleOrNull {it.id==id}) {"Сервер выхода удалён."}
                    profileIdentity(exit)
                }
                return RecoverySelection(exitId,entry?.let(::profileIdentity),exitProfile)
            }
        }
    }

    /** A reserve core may only start with the routes and servers its preflight checked. */
    class BackupRoutes(routing:JSONObject,entry:ServerImport.Server,catalogue:List<ServerImport.Server>) {
        private val checkedRouting=JSONObject(routing.toString())
        private val servers=RecoverySelection.capture(checkedRouting,entry,catalogue)

        fun requireCurrent(routing:JSONObject?,entry:ServerImport.Server?,catalogue:List<ServerImport.Server>) {
            servers.requireCurrent(routing,entry,catalogue)
            if(routing==null||!RoutingDefaultsEdits.equivalent(checkedRouting,routing))
                throw RecoveryChanged("Маршруты изменились во время проверки запасного движка. Подключитесь заново.")
        }
    }
    const val UNSUPPORTED = "Автономный сервер выхода требует совместимый вход и одиночный VLESS, Trojan или VMess через TCP/TLS с IP-адресом. Для VLESS также доступны WebSocket, gRPC и XHTTP через TLS."

    fun xhttpEligible(exit: ServerImport.Server): Boolean {
        val outbound=exit.outbound ?: return false
        val transport=outbound.optJSONObject("transport") ?: return false
        if(!RouteServerPlan.xrayNativeXhttpEligible(exit))return false
        val tls=outbound.optJSONObject("tls") ?: return false
        val address=RouteRules.literal(outbound.optString("server")) ?: return false
        return tls.optBoolean("enabled")&&!tls.optBoolean("insecure")&&!tls.has("reality")&&
            !outbound.has("flow")&&!address.isLoopbackAddress&&!address.isAnyLocalAddress&&!address.isMulticastAddress&&
            xhttpOptionsSupported(transport,tls)
    }

    private fun xhttpOptionsSupported(transport:JSONObject,tls:JSONObject):Boolean {
        val path=transport.optString("path")
        val host=transport.optString("host")
        val alpn=tls.optJSONArray("alpn")
        return transport.keys().asSequence().all {it in setOf("type","host","path","mode")} &&
            path.length in 1..512 && path.startsWith('/') && !path.startsWith("//") && path.none {it=='?'||it=='#'} &&
            runCatching {java.net.URI(path).rawPath==path}.getOrDefault(false) &&
            (host.isEmpty() || runCatching { java.net.URI("https://$host").let {
                it.host!=null&&it.rawAuthority==host&&it.rawUserInfo==null
            }}.getOrDefault(false)) &&
            transport.optString("mode") in setOf("","auto","packet-up","stream-up","stream-one") &&
            (!tls.has("alpn") || alpn?.length()==1 && alpn.optString(0) in setOf("h2","http/1.1"))
    }

    fun requireScope(settings: JSONObject, vpn: Boolean, entryId: String): String {
        val id = requireNotNull(RouteServerPlan.defaultExitId(settings)) { UNSUPPORTED }
        val rules = GeoDataConfig.orderedRules(settings)
        require(vpn && id != entryId && !settings.has(RoutingConnectionBinding.DEFAULT) &&
            (0 until rules.length()).none {
                val rule = rules.getJSONObject(it)
                rule.optBoolean("enabled",true) && RouteServerPlan.ids(rule).isNotEmpty()
            }) { UNSUPPORTED }
        return id
    }

    private fun outbound(exit: ServerImport.Server, tuning: CoreTuningSettings): JSONObject {
        val xhttp=xhttpEligible(exit)
        require(RouteServerPlan.chainEligible(exit)||xhttp) { UNSUPPORTED }
        val outbound = requireNotNull(exit.outbound)
        val address = RouteRules.literal(outbound.optString("server"))
        val tls = outbound.optJSONObject("tls")
        val protocol=outbound.optString("type")
        val transport=outbound.optJSONObject("transport")
        val vlessTransport=xhttp || protocol=="vless" && transport?.optString("type") in setOf("ws","grpc")
        require(protocol in setOf("vless","trojan","vmess") && (!outbound.has("transport") || vlessTransport) &&
            !outbound.has("flow") && tls?.optBoolean("enabled") == true && !tls.optBoolean("insecure") &&
            !tls.has("reality") && tls.optString("server_name").isNotBlank() &&
            address != null && !address.isLoopbackAddress && !address.isAnyLocalAddress && !address.isMulticastAddress) { UNSUPPORTED }
        if(transport?.optString("type")=="grpc") {
            val grpcTls=requireNotNull(tls)
            val alpn=grpcTls.optJSONArray("alpn")
            require(transport.optString("service_name").matches(Regex("[A-Za-z0-9_.-]{1,128}")) &&
                (!grpcTls.has("alpn") || alpn?.length()==1 && alpn.optString(0)=="h2")) { "Выход gRPC требует имя сервиса и HTTP/2." }
        }
        require(tuning.certificateStore == "system" && !tuning.insecure && !tuning.fragmentDefault && !tuning.muxDefault) { UNSUPPORTED }
        val tuned=CoreTuningConfig.applyWorkerTransportDefaults(outbound,tuning)
        return when(protocol) {
            "trojan" -> XrayConfig.trojanChain(tuned)
            "vmess" -> XrayConfig.vmessChain(tuned)
            else -> XrayConfig.fromSingBox(tuned)
        }
    }

    fun preflight(exit: ServerImport.Server, entry: ServerImport.Server? = null) {
        if(RouteServerPlan.wireGuardExitEligible(exit)) {
            wireGuardExitDial(exit,entry)
            return
        }
        requireDistinct(exit,entry)
        outbound(exit,CoreTuningSettings())
    }

    fun wireGuardExitDial(exit:ServerImport.Server,entry:ServerImport.Server?=null):String {
        requireDistinct(exit,entry)
        require(RouteServerPlan.wireGuardExitEligible(exit)) { RouteServerPlan.CHAIN_SCOPE }
        val address=RouteRules.literal(exit.host)
        require(address!=null&&!address.isLoopbackAddress&&!address.isAnyLocalAddress&&!address.isMulticastAddress&&
            !address.isLinkLocalAddress) { "Для выходного WG/AWG нужен числовой адрес сервера, доступный через вход." }
        val dial=requireNotNull(address.hostAddress)
        val profile=WireGuardProfile.fromEndpoint(requireNotNull(exit.endpoint),exit.name,exit.profileDns)
        CompactWireGuardPlan.prepare(profile,dial)
        return dial
    }

    fun distinctPeers(entry:ServerImport.Server,exit:ServerImport.Server):Boolean {
        if(entry.id==exit.id)return false
        if(entry.port!=exit.port)return true
        val entryAddress=RouteRules.literal(entry.host)
        val exitAddress=RouteRules.literal(exit.host)
        return if(entryAddress!=null && exitAddress!=null)entryAddress!=exitAddress
            else !entry.host.trimEnd('.').equals(exit.host.trimEnd('.'),ignoreCase=true)
    }

    private fun requireDistinct(exit:ServerImport.Server,entry:ServerImport.Server?) {
        require(entry==null||distinctPeers(entry,exit)) {
            "Серверы входа и выхода должны иметь разные адреса или порты."
        }
    }

    fun request(exit: ServerImport.Server, entry: BsNativeRoutingSnapshot.Egress, tuning: CoreTuningSettings,
                optional: OptionalCoreSettings): OptionalCoreConfig.Request {
        require(exit.id != entry.serverId && !optional.customFragmentDefault &&
            !optional.mixedCaseSniDefault && !optional.xrayMuxDefault) { UNSUPPORTED }
        return OptionalCoreConfig.Request("xray", outbound(exit,tuning).put(FIELD, entry.asXrayChainEntry()))
    }
}
