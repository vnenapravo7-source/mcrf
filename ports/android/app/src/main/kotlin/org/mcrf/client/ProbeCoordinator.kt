package org.mcrf.client

import android.content.Context
import android.content.Intent
import android.os.*
import android.system.Os
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

object ProbeCoordinator {
    private const val CATALOGUE_URL = "https://www.gstatic.com/generate_204"
    private val healthLock = Any()
    private var healthStore: HealthStore? = null
    private data class HealthTarget(val id: String, val host: String, val port: Int)
    private val healthPages = LinkedHashMap<Any, List<HealthTarget>>()
    private val healthScheduler = java.util.concurrent.ScheduledThreadPoolExecutor(1) { job ->
        Thread(job, "mcrf-health-beta").apply { isDaemon = true }
    }.apply { removeOnCancelPolicy = true }
    private var healthSchedule: java.util.concurrent.ScheduledFuture<*>? = null
    private var healthCancellation: HealthCancellation? = null
    private var healthCursor = 0L

    fun healthStore(context: Context): HealthStore = synchronized(healthLock) {
        healthStore ?: HealthStore(File(context.applicationContext.noBackupFilesDir, "health-beta.bin"),
            System::currentTimeMillis, SystemClock::elapsedRealtime).also { healthStore = it }
    }

    /** Typed local lifecycle events; never starts network or service work. */
    @JvmStatic fun ingestHealthEvent(context: Context, serverId: String, event: HealthEvent): Boolean {
        if (SafeModeStore(context).enabled()) return false
        val accepted = healthStore(context).ingest(serverId, event)
        if (accepted) presentationChanged()
        return accepted
    }

    fun setHealthEnabled(context: Context, enabled: Boolean): Boolean = synchronized(healthLock) {
        stopHealthWork()
        val saved = healthStore(context).setEnabled(enabled)
        if (saved && enabled) scheduleHealth(context.applicationContext)
        presentationChanged()
        saved
    }
    internal fun refreshHealthPolicy(context:Context)=synchronized(healthLock) {
        stopHealthWork()
        scheduleHealth(context.applicationContext)
    }

    /** Ownership belongs to a visible server page, not a VPN/background service. */
    internal fun watchHealth(context: Context, entries: List<ServerImport.Server>): AutoCloseable = synchronized(healthLock) {
        val owner = Any()
        healthPages[owner] = entries.asSequence().filter {
            it.configuration == null && it.carrier == null && it.endpoint == null &&
                it.protocol in setOf("vless", "vmess", "trojan", "shadowsocks", "socks", "http", "https", "anytls", "naive", "ssh") &&
                it.host.length in 1..253 && it.host.matches(Regex("[A-Za-z0-9._:-]+")) && it.port in 1..65535
        }.take(HealthSettings.MAX_SERVERS).map { HealthTarget(it.id, it.host, it.port) }.toList()
        scheduleHealth(context.applicationContext)
        AutoCloseable {
            synchronized(healthLock) {
                healthPages.remove(owner)
                // An in-flight sample may belong to the page being detached.
                healthCancellation?.cancel()
                if (healthPages.isEmpty()) stopHealthWork()
            }
        }
    }

    private fun stopHealthWork() {
        healthCancellation?.cancel(); healthCancellation = null
        healthSchedule?.cancel(true); healthSchedule = null
    }

    private fun scheduleHealth(context: Context) {
        if (SafeModeStore(context).enabled()) return
        if (healthSchedule != null || healthPages.isEmpty() || !healthStore(context).settings().enabled) return
        healthSchedule = healthScheduler.scheduleWithFixedDelay({
            val cancellation = HealthCancellation()
            val target = synchronized(healthLock) {
                val targets = healthPages.values.lastOrNull().orEmpty()
                if (targets.isEmpty()) null else {
                    healthCancellation = cancellation
                    targets[(healthCursor++ % targets.size).toInt()]
                }
            } ?: return@scheduleWithFixedDelay
            try {
                cancellation.check()
                if(SafeModeStore(context).enabled())return@scheduleWithFixedDelay
                val network = DirectAccessCheck.physical(context) ?: return@scheduleWithFixedDelay
                val store = healthStore(context)
                val manager = context.getSystemService(android.net.ConnectivityManager::class.java)
                val caps = manager.getNetworkCapabilities(network)
                // Portal/offline evidence must never become a negative server-health sample.
                if (caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL) == true ||
                    CaptivePortalMonitor.blocksAutomatic(context)) return@scheduleWithFixedDelay
                val kind = when {
                    caps?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) == true -> HealthNetwork.WIFI
                    caps?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) == true -> HealthNetwork.CELLULAR
                    else -> HealthNetwork.OTHER
                }
                val saved = ProtocolHealthCheck.measureHealth(store, target.id, kind, cancellation) {
                    val result = ProbeService.sampleHealth(context, target.host, target.port, network, cancellation)
                    if (DirectAccessCheck.physical(context)?.networkHandle != network.networkHandle)
                        throw java.util.concurrent.CancellationException("HEALTH_NETWORK_CHANGED")
                    if (CaptivePortalMonitor.blocksAutomatic(context) || manager.getNetworkCapabilities(network)
                            ?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL) == true)
                        throw java.util.concurrent.CancellationException("HEALTH_NETWORK_UNVALIDATED")
                    result
                }
                if (saved) presentationChanged()
            } catch (_: Exception) {
                // No raw endpoint/errors enter logs or history. Skipped/cancelled work is not loss.
            } finally {
                cancellation.cancel()
                synchronized(healthLock) { if (healthCancellation === cancellation) healthCancellation = null }
            }
        }, 0, HealthSettings.INTERVAL_MS, TimeUnit.MILLISECONDS)
    }

    private val cancellation = java.util.concurrent.atomic.AtomicLong()
    private val explicitCancellation = java.util.concurrent.atomic.AtomicLong()
    private val startLock = Any()
    private val measureLock = Any()
    private val timedCatalogueWorker = Executors.newSingleThreadExecutor { work ->
        Thread(work, "mcrf-catalogue-deadline").apply { isDaemon = true }
    }
    @Volatile private var runtimeOwner:McrfVpnService?=null
    @Volatile private var runtimeProbeSubmitted=false
    private val observers=java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()
    fun observe(observer: () -> Unit) {observers.add(observer)}
    fun unobserve(observer: () -> Unit) {observers.remove(observer)}
    private fun changed() = presentationChanged()
    internal fun presentationChanged() {observers.forEach {observer->try{observer()}catch(_:Exception){/* Detached presentation observer is not a probe failure. */}}}
    fun cancellationToken() = cancellation.get()
    @Volatile var progress = ""
        private set
    @Volatile var measurements: ProbeProgress? = null
        private set
    @Volatile var diagnostic=""
        private set
    @Volatile var nativeDiagnostic=""
        private set
    @Volatile var providerStage=""
        private set
    fun cancel(context: Context) = synchronized(startLock) {
        synchronized(healthLock) { healthCancellation?.cancel() }
        explicitCancellation.incrementAndGet();cancellation.incrementAndGet(); context.stopService(Intent(context, ProbeService::class.java)); Unit
    }
    /** At most one temporary helper at a time. Its native probe has actually
     * quiesced before close. Selection later starts and probes a NEW ingress;
     * these ranking-only bindings never admit that replacement process. */
    internal fun measureSteerCandidatesRuntime(context:McrfVpnService,entries:List<ServerImport.Server>,state:JSONObject,
        testUrl:String,cancelled:()->Boolean):SteerProbeDelays = synchronized(measureLock) {
        val token=context.runtimeSteerProbeToken()?:error("STEER_PROBE_RUNTIME_OWNER")
        measureSteerCandidates(context,entries,state,{cancelled()||context.runtimeSteerProbeToken()!=token}) {nodes,retired->
            measureSteerRuntime(context,nodes,testUrl,retired) as SteerProbeDelays
        }
    }
    private fun measureSteerCandidates(context:Context,entries:List<ServerImport.Server>,state:JSONObject,
        cancelled:()->Boolean,window:CatalogueProbeWindow?=null,measureNative:(List<ServerImport.Server>,()->Boolean)->SteerProbeDelays):SteerProbeDelays {
        require(entries.isNotEmpty()&&entries.size<=256&&entries.map {it.id}.toSet().size==entries.size&&entries.all {SteerAutomaticPool.compatible(it)})
        val cancelToken=explicitCancellation.get()
        val network=DirectAccessCheck.physical(context)?.networkHandle?:error("STEER_PROBE_PHYSICAL_NETWORK")
        val installed=EngineUpdatePrimary.installation(context,"steer")
        val sha=ClientPrimaryWorkerWire.hashFile(File(installed.sourceDir))
        fun retired()=cancelled()||explicitCancellation.get()!=cancelToken||DirectAccessCheck.physical(context)?.networkHandle!=network||CaptivePortalMonitor.blocksAutomatic(context)
        fun checkOwner(){check(!retired()) {"STEER_ASSISTED_PROBE_RETIRED"}}
        val values=LinkedHashMap<String,Long>();val times=LinkedHashMap<String,Long>()
        val bindings=LinkedHashMap<String,AssistedSteerProbeBinding>()
        fun append(result:SteerProbeDelays){
            checkOwner();require(result.moduleSha==sha&&result.networkHandle==network){"STEER_ASSISTED_PROBE_ORIGIN"}
            require(values.keys.intersect(result.keys).isEmpty())
            values.putAll(result);times.putAll(result.completedAt)
        }
        val lease=EngineUpdateGate.acquireUsage(context)?:error("Заверши установку движка перед замером.")
        try {
            checkOwner()
            val native=entries.filterNot(CompactProtocolPolicy::eligible)
            if(native.isNotEmpty())append(measureNative(native,::retired))
            for(entry in entries.filter(CompactProtocolPolicy::eligible)) {
                checkOwner()
                try {
                    window?.started(entry.id)
                    val helper=CompactProtocolSession.start(context,entry,state,network,java.util.function.BooleanSupplier(::retired))
                    try {
                        val result=measureNative(listOf(helper.effective),::retired)
                        helper.requireAlive(DirectAccessCheck.physical(context)?.networkHandle)
                        helper.requireHealthy(result.getValue(entry.id)>=0)
                        append(result);bindings[entry.id]=helper.binding
                    }finally{OptionalCoreRetirement.drain(helper)}
                }catch(error:Exception){
                    checkOwner()
                    if(!PrimaryFallbackPolicy.canRetryFailure(error))throw error
                    values[entry.id]=-1;times[entry.id]=SystemClock.elapsedRealtime()
                    window?.record(entry.id,-1)
                    ClientEvents.record(context,"Замер Steer","${entry.name}: ${error.message.orEmpty()}")
                }
            }
            checkOwner()
            require(ClientPrimaryWorkerWire.hashFile(File(EngineUpdatePrimary.installation(context,"steer").sourceDir))==sha){"STEER_ASSISTED_MODULE_CHANGED"}
            return SteerProbeDelays(values,times,sha,network,bindings).also {SteerProbeCache.publish(installed.sourceDir,sha,network,entries,it)}
        }finally{OptionalCoreRetirement.drain(lease)}
    }
    /** Wait for the other process's actual child/core cleanup before an ordinary TUN can capture its UID. */
    fun awaitQuiescent(context: Context) {
        requestQuiescence(context).invoke()
    }

    /** A confirmed import retires the entire catalogue measurement, including between backend stages. */
    internal fun requestImportQuiescence(context:Context):()->Unit = synchronized(startLock) {
        synchronized(healthLock) { healthCancellation?.cancel() }
        explicitCancellation.incrementAndGet()
        requestQuiescence(context)
    }

    /** The caller may bind its idle worker while the probe retires. */
    internal fun requestQuiescence(context:Context):()->Unit = requestQuiescence(context, invalidate = true)

    private fun requestQuiescence(context: Context, invalidate: Boolean): () -> Unit {
        check(Looper.myLooper()!=Looper.getMainLooper()) { "Ожидание замера не должно блокировать интерфейс." }
        val closed=CountDownLatch(1)
        val receiver=object:ResultReceiver(Handler(Looper.getMainLooper())) {
            override fun onReceiveResult(resultCode:Int,resultData:Bundle?) {if(resultCode==0)closed.countDown()}
        }
        synchronized(startLock) {
            if(invalidate)cancellation.incrementAndGet()
            context.startService(Intent(context,ProbeService::class.java).setAction(ProbeService.QUIESCE).putExtra("result",receiver))
        }
        val deadline=SystemClock.elapsedRealtime()+TimeUnit.SECONDS.toMillis(20)
        return {
            check(closed.await((deadline-SystemClock.elapsedRealtime()).coerceAtLeast(0),TimeUnit.MILLISECONDS)) {
                "Замер ещё останавливается. Повторите подключение после его завершения."
            }
        }
    }
    /** The visible catalogue uses the same HTTPS endpoint for both independent paths. */
    internal fun measureCatalogue(context: Context, entries: List<ServerImport.Server>, expectedCancellation: Long,
                                  deadline: PingDeadline = PingDeadline.ENGINE): CatalogueProbe.Result {
        val millis = deadline.millis ?: return measureCatalogueCore(context, entries, expectedCancellation, null)
        require(entries.isNotEmpty() && entries.size <= 256) { "За один замер допускается от 1 до 256 серверов." }
        ensureCurrent(expectedCancellation)
        val window = CatalogueProbeWindow(entries.mapTo(linkedSetOf()) { it.id }, millis, SystemClock::elapsedRealtime)
        window.primary = ClientPrimarySelection.selected(context)
        val task = timedCatalogueWorker.submit<CatalogueProbe.Result> {
            measureCatalogueCore(context, entries, expectedCancellation, window)
        }
        fun partial(): CatalogueProbe.Result {
            ensureCurrent(expectedCancellation)
            return CatalogueProbe.Result(window.finish())
        }
        try {
            while (true) {
                ensureCurrent(expectedCancellation)
                try {
                    return task.get(minOf(100L, window.remainingMillis()), TimeUnit.MILLISECONDS)
                } catch (_: TimeoutException) {
                    if (window.remainingMillis() == 0L) return partial()
                }
            }
        } catch (error: ExecutionException) {
            val cause = error.cause
            if (cause is CatalogueProbeWindow.Expired) return partial()
            throw (cause ?: error)
        } finally {
            // A stopped probe releases its own service and native leases through the existing cleanup.
            if (!task.isDone) task.cancel(true)
        }
    }

    private fun measureCatalogueCore(context: Context, entries: List<ServerImport.Server>,
                                     expectedCancellation: Long, window: CatalogueProbeWindow?): CatalogueProbe.Result =
        synchronized(measureLock) {
            ensureCurrent(expectedCancellation)
            window?.checkOpen()
            require(entries.size <= 256) { "За один замер допускается до 256 серверов." }
            val primary = ClientPrimarySelection.selected(context)
            check(window == null || window.primary == primary) { "PROBE_CATALOGUE_PRIMARY_CHANGED" }
            CatalogueProbe.measure(entries) { batch ->
                ensureCurrent(expectedCancellation)
                window?.checkOpen()
                check(ClientPrimarySelection.selected(context) == primary) { "PROBE_CATALOGUE_PRIMARY_CHANGED" }
                try {
                    measureOwned(context, batch, OwnedUiProbeTarget.url ?: CATALOGUE_URL, expectedCancellation, false, 1, window,interactiveCarriers=true)
                        .also { delays -> if(window!=null)delays.forEach(window::record) }
                } catch (error: Exception) {
                    ensureCurrent(expectedCancellation)
                    window?.checkOpen()
                    throw error
                }
            }.also { ensureCurrent(expectedCancellation);window?.checkOpen() }
        }

    /** Caller uses the client worker; the probe core itself lives in a separate Android process. */
    @JvmOverloads fun measure(context: Context, entries: List<ServerImport.Server>, testUrl: String = CATALOGUE_URL, expectedCancellation: Long = cancellationToken(), providerDiagnostic:Boolean=false,providerVersion:Int=1): Map<String, Long> =
        measureOwned(context, entries, testUrl, expectedCancellation, providerDiagnostic, providerVersion, null)

    private fun measureOwned(context: Context, entries: List<ServerImport.Server>, testUrl: String, expectedCancellation: Long,
                             providerDiagnostic: Boolean, providerVersion: Int, window: CatalogueProbeWindow?,interactiveCarriers:Boolean=false): Map<String, Long> = synchronized(measureLock) {
        window?.checkOpen()
        require(entries.size <= 256) { "За один замер допускается до 256 серверов." }
        if(!providerDiagnostic&&ClientPrimarySelection.selected(context)=="steer"&&entries.any(CompactProtocolPolicy::eligible)){
            val stopped=explicitCancellation.get()
            ensureCurrent(expectedCancellation)
            require(providerVersion==1)
            val independent=ProbePlan.usesIndependentCarriers(java.net.URI(testUrl).scheme,false)
            val (carriers,primary)=entries.partition {independent&&ProbePlan.independentCarrier(it.carrier)}
            val routing=RoutingStore(context);routing.load()
            val native=measureSteerCandidates(context,primary,routing.snapshot(),{
                ClientPrimarySelection.selected(context)!="steer" || window?.remainingMillis()==0L
            },window) {nodes,retired->
                check(!retired()) {"STEER_ASSISTED_PROBE_RETIRED"}
                try {measureInternal(context,nodes,testUrl,cancellationToken(),false,1,null,window) as SteerProbeDelays}
                catch(error:Exception){awaitProbeRetirement(context);throw error}
            }
            if(carriers.isEmpty())return@synchronized native
            val nextToken=cancellationToken()
            if(explicitCancellation.get()!=stopped)throw java.util.concurrent.CancellationException("Замер отменён. Предыдущие результаты сохранены.")
            SteerCatalogueProbeDelays(native,measureInternal(context,carriers,testUrl,nextToken,false,1,null,window,interactiveCarriers))
        }else measureInternal(context,entries,testUrl,expectedCancellation,providerDiagnostic,providerVersion,null,window,interactiveCarriers)
    }
    private fun ensureCurrent(expectedCancellation:Long) {
        if(cancellation.get()!=expectedCancellation)throw java.util.concurrent.CancellationException("Замер отменён. Предыдущие результаты сохранены.")
    }
    private fun awaitProbeRetirement(context:Context){
        var interrupted=Thread.interrupted()
        try {
            while(true){
                // This caller already owns measureLock; waiting for its own
                // service to finish must not invalidate the rest of its batch.
                try{requestQuiescence(context, invalidate = false).invoke();return}
                catch(error:Exception){if(error is InterruptedException||Thread.interrupted())interrupted=true}
                try{Thread.sleep(250)}catch(_:InterruptedException){interrupted=true}
            }
        }finally{if(interrupted)Thread.currentThread().interrupt()}
    }
    /** The service's explicit runtime scope can measure while retaining its
     * own TUN. UI callers still cannot probe during a startup/cleanup. */
    internal fun measureSteerRuntime(context:McrfVpnService,entries:List<ServerImport.Server>,testUrl:String,cancelled:()->Boolean):Map<String,Long> = synchronized(measureLock) {
        val ownerToken=context.runtimeSteerProbeToken()
        check(runtimeOwner==null&&ownerToken!=null) {"STEER_PROBE_RUNTIME_OWNER"}
        runtimeOwner=context;runtimeProbeSubmitted=false
        try {measureInternal(context,entries,testUrl,cancellationToken(),false,1,runtimeCancelled = {
            cancelled()||context.runtimeSteerProbeToken()!=ownerToken
        })}
        finally {
            try {
                if(runtimeProbeSubmitted)awaitProbeRetirement(context)
            }finally{runtimeOwner=null;runtimeProbeSubmitted=false}
        }
    }
    internal fun cancelRuntime(context:McrfVpnService) {if(runtimeOwner===context)cancel(context)}
    private fun measureInternal(context:Context,entries:List<ServerImport.Server>,testUrl:String,expectedCancellation:Long,
        providerDiagnostic:Boolean,providerVersion:Int,runtimeCancelled:(()->Boolean)?,window:CatalogueProbeWindow?=null,interactiveCarriers:Boolean=false):Map<String,Long> = synchronized(measureLock) {
        providerStage=""
        fun ensureNotCancelled() {
            ensureCurrent(expectedCancellation)
            window?.checkOpen()
            require(!CaptivePortalMonitor.blocksAutomatic(context)) {"Сначала подтвердите доступ в интернет или выполните вход в сеть. Результаты серверов сохранены."}
            if(runtimeCancelled!=null) {
                check(context is McrfVpnService&&runtimeOwner===context&&!runtimeCancelled()) {"STEER_PROBE_RUNTIME_RETIRED"}
            }else require(!McrfVpnService.cleanupPending()&&McrfVpnService.status!="Подключение…"&&!McrfVpnService.status.startsWith("Переключаем движок")) {"Дождитесь завершения подключения или остановки перед замером серверов."}
        }
        ensureNotCancelled()
        require(!EngineUpdates.installationPending(context)&&!EngineUpdateScripts.mutationPending()){"Завершите обновление движка перед замером серверов."}
        require(entries.isNotEmpty()) { "Нет серверов для замера." }
        require(providerDiagnostic||providerVersion==1)
        if(providerDiagnostic){ClientOpenFluxProviderGate.requireApproved(entries);ClientOpenFluxProviderGate.verify(context,providerVersion)}
        require(entries.size <= 256) { "За один замер допускается до 256 серверов." }
        val independent=runtimeCancelled==null&&ProbePlan.usesIndependentCarriers(java.net.URI(testUrl).scheme,providerDiagnostic)
        val (independentCarriers,primaryEntries)=entries.partition {independent&&ProbePlan.independentCarrier(it.carrier)}
        val standaloneCarrier=primaryEntries.isEmpty()
        require(standaloneCarrier||providerDiagnostic||ClientPrimarySelection.selected(context)!=ClientXrayPrimaryIdentity.KIND) {
            "Изолированные замеры основным Xray пока недоступны."
        }
        val steer=!standaloneCarrier&&ProbeBackendScope.usesSteer(ClientPrimarySelection.selected(context),
            runtimeCancelled!=null&&runtimeOwner===context,providerDiagnostic)
        val steerModule=if(steer)EngineUpdatePrimary.installation(context,"steer")else null
        val steerSha=steerModule?.let {ClientPrimaryWorkerWire.hashFile(File(it.sourceDir))}
        val steerNetwork=if(steer)DirectAccessCheck.physical(context)?.networkHandle
            ?:throw IllegalArgumentException("Нет физической сети для проверки Steer.")else 0L
        val steerContract = if (steer) ClientPrimarySelection.steerContract(context) else null
        if(steer)require(steerContract?.independentProbe == true) {
            "Установленный Steer не заявляет независимую проверку HTTPS. Нужен совместимый модуль Steer; замер через sing-box вместо него не запускается."
        }
        val steerIds=if(steer)primaryEntries.mapTo(linkedSetOf()) {it.id}else emptySet<String>()
        val steerProfiles=if(steer)JSONArray(primaryEntries.map(SteerProbePlan::request))else null
        require(entries.all { it.configuration == null && (!it.needsEngine() || it.carrier != null) }) { "Отдельные JSON-профили не входят в групповой замер." }
        require(entries.none { it.carrier != null } || !McrfVpnService.ownsSystemTunnel() || McrfVpnService.nativeVpnExclusion) {
            "Для замера дополнительных движков отключи обычный VPN MCRF: иначе проверка пройдёт через его выход, а не текущую сеть."
        }
        val carriers = JSONArray()
        entries.filter {it.carrier!=null}.forEach {entry->
            carriers.put(JSONObject().put("id",entry.id).put("tag",ServerImport.tag(entry)).put("profile",entry.carrier))
        }
        val request=JSONObject().put("carriers",carriers).put("url",testUrl)
            .put("interactiveCarriers",interactiveCarriers&&runtimeCancelled==null&&!providerDiagnostic)
            .put("servers",JSONArray(entries.map {JSONObject().put("id",it.id).put("tag",ServerImport.tag(it))}))
        if(!standaloneCarrier&&!steer) {
            val bridges = primaryEntries.map { entry -> if (entry.carrier == null) entry else {
                ServerImport.Server(entry.original,entry.name,"socks","127.0.0.1",1,
                    JSONObject().put("type","socks").put("version","5").put("server","127.0.0.1").put("server_port",1),null,null)
            } }
            val port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
            val generated = ServerImport.build(bridges, "", true, 60, 50, "Cloudflare")
            val outputs = generated.getJSONArray("outbounds")
            repeat(outputs.length()) { i -> val node = outputs.getJSONObject(i)
                if (node.optString("type") == "urltest") { node.put("type", "selector"); listOf("url", "interval", "tolerance").forEach(node::remove) }
            }
            val config = ProfileConfig.build(generated.toString(), false, port).apply { put("inbounds", JSONArray()) }
            val extraSettings=OptionalCoreStore(context).load()
            val tuningSettings=CoreTuningStore(context).load()
            val extraKinds=OptionalCoreProbe.needed(config,extraSettings)
            require(extraKinds.isEmpty()||!McrfVpnService.ownsSystemTunnel()||McrfVpnService.nativeVpnExclusion) {
                "Для замера дополнительных ядер отключите обычный VPN MCRF: проверка должна пройти через выбранный сервер, а не через активное VPN-подключение."
            }
            request.put("config",config).put("extraSettings",extraSettings.json()).put("transportSettings",tuningSettings.json())
        }
        if(standaloneCarrier)request.put("backend","carrier")
        if(!standaloneCarrier)request.put("protectSockets",McrfVpnService.ownsSystemTunnel())
        if(steer)request.put("backend","steer").put("steerProfiles",steerProfiles).put("moduleSha256",steerSha)
            .put("networkHandle",steerNetwork)
        if(providerDiagnostic)request.put("providerDiagnostic",true).put("providerDiagnosticVersion",providerVersion).put("providerDiagnosticOriginalSha",ClientOpenFluxProviderGate.APPROVED_ORIGINAL_SHA)
        val file = File(context.cacheDir, "mcrf-probe-input-${UUID.randomUUID()}.json")
        if (window != null) request.put("expiresAt", window.expiresAt)
        val requestBytes=request.toString().toByteArray(Charsets.UTF_8)
        require(requestBytes.size<=ServerImport.MAX_BYTES) {"Запрос проверки серверов больше 4 МБ."}
        check(file.createNewFile()); Os.chmod(file.absolutePath, 0x180); file.writeBytes(requestBytes)
        val latch = CountDownLatch(1); var result: Map<String, Long>? = null; var failure: String? = null
        var steerTimes:Map<String,Long>?=null
        var progressRejected=false
        var submitted=false
        var terminalReply=false
        val replies=ProbeReplyWindow()
        fun receive(code:Int,data:Bundle?) {
                if(progressRejected)return
                if(code!=2)terminalReply=true
                if (cancellation.get() != expectedCancellation) {
                    if(code!=2){failure="Замер отменён. Предыдущие результаты сохранены.";replies.close();latch.countDown()}
                    return
                }
                if(code==2) {
                    if(window?.remainingMillis()==0L)return
                    val id=data?.getString("id")
                    if (id != null && data.getBoolean("started")) {
                        window?.started(id)
                        return
                    }
                    if(id!=null && data.containsKey("delay")) {
                        val delay=data.getLong("delay")
                        try {measurements=measurements?.record(id,delay)}
                        catch(_:IllegalArgumentException){
                            progressRejected=true
                            failure="Некорректный результат замера. Предыдущие результаты сохранены."
                            replies.close();latch.countDown();return
                        }
                        window?.record(id,delay)
                        progress=measurements?.label().orEmpty()
                        changed()
                    }
                    return
                }
                if(BuildConfig.DEBUG)providerStage=data?.getString("providerStage","").orEmpty()
                if (code == 0 && data != null) {
                    if(steer&&(data.getString("backend")!="steer"||data.getString("moduleSha256")!=steerSha||data.getLong("networkHandle")!=steerNetwork)) {
                        failure="Не совпало происхождение результата Steer.";replies.close();latch.countDown();return
                    }
                    if(steer) {
                        val times=data.getBundle("completedAt")
                        if(times==null||times.keySet()!=steerIds||times.keySet().any {times.get(it) !is Long||times.getLong(it) !in 0..SystemClock.elapsedRealtime()}) {
                            failure="Некорректное время проверки Steer.";replies.close();latch.countDown();return
                        }
                        steerTimes=times.keySet().associateWith {times.getLong(it)}
                    }
                    diagnostic=data.getString("diagnostic","");nativeDiagnostic=data.getString("nativeStage","");val values = data.getBundle("delays") ?: Bundle(); result = values.keySet().associateWith { values.getLong(it, -1) }
                }
                else failure = data?.getString("error") ?: "Не удалось выполнить замер."
                replies.close()
                latch.countDown()
        }
        // Timed events share a serialized reply gate. Do not lose starts behind UI work.
        val receiver = object : ResultReceiver(if (window == null) Handler(Looper.getMainLooper()) else null) {
            override fun onReceiveResult(code:Int,data:Bundle?){replies.deliver {receive(code,data)}}
        }
        try {
            synchronized(startLock) {
                ensureNotCancelled()
                measurements=ProbeProgress(entries.map { it.id }.toSet())
                progress=measurements!!.label()
                diagnostic=""
                nativeDiagnostic=""
                providerStage=""
                ServerCountryLookup.yieldToCatalogueProbe()
                changed()
                if(runtimeOwner===context)runtimeProbeSubmitted=true
                context.startForegroundService(Intent(context, ProbeService::class.java).putExtra("input", file.absolutePath).putExtra("result", receiver))
                submitted=true
            }
            val legacyCarriers=primaryEntries.count {it.carrier!=null}
            val primaryBudget=if(steer)ProbeConcurrency.steerBudgetMillis(primaryEntries.size, requireNotNull(steerContract).parallelProbe) else
                ProbeConcurrency.budgetMillis(primaryEntries.size-legacyCarriers)+legacyCarriers*90_000L
            val timeout=30_000L+primaryBudget+ProbeConcurrency.carrierBudgetMillis(independentCarriers.size)
            val deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(timeout)
            while(!latch.await(minOf(200L,window?.remainingMillis() ?: 200L),TimeUnit.MILLISECONDS)) {
                ensureNotCancelled()
                require(System.nanoTime()<deadline) {"Время замера истекло."}
            }
            ensureNotCancelled()
            require(failure == null) { failure.orEmpty() }
            require(result?.keys == measurements?.ids) { "Получен неполный результат замера. Предыдущие результаты сохранены." }
            require(result?.values?.all {it>=-1}==true) {"Некорректная задержка замера. Предыдущие результаты сохранены."}
            val completed=result?:throw IllegalArgumentException("Не получен результат замера.")
            if(steer) {
                require(DirectAccessCheck.physical(context)?.networkHandle==steerNetwork&&
                    ClientPrimaryWorkerWire.hashFile(File(requireNotNull(steerModule).sourceDir))==steerSha) {"Во время проверки Steer изменились сеть или модуль. Результат не применён."}
                val native=SteerProbeDelays(completed.filterKeys {it in steerIds},requireNotNull(steerTimes),requireNotNull(steerSha),steerNetwork)
                SteerProbeCache.publish(steerModule.sourceDir,requireNotNull(steerSha),steerNetwork,primaryEntries,native)
                return if(independentCarriers.isEmpty())native else SteerCatalogueProbeDelays(native,completed.filterKeys {it !in steerIds})
            }
            return completed
        } finally {
            replies.close()
            if(submitted&&!terminalReply)context.stopService(Intent(context, ProbeService::class.java))
            progress=""
            measurements=null
            changed()
            file.delete()
        }
    }
}
