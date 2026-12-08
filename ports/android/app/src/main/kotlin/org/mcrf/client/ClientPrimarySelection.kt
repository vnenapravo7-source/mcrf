package org.mcrf.client

import android.content.Context
import android.net.VpnService
import org.json.JSONObject
import org.json.JSONArray
import org.mcrf.engine.spi.v1.Engine
import org.mcrf.steerprep.SteerMcrfSnapshotAdapter

/** A missing choice is deliberate. Never fall back to a bundled or another installed core. */
object ClientPrimarySelection {
    const val KEY="primaryCore"
    const val DUAL_CONFIRMED="primaryTrafficChoiceConfirmed"
    const val DNS_MODEL_V2_ACCEPTED="steerDnsModelV2Accepted"
    // Exact uTLS aliases shared with Xray. Versioned fingerprints are not presets.
    private val singBoxFingerprintAliases = mapOf(
        "hellochrome_auto" to "chrome",
        "hellofirefox_auto" to "firefox",
        "hellosafari_auto" to "safari",
        "helloios_auto" to "ios",
        "helloedge_auto" to "edge",
        "hello360_auto" to "360",
        "helloqq_auto" to "qq",
        "helloandroid_11_okhttp" to "android",
    )
    class DnsModelConsentRequired:IllegalArgumentException("Нужно отдельное подтверждение новой модели DNS Steer.")
    /** Off UI. Inspect only the verified installed module's bounded asset;
     * the worker still independently validates the complete immutable input. */
    fun steerContract(context:Context):SteerSnapshotContract {
        require(android.os.Looper.myLooper()!=android.os.Looper.getMainLooper()) {"Проверка движка выполняется в фоне."}
        val installed=EngineUpdatePrimary.installation(context,"steer")
        return java.util.zip.ZipFile(installed.sourceDir).use {zip->
            val entry=requireNotNull(zip.getEntry("assets/steer-capabilities.json")) {"Нет описания возможностей Steer."}
            require(entry.size in 1L..65536L) {"Некорректное описание возможностей Steer."}
            val bytes=zip.getInputStream(entry).use {input->
                val out=java.io.ByteArrayOutputStream();val block=ByteArray(4096)
                while(true){val count=input.read(block);if(count<0)break;require(out.size()+count<=65536);out.write(block,0,count)}
                out.toByteArray()
            }
            SteerSnapshotContract.parse(JSONObject(bytes.toString(Charsets.UTF_8)))
        }
    }
    fun acceptSteerDnsModel(context:Context) {
        require(steerContract(context).model==2) {"Установленная модель Steer изменилась. Повтори выбор движка."}
        check(context.getSharedPreferences("MainActivity",Context.MODE_PRIVATE).edit().putBoolean(DNS_MODEL_V2_ACCEPTED,true).commit())
    }
    /** Package/native verification is deliberately performed off the UI thread. */
    fun needsTrafficChoice(context:Context):Boolean {
        if(context.getSharedPreferences("MainActivity",Context.MODE_PRIVATE).getBoolean(DUAL_CONFIRMED,false))return false
        return listOf("sing-box","steer").all {kind->
            try {EngineUpdatePrimary.installation(context,kind);true}
            catch(_:Exception){false}
        }
    }
    fun selected(context:Context):String? {
        val saved=context.getSharedPreferences("MainActivity",Context.MODE_PRIVATE).all[KEY] as? String
        return saved?.takeIf { id -> ClientPrimaryCorePolicy.Core.values().any { it.id==id } }
    }
    fun requireSelected(context:Context):String = selected(context)
        ?: throw IllegalArgumentException("Сначала выбери и установи основной движок: sing-box, Steer или Xray.")
    /** Explicit human protocol precedence, never persisted as the primary choice. Off UI. */
    fun effectiveWireGuardChoice(context:Context,preferred:String,wireGuard:Boolean):String {
        ClientPrimaryCorePolicy.Core.parse(preferred)
        if(!wireGuard)return preferred
        require(!ClientPrimaryCorePolicy.Core.parse(preferred).isAlternative()) {"Для WG/AWG выберите совместимый основной движок."}
        if(preferred==ClientXrayPrimaryIdentity.KIND) throw IllegalArgumentException("Основной Xray не поддерживает WG/AWG.")
        val present=try {EngineUpdatePrimary.installation(context,"sing-box");true}
            catch(_:android.content.pm.PackageManager.NameNotFoundException){false}
        // A present but invalid sing-box throws above; do not silently try the compact backend.
        return if(WgAddonPolicy.backend(preferred,present,false)==WgAddonPolicy.Backend.SING_BOX)"singbox" else preferred
    }
    fun select(context:Context,choice:String,checkTrafficChoice:Boolean=true) {
        val core=ClientPrimaryCorePolicy.Core.parse(choice)
        EngineUpdatePrimary.installation(context,core.kind)
        val model=if(choice=="steer")steerContract(context).model else 0
        if(model==2&&!context.getSharedPreferences("MainActivity",Context.MODE_PRIVATE).getBoolean(DNS_MODEL_V2_ACCEPTED,false))throw DnsModelConsentRequired()
        val confirmsBoth=checkTrafficChoice&&needsTrafficChoice(context)
        check(context.getSharedPreferences("MainActivity",Context.MODE_PRIVATE).edit().putString(KEY,choice).apply {
            if(choice=="steer"&&model==1)putBoolean("steerIpv4DnsAccepted",true)
            if(confirmsBoth)putBoolean(DUAL_CONFIRMED,true)
        }.commit())
    }
    fun envelope(config:JSONObject,vpn:Boolean,metered:Boolean)=JSONObject().put("schema",1)
        .put("mode",if(vpn)"vpn"else"proxy").put("metered",metered).put("config",JSONObject(config.toString()).apply {
            UdpOverTcpPolicy.validate(this)
            optJSONArray("outbounds")?.let {outbounds->
                for(index in 0 until outbounds.length()){
                    val outbound=outbounds.getJSONObject(index)
                    SingBoxXhttpOptions.normalize(outbound)
                    outbound.optJSONObject("tls")?.optJSONObject("utls")
                        ?.takeIf { it.optBoolean("enabled") }?.let { utls ->
                            singBoxFingerprintAliases[utls.optString("fingerprint")]?.let { utls.put("fingerprint", it) }
                        }
                    // Xray sends ordinary Vision on the wire and uses the
                    // suffix only to allow UDP/443. This sing-box VLESS
                    // implementation already allows UDP/443 with Vision.
                    if(outbound.optString("type")=="vless"&&outbound.optString("flow")=="xtls-rprx-vision-udp443")
                        outbound.put("flow","xtls-rprx-vision")
                }
            }
        }).toString()
    fun steerSnapshot(context:Context,routing:JSONObject,vpn:Boolean,accepted:Boolean?=null,prepareCachedGeo:(()->Boolean)?=null):SteerMcrfSnapshotAdapter.Result {
        RouteServerPlan.requireSingleServerCore(routing)
        val captured=RoutingAppPolicies.runtimeState(RoutingGroups.runtime(routing),vpn)
        AppDestinationTimeout.requireSupported(captured, false)
        require(KaringRuleSets.needed(captured).isEmpty()) { "Встроенные наборы Karing требуют ядра sing-box." }
        // The host has already composed provider/local rules. Steer receives the
        // complete ordered snapshot, not the host's raw-profile merge marker.
        captured.remove(ServerRoutingComposition.MODE)
        val prefs=context.getSharedPreferences("MainActivity",Context.MODE_PRIVATE)
        val additional=JSONArray()
        val contract=steerContract(context)
        if(prefs.getBoolean("automatic",false)&&!contract.independentProbe)additional.put("automatic-selection")
        val extras=OptionalCoreStore(context).load()
        if(extras.xrayVlessDefault||extras.xrayMuxDefault||extras.customFragmentDefault||extras.mixedCaseSniDefault)additional.put("optional-core-defaults")
        require(ImportedRuleProviders.rows(GeoDataConfig.value(captured)).isEmpty()){"Этот профиль Clash / Mihomo использует внешние rule-provider. Выберите sing-box для сохранения всех его условий."}
        val geoPlan=if(contract.model==2)org.mcrf.steerprep.SteerGeoProjection.plan(captured)else null
        geoPlan?.let {
            val issues=SteerMcrfSnapshotAdapter.checkHappRules(it,contract.happAsIs)
            require(issues.isEmpty()) {describeIssues(issues)}
        }
        val store=ClientTunStore(context);val loadedTun=store.load();val tun=SteerTunPlanPolicy.projectDefaults(loadedTun).json()
        // DNS address-family policy is NOT TUN capture/routing policy. Keep the
        // original IPv6 switch/routes even when compatibility is explicitly ON.
        tun.remove("ipv4Compatibility")
        require(!loadedTun.ipv4Compatibility||contract.model!=2||contract.ipv4Compatibility){
            "Установленный Steer не заявляет общую IPv4-совместимость DNS. Настройки не изменены."
        }
        if(contract.model==2){
            if(!prefs.getBoolean(DNS_MODEL_V2_ACCEPTED,false))throw DnsModelConsentRequired()
            require(!tun.getBoolean("ipv6")||contract.ipv6) {"Установленный Steer не заявляет обработку IPv6. Настройки не изменены."}
            require(!tun.getBoolean("mixedEnabled")||contract.authenticatedProxy) {"Установленный Steer не заявляет локальный прокси. Настройки не изменены."}
            val rules=geoPlan?.rules()?:captured.optJSONArray("rules")
            val nativeRules=rules!=null&&(0 until rules.length()).any {index ->rules.getJSONObject(index).let {it.optBoolean("enabled",true)&&it.has("nativeMatch")}}
            require(!nativeRules||contract.nativeAddressRules){"Установленный Steer не заявляет точные адресные правила. Настройки не изменены."}
            var flowRules=false;var nativeOwnerRules=false
            if(rules!=null)for(index in 0 until rules.length()){
                val rule=rules.getJSONObject(index)
                if(rule.optBoolean("enabled",true)&&rule.has("nativeMatch")){
                    val required=org.mcrf.steerprep.json.SteerNativeFlowShape.inspect(rule.getJSONObject("nativeMatch"))
                    flowRules=flowRules||required.flow;nativeOwnerRules=nativeOwnerRules||required.owner
                }
            }
            require(!flowRules||contract.perFlowRules){"Установленный Steer не заявляет правила исходного соединения: адреса, порты и сеть. Настройки не изменены."}
            require(!nativeOwnerRules||contract.perAppRules){"Установленный Steer не заявляет определение исходного приложения. Настройки не изменены."}
            require(!flowRules||!tun.getBoolean("mixedEnabled")||contract.supportsProxyFlow()){
                "Установленный Steer не заявляет проверку исходного клиента и запроса локального прокси для точных правил. Настройки не изменены."
            }
            require(geoPlan?.neededSelectors?.isNotEmpty()!=true||contract.geoRules){"Установленный Steer не заявляет подготовленные геоданные. Настройки не изменены."}
            geoPlan?.let {contract.requireGeoCapacity(it.neededSelectors)}
            val presets=rules!=null&&(0 until rules.length()).any { index -> rules.getJSONObject(index).let {it.optBoolean("enabled",true)&&it.has("presetIds")} }
            require(!presets||contract.presetRules) {"Установленный Steer не заявляет готовые списки SRS. Настройки не изменены."}
            val ruleDns=rules!=null&&(0 until rules.length()).any {index->rules.getJSONObject(index).let {rule->
                rule.optBoolean("enabled",true)&&rule.optString("target")!="block"&&rule.optJSONObject("dns")!=null
            }}
            require(!ruleDns||contract.perRuleDns) {"Установленный Steer не заявляет отдельный DNS правил. Настройки не изменены."}
            val appRules=(captured.optJSONArray("vpnApps")?.length()?:0)>0||rules!=null&&(0 until rules.length()).any {index->rules.getJSONObject(index).let {rule->
                rule.optBoolean("enabled",true)&&rule.optString("mode","any")!="addresses"&&
                    RouteRules.parse(rule.getString("text")).getValue("package_name").isNotEmpty()
            }}
            require(!appRules||contract.perAppRules) {"Установленный Steer не заявляет определение исходного приложения для правил. Настройки не изменены."}
        }
        val snapshot=JSONObject().put("schema",contract.model).put("mode",if(vpn)"vpn"else"proxy")
            .put("routing",steerWireRouting(captured,contract.nativeAddressRules)).put("tun",tun)
            .put("coreTuning",CoreTuningStore(context).load().json()).put("additionalRequiredFeatures",additional)
        if(contract.model==1)snapshot.put("acceptSteerIpv4DnsModel",accepted?:prefs.getBoolean("steerIpv4DnsAccepted",false))
        else {
            snapshot.put("acceptSteerDnsModel",true)
            if(contract.happAsIs)snapshot.put("happAsIs",true)
            snapshot.put("ipv4Compatibility",loadedTun.ipv4Compatibility)
            if(captured.optString("appMode","all")=="include")snapshot.put("hostPackage",context.packageName)
            if(tun.getBoolean("mixedEnabled"))snapshot.put("localProxyAuth",store.auth())
            if(geoPlan!=null&&geoPlan.neededSelectors.isNotEmpty()) {
                if(GeoDataConfig.value(captured).has("cacheNamespace"))SteerGeoPreparation.prepare(context,captured){!Thread.currentThread().isInterrupted}
                val manifest=try {SteerGeoPreparation.capture(context,captured,geoPlan)}catch(error:IllegalStateException) {
                    val current=prepareCachedGeo?:throw error
                    SteerGeoPreparation.prepare(context,captured,current)
                    SteerGeoPreparation.capture(context,captured,geoPlan)
                }
                snapshot.put("geoManifest",manifest)
            }
        }
        return SteerMcrfSnapshotAdapter.convert(snapshot.toString())
    }

    /** The host has already applied country-list ordering. Pass the exact
     * address predicate as one bounded native set on compatible Steer modules. */
    internal fun steerWireRouting(routing:JSONObject,nativeAddressRules:Boolean):JSONObject = JSONObject(routing.toString()).apply {
        val rows = getJSONArray("rules")
        for (index in 0 until rows.length()) {
            val row = rows.getJSONObject(index)
            if (RouteRules.countryPreset(row) && row.optString("mode") == "addresses" && row.optString("text").isNotBlank() &&
                !row.has("presetIds") && !row.has("nativeMatch") && !row.has("geoPreset")) {
                row.remove("builtinPreset")
                if (nativeAddressRules && row.optBoolean("enabled",true) && row.isNull("dns") && !TextGeoRules.hasGeo(row)) {
                    val matches = RouteRules.matches(row)
                    if (matches.length() == 1) {
                        row.put("nativeMatch",matches.getJSONObject(0)).put("text","")
                        row.remove("invert")
                        row.remove("dns")
                    }
                }
            }
        }
    }

    private fun describeIssues(issues:List<SteerMcrfSnapshotAdapter.Issue>):String =
        issues.map {SteerCompatibilityHints.describe(it.code,it.field)}.distinct().take(10).joinToString("\n")
    fun steerFailure(result:SteerMcrfSnapshotAdapter.Result):String = "Steer не поддерживает текущий набор параметров. Ничего не изменено.\n"+
        describeIssues(result.unsupported)
    fun prepared(context:Context,raw:String,vpn:Boolean,port:Int):JSONObject {
        val routing=RoutingStore(context);routing.load();val snapshot=routing.snapshot()
        val catalogue=Connections(context);catalogue.load();val routeServers=catalogue.entries()
        return preparedForRouting(context,raw,vpn,port,snapshot,routeServers)
    }

    internal fun preparedForRouting(context:Context,raw:String,vpn:Boolean,port:Int,snapshot:JSONObject,
                                    routeServers:List<ServerImport.Server>,cancelled:()->Boolean={false}):JSONObject {
        val store=ClientTunStore(context)
        var config=LocalProxyConfig.apply(ProfileConfig.build(raw,vpn,port),store.auth())
        val stopping=java.util.function.BooleanSupplier {cancelled()}
        config=RouteRules.apply(config,snapshot,vpn,PresetAssets.resolve(context,snapshot),PresetAssets.ipRuleSetTags(context,snapshot),DirectDnsNetwork.ipv4Only(context),routeServers,
            dnsViaProxy=ClientBehaviorStore.load(context).dnsViaProxy,singBoxPacketExit=true)
        RouteServerSession.check(context,RouteServerPlan(snapshot,routeServers,singBoxPacketExit=true),stopping)
        val tuning=CoreTuningStore(context).load()
        val plan=OptionalCorePlan(config,OptionalCoreStore(context).load(),tuning)
        val bridges=linkedMapOf<String,JSONObject>()
        plan.preflight(stopping) {entry->
            OptionalCoreProcess.check(context,entry.request,stopping)
            bridges[entry.tag]=OptionalCoreConfig.bridgeOutbound(entry.tag,10900+bridges.size,java.util.UUID.randomUUID().toString(),java.util.UUID.randomUUID().toString(),entry.request.kind)
        }
        return ClientTunConfig.apply(CoreTuningConfig.apply(plan.replace(bridges),tuning),store.load(),store.auth(),port).config
    }
    /** Strict installed-native validation, off UI; backup and editor use the same gate. */
    fun validateNative(context:Context,config:String,vpn:Boolean) {
        require(android.os.Looper.myLooper()!=android.os.Looper.getMainLooper()) {"Проверка движка выполняется в фоне."}
        val choice=effectiveWireGuardChoice(context,requireSelected(context),WgAddonPolicy.usesWireGuard(JSONObject(config)))
        require(ClientPrimaryCorePolicy.Core.acceptsConfigEnvelope(choice)) {"Для Steer нужна проверка полного снимка настроек. Этот формат пока доступен через sing-box."}
        val worker=ClientPrimaryWorker.connect(context,choice,System.nanoTime().coerceAtLeast(1),null)
        try {
            val result=worker.validate("",envelope(JSONObject(config),vpn,ClientBehaviorStore.load(context).metered),if(vpn)Engine.Mode.VPN else Engine.Mode.PROXY)
            require(result.supported) {"Выбранный движок не поддерживает профиль (${result.code}). Исходные настройки сохранены."}
        } finally {worker.close()}
    }
}
