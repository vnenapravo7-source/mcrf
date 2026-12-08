package org.mcrf.client

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import java.io.DataInputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import org.json.JSONObject

/** Owned loopback peer on the emulator, or a private LAN peer on the dedicated phone fixture. */
open class VayDnsOwnedServiceInstrumentation : Instrumentation() {
    private var parameters = Bundle()

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        parameters = arguments ?: Bundle()
        start()
    }

    override fun onStart() {
        val context = targetContext
        val result = Bundle()
        var outcome = Activity.RESULT_CANCELED
        var phase = "scope"
        val preferences = context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE)
        var savedPreferences: Map<String, *>? = null
        var savedProfiles: Map<String, String>? = null
        val externalReady=java.io.File(context.filesDir,"dns-owned-probe.ready")
        val externalResult=java.io.File(context.filesDir,"dns-owned-probe.result")
        val current = McrfVpnService::class.java.getDeclaredField("currentService").apply { isAccessible = true }
        val core = McrfVpnService::class.java.getDeclaredField("core").apply { isAccessible = true }
        fun service() = current.get(null) as? McrfVpnService
        try {
            val isolated = this is IsolatedDnsOwnedServiceInstrumentation
            require(!isolated || context.packageName=="org.mcrf.client.onboardingfixture")
            val independent=isolated&&parameters.getString("independent")=="true"
            val strict=parameters.getString("ownerIsolation")=="true"
            check(!strict || independent)
            val peerHost = parameters.getString("peerHost")
            if (peerHost == null) {
                check(android.os.Build.HARDWARE in setOf("ranchu", "goldfish"))
            } else {
                check(independent && android.os.Build.MODEL == "SM-F741B")
                val octets = peerHost.split('.').map { it.toIntOrNull() }
                require(octets.size == 4 && octets.all { it != null && it in 0..255 })
                val address = InetAddress.getByAddress(octets.map { requireNotNull(it).toByte() }.toByteArray())
                require(address.isSiteLocalAddress) { "owned peer must be on a private LAN" }
            }
            check(service() == null && !McrfVpnService.hasActiveSession()) {"Existing VPN session in the fixture"}
            check(VpnService.prepare(context) == null) { "owned fixture VPN consent missing" }
            check(BuildConfig.NATIVE_ROUTER_PINS.isNotEmpty()) { "bundled router missing" }
            for (kind in if(isolated)emptyList() else listOf("sing-box", "steer")) {
                val installed = try {
                    context.packageManager.getApplicationInfo(EngineModules.packageName(kind), 0)
                    true
                } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
                    false
                }
                check(!installed) { "primary module installed in owned emulator: $kind" }
            }
            val resolverPort = parameters.getString("resolverPort")?.toIntOrNull()
                ?.takeIf { it in 1024..65535 } ?: error("invalid fixture resolver port")
            val kind = parameters.getString("transport", VayDnsProfile.KIND)
            require(kind in setOf(VayDnsProfile.KIND, "dnstt") || isolated&&kind==MasterDnsProfile.KIND)
            val cycles=parameters.getString("cycles")?.toIntOrNull()?:1
            require(cycles in 1..if(isolated)2 else 1)
            val endpoint="${peerHost ?: "10.0.2.2"}:$resolverPort"
            val raw = JSONObject().put("type", kind).put("name", "$kind owned fixture")
            if(kind==MasterDnsProfile.KIND)raw.put("domains",org.json.JSONArray().put("t.example.test"))
                .put("resolvers",org.json.JSONArray().put(endpoint)).put("encryption_method",5)
                .put("encryption_key","owned-master-key").put("workers",1)
            else {
                val key=requireNotNull(parameters.getString("publicKey"))
                require(key.matches(Regex("[0-9a-f]{64}")))
                raw.put("domain","t.example.test").put("key",key).put("udp",endpoint)
            }
            if (kind == VayDnsProfile.KIND) raw.put("username", "remote").put("password", "owned-password")
            val entry = when(kind) {
                VayDnsProfile.KIND -> VayDnsProfile.fromJson(raw.toString(),raw)
                MasterDnsProfile.KIND -> MasterDnsProfile.fromJson(raw.toString(),raw)
                else -> CarrierProfile.fromJson(raw.toString(),raw)
            }
            phase="module compatibility"
            val autonomous=BsNativeContract.carrierRouter(context,requireNotNull(entry.carrier),true)
            check(autonomous||isolated) {"Owned module does not advertise the autonomous underlay"}
            val selectedPrimary=if(autonomous)null else EngineUpdatePrimary.choiceId("sing-box")
            val expectedChoice=selectedPrimary?:BsNativeContract.CHOICE

            savedPreferences = preferences.all.toMap()
            savedProfiles = ProfileStore.snapshot(context)
            if(strict)VpnOwnerIsolation.migrateDefaultOff(preferences)
            ProfileStore(context, "preferences.enc").write("{}")
            val catalogue = Connections(context).apply { load(); add(raw.toString()); load() }
            val stored = catalogue.entries().single { it.id == entry.id }
            val source = ServerImport.build(listOf(stored), stored.id, false, 60, 50, "Cloudflare")
            ProfileStore(context).write(source.toString())
            check(preferences.edit().remove(ClientPrimarySelection.KEY).putBoolean("automatic", false)
                .putBoolean("catalogueProfile", true).putString("selected", stored.id)
                .putBoolean(BsDetectionMonitor.KEY, false).putBoolean("wantedRunning", false)
                .putBoolean(VpnOwnerIsolation.KEY,strict).commit())
            if(selectedPrimary!=null)ClientPrimarySelection.select(context,selectedPrimary)

            val handles=mutableSetOf<Long>()
            repeat(cycles) { cycle ->
                phase = "ordinary START ($expectedChoice) · attempt ${cycle+1}"
                val startedAt = SystemClock.elapsedRealtime()
                context.startForegroundService(Intent(context, McrfVpnService::class.java).setAction(McrfVpnService.START)
                    .putExtra("tun", true).putExtra("applyRoutes", false).putExtra("pendingWhitelists", true))
                val deadline = SystemClock.elapsedRealtime() + 25_000
                var worker: ClientPrimaryWorker? = null
                while (SystemClock.elapsedRealtime() < deadline) {
                    worker = service()?.let { core.get(it) as? ClientPrimaryWorker }
                    if (worker?.state == "RUNNING" && McrfVpnService.status.startsWith("VPN подключён")) break
                    Thread.sleep(50)
                }
                check(worker?.choiceId == expectedChoice && worker?.state == "RUNNING" &&
                    McrfVpnService.status.startsWith("VPN подключён")) { "worker did not reach ready state: ${McrfVpnService.status}" }
                if(strict) {
                    val scope=McrfVpnService::class.java.getDeclaredField("installedVpnScope").apply {isAccessible=true}
                    val applied=(scope.get(service()) as? Pair<*,*>)?.second as? VpnOwnerIsolation.Scope
                    check(applied?.strict==true) {"Owner isolation was requested but never applied to the VPN"}
                }

                result.putLong("attempt" + (cycle + 1) + "VpnReadyMs", SystemClock.elapsedRealtime() - startedAt)
                phase = "TUN through $kind to the owned peer"
                val connectivity = context.getSystemService(ConnectivityManager::class.java)
                val vpn = connectivity.allNetworks.single { network ->
                    connectivity.getNetworkCapabilities(network)?.let {
                        it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) && it.ownerUid == Process.myUid()
                    } == true
                }
                check(handles.add(vpn.networkHandle)) {"Restart reused the same Android VPN network"}
                if(independent) {
                    externalResult.delete()
                    val proof="${cycle+1}:${vpn.networkHandle}"
                    externalReady.writeText(proof)
                    val until=SystemClock.elapsedRealtime()+25_000
                    while(!externalResult.exists()&&SystemClock.elapsedRealtime()<until)Thread.sleep(100)
                    check(externalResult.isFile&&externalResult.readText()==proof) {"Independent Android app did not confirm the echo"}
                    externalReady.delete()
                }else {
                    val destination = InetAddress.getByAddress(byteArrayOf(198.toByte(), 51, 100, 7))
                    val payload = "OWNED".toByteArray(Charsets.US_ASCII)
                    Socket().use { socket ->
                        vpn.bindSocket(socket)
                        socket.soTimeout = 10_000
                        socket.connect(InetSocketAddress(destination, 443), 10_000)
                        socket.getOutputStream().write(payload)
                        val echoed = ByteArray(payload.size)
                        DataInputStream(socket.getInputStream()).readFully(echoed)
                        check(echoed.contentEquals(payload)) { "owned peer echo mismatch" }
                    }
                }
                result.putLong("attempt" + (cycle + 1) + "TrafficReadyMs", SystemClock.elapsedRealtime() - startedAt)
                check(ClientPrimarySelection.selected(context) == selectedPrimary)
                context.startService(Intent(context,McrfVpnService::class.java).setAction(McrfVpnService.STOP))
                val stopped=SystemClock.elapsedRealtime()+15_000
                while(service()!=null&&SystemClock.elapsedRealtime()<stopped)Thread.sleep(50)
                check(service()==null) {"Service did not retire before the next connection"}
            }
            result.putString("scope", "ordinary VPN START/STOP, $kind UDP resolver, TUN TCP echo, backend $expectedChoice, owner isolation=$strict, distinct VPN handles $handles")
            outcome = Activity.RESULT_OK
        } catch (error: Throwable) {
            result.putString("phase", phase)
            result.putString("failure", error.javaClass.simpleName + ": " + error.message)
        } finally {
            if(this is IsolatedDnsOwnedServiceInstrumentation&&context.packageName=="org.mcrf.client.onboardingfixture") {
                externalReady.delete()
                externalResult.delete()
            }
            if (savedProfiles != null && service() != null) {
                context.startService(Intent(context, McrfVpnService::class.java).setAction(McrfVpnService.STOP))
                val until = SystemClock.elapsedRealtime() + 15_000
                while (service() != null && SystemClock.elapsedRealtime() < until) Thread.sleep(50)
                if (service() != null) {
                    outcome = Activity.RESULT_CANCELED
                    result.putString("stop", "service did not retire")
                }
            }
            savedProfiles?.let { ProfileStore.replaceAll(context, it) }
            savedPreferences?.let { saved ->
                val edit = preferences.edit().clear()
                saved.forEach { (name, value) ->
                    when (value) {
                        is String -> edit.putString(name, value)
                        is Boolean -> edit.putBoolean(name, value)
                        is Int -> edit.putInt(name, value)
                        is Long -> edit.putLong(name, value)
                        is Float -> edit.putFloat(name, value)
                        is Set<*> -> edit.putStringSet(name, value.map { it as String }.toSet())
                        else -> error("unexpected preference type")
                    }
                }
                check(edit.commit())
            }
        }
        finish(outcome, result)
    }
}

class IsolatedDnsOwnedServiceInstrumentation : VayDnsOwnedServiceInstrumentation()
