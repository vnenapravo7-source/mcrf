package org.mcrf.client

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.mcrf.engine.spi.v1.Engine

/** Converts only source and policy combinations whose meaning the standalone module preserves. */
internal object ClientXrayPrimaryRuntime {
    data class AndroidAppScope(val selected:List<String>,val direct:List<String>)

    fun supportsRoutingPolicy(routing:JSONObject, context:Context?=null):Boolean {
        if(hasConnectionBinding(routing))return false
        val captured=RoutingAppPolicies.runtimeState(RoutingGroups.runtime(routing),true)
        return runCatching {effectiveAddressRules(captured,presetReader(context));appScopeFromEffectiveRouting(captured)}.isSuccess
    }

    private fun hasConnectionBinding(routing:JSONObject):Boolean =
        RoutingConnectionBinding.enabled(routing)||routing.has(RoutingConnectionBinding.DEFAULT)

    internal fun presetReader(context:Context?):((String,Int)->ByteArray)? = context?.let {
        {id,maximum->PresetAssets.readForXray(it,id,maximum)}
    }

    private fun effectiveAddressRules(captured:JSONObject, readPreset:((String,Int)->ByteArray)?):JSONArray {
        require(captured.optString("defaultTarget","proxy")=="proxy"&&AppDestinationTimeout.active(captured).isEmpty()) {
            "Xray требует маршрут остального трафика через прокси и не поддерживает подмену ответов по приложениям."
        }
        return ClientXrayAddressRoutes.compile(GeoDataConfig.orderedRules(captured),readPreset)
    }

    fun androidAppScope(routing:JSONObject):AndroidAppScope =
        appScopeFromEffectiveRouting(RoutingAppPolicies.runtimeState(RoutingGroups.runtime(routing),true))

    fun captureAndroidAppScope(context:Context,routing:JSONObject):VpnOwnerIsolation.Scope {
        val apps=androidAppScope(routing)
        val host=context.packageName
        val includes=if(apps.selected.isEmpty())emptyList() else (apps.selected+host).distinct()
        val packageManager=context.packageManager
        val scope=VpnOwnerIsolation.capture(false,includes,apps.direct,{name->
            try {packageManager.getApplicationInfo(name,0).uid}
            catch(_:android.content.pm.PackageManager.NameNotFoundException){null}
        },{emptyList()})
        require(host !in apps.direct&&context.applicationInfo.uid !in scope.excluded.values) {
            "Уберите MCRF или приложение с его UID из списка напрямую для проверки VPN."
        }
        if(scope.includeOnly){
            require(apps.selected.any(scope.included::containsKey)) {"Ни одно из выбранных приложений VPN не установлено."}
            require(scope.included.values.none(scope.excluded.values::contains)) {
                "Приложения из списков VPN и «Напрямую» используют общий Android UID."
            }
            require(scope.included.values.distinct().all {uid->
                val aliases=packageManager.getPackagesForUid(uid)
                aliases!=null&&aliases.isNotEmpty()&&aliases.all {scope.included[it]==uid}
            }) {"Добавьте в список VPN все приложения с общим Android UID или уберите их из списка."}
        }
        return scope
    }

    private fun appScopeFromEffectiveRouting(routing:JSONObject):AndroidAppScope {
        fun packages(key:String):List<String> {
            val saved=routing.optJSONArray(key)?:return emptyList()
            return (0 until saved.length()).map {saved.getString(it).also(RouteRules::validatePackage)}.distinct()
        }
        val direct=packages("excludedApps")
        val selected=packages("vpnApps")
        return when(routing.optString("appMode","all")){
            "all"->{
                require(selected.none(direct.toSet()::contains)) {"Одно приложение указано и в VPN, и в списке напрямую."}
                AndroidAppScope(emptyList(),direct)
            }
            "include"->{
                val denied=direct.toSet()
                val allowed=selected.filterNot(denied::contains)
                require(allowed.isNotEmpty()) {"Выберите хотя бы одно приложение VPN без прямого исключения."}
                AndroidAppScope(allowed,direct)
            }
            else->throw IllegalArgumentException("Неизвестный режим приложений VPN.")
        }
    }

    fun prepare(context: Context, source: JSONObject?, routing: JSONObject, vpn: Boolean,
                ownerIsolation: Boolean, port:Int?=null, capturedCatalogue:List<ServerImport.Server>?=null): ClientXrayPrimaryProjection.Prepared? {
        val store=ClientTunStore(context)
        val tun=store.load()
        val catalogue=if(source!=null && RouteServerPlan.defaultExitId(routing)!=null)
            capturedCatalogue?:Connections(context).apply {load()}.entries() else emptyList()
        return prepareSnapshot(source,routing,vpn,ownerIsolation,tun,ClientBehaviorStore.load(context),
            OptionalCoreStore(context).load(),CoreTuningStore(context).load(),
            if(tun.mixedEnabled)store.auth()else null,port?:tun.mixedPort,catalogue,presetReader(context))
            .also {if(it!=null)captureAndroidAppScope(context,routing)}
    }

    fun prepareSnapshot(source:JSONObject?, routing:JSONObject, vpn:Boolean, ownerIsolation:Boolean,
                        tun:ClientTunSettings, behavior:ClientBehaviorSettings, extras:OptionalCoreSettings,
                        tuning:CoreTuningSettings, proxyAuth:JSONObject?=null,
                        port:Int=tun.mixedPort, catalogue:List<ServerImport.Server> = emptyList(),
                        readPreset:((String,Int)->ByteArray)?=null): ClientXrayPrimaryProjection.Prepared? {
        require(vpn && !ownerIsolation) { "Xray поддерживает VPN без изоляции по владельцу приложения." }
        require(!hasConnectionBinding(routing)) {"Отключите привязку групп к подключениям для основного Xray."}
        require(tun.ipv6 && tun.address4 == ClientTunSettings.DEFAULT_ADDRESS4 &&
            tun.address6 == ClientTunSettings.DEFAULT_ADDRESS6 && !tun.bypassPrivate && !tun.bypassDirectIps &&
            !tun.httpProxy && !tun.shareLan && tun.dnsPort == 0 &&
            tun.customListeners().isEmpty() && !tun.ipv4Compatibility) {
            "Xray требует полнотуннельный VPN с IPv4 и IPv6. Доступен только стандартный прокси на 127.0.0.1."
        }
        val captured = RoutingAppPolicies.runtimeState(RoutingGroups.runtime(routing), true)
        val fullProfile=XrayFullProfile.wrapper(source)
        val providerFull=fullProfile?.optString("routing_mode")=="server"
        val addressRules=if(providerFull)JSONArray()else effectiveAddressRules(captured,readPreset)
        appScopeFromEffectiveRouting(captured)
        require(!extras.xrayVlessDefault && !extras.xrayMuxDefault && !extras.customFragmentDefault &&
            !extras.mixedCaseSniDefault && RoutingDefaultsEdits.equivalent(tuning.json(), CoreTuningSettings().json())) {
            "Текущие параметры TLS, MUX или настройки движка недоступны для основного Xray."
        }
        // Choosing an installed module before adding a connection only checks
        // module identity. The real profile and its DNS are checked at start.
        if(source==null)return null
        if(providerFull){
            require(RouteServerPlan.defaultExitId(captured)==null){"Полный профиль Xray выбирается отдельно от цепочки серверов."}
            val auth=if(tun.mixedEnabled)LocalProxyConfig.validate(requireNotNull(proxyAuth))else null
            return ClientXrayPrimaryProjection.prepareFull(requireNotNull(fullProfile),tun.mtu,listOf(XrayFullProfile.DNS_TARGET),null,JSONArray(),auth,port)
        }
        val advanced = AdvancedDnsConfig.value(captured)
        val fakeIp=advanced.optBoolean("enabled")&&advanced.optBoolean("fakeIp")
        val fakeIpv6=fakeIp&&advanced.optBoolean("fakeNoAAAA",true).not()
        if(advanced.optBoolean("enabled")){
            val supported=AdvancedDnsConfig.defaults().put("enabled",true).put("fakeIp",true).put("fakeNoAAAA",!fakeIpv6)
            require(fakeIp&&RoutingDefaultsEdits.equivalent(advanced,supported)) {
                "Основной Xray поддерживает FakeIP со стандартными параметрами расширенного DNS."
            }
        }
        val globalDns=captured.optJSONObject("globalDns") ?: DnsConfig.defaults()
        // All application traffic uses one outbound. System DNS remains an
        // underlay resolver only. Use the same remote default as StrictProxyDns.
        val proxyDns=if(behavior.dnsViaProxy&&globalDns.optString("provider")=="Системный")DnsConfig.defaults() else globalDns
        val dns = DnsConfig.build(proxyDns, "dns", "bootstrap")
        val dnsHost=RouteRules.literal(dns.optString("server"))
        val dohUrl=if(dns.optString("type")=="https"&&dnsHost is java.net.Inet4Address) {
            val name=dns.getJSONObject("tls").getString("server_name")
            val portPart=if(dns.getInt("server_port")==443)"" else ":${dns.getInt("server_port")}"
            val path=dns.getString("path")
            java.net.URI("https://$name$portPart$path").also {
                require(it.host.equals(name,true)&&it.rawPath==path&&it.rawQuery==null&&it.rawFragment==null) {
                    "Проверьте HTTPS-адрес DNS (DoH)."
                }
            }.toASCIIString()
        }else null
        val udpDns=dns.optString("type")=="udp"&&dns.optInt("server_port")==53&&dnsHost!=null
        require(dohUrl!=null||udpDns) {
            "Основной Xray поддерживает HTTPS DNS с указанным IPv4 или UDP DNS с числовым адресом и портом 53."
        }
        require(!fakeIp||udpDns) {"Для FakeIP в основном Xray выберите UDP DNS. Настройки DNS не изменены."}
        val auth=if(tun.mixedEnabled){
            require(port in 1024..65535) {"Порт локального прокси должен быть от 1024 до 65535."}
            LocalProxyConfig.validate(requireNotNull(proxyAuth) {"Нет настроек авторизации локального прокси."})
        }else null
        if(fullProfile!=null){
            require(!fakeIp&&RouteServerPlan.defaultExitId(captured)==null){"Для полного профиля Xray с правилами MCRF отключите FakeIP и цепочку серверов."}
            val prepared=ClientXrayPrimaryProjection.prepareFull(fullProfile,tun.mtu,listOf(dns.getString("server")),dohUrl,addressRules,auth,port)
            if(prepared.requiresBootstrap)ServerBootstrapPolicy.capture(captured).independentEndpoint()
            return prepared
        }
        val unsupported = "Xray поддерживает совместимые VLESS, Trojan TCP/TLS и VMess AEAD TCP/TLS. Для выхода WG/AWG нужен вход VLESS."
        require(source.keys().asSequence().all { it in setOf("outbounds", "route", "log", "dns") }) { unsupported }
        val route = source.getJSONObject("route")
        val routeRules = if(route.has("rules"))route.getJSONArray("rules")else JSONArray()
        val exitId=RouteServerPlan.defaultExitId(captured)
        val awgExit=exitId?.let {id->catalogue.singleOrNull {it.id==id}?.let(::awgExitPlan)}
        require(awgExit==null||!fakeIp) {"Для выхода AWG через Xray выключите FakeIP."}
        val targets:JSONArray
        val finalTag:String
        if(exitId==null||awgExit!=null) {
            targets=source.getJSONArray("outbounds")
            finalTag=route.getString("final")
        } else {
            val exit=requireNotNull(catalogue.singleOrNull {it.id==exitId}) {unsupported}
            val packetExit=RouteServerPlan.xrayPrimaryWireGuardExitEligible(exit)
            require(RouteServerPlan.xrayPrimaryChainEligible(exit)||packetExit) { unsupported }
            val chain=RouteServerPlan(captured,catalogue,xrayPrimary=true,xrayPacketExit=packetExit)
            finalTag=requireNotNull(chain.defaultOutbound)
            val chained=chain.append(source)
            targets=chained.getJSONArray("outbounds")
            if(packetExit)targets.put(chained.getJSONArray("endpoints").getJSONObject(0))
            val target=(0 until targets.length()).map(targets::getJSONObject).single {it.optString("tag")==finalTag}
            if(!packetExit&&RouteRules.literal(target.getString("server"))==null && !target.has("domain_resolver")) {
                target.put("domain_resolver",JSONObject().put("server","bootstrap").put("strategy","prefer_ipv4"))
            }
        }
        // Catalogue templates include an unused bare direct output, sniff and DNS hijack.
        // All other imported routes are rejected before entering the worker.
        require(route.keys().asSequence().all { it in setOf("final", "rules", "default_domain_resolver") } &&
            (!route.has("default_domain_resolver") || route.opt("default_domain_resolver") in setOf("chosen",DnsConfig.APP_DNS_TAG)) &&
            (0 until routeRules.length()).all {
                val rule = routeRules.getJSONObject(it)
                RoutingDefaultsEdits.equivalent(rule,JSONObject().put("action","sniff")) ||
                    RoutingDefaultsEdits.equivalent(rule,JSONObject().put("protocol","dns").put("action","hijack-dns"))
            }) { unsupported }
        val sourceDns = if(source.has("dns"))source.getJSONObject("dns")else null
        val sourceDnsExpected=JSONObject().put("final",DnsConfig.APP_DNS_TAG).put("servers",JSONArray()
            .put(DnsConfig.build(globalDns,DnsConfig.APP_DNS_TAG,"bootstrap"))
            .put(JSONObject().put("type","local").put("tag","bootstrap")))
        val sourceDnsGenerated=listOf("Cloudflare","Google","Системный").any {provider->
            val seed=if(provider=="Системный")JSONObject().put("type","local").put("tag","chosen")
            else DnsConfig.build(JSONObject().put("provider",provider).put("protocol","DoH"),"chosen","bootstrap")
            val expected=JSONObject().put("final","chosen").put("servers",JSONArray().put(seed)
                .put(JSONObject().put("type","local").put("tag","bootstrap")))
            RoutingDefaultsEdits.equivalent(sourceDns,expected)
        }
        require(sourceDns == null || sourceDnsGenerated || RoutingDefaultsEdits.equivalent(sourceDns,sourceDnsExpected)) {
            "DNS профиля не поддерживается Xray."
        }
        val outputs = JSONArray()
        repeat(targets.length()) { index ->
            val outbound = targets.getJSONObject(index)
            if (!RoutingDefaultsEdits.equivalent(outbound,JSONObject().put("type","direct").put("tag","direct"))) outputs.put(outbound)
        }
        // This is a deliberate single-peer conversion, never a fallback after TLS validation.
        val peers=(0 until outputs.length()).map(outputs::getJSONObject).filterNot {outbound->
            outbound.optString("type") in setOf("direct","block")&&
                outbound.keys().asSequence().toSet()==setOf("type","tag")&&outbound.optString("tag").isNotBlank()
        }
        val plain=peers.singleOrNull()?.takeIf {it.optString("type")=="vless"&&
            (!it.has("tls")||it.optJSONObject("tls")?.opt("enabled")==false)}
        if(plain!=null) {
            require(!fakeIp&&exitId==null&&awgExit==null) {"Для VLESS без TLS в основном Xray отключите FakeIP и цепочку серверов."}
            require(peers.size==1&&plain.optString("tag")==finalTag) {unsupported}
            val peer=JSONObject(plain.toString())
            if(peer.has("tls")) {
                require(RoutingDefaultsEdits.equivalent(peer.getJSONObject("tls"),JSONObject().put("enabled",false))) {unsupported}
                peer.remove("tls")
            }
            if(peer.has("domain_resolver")) {
                require(RoutingDefaultsEdits.equivalent(peer.getJSONObject("domain_resolver"),
                    JSONObject().put("server","bootstrap").put("strategy","prefer_ipv4"))) {unsupported}
                peer.remove("domain_resolver")
            }
            val id=peer.getString("uuid")
            require(java.util.UUID.fromString(id).toString().equals(id,true)) {unsupported}
            val config=XrayFullProfile.standaloneOutbound(XrayConfig.fromSingBox(peer))
            val prepared=ClientXrayPrimaryProjection.prepareFull(requireNotNull(XrayFullProfile.wrapper(config)),tun.mtu,
                listOf(dns.getString("server")),dohUrl,addressRules,auth,port)
            if(prepared.requiresBootstrap)ServerBootstrapPolicy.capture(captured).independentEndpoint()
            return prepared
        }
        val dnsMode=if(fakeIp)"fakeip" else "passthrough"
        val input = JSONObject().put("type","tun").put("stack","gvisor")
            .put("address", JSONArray(listOf("10.89.0.2/32","fd00:89::2/128"))).put("mtu",tun.mtu)
            .put("auto_route",true).put("strict_route",true)
            .put("route_address",JSONArray(listOf("0.0.0.0/0","::/0"))).put("dns_mode",dnsMode)
        val inbounds=JSONArray().put(input)
        if(auth!=null)inbounds.put(JSONObject().put("type","mixed").put("listen","127.0.0.1").put("port",port).put("auth",auth))
        val dnsPlan=JSONObject().put("mode",dnsMode).put("outbound",finalTag)
            .put("servers",JSONArray().put(dns.getString("server")))
        if(fakeIp)dnsPlan.put("fakeIpv6",fakeIpv6)
        dohUrl?.let {dnsPlan.put("dohUrl",it)}
        val resolved = JSONObject().put("mode","vpn").put("inbounds",inbounds).put("outbounds",outputs)
            .put("route",JSONObject().put("final",finalTag).put("rules",addressRules))
            .put("dns",dnsPlan)
        val prepared=ClientXrayPrimaryProjection.prepare(resolved, ownerIsolation,allowHostnames=true)
            .let {if(awgExit==null)it else it.withAwgExit(awgExit)}
        if(prepared.requiresBootstrap)ServerBootstrapPolicy.capture(captured).independentEndpoint()
        return prepared
    }

    fun preflight(context: Context, prepared: ClientXrayPrimaryProjection.Prepared?) {
        val pin = ClientXrayPrimaryReceipt.installedPin(context)
        prepared?.let {requireModuleFeatures(context,it)}
        ClientPrimaryWorker.connectXray(context, System.nanoTime().coerceAtLeast(1), pin, null) {}.use { worker ->
            if (prepared != null) verify(worker, prepared.forValidation())
        }
    }

    private fun metadata(context:Context)=context.packageManager.getApplicationInfo(
        ClientXrayPrimaryIdentity.PACKAGE,android.content.pm.PackageManager.GET_META_DATA).metaData

    fun wireGuardExitHint(context:Context)=runCatching {
        metadata(context)?.getString(ClientXrayPrimaryIdentity.WG_EXIT_METADATA)==ClientXrayPrimaryIdentity.WG_EXIT_CONTRACT
    }.getOrDefault(false)

    private fun awgExitPlan(entry:ServerImport.Server):ClientXrayPrimaryProjection.AwgExit? {
        if(!RouteServerPlan.wireGuardExitEligible(entry))return null
        val profile=runCatching {
            val endpoint=requireNotNull(entry.endpoint)
            WireGuardProfile.fromEndpoint(endpoint,entry.name,entry.profileDns)
        }.getOrNull()?:return null
        if(profile.version==WireGuardProfile.Version.WG)return null
        val address=NativeDefaultExit.wireGuardExitDial(entry)
        val peer=profile.fields().entries.single {it.key.equals("Endpoint",true)}.value
        return ClientXrayPrimaryProjection.AwgExit(entry,address,peer.substringAfterLast(':').toInt())
    }

    fun awgExitEligible(entry:ServerImport.Server):Boolean=runCatching {awgExitPlan(entry)!=null}.getOrDefault(false)

    fun awgExitHint(context:Context)=runCatching {
        metadata(context)?.getString(ClientXrayPrimaryIdentity.AWG_EXIT_METADATA)==ClientXrayPrimaryIdentity.AWG_EXIT_CONTRACT&&
            WgAddonPolicy.flowHint(context)&&run {OwnedWgChainHop.checkModule(context,relayed=true,verifyPeer=true);true}
    }.getOrDefault(false)

    fun chainProtocolsHint(context:Context):Set<String> {
        val metadata=runCatching {metadata(context)}.getOrNull()
        return buildSet {
            add("vless")
            if(metadata?.getString(ClientXrayPrimaryIdentity.TROJAN_METADATA)==ClientXrayPrimaryIdentity.TROJAN_CONTRACT)add("trojan")
            if(metadata?.getString(ClientXrayPrimaryIdentity.VMESS_METADATA)==ClientXrayPrimaryIdentity.VMESS_CONTRACT)add("vmess")
        }
    }

    fun requireModuleFeatures(context:Context,prepared:ClientXrayPrimaryProjection.Prepared) {
        if(prepared.usesFullProfile&&!XrayFullProfile.moduleReady(context))throw ClientOptionalCoreRequired(ClientXrayPrimaryIdentity.KIND)
        val settings=JSONObject(prepared.settingsJson)
        val usesDoh=settings.has("dohUrl")
        val usesFakeIp=settings.optBoolean("fakeIp")
        val usesAddressRules=settings.has("addressRules")
        if(!usesDoh&&!usesFakeIp&&!usesAddressRules&&!prepared.usesWireGuardExit&&!prepared.usesTrojan&&!prepared.usesVmess&&prepared.awgExit==null)return
        val metadata=metadata(context)
        val routeContract=metadata?.getString(ClientXrayPrimaryIdentity.ADDRESS_RULES_METADATA)
        require(!usesAddressRules||routeContract in setOf(ClientXrayPrimaryIdentity.ADDRESS_RULES_CONTRACT,
            ClientXrayPrimaryIdentity.ADDRESS_RULES_LEGACY_CONTRACT)) {
            "Установленный основной Xray не поддерживает правила по адресам. Обновите пакет Xray-core."
        }
        require(!usesAddressRules||!ClientXrayAddressRoutes.needsNewContract(settings.getJSONArray("addressRules"),usesFakeIp)||
            routeContract==ClientXrayPrimaryIdentity.ADDRESS_RULES_CONTRACT) {
            "Чтобы применить эти правила маршрутизации, обновите пакет Xray-core."
        }
        if(prepared.awgExit!=null){
            require(metadata?.getString(ClientXrayPrimaryIdentity.AWG_EXIT_METADATA)==ClientXrayPrimaryIdentity.AWG_EXIT_CONTRACT) {
                "Установленный основной Xray не поддерживает выход через AWG. Обновите пакет Xray-core."
            }
            OwnedWgChainHop.checkModule(context,relayed=true,verifyPeer=true)
        }
        require(!usesDoh||metadata?.getString(ClientXrayPrimaryIdentity.DOH_METADATA)==ClientXrayPrimaryIdentity.DOH_CONTRACT) {
            "Установленный основной Xray не поддерживает HTTPS DNS. Обновите пакет Xray-core."
        }
        require(!prepared.usesWireGuardExit||
            metadata?.getString(ClientXrayPrimaryIdentity.WG_EXIT_METADATA)==ClientXrayPrimaryIdentity.WG_EXIT_CONTRACT) {
            "Установленный основной Xray не поддерживает выход через WireGuard. Обновите пакет Xray-core."
        }
        require(!prepared.usesTrojan||
            metadata?.getString(ClientXrayPrimaryIdentity.TROJAN_METADATA)==ClientXrayPrimaryIdentity.TROJAN_CONTRACT) {
            "Установленный основной Xray не поддерживает Trojan. Обновите пакет Xray-core."
        }
        require(!prepared.usesVmess||
            metadata?.getString(ClientXrayPrimaryIdentity.VMESS_METADATA)==ClientXrayPrimaryIdentity.VMESS_CONTRACT) {
            "Установленный основной Xray не поддерживает VMess. Обновите пакет Xray-core."
        }
        require(!usesFakeIp||
            metadata?.getString(ClientXrayPrimaryIdentity.FAKEDNS_METADATA)==ClientXrayPrimaryIdentity.FAKEDNS_CONTRACT) {
            "Установленный основной Xray не поддерживает FakeIP. Обновите пакет Xray-core."
        }
    }

    fun verify(worker: ClientPrimaryWorker, prepared: ClientXrayPrimaryProjection.Prepared,
               settingsJson:String=prepared.awgValidationSettings()): ClientXrayPrimaryProjection.TunPlan {
        val validation = worker.validate(prepared.profileJson, settingsJson, Engine.Mode.VPN)
        if(!validation.supported)throw ClientXrayPrimaryProjection.Rejected(validation.code)
        return prepared.verifyTunPlan(JSONObject(worker.tunPlan(prepared.profileJson, settingsJson, Engine.Mode.VPN)))
    }
}
