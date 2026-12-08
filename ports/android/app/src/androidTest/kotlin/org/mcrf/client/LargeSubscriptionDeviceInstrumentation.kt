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
import android.util.Base64
import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory

/** Full-size subscription then normal VPN launch. The proof is sent by a separate test UID. */
class LargeSubscriptionDeviceInstrumentation : Instrumentation() {
    private lateinit var args: Bundle

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        args = arguments ?: Bundle()
        start()
    }

    override fun onStart() {
        val target = targetContext
        val prefs = target.getSharedPreferences("MainActivity", Context.MODE_PRIVATE)
        val report = Bundle()
        val ready = File(target.filesDir, "owned-happ.ready")
        val ack = File(target.filesDir, "owned-happ.ack")
        val sourceFile = File(target.filesDir, "owned-happ-source")
        var saved: Map<String, String>? = null
        var settings: Map<String, *>? = null
        var activity: MainActivity? = null
        var phase = "preflight"
        var success = false
        try {
            check(BuildConfig.DEBUG && BuildConfig.ISOLATED_UI_FIXTURE && target.packageName == "org.mcrf.client.onboardingfixture")
            check(Build.MODEL == "SM-F741B")
            val manager = target.getSystemService(ConnectivityManager::class.java)
            check(!McrfVpnService.hasActiveSession() && vpn(manager) == null && VpnService.prepare(target) == null)
            val peer = InetAddresses.parseNumericAddress(requireNotNull(args.getString("peer")))
            check(peer is Inet4Address && peer.isSiteLocalAddress)
            fun fixtureWifi(): Network? = manager.allNetworks.singleOrNull { candidate ->
                manager.getNetworkCapabilities(candidate)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true &&
                    manager.getLinkProperties(candidate)?.routes?.any {
                        !it.hasGateway() && it.destination.prefixLength > 0 && it.matches(peer)
                    } == true
            }
            await(8_000) { fixtureWifi() != null }
            val wifi = checkNotNull(fixtureWifi()) { "No Wi-Fi network has an on-link route to the fixture" }
            val port = requireNotNull(args.getString("port")).toInt().also { require(it in 1024..65535) }
            val expectedConditions = args.getString("conditions")?.toInt() ?: MAX_FIXTURE_CONDITIONS
            require(expectedConditions in 2_000..MAX_FIXTURE_CONDITIONS)
            val origin = "https://" + peer.hostAddress + ":" + port
            val url = "$origin/sub"
            val certificate = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(
                Base64.decode(requireNotNull(args.getString("cert")), Base64.DEFAULT)
            ))
            val trust = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                load(null)
                setCertificateEntry("owned-local-fixture", certificate)
            }
            val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(trust) }
            val tls = SSLContext.getInstance("TLS").apply { init(null, factory.trustManagers, null) }
            val owned = SubscriptionClient.Opener { uri ->
                check(uri.host == peer.hostAddress && uri.port == port)
                (wifi.openConnection(uri.toURL()) as HttpsURLConnection).apply { sslSocketFactory = tls.socketFactory }
            }
            val public = SubscriptionClient.Opener { uri -> wifi.openConnection(uri.toURL()) as HttpURLConnection }
            saved = ProfileStore.snapshot(target)
            settings = prefs.all.toMap()
            ProfileStore(target, "routing.enc").write("")
            ProfileStore(target, "preferences.enc").write("{}")
            ClientPrimarySelection.select(target, "singbox")
            VpnOwnerIsolation.migrateDefaultOff(prefs)
            check(prefs.edit().putBoolean(VpnOwnerIsolation.KEY, false).putBoolean("automatic", false)
                .putBoolean("tun", true).putBoolean("applyRoutes", true).putBoolean("catalogueProfile", true)
                .putBoolean("wantedRunning", false).putBoolean(BsDetectionMonitor.KEY, false)
                .putString(ExperienceModeStore.KEY, ExperienceMode.EXPERT.id)
                .putBoolean(ClientPrimarySelection.DUAL_CONFIRMED, true)
                .putBoolean(ClientPrimarySelection.DNS_MODEL_V2_ACCEPTED, true).commit())
            val catalogue = Connections(target).apply { load() }
            val source = if (sourceFile.isFile) sourceFile.readText().trim() else ""
            if (source.isNotEmpty()) {
                phase = "reported subscription import and refresh"
                val first = SubscriptionClient.fetch(source, public)
                check(first.servers.size == 5 && conditionCount(first) == 1915)
                catalogue.importFetched("", mapOf(source to first))
                val remote = catalogue.subscriptions().single { it.getString("url") == source }
                val update = SubscriptionClient.fetch(source, public)
                check(update.servers.size == 5 && conditionCount(update) == 1915)
                catalogue.refreshFetched(mapOf(source to update), mapOf(source to remote.getString("id")))
                check(catalogue.subscriptions().single { it.getString("url") == source }.getString("id") == remote.getString("id"))
                report.putString("reported", "5 VLESS, 1915 provider conditions, HTTPS import and refresh")
            }
            phase = "large subscription import"
            val first = SubscriptionClient.fetch(url, owned)
            check(first.servers.size == 1 && conditionCount(first) == expectedConditions)
            val entry = first.servers.single()
            val providerMode = org.json.JSONObject().put(ServerRoutingMode.KEY, "server")
            catalogue.importFetched("", mapOf(url to first), mapOf(entry.id to providerMode))
            val installed = catalogue.subscriptions().single { it.getString("url") == url }
            check(installed.getJSONObject("metadata").getJSONObject("routing").getString("name") == "Owned initial")
            val id = installed.getString("id")
            val screens = Intent(target, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra("test_no_prompts", true)
            val host = startActivitySync(screens) as MainActivity
            activity = host
            runOnMainSync {
                host.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            phase = "manual server selection"
            var selected = false
            await(12_000) {
                runOnMainSync {
                    if (!host.working()) {
                        host.select(entry.id)
                        selected = host.findSelected()?.id == entry.id
                    }
                }
                selected
            }
            check(selected) { "Could not select the fixture's subscription server" }
            ready.delete()
            ack.delete()
            val handles = linkedSetOf<Long>()
            val timings=mutableListOf<Long>()
            repeat(2) { run ->
                phase = "VPN startup " + (run + 1)
                sendStatus(1, Bundle().apply { putString("phase", phase) })
                val start=SystemClock.elapsedRealtime()
                runOnMainSync { host.toggleConnection() }
                await(100_000) { McrfVpnService.status.startsWith("VPN подключён") && vpn(manager) != null }
                check(McrfVpnService.status.startsWith("VPN подключён")) { ClientEvents.redact(McrfVpnService.status) }
                val network = checkNotNull(vpn(manager))
                check(handles.add(network.networkHandle))
                timings += SystemClock.elapsedRealtime()-start
                phase = "traffic " + (run + 1)
                val token = "${run + 1}:${network.networkHandle}"
                ready.writeText(token)
                await(32_000) { ack.isFile && ack.readText() == token }
                check(ack.isFile && ack.readText() == token) { "No proof from independent UID" }
                check(vpn(manager) == network)
                ready.delete()
                ack.delete()
                phase = "disconnect " + (run + 1)
                target.startService(Intent(target, McrfVpnService::class.java).setAction(McrfVpnService.STOP))
                await(16_000) { !McrfVpnService.hasActiveSession() && vpn(manager) == null }
                check(!McrfVpnService.hasActiveSession() && vpn(manager) == null)
                if (run == 0) {
                    phase = "large subscription refresh"
                    check(wifi.openConnection(java.net.URL("$origin/advance")).let { it as HttpsURLConnection }.run {
                        sslSocketFactory = tls.socketFactory
                        connectTimeout=4_000
                        readTimeout=4_000
                        try { responseCode == 204 } finally { disconnect() }
                    })
                    val refreshed = SubscriptionClient.fetch(url, owned)
                    check(refreshed.servers.single().id == entry.id && conditionCount(refreshed) == expectedConditions)
                    catalogue.refreshFetched(mapOf(url to refreshed), mapOf(url to id))
                    val next = catalogue.subscriptions().single { it.getString("url") == url }
                    check(next.getString("id") == id &&
                        next.getJSONObject("metadata").getJSONObject("routing").getString("name") == "Owned refreshed")
                    runOnMainSync { host.catalogue.load() }
                }
            }
            report.putString("result", "PASS: $expectedConditions provider conditions, HTTPS import + refresh, 2 VPN handles, direct/proxy/block verified from another UID; startup ms=$timings")
            success = true
        } catch (failure: Throwable) {
            report.putString("phase", phase)
            report.putString("failure", failure.javaClass.simpleName + ": " + ClientEvents.redact(failure.message).take(180))
            failure.stackTrace.firstOrNull { it.className == javaClass.name }?.let {
                report.putInt("line", it.lineNumber)
            }
        } finally {
            if (saved != null) {
                target.startService(Intent(target, McrfVpnService::class.java).setAction(McrfVpnService.STOP))
                await(16_000) { !McrfVpnService.hasActiveSession() }
                if (McrfVpnService.hasActiveSession()) {
                    success = false
                    report.putString("cleanup", "Fixture VPN did not stop")
                }
                activity?.let { runOnMainSync { it.finish() } }
                ProfileStore.replaceAll(target, saved)
                val editor = prefs.edit().clear()
                settings.orEmpty().forEach { (key, value) ->
                    when (value) {
                        is String -> editor.putString(key, value)
                        is Boolean -> editor.putBoolean(key, value)
                        is Int -> editor.putInt(key, value)
                        is Long -> editor.putLong(key, value)
                        is Float -> editor.putFloat(key, value)
                        is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
                    }
                }
                if (!editor.commit()) success = false
                ready.delete()
                ack.delete()
            }
            sourceFile.delete()
            finish(if (success) Activity.RESULT_OK else Activity.RESULT_CANCELED, report)
        }
    }

    private fun vpn(manager: ConnectivityManager): Network? = manager.allNetworks.singleOrNull {
        manager.getNetworkCapabilities(it)?.let { caps ->
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) && caps.ownerUid == Process.myUid()
        } == true
    }

    private fun conditionCount(downloaded: SubscriptionClient.Downloaded): Int {
        val rules = downloaded.metadata.getJSONObject("routing").getJSONObject("settings")
            .getJSONObject("geoData").getJSONArray("providerRules")
        return (0 until rules.length()).sumOf { index ->
            RemoteRoutingImports.recordCount(rules.getJSONObject(index).getJSONObject("nativeMatch"))
        }
    }

    private fun await(timeout: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeout
        while (SystemClock.elapsedRealtime() < deadline && !condition()) SystemClock.sleep(100)
    }

    private companion object {
        const val MAX_FIXTURE_CONDITIONS = 172_005
    }
}
