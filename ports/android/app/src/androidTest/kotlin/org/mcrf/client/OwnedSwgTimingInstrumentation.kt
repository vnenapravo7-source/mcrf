package org.mcrf.client

import android.app.Activity
import android.app.Instrumentation
import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import java.io.File
import android.net.ConnectivityManager
import android.net.LocalServerSocket
import android.net.Network
import android.net.NetworkCapabilities
import android.net.VpnService
import android.util.Base64
import org.json.JSONArray
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Parcel
import android.os.ResultReceiver
import android.os.SystemClock
import org.json.JSONObject
import java.io.DataInputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URL
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory

/** Network acceptance fixture. Carrier credentials are received privately and never printed. */
open class OwnedSwgTimingInstrumentation:Instrumentation() {
    private var phoneVkControl=false
    protected open val useBoundVkSession = false
    private var phoneSwgKind:String?=null
    private var phoneLegacyCsqtt=false
    private var phoneResolverControl=false
    private var phoneResolverTcp=false
    private var phonePairedDnsControl=false
    private var verifyBsLiveTcp=false
    private var awaitBsModuleProbe=false
    private var expectedBsModuleProbe=""
    private var independentCarrierProbe=false
    private var ownedExitChain=false
    private var quickservExitChain=false
    override fun onCreate(arguments:Bundle?) {
        val mode=arguments?.getString("mode")
        verifyBsLiveTcp=arguments?.getString("verifyBsLiveTcp")=="true"
        awaitBsModuleProbe=arguments?.getString("awaitBsModuleProbe")=="true"
        expectedBsModuleProbe=arguments?.getString("moduleSha256").orEmpty()
        independentCarrierProbe=arguments?.getString("independentCarrierProbe")=="true"
        quickservExitChain=mode=="owned-quickserv-bs-exit"
        ownedExitChain=mode=="owned-bs-exit-chain"||quickservExitChain
        phoneResolverTcp=mode=="owned-csqtt-vk-resolver-tcp-phone"
        phonePairedDnsControl=mode=="owned-csqtt-vk-paired-dns-phone"
        phoneResolverControl=mode=="owned-csqtt-vk-resolver-phone"||phoneResolverTcp||phonePairedDnsControl
        phoneSwgKind=when(mode) {
            "owned-qwdtt-vk-phone" -> "qwdtt"
            "owned-wdtt-vk-phone" -> "wdtt"
            else -> null
        }
        phoneLegacyCsqtt=mode=="owned-csqtt219-vk-phone"
        phoneVkControl=mode=="owned-csqtt-vk-phone"||phoneResolverControl||phoneSwgKind!=null||phoneLegacyCsqtt
        super.onCreate(arguments);start()
    }

    override fun onStart() {
        val report=Bundle()
        val app=targetContext
        val manager=app.getSystemService(ConnectivityManager::class.java)
        var host:Activity?=null
        var started=false
        var oldRuntimeProfile:String?=null
        var oldRoutingProfile:String?=null
        val prefs=app.getSharedPreferences("MainActivity",0)
        var oldPrefs:Map<String,*>?=null
        var isolatedStores:Map<String,String>?=null
        var temporaryEntry:String?=null
        var temporaryExit:String?=null
        var temporaryConsent:Pair<AndroidDeployStore,JSONObject>?=null
        var stage="scope"
        var outcome=Activity.RESULT_CANCELED
        fun vpn()=manager.allNetworks.firstOrNull {
            manager.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)==true
        }
        fun <T> waitFor(duration:Long,value:()->T?):T? {
            val expires=SystemClock.elapsedRealtime()+duration
            do {
                value()?.let {return it}
                SystemClock.sleep(40)
            }while(SystemClock.elapsedRealtime()<expires)
            return null
        }
        try {
            val samsungVkFixture = phoneVkControl && Build.MANUFACTURER.equals("samsung", true)
            check(if (useBoundVkSession) {
                app.packageName == "org.mcrf.client" && BuildConfig.DEBUG && samsungVkFixture && !ownedExitChain
            } else {
                app.packageName == "org.mcrf.client.onboardingfixture" && (Build.HARDWARE.contains("ranchu") || samsungVkFixture)
            })
            check(!independentCarrierProbe || useBoundVkSession && BuildConfig.DEBUG && phoneVkControl &&
                !phoneResolverControl && !ownedExitChain) { "Independent carrier probe requires the bound Samsung VK fixture" }
            check(!ownedExitChain || Build.HARDWARE in setOf("ranchu", "goldfish"))
            check(VpnService.prepare(app)==null&&!McrfVpnService.hasActiveSession()&&vpn()==null)
            if(awaitBsModuleProbe&&BuildConfig.ISOLATED_UI_FIXTURE&&app.packageName=="org.mcrf.client.onboardingfixture")
                isolatedStores=ProfileStore.snapshot(app)
            oldPrefs=prefs.all
            stage="input"
            val inputDocument=LocalServerSocket("mcrf.carrier.qa.input").use {input->
                sendStatus(1,Bundle().apply {putInt("ownedTargets",1)})
                sendStatus(1,Bundle().apply {putString("stage","READY_FOR_CARRIER_INPUT")})
                input.accept().use {channel->
                    check(channel.peerCredentials.uid in setOf(0,2000))
                    channel.soTimeout=8_000
                    val reader=DataInputStream(channel.inputStream)
                    val bytes=ByteArray(reader.readUnsignedShort().also {check(it in 1..8192)})
                    try {
                        reader.readFully(bytes)
                        JSONObject(String(bytes,Charsets.UTF_8)).also {
                            channel.outputStream.write(1)
                            channel.outputStream.flush()
                        }
                    }finally {bytes.fill(0)}
                }
            }
            val certificate=inputDocument.optString("owned_target_cert")
            if(awaitBsModuleProbe)sendStatus(1,Bundle().apply {putString("stage","INPUT_ACCEPTED")})
            if (ownedExitChain) check(certificate.isNotEmpty()) { "The owned HTTPS certificate is required" }
            val source=if(certificate.isNotEmpty()){
                check(inputDocument.length()==if(ownedExitChain) 3 else 2)
                inputDocument.getJSONObject("profile").also {
                    val supported=when(it.optString("type")){
                        "csqtt" -> if (ownedExitChain) it.optString("csqtt_generation") in setOf("2.1.9", "2.5")
                            else it.optString("csqtt_generation")==if(phoneLegacyCsqtt)"2.1.9" else "2.5"
                        "wdtt", "qwdtt" -> it.optString("mode")=="wg"
                        else -> false
                    }
                    check(supported)
                }
            }else inputDocument
            val ownedTls=certificate.takeIf(String::isNotEmpty)?.let(::trustedFixture)
            val kind=source.getString("type")
            check(kind in SwgProfile.TYPES||kind in CsqttGenerations.engines)
            val catalogue=Connections(app).apply {load()}
            if(awaitBsModuleProbe)sendStatus(1,Bundle().apply {putString("stage","CATALOGUE_LOADED")})
            val account=if(phoneVkControl) {
                val expectedKind=phoneSwgKind?:"csqtt"
                val expectedLabel=when {
                    phoneLegacyCsqtt -> "CSQTT 2.1.9"
                    phoneSwgKind!=null -> expectedKind.uppercase(java.util.Locale.ROOT)
                    else -> "CSQTT"
                }
                val expectedName="$expectedLabel Server 7 owned QA"
                check(kind==expectedKind&&ownedTls!=null&&source.optString("name")==expectedName)
                val selected=prefs.getString("selected",null)
                VkRelayAccount(AndroidDeployStore(app)).also {
                    if(it.callSessionOwner()==null) {
                        android.util.Log.w("McrfOwnedBsControl","No valid authorized VK session in the isolated fixture")
                        error("VK session required in the test fixture")
                    }
                    val entries = catalogue.entries()
                    val selectedCarrier = entries.singleOrNull { entry -> entry.id == selected }?.carrier
                    val original = checkNotNull(if (useBoundVkSession) {
                        selectedCarrier?.takeIf(it::joinsExistingCall)
                            ?: entries.asSequence().mapNotNull { entry -> entry.carrier }.firstOrNull(it::joinsExistingCall)
                    } else selectedCarrier) {
                        android.util.Log.w("McrfOwnedBsControl", "No authorized carrier available for the test")
                        "Select a carrier with consent to join an existing call"
                    }
                    if(!it.joinsExistingCall(original)) {
                        android.util.Log.w("McrfOwnedBsControl","Selected fixture carrier has no consent to join its existing VK call")
                        error("Existing call authorization is required")
                    }
                    source.put("hashes",JSONArray().put(SwgProfile.callFields(original).first()))
                    val workers=if(phoneSwgKind!=null||phoneLegacyCsqtt)9 else 3
                    source.put(CarrierStreamDefaults.OVERRIDE,workers)
                }
            } else null
            report.putString("protocol",kind)
            if(awaitBsModuleProbe)sendStatus(1,Bundle().apply {putString("stage","ACCOUNT_READY")})
            stage="catalogue"
            val raw=source.toString()
            val entry=ServerImport.read(raw).single()
            check(entry.carrier!=null)
            if (ownedExitChain) {
                if(quickservExitChain) {
                    stage="catalogue-owned-endpoint"
                    val expectedPort=when(kind) {
                        "wdtt" -> 443
                        "qwdtt" -> 56031
                        else -> if(source.optString("csqtt_generation")=="2.1.9")56032 else 56033
                    }
                    check(entry.host=="85.31.149.54"&&entry.port==expectedPort&&
                        VkTeamsProfile.uses(requireNotNull(entry.carrier)))
                }else check(entry.host == "10.0.2.2") { "The owned carrier must use the emulator host" }
                if (kind=="wdtt") {
                    stage="catalogue-wdtt-installation"
                    val installed=NativeCarrier.installation(app,kind)
                    stage="catalogue-wdtt-capability"
                    check(installed.metaData?.get(BsNativeContract.WDTT_UNDERLAY)==1)
                    stage="catalogue-wdtt-executable"
                    val root=java.io.File(installed.nativeLibraryDir).canonicalFile
                    val executable=java.io.File(root,"libwdtt.so")
                    check(executable.canonicalFile==executable&&executable.isFile&&executable.canExecute())
                    stage="catalogue-wdtt-marker"
                    check(executable.inputStream().use {BsNativeContract.hasMarkers(it,listOf(BsNativeContract.WDTT_UNDERLAY_ENV))})
                }
                stage="catalogue-router"
                check(BsNativeContract.routerTransport(app, requireNotNull(entry.carrier), true)) {
                    "The installed carrier cannot be routed through the owned dispatcher"
                }
            }
            if(account!=null) {
                stage="consent"
                val carrier=checkNotNull(entry.carrier)
                if(!account.joinsExistingCall(carrier)){
                    val store=AndroidDeployStore(app)
                    temporaryConsent=store to store.get(AndroidDeployBackupSettings.VK_CALL_CONSENT)
                    account.setExistingCallConsent(carrier,true)
                }
            }
            if(catalogue.entries().none {it.id==entry.id}){
                temporaryEntry=entry.id
                ProfileStore.withoutHistory {catalogue.add(raw)}
            }
            check(catalogue.entries().any {it.id==entry.id})
            if (ownedExitChain) {
                stage="prepare-owned-exit"
                val password=inputDocument.getString("owned_exit_password")
                val link=if(quickservExitChain) {
                    check(password.matches(Regex("[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}")))
                    "vless://$password@85.31.149.54:56035?security=tls&sni=kotopopo.shop#Owned-QuickServ-exit"
                }else {
                    check(password.matches(Regex("[a-f0-9]{32,64}")))
                    "trojan://$password@192.0.2.81:14443?allowInsecure=1#Owned-BS-exit"
                }
                val exit=ServerImport.read(link).single()
                check(RouteServerPlan.chainEligible(exit) && NativeDefaultExit.distinctPeers(entry, exit))
                if(catalogue.entries().none {it.id==exit.id}) {
                    temporaryExit=exit.id
                    ProfileStore.withoutHistory {catalogue.add(link)}
                }
                check(catalogue.entries().any {it.id==exit.id})
                val store=ProfileStore(app,"routing.enc")
                oldRoutingProfile=store.read()
                val state=RouteRules.defaults().put("defaultTarget","proxy").put("rules",JSONArray())
                    .put(ServerRoutingComposition.MODE,"mcrf").put(RouteServerPlan.DEFAULT_EXIT,exit.id)
                ProfileStore.withoutHistory {store.write(state.toString())}
                check(RouteServerPlan.defaultExitId(RoutingStore(app).apply {load()}.snapshot())==exit.id)
            }
            val runtimeProfile=ProfileStore(app)
            stage="prepare"
            oldRuntimeProfile=runtimeProfile.read()
            val generated=ServerImport.build(listOf(entry),entry.id,false,60,50,"Cloudflare")
            if(phoneResolverControl)configureOwnedResolver(generated,if(phoneResolverTcp)"tcp"else"udp")
            if(ownedTls!=null&&!ownedExitChain&&(!phoneResolverControl||phonePairedDnsControl))routeOwnedDns(generated)
            ProfileStore.withoutHistory {runtimeProfile.write(generated.toString())}
            ExperienceModeStore(app).save(ExperienceMode.EXPERT)
            check(prefs.edit().putBoolean("automatic",false).putBoolean("tun",true)
                .putBoolean("catalogueProfile",true).putString("selected",entry.id)
                .putBoolean("primaryOnboardingDeclined",true).putBoolean(ExperienceFirstLaunch.PENDING,false)
                .putBoolean("wantedRunning",false).putBoolean(BsDetectionMonitor.KEY,false)
                .apply {
                    if (ownedExitChain) putBoolean(PrimaryFallbackPolicy.KEY,false)
                    if (quickservExitChain) putBoolean(ClientPrimarySelection.DNS_MODEL_V2_ACCEPTED,true)
                }
                .putBoolean(VpnOwnerIsolation.KEY,false).commit())
            ClientPrimarySelection.select(app,if(quickservExitChain)"steer"else"singbox")
            if(awaitBsModuleProbe) {
                sendStatus(1,Bundle().apply {putString("stage","PREPARE_ACTIVITY")})
                // --no-restart already has a singleTop MainActivity. A sync
                // launch can receive onNewIntent and wait forever for onCreate.
                val monitor=addMonitor(MainActivity::class.java.name,null,false)
                try {
                    app.startActivity(Intent(app,MainActivity::class.java).putExtra("test_no_prompts",true)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS))
                    host=checkNotNull(waitForMonitorWithTimeout(monitor,15_000)) {"QA_ACTIVITY_START_TIMEOUT"}
                }finally {removeMonitor(monitor)}
                sendStatus(1,Bundle().apply {putString("stage","ACTIVITY_READY")})
            }else host=startActivitySync(Intent(app,MainActivity::class.java)
                .putExtra("test_no_prompts",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            stage="connect"
            sendStatus(1,Bundle().apply {putString("stage","START_CONNECT")})
            LastConnectionFailure.clear()
            val begin=SystemClock.elapsedRealtime()
            if(quickservExitChain) McrfVpnService.ownedChainStartupControl=
                McrfVpnService.Companion.OwnedChainStartupControl("https://192.0.2.80/startup",checkNotNull(ownedTls).socketFactory)
            if(phoneVkControl)BsStartupTimeline.RUN_START.mark()
            app.startForegroundService(Intent(app,McrfVpnService::class.java).setAction(McrfVpnService.START)
                .putExtra("tun",true).putExtra("applyRoutes",ownedExitChain))
            started=true
            val completion=waitFor<Pair<Network?,String?>>(65_000) {
                if(McrfVpnService.status.startsWith("VPN подключён"))vpn()?.let {it to null}
                else LastConnectionFailure.detail()?.let {null to it}
            }
            val network=completion?.first
            if(network==null){
                val elapsed=SystemClock.elapsedRealtime()-begin
                report.putLong("connectWaitMs",elapsed)
                if(completion?.second!=null)report.putLong("terminalFailureMs",elapsed)
                report.putString("connectionStage",McrfVpnService.connectionStep)
                val detail=ClientEvents.redact(completion?.second.orEmpty())
                if(detail.isNotBlank())report.putString("connectionFailure",detail.take(350))
                error("Android VPN did not become ready")
            }
            report.putLong("vpnReadyMs",SystemClock.elapsedRealtime()-begin)
            if(phoneVkControl)BsStartupTimeline.VPN_READY.mark()
            if (phoneSwgKind == "wdtt" || independentCarrierProbe) {
                stage = "probe"
                val probe = independentWdttProbe(checkNotNull(host), network, certificate)
                report.putAll(probe)
                check(probe.getString("probeState") == "complete")
                check(probe.getLong("networkHandle", -1) == network.networkHandle)
                stage = "https"
                check(probe.getInt("httpStatus") == 204)
                val httpsReady = probe.getLong("httpsReadyElapsedMs")
                check(httpsReady >= begin)
                report.putLong("firstHttpsMs", httpsReady - begin)
                stage = "dns"
                check(probe.getBoolean("dnsVerified"))
            } else {
                var dnsVerified=true
                val coldQwdttDns = if(phoneSwgKind=="qwdtt"&&ownedTls!=null&&!ownedExitChain) {
                    java.util.concurrent.FutureTask {
                        val beginDns = SystemClock.elapsedRealtime()
                        val verified = runCatching {verifyOwnedDns(network,InetAddress.getByName("192.0.2.53"))}.isSuccess
                        verified to (SystemClock.elapsedRealtime()-beginDns)
                    }.also {task->Thread(task,"owned-qwdtt-cold-dns").apply {isDaemon=true}.start()}
                }else null
                fun checkOwnedDns() {
                    if(ownedTls==null||ownedExitChain)return
                    stage="dns"
                    val dnsStart=SystemClock.elapsedRealtime()
                    report.putLong("dnsStartedWallMs",System.currentTimeMillis())
                    val address=if(phoneResolverControl) InetAddress.getByName("198.19.255.53")
                        else InetAddress.getByName("192.0.2.53")
                    if(phonePairedDnsControl) {
                        val peerAddress=InetAddress.getByName("192.0.2.53")
                        var resolverReplies=0
                        var rawReplies=0
                        repeat(3) {round->
                            if(runCatching {verifyOwnedDns(network,address,2500)}.isSuccess)resolverReplies++
                            if(runCatching {verifyOwnedDns(network,peerAddress,2500)}.isSuccess)rawReplies++
                            report.putInt("resolverReplies",resolverReplies)
                            report.putInt("rawDnsReplies",rawReplies)
                            if(round<2)Thread.sleep(300)
                        }
                        dnsVerified=resolverReplies==3&&rawReplies==3
                    }else dnsVerified=runCatching {verifyOwnedDns(network,address)}.isSuccess
                    report.putLong("dnsMs",SystemClock.elapsedRealtime()-dnsStart)
                    report.putLong("dnsFinishedWallMs",System.currentTimeMillis())
                    report.putBoolean("dnsVerified",dnsVerified)
                }
                // The physical fixture HTTPS target uses a literal address.
                // Measure it before the independent DNS control, then require both.
                if(!phoneVkControl)checkOwnedDns()
                stage="https"
                val httpsStart=SystemClock.elapsedRealtime()
                val target=if(ownedTls==null)"https://www.gstatic.com/generate_204" else "https://192.0.2.80/generate_204"
                val attempts=if(phoneVkControl)2 else 1
                var status=0
                repeat(attempts) {index->
                    if(status!=204) {
                        val request=network.openConnection(URL(target)) as HttpURLConnection
                        try {
                            if(ownedTls!=null)(request as HttpsURLConnection).sslSocketFactory=ownedTls.socketFactory
                            request.connectTimeout=7_000;request.readTimeout=7_000;request.instanceFollowRedirects=false
                            status=request.responseCode
                        }catch(error:java.io.IOException) {
                            val category=generateSequence(error as Throwable?) {it.cause}.take(5)
                                .joinToString("/"){it.javaClass.simpleName}
                            report.putString("httpsFailure${index+1}",category)
                            if(!phoneVkControl)throw error
                        }finally {request.disconnect()}
                    }
                }
                report.putInt("httpStatus",status)
                report.putLong("httpsMs",SystemClock.elapsedRealtime()-httpsStart)
                report.putLong("firstHttpsMs",SystemClock.elapsedRealtime()-begin)
                if(coldQwdttDns!=null) {
                    val (verified,elapsed) = coldQwdttDns.get(6,TimeUnit.SECONDS)
                    report.putLong("dnsMs",elapsed)
                    report.putBoolean("dnsVerified",verified)
                    dnsVerified=verified
                }
                check(status==204)
                if(phoneVkControl&&coldQwdttDns==null)checkOwnedDns()
                if(!dnsVerified){stage="dns";error("Owned DNS did not answer")}
            }
            if (verifyBsLiveTcp) {
                stage="bs-live-tcp"
                BsLiveTcpDeviceCheck.run(app,report)
            }
            if(awaitBsModuleProbe) {
                check((useBoundVkSession||isolatedStores!=null)&&!verifyBsLiveTcp&&expectedBsModuleProbe.matches(Regex("[0-9a-f]{64}")))
                stage="bs-module-live-probe"
                val resultFile=File(app.cacheDir,"bs-module-live-probe.result")
                val verdict=waitFor(45_000) {
                    if(!resultFile.isFile)null else runCatching {JSONObject(resultFile.readText())}.getOrNull()
                }
                val checked=checkNotNull(verdict)
                check(checked.optString("moduleSha256")==expectedBsModuleProbe&&
                    checked.optString("result")=="BS_MODULE_LIVE_TCP_PHYSICAL_PASS")
                report.putBoolean("bsModuleProbePassed",true)
            }
            if (ownedExitChain) report.putString("ownedExitChain","VERIFY_DISTINCT_EXIT_RECEIPT")
            report.putString("result","PASS")
            outcome=Activity.RESULT_OK
        }catch(error:Throwable) {
            report.putString("stage",stage)
            report.putString("result","FAIL · "+error.javaClass.simpleName)
        }finally {
            if(quickservExitChain)McrfVpnService.ownedChainStartupControl=null
            if(started){
                app.startService(Intent(app,McrfVpnService::class.java).setAction(McrfVpnService.STOP))
                val stopped=waitFor(12_000) {true.takeIf {vpn()==null&&!McrfVpnService.hasActiveSession()}}
                report.putBoolean("stopped",stopped==true)
                if(stopped!=true)outcome=Activity.RESULT_CANCELED
            }
            try {
                host?.let {activity->
                    runOnMainSync {activity.finish()}
                    waitForIdleSync()
                }
                ProfileStore.withoutHistory {
                    oldRuntimeProfile?.let {ProfileStore(app).write(it)}
                    oldRoutingProfile?.let {ProfileStore(app,"routing.enc").write(it)}
                    try {
                        val temporary=listOfNotNull(temporaryEntry,temporaryExit)
                        if(temporary.isNotEmpty())Connections(app).apply {load();temporary.forEach { remove(it) }}
                    }
                    finally {temporaryConsent?.let { (store,previous) ->
                        store.update(AndroidDeployBackupSettings.VK_CALL_CONSENT) { choices ->
                            choices.keys().asSequence().toList().forEach(choices::remove)
                            previous.keys().forEach { choices.put(it,previous.get(it)) }
                        }
                    }}
                }
            }finally {
                oldPrefs?.let {restorePreferences(prefs,it)}
                isolatedStores?.let {before->
                    ProfileStore.withoutHistory {
                        if(ProfileStore.snapshot(app)!=before)ProfileStore.replaceAll(app,before)
                    }
                    val restored=ProfileStore.snapshot(app)==before
                    report.putBoolean("isolatedStateRestored",restored)
                    if(!restored)outcome=Activity.RESULT_CANCELED
                }
            }
        }
        finish(outcome,report)
    }

    private fun restorePreferences(prefs:SharedPreferences,snapshot:Map<String,*>) {
        val edit=prefs.edit().clear()
        for((key,value) in snapshot) {
            when(value){
                is Boolean -> edit.putBoolean(key,value)
                is Float -> edit.putFloat(key,value)
                is Int -> edit.putInt(key,value)
                is Long -> edit.putLong(key,value)
                is String -> edit.putString(key,value)
                is Set<*> -> edit.putStringSet(key,value.map {it as String}.toSet())
                else -> error("Unsupported test preference type")
            }
        }
        check(edit.commit())
    }

    private fun independentWdttProbe(host: Activity, network: Network, certificate: String): Bundle {
        val received = CountDownLatch(1)
        var report: Bundle? = null
        val callback = object : ResultReceiver(Handler(Looper.getMainLooper())) {
            override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
                if (resultCode == Activity.RESULT_OK) report = resultData
                received.countDown()
            }
        }
        val parcel = Parcel.obtain()
        val receiver = try {
            callback.writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            ResultReceiver.CREATOR.createFromParcel(parcel)
        } finally {
            parcel.recycle()
        }
        val requestCode = 8930
        val intent = Intent().setComponent(ComponentName(context.packageName, OwnedWdttProbeActivity::class.java.name))
            .putExtra(OwnedWdttProbeActivity.RECEIVER, receiver)
            .putExtra(OwnedWdttProbeActivity.CERTIFICATE, certificate)
            .putExtra(OwnedWdttProbeActivity.VPN_HANDLE, network.networkHandle)
        runOnMainSync { host.startActivityForResult(intent, requestCode) }
        try {
            check(received.await(24, TimeUnit.SECONDS)) { "Independent WDTT probe timed out" }
            return checkNotNull(report) { "Independent WDTT probe did not return a result" }
        } finally {
            runOnMainSync { host.finishActivity(requestCode) }
        }
    }

    private fun trustedFixture(encoded:String):SSLContext {
        require(encoded.length in 32..4096)
        val der=Base64.decode(encoded,Base64.DEFAULT)
        val certificate=der.inputStream().use {CertificateFactory.getInstance("X.509").generateCertificate(it)}
        val store=KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null,null)
            setCertificateEntry("owned-csqtt-target",certificate)
        }
        val trust=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {init(store)}
        return SSLContext.getInstance("TLS").apply {init(null,trust.trustManagers,null)}
    }

    private fun routeOwnedDns(config:JSONObject) {
        val route=config.getJSONObject("route")
        val existing=route.getJSONArray("rules")
        // The generated profile hijacks detected DNS by default. This exact
        // destination must cross the carrier so the server can prove receipt.
        val rules=JSONArray().put(JSONObject()
            .put("ip_cidr",JSONArray().put("192.0.2.53/32"))
            .put("network","udp").put("port",53).put("outbound",route.getString("final")))
        repeat(existing.length()){index->rules.put(existing.get(index))}
        route.put("rules",rules)
    }

    private fun configureOwnedResolver(config:JSONObject,transport:String) {
        val route=config.getJSONObject("route")
        val tag="owned-resolver"
        route.put("default_domain_resolver",tag)
        config.put("dns",JSONObject().put("final",tag).put("servers",JSONArray().put(JSONObject()
            .put("tag",tag).put("type",transport).put("server","192.0.2.53").put("server_port",53)
            .put("detour",route.getString("final")))))
    }

    private fun verifyOwnedDns(network:Network,address:InetAddress,timeoutMs:Int=5_000) {
        val id=ByteArray(2).also(SecureRandom()::nextBytes)
        val question=byteArrayOf(11)+"owned-csqtt".toByteArray(Charsets.US_ASCII)+
            byteArrayOf(4)+"test".toByteArray(Charsets.US_ASCII)+byteArrayOf(0,0,1,0,1)
        val query=id+byteArrayOf(1,0,0,1,0,0,0,0,0,0)+question
        val expected=id+byteArrayOf(0x81.toByte(),0x80.toByte(),0,1,0,1,0,0,0,0)+question+
            byteArrayOf(0xc0.toByte(),0x0c,0,1,0,1,0,0,0,0,0,4,192.toByte(),0,2,80)
        DatagramSocket().use {dns->
            network.bindSocket(dns)
            dns.connect(InetSocketAddress(address,53))
            dns.soTimeout=timeoutMs
            dns.send(DatagramPacket(query,query.size))
            val response=DatagramPacket(ByteArray(513),513)
            dns.receive(response)
            check(response.data.copyOf(response.length).contentEquals(expected))
        }
    }
}

class OwnedSwgBoundVkTimingInstrumentation : OwnedSwgTimingInstrumentation() {
    override val useBoundVkSession = true
}
