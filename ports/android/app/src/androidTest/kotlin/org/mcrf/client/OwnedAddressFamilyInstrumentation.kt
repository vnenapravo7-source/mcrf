package org.mcrf.client

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.InetAddresses
import android.net.Network
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.net.InetSocketAddress
import org.json.JSONObject

/** Ordinary VPN startup with an independent test UID and a fixture-owned egress. */
class OwnedAddressFamilyInstrumentation : Instrumentation() {
    private lateinit var arguments: Bundle

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        this.arguments = arguments ?: Bundle()
        start()
    }

    override fun onStart() {
        val target = targetContext
        val result = Bundle()
        val ready = File(target.filesDir, "owned-family.ready")
        val acknowledged = File(target.filesDir, "owned-family.ack")
        val prefs = target.getSharedPreferences("MainActivity", Context.MODE_PRIVATE)
        var savedProfiles: Map<String, String>? = null
        var savedPreferences: Map<String, *>? = null
        var host: Activity? = null
        var phase = "preflight"
        var outcome = Activity.RESULT_CANCELED
        try {
            check(BuildConfig.DEBUG && target.packageName == "org.mcrf.client.onboardingfixture")
            val phonePeerArgument = arguments.getString("ownedPhonePeer")
            if (phonePeerArgument == null) {
                check(Build.HARDWARE in setOf("ranchu", "goldfish"))
            } else {
                check(BuildConfig.ISOLATED_UI_FIXTURE && Build.MANUFACTURER.equals("samsung", ignoreCase = true) &&
                    Build.MODEL == "SM-F741B") { "Owned phone peer requires the Samsung network fixture" }
            }
            check(!McrfVpnService.hasActiveSession() && VpnService.prepare(target) == null)
            val core = requireNotNull(arguments.getString("core"))
            check(core in setOf("singbox", "steer", "xray"))
            val strict = arguments.getString("strict") == "true"
            val statistics=arguments.getString("statistics")=="true"
            val shareStop=arguments.getString("shareStop")=="true"
            check(!statistics||core=="singbox"&&!strict)
            check(!shareStop||phonePeerArgument==null&&core=="singbox"&&!statistics&&!strict)
            val port = requireNotNull(arguments.getString("port")).toInt().also { check(it in 1024..65535) }
            val manager = target.getSystemService(ConnectivityManager::class.java)
            val phonePeer: Inet4Address? = phonePeerArgument?.let { peer ->
                check(!statistics) { "The phone peer is available only for transport checks" }
                val address = try {
                    InetAddresses.parseNumericAddress(peer)
                } catch (_: IllegalArgumentException) {
                    error("Owned phone peer must be a canonical private IPv4 address")
                }
                check(address is Inet4Address && address.isSiteLocalAddress && address.hostAddress == peer) {
                    "Owned phone peer must be a canonical private IPv4 address"
                }
                address
            }
            val phoneWifi = phonePeer?.let { peer ->
                check(vpnNetworks(manager).isEmpty()) { "An existing system VPN is active" }
                fun defaultWifi():Network? = manager.activeNetwork?.takeIf {
                    manager.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
                }
                await(8_000) { defaultWifi() != null }
                val wifi = checkNotNull(defaultWifi()) { "Test phone has no default Wi-Fi network" }
                checkPhoneWifi(manager, wifi, peer)
                try {
                    wifi.socketFactory.createSocket().use { it.connect(InetSocketAddress(peer, port), 2_000) }
                } catch (_: IOException) {
                    error("Owned peer TCP is unreachable over the test phone Wi-Fi")
                }
                wifi
            }
            val peerHost = phonePeer?.hostAddress ?: "10.0.2.2"
            val transport = arguments.getString("ownedVlessTransport")
            val realityPublicKey = arguments.getString("ownedRealityPublicKey")
            check(realityPublicKey == null || transport == "reality" || transport == "xhttp-reality")
            val fixtureQuery = transport?.let {
                check(phonePeer == null && !statistics && core in setOf("xray", "singbox"))
                ownedVlessQuery(it, core, realityPublicKey)
            }
            val link = if (core == "xray" || fixtureQuery != null) {
                val query = fixtureQuery ?: "type=tcp"
                "vless://11111111-1111-4111-8111-111111111111@$peerHost:$port?encryption=none&$query#OwnedFamily"
            } else "socks://$peerHost:$port#OwnedFamily"
            savedProfiles = ProfileStore.snapshot(target)
            savedPreferences = prefs.all.toMap()
            ProfileStore(target, "routing.enc").write("")
            ProfileStore(target, "preferences.enc").write(JSONObject().apply {
                if (core == "xray") put(OptionalCoreSettings.KEY, OptionalCoreSettings(xrayVlessDefault = true).json())
            }.toString())
            val catalogue = Connections(target).apply { load(); add(link); load() }
            val entry = catalogue.entries().single { it.id == ServerImport.read(link).single().id }
            ProfileStore(target).write(ServerImport.build(listOf(entry), entry.id, false, 60, 50, "Cloudflare").toString())
            VpnOwnerIsolation.migrateDefaultOff(prefs)
            check(prefs.edit().putBoolean(VpnOwnerIsolation.KEY, strict)
                .putBoolean("automatic", false).putBoolean("catalogueProfile", true).putString("selected", entry.id)
                .putBoolean("wantedRunning", false).putBoolean(BsDetectionMonitor.KEY, false)
                .putString(ExperienceModeStore.KEY, ExperienceMode.EXPERT.id)
                .putBoolean(ClientPrimarySelection.DUAL_CONFIRMED, true)
                .putBoolean(ClientPrimarySelection.DNS_MODEL_V2_ACCEPTED, true).commit())
            ClientPrimarySelection.select(target, if (core == "steer") core else "singbox")
            ready.delete(); acknowledged.delete()
            val launched = startActivitySync(Intent(target, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra("test_no_prompts", true))
            host = launched
            if (phoneWifi != null) runOnMainSync { launched.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            val current = McrfVpnService::class.java.getDeclaredField("currentService").apply { isAccessible = true }
            val scope = McrfVpnService::class.java.getDeclaredField("installedVpnScope").apply { isAccessible = true }
            val handles = mutableSetOf<Long>()
            val checks=mutableListOf<String>()
            repeat(if(shareStop)1 else 2) { index ->
                phase = "START ${index + 1}"
                if (phoneWifi != null && phonePeer != null) {
                    check(!McrfVpnService.hasActiveSession() && vpnNetworks(manager).isEmpty()) {
                        "An existing system VPN is active"
                    }
                    check(manager.activeNetwork == phoneWifi) { "The test phone default network changed" }
                    checkPhoneWifi(manager, phoneWifi, phonePeer)
                }
                val tun=!statistics||index==0
                target.startForegroundService(Intent(target, McrfVpnService::class.java).setAction(McrfVpnService.START)
                    .putExtra("tun", tun).putExtra("applyRoutes", false).putExtra("pendingWhitelists", true))
                val prefix=if(tun)"VPN подключён" else "Прокси "
                await(20_000) { McrfVpnService.status.startsWith(prefix) }
                check(McrfVpnService.status.startsWith(prefix)) { McrfVpnService.status }
                if(tun) {
                    val actual = (scope.get(current.get(null)) as? Pair<*, *>)?.second as? VpnOwnerIsolation.Scope
                    check(actual?.strict == strict) { "Requested isolation was never applied" }
                    val vpn = manager.allNetworks.single { network ->
                        manager.getNetworkCapabilities(network)?.let { it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                            it.ownerUid == Process.myUid() } == true
                    }
                    check(handles.add(vpn.networkHandle))
                    if(!statistics&&!shareStop){
                        phase = "traffic ${index + 1}"
                        val token = "${index + 1}:${vpn.networkHandle}"
                        ready.writeText(token)
                        await(24_000) { acknowledged.isFile && acknowledged.readText() == token }
                        check(acknowledged.isFile && acknowledged.readText() == token) { "Independent HTTPS proof missing" }
                    }
                    if (phoneWifi != null && phonePeer != null) {
                        check(vpnNetworks(manager).singleOrNull() == vpn) { "The fixture VPN changed during traffic proof" }
                        checkPhoneWifi(manager, phoneWifi, phonePeer)
                    }
                }
                if(statistics) {
                    phase="statistics $prefix"
                    val activity=host as MainActivity
                    var label=""
                    var loss=""
                    runOnMainSync {
                        check(HomeUiTheme.editMode(prefs,HomeUiTheme.Mode.EXPRESSIVE_DARK).commit())
                        activity.applyUserThemeColors()
                        activity.navigate(ClientSettingsNavigation.TRAFFIC)
                    }
                    await(19_000){
                        runOnMainSync {
                            label=activity.window.decorView.findViewWithTag<android.widget.TextView>("dashboard-latency-value")?.text.toString()
                            loss=activity.window.decorView.findViewWithTag<android.widget.TextView>("dashboard-http-loss-percent")?.text.toString()
                        }
                        label.contains("мс · через подключение")&&loss=="0%"
                    }
                    check(label.contains("мс · через подключение")&&loss=="0%") {"$label / $loss"}
                    checks.add("$prefix: $loss, $label")
                    if(arguments.getString("capture")=="true"){
                        runOnMainSync {
                            val decor=activity.window.decorView
                            val card=decor.findViewWithTag<android.view.View>("dashboard-http-loss")
                            val scroll=generateSequence(card.parent){it.parent}.filterIsInstance<android.widget.ScrollView>().first()
                            val bounds=android.graphics.Rect(0,0,card.width,card.height)
                            scroll.offsetDescendantRectToMyCoords(card,bounds)
                            scroll.scrollTo(0,(bounds.top-activity.dp(18)).coerceAtLeast(0))
                        }
                        waitForIdleSync()
                        runOnMainSync {AppearanceBatchChecks.capture(activity,activity.window.decorView,"expressive-loss-live-$index")}
                    }
                    runOnMainSync {
                        activity.navigate("Главная")
                        activity.navigate(ClientSettingsNavigation.TRAFFIC)
                        val decor=activity.window.decorView
                        check(decor.findViewWithTag<android.widget.TextView>("dashboard-http-loss-percent").text==loss) {
                            "HTTPS chart history was lost on navigation"
                        }
                        check(decor.findViewWithTag<android.view.View>("dashboard-http-loss-chart").isShown)
                        activity.navigate("Главная")
                    }
                }
                ready.delete(); acknowledged.delete()
                if (shareStop) {
                    phase = "Share while owned VPN is active"
                    confirmShareStopsVpn(launched as MainActivity, manager)
                    result.putString("shareStop","PASS: cancellation keeps TUN, approval retires TUN and imports once")
                    return@repeat
                }
                phase = "STOP ${index + 1}"
                target.startService(Intent(target, McrfVpnService::class.java).setAction(McrfVpnService.STOP))
                await(12_000) { current.get(null) == null }
                check(current.get(null) == null) { "VPN worker did not retire" }
                if (phoneWifi != null) {
                    await(5_000) { vpnNetworks(manager).isEmpty() }
                    check(vpnNetworks(manager).isEmpty()) { "The test phone still has a system VPN" }
                }
            }

            val protocol = transport?.let { " VLESS $it" }.orEmpty()
            result.putString("scope", "$core$protocol strict=$strict, verified TUN handles $handles")
            if (phoneWifi != null) result.putString("underlay", "Verified direct on-link Wi-Fi peer")
            if(statistics)result.putString("statistics",checks.joinToString("\n"))
            outcome = Activity.RESULT_OK
        } catch (error: Throwable) {
            result.putString("phase", phase)
            result.putString("failure", error.javaClass.simpleName + ": " + error.message?.take(250))
        } finally {
            if (savedProfiles != null) {
                target.startService(Intent(target, McrfVpnService::class.java).setAction(McrfVpnService.STOP))
                await(12_000) { !McrfVpnService.hasActiveSession() }
                ready.delete(); acknowledged.delete()
                host?.let { runOnMainSync { it.finish() } }
                ProfileStore.replaceAll(target, savedProfiles)
                val editor = prefs.edit().clear()
                savedPreferences?.forEach { (key, value) ->
                    when (value) {
                        is String -> editor.putString(key, value)
                        is Boolean -> editor.putBoolean(key, value)
                        is Int -> editor.putInt(key, value)
                        is Long -> editor.putLong(key, value)
                        is Float -> editor.putFloat(key, value)
                        is Set<*> -> editor.putStringSet(key, value.map { it as String }.toSet())
                    }
                }
                if (!editor.commit()) {
                    outcome = Activity.RESULT_CANCELED
                    result.putString("cleanup", "Fixture preferences could not be restored")
                }
            }
        }
        finish(outcome, result)
    }

    private fun vpnNetworks(manager: ConnectivityManager): List<Network> = manager.allNetworks.filter { network ->
        manager.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    }

    private fun ownedVlessQuery(transport: String, core: String, realityPublicKey: String?): String {
        if (transport == "xhttp" || transport == "xhttp-reality") check(core == "xray")
        val query = when (transport) {
            "ws" -> "type=ws&path=%2Fmcrf-ws"
            "grpc" -> "type=grpc&serviceName=mcrfFixture"
            "xhttp", "xhttp-reality" -> "type=xhttp&path=%2Fmcrf-xhttp&mode=packet-up"
            "reality" -> "type=tcp&flow=xtls-rprx-vision"
            else -> error("Invalid owned VLESS transport")
        }
        return if (transport == "reality" || transport == "xhttp-reality") {
            val key = requireNotNull(realityPublicKey)
            require(Regex("[A-Za-z0-9_-]{43}").matches(key)) { "Invalid owned REALITY public key" }
            "$query&security=reality&sni=qa.example.test&fp=chrome&pbk=$key&sid=28a5b3c7d9e10204"
        } else "$query&security=none"
    }

    private fun checkPhoneWifi(manager: ConnectivityManager, wifi: Network, peer: Inet4Address) {
        val caps = checkNotNull(manager.getNetworkCapabilities(wifi)) { "The test phone Wi-Fi network was lost" }
        check(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) { "Physical Wi-Fi is required" }
        val links = checkNotNull(manager.getLinkProperties(wifi)) { "Physical Wi-Fi has no link properties" }
        check(links.linkAddresses.none { it.address == peer } && links.routes.any {
            !it.hasGateway() && it.destination.prefixLength > 0 && it.matches(peer)
        }) { "Owned peer must have a direct route over the test phone Wi-Fi" }
    }

    private fun confirmShareStopsVpn(activity: MainActivity, manager: ConnectivityManager) {
        val source = "socks://127.0.0.1:18408#Share-owned-fixture"
        val id = ServerImport.read(source).single().id
        val document = JSONObject().put("version",1).put("kind","mcrf-share")
            .put("scopes",org.json.JSONArray(listOf("SERVERS")))
            .put("servers",org.json.JSONArray().put(JSONObject().put("source",source)))
        val key = ConfigShare.encode(document)
        val snapshot = ProfileStore.historySnapshot(targetContext)
        fun previewButton(button: Int): android.view.View? =
            android.view.inspector.WindowInspector.getGlobalWindowViews().asReversed().firstNotNullOfOrNull { root ->
                val titleId = root.resources.getIdentifier("alertTitle","id","android")
                if(root.findViewById<android.widget.TextView>(titleId)?.text?.toString()=="Принять конфигурацию Share?")
                    root.findViewById<android.view.View>(button) else null
            }
        fun choose(button: Int) {
            runOnMainSync { ConfigShareUi.accept(activity,key) }
            var ready = false
            await(12_000) {
                runOnMainSync { ready = previewButton(button)?.isEnabled == true }
                ready
            }
            check(ready && McrfVpnService.ownsSystemTunnel())
            check(ProfileStore.historySnapshot(targetContext) == snapshot)
            runOnMainSync { previewButton(button)?.performClick() }
            waitForIdleSync()
        }
        choose(android.R.id.button2)
        check(McrfVpnService.ownsSystemTunnel() && ProfileStore.historySnapshot(targetContext) == snapshot)
        choose(android.R.id.button1)
        await(30_000) { !McrfVpnService.hasActiveSession() && vpnNetworks(manager).isEmpty() &&
            Connections(targetContext).apply { load() }.entries().count { it.id == id } == 1 }
        check(!McrfVpnService.cleanupPending() && vpnNetworks(manager).isEmpty())
        check(Connections(targetContext).apply { load() }.entries().count { it.id == id } == 1)
    }

    private fun await(timeoutMs: Long, ready: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (!ready() && SystemClock.elapsedRealtime() < deadline) Thread.sleep(100)
    }
}
