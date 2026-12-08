package org.mcrf.client

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.ClipboardManager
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
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.EditText
import android.widget.TextView
import java.io.IOException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketException
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.util.Base64
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import org.json.JSONArray
import org.json.JSONObject

/** Isolated app and owned QA peers only. Host receipts prove which peers dialed each other. */
class OwnedTrojanChainInstrumentation : Instrumentation() {
    private lateinit var args: Bundle

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        args = arguments ?: Bundle()
        start()
    }

    override fun onStart() {
        val target = targetContext
        val result = Bundle()
        val prefs = target.getSharedPreferences("MainActivity", Context.MODE_PRIVATE)
        val manager = target.getSystemService(ConnectivityManager::class.java)
        var activity: Activity? = null
        var storedProfiles: Map<String, String>? = null
        var storedPrefs: Map<String, *>? = null
        var status = Activity.RESULT_CANCELED
        var phase = "scope"
        try {
            check(BuildConfig.DEBUG && BuildConfig.ISOLATED_UI_FIXTURE &&
                target.packageName == "org.mcrf.client.onboardingfixture") { "Isolated debug fixture package required" }
            check(!McrfVpnService.hasActiveSession() && vpnNetwork(manager) == null && VpnService.prepare(target) == null) {
                "The isolated VPN must be preapproved and quiescent"
            }
            val text = argument("labHost")
            val peer = InetAddresses.parseNumericAddress(text)
            check(peer is Inet4Address && peer.isSiteLocalAddress && peer.hostAddress == text) {
                "Owned lab peer must be a canonical private IPv4 address"
            }
            val emulator = Build.HARDWARE in setOf("ranchu", "goldfish")
            val testPhone = Build.MANUFACTURER.equals("samsung", true) && Build.MODEL == "SM-F741B"
            check(emulator || testPhone) { "Owned lab supports an emulator or the test Samsung only" }
            val ports = listOf("aPort", "bPort", "chainPort", "directPort", "defaultPort").map {
                argument(it).toInt().also { value -> check(value in 1024..65535) { "Owned lab port out of range: $it" } }
            }
            val (aPort, bPort, chainPort, directPort, defaultPort) = ports
            val scenario = argument("scenario")
            val usesDefaultExit = scenario in setOf("default-exit", "default-exit-a-down", "default-exit-b-down")
            check(usesDefaultExit || scenario in setOf("both", "a-down", "b-down", "dns-owner", "dns-selected", "single-entry")) {
                "Unknown owned lab scenario"
            }
            val exitProtocol = args.getString("exitProtocol", "trojan")
            check(exitProtocol == "trojan" || usesDefaultExit && exitProtocol in OwnedExitChainProfiles.regular)
            val entryProtocol = args.getString("entryProtocol", "trojan")
            val guardObservation = args.getString("guardObservation") == "true"
            check(!guardObservation || emulator && scenario == "default-exit" &&
                entryProtocol == "trojan" && exitProtocol == "trojan" && Build.VERSION.SDK_INT >= 29) {
                "Guard observation requires an isolated API 29+ emulator and the owned Trojan chain"
            }
            val carrierEntry = entryProtocol == VayDnsProfile.KIND
            val xrayEntry = entryProtocol == "xray-vless"
            val singleEntry = scenario == "single-entry"
            check(entryProtocol == "trojan" ||
                (carrierEntry || xrayEntry) && scenario == "default-exit" && exitProtocol == "trojan" ||
                usesDefaultExit && entryProtocol in OwnedExitChainProfiles.regular ||
                singleEntry && entryProtocol in setOf("vless-tcp", "vless-ws", "shadowsocks"))
            val entryUsesPackets = entryProtocol in OwnedExitChainProfiles.packet
            val exitUsesPackets = exitProtocol in OwnedExitChainProfiles.packet
            check(emulator || !entryUsesPackets && !exitUsesPackets) { "Packet-chain fixture is emulator-only" }
            val primary = args.getString("primary", "singbox")
            val steer = primary == "steer"
            val trustedExitUuid = args.getString("trustedExitUuid")
            val trustedSteerExit = trustedExitUuid != null && exitProtocol == "vless-tcp" &&
                trustedExitUuid.matches(Regex("[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}")) &&
                args.getString("ownedStartupControl") == "true"
            check(trustedExitUuid == null || trustedSteerExit && steer)
            check(primary == "singbox" || steer && emulator && usesDefaultExit && entryProtocol == "socks" &&
                (exitUsesPackets || trustedSteerExit)) {
                "Steer fixture requires an owned SOCKS5 entry and an approved exit"
            }
            val tcpPorts = ports.filterIndexed { index, _ ->
                (index != 0 || !carrierEntry && entryProtocol !in OwnedExitChainProfiles.udp) &&
                    (index != 1 || exitProtocol !in OwnedExitChainProfiles.udp)
            }
            check(tcpPorts.distinct().size == tcpPorts.size) { "Owned lab TCP endpoints must use distinct ports" }
            if (entryProtocol in OwnedExitChainProfiles.udp && exitProtocol in OwnedExitChainProfiles.udp)
                check(aPort != bPort) { "Owned lab UDP endpoints must use distinct ports" }
            val dnsScenario = scenario in setOf("dns-owner", "dns-selected")
            val runId = argument("runId")
            check(runId.matches(Regex("[a-f0-9]{32}"))) { "Invalid owned lab nonce" }
            val blocked = "blocked-$runId.example"
            val permitted = "allowed-$runId.example"
            val tls = trustedOrigin(argument("originCertificate"))
            check(manager.allNetworks.none { manager.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true }) {
                "Another system VPN is active"
            }

            phase = "seed"
            storedProfiles = ProfileStore.snapshot(target)
            storedPrefs = prefs.all.toMap()
            ExperienceModeStore(target).save(ExperienceMode.EXPERT)
            ProfileStore(target, "preferences.enc").write("{}")
            ProfileStore(target, "routing.enc").write("")
            if(xrayEntry)OptionalCoreStore(target).save(OptionalCoreSettings(xrayVlessDefault=true))
            val aLink = if (carrierEntry) {
                val key = argument("publicKey")
                check(key.matches(Regex("[a-f0-9]{64}")))
                JSONObject().put("type", VayDnsProfile.KIND).put("name", "Owned-chain-A")
                    .put("domain", "t.example.test").put("udp", "$text:$aPort").put("key", key)
                    .put("username", "remote").put("password", "owned-password").toString()
            } else OwnedExitChainProfiles.link(if (xrayEntry) "vless-tcp" else entryProtocol, text, aPort, "A", args)
            val bLink = if (trustedSteerExit)
                "vless://$trustedExitUuid@85.31.149.54:56035?security=tls&sni=kotopopo.shop#Owned-QuickServ-exit"
            else OwnedExitChainProfiles.link(exitProtocol, text, bPort, "B", args)
            val aId = ServerImport.read(aLink).single().id
            val bId = ServerImport.read(bLink).single().id
            val catalogue = Connections(target).apply { load(); add(aLink); add(bLink); load() }
            val entries = catalogue.entries().filter { it.id == aId || it.id == bId }
            val a = entries.single { it.id == aId }
            val b = entries.single { it.id == bId }
            check(RouteServerPlan.chainEligible(b) || exitUsesPackets && RouteServerPlan.wireGuardExitEligible(b))
            check(if (carrierEntry) BsNativeContract.routerTransport(target, requireNotNull(a.carrier), true)
                else RouteServerPlan.chainEligible(a) || entryUsesPackets && RouteServerPlan.wireGuardExitEligible(a))
            phase = "seed-routing"
            val routes = RoutingStore(target).apply { load() }
            val candidate = routes.snapshot().apply {
                put("defaultTarget", "proxy")
                val rules = JSONArray().put(route("owned-direct", "direct", text, directPort))
                if (usesDefaultExit) put(RouteServerPlan.DEFAULT_EXIT, b.id)
                else if (dnsScenario) {
                    put("advancedDns", AdvancedDnsConfig.defaults().put("enabled", true).put("fakeIp", true)
                        .put("answers", "192.0.2.25 $blocked\n192.0.2.26 $permitted"))
                    val selected = if (scenario == "dns-selected") target.packageName else "org.mcrf.client.onboardingfixture.test"
                    rules.put(JSONObject().put("id", "fixture-dns-owner").put("name", "DNS owner")
                        .put("text", "app:$selected\n$blocked").put("mode", "in-apps")
                        .put("target", "block").put(AppDestinationTimeout.KEY, true))
                } else if(!singleEntry)rules.put(route("owned-chain", "proxy", text, chainPort).put(RouteServerPlan.KEY, b.id)
                    .put(RouteServerPlan.VIA_CURRENT, true))
                put("rules", rules)
            }
            routes.save(candidate)
            val state = routes.snapshot()
            check(RouteServerPlan.hasChain(state) == (!dnsScenario && !singleEntry)) { "Saved Expert routes lost their expected chain state" }
            phase = "seed-profile"
            val generated = ServerImport.build(listOf(a), a.id, false, 60, 50, "Cloudflare")
            DnsConfig.applyGenerated(generated, state.getJSONObject("globalDns"))
            val bridge = if (carrierEntry) RouteServerPlan.CarrierEntry(ServerImport.tag(a), 1) else null
            val plan = RouteServerPlan(state, entries, bridge, singBoxPacketExit = entryUsesPackets || exitUsesPackets)
            val compiled = RouteRules.applyWithPlan(ProfileConfig.build(generated.toString(), true, 10808),
                state, true, emptyMap(), emptySet(), false, plan, implicitBootstrapTags=ServerBootstrapDns.implicitTags(entries))
            plan.requireChainedTopology(compiled, ServerImport.tag(a))
            if(xrayEntry)check(OptionalCorePlan(compiled,OptionalCoreStore(target).load()).chainEntryTag==ServerImport.tag(a))
            if (steer) SteerDefaultExitPlan.preflight(target, generated, state, a, b, true)
            ProfileStore(target).write(generated.toString())

            VpnOwnerIsolation.migrateDefaultOff(prefs)
            check(prefs.edit().putBoolean(VpnOwnerIsolation.KEY, false)
                .putBoolean("automatic", false).putBoolean("catalogueProfile", true).putString("selected", a.id)
                .putBoolean("wantedRunning", false).putBoolean(BsDetectionMonitor.KEY, false)
                .putBoolean(PrimaryFallbackPolicy.KEY, false)
                .putBoolean(ClientPrimarySelection.DUAL_CONFIRMED, true)
                .putBoolean(ClientPrimarySelection.DNS_MODEL_V2_ACCEPTED, true).commit())
            ClientPrimarySelection.select(target, primary)
            activity = startActivitySync(Intent(target, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("test_no_prompts", true))

            phase = "underlay"
            await(8_000) { labUnderlay(target, manager, peer, testPhone) != null }
            requireNotNull(labUnderlay(target, manager, peer, testPhone)) {
                if (testPhone) "No visible physical Wi-Fi with an on-link route to the owned lab"
                else "The foreground emulator has no visible physical network"
            }
            check(manager.allNetworks.none { manager.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true }) {
                "Another system VPN appeared before the owned lab could start"
            }
            phase = "start"
            if (steer) {
                if (args.getString("ownedStartupControl") == "true") {
                    McrfVpnService.ownedChainStartupControl=McrfVpnService.Companion.OwnedChainStartupControl(
                        "https://$text:$defaultPort/$runId/startup",tls.socketFactory
                    )
                }
                ClientEvents.record(target, "Fixture", "owned-steer-before-$runId")
            }
            val startedAt = SystemClock.elapsedRealtime()
            target.startForegroundService(Intent(target, McrfVpnService::class.java).setAction(McrfVpnService.START)
                .putExtra("tun", true).putExtra("applyRoutes", true))
            await(25_000) { McrfVpnService.status.startsWith("VPN подключён") && vpnNetwork(manager) != null }
            check(McrfVpnService.status.startsWith("VPN подключён")) { LastConnectionFailure.detail() ?: McrfVpnService.status }
            if (steer) {
                fun steerConfirmed() = ClientEvents.read(target).substringAfter("owned-steer-before-$runId", "")
                    .contains("Вход Steer подключён через маршрутизацию БС с отдельным сервером выхода.")
                await(4_000, ::steerConfirmed)
                check(steerConfirmed()) { "The VPN did not confirm the selected Steer chain" }
            }
            result.putLong("vpnReadyMs", SystemClock.elapsedRealtime() - startedAt)
            val session = requireNotNull(McrfVpnService.liveConnectionSession()) { "No live isolated service session" }
            val handles = linkedSetOf<Long>()
            fun traffic(label: String, port: Int, expectFailure: Boolean = false) {
                phase = "traffic-$scenario-$label-bind"
                // Binding must succeed before a transport error may count as a closed chain.
                val (vpn, socket) = bindOwnedSocket(manager, session)
                socket.use {
                    handles.add(vpn.networkHandle)
                    phase = "traffic-$scenario-$label-https"
                    val outcome = runCatching { request(it, peer, port, "/$runId/$label", tls) }
                    check(McrfVpnService.liveConnectionSession() == session && vpnNetwork(manager) == vpn) {
                        "Owned VPN or service session changed during HTTPS"
                    }
                    if (expectFailure) check(outcome.exceptionOrNull() is IOException) {
                        "Chain traffic did not fail with the selected peer down"
                    } else {
                        outcome.getOrThrow()
                        result.putLong(label + "HttpsReadyMs", SystemClock.elapsedRealtime() - startedAt)
                    }
                }
            }

            if (dnsScenario) {
                val vpn = requireNotNull(vpnNetwork(manager))
                fun frameworkLookup(name: String, expectedAddress: String): Boolean {
                    phase = if (name == permitted) "dns-allowed" else "dns-blocked"
                    val query = PacketDnsWire.query(name, 1, java.security.SecureRandom().nextInt(65536))
                    val request = java.util.concurrent.CompletableFuture<ByteArray>()
                    val cancellation = android.os.CancellationSignal()
                    try {
                        @android.annotation.SuppressLint("WrongConstant")
                        val flags = android.net.DnsResolver.FLAG_NO_CACHE_LOOKUP or android.net.DnsResolver.FLAG_NO_CACHE_STORE
                        android.net.DnsResolver.getInstance().rawQuery(vpn, query, flags,
                            java.util.concurrent.Executor { it.run() }, cancellation,
                            object : android.net.DnsResolver.Callback<ByteArray> {
                                override fun onAnswer(answer: ByteArray, rcode: Int) { request.complete(answer) }
                                override fun onError(error: android.net.DnsResolver.DnsException) {
                                    request.completeExceptionally(error)
                                }
                            })
                        val response = try { request.get(5, java.util.concurrent.TimeUnit.SECONDS) }
                        catch (_: java.util.concurrent.TimeoutException) { null }
                        catch (error: java.util.concurrent.ExecutionException) {
                            if (error.cause !is android.net.DnsResolver.DnsException) throw error
                            null
                        }
                        check(McrfVpnService.liveConnectionSession() == session && vpnNetwork(manager) == vpn)
                        val addresses = response?.let { PacketDnsWire.addresses(query, it) }.orEmpty()
                        if (response != null && addresses.isNotEmpty() && name == blocked) {
                            val ttl = PacketDnsWire.response(query, response).cacheSeconds
                            result.putInt("targetDnsCacheSeconds", ttl)
                            check(ttl == 0) { "Target DNS answer could be reused by Android across apps" }
                        }
                        check(addresses.isEmpty() || addresses.any { it.hostAddress == expectedAddress }) {
                            "Framework returned a different address than the owned DNS fixture"
                        }
                        return addresses.isNotEmpty()
                    } finally { cancellation.cancel() }
                }
                val lookup = frameworkLookup(blocked, "192.0.2.25")
                val unrelated = frameworkLookup(permitted, "192.0.2.26")
                result.putString("dns", "selected_app=${scenario == "dns-selected"}; target_ip=$lookup; unrelated_ip=$unrelated")
                check(unrelated && lookup == (scenario == "dns-owner")) { "Android resolver did not preserve the per-application DNS decision" }
            }
            if (scenario in setOf("both", "a-down", "b-down")) traffic("chain", chainPort, expectFailure = scenario != "both")
            if (scenario == "both" || usesDefaultExit || singleEntry)
                traffic("default", defaultPort, expectFailure = usesDefaultExit && scenario != "default-exit")
            traffic("direct", directPort)
            if (guardObservation) {
                phase = "guard-observation"
                verifyGuardObservation(activity as MainActivity, manager, session, peer, defaultPort, tls)
                result.putString("guardObservation", "MISSING_CURRENT_STALE_PASS")
            }
            result.putString("vpnHandles", handles.joinToString())
            result.putString("result", "ANDROID_TRAFFIC_PASS_VALIDATE_HOST_RECEIPTS")
            result.putString("scenario", scenario)
            result.putString("exitProtocol", exitProtocol)
            result.putString("entryProtocol", entryProtocol)
            result.putString("primary", primary)
            status = Activity.RESULT_OK
        } catch (error: Throwable) {
            result.putString("phase", phase)
            result.putString("failure", error.javaClass.simpleName + ": " + error.message?.take(200))
        } finally {
            McrfVpnService.ownedChainStartupControl=null
            val baseline = storedProfiles
            if (baseline != null) {
                val retired = runCatching {
                    target.startService(Intent(target, McrfVpnService::class.java).setAction(McrfVpnService.STOP))
                    await(15_000) { !McrfVpnService.hasActiveSession() && vpnNetwork(manager) == null }
                    check(!McrfVpnService.hasActiveSession() && vpnNetwork(manager) == null)
                    activity?.let { host -> runOnMainSync { host.finish() } }
                    ProfileStore.replaceAll(target, baseline)
                    val editor = prefs.edit().clear()
                    storedPrefs.orEmpty().forEach { (key, value) ->
                        when (value) {
                            is Boolean -> editor.putBoolean(key, value)
                            is String -> editor.putString(key, value)
                            is Long -> editor.putLong(key, value)
                            is Int -> editor.putInt(key, value)
                            is Float -> editor.putFloat(key, value)
                            is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
                        }
                    }
                    check(editor.commit())
                }
                if (retired.isFailure) {
                    result.putString("cleanup", "Retirement or restoring isolated preferences failed")
                    status = Activity.RESULT_CANCELED
                }
            }
        }
        finish(status, result)
    }

    private fun argument(name: String): String = requireNotNull(args.getString(name)) { "Missing owned fixture argument $name" }

    private fun verifyGuardObservation(
        activity: MainActivity,
        manager: ConnectivityManager,
        session: LiveConnectionSession,
        peer: Inet4Address,
        port: Int,
        tls: SSLContext,
    ) {
        fun <T> onMain(action: () -> T): T {
            var result: Result<T>? = null
            runOnMainSync { result = runCatching(action) }
            return checkNotNull(result).getOrThrow()
        }
        fun views(root: View): Sequence<View> = sequence {
            yield(root)
            if (root is ViewGroup) for (index in 0 until root.childCount) yieldAll(views(root.getChildAt(index)))
        }
        fun visibleViews() = WindowInspector.getGlobalWindowViews().asReversed().asSequence()
            .flatMap(::views).filter { it.isShown && it.hasWindowFocus() }
        fun waitForStatus(expected: String) {
            fun displayed() = onMain {
                visibleViews().filterIsInstance<TextView>().any {
                    it.tag == "guard-external-tls-status" && expected in it.text
                }
            }
            await(8_000, ::displayed)
            check(displayed()) { "Guard did not display the expected observation status: $expected" }
        }
        fun clickText(expected: String) {
            fun click() = onMain {
                visibleViews().filterIsInstance<TextView>().firstOrNull {
                    it.isClickable && it.text.toString() == expected
                }?.performClick() == true
            }
            var clicked = false
            await(8_000) {
                if (!clicked) clicked = click()
                clicked
            }
            check(clicked) { "Guard action did not become available: $expected" }
        }
        onMain { GuardUi.show(activity) {} }
        waitForStatus("TLS ещё не проверен")
        onMain {
            check(visibleViews().first { it.tag == "guard-external-tls-observation" }.performClick())
        }
        val clipboard = checkNotNull(activity.getSystemService(ClipboardManager::class.java))
        val previous = onMain { clipboard.primaryClip }
        clickText("Скопировать код")
        val code = onMain {
            val clip = checkNotNull(clipboard.primaryClip)
            val current = clip.getItemAt(0).text.toString()
            if (previous == null) clipboard.clearPrimaryClip() else clipboard.setPrimaryClip(previous)
            check(current.matches(Regex("[a-f0-9-]{36}"))) { "Guard did not provide an observation code" }
            current
        }
        fun https(path: String): String {
            val (vpn, socket) = bindOwnedSocket(manager, session)
            val body = socket.use { fetch(it, peer, port, path, tls) }
            check(McrfVpnService.liveConnectionSession() == session && vpnNetwork(manager) == vpn)
            return body
        }
        val marker = "/$code/observation"
        check(https(marker) == marker) { "Owned origin did not receive the Guard code through HTTPS" }
        val summary = https("/$code/summary")
        check(summary == "MCRF-TLS1 $code OUTER_ONLY 1") { "Independent TLS observation did not match the live request" }
        onMain { visibleViews().filterIsInstance<EditText>().first().setText(summary) }
        clickText("Принять сводку")
        waitForStatus("Контрольный HTTPS-запрос прошёл. В точке наблюдения был виден только TLS туннеля.")
        check(McrfVpnService.liveConnectionSession() == session)
        activity.startService(Intent(activity, McrfVpnService::class.java).setAction(McrfVpnService.STOP))
        await(15_000) { !McrfVpnService.hasActiveSession() && vpnNetwork(manager) == null }
        check(!McrfVpnService.hasActiveSession() && vpnNetwork(manager) == null)
        waitForStatus("Сводка устарела")
    }

    private fun route(id: String, target: String, peer: String, port: Int): JSONObject =
        JSONObject().put("id", id).put("name", id).put("mode", "addresses").put("text", "")
            .put("target", target).put("enabled", true).put("nativeMatch",
                JSONObject().put("ip_cidr", JSONArray().put("$peer/32")).put("port", JSONArray().put(port)))

    private fun labUnderlay(target: Context, manager: ConnectivityManager, peer: Inet4Address, testPhone: Boolean): Network? {
        val physical = DirectAccessCheck.physical(target, allowSuspended = false)
        if (!testPhone) return physical
        fun onLink(network: Network): Boolean {
            val caps = manager.getNetworkCapabilities(network) ?: return false
            val links = manager.getLinkProperties(network) ?: return false
            return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED) &&
                links.linkAddresses.none { it.address == peer } &&
                links.routes.any { !it.hasGateway() && it.destination.prefixLength > 0 && it.matches(peer) }
        }
        return physical?.takeIf(::onLink) ?: manager.allNetworks.firstOrNull(::onLink)
    }

    private fun vpnNetwork(manager: ConnectivityManager): Network? = manager.allNetworks.singleOrNull { network ->
        manager.getNetworkCapabilities(network)?.let {
            it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) && it.ownerUid == Process.myUid()
        } == true
    }

    private fun trustedOrigin(encoded: String): SSLContext {
        check(encoded.length in 32..8192)
        val input = Base64.getDecoder().decode(encoded)
        val certificate = input.inputStream().use { CertificateFactory.getInstance("X.509").generateCertificate(it) }
        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setCertificateEntry("owned-origin", certificate)
        }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }
        return SSLContext.getInstance("TLS").apply { init(null, trust.trustManagers, null) }
    }

    private fun bindOwnedSocket(manager: ConnectivityManager, session: LiveConnectionSession): Pair<Network, Socket> {
        val deadline = SystemClock.elapsedRealtime() + 8_000
        var lastBindingFailure: SocketException? = null
        while (SystemClock.elapsedRealtime() < deadline) {
            check(McrfVpnService.liveConnectionSession() == session && McrfVpnService.ownsSystemTunnel()) {
                "The isolated service lost the VPN session while admitting a socket"
            }
            val vpn = vpnNetwork(manager)
            if (vpn != null) {
                val socket = Socket()
                var admitted = false
                try {
                    vpn.bindSocket(socket)
                    if (vpnNetwork(manager) == vpn && McrfVpnService.liveConnectionSession() == session) {
                        admitted = true
                        return vpn to socket
                    }
                } catch (error: SocketException) {
                    // NetworkAgent visibility can precede netd UID admission. Re-resolve
                    // the isolated owner's VPN only, before connecting or sending a nonce.
                    val detail = error.message.orEmpty()
                    if ("EPERM" !in detail && "ENONET" !in detail) throw error
                    lastBindingFailure = error
                } finally {
                    if (!admitted) socket.close()
                }
            }
            Thread.sleep(100)
        }
        throw IOException("No owned VPN socket admitted within 8s: ${lastBindingFailure?.message ?: "VPN not visible"}")
    }

    private fun request(socket: Socket, address: Inet4Address, port: Int, path: String, tls: SSLContext) {
        check(fetch(socket, address, port, path, tls) == path) { "Owned HTTPS response nonce mismatch" }
    }

    private fun fetch(socket: Socket, address: Inet4Address, port: Int, path: String, tls: SSLContext): String {
        socket.connect(InetSocketAddress(address, port), 4500)
        socket.soTimeout = 4500
        val host = requireNotNull(address.hostAddress)
        (tls.socketFactory.createSocket(socket, host, port, true) as SSLSocket).use { secure ->
            secure.sslParameters = secure.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
            secure.startHandshake()
            secure.outputStream.write("GET $path HTTP/1.1\r\nHost: $host\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
            val response = secure.inputStream.bufferedReader(Charsets.US_ASCII)
            check(response.readLine()?.startsWith("HTTP/1.0 200") == true) { "Unexpected owned HTTPS status" }
            while (!response.readLine().isNullOrEmpty()) { /* skip owned origin response headers */ }
            return response.readText()
        }
    }

    private fun await(timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (!condition() && SystemClock.elapsedRealtime() < deadline) Thread.sleep(50)
    }
}
