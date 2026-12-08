package org.mcrf.client

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import kotlin.concurrent.thread

internal object PrimaryBackupTrafficDeviceCheck {
    private val testIds=listOf("google-site","cloudflare-site")
    private const val LOSS_REASON="оба контрольных HTTPS-запроса через VPN завершились сетевой ошибкой"

    private data class VlessLab(
        val link: String,
        val exitLink: String?,
        val resolver: String,
        val addresses: Map<String,List<InetAddress>>,
        val origin: InetSocketAddress,
        val trust: SSLContext,
    )

    private fun vlessLab(context: Context, args: Bundle, address: String, port: Int): VlessLab {
        fun requireArgument(name: String, pattern: Regex): String =
            checkNotNull(args.getString(name)).also { check(pattern.matches(it)) { "Invalid lab argument $name" } }
        fun privateAddress(name: String): InetAddress = android.net.InetAddresses.parseNumericAddress(
            checkNotNull(args.getString(name))).also { check(it is java.net.Inet4Address && it.isSiteLocalAddress) }
        val serverName = "peer.owned-vpn.test"
        fun link(prefix: String, peerPort: Int, transport: String, label: String): String {
            val client = UUID.fromString(checkNotNull(args.getString("${prefix}client_id")))
            val key = requireArgument("${prefix}reality_key", Regex("[a-zA-Z0-9_-]{43}"))
            val shortId = requireArgument("${prefix}reality_short_id", Regex("[a-f0-9]{16}"))
            val parameters = when (transport) {
                "tcp" -> "type=tcp"
                "xhttp" -> "type=xhttp&path=%2Fowned-chain&mode=stream-one"
                else -> error("Unknown owned REALITY transport")
            }
            return "vless://$client@$address:$peerPort?security=reality&sni=$serverName&fp=chrome&pbk=$key&sid=$shortId&$parameters#$label"
        }
        val exitLink = args.getString("lab_exit_port")?.let { value ->
            val exitPort = value.toInt()
            check(exitPort in 1024..65535 && exitPort != port)
            link("lab_exit_", exitPort, args.getString("lab_exit_transport", "tcp"), "OwnedRealityExit")
        }
        val entryLink = link("lab_", port, args.getString("lab_entry_transport", "tcp"), "OwnedBackupTraffic")
        val destinations = testIds.map { checkNotNull(ServiceTestCatalog.find(it)).host }
        val addresses = (destinations.zip(listOf(privateAddress("lab_google_ip"), privateAddress("lab_cloudflare_ip"))) +
            ("www.gstatic.com" to privateAddress("lab_startup_ip"))).toMap()
        check(addresses.values.toSet().size == addresses.size) { "Assign a distinct laboratory address to each HTTPS origin" }
        val resolver = checkNotNull(privateAddress("lab_dns_ip").hostAddress)
        val originPort = checkNotNull(args.getString("lab_origin_port")?.toIntOrNull()).also { check(it in 1024..65535) }
        val origin = InetSocketAddress(privateAddress("lab_origin_ip"), originPort)
        val certificateFile = java.io.File(context.cacheDir, "primary-backup-lab-ca.pem")
        val certificate = certificateFile.inputStream().use { CertificateFactory.getInstance("X.509").generateCertificate(it) }
        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setCertificateEntry("owned-lab", certificate)
        }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }
        return VlessLab(entryLink, exitLink, resolver, addresses.mapValues { listOf(it.value) }, origin,
            SSLContext.getInstance("TLS").apply { init(null, trust.trustManagers, null) })
    }

    fun run(context:Context,args:Bundle,report:Bundle,main:(()->Unit)->Unit) {
        check(BuildConfig.ISOLATED_UI_FIXTURE&&VpnService.prepare(context)==null) {
            "The isolated app must already have VPN consent"
        }
        val connectivity=context.getSystemService(ConnectivityManager::class.java)
        fun vpnVisible()=connectivity.allNetworks.any { network ->
            connectivity.getNetworkCapabilities(network)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)==true
        }
        check(!vpnVisible()&&!McrfVpnService.hasActiveSession()&&!McrfVpnService.cleanupPending())
        check(context.getSystemService(PowerManager::class.java).isInteractive) {
            "The device must stay interactive while the idle traffic check runs"
        }
        val physical=checkNotNull(DirectAccessCheck.physical(context,allowSuspended=false))
        // Steer treats numeric loopback upstream links as unusable profiles. The lab host
        // forwards this single private address back to our SOCKS gate through ADB.
        val relayHost=checkNotNull(args.getString("relay_host")) {"Missing private test relay address"}
        val relayAddress=android.net.InetAddresses.parseNumericAddress(relayHost)
        check(relayAddress is java.net.Inet4Address&&relayAddress.isSiteLocalAddress&&relayAddress.hostAddress==relayHost)
        val relayPort=checkNotNull(args.getString("relay_port")?.toIntOrNull()).also {check(it in 1024..65535)}
        val gatePort=checkNotNull(args.getString("gate_port")?.toIntOrNull()).also {check(it in 1024..65535)}
        val lab = if (args.getString("lab_vless") == "true") vlessLab(context, args, relayHost, relayPort) else null
        val standalone = args.getString("lab_standalone") == "true"
        val primary = if (lab == null) "steer" else args.getString("lab_primary") ?: "singbox"
        if (lab != null) check(primary in setOf("singbox", ClientXrayPrimaryIdentity.KIND))
        val twoPeer = lab?.exitLink != null
        check(!twoPeer || primary == ClientXrayPrimaryIdentity.KIND &&
            android.os.Build.HARDWARE in setOf("ranchu", "goldfish") && relayHost == "10.0.2.2") {
            "Owned Xray chain must run on the isolated emulator host"
        }
        val primaryOnly = standalone || twoPeer
        if (standalone) {
            check(lab != null && primary == ClientXrayPrimaryIdentity.KIND)
            val singBoxPackage = EngineUpdatePrimary.contract("sing-box").packageName
            val installed = try {
                context.packageManager.getApplicationInfo(singBoxPackage, 0)
                true
            } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
                false
            }
            check(!installed) { "Standalone Xray requires a fixture without sing-box" }
        }
        val reserve = if (lab == null || primary == ClientXrayPrimaryIdentity.KIND) "singbox" else ClientXrayPrimaryIdentity.KIND
        val primaryCore = ClientPrimaryCorePolicy.Core.parse(primary)
        val reserveCore = ClientPrimaryCorePolicy.Core.parse(reserve)
        val backup = "Пробуем запасной движок · ${reserveCore.label} · $LOSS_REASON"
        EngineUpdatePrimary.installation(context,primaryCore.kind)
        if(!primaryOnly)EngineUpdatePrimary.installation(context,reserveCore.kind)
        val prefs=context.getSharedPreferences("MainActivity",Context.MODE_PRIVATE)
        check(!SafeModeStore(context).enabled()&&!prefs.getBoolean("wantedRunning",false))
        val primaryKeys=setOf(ClientPrimarySelection.KEY,ExperienceModeStore.KEY,PrimaryFallbackPolicy.KEY,PrimaryFallbackPolicy.ORDER_KEY,
            ClientPrimarySelection.DNS_MODEL_V2_ACCEPTED,ClientPrimarySelection.DUAL_CONFIRMED,"steerIpv4DnsAccepted",
            BsDetectionMonitor.KEY,"selected","automatic","catalogueProfile","wantedRunning",
            McrfVpnService.RECOVERY_USER_STOPPED,AppLaunchShortcuts.LAST_VPN_SERVER)
        val savedPrefs=prefs.all.filterKeys {it in primaryKeys}
        val usage=ServerUsage.preferences(context)
        val savedUsage=usage.all.filterKeys {it==ServerUsage.ENABLED}
        val savedFailure=LastConnectionFailure.detail()
        val documents=listOf("profile.enc","routing.enc","preferences.enc","connections.enc")
            .associate { name -> ProfileStore(context,name).let {it to it.read()} }
        val stores=documents.keys.toList()
        val (profile,routing,settings,catalogue)=stores
        val supportedHosts=testIds.map {checkNotNull(ServiceTestCatalog.find(it)).host}+
            listOf("www.gstatic.com","cloudflare-dns.com","1.1.1.1","1.0.0.1")
        val allowed=lab?.addresses ?: supportedHosts.associateWith {physical.getAllByName(it).toList()}
        val diagnosticHosts=testIds.map {checkNotNull(ServiceTestCatalog.find(it)).host}.toSet()
        val marker="primary-backup-traffic-${UUID.randomUUID()}"
        fun observations()=testIds.map {id->
            val bound=checkNotNull(RealServiceProbe.captureSystemVpn(context)) {"Owned system VPN is absent"}
            val target=checkNotNull(ServiceTestCatalog.find(id))
            val budget=DiagnosticCancellation(7_000)
            try {DiagnosticsPipeline(bound).execute(DiagnosticRequest(target,DiagnosticPath.DIRECT),budget)}
            finally {budget.cancel()}
        }
        ScopedSocksGate(physical,allowed,gatePort,diagnosticHosts.takeIf { lab != null },lab?.origin).use { gate ->
            val connection=lab?.link ?: "socks://$relayHost:$relayPort#OwnedBackupTraffic"
            val savedCatalogue=ConnectionCatalogue(documents.getValue(catalogue))
            check(savedCatalogue.add(connection)==1)
            val entry=ServerImport.read(connection).single()
            if(lab==null)check(SteerAutomaticPool.compatible(entry))
            val routes=RouteRules.defaults().put("appMode","include")
                .put("vpnApps",JSONArray(listOf(context.packageName))).put(ServerRoutingComposition.MODE,"mcrf")
            lab?.exitLink?.let { exitLink ->
                check(savedCatalogue.add(exitLink) == 1)
                val exit = ServerImport.read(exitLink).single()
                check(RouteServerPlan.xrayPrimaryChainEligible(entry) && RouteServerPlan.xrayPrimaryChainEligible(exit))
                routes.put(RouteServerPlan.DEFAULT_EXIT, exit.id)
            }
            lab?.let { routes.put("globalDns", DnsConfig.defaults().put("provider","Свой").put("protocol","UDP").put("custom",it.resolver)) }
            val behavior=ClientBehaviorSettings().withRecovery(false)
                .copy(dnsViaProxy=lab!=null,killSwitchBeta=false,resetOnWake=false,resetOnNetworkChange=false)
            val settingsJson=JSONObject(documents.getValue(settings).ifBlank {"{}"}).apply {
                remove(ConditionProfiles.KEY)
                remove(ClientTunSettings.KEY)
                put(ClientBehaviorSettings.KEY,behavior.json())
            }
            val template=ServerImport.build(listOf(entry),entry.id,false,60,50,"Cloudflare")
            DnsConfig.applyGenerated(template,routes.getJSONObject("globalDns"))
            var started=false
            val originalHttps = lab?.let { HttpsURLConnection.getDefaultSSLSocketFactory() }
            var fixtureTls: AutoCloseable? = null
            try {
                lab?.let {
                    val factory = it.trust.socketFactory
                    fixtureTls = RealServiceProbe.installOwnedVpnFixtureTls(context, factory)
                    HttpsURLConnection.setDefaultSSLSocketFactory(factory)
                }
                ProfileStore.withoutHistory {
                    profile.write(template.toString())
                    routing.write(routes.toString())
                    settings.write(settingsJson.toString())
                    catalogue.write(savedCatalogue.serialize())
                }
                if(primary=="steer"&&ClientPrimarySelection.steerContract(context).model==2)ClientPrimarySelection.acceptSteerDnsModel(context)
                ClientPrimarySelection.select(context,primary,checkTrafficChoice=lab==null)
                check(prefs.edit().putString(ExperienceModeStore.KEY,ExperienceMode.EXPERT.id).putString("selected",entry.id)
                    .putBoolean("automatic",false).putBoolean("catalogueProfile",true)
                    .putString(PrimaryFallbackPolicy.ORDER_KEY,when {
                        primaryOnly -> PrimaryFallbackPolicy.NO_RESERVE
                        lab==null -> "xray-primary,singbox"
                        else -> reserve
                    })
                    .putBoolean(BsDetectionMonitor.KEY,false).putBoolean(PrimaryFallbackPolicy.KEY,false).commit())
                check(usage.edit().putBoolean(ServerUsage.ENABLED,false).commit())
                LastConnectionFailure.clear()
                ClientEvents.record(context,"Fixture",marker)
                started=true
                main {
                    context.startForegroundService(Intent(context,McrfVpnService::class.java)
                        .setAction(McrfVpnService.START).putExtra("tun",true).putExtra("applyRoutes",true)
                        .putExtra(McrfVpnService.MANUAL_VPN,true))
                }
                val readyStatus=if(primary=="singbox")"VPN подключён" else "VPN подключён · ${primaryCore.label}"
                await(35_000,"${primaryCore.label} did not establish the fixture VPN") {
                    (McrfVpnService.status.startsWith(readyStatus)&&
                        McrfVpnService.selectedId==entry.id&&RealServiceProbe.captureSystemVpn(context)!=null) ||
                        LastConnectionFailure.detail()!=null
                }
                check(LastConnectionFailure.detail()==null&&McrfVpnService.status.startsWith(readyStatus)) {
                    "Initial ${primaryCore.label} startup failed: ${ClientEvents.redact(LastConnectionFailure.detail()).take(160)} · ${gate.counters()}"
                }
                fun vpnLink():Pair<Long,String> {
                    val network=requireNotNull(connectivity.activeNetwork)
                    check(connectivity.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)==true)
                    val interfaceName=requireNotNull(connectivity.getLinkProperties(network)?.interfaceName)
                    return network.networkHandle to interfaceName
                }
                val originalLink=vpnLink()
                val originalSession=requireNotNull(McrfVpnService.liveConnectionSession())
                val before=observations()
                report.putString("before",before.joinToString(" | ",transform=TrafficStartupDiagnostics::diagnosticEvidence))
                check((if(lab==null)before.any {it.state==DiagnosticState.AVAILABLE} else before.all {it.state==DiagnosticState.AVAILABLE})&&gate.forwarded.get()>0) {
                    "Healthy ${primaryCore.label} VPN HTTPS and relay egress were not confirmed · ${gate.counters()}"
                }
                // Give the normal startup check enough time to finish on the healthy relay.
                await(17_000,"Healthy startup probe did not finish") {
                    "Итог проверки сайтов: системный VPN передал HTTPS-запрос" in afterMarker(context,marker)
                }
                if(primaryOnly) {
                    check(McrfVpnService.liveConnectionSession() == originalSession && vpnLink() == originalLink)
                    check("Пробуем запасной движок" !in afterMarker(context,marker))
                    report.putString("result", if (twoPeer)
                        "PASS: native Xray owns the VPN and both HTTPS origins replied through the configured default exit"
                        else "PASS: native Xray owns the VPN and both owned HTTPS origins replied without sing-box")
                    return
                }
                if(args.getString("verify_steer_live_tcp")=="true") {
                    val liveHost=checkNotNull(ServiceTestCatalog.find("google-site")).host
                    val liveAddress=allowed.getValue(liveHost).filterIsInstance<java.net.Inet4Address>().first()
                    SteerLiveTcpDeviceCheck.run(context,liveHost,liveAddress,report)
                }
                check(prefs.edit().putBoolean(PrimaryFallbackPolicy.KEY,true).commit())
                val outageStart=SystemClock.elapsedRealtime()
                gate.setBlocked(true)
                val reserveDeadlineMs = if(lab==null) 35_000L else 25_000L
                if(lab!=null) {
                    await(reserveDeadlineMs,"Both live VPN diagnostic destinations did not reach the outage gate") {
                        gate.deniedDestinations.containsAll(diagnosticHosts) || backup in afterMarker(context,marker)
                    }
                    check(gate.deniedDestinations.containsAll(diagnosticHosts))
                    check(McrfVpnService.liveConnectionSession()==originalSession || backup in afterMarker(context,marker)) {
                        "Primary worker retired before the outage was observed"
                    }
                }
                val remainingMs = (outageStart + reserveDeadlineMs - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
                await(remainingMs,"Idle loss did not trigger a runtime ${reserveCore.label} backup within $reserveDeadlineMs ms") {
                    backup in afterMarker(context,marker)
                }
                val outageToAttempt = SystemClock.elapsedRealtime() - outageStart
                report.putLong("outageToReserveAttemptMs",outageToAttempt)
                check(outageToAttempt <= reserveDeadlineMs) {"Reserve started too late after traffic loss"}
                check(gate.denied.get()>=2) {"The outage did not intercept repeat traffic"}
                gate.setBlocked(false)
                await(35_000,"The runtime backup did not establish an owned VPN") {
                    McrfVpnService.status.endsWith("запасной ${reserveCore.label}")&&
                        McrfVpnService.selectedId==entry.id&&McrfVpnService.ownsSystemTunnel()&&
                        RealServiceProbe.captureSystemVpn(context)!=null
                }
                val after=observations()
                report.putString("after",after.joinToString(" | ",transform=TrafficStartupDiagnostics::diagnosticEvidence))
                report.putLong("outageToRestoredHttpsMs",SystemClock.elapsedRealtime()-outageStart)
                check(if(lab==null)after.any {it.state==DiagnosticState.AVAILABLE} else after.all {it.state==DiagnosticState.AVAILABLE}) {"Backup VPN did not restore HTTPS"}
                check(ClientPrimarySelection.selected(context)==primary&&prefs.getString("selected",null)==entry.id) {
                    "Runtime backup changed the saved primary or selected VLESS server"
                }
                if(lab==null)check("Пробуем запасной движок · Xray" !in afterMarker(context,marker))
                check(afterMarker(context,marker).lineSequence().count {"Пробуем запасной движок ·" in it}==1) {
                    "The configured reserve was not the sole backup attempt"
                }
                if(lab!=null) {
                    val backupSession=requireNotNull(McrfVpnService.liveConnectionSession())
                    val backupLink=vpnLink()
                    report.putString("vpnHandover","${originalLink.first}/${originalLink.second} -> ${backupLink.first}/${backupLink.second}")
                    check(backupSession.generation!=originalSession.generation) {"The previous worker was not retired"}
                    check(VpnLinkHandover.fresh(mapOf(originalLink.first to originalLink.second),backupLink.first,backupLink.second)) {
                        "The replacement did not establish a fresh Android TUN link"
                    }
                    report.putString("blockedDestinations",gate.deniedDestinations.sorted().joinToString())
                }
                report.putInt("blockedRelayConnections",gate.denied.get())
            } finally {
                fixtureTls?.close()
                originalHttps?.let(HttpsURLConnection::setDefaultSSLSocketFactory)
                report.putString("gate",gate.counters())
                gate.setBlocked(true)
                if(started&&McrfVpnService.hasActiveSession())main {
                    context.startService(Intent(context,McrfVpnService::class.java).setAction(McrfVpnService.STOP))
                }
                await(15_000,"Fixture service or VPN was not fully retired") {
                    !McrfVpnService.hasActiveSession()&&!McrfVpnService.cleanupPending()&&!vpnVisible()
                }
                try {
                    ProfileStore.withoutHistory {documents.forEach { (store,value) -> store.write(value) }}
                    check(documents.all { (store,value) -> store.read()==value })
                } finally {
                    restore(prefs,primaryKeys,savedPrefs)
                    restore(usage,setOf(ServerUsage.ENABLED),savedUsage)
                    if(savedFailure==null)LastConnectionFailure.clear() else LastConnectionFailure.remember(savedFailure)
                }
            }
        }
        report.putString("result",if(lab==null)"PASS: real traffic loss, incompatible Xray reserve skipped, same-profile sing-box backup, restored HTTPS and fixture state"
            else "PASS: ${primaryCore.label} traffic lost at two destinations, ${reserveCore.label} restored HTTPS with the same VLESS profile")
    }

    private fun afterMarker(context:Context,marker:String)=ClientEvents.read(context).substringAfter(marker,"")

    fun runPhysicalXrayHttps(context: Context, report: Bundle, main: (() -> Unit) -> Unit) {
        check(BuildConfig.DEBUG && BuildConfig.ISOLATED_UI_FIXTURE &&
            context.packageName == "org.mcrf.client.onboardingfixture" && VpnService.prepare(context) == null)
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        fun vpn() = connectivity.activeNetwork?.takeIf {
            connectivity.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        }
        check(vpn() == null && !McrfVpnService.hasActiveSession() && !McrfVpnService.cleanupPending())
        val input = java.io.File(context.cacheDir, "physical-xray-https.json")
        check(input.isFile && input.length() in 1..8192)
        val plan = JSONObject(input.readText())
        val links = listOfNotNull(plan.getString("entry"), plan.optString("exit").takeIf(String::isNotBlank))
        val entries = links.map { ServerImport.read(it).single() }
        check(entries.all { it.protocol == "vless" && RouteServerPlan.xrayPrimaryChainEligible(it) })
        check(entries.distinctBy { it.id }.size == entries.size)
        val entry = entries.first()
        val catalogue = ConnectionCatalogue("").apply { links.forEach { check(add(it) == 1) } }
        val routes = RouteRules.defaults().put("appMode", "include")
            .put("vpnApps", JSONArray(listOf(context.packageName))).put(ServerRoutingComposition.MODE, "mcrf")
        entries.getOrNull(1)?.let { routes.put(RouteServerPlan.DEFAULT_EXIT, it.id) }
        val prefs = context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE)
        val keys = setOf(ClientPrimarySelection.KEY, ExperienceModeStore.KEY, PrimaryFallbackPolicy.KEY,
            PrimaryFallbackPolicy.ORDER_KEY, BsDetectionMonitor.KEY, "selected", "automatic", "catalogueProfile",
            "wantedRunning", McrfVpnService.RECOVERY_USER_STOPPED, AppLaunchShortcuts.LAST_VPN_SERVER)
        val saved = prefs.all.filterKeys { it in keys }
        val snapshot = ProfileStore.historySnapshot(context)
        val failure = LastConnectionFailure.detail()
        var started = false
        try {
            ProfileStore.withoutHistory {
                ProfileStore(context, "connections.enc").write(catalogue.serialize())
                ProfileStore(context, "routing.enc").write(routes.toString())
                ProfileStore(context).write(ServerImport.build(entries, entry.id, false, 60, 50, "Cloudflare").toString())
                val settings = ProfileStore(context, "preferences.enc")
                settings.write(JSONObject(settings.read().ifBlank { "{}" }).apply {
                    remove(ConditionProfiles.KEY)
                    remove(ClientTunSettings.KEY)
                    remove(CoreTuningSettings.KEY)
                    put(ClientBehaviorSettings.KEY, ClientBehaviorSettings().withRecovery(false).json())
                }.toString())
            }
            ClientPrimarySelection.select(context, ClientXrayPrimaryIdentity.KIND, checkTrafficChoice = false)
            check(prefs.edit().putString(ExperienceModeStore.KEY, ExperienceMode.EXPERT.id)
                .putString("selected", entry.id).putBoolean("automatic", false).putBoolean("catalogueProfile", true)
                .putBoolean(BsDetectionMonitor.KEY, false).putBoolean(PrimaryFallbackPolicy.KEY, false)
                .putString(PrimaryFallbackPolicy.ORDER_KEY, PrimaryFallbackPolicy.NO_RESERVE).commit())
            LastConnectionFailure.clear()
            val start = SystemClock.elapsedRealtime()
            started = true
            main {
                context.startForegroundService(Intent(context, McrfVpnService::class.java).setAction(McrfVpnService.START)
                    .putExtra("tun", true).putExtra("applyRoutes", true).putExtra(McrfVpnService.MANUAL_VPN, true))
            }
            await(35_000, "Xray fixture VPN did not start") {
                (McrfVpnService.ownsSystemTunnel() && vpn() != null) || LastConnectionFailure.detail() != null
            }
            check(LastConnectionFailure.detail() == null) {
                ClientEvents.redact(LastConnectionFailure.detail()).take(200)
            }
            val network = checkNotNull(vpn())
            report.putLong("vpnReadyMs", SystemClock.elapsedRealtime() - start)
            val connection = network.openConnection(java.net.URL("https://www.cloudflare.com/cdn-cgi/trace")) as HttpsURLConnection
            try {
                connection.connectTimeout = 9000
                connection.readTimeout = 9000
                connection.instanceFollowRedirects = false
                check(connection.responseCode == 200)
                val egress = connection.inputStream.bufferedReader().useLines { lines ->
                    lines.take(30).firstOrNull { it.startsWith("ip=") }?.substringAfter('=')
                }
                check(egress == plan.getString("expectedEgress")) { "Unexpected public egress" }
                check(vpn()?.networkHandle == network.networkHandle && McrfVpnService.selectedId == entry.id)
                report.putLong("firstHttpsMs", SystemClock.elapsedRealtime() - start)
                report.putBoolean("egressVerified", true)
                report.putBoolean("twoPeers", entries.size == 2)
            } finally { connection.disconnect() }
        } finally {
            if (started && McrfVpnService.hasActiveSession()) main {
                context.startService(Intent(context, McrfVpnService::class.java).setAction(McrfVpnService.STOP))
            }
            try {
                await(15_000, "Xray fixture tunnel did not stop") {
                    !McrfVpnService.hasActiveSession() && !McrfVpnService.cleanupPending() && vpn() == null
                }
            } finally {
                try { ProfileStore.withoutHistory { ProfileStore.replaceAll(context, snapshot) } }
                finally {
                    restore(prefs, keys, saved)
                    if (failure == null) LastConnectionFailure.clear() else LastConnectionFailure.remember(failure)
                }
            }
        }
    }

    private fun await(timeout:Long,message:String,done:()->Boolean) {
        val deadline=SystemClock.elapsedRealtime()+timeout
        while(!done()&&SystemClock.elapsedRealtime()<deadline)SystemClock.sleep(130)
        check(done()) {message}
    }

    private fun restore(prefs:SharedPreferences,keys:Set<String>,saved:Map<String,*>) {
        check(prefs.edit().apply {
            keys.forEach {key->
                when(val value=saved[key]){
                    null->remove(key)
                    is Boolean->putBoolean(key,value)
                    is String->putString(key,value)
                    else->error("Unexpected fixture preference type")
                }
            }
        }.commit())
        check(prefs.all.filterKeys {it in keys}==saved)
    }

    /** Loopback-only fixture. Only its fixed HTTPS endpoints can reach the bound physical Network. */
    private class ScopedSocksGate(
        private val physical:Network, private val hosts:Map<String,List<InetAddress>>, port:Int,
        private val outageHosts:Set<String>?=null,
        private val ownedOrigin:InetSocketAddress?=null,
    ):AutoCloseable {
        private val literal=hosts.values.flatten().associateBy {it.hostAddress}
        private val listener=ServerSocket(port,32,InetAddress.getByName("127.0.0.1"))
        val forwarded=AtomicInteger()
        val denied=AtomicInteger()
        val deniedDestinations=ConcurrentHashMap.newKeySet<String>()
        private val accepted=AtomicInteger()
        private val greeted=AtomicInteger()
        private val tcp=AtomicInteger()
        private val otherCommand=AtomicInteger()
        private val literalMiss=AtomicInteger()
        private val sniAllowed=AtomicInteger()
        private val scopeDenied=AtomicInteger()
        private val dialError=AtomicInteger()
        private val ioError=AtomicInteger()
        private val links=ConcurrentHashMap.newKeySet<Socket>()
        private val pool=ThreadPoolExecutor(8,16,10,TimeUnit.SECONDS,ArrayBlockingQueue(24),
            {task -> Thread(task,"backup-fixture-socks").apply {isDaemon=true}})
        private val gateLock=Any()
        @Volatile private var blocked=false
        private val acceptor=thread(isDaemon=true,name="backup-fixture-accept") {
            while(!listener.isClosed) {
                val socket=try {listener.accept()}catch(_:java.io.IOException){break}
                accepted.incrementAndGet()
                links.add(socket)
                try {pool.execute {serve(socket)}}
                catch(_:java.util.concurrent.RejectedExecutionException){release(socket)}
            }
        }

        fun setBlocked(value:Boolean)=synchronized(gateLock) {
            blocked=value
            if(value)links.toList().forEach(::release)
        }

        fun counters()="accepted=$accepted greeted=$greeted tcp=$tcp otherCommand=$otherCommand "+
            "literalMiss=$literalMiss sniAllowed=$sniAllowed scopeDenied=$scopeDenied "+
            "forwarded=$forwarded dialError=$dialError ioError=$ioError denied=$denied"

        private fun serve(client:Socket) {
            try {
                client.soTimeout=8_000
                val input=DataInputStream(client.getInputStream())
                val output=client.getOutputStream()
                if(blocked&&outageHosts==null) {
                    denied.incrementAndGet()
                    // Leave the handshake unanswered so the ordinary VPN probe sees loss, not a forged TLS rejection.
                    while(input.read()!=-1) Unit
                    return
                }
                check(input.readUnsignedByte()==5)
                val methods=ByteArray(input.readUnsignedByte()).also(input::readFully)
                check(0.toByte() in methods)
                output.write(byteArrayOf(5,0))
                greeted.incrementAndGet()
                check(input.readUnsignedByte()==5)
                val command=input.readUnsignedByte()
                check(input.readUnsignedByte()==0)
                if(command!=1) {
                    otherCommand.incrementAndGet()
                    output.write(reply(7))
                    return
                }
                tcp.incrementAndGet()
                val type=input.readUnsignedByte()
                var addresses=when(type) {
                    1,4 -> {
                        val bytes=ByteArray(if(type==1)4 else 16).also {input.readFully(it)}
                        listOfNotNull(literal[InetAddress.getByAddress(bytes).hostAddress])
                    }
                    3 -> {
                        val name=ByteArray(input.readUnsignedByte()).also {input.readFully(it)}.toString(Charsets.US_ASCII)
                        hosts[name].orEmpty()
                    }
                    else->emptyList()
                }
                val port=input.readUnsignedShort()
                if(port!=443||type !in setOf(1,3,4)||type==3&&addresses.isEmpty()) {
                    scopeDenied.incrementAndGet()
                    output.write(reply(2))
                    return
                }
                val prefix=if(addresses.isEmpty()) {
                    literalMiss.incrementAndGet()
                    // Steer supplies a numeric address from the VPN's DNS. It need not
                    // match physical DNS. Admit only a complete, allowlisted TLS SNI.
                    output.write(reply(0))
                    val hello=readTlsRecord(input)
                    val match=hello?.let {TrafficDomainAttribution.fromPrefix(it)}
                    addresses=if(match?.source==TrafficJournalStore.DomainSource.SNI)hosts[match.domain].orEmpty()
                        else emptyList()
                    if(addresses.isEmpty()) {
                        scopeDenied.incrementAndGet()
                        return
                    }
                    sniAllowed.incrementAndGet()
                    hello
                } else null
                val deniedHost=outageHosts?.firstOrNull { host -> addresses.any { it in hosts.getValue(host) } }
                val peer=synchronized(gateLock) {
                    if(listener.isClosed)return
                    if(blocked&&(outageHosts==null||deniedHost!=null)) null
                    else physical.socketFactory.createSocket().also {links.add(it)}
                }
                if(peer==null) {
                    denied.incrementAndGet()
                    deniedHost?.let(deniedDestinations::add)
                    // Keep the tunnel and other destinations healthy. Let the client time out on this flow.
                    while(input.read()!=-1) Unit
                    return
                }
                try {
                    val address=addresses.firstOrNull {it is java.net.Inet4Address} ?: addresses.first()
                    try {peer.connect(ownedOrigin ?: InetSocketAddress(address,443),4_000)}
                    catch(error:java.io.IOException){dialError.incrementAndGet();throw error}
                    peer.soTimeout=10_000
                    client.soTimeout=10_000
                    forwarded.incrementAndGet()
                    if(prefix==null)output.write(reply(0)) else peer.getOutputStream().write(prefix)
                    val uplink=thread(isDaemon=true,name="backup-fixture-upload") {
                        try {input.copyTo(peer.getOutputStream());peer.shutdownOutput()}
                        catch(_:java.io.IOException) {release(peer);release(client)}
                    }
                    try {peer.getInputStream().copyTo(output);client.shutdownOutput()}
                    finally {release(peer);release(client);uplink.join(1_000)}
                } finally {release(peer)}
            } catch(_:java.io.IOException) {
                if(!blocked)ioError.incrementAndGet()
            } catch(_:IllegalStateException) {
                if(!blocked)ioError.incrementAndGet()
            } finally {release(client)}
        }

        private fun reply(code:Int)=byteArrayOf(5,code.toByte(),0,1,0,0,0,0,0,0)

        private fun readTlsRecord(input:DataInputStream):ByteArray? {
            val header=ByteArray(5).also {input.readFully(it)}
            if(header[0].toInt()!=22)return null
            val length=(header[3].toInt() and 255)*256+(header[4].toInt() and 255)
            if(length !in 4..TrafficDomainAttribution.MAX_PREFIX-header.size)return null
            return header.copyOf(header.size+length).also {input.readFully(it,header.size,length)}
        }

        private fun release(socket:Socket) {
            links.remove(socket)
            runCatching {socket.close()}
        }

        override fun close() {
            listener.close()
            setBlocked(true)
            acceptor.join(1_000)
            links.toList().forEach(::release)
            pool.shutdownNow()
            check(pool.awaitTermination(12,TimeUnit.SECONDS))
        }
    }
}
