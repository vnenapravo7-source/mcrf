package org.mcrf.client

import android.app.Instrumentation
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.widget.TextView
import org.json.JSONObject
import java.net.URL
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory

/** Only the disposable fixture; TLS trust is pinned to the invocation's local QA certificate. */
class SubscriptionNetworkInstrumentation:Instrumentation(){
    private var args=Bundle()
    override fun onCreate(arguments:Bundle?){super.onCreate(arguments);args=arguments?:Bundle();start()}
    private fun main(action:()->Unit){var error:Throwable?=null;runOnMainSync {try{action()}catch(t:Throwable){error=t}};error?.let {throw it};waitForIdleSync()}
    override fun onStart(){
        val report=Bundle();var activity:MainActivity?=null
        try{
            check(targetContext.packageName=="org.mcrf.client.onboardingfixture")
            if(args.getString("mode")=="bs-methods-ui"){
                report.putString("result",BsMethodsDeviceChecks.run(this));finish(android.app.Activity.RESULT_OK,report);return
            }
            if(args.getString("mode")=="wdtt-envelope"){
                report.putString("result",WdttEnvelopeDeviceChecks.run(this,requireNotNull(args.getString("fixture"))))
                finish(android.app.Activity.RESULT_OK,report)
                return
            }
            if(args.getString("mode")=="primary-choice-recovery"){
                report.putString("result",PrimaryChoiceRecoveryDeviceChecks.run(this));finish(android.app.Activity.RESULT_OK,report);return
            }
            if(args.getString("mode")=="engine-gate-recovery"){
                report.putString("result",EngineGateRecoveryDeviceChecks.run(this,args.getString("catalogueFixture"),args.getString("processRecovery")=="true"));finish(android.app.Activity.RESULT_OK,report);return
            }
            if(args.getString("mode")=="vk-global-entry"){
                report.putString("result",VkCallEntryModeDeviceChecks.run(this));finish(android.app.Activity.RESULT_OK,report);return
            }
            if(args.getString("mode")=="vk-upgrade-ui"){
                report.putString("result",VkUpgradeNoticeDeviceChecks.run(this));finish(android.app.Activity.RESULT_OK,report);return
            }
            if(args.getString("mode")=="bs-form-spacing"){
                report.putString("result",BsFormSpacingDeviceChecks.run(this));finish(android.app.Activity.RESULT_OK,report);return
            }
            if(args.getString("mode")=="carrier-forced-retirement"){
                report.putString("result",CarrierRetirementDeviceChecks.run(this));finish(android.app.Activity.RESULT_OK,report);return
            }
            if(args.getString("mode")=="full-xray-import-ui"){
                report.putString("result",FullXrayImportUiDeviceChecks.run(this,requireNotNull(args.getString("fixture"))));finish(android.app.Activity.RESULT_OK,report);return
            }
            if(args.getString("mode")=="deploy-status"){
                report.putString("result",DeployStatusDeviceChecks.run(this));finish(android.app.Activity.RESULT_OK,report);return
            }
            if(args.getString("mode")=="edge-widths"){
                report.putString("result",EdgePanelWidthDeviceChecks.run(this))
                finish(android.app.Activity.RESULT_OK,report)
                return
            }
            if(args.getString("mode")=="vk-long-access-live"){
                report.putString("result",VkLongAccessDeviceChecks.run(this));finish(android.app.Activity.RESULT_OK,report);return
            }
            if(args.getString("mode")=="vk-browser-session"){
                report.putString("result",VkBrowserSessionDeviceChecks.run(this));finish(android.app.Activity.RESULT_OK,report);return
            }
            if(args.getString("mode")=="manual-bs-foreground-live"){
                report.putString("result",ManualBsForegroundDeviceChecks.run(this,requireNotNull(args.getString("fixture")),args.getString("probeOnly")=="true",args.getString("teams")=="true",args.getString("numeric")=="true"));finish(android.app.Activity.RESULT_OK,report);return
            }
            if(args.getString("mode")=="owned-root-force"){
                report.putString("result",CarrierOwnedRootDeviceChecks.run(this));finish(android.app.Activity.RESULT_OK,report);return
            }
            if(args.getString("mode")=="engine-recovery-ui"){
                report.putString("result",EngineRecoveryDeviceChecks.run(this));finish(android.app.Activity.RESULT_OK,report);return
            }
            if(args.getString("mode")=="uot-matrix"){
                report.putString("result",UdpOverTcpDeviceChecks.run(this))
                finish(android.app.Activity.RESULT_OK,report)
                return
            }
            if(args.getString("mode")=="uot-traffic"){
                report.putString("result",UdpOverTcpTrafficDeviceChecks.run(this))
                finish(android.app.Activity.RESULT_OK,report)
                return
            }
            if(args.getString("mode")=="remote-uot-traffic"){
                report.putString("result",RemoteUotTrafficDeviceChecks.run(this,requireNotNull(args.getString("fixture")),args.getString("sniff")=="true"))
                finish(android.app.Activity.RESULT_OK,report)
                return
            }
            if(args.getString("mode")=="remote-uot-vpn"){
                report.putString("result",RemoteUotVpnDeviceChecks.run(this,requireNotNull(args.getString("fixture")),args.getString("protocol"),args.getString("uot")))
                finish(android.app.Activity.RESULT_OK,report)
                return
            }
            if(args.getString("mode")=="full-xray-vpn"){
                report.putString("result",FullXrayVpnDeviceChecks.run(this,requireNotNull(args.getString("fixture"))));finish(android.app.Activity.RESULT_OK,report);return
            }
            if(args.getString("mode")=="large-profile-import-ui"){
                report.putString("result",LargeProfileImportDeviceChecks.run(this,args.getString("hold")=="true"));finish(android.app.Activity.RESULT_OK,report);return
            }
            if(args.getString("mode")=="remote-uot-wrong-password"){
                report.putString("result",RemoteUotNegativeDeviceChecks.run(this,requireNotNull(args.getString("fixture"))));finish(android.app.Activity.RESULT_OK,report);return
            }
            if(args.getString("mode")=="subscription-compat-import"){
                report.putString("result",SubscriptionCompatImportDeviceChecks.run(this,requireNotNull(args.getString("fixture")),requireNotNull(args.getString("agent")),
                    requireNotNull(args.getString("apksha256")),requireNotNull(args.getString("sourcesha256")),requireNotNull(args.getString("abi"))))
                finish(android.app.Activity.RESULT_OK,report);return
            }
            if(args.getString("mode")=="full-xray-subscription"){
                report.putString("result",FullXraySubscriptionDeviceChecks.run(this,requireNotNull(args.getString("fixture")),
                    requireNotNull(args.getString("apksha256")),requireNotNull(args.getString("sourcesha256")),requireNotNull(args.getString("abi"))))
                finish(android.app.Activity.RESULT_OK,report)
                return
            }
            if (args.getString("mode") == "xray-service-cycle") {
                verifyXrayServiceCycle()
                report.putString("result", if (args.getString("live") == "true") "XRAY_SERVICE_LIVE_DNS_STOP_RECONNECT_PASS" else "XRAY_SERVICE_VPN_DNS_STOP_RECONNECT_PASS")
                finish(android.app.Activity.RESULT_OK, report)
                return
            }
            if (args.getString("mode") == "xray-worker-plan") {
                val fakeIp = args.getString("fakeIp") == "true"
                val abi = requireNotNull(args.getString("abi"))
                val suppliedDigest = requireNotNull(args.getString("apksha256"))
                val moduleVersion = args.getString("moduleVersion")?.toLong() ?: 1L
                val commit = "e662c22ab1096883c4df200a0e8068a89da04df1"
                val source = args.getString("sourcesha256") ?: "7aa8b4d7211d8161a657b5b5d96dd40131218b563494e9af5784043c06c84ace"
                val kind = ClientXrayPrimaryIdentity.KIND
                val tag = EnginePackage.ANDROID_STABLE_RELEASE
                val name = requireNotNull(ClientXrayPrimaryIdentity.assetName(abi))
                val installed = targetContext.packageManager.getApplicationInfo(ClientXrayPrimaryIdentity.PACKAGE, 0)
                val archive = java.io.File(installed.sourceDir)
                val asset = JSONObject().put("name", name).put("state", "uploaded")
                    .put("size", archive.length()).put("digest", "sha256:$suppliedDigest")
                    .put("browser_download_url", "https://github.com/${EnginePackage.REPOSITORY}/releases/download/$tag/$name")
                    .put("label", "mcrf-source-commit=$commit; mcrf-source-sha256=$source; mcrf-version-code=$moduleVersion")
                val selected = EnginePackage.find(org.json.JSONArray().put(JSONObject().put("tag_name", tag)
                    .put("assets", org.json.JSONArray().put(asset))), abi, kind)
                val pin = selected.xrayPrimaryPin()
                check(EnginePackages.exactInstalledReceipt(targetContext, selected))
                check(!EnginePackages.exactInstalledReceipt(targetContext, selected.copy(sourceSha256 = "0".repeat(64))))
                ClientXrayPrimaryLoader.verifyArchive(targetContext, archive, pin)
                report.putString("catalogueAdmission", "Exact same-signer per-ABI receipt accepted; wrong source digest rejected")
                val snapshot = JSONObject("""{
                    "mode":"vpn",
                    "inbounds":[{"type":"tun","stack":"gvisor","address":["10.89.0.2/32","fd00:89::2/128"],
                        "mtu":1400,"auto_route":true,"strict_route":true,"route_address":["0.0.0.0/0","::/0"],"dns_mode":"passthrough"}],
                    "outbounds":[{"type":"vless","tag":"proxy","server":"192.0.2.1","server_port":443,
                        "uuid":"00112233-4455-6677-8899-aabbccddeeff",
                        "tls":{"enabled":true,"insecure":false,"server_name":"owned.example.test"}}],
                    "route":{"final":"proxy","rules":[]},
                    "dns":{"mode":"passthrough","outbound":"proxy","servers":["192.0.2.53"]}
                }""")
                if (fakeIp) {
                    snapshot.getJSONArray("inbounds").getJSONObject(0).put("dns_mode", "fakeip")
                    snapshot.getJSONObject("dns").put("mode", "fakeip").put("fakeIpv6", true)
                }
                val projected = ClientXrayPrimaryProjection.prepare(snapshot, false)
                ClientPrimaryWorker.connectXray(targetContext, SystemClock.elapsedRealtimeNanos().coerceAtLeast(1L), pin).use { worker ->
                    val vpn = org.mcrf.engine.spi.v1.Engine.Mode.VPN
                    val proxy = org.mcrf.engine.spi.v1.Engine.Mode.PROXY
                    check(!worker.validate(projected.profileJson, projected.settingsJson, proxy).supported)
                    check(worker.validate(projected.profileJson, projected.settingsJson, vpn).supported)
                    projected.verifyTunPlan(JSONObject(worker.tunPlan(projected.profileJson, projected.settingsJson, vpn)))
                }
                if (fakeIp) {
                    val engine = ClientXrayPrimaryLoader.load(targetContext, pin)
                    val accepted = engine.validate(projected.profileJson, projected.settingsJson)
                    check(accepted.supported)
                    XrayPrimaryTunOwnershipChecks.verifyFakeDns(targetContext, engine, projected.profileJson, projected.settingsJson, accepted)
                }
                val preferences = targetContext.getSharedPreferences("MainActivity", 0)
                val receipts = targetContext.getSharedPreferences("xray-primary-receipts", 0)
                val previous = preferences.getString(ClientPrimarySelection.KEY, null)
                val previousReceipt = receipts.getString(moduleVersion.toString(), null)
                try {
                    ClientXrayPrimaryReceipt.remember(targetContext, selected)
                    ClientPrimarySelection.select(targetContext, kind, checkTrafficChoice=false)
                    check(ClientPrimarySelection.selected(targetContext) == kind)
                    report.putString("selection", "Xray selected as primary with a verified catalogue receipt")
                } finally {
                    check(preferences.edit().putString(ClientPrimarySelection.KEY, previous).commit())
                    check(receipts.edit().putString(moduleVersion.toString(), previousReceipt).commit())
                }
                report.putString("result", if (fakeIp) "XRAY_FAKEDNS_TUN_PASS" else "XRAY_ISOLATED_WORKER_PLAN_PASS")
                finish(android.app.Activity.RESULT_OK, report)
                return
            }
            if(args.getString("mode")=="servers-opening"){
                measureServersOpening(report)
                finish(android.app.Activity.RESULT_OK,report)
                return
            }
            if(args.getString("mode") in setOf("probe-xpnet","probe-xpnet-admission","probe-xpnet-native-config","probe-xpnet-xray","probe-xpnet-command-ab","probe-xpnet-trojan-peers")){
                if(args.getString("openBeforeProbe")=="true"){
                    check(args.getString("mode")=="probe-xpnet"&&args.getString("persistFresh")=="true")
                    val host=startActivitySync(Intent(targetContext,MainActivity::class.java).putExtra("test_no_prompts",true)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
                    activity=host
                    val ready=SystemClock.elapsedRealtime()+15_000
                    while(host.working()&&SystemClock.elapsedRealtime()<ready)Thread.sleep(40)
                    check(!host.working()){"Test activity did not finish loading the catalogue"}
                }
                probeXpnet(report)
                report.putString("result","COMPLETE")
                finish(android.app.Activity.RESULT_OK,report)
                return
            }
            if(args.getString("mode")=="probe-round"){
                ProbeRoundDeviceChecks.run(this,report)
                finish(android.app.Activity.RESULT_OK,report)
                return
            }
            if(args.getString("mode")=="probe-deadline"){
                ProbeDeadlineDeviceChecks.run(this,report,args.getString("pingDeadline")?.let(PingDeadline::valueOf) ?: PingDeadline.SEVEN)
                report.putString("result","PASS")
                finish(android.app.Activity.RESULT_OK,report)
                return
            }
            if(args.getString("mode")=="logs-concurrency") {
                logsConcurrency()
                report.putString("result","PASS: parallel single events, batches and reads persisted all 96 events")
                finish(android.app.Activity.RESULT_OK,report)
                return
            }
            if(args.getString("mode")=="primary-backup"){
                primaryBackup(report)
                finish(android.app.Activity.RESULT_OK,report)
                return
            }
            if(args.getString("mode")=="primary-backup-traffic"){
                PrimaryBackupTrafficDeviceCheck.run(targetContext,args,report,::main)
                finish(android.app.Activity.RESULT_OK,report)
                return
            }
            if(args.getString("mode")=="primary-xray-physical-https"){
                PrimaryBackupTrafficDeviceCheck.runPhysicalXrayHttps(targetContext,report,::main)
                finish(android.app.Activity.RESULT_OK,report)
                return
            }
            if (args.getString("mode") == "fixture-vpn-consent") {
                check(BuildConfig.ISOLATED_UI_FIXTURE)
                android.net.VpnService.prepare(targetContext)?.let { consent ->
                    val host = startActivitySync(Intent(targetContext, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("test_no_prompts", true)) as MainActivity
                    activity = host
                    main { host.startActivityForResult(consent, 8832) }
                    val end = SystemClock.elapsedRealtime() + 40_000
                    while (android.net.VpnService.prepare(targetContext) != null && SystemClock.elapsedRealtime() < end)
                        SystemClock.sleep(150)
                    check(android.net.VpnService.prepare(targetContext) == null) { "Approve the Android VPN consent prompt" }
                }
                report.putString("result", "PASS: Android VPN consent granted")
                finish(android.app.Activity.RESULT_OK, report)
                return
            }
            if(args.getString("mode")=="first-engine-install") {
                firstEngineInstall(report)
                finish(android.app.Activity.RESULT_OK,report)
                return
            }
            if(args.getString("mode")=="routing-upgrade") {
                val saved=ProfileStore.snapshot(targetContext)
                try {
                    val store=ProfileStore(targetContext,"routing.enc")
                    val originalTemplate=RouteRules.defaults().put("defaultTarget","direct")
                    originalTemplate.getJSONArray("rules").put(RouteRules.outsideRussia(RussianDirectRoutes.countryList(targetContext)))
                    store.write(originalTemplate.toString())
                    RoutingStore(targetContext).load()
                    val normalized=JSONObject(store.read())
                    check(normalized.getString("defaultTarget")=="proxy") {"Legacy route migration was skipped"}
                    check(normalized.getJSONArray("rules").length()==1) {"Unexpected rules added during migration"}

                    val legacy=RouteRules.defaults()
                    RussianDirectRoutes.apply(legacy,"example.ru",true)
                    legacy.getJSONArray("rules").remove(2)
                    store.write(legacy.toString())
                    repeat(2) {
                        RoutingStore(targetContext).load()
                        val rules=JSONObject(store.read()).getJSONArray("rules")
                        check(rules.getJSONObject(0).getString("id")==RoutingDefaultsRussianAppsPolicy.RULE_ID)
                        check(rules.getJSONObject(1).getString("id")==RouteRules.COUNTRY_DIRECT)
                        check(PresetRules.ids(rules.getJSONObject(2))==listOf(PresetRules.IP_CHECKERS))
                        check(rules.getJSONObject(2).getString("target")=="direct"&&rules.length()==3)
                    }
                } finally {ProfileStore.replaceAll(targetContext,saved)}
                report.putString("result","PASS: persisted old two-rule settings migrated through RoutingStore, third IP checkers once")
                finish(android.app.Activity.RESULT_OK,report)
                return
            }
            if (args.getString("mode") == "installer-receipts") {
                val directory = java.io.File(targetContext.cacheDir, "installer-receipts-${java.util.UUID.randomUUID()}")
                try { Post55EngineConsentDeviceChecks.installerRejection(targetContext, directory) }
                finally { directory.deleteRecursively() }
                report.putString("result", "PASS: exact-request terminal failures, stale callback isolation and verified success gate")
                finish(android.app.Activity.RESULT_OK, report)
                return
            }
            // Traffic diagnostics must not initialize a second full settings/UI tree.
            // Otherwise route parsing, fonts and module discovery contaminate the startup heat measurement.
            if(args.getString("mode")=="traffic"){
                if(args.getString("warmup")=="true")Thread.sleep(30000)
                traffic(report)
                report.putString("result","PASS_HEADLESS_TRAFFIC")
                finish(android.app.Activity.RESULT_OK,report)
                return
            }
            val ownedStartupMode = args.getString("mode") == "owned-startup"
            if (ownedStartupMode && args.getString("prepare") == "true") prepareOwnedStartup()
            activity=startActivitySync(Intent(targetContext,MainActivity::class.java).putExtra("test_no_prompts",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            val host=requireNotNull(activity)
            main {host.prefs.edit().putBoolean("primaryOnboardingDeclined",true).putBoolean(ExperienceFirstLaunch.PENDING,false).putString(ExperienceModeStore.KEY,ExperienceMode.EXPERT.id).commit()
                host.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)}
            when(args.getString("mode")) {
                "hwid-network" -> report.putString("result",SubscriptionHwidDeviceChecks.run(this,host,args))
                "bs-methods-ui" -> report.putString("result",BsMethodsDeviceChecks.run(this,host))
                "subscription-manager-refresh-local" -> SubscriptionRefreshManagerDeviceCheck.run(this, host, report)
                "probe" -> probe(report)
                "probe-saved" -> probeSaved(host, report)
                "ui-motion" -> uiMotion(host, report)
                "live-motion" -> liveMotion(host, report)
                "protocol-timing" -> protocolTiming(host,report)
                "route-dialogs" -> routeDialogs(host,report)
                "protocol-loopback-timing" -> protocolLoopbackTiming(host,report)
                "protocol-inventory" -> {
                    val entries = connectionTimingEntries(host)
                    report.putString("profiles", entries.mapIndexed {index,entry->
                        val host=entry.outbound?.optString("server").orEmpty()
                        val literal=runCatching {android.net.InetAddresses.parseNumericAddress(host)}.getOrNull()
                        val scope=when {
                            host.isEmpty()->"none"
                            host.equals("localhost",true)||literal?.isLoopbackAddress==true->"loopback"
                            literal==null->"hostname"
                            literal.isSiteLocalAddress||literal.isLinkLocalAddress->"private"
                            else->"numeric"
                        }
                        "$index ${entry.label()} endpoint=$scope id=${entry.id.take(16)}"
                    }.joinToString("\n"))
                    report.putInt("profileCount", entries.size)
                }
                "naive-mosh" -> naiveMosh(host,report)
                "engine-download-visual" -> engineDownloadVisual(host,report)
                "theme" -> theme(host,report) {activity=it}
                "theme-wide" -> wideTheme(host,report) {activity=it}
                "karing-captures" -> karingCaptures(host,report) {activity=it}
                "leave-subscription" -> leaveSubscription(host,report)
                "owned-startup" -> checkOwnedStartup(host, report)
                "karing-backup" -> {
                    KaringBackupDeviceChecks.run(host, requireNotNull(args.getString("port")).toInt(),
                        requireNotNull(args.getString("cert")), args.getString("karing_count") == "true",
                        args.getString("karing_full") == "true", ::main)
                    report.putString("karingBackup", "PASS: ACTION_VIEW, HTTPS archive consent, preview cancellation and atomic acceptance")
                }
                "karing-sample" -> {
                    val link=String(android.util.Base64.decode(requireNotNull(args.getString("archive")),android.util.Base64.DEFAULT),Charsets.UTF_8)
                    report.putString("karingSample",KaringBackupDeviceChecks.runExternal(host,link,
                        requireNotNull(args.getString("subscriptions")).toInt(),requireNotNull(args.getString("routing_rows")).toInt(),
                        requireNotNull(args.getString("rule_sets")).toInt(),args.getString("cert"),::main))
                }
                else -> {headers(host,report);navigation(host,report);anubisStatus(host,report)}
            }
            report.putString("result","PASS");finish(android.app.Activity.RESULT_OK,report)
        }catch(error:Throwable){
            val redactError=args.getString("mode") in setOf("theme","probe-xpnet-command-ab") || args.getString("fetchFresh")=="true"
            val detail=if(redactError)"" else ": ${error.message?.take(180)}"
            report.putString("result","FAIL: ${error.javaClass.simpleName}$detail")
            error.stackTrace.firstOrNull {it.fileName=="SubscriptionNetworkInstrumentation.kt"}?.let {
                report.putString("location","${it.fileName}:${it.lineNumber}")
            }
            finish(android.app.Activity.RESULT_CANCELED,report)
        }
        finally{activity?.let {main {it.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);it.finish()}}}
    }

    private fun prepareOwnedStartup() {
        val context = targetContext
        check(BuildConfig.ISOLATED_UI_FIXTURE && android.os.Build.HARDWARE in setOf("ranchu", "goldfish"))
        val port = requireNotNull(args.getString("port")).toInt()
        require(port in 1024..65535)
        val settings = context.packageManager.getApplicationInfo("com.android.settings", 0)
        val siblings = context.packageManager.getPackagesForUid(settings.uid).orEmpty()
        check(siblings.size > 1 && "com.android.settings" in siblings) { "Android did not expose a shared Settings UID" }
        val link = "socks://10.0.2.2:$port#OwnedStartup"
        val connection = ServerImport.read(link).single()
        val catalogue = ConnectionCatalogue("").apply { add(link) }
        ProfileStore(context, "connections.enc").write(catalogue.serialize())
        ProfileStore(context).write(ServerImport.build(listOf(connection), connection.id, false, 60, 50, "Cloudflare").toString())
        val routing = RouteRules.defaults().put("appMode", "include").put("vpnApps",
            org.json.JSONArray(listOf("com.android.settings", "org.mcrf.ownedupgrade")))
        ProfileStore(context, "routing.enc").write(routing.toString())
        ClientPrimarySelection.select(context, "singbox")
        val prefs = context.getSharedPreferences("MainActivity", android.content.Context.MODE_PRIVATE)
        check(prefs.edit()
            .putBoolean("automatic", false).putBoolean("catalogueProfile", true).putString("selected", connection.id)
            .putBoolean("tun", true).putBoolean("applyRoutes", true).putBoolean("wantedRunning", true)
            .putBoolean(McrfVpnService.RECOVERY_USER_STOPPED, false).putBoolean(BsDetectionMonitor.KEY, false)
            .putBoolean(SafeModeStore.KEY, false).putBoolean(VpnOwnerIsolation.KEY, false)
            .putBoolean("primaryOnboardingDeclined", true).putBoolean(ExperienceFirstLaunch.PENDING, false)
            .putString(ExperienceModeStore.KEY, ExperienceMode.EXPERT.id)
            .putBoolean(ClientPrimarySelection.DUAL_CONFIRMED, true)
            .putBoolean(ClientPrimarySelection.DNS_MODEL_V2_ACCEPTED, true).commit())
    }

    private fun checkOwnedStartup(host: MainActivity, report: Bundle) {
        check(BuildConfig.ISOLATED_UI_FIXTURE && android.os.Build.HARDWARE in setOf("ranchu", "goldfish"))
        val ready = java.io.File(host.filesDir, "followup-owned.ready")
        val ack = java.io.File(host.filesDir, "followup-owned.ack")
        fun await(message: () -> String, condition: () -> Boolean) {
            val limit = SystemClock.elapsedRealtime() + 20_000
            while (!condition() && SystemClock.elapsedRealtime() < limit) Thread.sleep(120)
            check(condition(), message)
        }
        val manager = host.getSystemService(ConnectivityManager::class.java)
        fun vpn() = manager.allNetworks.firstOrNull {
            manager.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        }
        fun verify(epoch: String) {
            ack.delete()
            ready.writeText(epoch)
            await({ "Independent test UID did not receive HTTP 200 at $epoch" }) { ack.takeIf { it.isFile }?.readText() == epoch }
            ready.delete()
        }
        try {
            report.putString("stage", "saved-session-resume")
            await({ "Saved session not connected: ${McrfVpnService.status}" }) { McrfVpnService.status.startsWith("VPN подключён") && vpn() != null }
            val initial = checkNotNull(vpn())
            verify("before")
            report.putLong("vpnHandle", initial.networkHandle)
            if (args.getString("alternate") == "true") {
                report.putString("stage", "owned-socks-alternate-https")
                val type = McrfVpnService::class.java
                fun field(name: String) = type.getDeclaredField(name).apply { isAccessible = true }
                val service = checkNotNull(field("currentService").get(null))
                val worker = checkNotNull(field("core").get(service))
                val method = type.getDeclaredMethod("checkOutboundHealth", ClientPrimaryWorker::class.java,
                    Long::class.javaPrimitiveType, Long::class.javaPrimitiveType, Int::class.javaPrimitiveType,
                    Boolean::class.javaPrimitiveType).apply { isAccessible = true }
                val latency = method.invoke(service, worker, field("epoch").getLong(service), field("generation").getLong(service),
                    10_000, true) as Long
                check(latency >= 0 && vpn() == initial) { "Native outbound did not confirm fallback HTTPS on the same VPN" }
                report.putLong("alternateNativeHealthMs", latency)
            }
            if (args.getString("conflict") == "true") {
                report.putString("stage", "strict-scope-conflict")
                check(host.prefs.edit().putBoolean(VpnOwnerIsolation.KEY, true).commit())
                main { host.startService(Intent(host, McrfVpnService::class.java).setAction(McrfVpnService.VPN_OWNER_ISOLATION_CHANGED)) }
                await({ "No strict scope failure on a shared UID" }) { McrfVpnService.vpnOwnerIsolationScopeFailure() != null }
                check(vpn() == initial && McrfVpnService.status.startsWith("VPN подключён")) { "VPN was replaced after failed isolation" }
                verify("after")
                check(vpn() == initial) { "Traffic after failed isolation changed VPN handle" }
                report.putString("isolation", "Shared-UID conflict reported; unchanged VPN handle and independent HTTP 200")
            }
            report.putString("traffic", "Independent UID received HTTP 200 through the active VPN")
        } finally {
            ready.delete()
            ack.delete()
            if (args.getString("keep") != "true") {
                host.prefs.edit().putBoolean(VpnOwnerIsolation.KEY, false).commit()
                main { host.startService(Intent(host, McrfVpnService::class.java).setAction(McrfVpnService.STOP)) }
            }
        }
    }

    private fun leaveSubscription(host: MainActivity, report: Bundle) {
        val address = String(android.util.Base64.decode(requireNotNull(args.getString("address")), android.util.Base64.DEFAULT),
            Charsets.UTF_8)
        require(java.net.URI(address).scheme == "https" && !McrfVpnService.hasActiveSession())
        val startDeadline = SystemClock.elapsedRealtime() + 15000
        while (host.working() && SystemClock.elapsedRealtime() < startDeadline) Thread.sleep(100)
        check(!host.working()) { "Fixture did not finish startup" }
        val catalog = ProfileStore(host, "connections.enc")
        fun saved() = ConnectionCatalogue(catalog.read()).subscriptions().firstOrNull { it.optString("url") == address }
        if (saved() == null) {
            main { host.importDialog(address) }
            val startButtonDeadline = SystemClock.elapsedRealtime() + 5000
            var started = false
            while (!started && SystemClock.elapsedRealtime() < startButtonDeadline) {
                main {
                    val button = rootOrNull("subscription-import-source")?.findViewById<android.widget.Button>(android.R.id.button1)
                    started = button?.isEnabled == true && button.text.toString() == "Добавить" && button.performClick()
                }
                if (!started) Thread.sleep(100)
            }
            check(started) { "Could not begin subscription import" }
            val deadline = SystemClock.elapsedRealtime() + 45000
            var defaultAgentAccepted = false
            var selectedFallback = false
            while (SystemClock.elapsedRealtime() < deadline && saved() == null) {
                main {
                    val agent = rootOrNull("subscription-client-user-agent")
                    if (!defaultAgentAccepted && agent != null) {
                        defaultAgentAccepted = action(agent, true)
                    } else {
                        val button = rootOrNull("subscription-import-source")?.findViewById<android.widget.Button>(android.R.id.button1)
                        when (button?.text?.toString()?.takeIf { button.isEnabled }) {
                            "Продолжить" -> button.performClick()
                            "Добавить с правилами MCRF" -> selectedFallback = button.performClick()
                            "Повторить" -> error("Subscription import showed an error")
                            "Установить и добавить", "Подготовить из сборки", "Скачать" -> error("Subscription requires another engine")
                        }
                    }
                }
                Thread.sleep(160)
            }
            report.putBoolean("localRoutingFallback", selectedFallback)
        }
        val subscription = checkNotNull(saved()) { "Subscription was not persisted" }
        val count = subscription.getJSONArray("servers").length()
        check(count > 0) { "Subscription was saved without servers" }
        report.putInt("subscriptionServers", count)
        val routes = JSONObject(ProfileStore(host, "routing.enc").read())
        report.putInt("appCount", routes.optJSONArray("vpnApps")?.length() ?: 0)
        report.putInt("routingRows", routes.optJSONArray("rules")?.length() ?: 0)
        report.putBoolean("vpnActive", McrfVpnService.hasActiveSession())
    }

    private fun captureSurface(host:MainActivity,name:String) {
        val mask=android.view.WindowManager.LayoutParams.FLAG_SECURE
        val flags=host.window.attributes.flags
        main {host.window.clearFlags(mask)}
        try {
            Thread.sleep(160)
            val bitmap=checkNotNull(uiAutomation.takeScreenshot())
            try {
                val dir=java.io.File(host.filesDir,"ui-qa").apply {mkdirs()}
                java.io.File(dir,"$name.png").outputStream().use {
                    check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it))
                }
            } finally {bitmap.recycle()}
        } finally {main {host.window.setFlags(flags,mask)}}
    }

    private fun karingCaptures(original:MainActivity,report:Bundle,recreated:(MainActivity)->Unit) {
        val sample=requireNotNull(args.getString("sample"))
        require(sample in setOf("generated","public"))
        val cert=requireNotNull(args.getString("cert"))
        val link="karing://restore-backup?url="+java.net.URLEncoder.encode("https://localhost:38443/input-$sample.zip","UTF-8")
        val originalMode=original.prefs.getString(HomeUiTheme.MODE_KEY,null)
        check(original.packageName=="org.mcrf.client.onboardingfixture")
        val fixtureState=ProfileStore.historySnapshot(original)
        val interval=SubscriptionOptionsStore.load(original).intervalMinutes
        val subscription=if(sample=="generated")"5Head" else null
        val monitor=addMonitor(MainActivity::class.java.name,null,false)
        try {
            val ready = SystemClock.uptimeMillis() + 10000
            while (original.working() && SystemClock.uptimeMillis() < ready) Thread.sleep(100)
            check(!original.working()) { "Karing fixture did not finish startup" }
            val cleanPreferences=JSONObject(fixtureState.getValue("preferences.enc").ifBlank {"{}"})
                .put(HomeUiTheme.MODE_KEY,HomeUiTheme.Mode.EXPRESSIVE_DARK.key).put("tun",true)
            val cleanRouting = RouteRules.defaults().apply {
                RoutingGroups.ensure(this)
                ExperienceRouting.ensure(this)
            }
            ProfileStore.withoutHistory {ProfileStore.replaceAll(original,fixtureState+mapOf(
                "connections.enc" to ConnectionCatalogue("").serialize(),
                "preferences.enc" to cleanPreferences.toString(), "routing.enc" to cleanRouting.toString()))}
            original.catalogue.load()
            SubscriptionOptionsStore.change(original) {it.copy(intervalMinutes=0)}
            SubscriptionUpdates.scheduleMinutes(original,0)
            original.getSystemService(android.app.job.JobScheduler::class.java).cancel(BackgroundJobIds.SUBSCRIPTIONS_ON_OPEN)
            main {check(original.prefs.edit().putString(HomeUiTheme.MODE_KEY,HomeUiTheme.Mode.EXPRESSIVE_DARK.key).commit())}
            report.putString("stage","importing-real-$sample")
            val result=KaringBackupDeviceChecks.runExternal(original,link,if(subscription!=null)1 else 0,47,238,cert,::main,
                223 to "bc72dfd4571339715cee44bdee02af28b9c601ca208a2d8adf0606fd9efebddf") {
                report.putString("stage","screens-after-import-$sample")
                val host=checkNotNull(waitForMonitorWithTimeout(monitor,12000)) as MainActivity
                check(host!==original)
                recreated(host)
                val decor=host.window.decorView
                fun awaitTag(tag:String):View {
                    val until=SystemClock.uptimeMillis()+7000
                    var view:View?=null
                    while(view==null&&SystemClock.uptimeMillis()<until){
                        main {view=decor.findViewWithTag<View>(tag)?.takeIf(View::isShown)}
                        if(view==null)Thread.sleep(75)
                    }
                    return checkNotNull(view) {"Missing $tag in restored configuration"}
                }
                main {
                    host.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    host.navigate(ClientSettingsNavigation.SERVERS)
                }
                val groups=awaitTag("expressive-server-groups")
                if(subscription!=null) {
                    main {check(groups.performClick())}
                    main {
                        val choice=android.view.inspector.WindowInspector.getGlobalWindowViews().asSequence().flatMap {root->
                            (0..12).asSequence().mapNotNull {root.findViewWithTag<TextView>("dropdown-option-$it")}
                        }.first {it.text.toString().startsWith(subscription)}
                        check(choice.performClick())
                    }
                }
                Thread.sleep(2050)
                captureSurface(host,"karing-$sample-subscriptions")
                main {host.navigate(ClientSettingsNavigation.ROUTES)}
                awaitTag("routing-enabled:karing-0")
                captureSurface(host,"karing-$sample-routes")
            }
            report.remove("stage")
            report.putString("karingCaptures",result)
        } finally {
            removeMonitor(monitor)
            ProfileStore.replaceAll(original,fixtureState)
            SubscriptionUpdates.scheduleMinutes(original,interval)
            main {check(original.prefs.edit().putString(HomeUiTheme.MODE_KEY,originalMode).commit())}
        }
    }

    private fun wideTheme(original:MainActivity,report:Bundle,recreated:(MainActivity)->Unit) {
        var host=original
        val prefs=host.prefs
        val priorTheme=prefs.getString(HomeUiTheme.MODE_KEY,null)
        val priorSwipes=if(prefs.contains("sectionSwipesEnabled"))prefs.getBoolean("sectionSwipesEnabled",true)else null
        val priorRoutePage=prefs.getString(ClientSettingsNavigation.ROUTES_PAGE_KEY,null)
        try {
            main {
                check(prefs.edit().putString(HomeUiTheme.MODE_KEY,HomeUiTheme.Mode.EXPRESSIVE_DARK.key)
                    .putBoolean("sectionSwipesEnabled",true).commit())
            }
            if(!ExpressiveBackdrop.wide(host.resources.configuration.screenWidthDp)) {
                val monitor=addMonitor(MainActivity::class.java.name,null,false)
                try {
                    main {host.requestedOrientation=android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE}
                    val until=SystemClock.uptimeMillis()+12000
                    var foreground=false
                    do {
                        (monitor.waitForActivityWithTimeout(300) as? MainActivity)?.let {candidate->
                            host=candidate
                            recreated(candidate)
                        }
                        main {
                            foreground=host!==original&&host.hasWindowFocus()&&!host.working()&&
                                ExpressiveBackdrop.wide(host.resources.configuration.screenWidthDp)
                        }
                    }while(!foreground&&SystemClock.uptimeMillis()<until)
                    check(foreground) {"No resumed wide activity received window focus"}
                } finally {removeMonitor(monitor)}
            }
            fun view(tag:String)=host.window.decorView.findViewWithTag<View>(tag)
            fun left()=checkNotNull(view("expressive-wide-home"))
            fun pages()=checkNotNull(view("expressive-wide-pages"))
            fun dock()=checkNotNull(view("expressive-wide-dock"))
            report.putString("stage","wide-initial-layout")
            main {
                check(ExpressiveBackdrop.wide(host.resources.configuration.screenWidthDp)) {"Landscape window is below 700 dp"}
                host.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                host.applyUserThemeColors()
                host.navigate("Главная")
                host.render()
            }
            val readyBy=SystemClock.uptimeMillis()+5000
            while((view("dashboard-connection-card")==null||!host.hasWindowFocus())&&SystemClock.uptimeMillis()<readyBy)Thread.sleep(80)
            main {
                check(host.hasWindowFocus()) {"Wide activity did not have input focus"}
                check(left().width>0&&kotlin.math.abs(left().width-pages().width)<=1)
                check(left().findViewWithTag<View>("dashboard-connection-card")!=null)
                check(left().findViewWithTag<View>("bottom-section-navigation")!=null)
                check(pages().findViewWithTag<View>("expressive-wide-empty-page")!=null)
                val power=checkNotNull(dock().findViewWithTag<View>("dashboard-vpn-power"))
                val bounds=android.graphics.Rect()
                val navigation=android.graphics.Rect()
                check(power.getGlobalVisibleRect(bounds)&&bounds.height()==power.height)
                check(left().findViewWithTag<View>("bottom-section-navigation").getGlobalVisibleRect(navigation))
                check(bounds.bottom<=navigation.top)
                val info=checkNotNull(view("expressive-wide-home-scroll")) as android.widget.ScrollView
                val origin=IntArray(2).also(power::getLocationOnScreen)
                info.scrollTo(0,info.getChildAt(0).height)
                check(origin.contentEquals(IntArray(2).also(power::getLocationOnScreen)))
                info.scrollTo(0,0)
            }
            val serverPage=ClientSettingsNavigation.SERVERS
            report.putString("stage","wide-drag")
            lateinit var release:()->Unit
            lateinit var swipePanel:View
            val measured=android.view.VelocityTracker.obtain()
            val pager=MainActivity::class.java.getDeclaredMethod("getExpressiveSwipe").apply {isAccessible=true}
                .invoke(host) as ExpressivePageSwipe
            main {
                val panel=pages()
                swipePanel=panel
                val origin=IntArray(2).also(panel::getLocationOnScreen)
                val homeLeft=IntArray(2).also(left()::getLocationOnScreen)
                val x=origin[0]+panel.width*.85f
                val y=origin[1]+panel.height*.36f
                val down=SystemClock.uptimeMillis()
                fun event(action:Int,distance:Float) {
                    val input=android.view.MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,x-distance,y,0)
                    try{measured.addMovement(input);host.dispatchTouchEvent(input)}finally{input.recycle()}
                }
                event(android.view.MotionEvent.ACTION_DOWN,0f)
                event(android.view.MotionEvent.ACTION_MOVE,panel.width*.62f)
                val incoming=checkNotNull(panel.findViewWithTag<View>("expressive-swipe-preview-$serverPage"))
                val outgoing=checkNotNull(panel.findViewWithTag<View>("expressive-wide-empty-page"))
                check(outgoing.translationX<-.5f*panel.width) {"Incomplete drag: ${outgoing.translationX} of ${panel.width}"}
                report.putInt("moveOffset",outgoing.translationX.toInt())
                report.putInt("panelWidth",panel.width)
                check(kotlin.math.abs(incoming.translationX-outgoing.translationX-panel.width)<1f)
                check(IntArray(2).also(left()::getLocationOnScreen).contentEquals(homeLeft))
                release={event(android.view.MotionEvent.ACTION_UP,panel.width*.62f)}
            }
            Thread.sleep(130)
            main {
                check(pages().findViewWithTag<View>("expressive-swipe-preview-$serverPage")!=null) {"Right panel rebuilt before release"}
                release()
                measured.computeCurrentVelocity(1000)
                report.putInt("velocity",measured.xVelocity.toInt())
                measured.recycle()
                report.putBoolean("settling",pager.isSettling)
            }
            val settledBy=SystemClock.uptimeMillis()+2300
            while(view("screen-$serverPage")==null&&SystemClock.uptimeMillis()<settledBy)Thread.sleep(40)
            report.putString("stage","wide-pages-and-controls")
            main {
                check(pages().findViewWithTag<View>("screen-$serverPage")!=null) {
                    val active=MainActivity::class.java.getDeclaredField("current").apply {isAccessible=true}.get(host)
                    val animation=ExpressivePageSwipe::class.java.getDeclaredField("spring").apply {isAccessible=true}
                        .get(pager) as? android.animation.ValueAnimator
                    val offset=view("expressive-wide-empty-page")?.translationX
                    "Servers not reached: $active, rebuilt=${pages()!==swipePanel}, focus=${host.hasWindowFocus()}, " +
                        "running=${animation?.isRunning}, time=${animation?.currentPlayTime}, offset=$offset"
                }
                check(left().findViewWithTag<View>("dashboard-server-picker")!=null)
                val rightScroll=view("screen-$serverPage")?.parent as android.widget.ScrollView
                check(dock().paddingBottom-rightScroll.paddingBottom==host.dp(88))
                val route=ClientSettingsNavigation.ROUTES
                val routeTab="expressive-tab-$route"
                val schedule=ClientSettingsNavigation.SCHEDULE
                prefs.edit().putString(ClientSettingsNavigation.ROUTES_PAGE_KEY,schedule).apply()
                val routes=checkNotNull(left().findViewWithTag<View>(routeTab))
                check(routes.contentDescription=="Маршруты"&&routes.performClick())
                check(pages().findViewWithTag<View>("screen-$schedule")!=null)
                check(left().findViewWithTag<View>(routeTab).isSelected)
                check(pages().findViewWithTag<View>("routes-section-rules").performClick())
                check(pages().findViewWithTag<View>("screen-$route")!=null)
                check(left().findViewWithTag<View>(routeTab).isSelected)
                check(left().findViewWithTag<View>("dashboard-connection-card")!=null)
                host.navigate(ClientSettingsNavigation.ROOT)
                check(pages().findViewWithTag<View>("settings-search")!=null)
                check(left().findViewWithTag<View>("dashboard-connection-card")!=null)
                check(left().findViewWithTag<View>("dashboard-server-picker").performClick())
                check(pages().findViewWithTag<View>("screen-$serverPage")!=null)
            }
            if(args.getString("capture")=="true") {
                val mask=android.view.WindowManager.LayoutParams.FLAG_SECURE
                val before=host.window.attributes.flags
                main {host.window.clearFlags(mask)}
                try {
                    Thread.sleep(120)
                    val bitmap=checkNotNull(uiAutomation.takeScreenshot())
                    try {
                        val dir=java.io.File(host.filesDir,"ui-qa").apply {mkdirs()}
                        java.io.File(dir,"expressive-wide.png").outputStream().use {
                            check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it))
                        }
                    } finally {bitmap.recycle()}
                } finally {main {host.window.setFlags(before,mask)}}
            }
            report.remove("stage")
            report.remove("settling")
            report.remove("velocity")
            report.remove("moveOffset")
            report.remove("panelWidth")
            report.putString("themeWide","PASS: equal panes, right-page swipe, routes and schedule in right pane, working left navigation, visible power button fixed during scroll, right pane reserves only system inset")
            report.putInt("windowWidthDp",host.resources.configuration.screenWidthDp)
        } finally {
            main {
                val edit=prefs.edit().putString(HomeUiTheme.MODE_KEY,priorTheme)
                    .putString(ClientSettingsNavigation.ROUTES_PAGE_KEY,priorRoutePage)
                if(priorSwipes==null)edit.remove("sectionSwipesEnabled")else edit.putBoolean("sectionSwipesEnabled",priorSwipes)
                check(edit.commit())
                host.finish()
            }
        }
    }

    private fun firstEngineInstall(report:Bundle) {
        val context=targetContext
        check(android.os.Build.VERSION.SDK_INT>=37&&android.os.Build.HARDWARE in setOf("ranchu","goldfish")) {"Requires Android 17 emulator"}
        check(!McrfVpnService.hasActiveSession()) {"Fixture has an active VPN"}
        check(context.packageManager.canRequestPackageInstalls()) {"Fixture cannot request package installation"}
        val kind="sing-box"
        val alreadyInstalled=runCatching {context.packageManager.getPackageInfo(EngineModules.packageName(kind),0)}.isSuccess
        val conflict = args.getString("conflict") == "true"
        check(alreadyInstalled == conflict) { "Unexpected installed engine for this test" }
        val sha=requireNotNull(args.getString("sha256")).also {check(it.matches(Regex("[0-9a-f]{64}")))}
        val staged=java.io.File(context.cacheDir,"mcrf-engine-2bf1321e-81f6-4f09-84b7-5f8fdea75480.apk")
        check(staged.isFile&&ClientPrimaryWorkerWire.hashFile(staged)==sha) {"Staged signed APK differs from expected SHA-256"}
        val asset=EnginePackage("x86_64","android-engines-v2.0.0",java.net.URI("https://github.com/${EnginePackage.REPOSITORY}/"),
            staged.length(),sha,kind,15)
        // Keep any profile from the preceding VPN test without reopening its connection.
        check(context.getSharedPreferences("MainActivity", android.content.Context.MODE_PRIVATE)
            .edit().putBoolean("wantedRunning", false).commit())
        val host=startActivitySync(Intent(context,MainActivity::class.java).putExtra("test_no_prompts",true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val log=java.io.File(context.filesDir,"client.log")
        var baseline=log.takeIf {it.isFile}?.readLines().orEmpty().toSet()
        val retryReady = java.io.File(context.filesDir, "followup-installer-retry.ready")
        try {
            val importer=MainActivity::class.java.getDeclaredField("engineImport").apply {isAccessible=true}.get(host) as EngineImportUi
            main {
                importer.attach(EngineImportUi.State("").apply {
                    requestedEngine=kind;assets=listOf(asset);this.asset=asset;file=staged
                    missing=setOf(kind);phase="install-ready";automaticInstall=true
                })
            }
            val until=SystemClock.elapsedRealtime()+50_000
            var clicked=false
            var platformWindow=false
            var receipt:List<String>
            do {
                val window=uiAutomation.rootInActiveWindow
                val owner=window?.packageName?.toString().orEmpty()
                if(owner.endsWith("packageinstaller")||owner.endsWith("permissioncontroller")) {
                    platformWindow=true
                    val confirmation = if (conflict) "Update" else "Install"
                    if(!clicked)for(node in window!!.findAccessibilityNodeInfosByText(confirmation)) {
                        if(node.isEnabled&&node.text?.toString()?.equals(confirmation,true)==true&&
                            node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)){clicked=true;break}
                    }
                }
                receipt=log.takeIf {it.isFile}?.readLines().orEmpty().filter {it !in baseline&&"[Установка движка]" in it&&"sing-box" in it}
                if(receipt.any {"ActivityResult=" in it} && (receipt.any {"Успешно:" in it}||!EngineUpdates.installationPending(context)))break
                Thread.sleep(200)
            } while(SystemClock.elapsedRealtime()<until)
            if (conflict) {
                check(platformWindow && clicked && receipt.any { "ActivityResult=" in it }) { "Missing Android rejection result" }
                check(!EnginePackages.exactInstalledReceipt(context, asset) &&
                    !EngineUpdates.installationPending(context) &&
                    importer.state?.phase == "install-rejected" && importer.state?.file == staged &&
                    ClientPrimaryWorkerWire.hashFile(staged) == sha) { "A rejected APK or its installer state was not preserved" }
                report.putString("rejection", receipt.takeLast(3).joinToString("\n"))
                baseline = log.readLines().toSet()
                retryReady.writeText("ready")
                val removedBy = SystemClock.elapsedRealtime() + 20000
                while (runCatching { context.packageManager.getPackageInfo(EngineModules.packageName(kind), 0) }.isSuccess &&
                    SystemClock.elapsedRealtime() < removedBy) Thread.sleep(100)
                check(runCatching { context.packageManager.getPackageInfo(EngineModules.packageName(kind), 0) }.isFailure) {
                    "Conflicting fixture package was not removed"
                }
                main {
                    val button = root("subscription-import-source").findViewById<android.widget.Button>(android.R.id.button1)
                    check(button.text.toString() == "Повторить установку" && button.performClick())
                }
                val retryBy = SystemClock.elapsedRealtime() + 35000
                var retryClicked = false
                do {
                    val root = uiAutomation.rootInActiveWindow
                    val owner = root?.packageName?.toString().orEmpty()
                    if (!retryClicked && (owner.endsWith("packageinstaller") || owner.endsWith("permissioncontroller"))) {
                        retryClicked = root!!.findAccessibilityNodeInfosByText("Install").any { node ->
                            node.isEnabled && node.text?.toString()?.equals("Install", true) == true &&
                                node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
                        }
                    }
                    receipt = log.takeIf { it.isFile }?.readLines().orEmpty().filter { it !in baseline && "[Установка движка]" in it && "sing-box" in it }
                    if (receipt.any { "ActivityResult=" in it } && !EngineUpdates.installationPending(context)) break
                    Thread.sleep(160)
                } while (SystemClock.elapsedRealtime() < retryBy)
                check(retryClicked && receipt.any { "ActivityResult=" in it } && EnginePackages.exactInstalledReceipt(context, asset)) {
                    "Retry did not install the original verified APK"
                }
                check(receipt.none { "Начата загрузка APK" in it })
                report.putString("retry", "Android confirmed the same SHA-256 APK without a second download")
            }
            report.putBoolean("firstSystemInstallerOpened",platformWindow)
            report.putBoolean("clickedInstall",clicked)
            report.putString("receipt",receipt.takeLast(5).joinToString("\n"))
            report.putBoolean("exactInstalled",EnginePackages.exactInstalledReceipt(context,asset))
            report.putBoolean("mutationPending",EngineUpdates.installationPending(context))
            check(platformWindow&&clicked&&receipt.any {"ActivityResult=" in it}) {"No definitive Android result"}
        } finally {
            retryReady.delete()
            main {host.finish()}
            if(!EngineUpdates.installationPending(context))staged.delete()
        }
    }
    private fun headers(host:MainActivity,report:Bundle){
        val cert=CertificateFactory.getInstance("X.509").generateCertificate(android.util.Base64.decode(args.getString("cert"),android.util.Base64.DEFAULT).inputStream())
        val keys=KeyStore.getInstance(KeyStore.getDefaultType()).apply {load(null);setCertificateEntry("qa",cert)}
        val trust=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {init(keys)}
        val tls=SSLContext.getInstance("TLS").apply {init(null,trust.trustManagers,null)}
        val port=args.getString("port")!!.toInt();val catalogue=Connections(targetContext).apply {load()}
        val link="vless://11111111-1111-4111-8111-111111111111@127.0.0.1:443?security=tls#Fixture"
        val a="https://localhost:$port/a";val b="https://localhost:$port/b"
        catalogue.importFetched("",mapOf(a to SubscriptionClient.Downloaded(ServerImport.read(link),JSONObject(),"Happ"),b to SubscriptionClient.Downloaded(ServerImport.read(link),JSONObject(),"INCY/4.0.3/android")))
        val original=SubscriptionOptionsStore.load(targetContext)
        val previousFactory=HttpsURLConnection.getDefaultSSLSocketFactory()
        HttpsURLConnection.setDefaultSSLSocketFactory(tls.socketFactory)
        try{for(profile in SubscriptionClientProfiles.presets){
            val current=catalogue.subscriptions().first {it.getString("url")==a}
            catalogue.configureSubscription(current.getString("id"),"A",profile.userAgent)
            for((url,expected) in listOf(a to profile.userAgent,b to "INCY/4.0.3/android")){
                val result=SubscriptionUpdates.fetch(targetContext,url)
                check(result.servers.single().name==expected){"Server observed a different User-Agent"}
            }
        }
        report.putString("headers","PASS: 18 real HTTPS requests; all nine presets, two independent encrypted subscriptions, server echoed observed header, no global mutation")
        importPopup(host,port,report)
        }finally{HttpsURLConnection.setDefaultSSLSocketFactory(previousFactory)}
        check(SubscriptionOptionsStore.load(targetContext)==original){"Global settings changed"}
    }
    private fun rootOrNull(tag:String)=android.view.inspector.WindowInspector.getGlobalWindowViews().firstOrNull {it.findViewWithTag<View>(tag)!=null}
    private fun root(tag:String)=checkNotNull(rootOrNull(tag)) {"Missing dialog: $tag"}
    private fun action(root:View,positive:Boolean)=root.findViewById<android.widget.Button>(if(positive)android.R.id.button1 else android.R.id.button2).performClick()
    private fun importPopup(host:MainActivity,port:Int,report:Bundle){
        fun count()=URL("https://localhost:$port/qa-count").openStream().bufferedReader().use {it.readText().toInt()}
        val before=count();host.catalogue.load();val original=host.catalogue.subscriptions().map {it.toString()}
        val nonce=SystemClock.elapsedRealtime()
        val first="https://localhost:$port/new-one-$nonce";val second="https://localhost:$port/new-two-$nonce"
        main {host.importDialog("$first\n$second")};Thread.sleep(150)
        main {action(root("subscription-import-source"),true)};Thread.sleep(150)
        main {action(root("subscription-client-user-agent"),false)}
        check(count()==before){"Provider contacted before client choice"}
        check(host.catalogue.subscriptions().map {it.toString()}==original)
        main {action(root("subscription-import-source"),true)};Thread.sleep(150)
        main {
            val popup=root("subscription-client-user-agent")
            popup.findViewWithTag<android.widget.EditText>("subscription-client-user-agent").setText("Happ")
            action(popup,true)
        };Thread.sleep(150)
        check(count()==before){"Batch fetched before every URL had its choice"}
        main {
            val popup=root("subscription-client-user-agent")
            popup.findViewWithTag<android.widget.EditText>("subscription-client-user-agent").setText("INCY/4.0.3/android")
            action(popup,true)
        }
        val deadline=SystemClock.elapsedRealtime()+20000
        var routingConfirmed=false
        while(SystemClock.elapsedRealtime()<deadline) {
            val urls=host.catalogue.subscriptions().map {it.getString("url")}
            if(first in urls&&second in urls)break
            if(!routingConfirmed)main {
                val button=rootOrNull("subscription-import-source")?.findViewById<android.widget.Button>(android.R.id.button1)
                if(button?.isEnabled==true&&button.text.toString()=="Продолжить") {
                    button.performClick()
                    routingConfirmed=true
                }
            }
            Thread.sleep(100)
        }
        val subscriptions=host.catalogue.subscriptions()
        check(subscriptions.firstOrNull {it.getString("url")==first}?.getString("userAgent")=="Happ") {"First URL was not imported as Happ"}
        check(subscriptions.firstOrNull {it.getString("url")==second}?.getString("userAgent")=="INCY/4.0.3/android") {"Second URL was not imported as INCY"}
        check(count()==before+2){"Unexpected import request count"}
        main {rootOrNull("subscription-import-source")?.let {action(it,false)}}
        report.putString("import","PASS: popup before first request, cancel writes/fetches nothing, two URL choices fetched and committed atomically")
    }
    private fun navigation(host:MainActivity,report:Bundle){
        main {host.applyUserThemeColors();host.navigate(ClientSettingsNavigation.ROOT)}
        main {check(host.window.decorView.findViewWithTag<View>("settings-section-back")==null){"Root settings must have no back arrow"}}
        for((child,parent) in listOf(ClientSettingsNavigation.APPEARANCE to ClientSettingsNavigation.ROOT,ClientSettingsNavigation.MINIMALISM to ClientSettingsNavigation.APPEARANCE,ClientSettingsNavigation.DNS to ClientSettingsNavigation.VPN)){
            main {host.navigate(child)};Thread.sleep(180)
            main {val back=host.window.decorView.findViewWithTag<View>("settings-section-back");check(back.isShown);check(back.width==host.dp(48));back.performClick()}
            main {check(host.window.decorView.findViewWithTag<View>("screen-$parent")!=null){"Wrong parent from $child"}}
        }
        main {host.navigate(ClientSettingsNavigation.APPEARANCE)};Thread.sleep(180)
        main {
            val root=host.window.decorView
            val button=root.findViewWithTag<TextView>("appearance-theme")
            check(button.text.toString() in HomeUiTheme.Family.entries.map {it.title})
            val previous=HomeUiTheme.mode(host.prefs)
            root.findViewWithTag<View>("appearance-theme-brightness").performClick()
            val next=HomeUiTheme.mode(host.prefs)
            check(previous.family==next.family&&previous.alternate!=next.alternate)
        }
        Thread.sleep(180)
        main {AppearanceBatchChecks.capture(host,host.window.decorView,"settings-parent-theme-groups")}
        report.putString("navigation","PASS: 48dp parent arrows, nested parents, theme families and brightness toggle")
    }
    private fun theme(initialHost:MainActivity,report:Bundle,recreated:(MainActivity)->Unit) {
        var host=initialHost
        val deadline=SystemClock.elapsedRealtime()+8_000
        var busy=true
        while(busy&&SystemClock.elapsedRealtime()<deadline) {
            main {busy=host.working()}
            if(busy)Thread.sleep(50)
        }
        check(!busy) {"Appearance fixture did not finish loading"}
        val preferences=host.prefs
        val keys=setOf(HomeUiTheme.MODE_KEY,HomeUiTheme.LEGACY_LAYOUT_KEY,HomeUiTheme.V2_DEFAULTS_APPLIED,
            ConnectionAppearance.STYLE,"theme","expressiveServerGroup","expressiveServerSort",ExpressiveWallpaper.ENABLED,
            ExpressiveWallpaper.GRAYSCALE_OFFLINE,ExpressiveWallpaper.MATCH_COLORS,ExpressiveBackdrop.ENABLED,ExpressiveBackdrop.INTENSITY,
            "sectionSwipesEnabled")+
            ExpressiveWallpaper.Option.entries.map {it.key}
        val initial=preferences.all.filterKeys(keys::contains)
        val retainedWallpaper=java.io.File(targetContext.noBackupFilesDir,"expressive-wallpaper.jpg").exists()
        if(retainedWallpaper)check(preferences.edit().putBoolean(ExpressiveWallpaper.ENABLED,false).commit())
        val weekStorage=ServerUsage.preferences(targetContext)
        val usageEnabled=ServerUsage.enabled(targetContext)
        val today=java.time.LocalDate.now().toEpochDay()
        val usageId="expressive-statistics-fixture"
        val savedUsage=listOf("row:$usageId","day:$today:$usageId").associateWith {weekStorage.getString(it,null)}
        val subscriptions=mutableListOf<String>()
        fun decor()=host.window.decorView
        fun click(tag:String) {
            checkNotNull(decor().findViewWithTag<View>(tag)) {"Missing $tag"}.also {check(it.performClick())}
        }
        fun capture(name:String) {
            if(args.getString("capture")=="true"){
                Thread.sleep(400)
                main {AppearanceBatchChecks.capture(host,decor(),"expressive-$name")}
            }
        }
        fun selectMenu(label:String) {
            main {
                val selected=android.view.inspector.WindowInspector.getGlobalWindowViews().asSequence().flatMap {root->
                    (0..15).asSequence().mapNotNull {root.findViewWithTag<TextView>("dropdown-option-$it")}
                }.first {it.text.toString().startsWith(label)}
                check(selected.performClick())
            }
        }
        fun await(message:String,ready:()->Boolean) {
            val until=SystemClock.elapsedRealtime()+5_000
            var complete=false
            while(!complete&&SystemClock.elapsedRealtime()<until){
                main {complete=ready()}
                if(!complete)Thread.sleep(40)
            }
            check(complete){message}
        }
        fun choose(family:HomeUiTheme.Family) {
            main { check(decor().findViewWithTag<View>("appearance-theme").performClick()) }
            main {
                val option=android.view.inspector.WindowInspector.getGlobalWindowViews()
                    .firstNotNullOf {it.findViewWithTag<TextView>("dropdown-option-${family.ordinal}")}
                check(option.text.toString()==family.title && option.performClick())
            }
        }
        try {
            main {
                check(preferences.edit().putString(HomeUiTheme.MODE_KEY,HomeUiTheme.Mode.LIGHT.key)
                    .putBoolean(HomeUiTheme.LEGACY_LAYOUT_KEY,true).remove(ExpressiveWallpaper.GRAYSCALE_OFFLINE).commit())
                HomeUiTheme.applyV2Defaults(preferences)
                check(HomeUiTheme.mode(preferences)==HomeUiTheme.Mode.EXPRESSIVE_LIGHT)
                check(!preferences.contains(HomeUiTheme.LEGACY_LAYOUT_KEY))
                host.applyUserThemeColors()
                host.navigate(ClientSettingsNavigation.APPEARANCE)
                check(decor().findViewWithTag<TextView>("appearance-theme").text.toString()==HomeUiTheme.Family.EXPRESSIVE.title)
                check(decor().findViewWithTag<View>("appearance-dashboard-layout")==null)
                check(host.dashboardLayout() && !Loft.dark)
                check(decor().findViewWithTag<View>("appearance-theme-brightness").performClick())
            }
            main {
                check(HomeUiTheme.mode(preferences)==HomeUiTheme.Mode.EXPRESSIVE_DARK)
                check(host.dashboardLayout() && Loft.dark)
            }
            choose(HomeUiTheme.Family.ORBIT)
            main {check(HomeUiTheme.mode(preferences)==HomeUiTheme.Mode.AMOLED && host.orbitEnabled())}
            choose(HomeUiTheme.Family.CLASSIC)
            main {check(HomeUiTheme.mode(preferences)==HomeUiTheme.Mode.DARK && !host.dashboardLayout())}
            choose(HomeUiTheme.Family.EXPRESSIVE)
            main {
                check(HomeUiTheme.mode(preferences)==HomeUiTheme.Mode.EXPRESSIVE_DARK)
            }
            main {
                host.navigate("Главная")
                check(decor().findViewWithTag<View>("dashboard-connection-card")!=null)
            }
            capture("dark-home")
            report.putString("stage","catalogue")
            val groups=listOf("Тестовая подборка","Вторая подписка").mapIndexed {index,title->
                val names=if(index==0)listOf("Zulu fixture","Alpha fixture")else listOf("Beta fixture")
                val servers=names.mapIndexed {number,name->ServerImport.read(
                    "vless://11111111-1111-4111-8111-111111111111@fixture.invalid:${5900+index*4+number}?security=tls&type=tcp#${android.net.Uri.encode(name)}").single()}
                val url="https://fixture.invalid/expressive-$index"
                host.catalogue.importFetched("",mapOf(url to SubscriptionClient.Downloaded(servers,JSONObject())))
                val subscription=host.catalogue.subscriptions().single {it.getString("url")==url}
                val id=subscription.getString("id")
                subscriptions.add(id)
                host.catalogue.configureSubscription(id,title,"Happ")
                servers
            }
            report.putString("stage","groups")
            main {
                click("expressive-tab-${ClientSettingsNavigation.SERVERS}")
                check(decor().findViewWithTag<View>("screen-${ClientSettingsNavigation.SERVERS}")!=null)
                click("expressive-server-groups")
            }
            selectMenu("Тестовая подборка")
            main {
                check(decor().findViewWithTag<View>("server-row-${groups[0][0].id}")!=null)
                check(decor().findViewWithTag<View>("server-row-${groups[1][0].id}")==null)
                click("expressive-server-sort")
            }
            selectMenu("По названию")
            main {
                fun top(id:String)=IntArray(2).also {decor().findViewWithTag<View>("server-row-$id").getLocationOnScreen(it)}[1]
                check(top(groups[0][1].id)<top(groups[0][0].id)) {"Server sort order did not change"}
            }
            capture("dark-servers")
            if(ExpressiveBackdrop.enabled(android.os.Build.VERSION.SDK_INT,host.resources.configuration.screenWidthDp,false,true)) {
                report.putString("stage","live-navigation-backdrop")
                lateinit var marker:View
                lateinit var sample:android.graphics.Rect
                main {
                    preferences.edit().putBoolean(ExpressiveBackdrop.ENABLED,false).apply()
                    host.render()
                    check(decor().findViewWithTag<View>("expressive-backdrop")==null)
                    preferences.edit().putBoolean(ExpressiveBackdrop.ENABLED,true).putInt(ExpressiveBackdrop.INTENSITY,25).apply()
                    host.render()
                    val scene=checkNotNull(decor().findViewWithTag<android.widget.FrameLayout>("expressive-backdrop"))
                    marker=View(host).apply {setBackgroundColor(android.graphics.Color.RED)}
                    scene.addView(marker,android.widget.FrameLayout.LayoutParams(-1,host.dp(112),android.view.Gravity.BOTTOM))
                }
                await("Floating settings button did not lay out") {
                    val nav=decor().findViewWithTag<android.widget.LinearLayout>("bottom-section-navigation")
                    val pill=nav.getChildAt(nav.childCount-1)
                    if(pill.width==0||pill.height==0)false else {
                        val position=IntArray(2).also(pill::getLocationInWindow)
                        val x=position[0]+pill.width/2
                        val y=position[1]+pill.height-host.dp(10)
                        sample=android.graphics.Rect(x,y,x+2,y+2)
                        true
                    }
                }
                fun awaitTint(red:Boolean) {
                    val bitmap=android.graphics.Bitmap.createBitmap(2,2,android.graphics.Bitmap.Config.ARGB_8888)
                    try {
                        val deadline=SystemClock.elapsedRealtime()+5_000
                        while(SystemClock.elapsedRealtime()<deadline) {
                            val copied=java.util.concurrent.CountDownLatch(1)
                            var result=android.view.PixelCopy.ERROR_UNKNOWN
                            android.view.PixelCopy.request(host.window,sample,bitmap,{result=it;copied.countDown()},
                                android.os.Handler(android.os.Looper.getMainLooper()))
                            check(copied.await(2,java.util.concurrent.TimeUnit.SECONDS))
                            if(result==android.view.PixelCopy.SUCCESS) {
                                val color=bitmap.getPixel(0,0)
                                val delta=android.graphics.Color.red(color)-android.graphics.Color.blue(color)
                                if(if(red)delta>70 else delta< -70)return
                            }
                            Thread.sleep(40)
                        }
                        error("Floating settings pill did not sample updated ${if(red)"red" else "blue"} page content")
                    }finally{bitmap.recycle()}
                }
                awaitTint(true)
                main {marker.setBackgroundColor(android.graphics.Color.BLUE)}
                awaitTint(false)
                main {
                    (marker.parent as android.view.ViewGroup).removeView(marker)
                    preferences.edit().remove(ExpressiveBackdrop.INTENSITY).apply()
                    host.render()
                }
            }
            main {
                check(decor().findViewWithTag<View>("server-row-${groups[0][0].id}").performLongClick())
            }
            main {
                val menu=android.view.inspector.WindowInspector.getGlobalWindowViews()
                    .firstNotNullOf {it.findViewWithTag<View>("expressive-context-menu")}
                check(menu.findViewWithTag<TextView>("dropdown-option-0").text=="Редактировать")
                check(menu.findViewWithTag<TextView>("dropdown-option-3").text=="Удалить подключение")
                if(args.getString("capture")=="true")AppearanceBatchChecks.capture(host,menu.rootView,"expressive-row-menu")
            }
            sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            waitForIdleSync()
            main {click("expressive-server-groups")}
            selectMenu("Вторая подписка")
            main {
                check(decor().findViewWithTag<View>("server-row-${groups[1][0].id}")!=null)
                check(decor().findViewWithTag<View>("server-row-${groups[0][0].id}")==null)
            }
            report.putString("stage","traffic-accounting")
            ServerUsage.setEnabled(targetContext,true)
            val beforeDay=ServerUsage.recentDays(targetContext).last().totals
            val tracker=ServerUsage.Session(targetContext)
            val token=checkNotNull(ServerUsage.token(targetContext))
            TrafficState.reset("Expressive fixture")
            val samplesStart=SystemClock.elapsedRealtime()
            TrafficState.update(1024,2048,samplesStart)
            tracker.sample(1,usageId,1024,2048,token)
            TrafficState.update(1024,2048,samplesStart+2_000)
            tracker.sample(1,usageId,1024,2048,token)
            TrafficState.update(768,1024,samplesStart+4_000)
            tracker.sample(1,usageId,768,1024,token)
            TrafficState.update(1536,2560,samplesStart+6_000)
            tracker.sample(1,usageId,1536,2560,token)
            TrafficState.handover("Expressive fixture handover")
            TrafficState.update(512,1024,samplesStart+8_000)
            tracker.sample(2,usageId,512,1024,token)
            TrafficState.stop()
            val afterDay=ServerUsage.recentDays(targetContext).last().totals
            check(afterDay.sent-beforeDay.sent==2048L&&afterDay.received-beforeDay.received==3584L) {
                "Weekly traffic was miscounted across duplicate/lower samples or handover"
            }
            ServerUsage.flush(targetContext)
            check(ServerUsage.recentDays(targetContext).last().totals==afterDay)
            report.putString("stage","traffic-ui")
            main {
                click("expressive-tab-${ClientSettingsNavigation.TRAFFIC}")
                check(decor().findViewWithTag<View>("dashboard-traffic-data")!=null)
                check(decor().findViewWithTag<View>("dashboard-traffic-week-chart").isShown)
                check(decor().findViewWithTag<View>("dashboard-traffic-rate").isShown)
                check(decor().findViewWithTag<View>("dashboard-latency-measure")==null)
                check(decor().findViewWithTag<View>("dashboard-http-loss")!=null)
                check(decor().findViewWithTag<TextView>("dashboard-http-loss-state").text=="Подключитесь, чтобы увидеть график")
                check(decor().findViewWithTag<TextView>("dashboard-http-loss-percent").text=="—")
                host.navigate("Главная")
                click("expressive-tab-${ClientSettingsNavigation.TRAFFIC}")
                check(decor().findViewWithTag<View>("dashboard-traffic-rate").isShown)
            }
            capture("dark-stats")
            report.putString("stage","vpn-settings")
            main {
                click("dashboard-open-logs")
                check(decor().findViewWithTag<View>("screen-Логи")!=null)
                host.navigate(ClientSettingsNavigation.ROOT)
                val group=checkNotNull(decor().findViewWithTag<android.widget.LinearLayout>("expressive-connection-settings"))
                check(group.findViewWithTag<View>("settings-page-${ClientSettingsNavigation.VPN}")!=null)
                check(decor().findViewWithTag<View>("settings-invite")!=null)
                click("settings-page-${ClientSettingsNavigation.VPN}")
                check(decor().findViewWithTag<View>("settings-section-heading")!=null)
            }
            report.putString("stage","switch-style")
            main {checkExpressiveSwitch(host)}
            capture("dark-settings")
            report.putString("stage","settings-navigation-without-about")
            main {
                check(decor().findViewWithTag<View>("expressive-tab-О программе")==null)
                host.navigate("О программе")
                check(decor().findViewWithTag<View>("screen-Настройки")!=null)
                check(decor().findViewWithTag<View>("settings-page-${ClientSettingsNavigation.UPDATES}")!=null)
            }
            report.putString("stage","appearance-light")
            main {
                click("expressive-tab-${ClientSettingsNavigation.APPEARANCE}")
                click("appearance-theme-brightness")
                check(HomeUiTheme.mode(preferences)==HomeUiTheme.Mode.EXPRESSIVE_LIGHT)
                check(decor().findViewWithTag<View>("expressive-wallpaper-choose")!=null)
            }
            capture("light-settings")
            main {host.navigate(ClientSettingsNavigation.SERVERS)}
            capture("light-servers")
            report.putString("stage","servers-recreation")
            val monitor=addMonitor(MainActivity::class.java.name,null,false)
            try {
                main {host.recreate()}
                val next=checkNotNull(waitForMonitorWithTimeout(monitor,8_000)) as MainActivity
                check(next!==host)
                host=next
                recreated(host)
                await("Recreated activity did not retain Servers") {
                    decor().findViewWithTag<View>("screen-${ClientSettingsNavigation.SERVERS}")!=null&&
                        decor().findViewWithTag<View>("server-row-${groups[1][0].id}")!=null
                }
            } finally {removeMonitor(monitor)}
            main {host.navigate(ClientSettingsNavigation.APPEARANCE)}
            val sample=java.io.File(targetContext.cacheDir,"expressive-wallpaper-test.png")
            report.putString("stage","wallpaper")
            fun inspectWallpaperControls() {
                main {
                    val disclosure=checkNotNull(decor().findViewWithTag<View>("expressive-wallpaper-disclosure"))
                    check(!checkNotNull(decor().findViewWithTag<View>(ExpressiveWallpaper.Option.HOME_DIM.key)).isShown)
                    for(index in 0 until 3)checkNotNull(decor().findViewWithTag<View>("expressive-wallpaper-preview-$index"))
                    check(decor().findViewWithTag<View>("expressive-wallpaper-preview-3")==null)
                    disclosure.performClick()
                    check(checkNotNull(decor().findViewWithTag<View>(ExpressiveWallpaper.Option.HOME_DIM.key)).isShown)
                    preferences.edit().putBoolean(ExpressiveWallpaper.MATCH_COLORS,false).commit()
                    host.applyUserThemeColors()
                    val previous=Loft.ACCENT
                    checkNotNull(decor().findViewWithTag<android.widget.Switch>(ExpressiveWallpaper.MATCH_COLORS)).performClick()
                    val colors=checkNotNull(ExpressiveWallpaper.colorChoice())
                    val expected=UserThemeColors.customize(DashboardUi.palette(host,Loft.dark,customColors=false),Loft.dark,colors)
                    check(Loft.ACCENT==expected.accent)
                    checkNotNull(decor().findViewWithTag<android.widget.Switch>(ExpressiveWallpaper.MATCH_COLORS)).performClick()
                    check(Loft.ACCENT==previous)
                }
            }
            if(retainedWallpaper) {
                main {
                    check(preferences.edit().putBoolean(ExpressiveWallpaper.ENABLED,true).commit())
                    host.render()
                }
                await("Wallpaper image did not load") {ExpressiveWallpaper.colorChoice()!=null}
                inspectWallpaperControls()
                capture("wallpaper-settings")
                report.putString("wallpaper","PASS: three preset thumbnails, collapsed settings, automatic palette and restore; existing wallpaper retained")
                report.remove("stage")
                return
            }
            try {
                val pickerFilter=android.content.IntentFilter(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    addDataType("image/*")
                }
                val picker=addMonitor(pickerFilter,ActivityResult(android.app.Activity.RESULT_CANCELED,null),true)
                try {
                    main {click("expressive-wallpaper-choose")}
                    check(picker.hits==1) {"Wallpaper chooser did not send an image document intent"}
                } finally {removeMonitor(picker)}
                val bitmap=android.graphics.Bitmap.createBitmap(240,360,android.graphics.Bitmap.Config.ARGB_8888)
                try {
                    bitmap.eraseColor(android.graphics.Color.rgb(92,145,206))
                    android.graphics.Canvas(bitmap).drawRect(120f,0f,240f,360f,android.graphics.Paint().apply {
                        color=android.graphics.Color.rgb(228,136,75)
                    })
                    sample.outputStream().use {check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it))}
                }finally{bitmap.recycle()}
                val callback=MainActivity::class.java.getDeclaredMethod("onActivityResult",
                    Int::class.javaPrimitiveType,Int::class.javaPrimitiveType,Intent::class.java).apply{isAccessible=true}
                main {callback.invoke(host,ExpressiveWallpaper.REQUEST,android.app.Activity.RESULT_OK,
                    Intent().setData(android.net.Uri.fromFile(sample)))}
                await("Wallpaper import did not reach the appearance screen") {
                    preferences.getBoolean(ExpressiveWallpaper.ENABLED,false)&&decor().findViewWithTag<View>("expressive-wallpaper-remove")!=null
                }
                inspectWallpaperControls()
                report.putString("stage","wallpaper-options")
                fun setWallpaperOption(option:ExpressiveWallpaper.Option,value:Int) {
                    val slider=checkNotNull(decor().findViewWithTag<android.widget.SeekBar>(option.key))
                    check(slider.min==option.range.first&&slider.max==option.range.last)
                    check(slider.progress==option.read(preferences))
                    val action=android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id
                    if(slider.progress!=value)check(slider.performAccessibilityAction(action,Bundle().apply {
                        putFloat(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE,value.toFloat())
                    }))
                    check(option.read(preferences)==value)
                }
                val pixels=android.graphics.Bitmap.createBitmap(120,180,android.graphics.Bitmap.Config.ARGB_8888)
                fun wallpaperPixels():List<Int> {
                    val backdrop=checkNotNull(decor().background)
                    val previous=backdrop.copyBounds()
                    try {
                        pixels.eraseColor(android.graphics.Color.TRANSPARENT)
                        backdrop.setBounds(0,0,pixels.width,pixels.height)
                        backdrop.draw(android.graphics.Canvas(pixels))
                        return listOf(pixels.getPixel(58,90),pixels.getPixel(62,90))
                    } finally {backdrop.bounds=previous}
                }
                fun edgeDifference():Int {
                    val (left,right)=wallpaperPixels()
                    return kotlin.math.abs(android.graphics.Color.red(left)-android.graphics.Color.red(right))
                }
                try {
                    var sharpEdge=0
                    main {
                        setWallpaperOption(ExpressiveWallpaper.Option.HOME_DIM,100)
                        setWallpaperOption(ExpressiveWallpaper.Option.SCREEN_DIM,0)
                        setWallpaperOption(ExpressiveWallpaper.Option.SCREEN_BLUR,0)
                        setWallpaperOption(ExpressiveWallpaper.Option.SURFACE_OPACITY,50)
                        host.render()
                        sharpEdge=edgeDifference()
                        check(sharpEdge>90)
                        check(android.graphics.Color.alpha(DashboardUi.cardColor(host))==128)
                        check(android.graphics.Color.alpha(DashboardUi.cardColor(host,85))==217)
                        setWallpaperOption(ExpressiveWallpaper.Option.SCREEN_BLUR,100)
                        host.render()
                    }
                    await("Cached blur did not soften the wallpaper edge") {edgeDifference()<sharpEdge-15}
                    fun toggleGrayscale(enabled:Boolean)=main {
                        val grayscale=checkNotNull(decor().findViewWithTag<android.widget.Switch>(ExpressiveWallpaper.GRAYSCALE_OFFLINE))
                        check(grayscale.isChecked!=enabled)
                        grayscale.performClick()
                        check(preferences.getBoolean(ExpressiveWallpaper.GRAYSCALE_OFFLINE,false)==enabled)
                    }
                    toggleGrayscale(true)
                    await("Offline wallpaper did not turn grayscale") {
                        wallpaperPixels().all {
                            val channels=listOf(android.graphics.Color.red(it),android.graphics.Color.green(it),android.graphics.Color.blue(it))
                            channels.max()-channels.min()<3
                        }
                    }
                    toggleGrayscale(false)
                    await("Wallpaper did not return to color") {
                        wallpaperPixels().any {kotlin.math.abs(android.graphics.Color.red(it)-android.graphics.Color.blue(it))>20}
                    }
                    main {
                        host.navigate("Главная")
                        check(wallpaperPixels().all {it==Loft.BACKGROUND})
                        host.navigate(ClientSettingsNavigation.APPEARANCE)
                        setWallpaperOption(ExpressiveWallpaper.Option.HOME_DIM,10)
                    }
                } finally {pixels.recycle()}
                main {host.navigate("Главная")}
                capture("light-wallpaper")
                if(args.getString("swipe")=="true") {
                    report.putString("stage","live-wallpaper-swipe")
                    verifyWallpaperSwipe(host,report)
                }
                main {
                    host.navigate(ClientSettingsNavigation.APPEARANCE)
                    click("expressive-wallpaper-remove")
                }
                await("Wallpaper was not removed"){!preferences.getBoolean(ExpressiveWallpaper.ENABLED,false)}
            }finally{sample.delete()}
            main {
                host.navigate("Главная")
            }
            capture("light-home")
            report.remove("stage")
            report.putString("theme","PASS: theme families, live floating navigation on supported phones, Servers recreation, charts and history, Logs, Settings, switch states, About and wallpaper dim/blur/surfaces/grayscale")
        } finally {
            subscriptions.forEach(host.catalogue::removeSubscription)
            if(!retainedWallpaper)ExpressiveWallpaper.remove(targetContext)
            TrafficState.reset("")
            ServerUsage.setEnabled(targetContext,usageEnabled)
            check(weekStorage.edit().apply {savedUsage.forEach { (key,value)->putString(key,value) }}.commit())
            main {
                val restore=preferences.edit()
                keys.forEach(restore::remove)
                initial.forEach {(key,value) -> when(value) {
                    is String -> restore.putString(key,value)
                    is Boolean -> restore.putBoolean(key,value)
                    is Int -> restore.putInt(key,value)
                    else -> error("Unexpected theme preference type")
                }}
                check(restore.commit())
            }
        }
    }

    private fun verifyWallpaperSwipe(host:MainActivity, report:Bundle) {
        val decor=host.window.decorView
        val home="Главная"
        val servers=ClientSettingsNavigation.SERVERS
        val secure=android.view.WindowManager.LayoutParams.FLAG_SECURE
        val originalFlags=host.window.attributes.flags
        fun screen(name:String)=decor.findViewWithTag<View>("screen-$name")
        fun preview(name:String)=decor.findViewWithTag<View>("expressive-swipe-preview-$name")
        fun snapshot(name:String):List<Int> {
            Thread.sleep(110)
            val image=checkNotNull(uiAutomation.takeScreenshot()){"No compositor screenshot"}
            try {
                if(args.getString("swipe_capture")=="true") {
                    val directory=java.io.File(host.filesDir,"ui-qa").apply {mkdirs()}
                    java.io.File(directory,"expressive-swipe-$name.png").outputStream().use {
                        check(image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it))
                    }
                }
                val unobstructedY=(image.height*.45f).toInt()
                return listOf(image.getPixel(image.width/4,unobstructedY),image.getPixel(image.width*3/4,unobstructedY))
            }finally {image.recycle()}
        }
        main {
            check(host.prefs.edit().putBoolean("sectionSwipesEnabled",true).commit())
            check(screen(home)!=null)
            host.window.clearFlags(secure)
        }
        try {
            lateinit var outgoing:View
            var width=0
            var x=0f
            var y=0f
            main {
                outgoing=checkNotNull(screen(home)?.parent as? android.widget.ScrollView)
                val viewport=outgoing.parent as View
                width=viewport.width
                val point=IntArray(2).also(viewport::getLocationOnScreen)
                x=point[0]+width*.83f
                y=point[1]+viewport.height*.31f
                check(width>0&&preview(servers)==null)
            }
            var downTime=SystemClock.uptimeMillis()
            fun emit(action:Int,dx:Float) {
                val now=SystemClock.uptimeMillis()
                if(action==android.view.MotionEvent.ACTION_DOWN)downTime=now
                val event=android.view.MotionEvent.obtain(downTime,now,action,x+dx,y,0)
                try {host.dispatchTouchEvent(event)}finally {event.recycle()}
            }
            fun checkDrag(expected:Float) {
                val incoming=checkNotNull(preview(servers)){"Servers are missing during the drag"}
                check(screen(servers)==null&&screen(home)!=null)
                check(kotlin.math.abs(outgoing.translationX-expected)<1f)
                check(kotlin.math.abs(incoming.translationX-outgoing.translationX-width)<1f)
            }
            val a=android.view.MotionEvent.ACTION_DOWN
            val m=android.view.MotionEvent.ACTION_MOVE
            val slop=android.view.ViewConfiguration.get(host).scaledTouchSlop
            val background=snapshot("1-home")
            check(background.distinct().size==2){"The wallpaper colors are missing"}
            main {
                emit(a,0f)
                emit(m,-width*.32f)
                checkDrag(-width*.32f+slop)
                emit(m,-width*.17f)
                checkDrag(-width*.17f+slop)
                emit(android.view.MotionEvent.ACTION_CANCEL,-width*.17f)
            }
            Thread.sleep(530)
            main {
                check(screen(home)!=null&&preview(servers)==null&&outgoing.translationX==0f)
                emit(a,0f)
                emit(m,-width*.59f)
                checkDrag(-width*.59f+slop)
            }
            val during=snapshot("2-drag")
            check(background==during){"The wallpaper moved during the drag"}
            main {
                checkDrag(-width*.59f+slop)
                emit(android.view.MotionEvent.ACTION_UP,-width*.59f)
            }
            Thread.sleep(560)
            main {check(screen(home)==null&&screen(servers)!=null&&preview(servers)==null)}
            snapshot("3-servers")
            main {
                outgoing=checkNotNull(screen(servers)?.parent as? android.widget.ScrollView)
                val viewport=outgoing.parent as View
                val point=IntArray(2).also(viewport::getLocationOnScreen)
                x=point[0]+width*.08f
                y=point[1]+viewport.height*.45f
                emit(a,0f)
                emit(m,width*.65f)
                val incoming=checkNotNull(preview(home)) {"Home is missing during the return drag"}
                check(kotlin.math.abs(outgoing.translationX-(width*.65f-slop))<1f)
                check(kotlin.math.abs(outgoing.translationX-incoming.translationX-width)<1f)
                emit(android.view.MotionEvent.ACTION_UP,width*.65f)
            }
            Thread.sleep(560)
            main {check(screen(home)!=null&&screen(servers)==null&&preview(home)==null)}
            report.putString("expressiveSwipe","PASS: live pages track the finger both ways before UP, cancellation restores the screen, wallpaper stays fixed, release settles")
        }finally {main {host.window.setFlags(originalFlags,secure)}}
    }

    private fun checkExpressiveSwitch(host:MainActivity) {
        val standard=android.widget.Switch(host)
        val control=android.widget.Switch(host)
        host.tune(control)
        check(control.switchMinWidth==standard.switchMinWidth)
        check(control.splitTrack==standard.splitTrack)
        val trackTints=checkNotNull(control.trackTintList)
        val thumbTints=checkNotNull(control.thumbTintList)
        fun size(drawable:android.graphics.drawable.Drawable?)=checkNotNull(drawable).run {intrinsicWidth to intrinsicHeight}
        fun checkTint(track:Int,thumb:Int) {
            val state=control.drawableState
            check(trackTints.getColorForState(state,0)==track)
            check(thumbTints.getColorForState(state,0)==thumb)
        }
        for(checked in listOf(false,true)) {
            control.isChecked=checked
            standard.isChecked=checked
            check(size(control.trackDrawable)==size(standard.trackDrawable))
            check(size(control.thumbDrawable)==size(standard.thumbDrawable))
            val track=if(checked)Loft.ACCENT else Loft.LINE
            val thumb=Loft.MUTED
            checkTint(track,thumb)
            control.isEnabled=false
            val inactiveTrack=if(checked)Loft.mix(Loft.SURFACE,Loft.INK,.12f) else Loft.SURFACE
            checkTint(inactiveTrack,Loft.mix(Loft.SURFACE,Loft.INK,.38f))
            check(control.isChecked==checked)
            control.isEnabled=true
            checkTint(track,thumb)
        }
    }
    private fun logsConcurrency() {
        val directory=java.nio.file.Files.createTempDirectory(targetContext.cacheDir.toPath(),"logs-concurrency-").toFile()
        val separate=object:android.content.ContextWrapper(targetContext) {
            override fun getFilesDir()=directory
        }
        val worker=java.util.concurrent.Executors.newFixedThreadPool(3)
        val start=java.util.concurrent.CountDownLatch(1)
        try {
            val singles=worker.submit {
                start.await()
                repeat(48) {ClientEvents.record(separate,"Движки","concurrent-single-$it")}
            }
            val batches=worker.submit {
                start.await()
                repeat(24) {ClientEvents.recordBatch(separate,"Правила маршрутизации",listOf("concurrent-batch-${2*it}","concurrent-batch-${2*it+1}"))}
            }
            val reader=worker.submit {
                start.await()
                repeat(20) {ClientEvents.read(separate)}
            }
            start.countDown()
            listOf(singles,batches,reader).forEach {it.get(12,java.util.concurrent.TimeUnit.SECONDS)}
            val events=ClientEvents.read(separate).lineSequence().map {it.substringAfter("] ")}.filter {it.isNotBlank()}.toList()
            check(events.size==96&&events.toSet()==(0 until 48).flatMap {listOf("concurrent-single-$it","concurrent-batch-$it")}.toSet())
            val stamp=java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",java.util.Locale.ROOT).format(java.util.Date())
            val line="$stamp [Fixture] ${"a".repeat(1600)}\n"
            val file=java.io.File(directory,"client.log")
            file.writeText(line.repeat(LogRetention.MAX_BYTES/line.length))
            ClientEvents.record(separate,"Fixture","reserve-marker ${"b".repeat(1950)}")
            val buffered=file.length()
            check(buffered>LogRetention.MAX_BYTES)
            val retained=ClientEvents.read(separate)
            check("reserve-marker" in retained&&retained.toByteArray(Charsets.UTF_8).size<=LogRetention.MAX_BYTES)
            check(file.length()==buffered){"Reading a buffered journal compacted the file"}
            ClientEvents.recordBatch(separate,"Fixture",List(90){"compaction-$it ${"c".repeat(1950)}"})
            check(file.length()<=LogRetention.MAX_BYTES&&"compaction-89" in ClientEvents.read(separate))
        } finally {
            worker.shutdownNow()
            worker.awaitTermination(4,java.util.concurrent.TimeUnit.SECONDS)
            listOf("client.log","client.log.lock","client.log.bak","client.log.new").forEach {java.io.File(directory,it).delete()}
            directory.delete()
        }
    }
    private fun engineDownloadVisual(host: MainActivity, report: Bundle) {
        check(BuildConfig.ISOLATED_UI_FIXTURE)
        val abi = EnginePackage.abi(android.os.Build.SUPPORTED_ABIS.toList(), android.os.Process.is64Bit())
        val oldTheme = HomeUiTheme.mode(host.prefs)
        val assetName = EngineModules.assetName("sing-box", abi)
        val version = EnginePackage.ANDROID_STABLE_RELEASE
        val fixture = EnginePackage(abi, version,
            java.net.URI("https://github.com/${EnginePackage.REPOSITORY}/releases/download/$version/$assetName"),
            35_130_410, "0".repeat(64), "sing-box", 15)
        val importer = EngineImportUi(host)
        try {
            main {
                HomeUiTheme.editMode(host.prefs, HomeUiTheme.Mode.DARK).commit()
                host.applyUserThemeColors()
                host.navigate("Настройки")
                importer.attach(EngineImportUi.State("").apply {
                    requestedEngine = "sing-box"
                    asset = fixture
                    assets = listOf(fixture)
                    installerRejected("Android отклонил установку движка.")
                })
            }
            Thread.sleep(600)
            val popup = root("engine-install-manual-download")
            main {
                val cancel = checkNotNull(popup.findViewById<android.widget.Button>(android.R.id.button2))
                val download = checkNotNull(popup.findViewWithTag<android.widget.Button>("engine-install-manual-download"))
                val retry = checkNotNull(popup.findViewById<android.widget.Button>(android.R.id.button1))
                val actions = listOf(cancel, download, retry)
                check(actions.all { it.isShown && it.isEnabled && it.parent === cancel.parent })
                check(actions.map { it.text.toString() } == listOf("Отмена", "Скачать вручную", "Повторить в MCRF"))
                val bounds = actions.map { action ->
                    android.graphics.Rect().also { check(action.getGlobalVisibleRect(it)) }
                }
                check(bounds.map { it.top }.distinct().size == 1) { "Footer actions are stacked: $bounds" }
                check(bounds.zipWithNext().all { (left, right) -> left.right <= right.left }) {
                    "Footer actions are not in cancel, download, retry order: $bounds"
                }
            }
            val screenshot = checkNotNull(uiAutomation.takeScreenshot())
            val image = java.io.File(host.getExternalFilesDir(null), "engine-install-manual-preview.png")
            image.outputStream().use { screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            screenshot.recycle()
            report.putString("preview", image.name)
        } finally {
            main {
                val dialogField = EngineImportUi::class.java.getDeclaredField("dialog").apply { isAccessible = true }
                (dialogField.get(importer) as? android.app.AlertDialog)?.dismiss()
                HomeUiTheme.editMode(host.prefs, oldTheme).commit()
                host.applyUserThemeColors()
            }
        }
    }

    private fun verifyLiveRows(host: MainActivity, report: Bundle) {
        val connectivity = host.getSystemService(ConnectivityManager::class.java)
        fun vpn() = connectivity.activeNetwork?.takeIf {
            connectivity.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        }
        val deadline = SystemClock.elapsedRealtime() + 5_000
        while (vpn() == null && SystemClock.elapsedRealtime() < deadline) Thread.sleep(100)
        val network = checkNotNull(vpn()) { "Fixture default network is not the VPN" }
        val session = checkNotNull(McrfVpnService.liveConnectionSession())
        val server = "speed.cloudflare.com"
        val address = args.getString("live_address")?.let(android.net.InetAddresses::parseNumericAddress)
            ?: network.getAllByName(server).first()
        fun fixtureRow(row:LiveConnectionSnapshot.Row):Boolean {
            if(row.network!="tcp"||!row.destination.endsWith(":443"))return false
            val endpoint=row.destination.substringBeforeLast(':').removeSurrounding("[","]")
            return endpoint.equals(server,ignoreCase=true)||
                runCatching {android.net.InetAddresses.parseNumericAddress(endpoint)==address}.getOrDefault(false)
        }
        fun awaitFixtureRow(open:Boolean):LiveConnectionSnapshot.Available {
            val sampleDeadline=SystemClock.elapsedRealtime()+5_000
            do {
                val snapshot=McrfVpnService.activeConnections(session)
                check(snapshot !is LiveConnectionSnapshot.Inactive) {"Live fixture session changed"}
                check(snapshot !is LiveConnectionSnapshot.Unsupported) {"Live fixture module lacks active connection capability"}
                if(snapshot is LiveConnectionSnapshot.Available) {
                    val matches=snapshot.rows.filter(::fixtureRow)
                    // This is reached after an independently validated HTTPS 200.
                    // BS reports owned connected sockets, not byte counters.
                    if(open&&matches.any {snapshot.protectedTcp||it.received?.let {bytes->bytes>0}==true}||!open&&!snapshot.truncated&&matches.isEmpty())return snapshot
                }
                Thread.sleep(150)
            } while(SystemClock.elapsedRealtime()<sampleDeadline)
            error(if(open)"Fixture TCP connection with traffic is missing from the active snapshot"
                else "Fixture TCP destination did not disappear from a complete active snapshot")
        }
        awaitFixtureRow(open=false)
        network.socketFactory.createSocket().use { tcp ->
            tcp.connect(java.net.InetSocketAddress(address, 443), 9_000)
            val factory = javax.net.ssl.SSLSocketFactory.getDefault() as javax.net.ssl.SSLSocketFactory
            (factory.createSocket(tcp, server, 443, true) as javax.net.ssl.SSLSocket).use { secure ->
                secure.sslParameters = secure.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                secure.soTimeout = 9_000
                secure.startHandshake()
                secure.outputStream.write("GET /__down?bytes=8388608 HTTP/1.1\r\nHost: $server\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                val status = secure.inputStream.bufferedReader().readLine().orEmpty()
                check(status.startsWith("HTTP/1.1 200 ") || status.startsWith("HTTP/1.0 200 ")) { "Live test endpoint did not return HTTP 200" }
                val snapshot=awaitFixtureRow(open=true)
                report.putInt("liveTcpRows",snapshot.rows.count(::fixtureRow))
                report.putBoolean("liveTcpProtectedScope",snapshot.protectedTcp)
            }
        }
        awaitFixtureRow(open=false)
        report.putInt("liveTcpChecks",report.getInt("liveTcpChecks")+1)
        report.putInt("liveTcpClosedChecks",report.getInt("liveTcpClosedChecks")+1)
    }

    private fun naiveMosh(host: MainActivity, report: Bundle) {
        check(BuildConfig.ISOLATED_UI_FIXTURE && android.net.VpnService.prepare(host) == null)
        check(!McrfVpnService.hasActiveSession())
        val snapshot = ProfileStore.historySnapshot(host)
        val ready = java.io.File(host.filesDir, "naive-mosh.ready")
        val link = String(android.util.Base64.decode(args.getString("profile"), android.util.Base64.DEFAULT), Charsets.UTF_8)
        val initial = ServerImport.read(link).single()
        check(initial.protocol == "naive")
        val enabled = args.getString("uot") == "on"
        val firefox = args.getString("tlsFirefox") == "true"
        val edits = ConnectionEdits.snapshot(initial)
        edits.getJSONObject("outbound").put("udp_over_tcp", enabled)
        val entry = ConnectionEdits.apply(initial, edits)
        val catalogue = ConnectionCatalogue("").apply { add(link); edit(entry.id, edits) }
        val route = RouteRules.defaults().put("appMode", "include")
            .put("vpnApps", org.json.JSONArray(listOf(host.packageName, "org.mcrf.moshqa")))
        try {
            ready.delete()
            ProfileStore.withoutHistory {
                ProfileStore(host, "connections.enc").write(catalogue.serialize())
                ProfileStore(host, "routing.enc").write(route.toString())
                ProfileStore(host).write(ServerImport.build(listOf(entry), entry.id, false, 60, 50, "Cloudflare").toString())
                if (firefox) {
                    val tuning = CoreTuningStore(host)
                    tuning.save(tuning.load().copy(fingerprint = "firefox"))
                }
            }
            ClientPrimarySelection.select(host, "singbox")
            main {
                host.prefs.edit().putBoolean(VpnOwnerIsolation.KEY, false)
                    .putBoolean("automatic", false).putBoolean("tun", true)
                    .putBoolean("applyRoutes", true).putBoolean(BsDetectionMonitor.KEY, false)
                    .putBoolean("catalogueProfile", true).putString("selected", entry.id).commit()
                host.startForegroundService(Intent(host, McrfVpnService::class.java)
                    .setAction(McrfVpnService.START).putExtra("tun", true).putExtra("applyRoutes", true))
            }
            val connectivity = host.getSystemService(ConnectivityManager::class.java)
            val deadline = SystemClock.elapsedRealtime() + 35_000
            fun vpn() = connectivity.activeNetwork?.takeIf {
                connectivity.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            }
            while ((!McrfVpnService.ownsSystemTunnel() || vpn() == null) && SystemClock.elapsedRealtime() < deadline) Thread.sleep(100)
            check(McrfVpnService.ownsSystemTunnel() && vpn() != null) { "Naive fixture VPN did not start: ${McrfVpnService.status}" }
            if (firefox) {
                val tunnel = checkNotNull(vpn())
                val connection = tunnel.openConnection(URL("https://www.cloudflare.com/cdn-cgi/trace")) as HttpsURLConnection
                try {
                    connection.connectTimeout = 9000
                    connection.readTimeout = 9000
                    connection.useCaches = false
                    check(connection.responseCode == 200) { "HTTPS through Naive did not return HTTP 200" }
                    val exit = connection.inputStream.bufferedReader().use { lines ->
                        lines.lineSequence().take(30).firstOrNull { it.startsWith("ip=") }?.removePrefix("ip=")
                    }
                    check(exit == args.getString("expectedExit")) { "HTTPS did not use the test server's public IP" }
                    report.putBoolean("firefoxHttpsExitVerified", true)
                    report.putLong("vpnHandle", tunnel.networkHandle)
                } finally { connection.disconnect() }
            }
            ready.writeText("vpn=${vpn()?.networkHandle} uot=$enabled")
            val hold = SystemClock.elapsedRealtime() + 35_000
            while (ready.isFile && SystemClock.elapsedRealtime() < hold) Thread.sleep(100)
            report.putString("naiveMosh", "System VPN owned by fixture, UDP over TCP=$enabled")
        } finally {
            ready.delete()
            main { host.startService(Intent(host, McrfVpnService::class.java).setAction(McrfVpnService.STOP)) }
            val deadline = SystemClock.elapsedRealtime() + 12_000
            while (McrfVpnService.hasActiveSession() && SystemClock.elapsedRealtime() < deadline) Thread.sleep(100)
            check(!McrfVpnService.hasActiveSession())
            ProfileStore.withoutHistory { ProfileStore.replaceAll(host, snapshot) }
        }
    }
    private fun traffic(report:Bundle){
        val manager=targetContext.getSystemService(ConnectivityManager::class.java)
        fun vpn()=manager.getNetworkCapabilities(manager.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)==true
        check(vpn()){ "Test UID has no default VPN; refusing to label direct traffic as VPN" }
        val source=ResourceMonitorTemperatureSource();val total=AtomicLong();val errors=AtomicLong();val stopped=AtomicBoolean()
        val started=SystemClock.elapsedRealtime();val duration=if(args.getString("short")=="true")60_000L else 600_000L
        val sensors=(0 until 128).map {java.io.File("/sys/class/thermal/thermal_zone$it")}.mapNotNull {zone->
            try{val type=java.io.File(zone,"type").readText().trim();if(ResourceMonitorTemperatureValues.cpuSensor(type)) zone to type else null}catch(_:Exception){null}
        }.take(16)
        val rawOutput=java.io.File(targetContext.filesDir,"thermal-raw.jsonl").apply {writeText("")}
        var lastStatus=-10000L
        val output=java.io.File(targetContext.filesDir,"traffic-samples.jsonl")
        val threads=(0 until 4).map {index->Thread({
            val block=ByteArray(32*1024);var ownBytes=0L
            while(!stopped.get()&&SystemClock.elapsedRealtime()-started<duration&&total.get()<256L*1024*1024){
                var connection:HttpsURLConnection?=null
                try{
                    check(vpn());connection=URL("https://speed.cloudflare.com/__down?bytes=8388608&qa=$index").openConnection() as HttpsURLConnection
                    connection.connectTimeout=12000;connection.readTimeout=12000;connection.useCaches=false
                    check(connection.responseCode==200)
                    connection.inputStream.use {input->while(!stopped.get()&&SystemClock.elapsedRealtime()-started<duration){
                        val count=input.read(block);if(count<0)break
                        total.addAndGet(count.toLong());ownBytes+=count
                        val due=started+ownBytes*1000/(96*1024)
                        while(!stopped.get()&&SystemClock.elapsedRealtime()<due)Thread.sleep(minOf(200,due-SystemClock.elapsedRealtime()).coerceAtLeast(1))
                    }}
                }catch(_:Exception){errors.incrementAndGet();Thread.sleep(1000)}finally{connection?.disconnect()}
            }
        },"qa-traffic-$index").apply {start()}}
        try{
            while(SystemClock.elapsedRealtime()-started<duration&&!stopped.get()){
                val now=SystemClock.elapsedRealtime();val temperature=source.read(targetContext,now)
                val currentVpn=vpn()
                val row=JSONObject().put("elapsedMs",now-started).put("bytes",total.get()).put("errors",errors.get()).put("vpn",currentVpn)
                    .put("battery",temperature.batteryCelsius?:JSONObject.NULL).put("cpu",temperature.cpuCelsius?:JSONObject.NULL).put("thermal",temperature.thermalStatus?:JSONObject.NULL)
                val readings=org.json.JSONArray()
                sensors.forEach {(zone,type)->
                    val raw=try{java.io.File(zone,"temp").readText().trim()}catch(_:Exception){null}
                    readings.put(JSONObject().put("zone",zone.name).put("type",type).put("celsius",ResourceMonitorTemperatureValues.cpu(raw)?:JSONObject.NULL))
                }
                row.put("sensors",readings)
                rawOutput.appendText(row.toString()+"\n")
                if(now-started-lastStatus>=10000){output.appendText(row.toString()+"\n");sendStatus(0,Bundle().apply {putString("sample",row.toString())});lastStatus=now-started}
                check(currentVpn){"VPN route disappeared"}
                check((temperature.thermalStatus?:0)<3&&(temperature.batteryCelsius?:0.0)<43){"Thermal stop threshold reached"}
                Thread.sleep(if(now-started<20000)200 else 1000)
            }
        }finally{stopped.set(true);threads.forEach {it.join(15000)};check(threads.none {it.isAlive})}
        check(total.get()>16L*1024*1024){"Insufficient real traffic"}
        report.putString("traffic","PASS: elapsed=${SystemClock.elapsedRealtime()-started}ms bytes=${total.get()} errors=${errors.get()}; default VPN verified every sample")
    }
    private fun anubisStatus(host:MainActivity,report:Bundle){
        main {ManagedAppFreezeUi::class.java.getDeclaredMethod("showWirelessAdbSetup",MainActivity::class.java).apply {isAccessible=true}.invoke(ManagedAppFreezeUi,host)}
        Thread.sleep(200)
        main {
            val popup=root("anubis-pairing-status")
            val status=popup.findViewWithTag<TextView>("anubis-pairing-status")
            val code=popup.findViewWithTag<View>("anubis-pairing-code")
            check(status.parent===code.parent)
            val parent=status.parent as android.view.ViewGroup
            check(parent.indexOfChild(status)==parent.indexOfChild(code)+1)
            check(status.currentTextColor!=(Loft.MUTED))
            status.text=AnubisPairingStage.CONNECTING.progress
            status.requestRectangleOnScreen(android.graphics.Rect(0,0,status.width,status.height),true)
            AppearanceBatchChecks.capture(host,popup,"anubis-visible-status")
            action(popup,false)
        }
        report.putString("anubisStatus","PASS: orange live status immediately below six-digit field; no pairing or permissions invoked by this UI check")
    }
    private fun liveMotion(host:MainActivity, report:Bundle) {
        check(!McrfVpnService.hasActiveSession()) { "Stop existing fixture VPN before test" }
        check(android.net.VpnService.prepare(targetContext)==null) { "Fixture VPN consent required" }
        check(ClientPrimarySelection.selected(targetContext)=="singbox") { "Fixture requires installed sing-box" }
        val readyUntil=SystemClock.elapsedRealtime()+12_000
        while(host.working() && SystemClock.elapsedRealtime()<readyUntil) Thread.sleep(40)
        check(!host.working())
        val original=HomeUiTheme.mode(host.prefs)
        val originalTun=host.prefs.getBoolean("tun",true)
        val originalSelected=host.selected
        val nodes=host.catalogue.entries().filter { it.protocol.equals("vless",true)&&
            !it.host.endsWith(".invalid")&&!it.host.endsWith(".test")&&!it.host.startsWith("127.") }.take(6)
        check(nodes.isNotEmpty()) { "No saved VLESS profiles" }
        val measured=ProbeCoordinator.measureCatalogue(targetContext,nodes,ProbeCoordinator.cancellationToken()).delays
        val fastest=nodes.filter { (measured[it.id]?:-1)>=0 }.minByOrNull { measured.getValue(it.id) }
        checkNotNull(fastest) { "No measured VLESS profiles answered" }

        val thread=android.os.HandlerThread("mcrf-frame-qa").apply {start()}
        val handler=android.os.Handler(thread.looper)
        val frameTimes=mutableListOf<Long>()
        val slowFrames=mutableListOf<String>()
        val slowDispatch=mutableListOf<String>()
        val collect=AtomicBoolean(false)
        val mainThread=android.os.Looper.getMainLooper().thread
        val stacks=mutableMapOf<String,Int>()
        val sampleRunning=AtomicBoolean(true)
        val sampler=Thread({
            while(sampleRunning.get()) {
                if(collect.get()) {
                    val trace=mainThread.stackTrace
                    if(trace.any { it.className=="android.app.ActivityThread"&&it.methodName=="handleServiceArgs" }) {
                        val frames=trace.takeWhile { it.methodName!="handleServiceArgs" }
                            .filter { it.className !in setOf("java.lang.Thread","dalvik.system.VMStack") }.take(16)
                            .joinToString(" > ") { it.className.substringAfterLast('.')+"."+it.methodName }
                        if(frames.isNotBlank())synchronized(stacks){stacks[frames]=(stacks[frames]?:0)+1}
                    }
                }
                Thread.sleep(8)
            }
        },"mcrf-ui-qa-samples").apply {isDaemon=true}
        var dispatchStart=0L
        var dispatchKey=""
        val printer=android.util.Printer { line ->
            if(line.startsWith(">>>>>")&&collect.get()) {
                dispatchStart=SystemClock.uptimeMillis()
                val target=line.substringAfter("Handler (","").substringBefore(')')
                val callback=line.substringAfter("} ","").substringBefore(':')
                dispatchKey=target.takeIf {it.matches(Regex("[a-zA-Z0-9_.$]+"))}.orEmpty()+
                    "/"+callback.takeIf {it.matches(Regex("[a-zA-Z0-9_.$]+(?:@([0-9a-f]+))?"))}?.substringBefore('@').orEmpty()+
                    "/"+line.substringAfterLast(':').trim().toIntOrNull()
            } else if(line.startsWith("<<<<<")&&dispatchStart!=0L) {
                val elapsed=SystemClock.uptimeMillis()-dispatchStart
                if(elapsed>=24&&slowDispatch.size<24)slowDispatch.add(dispatchKey+"="+elapsed+"ms")
                dispatchStart=0L
            }
        }
        val listener=android.view.Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
            val duration=metrics.getMetric(android.view.FrameMetrics.TOTAL_DURATION)
            if(collect.get()&&duration>0)synchronized(frameTimes) {
                frameTimes.add(duration)
                if(duration>50_000_000) {
                    val pieces=listOf("queue" to android.view.FrameMetrics.UNKNOWN_DELAY_DURATION,
                        "input" to android.view.FrameMetrics.INPUT_HANDLING_DURATION,
                        "animation" to android.view.FrameMetrics.ANIMATION_DURATION,
                        "layout" to android.view.FrameMetrics.LAYOUT_MEASURE_DURATION,
                        "draw" to android.view.FrameMetrics.DRAW_DURATION,
                        "sync" to android.view.FrameMetrics.SYNC_DURATION,
                        "swap" to android.view.FrameMetrics.SWAP_BUFFERS_DURATION)
                    slowFrames.add(pieces.joinToString(" ") { (name,id)->name+"="+metrics.getMetric(id)/1_000_000 }+
                        if(android.os.Build.VERSION.SDK_INT>=31) " gpu="+metrics.getMetric(android.view.FrameMetrics.GPU_DURATION)/1_000_000 else "")
                }
            }
        }
        fun capture(label:String, action:()->Unit) {
            synchronized(frameTimes){frameTimes.clear();slowFrames.clear()}
            main {slowDispatch.clear()}
            synchronized(stacks){stacks.clear()}
            collect.set(true)
            try {
                main {
                    val time=SystemClock.elapsedRealtime()
                    action()
                    report.putLong(label+"-click_ms",SystemClock.elapsedRealtime()-time)
                }
                Thread.sleep(550)
            } finally { collect.set(false) }
            val frames=synchronized(frameTimes){frameTimes.toList()}
            check(frames.isNotEmpty()) { "No frame metrics for "+label }
            val sorted=frames.sorted()
            report.putString(label,"frames="+frames.size+
                " p95_ms="+sorted[((sorted.size*95+99)/100)-1]/1_000_000+
                " max_ms="+sorted.last()/1_000_000+" over50ms="+frames.count {it>50_000_000})
            val slow=synchronized(frameTimes){slowFrames.toList()}
            if(slow.isNotEmpty()) report.putString(label+"-slow",slow.joinToString(" | "))
            main {
                if(slowDispatch.isNotEmpty())report.putString(label+"-dispatch",slowDispatch.joinToString(" | "))
            }
            val sampled=synchronized(stacks){stacks.entries.sortedByDescending {it.value}.take(5).map {it.value.toString()+" "+it.key}}
            if(sampled.isNotEmpty())report.putString(label+"-service_stacks",sampled.joinToString(" | "))
        }
        fun waitFor(description:String, condition:()->Boolean) {
            val deadline=SystemClock.elapsedRealtime()+28_000
            while(!condition()&&SystemClock.elapsedRealtime()<deadline)Thread.sleep(75)
            check(condition()) { description }
        }
        fun stop() {
            if(McrfVpnService.hasActiveSession())main {
                host.startService(Intent(host,McrfVpnService::class.java).setAction(McrfVpnService.STOP))
            }
            waitFor("Fixture VPN did not stop") {!McrfVpnService.hasActiveSession()}
        }
        try {
            sampler.start()
            main {
                host.prefs.edit().putBoolean("tun",true).commit()
                host.select(fastest.id)
                host.window.addOnFrameMetricsAvailableListener(listener,handler)
                android.os.Looper.getMainLooper().setMessageLogging(printer)
            }
            for(mode in listOf(HomeUiTheme.Mode.EXPRESSIVE_DARK, HomeUiTheme.Mode.EXPRESSIVE_LIGHT)) {
                main {
                    HomeUiTheme.editMode(host.prefs,mode).commit()
                    host.applyUserThemeColors()
                    host.navigate("Главная")
                }
                val button=checkNotNull(host.window.decorView.findViewWithTag<View>("dashboard-vpn-power"))
                capture(mode.key+"-start") { check(button.performClick()) }
                waitFor("Rendered VPN did not connect") {McrfVpnService.ownsSystemTunnel()&&
                    McrfVpnService.status.startsWith("VPN подключён")}
                val manager=targetContext.getSystemService(ConnectivityManager::class.java)
                check(manager.allNetworks.any { manager.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)==true })
                report.putString(mode.key+"-vpn","Android VPN active and owned by the fixture")
                capture(mode.key+"-stop") { check(button.performClick()) }
                waitFor("VPN did not stop from Material") {!McrfVpnService.hasActiveSession()}
            }
        } finally {
            collect.set(false)
            sampleRunning.set(false)
            sampler.join(250)
            try { stop() } finally {
                main {
                    host.window.removeOnFrameMetricsAvailableListener(listener)
                    android.os.Looper.getMainLooper().setMessageLogging(null)
                    if(originalSelected!=null)host.select(originalSelected)
                    host.prefs.edit().putBoolean("tun",originalTun).commit()
                    HomeUiTheme.editMode(host.prefs,original).commit()
                    host.applyUserThemeColors()
                }
                thread.quitSafely()
            }
        }
    }

    private fun primaryBackup(report:Bundle) {
        val context=targetContext
        check(BuildConfig.ISOLATED_UI_FIXTURE&&android.net.VpnService.prepare(context)==null) {
            "The isolated app must already have VPN consent"
        }
        val manager=context.getSystemService(ConnectivityManager::class.java)
        fun isVpn(network:android.net.Network?)=
            manager.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)==true
        fun anyVpn()=manager.allNetworks.any(::isVpn)
        check(!anyVpn()&&!McrfVpnService.hasActiveSession()&&!McrfVpnService.cleanupPending()) {
            "Primary backup check requires an idle VPN service"
        }
        val reserve = args.getString("reserve_core") ?: "singbox"
        check(reserve in setOf("singbox", ClientXrayPrimaryIdentity.KIND))
        val reserveCore = ClientPrimaryCorePolicy.Core.parse(reserve)
        val verifyTraffic = args.getString("verify_traffic") == "true"
        check(reserve != ClientXrayPrimaryIdentity.KIND || verifyTraffic)
        EngineUpdatePrimary.installation(context,"steer")
        EngineUpdatePrimary.installation(context,reserveCore.kind)
        val catalogue=Connections(context).apply {load()}
        val pinnedId=args.getString("server_id") ?: args.getString("xpnet_server_index")?.let { value ->
            val group = catalogue.materialServerGroups().single { it.title.contains("xpnet", ignoreCase = true) }
            group.entries[value.toInt()].id
        } ?: JSONObject(
            java.io.File(context.cacheDir,"protocol-timing-202-fixture.json").readText()).getString("vless")
        check(pinnedId.matches(Regex("[0-9a-f]{64}")))
        val entry=checkNotNull(catalogue.entries().singleOrNull {
            it.id==pinnedId&&it.protocol=="vless"&&it.configuration==null&&it.carrier==null&&!it.whitelists
        }) {"The pinned fixture must be a manually selectable VLESS entry"}
        val routes=RouteRules.defaults().put("appMode","include")
            .put("vpnApps",org.json.JSONArray(listOf(context.packageName)))
            .put(ServerRoutingComposition.MODE,"mcrf")
        val source=ServerImport.build(listOf(entry),entry.id,false,60,50,"Cloudflare")
        DnsConfig.applyGenerated(source,routes.getJSONObject("globalDns"))
        val profileStore=ProfileStore(context)
        val routingStore=ProfileStore(context,"routing.enc")
        val settingsStore=ProfileStore(context,"preferences.enc")
        val savedDocuments=listOf(profileStore,routingStore,settingsStore).associateWith {it.read()}
        val settings=JSONObject(savedDocuments.getValue(settingsStore).ifBlank {"{}"})
        val behavior=settings.optJSONObject(ClientBehaviorSettings.KEY)?.let(ClientBehaviorSettings::fromJson)
            ?:ClientBehaviorSettings()
        settings.remove(ConditionProfiles.KEY)
        settings.put(ClientBehaviorSettings.KEY,behavior.withRecovery(false)
            .copy(dnsViaProxy=true,killSwitchBeta=false,resetOnWake=false,resetOnNetworkChange=false).json())
        val prefs=context.getSharedPreferences("MainActivity",0)
        val changedKeys=listOf(ClientPrimarySelection.KEY,ExperienceModeStore.KEY,PrimaryFallbackPolicy.KEY,PrimaryFallbackPolicy.ORDER_KEY,
            BsDetectionMonitor.KEY,"selected","automatic","catalogueProfile","wantedRunning",
            McrfVpnService.RECOVERY_USER_STOPPED,AppLaunchShortcuts.LAST_VPN_SERVER)
        check(!SafeModeStore(context).enabled()&&!prefs.getBoolean("wantedRunning",false)) {
            "Disable safe mode and fully stop the isolated VPN before the check"
        }
        val savedPrefs=prefs.all.filterKeys {it in changedKeys}
        val usagePrefs=ServerUsage.preferences(context)
        val usageEnabled=usagePrefs.all[ServerUsage.ENABLED] as? Boolean
        val savedFailure=LastConnectionFailure.detail()
        var started=false
        fun await(timeoutMs:Long,message:String,ready:()->Boolean) {
            val end=SystemClock.elapsedRealtime()+timeoutMs
            while(!ready()&&SystemClock.elapsedRealtime()<end)SystemClock.sleep(50)
            check(ready()) {message}
        }
        fun stop() {
            if(!started)return
            if(McrfVpnService.hasActiveSession())main {
                context.startService(Intent(context,McrfVpnService::class.java).setAction(McrfVpnService.STOP))
            }
            await(15_000,"The fixture VPN did not fully stop") {
                !McrfVpnService.hasActiveSession()&&!McrfVpnService.cleanupPending()&&!anyVpn()
            }
            started=false
        }
        val attempt="primary-backup-${java.util.UUID.randomUUID()}"
        val backupLog="Пробуем запасной движок · ${reserveCore.label}"
        fun loadPhaseLog(marker:String)=ClientEvents.read(context).substringAfter(marker,"")
        fun start(enabled:Boolean):String {
            check(prefs.edit().putBoolean(PrimaryFallbackPolicy.KEY,enabled).commit())
            val marker="$attempt-$enabled"
            ClientEvents.record(context,"Fixture",marker)
            LastConnectionFailure.clear()
            started=true
            main {
                context.startForegroundService(Intent(context,McrfVpnService::class.java)
                    .setAction(McrfVpnService.START).putExtra("tun",true).putExtra("applyRoutes",true)
                    .putExtra(McrfVpnService.MANUAL_VPN,true))
            }
            return marker
        }
        try {
            check(prefs.edit().putString(ClientPrimarySelection.KEY,"steer")
                .putString(ExperienceModeStore.KEY,ExperienceMode.EXPERT.id).putString("selected",entry.id)
                .putBoolean("automatic",false).putBoolean("catalogueProfile",true)
                .putString(PrimaryFallbackPolicy.ORDER_KEY,reserve)
                .putBoolean(BsDetectionMonitor.KEY,false).commit())
            check(usagePrefs.edit().putBoolean(ServerUsage.ENABLED,false).commit())
            ProfileStore.withoutHistory {
                routingStore.write(routes.toString())
                settingsStore.write(settings.toString())
                profileStore.write(source.toString())
            }
            val off=start(false)
            await(12_000,"Steer did not return the strict DNS capability failure") {
                LastConnectionFailure.detail()==StrictProxyDns.REQUIRES_ROUTER
            }
            check(!anyVpn()&&!McrfVpnService.ownsSystemTunnel()) {"A VPN was started with fallback disabled"}
            stop()
            val offLog=loadPhaseLog(off)
            check("основной=steer" in offLog&&backupLog !in offLog) {
                "Fallback disabled phase did not keep the Steer failure"
            }
            report.putString("fallbackOff","PASS: Steer strict DNS capability failure without a VPN")

            val on=start(true)
            await(35_000,"${reserveCore.label} backup did not establish a system VPN for the selected VLESS profile") {
                val status=McrfVpnService.status
                ConnectionPresentation.connected(status)&&status.endsWith("запасной ${reserveCore.label}")&&
                    McrfVpnService.selectedId==entry.id&&McrfVpnService.ownsSystemTunnel()&&isVpn(manager.activeNetwork)
            }
            val onLog=loadPhaseLog(on)
            check("основной=steer" in onLog&&onLog.lineSequence().count {backupLog in it}==1)
            check(ClientPrimarySelection.selected(context)=="steer"&&ClientBehaviorStore.load(context).dnsViaProxy)
            check(prefs.getString("selected",null)==entry.id)
            report.putString("fallbackOn","PASS: ${reserveCore.label} owns the system VPN and preserves VLESS, Steer selection and strict DNS")
            if(verifyTraffic) {
                val probe=DiagnosticsPipeline(checkNotNull(RealServiceProbe.captureSystemVpn(context)))
                val observations=listOf("google-site","cloudflare-site").map { id ->
                    val target=checkNotNull(ServiceTestCatalog.find(id))
                    val token=DiagnosticCancellation(7000)
                    try { probe.execute(DiagnosticRequest(target,DiagnosticPath.DIRECT),token) }
                    finally { token.cancel() }
                }
                report.putString("https",observations.joinToString(" | ",transform=TrafficStartupDiagnostics::diagnosticEvidence))
                check(observations.any { it.state==DiagnosticState.AVAILABLE }) {
                    "Both HTTPS checks through the backup VPN failed"
                }
            }
        } finally {
            stop()
            try {
                ProfileStore.withoutHistory {
                    savedDocuments.forEach { (store, sourceText) -> store.write(sourceText) }
                }
                check(savedDocuments.all { (store, sourceText) -> store.read()==sourceText })
            } finally {
                check(prefs.edit().apply {
                    changedKeys.forEach { key ->
                        when(val value=savedPrefs[key]) {
                            null->remove(key)
                            is String->putString(key,value)
                            is Boolean->putBoolean(key,value)
                            else->error("Unexpected fixture preference type")
                        }
                    }
                }.commit())
                check(usagePrefs.edit().apply {
                    if(usageEnabled==null)remove(ServerUsage.ENABLED) else putBoolean(ServerUsage.ENABLED,usageEnabled)
                }.commit())
                if(savedFailure==null)LastConnectionFailure.clear() else LastConnectionFailure.remember(savedFailure)
                check(prefs.all.filterKeys {it in changedKeys}==savedPrefs)
            }
        }
        report.putString("result","PASS: primary backup fixture restored")
    }

    private fun connectionTimingEntries(host: MainActivity): List<ServerImport.Server> {
        check(BuildConfig.ISOLATED_UI_FIXTURE)
        val deadline = SystemClock.elapsedRealtime() + 12_000
        while (host.working() && SystemClock.elapsedRealtime() < deadline) Thread.sleep(50)
        check(!host.working()) { "Fixture catalogue did not finish loading" }
        return host.catalogue.entries().distinctBy { it.id }
    }

    private fun protocolLoopbackTiming(host: MainActivity, report: Bundle) {
        check(BuildConfig.ISOLATED_UI_FIXTURE && android.os.Build.HARDWARE in setOf("ranchu", "goldfish"))
        val port = requireNotNull(args.getString("loopback_port")).toInt()
        require(port in 1024..65535)
        check(args.getString("profile_indices") == null && args.getString("baseline") != "true")
        val before = connectionTimingEntries(host)
        check(before.isEmpty()) { "Loopback timing requires an empty fixture catalogue" }
        val oldEngine = host.prefs.getString(ClientPrimarySelection.KEY, null)
        val oldSelected = host.prefs.getString("selected", null)
        val oldAutomatic = host.prefs.all["automatic"] as? Boolean
        val oldConfirmed = host.prefs.all[ClientPrimarySelection.DUAL_CONFIRMED] as? Boolean
        val link = "socks://10.0.2.2:$port#Timing-Loopback"
        val entry = ServerImport.read(link).single()
        try {
            ClientPrimarySelection.select(host, "singbox")
            check(host.catalogue.add(link) == 1)
            args.putString("profile_indices", "0")
            protocolTiming(host, report)
        } finally {
            host.catalogue.remove(entry.id)
            host.prefs.edit().putString(ClientPrimarySelection.KEY, oldEngine)
                .putString("selected", oldSelected).apply {
                    if (oldAutomatic == null) remove("automatic") else putBoolean("automatic", oldAutomatic)
                    if (oldConfirmed == null) remove(ClientPrimarySelection.DUAL_CONFIRMED)
                    else putBoolean(ClientPrimarySelection.DUAL_CONFIRMED, oldConfirmed)
                }.commit()
            args.remove("profile_indices")
        }
    }

    private fun routeDialogs(host:MainActivity,report:Bundle){
        check(BuildConfig.ISOLATED_UI_FIXTURE)
        val migrationFixture=host.getSharedPreferences("routing-ui-merge-verification",0)
        try {
            migrationFixture.edit().clear().putBoolean(ConnectionAppearance.MERGED,false)
                .putBoolean(ConnectionAppearance.MERGED_DEFAULT_APPLIED,true).apply()
            ConnectionAppearance.applyMergedDefault(migrationFixture)
            check(migrationFixture.getBoolean(ConnectionAppearance.MERGED,false))
            migrationFixture.edit().putBoolean(ConnectionAppearance.MERGED,false).apply()
            ConnectionAppearance.applyMergedDefault(migrationFixture)
            check(!migrationFixture.getBoolean(ConnectionAppearance.MERGED,true))
            check(host.prefs.getBoolean(ConnectionAppearance.MERGED_DEFAULT_210_APPLIED,false))
        }finally {host.deleteSharedPreferences("routing-ui-merge-verification")}
        fun views(root:View):Sequence<View> = sequence {
            yield(root)
            if(root is android.view.ViewGroup)for(i in 0 until root.childCount)yieldAll(views(root.getChildAt(i)))
        }
        fun shown()=android.view.inspector.WindowInspector.getGlobalWindowViews().asSequence()
            .flatMap(::views).filter {it.isShown}
        fun tagged(tag:String):View=checkNotNull(shown().firstOrNull {it.tag==tag}) {"Missing $tag"}
        fun button(text:String):android.widget.Button=checkNotNull(shown().filterIsInstance<android.widget.Button>()
            .firstOrNull {it.text.toString().equals(text,true)}) {"Missing action $text"}
        main {host.navigate(ClientSettingsNavigation.ROUTES)}
        main {host.window.decorView.findViewWithTag<View>("routes-section-rules")?.performClick()}
        val renderDeadline=android.os.SystemClock.elapsedRealtime()+8_000
        var routeReady=false
        while(!routeReady&&android.os.SystemClock.elapsedRealtime()<renderDeadline){
            main {routeReady=host.window.decorView.findViewWithTag<View>("routing-default-exit-choice")?.isShown==true}
            if(!routeReady)Thread.sleep(60)
        }
        main {
            val defaults=tagged("routing-default-traffic")
            val exit=tagged("routing-default-exit-choice")
            val actions=tagged("routing-special-actions")
            val timeout=tagged("routing-add-timeout")
            check(exit.parent===defaults && timeout.parent===actions)
            val anubis=actions.findViewWithTag<View>("routing-anubis")
            if(anubis!=null){
                check((actions as android.view.ViewGroup).indexOfChild(timeout)<actions.indexOfChild(anubis))
                check(timeout.width>0 && kotlin.math.abs(timeout.width-anubis.width)<=1)
            }
            val parent=defaults.parent as android.view.ViewGroup
            val heading=tagged("rules-heading")
            val note=tagged("routing-rule-order") as TextView
            check(parent.indexOfChild(defaults)<parent.indexOfChild(heading))
            check(heading.findViewWithTag<View>("routing-rule-order")===note)
            check(note.text=="Приоритет верхних"&&note.maxLines==1)
        }
        var selectorWidth=0
        var menuWidth=0
        main {
            val row=tagged("routing-default-exit-choice")
            selectorWidth=row.width
            val info=checkNotNull(views(row).firstOrNull {it.contentDescription=="Справка: Сервер выхода"})
            val selector=checkNotNull(views(row).firstOrNull {it.contentDescription?.startsWith("Сервер выхода: ")==true})
            check(selector.width>info.width)
            check(info.performClick())
        }
        main {
            check(shown().filterIsInstance<TextView>().any {it.text.contains("Прямые маршруты сохраняются")})
            check(button("OK").performClick())
        }
        main {
            val selector=views(tagged("routing-default-exit-choice")).first {it.contentDescription?.startsWith("Сервер выхода: ")==true}
            check(selector.performClick())
        }
        main {
            val choice=checkNotNull(shown().filterIsInstance<android.widget.Button>().firstOrNull {
                it.text=="Сервер входа"&&it.rootView.javaClass.simpleName.contains("PopupDecorView")
            })
            menuWidth=choice.rootView.width
            check(menuWidth>=selectorWidth*9/10) {"Dropdown narrower than its row"}
            check(choice.performClick())
        }
        val before=AdvancedDnsConfig.value(host.routing.snapshot()).toString()
        main {check(tagged("routing-add-timeout").performClick())}
        main {
            check(shown().filterIsInstance<TextView>().any {it.text.contains("выход группы по умолчанию")})
            val scroll=tagged("routing-editor-scroll") as android.widget.ScrollView
            check(scroll.isVerticalScrollBarEnabled&&!scroll.isScrollbarFadingEnabled)
            val input=checkNotNull(scroll.findViewWithTag<View>("route-custom-list-input"))
            check(input.visibility==View.GONE)
            check(tagged("route-expand-text").performClick()&&input.visibility==View.VISIBLE)
            check(tagged("route-expand-text").performClick()&&input.visibility==View.GONE)
            val fakeIp=tagged("route-timeout-fake-ip") as android.widget.Switch
            val initial=fakeIp.isChecked
            fakeIp.performClick()
            check(fakeIp.isChecked!=initial)
            check(button("Отмена").performClick())
        }
        check(AdvancedDnsConfig.value(host.routing.snapshot()).toString()==before) {"Cancel wrote DNS settings"}
        report.putString("routeDialogs","PASS exit selector=$selectorWidth px dropdown=$menuWidth px; grouping, help, folded list, scrollbar, FakeIP cancel and merged default")
    }

    private fun protocolTiming(host:MainActivity,report:Bundle){
        check(!McrfVpnService.hasActiveSession()){"Fixture VPN is already active"}
        check(android.net.VpnService.prepare(host)==null){"Fixture VPN consent unavailable"}
        val manager=host.getSystemService(ConnectivityManager::class.java)
        check(manager.allNetworks.none {manager.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)==true})
        val savedEntries=connectionTimingEntries(host)
        val explicitIndices=args.getString("profile_indices")?.split(',')?.map(String::toInt)?.also {
            require(it.size in 1..32 && it.distinct().size==it.size && it.all(savedEntries.indices::contains))
        }
        val explicitIds=args.getString("profile_ids")?.split(',')?.also {ids->
            require(explicitIndices==null&&ids.size in 1..32&&ids.distinct().size==ids.size&&
                ids.all {it.matches(Regex("[0-9a-f]{16,64}"))}) {"Invalid or mixed fixture profile selectors"}
        }
        val explicitEntries=if(explicitIds!=null)explicitIds.map {id->
            requireNotNull(savedEntries.singleOrNull {it.id.startsWith(id)}) {"No unique saved fixture profile for id=$id"}
        } else explicitIndices?.map(savedEntries::get)
        require(explicitEntries==null||explicitEntries.distinctBy {it.id}.size==explicitEntries.size)
        val entries=if(explicitEntries!=null)savedEntries else host.catalogue.materialServerGroups().single {
            it.subscription!=null&&it.title.lowercase().filter(Char::isLetterOrDigit).contains("xpnet")
        }.entries
        val selectionFile=java.io.File(host.cacheDir,"protocol-timing-202-fixture.json")
        val baseline=args.getString("baseline")=="true"
        val keepSelection=args.getString("keep_selection")=="true"
        val verifyTraffic=args.getString("verify_traffic")=="true"
        val maxReadyMs=args.getString("max_ready_ms")?.toLong()?.also {require(it in 1..22_000)}
        val supportedTypes=listOf("vless","trojan","hysteria2")
        val types=args.getString("protocol")?.let {listOf(it).also {check(it.single() in supportedTypes)}}?:supportedTypes
        val fallbackAddress=args.getString("qa_origin_ipv4")?.also {
            check(android.net.InetAddresses.parseNumericAddress(it) is java.net.Inet4Address)
            check(it.matches(Regex("[0-9.]{7,15}")))
        }
        require(explicitEntries==null||(!baseline&&args.getString("protocol")==null))
        val ids=if(explicitEntries!=null)JSONObject() else if(baseline){
            val measured=ProbeCoordinator.measureCatalogue(host,entries,ProbeCoordinator.cancellationToken()).delays
            JSONObject().apply {
                types.forEach {type->
                    entries.filter {it.protocol==type&&(measured[it.id]?:-1)>=0}
                        .minByOrNull {measured.getValue(it.id)}?.let {put(type,it.id)}
                }
            }.also {selectionFile.writeText(it.toString())}
        }else JSONObject(selectionFile.readText())
        val oldMode=HomeUiTheme.mode(host.prefs)
        val oldTun=host.prefs.getBoolean("tun",true)
        val oldServer=host.prefs.getString("selected","").orEmpty()
        val scopeQaTraffic=args.getString("scope_qa_traffic")=="true"
        val timeoutAddress=args.getString("qa_timeout_ipv4")?.also {
            check(android.net.InetAddresses.parseNumericAddress(it) is java.net.Inet4Address)
            check(it.matches(Regex("[0-9.]{7,15}")))
            check(scopeQaTraffic&&args.getString("verify_external")=="true"&&fallbackAddress!=null&&it!=fallbackAddress)
        }
        val strictDns=args.getString("qa_strict_dns")=="true"
        check(!strictDns||scopeQaTraffic&&timeoutAddress==null)
        val previousStrictDns=if(strictDns)ClientBehaviorStore.load(host).dnsViaProxy else null
        val routingFile=ProfileStore(host,"routing.enc")
        val savedRouting=if(scopeQaTraffic)routingFile.read() else null
        val qaVlessEngine=args.getString("qa_vless_engine")
        require(qaVlessEngine==null||BuildConfig.ISOLATED_UI_FIXTURE&&scopeQaTraffic&&qaVlessEngine in setOf("singbox","xray"))
        val standaloneXray = args.getString("qa_native_xray_only") == "true"
        val previousPrimary = host.prefs.getString(ClientPrimarySelection.KEY, null)
        val previousFallback = host.prefs.all[PrimaryFallbackPolicy.KEY] as? Boolean
        if (standaloneXray) {
            check(BuildConfig.ISOLATED_UI_FIXTURE && scopeQaTraffic && args.getString("verify_external") == "true" && explicitEntries != null &&
                explicitEntries.isNotEmpty() && maxReadyMs != null && qaVlessEngine == null && timeoutAddress == null)
            val singBoxPackage = EngineUpdatePrimary.contract("sing-box").packageName
            val singBoxInstalled = try {
                host.packageManager.getApplicationInfo(singBoxPackage, 0)
                true
            } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
                false
            }
            check(!singBoxInstalled) { "The standalone Xray fixture requires a device without the sing-box module" }
        }
        val optionalStore=OptionalCoreStore(host)
        val savedOptional=qaVlessEngine?.let {optionalStore.load()}
        fun stop(){
            if(!McrfVpnService.hasActiveSession())return
            main {host.startService(Intent(host,McrfVpnService::class.java).setAction(McrfVpnService.STOP))}
            val end=SystemClock.elapsedRealtime()+12_000
            while(McrfVpnService.hasActiveSession()&&SystemClock.elapsedRealtime()<end)Thread.sleep(30)
            check(!McrfVpnService.hasActiveSession()){"Fixture VPN did not stop"}
        }
        val readings=mutableListOf<String>()
        val slowOrFailed=mutableListOf<String>()
        try {
            if (standaloneXray) {
                ClientPrimarySelection.select(host, ClientXrayPrimaryIdentity.KIND, checkTrafficChoice = false)
                check(host.prefs.edit().putBoolean(PrimaryFallbackPolicy.KEY, false).commit())
                report.putString("engineIsolation", "sing-box absent, primary Xray, reserve disabled")
            }
            if(savedOptional!=null){
                ProfileStore.withoutHistory {optionalStore.save(savedOptional.copy(xrayVlessDefault=qaVlessEngine=="xray"))}
                report.putString("vlessWorker",qaVlessEngine)
            }
            if(strictDns){
                ProfileStore.withoutHistory {ClientBehaviorStore.setDnsViaProxy(host,true)}
                report.putString("strictDns","Enabled for isolated QA traffic")
            }
            if(scopeQaTraffic){
                check(BuildConfig.ISOLATED_UI_FIXTURE&&args.getString("verify_external")=="true")
                val scope=RouteRules.defaults().put("appMode","include")
                    .put("vpnApps",org.json.JSONArray(listOf(host.packageName,"org.mcrf.r8traffic")))
                if(timeoutAddress!=null){
                    val timeout=JSONObject().put("id","isolated-timeout")
                        .put("name","Fixture point 5").put("mode","in-apps")
                        .put("target","block").put(AppDestinationTimeout.KEY,true)
                        .put("text","app:org.mcrf.r8traffic\n$timeoutAddress")
                    scope.put("defaultTarget","direct").put("rules",org.json.JSONArray().put(timeout))
                }
                ProfileStore.withoutHistory {routingFile.write(scope.toString())}
                host.routing.load()
                report.putString("routeScope","Fixture and independent HTTPS client only")
            }
            main {
                HomeUiTheme.editMode(host.prefs,HomeUiTheme.Mode.EXPRESSIVE_DARK).putBoolean("tun",true).commit()
                host.applyUserThemeColors();host.navigate("Главная")
            }
            val cases = explicitEntries?.map {entry->
                "profile[${savedEntries.indexOf(entry)}] ${entry.label()} id=${entry.id.take(16)}" to entry
            }
                ?: types.map { type -> type to entries.firstOrNull { it.protocol==type && it.id==ids.optString(type) } }
            report.putString("preferredMainEngine",ClientPrimarySelection.selected(host) ?: "not_selected")
            for((type,entry) in cases){
                if(entry==null){
                    readings.add("$type unavailable")
                    if(maxReadyMs!=null)slowOrFailed.add("$type unavailable")
                    continue
                }
                main {host.select(entry.id);host.render()}
                main {checkNotNull(host.window.decorView.findViewWithTag<View>("dashboard-vpn-power"))}
                repeat(2){
                    var start=0L
                    runOnMainSync {
                        start=SystemClock.elapsedRealtime()
                        host.window.decorView.findViewWithTag<View>("dashboard-vpn-power")?.performClick()
                    }
                    val end=start+22_000
                    fun ready()=McrfVpnService.ownsSystemTunnel()&&McrfVpnService.selectedId==entry.id&&
                        ConnectionPresentation.connected(McrfVpnService.status)&&
                        (!standaloneXray || McrfVpnService.status.startsWith("VPN подключён · Xray"))
                    while(!ready()&&SystemClock.elapsedRealtime()<end)Thread.sleep(25)
                    val elapsed=SystemClock.elapsedRealtime()-start
                    val reachedReady=ready()
                    val readyStatus=if(reachedReady)"vpn_ready_ms=$elapsed" else {
                        val terminal=LastConnectionFailure.detail()
                        "no_ready after ${elapsed}ms"+(terminal?.let {" failure=${it.replace(Regex("[\\r\\n]+")," ").take(300)}"}?:"")
                    }
                    if(args.getString("verify_live_rows")=="true") {
                        check(ready()) {"VPN did not become ready for live connection check"}
                        verifyLiveRows(host,report)
                    }
                    val traffic=if(args.getString("verify_external")=="true"&&ready()) {
                        fun probeExternal(address:String?=null):String {
                            val targetArgs=if(address==null) "-e mode domain" else "-e address $address"
                            val command="timeout 18s am instrument --user 0 -w -r $targetArgs org.mcrf.r8traffic/org.mcrf.r8audit.TrafficRunner"
                            return android.os.ParcelFileDescriptor.AutoCloseInputStream(uiAutomation.executeShellCommand(command)).use {
                                it.bufferedReader().readText().replace("\r","")
                            }
                        }
                        var response=probeExternal(fallbackAddress.takeIf {timeoutAddress!=null})
                        // Android publishes an app's default network asynchronously after the VPN worker is ready.
                        fun missing(response:String)=response.contains("Default VPN is absent")||response.contains("Unexpected default network transport")
                        if(missing(response)&&ready()) {
                            SystemClock.sleep(1100)
                            if(ready())response=probeExternal(fallbackAddress.takeIf {timeoutAddress!=null})
                        }
                        val pass=Regex("""(?m)^INSTRUMENTATION_RESULT: result=PASS VPN handle=(\d+) status=200 elapsedMs=(\d+)$""")
                        val passed=pass.find(response)
                        if(timeoutAddress!=null){
                            val blocked=probeExternal(timeoutAddress)
                            val vpn=checkNotNull(manager.activeNetwork)
                            check(manager.getNetworkCapabilities(vpn)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)==true)
                            val otherAppTcp=runCatching {
                                vpn.socketFactory.createSocket().use {socket->
                                    socket.connect(java.net.InetSocketAddress(timeoutAddress,443),5_000)
                                    socket.isConnected && vpn==manager.activeNetwork
                                }
                            }.getOrDefault(false)
                            val externalFailure=Regex("""(?m)^INSTRUMENTATION_RESULT: failure=([A-Za-z]+Exception)""")
                            val blockedReason=externalFailure.find(blocked)?.groupValues?.get(1)?:"NO_TYPED_FAILURE"
                            val otherService=if(passed!=null)"HTTP_200"
                                else externalFailure.find(response)?.groupValues?.get(1)?:"NO_TYPED_RESULT"
                            " same_app_other_service=$otherService"+
                                " targeted_service=$blockedReason other_app_same_service_tcp=$otherAppTcp"
                        }
                        else if(passed!=null)" vpn_https=HTTP_200 handle=${passed.groupValues[1]} elapsed_ms=${passed.groupValues[2]}"
                        else {
                            fun failureReason(output: String): String = when {
                                missing(output) -> "VPN_NOT_DEFAULT_FOR_QA_UID"
                                output.contains("Unexpected response or VPN changed") -> "UNEXPECTED_HTTPS_RESPONSE_OR_NETWORK_CHANGED"
                                output.contains("Trust anchor for certification path not found", ignoreCase = true) -> "TLS_UNTRUSTED_CERTIFICATE"
                                output.contains("Hostname", ignoreCase = true) && output.contains("not verified", ignoreCase = true) -> "TLS_HOSTNAME_MISMATCH"
                                output.contains("Connection reset", ignoreCase = true) -> "TLS_CONNECTION_RESET"
                                output.contains("closed by peer", ignoreCase = true) || output.contains("UNEXPECTED_EOF", ignoreCase = true) -> "TLS_PEER_CLOSED"
                                else -> Regex("""(?m)^INSTRUMENTATION_RESULT: failure=([A-Za-z]+Exception)""")
                                    .find(output)?.groupValues?.get(1) ?: "EXTERNAL_PROBE_UNAVAILABLE"
                            }
                            val ipResult=if(fallbackAddress!=null&&ready()) {
                                val byIp=probeExternal(fallbackAddress)
                                " vpn_https_ipv4="+(if(pass.containsMatchIn(byIp))"HTTP_200" else failureReason(byIp))
                            }else ""
                            " vpn_https=${failureReason(response)}$ipResult"
                        }
                    }else if(verifyTraffic&&ready()) {
                        val bound=RealServiceProbe.captureSystemVpn(host)
                        if(bound==null)" vpn_https=NO_VISIBLE_OWNED_VPN"
                        else {
                            val target=checkNotNull(ServiceTestCatalog.find("google-site"))
                            val result=DiagnosticsPipeline(bound).execute(
                                DiagnosticRequest(target,DiagnosticPath.DIRECT),DiagnosticCancellation(4500))
                            " vpn_https=${result.state}/${result.issue}"
                        }
                    }else ""
                    val reading="$type #${it+1} $readyStatus$traffic"
                    readings.add(reading)
                    sendStatus(0,Bundle().apply {putString("attempt",reading)})
                    if(maxReadyMs!=null&&(!reachedReady||elapsed>maxReadyMs||
                            (args.getString("verify_external")=="true"&&timeoutAddress==null&&
                                !traffic.contains(" vpn_https=HTTP_200 ")))) {
                        slowOrFailed.add(reading)
                    }
                    stop()
                    Thread.sleep(200)
                }
            }
        }finally{
            try {stop()} finally {
                if (standaloneXray) {
                    check(host.prefs.edit().putString(ClientPrimarySelection.KEY, previousPrimary).apply {
                        if (previousFallback == null) remove(PrimaryFallbackPolicy.KEY)
                        else putBoolean(PrimaryFallbackPolicy.KEY, previousFallback)
                    }.commit())
                }
                if(savedOptional!=null)ProfileStore.withoutHistory {optionalStore.save(savedOptional)}
                if(previousStrictDns!=null)
                    ProfileStore.withoutHistory {ClientBehaviorStore.setDnsViaProxy(host,previousStrictDns)}
                if(savedRouting!=null){
                    ProfileStore.withoutHistory {
                        if(savedRouting.isEmpty())routingFile.deleteLocal() else routingFile.write(savedRouting)
                    }
                    host.routing.load()
                }
                main {
                    if(oldServer.isNotBlank())host.select(oldServer)
                    HomeUiTheme.editMode(host.prefs,oldMode).putBoolean("tun",oldTun).commit()
                    host.applyUserThemeColors()
                }
                if(explicitIndices==null&&!baseline&&!keepSelection)selectionFile.delete()
            }
        }
        report.putString("connectionTimings",readings.joinToString("\n"))
        if(maxReadyMs!=null){
            report.putLong("maxReadyMs",maxReadyMs)
            report.putString("slowOrFailed",slowOrFailed.joinToString("\n"))
            check(slowOrFailed.isEmpty()) {"${slowOrFailed.size} attempts failed the readiness or requested HTTPS check"}
        }
    }

    private fun uiMotion(host:MainActivity, report:Bundle) {
        check(!McrfVpnService.hasActiveSession())
        val original=HomeUiTheme.mode(host.prefs)
        val originalFeatures=host.prefs.getString(UsageFeatures.KEY,null)
        val url="https://motion-10273.fixture.invalid/sub"
        val nodes=(0 until 40).map { index ->
            ServerImport.read("vless://11111111-1111-4111-8111-111111111111@motion.fixture.invalid:"+
                (30000+index)+"?security=tls#Motion-"+index).single()
        }
        val readyUntil=SystemClock.elapsedRealtime()+12_000
        while(host.working() && SystemClock.elapsedRealtime()<readyUntil) Thread.sleep(40)
        check(!host.working()) { "Motion fixture is still loading" }
        host.catalogue.importFetched("",mapOf(url to SubscriptionClient.Downloaded(nodes,JSONObject().put("title","Motion QA"))))
        val fixtureId=host.catalogue.subscriptions().single {it.optString("url")==url}.getString("id")
        fun find(tag:String):View? = host.window.decorView.findViewWithTag(tag)
        try {
            check(host.prefs.edit().putString(UsageFeatures.KEY,UsageFeatures.encode(UsageFeatures.all)).commit())
            for(mode in listOf(HomeUiTheme.Mode.AMOLED, HomeUiTheme.Mode.AMOLED_BACKGROUND)) {
                main {
                    check(HomeUiTheme.editMode(host.prefs,mode).commit())
                    host.applyUserThemeColors()
                }
                val homeFrames = (1..5).map {
                    main { host.navigate(ClientSettingsNavigation.ROOT) }
                    val drawn = java.util.concurrent.CountDownLatch(1)
                    var renderMs = 0L
                    var frameMs = 0L
                    main {
                        val start = SystemClock.elapsedRealtime()
                        host.navigate("Главная")
                        renderMs = SystemClock.elapsedRealtime() - start
                        val track = checkNotNull(find("server-orbit-track"))
                        track.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
                            override fun onPreDraw(): Boolean {
                                track.viewTreeObserver.removeOnPreDrawListener(this)
                                frameMs = SystemClock.elapsedRealtime() - start
                                drawn.countDown()
                                return true
                            }
                        })
                        track.invalidate()
                    }
                    check(drawn.await(3, java.util.concurrent.TimeUnit.SECONDS)) {"Orbit home did not draw in ${mode.key}"}
                    "$renderMs/$frameMs"
                }
                report.putString("orbitHomeRenderAndPreDrawMs"+mode.key, homeFrames.joinToString(", "))
                val start=SystemClock.elapsedRealtime()
                main {
                    val track=checkNotNull(find("server-orbit-track"))
                    val footer=checkNotNull(find("orbit-subscriptions")) as TextView
                    check(track.isShown&&footer.isShown&&footer.height>=host.dp(48))
                    check(footer.layout.lineCount == 1 && footer.layout.getEllipsisCount(0) == 0)
                    check(footer.getGlobalVisibleRect(android.graphics.Rect()))
                    if(args.getString("captureOrbit")=="true"){
                        AppearanceBatchChecks.capture(host,checkNotNull(find("server-orbit-footer")),"orbit-footer-${mode.key}")
                    }
                    check(footer.performClick())
                }
                val popupBy=SystemClock.elapsedRealtime()+2_000
                var popupFocused=false
                do {
                    main {
                        popupFocused=android.view.inspector.WindowInspector.getGlobalWindowViews().any {
                            val popup=it.findViewWithTag<View>("orbit-subscriptions-list")
                            popup?.isShown==true&&popup.hasWindowFocus()
                        }
                    }
                    if(!popupFocused)Thread.sleep(40)
                } while(!popupFocused&&SystemClock.elapsedRealtime()<popupBy)
                check(popupFocused) {"Orbit subscription popup did not receive focus in ${mode.key}"}
                report.putLong("orbitSubscriptionsOpenMs"+mode.key,SystemClock.elapsedRealtime()-start)
                fun capturePopup(name:String){
                    if(args.getString("captureOrbit")!="true")return
                    val folder=java.io.File(host.filesDir,"ui-qa")
                    val image=checkNotNull(uiAutomation.takeScreenshot())
                    try {
                        java.io.File(folder,"$name-${mode.key}.png").outputStream().use {
                            check(image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it))
                        }
                    } finally {image.recycle()}
                }
                capturePopup("orbit-popup")
                fun popupView(tag:String)=android.view.inspector.WindowInspector.getGlobalWindowViews()
                    .firstNotNullOfOrNull {it.findViewWithTag<View>(tag)}
                main {
                    check(popupView("orbit-subscription-details-$fixtureId")==null)
                    check(checkNotNull(popupView("orbit-subscription-actions-$fixtureId")).performClick())
                }
                val detailsBy=SystemClock.elapsedRealtime()+2_000
                var detailsVisible=false
                do {
                    main {
                        val button=popupView("orbit-subscription-remove-$fixtureId")
                        val visible=android.graphics.Rect()
                        detailsVisible=button!=null&&button.height>0&&button.hasWindowFocus()&&
                            button.getGlobalVisibleRect(visible)&&visible.height()==button.height
                    }
                    if(!detailsVisible)Thread.sleep(40)
                } while(!detailsVisible&&SystemClock.elapsedRealtime()<detailsBy)
                check(detailsVisible) {"Orbit subscription actions were still clipped in ${mode.key}"}
                capturePopup("orbit-popup-details")
                main {check(checkNotNull(popupView("orbit-subscription-details-back")).performClick())}
                val returnBy=SystemClock.elapsedRealtime()+2_000
                var returned=false
                do {
                    main {returned=popupView("orbit-subscriptions-list")?.hasWindowFocus()==true}
                    if(!returned)Thread.sleep(40)
                }while(!returned&&SystemClock.elapsedRealtime()<returnBy)
                check(returned)
                sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                val dismissBy=SystemClock.elapsedRealtime()+2_000
                var popupPresent=true
                do {
                    main {
                        popupPresent=android.view.inspector.WindowInspector.getGlobalWindowViews().any {
                            it.findViewWithTag<View>("orbit-subscriptions-list")?.isShown==true
                        }
                    }
                    if(popupPresent)Thread.sleep(40)
                } while(popupPresent&&SystemClock.elapsedRealtime()<dismissBy)
                check(!popupPresent&&!host.isFinishing&&!host.isDestroyed) {
                    "Back did not return to the Orbit home screen in ${mode.key}"
                }
            }
            for(mode in listOf(HomeUiTheme.Mode.EXPRESSIVE_LIGHT, HomeUiTheme.Mode.EXPRESSIVE_DARK)) {
                main {
                    check(HomeUiTheme.editMode(host.prefs,mode).commit())
                    host.applyUserThemeColors()
                    host.navigate("Главная")
                }
                lateinit var power:ExpressivePowerButton
                var expectedWidth=0
                main {
                    power=checkNotNull(host.window.decorView.findViewWithTag<ExpressivePowerButton>("dashboard-vpn-power"))
                    expectedWidth=power.width
                    check(power.height==host.dp(64))
                }
                for((phase, label) in listOf(
                    ExpressivePowerButton.Phase.STARTING to "Подключение…",
                    ExpressivePowerButton.Phase.CONNECTED to "Отключить VPN",
                    ExpressivePowerButton.Phase.STOPPING to "Отключение…",
                    ExpressivePowerButton.Phase.IDLE to "Подключить VPN"
                )){
                    main {
                        power.submit(phase,enabled=true,hasServer=true,modeVpn=true)
                        check(power.contentDescription==label)
                    }
                    Thread.sleep(95)
                    main {
                        check(power.isShown&&power.width==expectedWidth&&power.height==host.dp(64))
                        if(phase.transitioning&&args.getString("capture")=="true")
                            AppearanceBatchChecks.capture(host,power,"material-power-${mode.key}-${phase.name.lowercase()}")
                    }
                }
                report.putString("materialMotion"+mode.key,"Phase changes and stable button geometry PASS")
            }
        } finally {
            host.catalogue.removeSubscription(fixtureId)
            main {
                host.prefs.edit().putString(UsageFeatures.KEY,originalFeatures).commit()
                HomeUiTheme.editMode(host.prefs,original).commit()
                if(!host.isFinishing&&!host.isDestroyed)host.applyUserThemeColors()
            }
        }
    }

    private fun probeSaved(host:MainActivity, report:Bundle) {
        val saved = host.catalogue.subscriptions()
        val live = saved.filter { subscription ->
            runCatching {
                val hostname=java.net.URI(subscription.getString("url")).host
                !hostname.isNullOrBlank() && hostname!="localhost" && hostname!="127.0.0.1" &&
                    hostname!="::1" && !hostname.endsWith(".invalid") && !hostname.endsWith(".test")
            }.getOrDefault(false)
        }
        val preferred=live.sortedByDescending { java.net.URI(it.getString("url")).host=="13.140.9.158" }
        val nodes=preferred.flatMap { subscription ->
            val links=subscription.getJSONArray("servers")
            (0 until links.length()).flatMap { ServerImport.read(links.getString(it)) }
        }.distinctBy { it.id }
        val mainServers=nodes.filter { it.protocol.equals("vless",true) }.take(4)
        val carriers=host.catalogue.entries().filter { ProbePlan.independentCarrier(it.carrier) }.take(4)
        check(mainServers.isNotEmpty() || carriers.isNotEmpty()) { "No eligible saved servers" }
        val candidates=mainServers+carriers
        report.putString("candidateTypes", "VLESS="+mainServers.size+"; SWG="+carriers.size)
        report.putString("primary",ClientPrimarySelection.selected(targetContext) ?: "unset")
        val summaries=mutableListOf<String>()
        repeat(2) {
            val start=SystemClock.elapsedRealtime()
            val measured=ProbeCoordinator.measureCatalogue(targetContext,candidates,ProbeCoordinator.cancellationToken())
            val vless=mainServers.count { (measured.delays[it.id] ?: -1)>=0 }
            val swg=carriers.count { (measured.delays[it.id] ?: -1)>=0 }
            summaries.add("VLESS $vless/"+mainServers.size+"; SWG $swg/"+carriers.size+
                "; elapsed "+(SystemClock.elapsedRealtime()-start)+" ms; unavailable "+measured.unavailable.joinToString())
        }
        report.putString("savedProbes",summaries.joinToString("\n"))
    }

    private fun probeXpnetCommandAb(servers:List<ServerImport.Server>,report:Bundle){
        val indices=checkNotNull(args.getString("indices")).split(',').map {checkNotNull(it.toIntOrNull())}
        require(indices.size in 2..4&&indices.distinct().size==indices.size&&indices.all {it in servers.indices})
        val manager=targetContext.getSystemService(android.net.ConnectivityManager::class.java)
        val physical=checkNotNull(DirectAccessCheck.physical(targetContext,allowSuspended=false))
        fun checkPath(){
            check(!McrfVpnService.hasActiveSession()&&!McrfVpnService.ownsSystemTunnel())
            check(manager.allNetworks.none {manager.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)==true})
            check(DirectAccessCheck.physical(targetContext,allowSuspended=false)==physical)
        }
        checkPath()
        val url="https://www.gstatic.com/generate_204"
        val rows=mutableListOf<String>()
        checkNotNull(EngineUpdateGate.acquireUsage(targetContext)).use {
            val installed=EngineUpdatePrimary.installation(targetContext,"sing-box")
            val moduleSha=ClientPrimaryWorkerWire.hashFile(java.io.File(installed.sourceDir))
            val transport=CoreTuningStore(targetContext).load()
            val optional=OptionalCoreStore(targetContext).load()
            for((ordinal,index) in indices.withIndex()){
                val entry=servers[index]
                if(entry.protocol !in setOf("vless","trojan","hysteria2")||entry.configuration!=null||entry.carrier!=null){
                    rows.add("index=$index; skipped=unsupported profile")
                    continue
                }
                val tag=ServerImport.tag(entry)
                val port=java.net.ServerSocket(0,1,java.net.InetAddress.getByName("127.0.0.1")).use {socket->socket.localPort}
                val generated=ServerImport.build(listOf(entry),entry.id,false,60,50,"Cloudflare")
                val config=ProfileConfig.build(generated.toString(),false,port).apply {put("inbounds",org.json.JSONArray())}
                val isolated=OptionalCoreProbe.isolatedConfig(config)
                if(OptionalCoreProbe.needed(isolated,optional).isNotEmpty()){
                    rows.add("index=$index; protocol=${entry.protocol}; skipped=requires optional engine")
                    continue
                }
                val tuned=CoreTuningConfig.applyTransportOnly(isolated,transport)
                val settings=ClientPrimarySelection.envelope(ClientPrimaryProbeConfig.isolated(tuned,port),false,false)
                val generation=System.nanoTime().coerceAtLeast(1)
                checkPath()
                PhysicalProxyPlatform(targetContext,physical,generation,::checkPath).use {platform->
                    val worker=try {
                        ClientPrimaryWorker.connect(targetContext,"singbox",generation,platform,
                            ClientPrimaryProbeWorkerService::class.java,expectedApkSha256=moduleSha)
                    }catch(pending:ClientPrimaryWorker.CleanupPending){
                        pending.worker.close()
                        throw pending
                    }
                    worker.use workerBlock@ {
                        val mode=org.mcrf.engine.spi.v1.Engine.Mode.PROXY
                        if(!worker.validate("",settings,mode).supported){
                            rows.add("index=$index; protocol=${entry.protocol}; skipped=native validation rejected")
                            return@workerBlock
                        }
                        worker.start("",settings,mode)
                        val healthFirst=ordinal%2==0
                        for(health in listOf(healthFirst,!healthFirst,!healthFirst,healthFirst)){
                            checkPath()
                            if(worker.state!="RUNNING")break
                            val start=SystemClock.elapsedRealtime()
                            val command=if(health)"health" else "diagnostic"
                            val (code,delay)=try {
                                if(health){
                                    val measured=worker.health(tag,url,ProbeConcurrency.NATIVE_HEALTH_MILLIS)
                                    if(measured>=0)"OK" to measured else "FAILED" to null
                                }else worker.trafficDiagnostic(tag,url,ProbeConcurrency.NATIVE_HEALTH_MILLIS).let {it.code to it.delayMs}
                            }catch(error:Exception){
                                (ClientPrimaryPreparationFailure.code(error)?:"COMMAND_ERROR") to null
                            }
                            checkPath()
                            val measured=delay?.let {"; delay_ms=$it"}.orEmpty()
                            rows.add("index=$index; protocol=${entry.protocol}; command=$command; code=$code; elapsed_ms=${SystemClock.elapsedRealtime()-start}$measured")
                        }
                    }
                }
            }
        }
        checkPath()
        report.putString("xpnetCommandAb",rows.joinToString("\n"))
    }

    private fun verifyXrayServiceCycle() {
        check(!McrfVpnService.hasActiveSession() && android.net.VpnService.prepare(targetContext) == null)
        val connectivity = targetContext.getSystemService(ConnectivityManager::class.java)
        fun hasVpn() = connectivity.allNetworks.any {
            connectivity.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        }
        fun await(message: () -> String, predicate: () -> Boolean) {
            val limit = SystemClock.elapsedRealtime() + 25_000
            while (!predicate() && SystemClock.elapsedRealtime() < limit) Thread.sleep(50)
            check(predicate(), message)
        }
        check(!hasVpn())
        val directory = java.io.File(targetContext.cacheDir, "mcrf-test-${java.util.UUID.randomUUID()}")
        val fixture = java.io.File(directory, "service-fixture.json")
        fun stop() {
            if (!McrfVpnService.hasActiveSession() && !hasVpn()) return
            targetContext.startService(Intent(targetContext, McrfVpnService::class.java).setAction(McrfVpnService.STOP))
            await({ "Xray service still owns VPN" }) {
                !hasVpn() && !McrfVpnService.hasActiveSession() && !McrfVpnService.cleanupPending()
            }
        }
        try {
            check(directory.mkdir())
            val pin = JSONObject().put("apkSha256", requireNotNull(args.getString("apksha256")))
                .put("sourceSha256", requireNotNull(args.getString("sourcesha256")))
                .put("abi", requireNotNull(args.getString("abi")))
            fixture.writeText(JSONObject().put("url", "http://127.0.0.1:1/xray-service-fixture")
                .put("source", JSONObject().put(ClientXrayServiceFixture.KEY, pin)).toString())
            repeat(2) {
                targetContext.startForegroundService(Intent(targetContext, McrfVpnService::class.java)
                    .setAction(McrfVpnService.START).putExtra("tun", true).putExtra("test_fixture", fixture.absolutePath))
                await({ "Xray service failed: ${LastConnectionFailure.detail().orEmpty()}" }) {
                    McrfVpnService.status == "VPN подключён · Xray (стенд)" && McrfVpnService.ownsSystemTunnel() && hasVpn()
                }
                val live = args.getString("live") == "true"
                val session = if (live) requireNotNull(McrfVpnService.liveConnectionSession()) else null
                if (session != null) {
                    await({ "No active Xray UDP row after the fixture DNS request" }) {
                        val snapshot = McrfVpnService.activeConnections(session)
                        snapshot is LiveConnectionSnapshot.Available && snapshot.rows.any {
                            it.network == "udp" && it.destination == "${ClientXrayServiceFixture.RESOLVER}:53" &&
                                it.sent == null && it.received == null
                        }
                    }
                }
                stop()
                if (session != null) check(McrfVpnService.activeConnections(session) == LiveConnectionSnapshot.Inactive)
            }
        } finally {
            try { stop() } finally { fixture.delete(); directory.delete() }
        }
    }

    private fun probeXpnet(report:Bundle){
        check(!McrfVpnService.hasActiveSession()) {"Stop the fixture VPN before measuring"}
        val catalogue=Connections(targetContext).apply {load()}
        val matches=SubscriptionGrouping.groups(catalogue.entries(),catalogue.subscriptions()).filter {group->
            val title=group.title.lowercase().filter(Char::isLetterOrDigit)
            group.subscription!=null&&"xpnet" in title
        }
        if(args.getString("mode")=="probe-xpnet-command-ab"){
            check(matches.size==1&&args.getString("snapshot")==null)
            probeXpnetCommandAb(matches.single().entries,report)
            return
        }
        report.putInt("matchingSubscriptions",matches.size)
        if(matches.size!=1)return
        val saved=matches.single()
        val snapshot=args.getString("snapshot")
        val fresh=if(args.getString("fetchFresh")=="true"){
            check(args.getString("mode")=="probe-xpnet"&&snapshot==null)
            val subscription=checkNotNull(saved.subscription)
            val subscriptionId=subscription.getString("id")
            val url=subscription.getString("url")
            val options=SubscriptionOptionsStore.load(targetContext)
            val refreshedAt=subscription.optLong("updatedAt")
            if(refreshedAt>0)report.putLong("storedAgeMinutes",(System.currentTimeMillis()-refreshedAt).coerceAtLeast(0)/60_000)
            report.putInt("configuredIntervalMinutes",SubscriptionSchedule.minutes(subscription,options.intervalMinutes))
            val persist=args.getString("persistFresh")=="true"
            val syntheticUrl="https://expired-refresh-fixture.invalid/sub"
            val sources=if(persist)listOf(JSONObject().put("id","fixture-expired").put("url",syntheticUrl),subscription)
                else listOf(subscription)
            val batch=SubscriptionFetchBatch.fetch(sources,options.userAgent) {address,agent->
                if(address==syntheticUrl)throw IllegalArgumentException("Сервер подписки вернул HTTP 410.")
                SubscriptionUpdates.fetch(targetContext,address,agent)
            }
            if(url !in batch.downloads) {
                report.putString("freshFailure",batch.failureDetails())
                error("XPNet refresh failed")
            }
            val download=batch.downloads.getValue(url)
            download.servers.distinctBy {it.id}.also {entries->
                val storedIds=saved.entries.mapTo(HashSet()) {it.id}
                report.putString("freshSnapshot","stored=${storedIds.size}; fetched=${entries.size}; matchingIds=${entries.count {it.id in storedIds}}")
                if(persist) {
                    check(batch.failedCount==1&&batch.failureDetails().contains("SUBSCRIPTION_HTTP_410"))
                    val changes=catalogue.refreshFetched(batch.downloads,batch.expectedIds)
                    check(changes.subscriptions==1)
                    val persisted=Connections(targetContext).apply {load()}.materialServerGroups()
                        .single {it.id==subscriptionId}.entries
                    val persistedIds=persisted.mapTo(HashSet()) {it.id}
                    check(persistedIds.containsAll(entries.map {it.id})&&(!options.clearOnSuccess||persistedIds.size==entries.size))
                    report.putString("partialRefresh","Synthetic HTTP 410; real XPNet group committed and reread · ${changes.summary()}")
                    report.putInt("persistedProfiles",persistedIds.size)
                }
            }
        }else null
        val expected=when(snapshot){
            "108" -> mapOf("vless" to 84,"hysteria2" to 22,"trojan" to 2)
            "112" -> mapOf("vless" to 85,"hysteria2" to 20,"trojan" to 7)
            else -> null
        }
        val previous=expected!=null
        val servers=fresh ?: if(expected==null||saved.entries.groupingBy {it.protocol}.eachCount()==expected)saved.entries
            else findXpnetSnapshot(saved.id.orEmpty(),expected)
        if(previous)report.putString("snapshot",if(servers.isEmpty())"MISSING" else snapshot)
        report.putInt("servers",servers.size)
        report.putString("protocols",servers.groupingBy {it.protocol}.eachCount().toString())
        report.putString("primary",ClientPrimarySelection.selected(targetContext)?: "unset")
        if(servers.isEmpty())return
        args.getString("xpnetCompareRows")?.let { raw ->
            check(BuildConfig.DEBUG && args.getString("mode") == "probe-xpnet" && snapshot == null)
            val requested = raw.split(',').map(String::toInt)
            check(requested.size in 1..32 && requested.distinct().size == requested.size && requested.all { it in saved.entries.indices })
            fun key(server: ServerImport.Server) = server.protocol to server.name.lowercase(java.util.Locale.ROOT)
                .replace(Regex("[^\\p{L}\\p{N}]"), "")
            val refreshed = if (args.getString("xpnetDueRefresh") == "true") {
                check(fresh == null)
                val id = requireNotNull(saved.id)
                val expire = args.getString("xpnetExpireFixture") == "true"
                val store = ProfileStore(targetContext, "connections.enc")
                fun subscription(root: JSONObject): JSONObject {
                    val all = root.getJSONArray("subscriptions")
                    return (0 until all.length()).map(all::getJSONObject).single { it.getString("id") == id }
                }
                val original = if (expire) synchronized(ProfileStore.storageLock) {
                    val root = JSONObject(store.read())
                    val sub = subscription(root)
                    check(SubscriptionSchedule.minutes(sub, SubscriptionOptionsStore.load(targetContext).intervalMinutes) > 0)
                    val previous = sub.opt("updatedAt")
                    sub.put("updatedAt", 1L)
                    store.write(root.toString())
                    previous
                } else null
                val state = try {
                    SubscriptionUpdates.refreshDueForProbe(targetContext, catalogue, id) {}
                } finally {
                    if (expire) synchronized(ProfileStore.storageLock) {
                        val root = JSONObject(store.read())
                        val sub = subscription(root)
                        if (sub.optLong("updatedAt") == 1L) {
                            sub.put("updatedAt", original)
                            store.write(root.toString())
                        }
                    }
                }
                report.putBoolean("dueRefreshFixtureExpired", expire)
                report.putBoolean("dueRefreshChanged", state.changed)
                state.failure?.let { report.putString("dueRefreshFailure", it) }
                catalogue.materialServerGroups().single { it.id == id }.entries.also {
                    report.putInt("storedProfilesAfterProbeRefresh", it.size)
                    report.putInt("identicalStoredLinks", it.count { node -> saved.entries.any { it.id == node.id } })
                }
            } else fresh
            val available = refreshed?.groupBy(::key).orEmpty()
            val pairs = requested.map { index ->
                val old = saved.entries[index]
                val current = if (refreshed == null) old else available[key(old)]?.singleOrNull()
                Triple(index, old, current)
            }
            val targets = pairs.mapNotNull { it.third }.distinctBy { it.id }
            val endpoint = if (args.getString("alternateEndpoint") == "true") "https://cp.cloudflare.com/generate_204"
                else "https://www.gstatic.com/generate_204"
            val result = if (targets.isEmpty()) emptyMap() else ProbeCoordinator.measure(targetContext, targets, endpoint,
                ProbeCoordinator.cancellationToken())
            report.putString("compareRows", pairs.joinToString("\n") { (index, old, current) ->
                val oldOut = old.outbound
                val newOut = current?.outbound
                val changed = if (current == null) "missing" else if (current.id == old.id) "same_link" else buildList {
                    if (old.host != current.host || old.port != current.port) add("peer")
                    listOf("tls", "transport", "uuid", "password", "flow", "obfs").forEach { field ->
                        if (oldOut?.opt(field)?.toString() != newOut?.opt(field)?.toString()) add(field)
                    }
                }.joinToString(",").ifEmpty { "other" }
                "$index\t${old.protocol}\t$changed\t${current?.let { result[it.id] } ?: -1}"
            })
            return
        }
        if (args.getString("xpnetLabelsOnly") == "true") {
            check(BuildConfig.DEBUG && args.getString("mode") == "probe-xpnet" && fresh == null && snapshot == null)
            report.putString("profileLabels", servers.mapIndexed { index, server ->
                val label = server.name.replace(Regex("[\\p{Cc}\\p{Cf}]"), " ").take(120)
                "$index\t${server.protocol}\t${ClientEvents.redact(label)}"
            }.joinToString("\n"))
            return
        }
        if (args.getString("mode") == "probe-xpnet-trojan-peers") {
            report.putString("trojanPeers", auditXpnetTrojanPeers(servers))
            return
        }
        if(args.getString("mode")=="probe-xpnet-xray"){
            val info=EngineUpdatePrimary.installation(targetContext,"sing-box")
            val module=ClientPrimaryCoreLoader.resolve(targetContext,ClientPrimaryCorePolicy.Core.SINGBOX,1,
                ClientPrimaryWorkerWire.hashFile(java.io.File(info.sourceDir)))
            ClientPrimaryCoreLoader.instantiate(module,targetContext)
            val validate=module.loader.loadClass("io.nekohasekai.libbox.Libbox").getMethod("checkConfig",String::class.java)
            val port=java.net.ServerSocket(0).use {it.localPort}
            val sample = args.getString("xraySample") == "true"
            val auditAllVless = sample && args.getString("xrayAllVless") == "true"
            val excluded = args.getString("xraySkipPassed").orEmpty().split(',').mapNotNull(String::toIntOrNull).toSet()
            val candidates=servers.mapIndexedNotNull {index,server->
                if(sample && index in excluded) return@mapIndexedNotNull null
                val outbound=server.outbound?.takeIf {server.protocol=="vless"}?:return@mapIndexedNotNull null
                val type=when {
                    outbound.optJSONObject("transport")?.optString("type")=="xhttp" -> "XHTTP"
                    outbound.optJSONObject("tls")?.optJSONObject("reality")?.optBoolean("enabled")==true -> "REALITY"
                    auditAllVless -> "VLESS"
                    else -> return@mapIndexedNotNull null
                }
                val template=ServerImport.build(listOf(server),server.id,false,60,50,"Cloudflare")
                val isolated=ClientPrimaryProbeConfig.isolated(ProfileConfig.build(template.toString(),false,port),port)
                val config=JSONObject(ClientPrimarySelection.envelope(isolated,false,false)).getJSONObject("config")
                val extra=outbound.optJSONObject("transport")?.optJSONObject("extra")
                val keepAliveProbe=args.getString("xrayKeepAlive")=="true"
                val nonstandardKeepAlive=extra?.optJSONObject("xmux")?.opt("keepAlivePeriod")
                if(keepAliveProbe&&nonstandardKeepAlive !is Int&&nonstandardKeepAlive !is Long)return@mapIndexedNotNull null
                val migrated=extra!=null&&(extra.has("sessionKey")||extra.has("sessionPlacement")||
                    extra.optJSONObject("xmux")?.has("cMaxLifetimeMs")==true)
                val accepted=runCatching {validate.invoke(null,config.toString())}.isSuccess
                if(!sample&&!keepAliveProbe&&accepted&&(!migrated||args.getString("xrayRemaining")=="true"))null
                else index to Triple(type,outbound,accepted)
            }
            val sampleLimit = args.getString("xraySampleLimit")?.toIntOrNull()?.coerceIn(1, if(auditAllVless) 151 else 32) ?: 2
            val audited=if(sample)candidates.groupBy {it.second.first}.values.flatMap {it.take(sampleLimit)} else candidates
            val executor=java.util.concurrent.Executors.newFixedThreadPool(4)
            val started=SystemClock.elapsedRealtime()
            val rows=try {
                audited.map { (index, candidate) ->
                    val (type,outbound,accepted)=candidate
                    executor.submit<String>{
                        val begin=SystemClock.elapsedRealtime()
                        var phase="conversion"
                        val cancel=java.util.function.BooleanSupplier {Thread.currentThread().isInterrupted}
                        try {
                            val request=OptionalCoreConfig.Request("xray",XrayConfig.fromSingBox(outbound))
                            phase="native validation/start"
                            val owner=OptionalCoreProcess.start(targetContext,request,cancel,false,false,false)
                            try {
                                phase="HTTPS"
                                var stages=""
                                val endpoint=CarrierSocksSwitch.Endpoint(owner.port,owner.username,owner.password,null,owner::close)
                                val delay=CarrierSocksSwitch.probe(endpoint,"https://www.gstatic.com/generate_204",10_000,true){stages=it}
                                val firstElapsed=SystemClock.elapsedRealtime()-begin
                                var followup=""
                                if(delay<0&&args.getString("xrayAudit")=="true"){
                                    fun nativeCategory():String {
                                        val detail=owner.diagnostic("HTTPS").orEmpty().lowercase()
                                        return when {
                                            "failed to verify certificate" in detail || "invalid connection" in detail -> "peer_verification"
                                            "connection refused" in detail -> "refused"
                                            "i/o timeout" in detail || "deadline exceeded" in detail -> "native_timeout"
                                            "no such host" in detail -> "dns"
                                            "eof" in detail -> "eof"
                                            "failed to find an available destination" in detail -> "outbound_attempts_exhausted"
                                            "дочерний процесс не сообщил причину" in detail -> "none"
                                            else -> "other"
                                        }
                                    }
                                    val firstNative=nativeCategory()
                                    var secondStage=""
                                    val alternate=CarrierSocksSwitch.probe(endpoint,"https://cp.cloudflare.com/generate_204",10_000,true){secondStage=it}
                                    val secondNative=nativeCategory()
                                    val physical=DirectAccessCheck.physical(targetContext)
                                    val peerTcp=if(physical==null)"no_network" else try {
                                        val addresses=physical.getAllByName(outbound.getString("server")).take(4)
                                        val port=outbound.getInt("server_port")
                                        val results=addresses.map { address ->
                                            try {
                                                physical.socketFactory.createSocket().use {
                                                    it.connect(java.net.InetSocketAddress(address,port),2_000)
                                                }
                                                "tcp_ok"
                                            } catch(_:java.net.SocketTimeoutException) {"tcp_timeout"}
                                              catch(_:java.net.ConnectException) {"tcp_refused"}
                                              catch(_:java.io.IOException) {"tcp_io"}
                                        }
                                        results.groupingBy {it}.eachCount().toString()
                                    } catch(_:java.net.UnknownHostException) {"dns_failed"}
                                    followup=" cause=$firstNative alternate_ms=$alternate alternate_stage=$secondStage alternate_cause=$secondNative peer_tcp=$peerTcp"
                                    if(alternate<0&&physical!=null&&"tcp_ok" in peerTcp){
                                        followup+=" " + auditXrayWire(outbound,physical,cancel)
                                        followup+=" direct_tls=" + auditUpstreamTls(outbound,physical)
                                    }
                                }
                                "$index $type singbox_accepted=$accepted delay_ms=$delay elapsed_ms=$firstElapsed $stages$followup"
                            }finally{OptionalCoreRetirement.drain(owner)}
                        } catch(error:Exception) {
                            val safeText=error.message.orEmpty().lowercase()
                            val cause=when {
                                "fingerprint" in safeText -> "unsupported fingerprint"
                                "previously" in safeText -> "configuration rejected"
                                "подпись" in safeText -> "module identity"
                                else -> error.javaClass.simpleName
                            }
                            val audit=if(type=="XHTTP"&&phase=="native validation/start"&&args.getString("xrayAudit")=="true")
                                auditXrayExtra(outbound,cancel) else ""
                            "$index $type singbox_accepted=$accepted phase=$phase cause=$cause elapsed_ms=${SystemClock.elapsedRealtime()-begin} $audit"
                        }
                    }
                }.map {it.get(45,java.util.concurrent.TimeUnit.SECONDS)}
            }finally{executor.shutdownNow()}
            report.putString("xray",rows.joinToString("\n"))
            report.putLong("xrayBatchMs",SystemClock.elapsedRealtime()-started)
            return
        }
        if(args.getString("mode")=="probe-xpnet-native-config"){
            val info=EngineUpdatePrimary.installation(targetContext,"sing-box")
            val module=ClientPrimaryCoreLoader.resolve(targetContext,ClientPrimaryCorePolicy.Core.SINGBOX,1,
                ClientPrimaryWorkerWire.hashFile(java.io.File(info.sourceDir)))
            ClientPrimaryCoreLoader.instantiate(module,targetContext)
            val native=module.loader.loadClass("io.nekohasekai.libbox.Libbox")
                .getMethod("checkConfig",String::class.java)
            val port=java.net.ServerSocket(0).use {it.localPort}
            val reasons=linkedMapOf<String,Int>()
            val xhttpShapes=linkedMapOf<String,Int>()
            val realityShapes=linkedMapOf<String,Int>()
            var acceptedRuntime=0
            var fingerprintScenarios: Map<String, Boolean>?=null
            for(server in servers.filter {it.protocol=="vless"}){
                val template=ServerImport.build(listOf(server),server.id,false,60,50,"Cloudflare")
                val config=ProfileConfig.build(template.toString(),false,port)
                val isolated=ClientPrimaryProbeConfig.isolated(OptionalCoreProbe.isolatedConfig(config),port)
                val runtime=JSONObject(ClientPrimarySelection.envelope(isolated,false,false)).getJSONObject("config")
                val mappedValidation=runCatching {native.invoke(null,runtime.toString())}
                if(mappedValidation.isSuccess)acceptedRuntime++
                if(fingerprintScenarios==null&&mappedValidation.isSuccess){
                    val items=runtime.getJSONArray("outbounds")
                    val target=(0 until items.length()).map(items::getJSONObject)
                        .single {it.optString("tag")==ServerImport.tag(server)}
                    val tls=target.optJSONObject("tls")
                    val utls=tls?.optJSONObject("utls")?.takeIf {it.optBoolean("enabled")}
                    if(tls?.optJSONObject("reality")?.optBoolean("enabled")==true&&utls!=null){
                        val saved=utls.getString("fingerprint")
                        try{
                            fingerprintScenarios=linkedMapOf(
                                "exact" to "Firefox-120",
                                "future_version" to "HelloFirefox_999",
                                "new_family" to "future_browser_999",
                                "malformed" to "invalid/path"
                            ).mapValues {(_,name)->
                                utls.put("fingerprint",name)
                                runCatching {native.invoke(null,runtime.toString())}.isSuccess
                            }
                        }finally{utls.put("fingerprint",saved)}
                    }
                }
                val reason=try {native.invoke(null,isolated.toString());"ACCEPTED"}
                catch(error:java.lang.reflect.InvocationTargetException){
                    val text=error.targetException.message.orEmpty().lowercase()
                    when {
                        "unknown transport" in text||"unsupported transport" in text -> "UNSUPPORTED_TRANSPORT"
                        "short_id" in text||"short id" in text -> "REALITY_SHORT_ID"
                        "public_key" in text||"public key" in text -> "REALITY_PUBLIC_KEY"
                        "fingerprint" in text -> "TLS_FINGERPRINT"
                        "flow" in text -> "VLESS_FLOW"
                        else -> "OTHER_CONFIG"
                    }
                }
                reasons.merge(reason,1,Int::plus)
                if(reason=="ACCEPTED")continue
                val outbound=server.outbound?:continue
                val transport=outbound.optJSONObject("transport")
                if(transport?.optString("type")=="xhttp"){
                    val extra=transport.optJSONObject("extra")
                    val known=setOf("xPaddingBytes","noGRPCHeader","noSSEHeader","scMaxEachPostBytes",
                        "scMinPostsIntervalMs","scMaxBufferedPosts","scStreamUpServerSecs","xmux",
                        "downloadSettings","headers","mode","host","path","xPaddingObfsMode","xPaddingKey",
                        "xPaddingHeader","xPaddingPlacement","xPaddingMethod","uplinkDataPlacement","uplinkDataKey",
                        "uplinkChunkSize","uplinkHTTPMethod","sessionIDPlacement","sessionIDKey","sessionIDTable",
                        "sessionIDLength","seqPlacement","seqKey")
                    val keys=extra?.keys()?.asSequence()?.map {if(it in known)it else "other"}?.distinct()?.sorted()?.joinToString().orEmpty()
                    val fresh=JSONObject(isolated.toString())
                    val nodes=fresh.getJSONArray("outbounds")
                    val destination=(0 until nodes.length()).map(nodes::getJSONObject).single {it.optString("tag")==ServerImport.tag(server)}
                    destination.getJSONObject("transport").remove("extra")
                    val acceptedWithoutExtra=runCatching {native.invoke(null,fresh.toString())}.isSuccess
                    val acceptedMapped=mappedValidation.isSuccess
                    val extrasKept=runtime.getJSONArray("outbounds").let {items->
                        (0 until items.length()).map(items::getJSONObject).single {it.optString("tag")==ServerImport.tag(server)}
                    }.getJSONObject("transport").has("extra")
                    val sessionProof=if(acceptedMapped||extrasKept) "" else {
                        val mappedNodes=runtime.getJSONArray("outbounds")
                        val mapped=(0 until mappedNodes.length()).map(mappedNodes::getJSONObject)
                            .single {it.optString("tag")==ServerImport.tag(server)}.getJSONObject("transport")
                        val table=mapped.remove("session_table")
                        val length=mapped.remove("session_length")
                        val withoutPair=runCatching {native.invoke(null,runtime.toString())}.isSuccess
                        val error=(mappedValidation.exceptionOrNull() as? java.lang.reflect.InvocationTargetException)
                            ?.targetException?.message.orEmpty()
                        val reason=when {
                            "possible ids" in error -> "session_space_too_small"
                            "must be set together" in error -> "session_pair_required"
                            "floor must be above" in error -> "session_floor_nonpositive"
                            "non-ASCII" in error || "ASCII" in error -> "session_non_ascii"
                            "unknown field" in error && "session_table" in error -> "session_table_unknown"
                            "unknown field" in error && "session_length" in error -> "session_length_unknown"
                            "session_length" in error -> "session_length_format"
                            "session_table" in error -> "session_table_format"
                            else -> "unclassified"
                        }
                        "; table_present=${table!=null}; length_present=${length!=null}; accepts_without_session_pair=$withoutPair; reason=$reason"
                    }
                    val sessionShape=if(extra?.has("sessionIDTable")==true)
                        "; empty_session_alphabet=${extra.opt("sessionIDTable")==""}; zero_session_length=${extra.opt("sessionIDLength").toString()=="0"}" else ""
                    xhttpShapes.merge("extra=${extra!=null}; keys=$keys; accepts_without_extra=$acceptedWithoutExtra; accepts_mapped=$acceptedMapped; extra_retained=$extrasKept$sessionShape$sessionProof",1,Int::plus)
                }else{
                    val flow=outbound.optString("flow").takeIf {it in setOf("","xtls-rprx-vision","xtls-rprx-vision-udp443","none","auto")}?: "other"
                    val fingerprint=outbound.optJSONObject("tls")?.optJSONObject("utls")?.optString("fingerprint").orEmpty()
                    val kind=fingerprint.takeIf {it in setOf("","chrome","firefox","safari","random","randomized","randomizednoalpn","none","unsafe","android","qq","ios","edge","360") ||
                        it.matches(Regex("hello(?:chrome|firefox|safari|ios|android|edge|360|qq|golang|randomized)[a-z0-9_]{0,28}")) }?: "other"
                    val acceptedMapped=mappedValidation.isSuccess
                    realityShapes.merge("$reason; flow=$flow; fingerprint=$kind; accepts_mapped=$acceptedMapped",1,Int::plus)
                }
            }
            report.putString("nativeReasons",reasons.toString())
            report.putInt("nativeRuntimeAccepted",acceptedRuntime)
            report.putString("fingerprintScenarios",checkNotNull(fingerprintScenarios).toString())
            report.putString("xhttpShapes",xhttpShapes.toString())
            report.putString("realityShapes",realityShapes.toString())
            return
        }
        if(args.getString("mode")=="probe-xpnet-admission"){
            val generation=System.nanoTime().coerceAtLeast(1)
            val platform=PhysicalProxyPlatform(targetContext,DirectAccessCheck.physical(targetContext)?:error("No physical network"),generation){}
            val worker=ClientPrimaryWorker.connect(targetContext,"singbox",generation,platform,ClientPrimaryProbeWorkerService::class.java)
            val checks=mutableListOf<String>()
            try {
                val port=java.net.ServerSocket(0).use {it.localPort}
                fun checkBatch(batch:List<ServerImport.Server>,offset:Int){
                    val generated=ServerImport.build(batch,"",true,60,50,"Cloudflare")
                    val outputs=generated.getJSONArray("outbounds")
                    repeat(outputs.length()){index->
                        val node=outputs.getJSONObject(index)
                        if(node.optString("type")=="urltest"){
                            node.put("type","selector")
                            listOf("url","interval","tolerance").forEach(node::remove)
                        }
                    }
                    val config=ProfileConfig.build(generated.toString(),false,port).apply {put("inbounds",org.json.JSONArray())}
                    val isolated=ClientPrimaryProbeConfig.isolated(OptionalCoreProbe.isolatedConfig(config),port)
                    val settings=ClientPrimarySelection.envelope(isolated,false,false)
                    val result=worker.validate("",settings,org.mcrf.engine.spi.v1.Engine.Mode.PROXY)
                    val last=offset+batch.size-1
                    checks.add("$offset-$last: accepted=${result.supported}; code=${result.code}; field=${result.field}")
                    if(!result.supported&&batch.size>1){
                        val split=batch.size/2
                        checkBatch(batch.take(split),offset)
                        checkBatch(batch.drop(split),offset+split)
                    }else if(!result.supported){
                        val outbound=batch.single().outbound
                        val shape=outbound?.keys()?.asSequence()?.sorted()?.joinToString()
                        checks.add("rejected=$offset; keys=$shape; transport=${outbound?.optJSONObject("transport")?.optString("type")}; reality=${outbound?.optJSONObject("tls")?.has("reality")}; flow=${outbound?.has("flow")}")
                    }
                }
                checkBatch(servers,0)
            }finally{worker.close();platform.close()}
            report.putString("admission",checks.joinToString("\n"))
            return
        }
        val summaries=mutableListOf<String>()
        val byProtocol=servers.groupBy {it.protocol}
        val roundCount=args.getString("rounds")?.toInt()?.also {require(it in 1..3)}?:3
        val batches=(1..roundCount).map {"all-$it" to servers}+
            if(previous||args.getString("onlyFull")=="true")emptyList() else byProtocol.toList()
        val alternate=args.getString("alternateEndpoint")=="true"
        val deadline=args.getString("pingDeadline")?.let(PingDeadline::valueOf) ?: PingDeadline.ENGINE
        val cutoffs=args.getString("wholeBatchCutoffs")=="true"
        check(!cutoffs||deadline==PingDeadline.ENGINE)
        val cutoffRows=mutableListOf<String>()
        report.putString("endpoint",if(alternate)"cloudflare" else "gstatic")
        for((label,batch) in batches){
            val start=SystemClock.elapsedRealtime()
            val cancellation=ProbeCoordinator.cancellationToken()
            val delivered=java.util.concurrent.ConcurrentHashMap<String,Long>()
            val observer:()->Unit = {
                val latest=ProbeCoordinator.measurements?.results?.entries?.lastOrNull()
                if(latest!=null)delivered.putIfAbsent(latest.key,SystemClock.elapsedRealtime()-start)
            }
            if(cutoffs)ProbeCoordinator.observe(observer)
            val measurement=try {
                runCatching {
                    if(alternate)CatalogueProbe.measure(batch){ordered->
                        ProbeCoordinator.measure(targetContext,ordered,"https://cp.cloudflare.com/generate_204",cancellation)
                    }else ProbeCoordinator.measureCatalogue(targetContext,batch,cancellation,deadline)
                }
            }finally{
                if(cutoffs)ProbeCoordinator.unobserve(observer)
            }
            val elapsed=SystemClock.elapsedRealtime()-start
            if(cutoffs) {
                val delays=measurement.getOrThrow().delays
                check(delivered.keys==delays.keys&&delays.size==batch.size){"Missing timed result in $label"}
                val success=delays.values.count {it>=0}
                for(seconds in listOf(2,3,5,7,9,10,11,12)){
                    val late=delivered.filterValues {it>seconds*1000}.keys
                    cutoffRows.add("$label,$seconds,${batch.size},${late.size},$success,${late.count {delays.getValue(it)>=0}}")
                }
            }
            val summary=measurement.fold({measured->
                val times=batch.mapNotNull {measured.delays[it.id]?.takeIf {delay->delay>=0}}.sorted()
                val byType=batch.groupBy {it.protocol}.map { (type,entries)->
                    "$type=${entries.count {(measured.delays[it.id]?:-1)>=0}}/${entries.size}"
                }.joinToString()
                val xhttp=batch.filter {it.outbound?.optJSONObject("transport")?.optString("type")=="xhttp"}
                val udp443=batch.filter {it.outbound?.optString("flow")=="xtls-rprx-vision-udp443"}
                val paths=mapOf("xhttp" to xhttp,"visionUdp443" to udp443).filterValues {it.isNotEmpty()}
                    .entries.joinToString { (type,entries)->"$type=${entries.count {(measured.delays[it.id]?:-1)>=0}}/${entries.size}" }
                val passed=batch.indices.filter {(measured.delays[batch[it].id]?:-1)>=0}
                "$label: ${times.size}/${batch.size}; elapsed_ms=$elapsed; slow=${measured.delays.values.count {it==PingStatus.SLOW_RESPONSE}}; min_ms=${times.firstOrNull()}; max_ms=${times.lastOrNull()}; missing=${batch.count {it.id !in measured.delays}}; $byType; $paths; unavailable=${measured.unavailable.joinToString()}; passed_index=${passed.joinToString(",")}"
            }, {error->"$label: error=${error.javaClass.simpleName}; servers=${batch.size}; elapsed_ms=$elapsed"})
            summaries.add(summary)
            sendStatus(0,Bundle().apply {putString("round",summary)})
        }
        report.putString("xpnetProbes",summaries.joinToString("\n"))
        if(cutoffs)report.putString("wholeBatchCutoffs",cutoffRows.joinToString("\n"))
    }

    private fun findXpnetSnapshot(subscriptionId:String,expected:Map<String,Int>):List<ServerImport.Server>{
        fun find(raw:String):List<ServerImport.Server>? = runCatching {
            val catalog=ConnectionCatalogue(raw)
            SubscriptionGrouping.groups(catalog.entries(),catalog.subscriptions())
                .filter {group->group.subscription!=null&&(group.id==subscriptionId||
                    "xpnet" in group.title.lowercase().filter(Char::isLetterOrDigit))}
                .singleOrNull {group->group.entries.groupingBy {it.protocol}.eachCount()==expected}?.entries
        }.getOrNull()
        val folder=targetContext.filesDir.canonicalFile
        val history=runCatching {JSONObject(ProfileStore(targetContext,"change-history.enc").read())}.getOrNull()
        val entries=history?.optJSONArray("entries")
        if(entries!=null)for(index in entries.length()-1 downTo 0){
            val raw=entries.optJSONObject(index)?.optJSONObject("stores")?.optString("connections.enc").orEmpty()
            if(raw.isNotBlank())find(raw)?.let {return it}
        }
        val undo=history?.optJSONObject("undo")?.optJSONObject("stores")?.optString("connections.enc").orEmpty()
        if(undo.isNotBlank())find(undo)?.let {return it}
        for(directory in folder.listFiles().orEmpty().filter {
            it.isDirectory&&it.name.matches(Regex("mcrf-store-[0-9a-f-]{36}"))&&it.canonicalFile.parentFile==folder&&
                !java.nio.file.Files.isSymbolicLink(it.toPath())
        }.sortedByDescending {java.io.File(it,"connections.enc").lastModified()}){
            val stored=object:android.content.ContextWrapper(targetContext){override fun getFilesDir()=directory}
            val raw=runCatching {ProfileStore(stored,"connections.enc").read()}.getOrDefault("")
            if(raw.isNotBlank())find(raw)?.let {return it}
        }
        return emptyList()
    }

    // The tap forwards the original TLS bytes and records only counts and the first record's type.
    private fun measureServersOpening(report:Bundle) {
        val prefs=targetContext.getSharedPreferences("MainActivity",0)
        val keys=setOf(HomeUiTheme.MODE_KEY,"theme",HomeUiTheme.LEGACY_LAYOUT_KEY,"expressiveServerGroup",
            "edgeY","edgeLeft",EdgePanelAppearance.CLASSIC_PINNED,EdgePanelAppearance.HIDDEN,EdgePanelAppearance.ORBIT_COLLAPSED,UsageFeatures.KEY)
        val before=prefs.all.filterKeys {it in keys}
        val host=startActivitySync(Intent(targetContext,MainActivity::class.java).putExtra("test_no_prompts",true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        try {
            val ready=SystemClock.elapsedRealtime()+15_000
            while((host.working()||host.catalogue.entries().size<112)&&SystemClock.elapsedRealtime()<ready)Thread.sleep(60)
            check(host.catalogue.entries().size>=112)
            val source=host.catalogue.materialServerGroups().first {it.entries.size>=112}
            report.putInt("catalogueSize",host.catalogue.entries().size)
            val expectedBadge=args.getString("verifyInterval")?.takeIf {it=="true"}?.let {
                SubscriptionSchedule.badgeMinutes(SubscriptionOptionsStore.load(targetContext).intervalMinutes)
            }
            val times=mutableListOf<String>()
            val checkedSubscriptionHeaders=mutableListOf<String>()
            val checkedPingMenus=mutableListOf<String>()
            fun launch(action:()->Unit){
                val err=java.util.concurrent.atomic.AtomicReference<Throwable?>()
                runOnMainSync {try{action()}catch(error:Throwable){err.set(error)}}
                err.get()?.let {throw it}
            }
            for(mode in HomeUiTheme.Mode.entries){
                launch {
                    HomeUiTheme.editMode(prefs,mode).putString("expressiveServerGroup",source.id).commit()
                    host.applyUserThemeColors()
                    host.navigate("Логи")
                }
                repeat(3){
                    val frame=java.util.concurrent.CountDownLatch(1)
                    var renderMs=0L
                    var firstFrameMs=0L
                    launch {
                        val start=SystemClock.elapsedRealtime()
                        host.navigate(ClientSettingsNavigation.SERVERS)
                        renderMs=SystemClock.elapsedRealtime()-start
                        val decor=host.window.decorView
                        decor.viewTreeObserver.addOnPreDrawListener(object:android.view.ViewTreeObserver.OnPreDrawListener{
                            override fun onPreDraw():Boolean{
                                decor.viewTreeObserver.removeOnPreDrawListener(this)
                                firstFrameMs=SystemClock.elapsedRealtime()-start
                                frame.countDown()
                                return true
                            }
                        })
                        decor.invalidate()
                    }
                    check(frame.await(4,java.util.concurrent.TimeUnit.SECONDS))
                    times.add("${mode.key} #${it+1} render_ms=$renderMs first_draw_ms=$firstFrameMs")
                    if(it==0&&args.getString("checkPingMenus")=="true"){
                        if(!mode.expressive){
                            launch {
                                prefs.edit().putBoolean(EdgePanelAppearance.HIDDEN,false)
                                    .putString(UsageFeatures.KEY,UsageFeatures.encode(UsageFeatures.all)).commit()
                                host.navigate("Главная")
                                host.refreshEdgeMenu()
                            }
                            Thread.sleep(170)
                        }
                        launch {
                            val root=host.window.decorView
                            check(root.findViewWithTag<View>("edge-open-controls")==null)
                            root.findViewWithTag<View>("edge-restore")?.takeIf { it.isShown }?.performClick()
                            val ping=checkNotNull(root.findViewWithTag<View>(
                                if(mode.expressive)"expressive-server-ping-status" else "edge-action-ping")){"${mode.key}: ping missing"}
                            check(ping.performLongClick())
                        }
                        Thread.sleep(180)
                        launch {
                            val roots=android.view.inspector.WindowInspector.getGlobalWindowViews()
                            val labels=(0..4).map {index->roots.firstNotNullOf {
                                it.findViewWithTag<TextView>("dropdown-option-$index")
                            }.text.toString()}
                            check(labels==listOf("5 сек","7 сек","9 сек","12 сек","Без ограничений"))
                        }
                        sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                        launch {
                            check(host.window.decorView.findViewWithTag<View>("edge-action-diagnostic-test")==null)
                            host.navigate(ClientSettingsNavigation.VPN)
                            val root=host.window.decorView
                            val action=checkNotNull(root.findViewWithTag<View>("vpn-transport-comparison"))
                            check(action.isShown&&action.performClick())
                            check(root.findViewWithTag<View>("transport-comparison-run").isShown)
                        }
                        sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                        if(mode.expressive)launch {host.navigate(ClientSettingsNavigation.SERVERS)}
                        checkedPingMenus.add(mode.key)
                    }
                    if(mode.expressive&&it==0){
                        lateinit var row: ServerSwipeRow
                        launch {
                            val root=host.window.decorView
                            val group=checkNotNull(root.findViewWithTag<View>("expressive-server-groups"))
                            check(group.height>=host.dp(64))
                            check(root.findViewWithTag<View>("expressive-server-primary-actions")==null)
                            row=(group.parent.parent as ServerSwipeRow)
                            check(group.findViewWithTag<View>("expressive-subscription-info")==null)
                            check(group.findViewWithTag<View>("expressive-subscription-edit")==null)
                            check(root.findViewWithTag<View>("expressive-server-ping")==null)
                            check(root.findViewWithTag<View>("expressive-subscription-schedule")==null)
                            check(root.findViewWithTag<View>("expressive-server-ping-status").isClickable)
                        }
                        fun swipe(right:Boolean) {
                            launch {
                                val start=if(right)row.width*.1f else row.width*.9f
                                val end=if(right)row.width*.9f else row.width*.1f
                                val y=row.height*.5f
                                val now=SystemClock.uptimeMillis()
                                val events=listOf(android.view.MotionEvent.ACTION_DOWN to start,
                                    android.view.MotionEvent.ACTION_MOVE to end,android.view.MotionEvent.ACTION_UP to end)
                                events.forEachIndexed {index,(action,x)->
                                    val event=android.view.MotionEvent.obtain(now,now+index*25,action,x,y,0)
                                    try {row.dispatchTouchEvent(event)} finally {event.recycle()}
                                }
                            }
                            Thread.sleep(170)
                        }
                        swipe(true)
                        launch {
                            check(row.findViewWithTag<View>("expressive-subscription-info").isShown)
                            check(!row.findViewWithTag<View>("expressive-subscription-edit").isShown)
                        }
                        swipe(false)
                        swipe(false)
                        launch {
                            check(row.findViewWithTag<View>("expressive-subscription-edit").isShown)
                            check(!row.findViewWithTag<View>("expressive-subscription-info").isShown)
                        }
                        checkedSubscriptionHeaders.add(mode.key)
                    }
                    if(expectedBadge!=null&&it==0&&!host.dashboardLayout()){
                        var badgeHost:View=host.window.decorView
                        launch {
                            if(ConnectionControlsDock.requiresPopup(host)){
                                host.openConnectionControls(host.window.decorView)
                                badgeHost=(MainActivity::class.java.getDeclaredField("connectionDock").apply {
                                    isAccessible=true
                                }.get(host) as ConnectionControlsDock).content
                            }
                        }
                        var shown:String?=null
                        val badgeDeadline=SystemClock.elapsedRealtime()+3000
                        while(shown!=expectedBadge&&SystemClock.elapsedRealtime()<badgeDeadline){
                            launch {
                                shown=badgeHost.findViewWithTag<TextView>("subscription-interval-badge")
                                    ?.takeIf(View::isAttachedToWindow)?.text?.toString()
                            }
                            if(shown!=expectedBadge)Thread.sleep(40)
                        }
                        check(shown==expectedBadge){"Subscription interval badge missing in ${mode.key}"}
                    }
                    launch {host.navigate("Логи")}
                    Thread.sleep(170)
                }
            }
            report.putString("opening",times.joinToString("\n"))
            report.putString("subscriptionTitleActions",checkedSubscriptionHeaders.joinToString(", "))
            if(checkedPingMenus.isNotEmpty())report.putString("pingMenusAndAb",checkedPingMenus.joinToString(", "))
            if(args.getString("checkEdge")=="true"){
                val positions=mutableListOf<String>()
                for(position in listOf(.08f,.92f)){
                    launch {
                        HomeUiTheme.editMode(prefs,HomeUiTheme.Mode.DARK).putBoolean("edgeLeft",false)
                            .putBoolean(EdgePanelAppearance.CLASSIC_PINNED,false).putBoolean(EdgePanelAppearance.HIDDEN,false)
                            .putFloat("edgeY",position).commit()
                        host.edgeConnectionState.collapsed=true
                        host.applyUserThemeColors()
                        host.render()
                    }
                    Thread.sleep(260)
                    launch {check(host.window.decorView.findViewWithTag<View>("edge-restore").performClick())}
                    Thread.sleep(260)
                    launch {
                        val scroll=host.window.decorView.findViewWithTag<android.widget.ScrollView>("edge-overlay-scroll")
                        val panel=scroll.parent as View
                        val parent=panel.parent as View
                        check(kotlin.math.abs(panel.top+panel.bottom-parent.height)<=host.dp(3)){"Expanded side panel is off-center"}
                        val overflow=scroll.getChildAt(0).height-scroll.height
                        check(overflow>0||!scroll.canScrollVertically(1)&&!scroll.canScrollVertically(-1))
                        positions.add("handle=$position center_error_px=${panel.top+panel.bottom-parent.height} content_overflow_px=$overflow")
                    }
                }
                report.putString("edge",positions.joinToString("; "))
            }
        } finally {
            runOnMainSync {
                prefs.edit().apply {
                    keys.forEach(::remove)
                    before.forEach { (key,value) ->
                        when(value){is String->putString(key,value);is Boolean->putBoolean(key,value);is Float->putFloat(key,value)}
                    }
                }.commit()
                host.finish()
            }
        }
    }

    private fun auditXpnetTrojanPeers(servers: List<ServerImport.Server>): String {
        val physical = requireNotNull(DirectAccessCheck.physical(targetContext, allowSuspended = false))
        val selected = servers.withIndex().filter { it.value.protocol == "trojan" }
        require(selected.isNotEmpty() && selected.size <= 32)
        val measured = ProbeCoordinator.measureCatalogue(targetContext, selected.map { it.value },
            ProbeCoordinator.cancellationToken())
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        try {
            return selected.map { (index, server) ->
                pool.submit<String> {
                    val profile = requireNotNull(server.outbound)
                    val addresses = try { physical.getAllByName(profile.getString("server")).take(4) }
                    catch (_: java.net.UnknownHostException) { emptyList() }
                    val port = profile.getInt("server_port")
                    val tcp = addresses.map { address ->
                        try {
                            physical.socketFactory.createSocket().use { it.connect(java.net.InetSocketAddress(address, port), 2_000) }
                            "connected"
                        } catch (_: java.net.SocketTimeoutException) { "timeout" }
                        catch (_: java.net.ConnectException) { "refused" }
                        catch (_: java.io.IOException) { "io" }
                    }
                    val tls = if ("connected" in tcp && profile.optJSONObject("tls")?.optBoolean("enabled") == true)
                        auditUpstreamTls(profile, physical) else "not_tested"
                    val https = if ((measured.delays[server.id] ?: -1) >= 0) "ok" else "failed"
                    val wire = if (tls == "verified") auditTrojanWire(profile, physical) else "not_tested"
                    "index=$index; dns_addresses=${addresses.size}; tcp=${tcp.groupingBy { it }.eachCount()}; tls=$tls; tunnel_https=$https; wire=$wire"
                }
            }.joinToString("\n") { it.get(28, java.util.concurrent.TimeUnit.SECONDS) }.also {
                check(!McrfVpnService.hasActiveSession() && DirectAccessCheck.physical(targetContext) == physical)
            }
        } finally { pool.shutdownNow() }
    }

    private fun auditTrojanWire(outbound: JSONObject, network: android.net.Network): String {
        if (outbound.has("transport")) return "custom_transport"
        val peer = outbound.getString("server")
        val port = outbound.getInt("server_port")
        val tls = outbound.getJSONObject("tls")
        val sni = tls.optString("server_name").ifBlank { peer }
        val target = "www.gstatic.com"
        val targetBytes = target.toByteArray(Charsets.US_ASCII)
        val password = outbound.getString("password").toByteArray(Charsets.UTF_8)
        val digest = java.security.MessageDigest.getInstance("SHA-224").digest(password)
        password.fill(0)
        val factory = javax.net.ssl.SSLSocketFactory.getDefault() as javax.net.ssl.SSLSocketFactory
        var phase = "peer_tcp"
        return try {
            network.socketFactory.createSocket().use { raw ->
                raw.connect(java.net.InetSocketAddress(network.getAllByName(peer).first(), port), 2_000)
                phase = "peer_tls"
                (factory.createSocket(raw, sni, port, true) as javax.net.ssl.SSLSocket).use { outer ->
                    outer.soTimeout = 4_000
                    outer.sslParameters = outer.sslParameters.apply {
                        endpointIdentificationAlgorithm = "HTTPS"
                        tls.optJSONArray("alpn")?.let { values ->
                            applicationProtocols = Array(values.length(), values::getString)
                        }
                    }
                    outer.startHandshake()
                    phase = "trojan_header"
                    java.io.DataOutputStream(outer.outputStream).apply {
                        writeBytes(digest.joinToString("") { "%02x".format(it.toInt() and 255) })
                        writeBytes("\r\n")
                        writeByte(1)
                        writeByte(3)
                        writeByte(targetBytes.size)
                        write(targetBytes)
                        writeShort(443)
                        writeBytes("\r\n")
                        flush()
                    }
                    phase = "target_tls"
                    (factory.createSocket(outer, target, 443, false) as javax.net.ssl.SSLSocket).use { inner ->
                        inner.soTimeout = 4_000
                        inner.sslParameters = inner.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                        inner.startHandshake()
                        phase = "target_http"
                        inner.outputStream.write("GET /generate_204 HTTP/1.1\r\nHost: $target\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                        inner.outputStream.flush()
                        val status = inner.inputStream.readNBytes(12).toString(Charsets.US_ASCII)
                        if (status.matches(Regex("HTTP/1\\.[01] [1-5]\\d\\d"))) "http_${status.takeLast(3)}" else "http_no_status"
                    }
                }
            }
        } catch (_: java.net.SocketTimeoutException) { "${phase}_timeout" }
        catch (_: javax.net.ssl.SSLException) { "${phase}_tls_error" }
        catch (_: java.io.IOException) { "${phase}_io" }
        finally { digest.fill(0) }
    }

    private fun auditUpstreamTls(outbound:JSONObject,network:android.net.Network):String {
        val host=outbound.getString("server")
        val port=outbound.getInt("server_port")
        val serverName=outbound.optJSONObject("tls")?.optString("server_name").orEmpty().ifEmpty {host}
        return try {
            val factory=javax.net.ssl.SSLSocketFactory.getDefault() as javax.net.ssl.SSLSocketFactory
            network.socketFactory.createSocket().use {raw->
                raw.connect(java.net.InetSocketAddress(network.getAllByName(host).first(),port),2_000)
                (factory.createSocket(raw,serverName,port,true) as javax.net.ssl.SSLSocket).use {socket->
                    socket.soTimeout=4_000
                    socket.sslParameters=socket.sslParameters.apply {
                        endpointIdentificationAlgorithm="HTTPS"
                        applicationProtocols=arrayOf("h2","http/1.1")
                    }
                    socket.startHandshake()
                    "verified"
                }
            }
        }catch(_:java.net.SocketTimeoutException){"timeout"}
         catch(_:javax.net.ssl.SSLPeerUnverifiedException){"certificate"}
         catch(_:javax.net.ssl.SSLHandshakeException){"handshake_error"}
         catch(_:java.io.EOFException){"eof"}
         catch(_:java.io.IOException){"io"}
    }

    private fun auditXrayWire(outbound:JSONObject,network:android.net.Network,
                                     cancel:java.util.function.BooleanSupplier):String {
        val upstreamHost=outbound.getString("server")
        val upstreamPort=outbound.getInt("server_port")
        val sent=AtomicLong()
        val received=AtomicLong()
        val firstRecord=java.util.concurrent.atomic.AtomicInteger(-1)
        val executor=java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            java.net.ServerSocket(0,1,java.net.InetAddress.getByName("127.0.0.1")).use { listener ->
                listener.soTimeout=12_000
                fun forward(from:java.net.Socket,to:java.net.Socket,count:AtomicLong,recordFirst:Boolean) {
                    val input=from.getInputStream()
                    val output=to.getOutputStream()
                    val buffer=ByteArray(8192)
                    while(!cancel.asBoolean){
                        val size=input.read(buffer)
                        if(size<0)break
                        if(size==0)continue
                        if(recordFirst)firstRecord.compareAndSet(-1,buffer[0].toInt() and 255)
                        output.write(buffer,0,size)
                        count.addAndGet(size.toLong())
                    }
                }
                val relay=executor.submit {
                    listener.accept().use { local ->
                        network.socketFactory.createSocket().use { remote ->
                            remote.connect(java.net.InetSocketAddress(network.getAllByName(upstreamHost).first(),upstreamPort),2_000)
                            local.soTimeout=11_000
                            remote.soTimeout=11_000
                            val upload=executor.submit { runCatching {forward(local,remote,sent,false)} }
                            try {forward(remote,local,received,true)} finally {upload.cancel(true)}
                        }
                    }
                }
                val config=XrayConfig.fromSingBox(outbound)
                val stream=config.getJSONObject("streamSettings")
                for(key in listOf("realitySettings","tlsSettings")){
                    stream.optJSONObject(key)?.let {if(it.optString("serverName").isEmpty())it.put("serverName",upstreamHost)}
                }
                config.getJSONObject("settings").getJSONArray("vnext").getJSONObject(0)
                    .put("address","127.0.0.1").put("port",listener.localPort)
                val request=OptionalCoreConfig.Request("xray",config)
                val owner=OptionalCoreProcess.start(targetContext,request,cancel,false,false,false)
                val measured=try {
                    val endpoint=CarrierSocksSwitch.Endpoint(owner.port,owner.username,owner.password,null,owner::close)
                    CarrierSocksSwitch.probe(endpoint,"https://www.gstatic.com/generate_204",10_000,true)
                } finally {OptionalCoreRetirement.drain(owner)}
                runCatching {relay.get(2,java.util.concurrent.TimeUnit.SECONDS)}
                val kind=when(firstRecord.get()){21->"alert";22->"handshake";23->"application";-1->"none";else->"other"}
                return "wire_ms=$measured upstream_sent=${sent.get()} upstream_received=${received.get()} first_record=$kind"
            }
        }catch(error:Exception){
            return "wire_error=${error.javaClass.simpleName}"
        }finally{executor.shutdownNow()}
    }

    private fun auditXrayExtra(outbound:JSONObject,cancel:java.util.function.BooleanSupplier):String {
        val options=XrayConfig.fromSingBox(outbound)
        val transport=options.getJSONObject("streamSettings").getJSONObject("xhttpSettings")
        val extra=transport.optJSONObject("extra")?:return "extra=missing"
        val extraKeys=setOf("host","path","mode","headers","xpaddingbytes","xpaddingobfsmode","xpaddingkey",
            "xpaddingheader","xpaddingplacement","xpaddingmethod","uplinkhttpmethod","sessionidplacement",
            "sessionidkey","sessionidtable","sessionidlength","seqplacement","seqkey","uplinkdataplacement",
            "uplinkdatakey","uplinkchunksize","nogrpcheader","nosseheader","scmaxeachpostbytes",
            "scminpostsintervalms","scmaxbufferedposts","scstreamupserversecs","servermaxheaderbytes","xmux")
        val muxKeys=setOf("maxconcurrency","maxconnections","cmaxreusetimes","hmaxrequesttimes","hmaxreusablesecs","hkeepaliveperiod")
        val safeNames=Regex("(?i)(?:sc|xmux|download|uplink|session|no|xpadding|server|hmax|cmax|hkeep|keep|max)[a-z0-9_]{1,32}")
        val unknown=mutableListOf<String>()
        fun prepare(source:JSONObject,known:Set<String>,scope:String):JSONObject {
            val filtered=JSONObject()
            for(key in source.keys()){
                val value=source.get(key)
                if(key.lowercase(java.util.Locale.ROOT) in known){
                    filtered.put(key,if(key.equals("xmux",true)&&value is JSONObject)prepare(value,muxKeys,"xmux")else value)
                }else{
                    val label=key.takeIf(safeNames::matches)?:"other"
                    unknown.add("$scope.$label:${if(source.isNull(key))"null" else value.javaClass.simpleName}")
                }
            }
            return filtered
        }
        val filtered=prepare(extra,extraKeys,"extra")
        fun passes()=runCatching {OptionalCoreProcess.check(targetContext,OptionalCoreConfig.Request("xray",options),cancel)}.isSuccess
        transport.put("extra",filtered)
        val filteredPasses=passes()
        val filteredHttps=if(filteredPasses&&unknown.singleOrNull()=="xmux.keepAlivePeriod:Integer"){
            val request=OptionalCoreConfig.Request("xray",options)
            try {
                val owner=OptionalCoreProcess.start(targetContext,request,cancel,false,false,false)
                try {
                    val endpoint=CarrierSocksSwitch.Endpoint(owner.port,owner.username,owner.password,null,owner::close)
                    var firstStage=""
                    val first=CarrierSocksSwitch.probe(endpoint,"https://www.gstatic.com/generate_204",10_000,true){firstStage=it}
                    var secondStage=""
                    val second=CarrierSocksSwitch.probe(endpoint,"https://cp.cloudflare.com/generate_204",10_000,true){secondStage=it}
                    "; filtered_https_ms=$first/$second; filtered_https_stages=$firstStage | $secondStage"
                } finally { OptionalCoreRetirement.drain(owner) }
            } catch(error:Exception) {
                "; filtered_https_start_failure=${error.javaClass.simpleName}"
            }
        }else ""
        transport.remove("extra")
        return "unknown_keys=${unknown.sorted().joinToString()}; filtered_config_passes=$filteredPasses; without_extra_passes=${passes()}$filteredHttps"
    }

    private fun probe(report:Bundle){
        val network=DirectAccessCheck.physical(targetContext)?:error("No physical network")
        val results=mutableListOf<String>()
        repeat(5){
            val generation=System.nanoTime().coerceAtLeast(1)
            val platform=PhysicalProxyPlatform(targetContext,network,generation){}
            val port=java.net.ServerSocket(0).use {it.localPort}
            val outbounds=org.json.JSONArray().apply {repeat(150){put(JSONObject().put("type","socks").put("tag","qa-$it").put("server","127.0.0.1").put("server_port",38445).put("version","5"))}}
            val config=JSONObject().put("inbounds",org.json.JSONArray().put(JSONObject().put("type","mixed").put("tag","qa").put("listen","127.0.0.1").put("listen_port",port))).put("outbounds",outbounds)
            val settings=ClientPrimarySelection.envelope(config,false,false)
            val worker=ClientPrimaryWorker.connect(targetContext,"singbox",generation,platform,ClientPrimaryProbeWorkerService::class.java)
            try{check(worker.validate("",settings,org.mcrf.engine.spi.v1.Engine.Mode.PROXY).supported)
                worker.start("",settings,org.mcrf.engine.spi.v1.Engine.Mode.PROXY)
                Thread.sleep(1500);check(worker.state=="RUNNING");results.add(worker.state)
                if(it==0){
                    val call=ClientPrimaryWorker::class.java.getDeclaredMethod("call",String::class.java,Long::class.javaPrimitiveType,kotlin.jvm.functions.Function1::class.java).apply {isAccessible=true}
                    val fields:Bundle.()->Unit={putString("tag","qa-0");putString("url","http://127.0.0.1:38444/generate_204?wire=$generation");putInt("timeout",5000)}
                    val reply=call.invoke(worker,"HEALTH",8000L,fields) as Bundle
                    report.putString("healthReply",reply.keySet().sorted().joinToString {key->"$key:${reply.get(key)?.javaClass?.simpleName}"}+
                        "; latency="+reply.get("latency"))
                }
                if(it<2){
                    for(parallel in listOf(if(it==0)4 else 16)){
                        val pool=java.util.concurrent.Executors.newFixedThreadPool(parallel)
                        val started=SystemClock.elapsedRealtime()
                        try{
                            val jobs=(0 until 150).map {index->pool.submit<Long> {worker.health("qa-$index","http://127.0.0.1:38444/generate_204?run=$generation&target=$index",5000)}}
                            val values=jobs.map {job->job.get(60,java.util.concurrent.TimeUnit.SECONDS)}
                            check(values.all {delay->delay>=0}){"Probe batch failures with $parallel clients"}
                            check(values.all {delay->delay>=60}){"URL test returned before the controlled 80ms HTTP response"}
                            report.putLong("batch150_parallel$parallel",SystemClock.elapsedRealtime()-started)
                            report.putString("delays_parallel$parallel","min=${values.min()}, median=${values.sorted()[75]}, max=${values.max()}")
                        }finally{pool.shutdownNow();check(pool.awaitTermination(10,java.util.concurrent.TimeUnit.SECONDS))}
                    }
                }
            }finally{worker.close();platform.close()}
        }
        report.putString("probe","PASS: five actual installed sing-box probe workers start/validate/retire; no profiles or selected engine changed")
    }
}
