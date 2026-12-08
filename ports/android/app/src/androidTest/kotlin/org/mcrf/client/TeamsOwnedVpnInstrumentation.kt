package org.mcrf.client

import android.app.Activity
import android.app.Instrumentation
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Parcel
import android.os.ResultReceiver
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Whole VPN acceptance using an invocation-private TEAMS_OWNED profile and a separate HTTPS UID. */
class TeamsOwnedVpnInstrumentation : Instrumentation() {
    private var captureRelay = false
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        captureRelay = arguments?.getString("captureOwnedRelay") == "true"
        start()
    }

    override fun onStart() {
        val report = Bundle()
        val app = targetContext
        val manager = app.getSystemService(ConnectivityManager::class.java)
        val prefs = app.getSharedPreferences("MainActivity", Context.MODE_PRIVATE)
        var savedProfiles: Map<String, String>? = null
        var savedPreferences: Map<String, *>? = null
        var savedFailure: String? = null
        var started = false
        var host: Activity? = null
        var outcome = Activity.RESULT_CANCELED
        var connectionStartedAt: Long? = null
        var relayCaptureArmed = false
        val relayArm = File(app.cacheDir, "teams-relay-qa.armed")
        val relayTuples = File(app.cacheDir, "teams-relay-qa.tuples")
        var phase = "scope"
        fun vpn() = manager.allNetworks.firstOrNull {
            manager.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        }
        fun await(timeout: Long, predicate: () -> Boolean) {
            val expires = SystemClock.elapsedRealtime() + timeout
            while (!predicate() && SystemClock.elapsedRealtime() < expires) Thread.sleep(60)
            check(predicate())
        }
        try {
            check(BuildConfig.DEBUG &&
                app.packageName == "org.mcrf.client.onboardingfixture" &&
                Build.MANUFACTURER.equals("samsung", true) && Build.SUPPORTED_ABIS.first() == "arm64-v8a")
            check(VpnService.prepare(app) == null && vpn() == null &&
                !McrfVpnService.hasActiveSession() && !McrfVpnService.cleanupPending())
            phase = "input"
            val plan = android.net.LocalServerSocket("mcrf.teams.qa.input").use { server ->
                sendStatus(1, Bundle().apply { putString("stage", "READY_FOR_TEAMS_INPUT") })
                server.accept().use { socket ->
                    check(socket.peerCredentials.uid in setOf(0, 2000))
                    socket.soTimeout = 8_000
                    val reader = java.io.DataInputStream(socket.inputStream)
                    val bytes = ByteArray(reader.readUnsignedShort().also { check(it in 1..8192) })
                    try { reader.readFully(bytes); JSONObject(String(bytes, Charsets.UTF_8)) }
                    finally { bytes.fill(0) }
                }
            }
            check(plan.keys().asSequence().toSet() == setOf("profile", "ownedCertificate"))
            val link = plan.getJSONObject("profile").toString()
            val certificate = plan.getString("ownedCertificate")
            check(certificate.length in 100..8192)
            val entry = ServerImport.read(link).single()
            val carrier = checkNotNull(entry.carrier)
            check(carrier.optString("type") in setOf("wdtt", "qwdtt", "csqtt") && VkTeamsProfile.uses(carrier))
            check(carrier.getString("server") == "85.31.149.54" && carrier.getInt("server_port") == 443)
            check(!carrier.has("vk_token") && !carrier.has("vk_runtime_token"))
            val catalogue = ConnectionCatalogue("").apply { check(add(link) == 1) }
            val routes = RouteRules.defaults().put("appMode", "include")
                .put("vpnApps", JSONArray(listOf(app.packageName, context.packageName)))
                .put(ServerRoutingComposition.MODE, "mcrf")
            savedProfiles = ProfileStore.historySnapshot(app)
            savedPreferences = prefs.all
            savedFailure = LastConnectionFailure.detail()
            phase = "prepare"
            ProfileStore.withoutHistory {
                ProfileStore(app, "connections.enc").write(catalogue.serialize())
                ProfileStore(app, "routing.enc").write(routes.toString())
                val generated = ServerImport.build(listOf(entry), entry.id, false, 60, 50, "Cloudflare")
                val route = generated.getJSONObject("route")
                generated.put("dns", JSONObject().put("final", "owned-resolver").put("servers", JSONArray().put(
                    JSONObject().put("tag", "owned-resolver").put("type", "udp").put("server", "192.0.2.53")
                        .put("server_port", 53).put("detour", route.getString("final")))))
                route.put("default_domain_resolver", "owned-resolver")
                ProfileStore(app).write(generated.toString())
                val settings = ProfileStore(app, "preferences.enc")
                settings.write(JSONObject(settings.read().ifBlank { "{}" }).apply {
                    remove(ConditionProfiles.KEY)
                    remove(ClientTunSettings.KEY)
                    remove(CoreTuningSettings.KEY)
                    put(ClientBehaviorSettings.KEY, ClientBehaviorSettings().withRecovery(false).json())
                }.toString())
            }
            ClientPrimarySelection.select(app, "singbox", checkTrafficChoice = false)
            check(prefs.edit().putString(ExperienceModeStore.KEY, ExperienceMode.EXPERT.id)
                .putString("selected", entry.id).putBoolean("automatic", false).putBoolean("catalogueProfile", true)
                .putBoolean(BsDetectionMonitor.KEY, false).putBoolean(PrimaryFallbackPolicy.KEY, false)
                .putBoolean(VpnOwnerIsolation.KEY, false).putBoolean("wantedRunning", false)
                .putString(PrimaryFallbackPolicy.ORDER_KEY, PrimaryFallbackPolicy.NO_RESERVE).commit())
            host = startActivitySync(Intent(app, MainActivity::class.java)
                .putExtra("test_no_prompts", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            LastConnectionFailure.clear()
            val begin = SystemClock.elapsedRealtime()
            connectionStartedAt = begin
            phase = "connect"
            if (captureRelay) {
                check(carrier.optString("type") in setOf("wdtt", "qwdtt", "csqtt"))
                check(!relayTuples.exists() && !Files.isSymbolicLink(relayTuples.toPath()))
                check(relayArm.createNewFile())
                relayCaptureArmed = true
            }
            started = true
            app.startForegroundService(Intent(app, McrfVpnService::class.java).setAction(McrfVpnService.START)
                .putExtra("tun", true).putExtra("applyRoutes", true).putExtra(McrfVpnService.MANUAL_VPN, true))
            await(45_000) {
                McrfVpnService.ownsSystemTunnel() && vpn() != null || LastConnectionFailure.detail() != null
            }
            check(LastConnectionFailure.detail() == null)
            val network = checkNotNull(vpn())
            report.putLong("vpnReadyMs", SystemClock.elapsedRealtime() - begin)
            phase = "https"
            val probe = probe(checkNotNull(host), network.networkHandle, certificate)
            report.putAll(probe)
            check(probe.getString("phase") == "complete" && probe.getInt("httpStatus") == 204 &&
                probe.getBoolean("dnsVerified") &&
                probe.getLong("networkHandle") == network.networkHandle)
            check(vpn()?.networkHandle == network.networkHandle && McrfVpnService.selectedId == entry.id)
            report.putLong("firstHttpsMs", probe.getLong("httpsReadyElapsedMs") - begin)
            report.putString("result", "TEAMS_OWNED_VPN_DNS_HTTPS_PASS")
            outcome = Activity.RESULT_OK
        } catch (error: Throwable) {
            report.putString("phase", phase)
            report.putString("failureClass", error.javaClass.simpleName)
            connectionStartedAt?.let { report.putLong("connectionFailureMs", SystemClock.elapsedRealtime() - it) }
            if (phase == "connect") {
                val detail = LastConnectionFailure.detail()
                val directFailure = detail?.let { Regex("""DT1/[A-Z_]+/[A-Z_]+ flags=\d{1,3}""").find(it)?.value }
                report.putString("connectionCause", when {
                    directFailure != null -> directFailure
                    detail == null -> "NO_SERVICE_FAILURE"
                    CarrierFailureDetail.hasVkAuthenticationDenial(detail) -> "VK_AUTHENTICATION"
                    CarrierStartupFailure.isTurnQuota(detail) -> "TURN_QUOTA"
                    else -> "OTHER_SERVICE_FAILURE"
                })
            }
        } finally {
            try {
                if (relayCaptureArmed) relayArm.delete()
                if (started) app.startService(Intent(app, McrfVpnService::class.java).setAction(McrfVpnService.STOP))
                await(15_000) { !McrfVpnService.hasActiveSession() && !McrfVpnService.cleanupPending() && vpn() == null }
                if (relayCaptureArmed) relayTuples.delete()
                host?.let { runOnMainSync { it.finish() } }
                savedProfiles?.let { snapshot ->
                    ProfileStore.withoutHistory { ProfileStore.replaceAll(app, snapshot) }
                    check(ProfileStore.historySnapshot(app) == snapshot)
                }
                savedPreferences?.let { snapshot ->
                    val edit = prefs.edit().clear()
                    for ((key, value) in snapshot) when (value) {
                        is String -> edit.putString(key, value)
                        is Boolean -> edit.putBoolean(key, value)
                        is Int -> edit.putInt(key, value)
                        is Long -> edit.putLong(key, value)
                        is Float -> edit.putFloat(key, value)
                        is Set<*> -> edit.putStringSet(key, value.filterIsInstance<String>().toSet())
                        else -> error("Unsupported saved preference")
                    }
                    check(edit.commit() && prefs.all == snapshot)
                    if (savedFailure == null) LastConnectionFailure.clear() else LastConnectionFailure.remember(checkNotNull(savedFailure))
                }
                report.putBoolean("restored", true)
            } catch (error: Throwable) {
                outcome = Activity.RESULT_CANCELED
                report.putString("cleanupFailureClass", error.javaClass.simpleName)
            }
        }
        finish(outcome, report)
    }

    private fun probe(host: Activity, handle: Long, certificate: String): Bundle {
        val ready = CountDownLatch(1)
        var result: Bundle? = null
        val callback = object : ResultReceiver(Handler(Looper.getMainLooper())) {
            override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
                if (resultCode == Activity.RESULT_OK) result = resultData
                ready.countDown()
            }
        }
        val parcel = Parcel.obtain()
        val receiver = try {
            callback.writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            ResultReceiver.CREATOR.createFromParcel(parcel)
        } finally { parcel.recycle() }
        val requestCode = 8935
        val intent = Intent().setComponent(ComponentName(context.packageName, TeamsOwnedHttpsProbeActivity::class.java.name))
            .putExtra(TeamsOwnedHttpsProbeActivity.RECEIVER, receiver)
            .putExtra(TeamsOwnedHttpsProbeActivity.VPN_HANDLE, handle)
            .putExtra(TeamsOwnedHttpsProbeActivity.CERTIFICATE, certificate)
        runOnMainSync { host.startActivityForResult(intent, requestCode) }
        return try {
            check(ready.await(32, TimeUnit.SECONDS))
            checkNotNull(result)
        } finally { runOnMainSync { host.finishActivity(requestCode) } }
    }
}
