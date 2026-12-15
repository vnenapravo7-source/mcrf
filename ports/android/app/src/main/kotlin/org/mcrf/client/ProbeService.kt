package org.mcrf.client

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.*
import org.json.JSONObject
import org.mcrf.engine.spi.v1.Engine
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import android.app.Notification as AndroidNotification

class ProbeService : ClientPrimaryHostPlatform() {
    private val worker = Executors.newSingleThreadExecutor()
    private val probes = Executors.newFixedThreadPool(ProbeConcurrency.ORDINARY)
    private val diagnosticDeadlines = Executors.newSingleThreadScheduledExecutor()
    @Volatile private var cancelled = false
    @Volatile private var core: ClientPrimaryWorker? = null
    private val steerWorkers = java.util.concurrent.ConcurrentHashMap.newKeySet<ClientPrimaryWorker>()
    private val generation = AtomicLong(System.nanoTime().coerceAtLeast(1))
    private val running = AtomicBoolean(false)
    @Volatile private var comparisonNetwork: Long? = null
    private val completionLock = Any()
    private var destroyed = false
    private var completionCallback: (() -> Unit)? = null

    private fun comparisonRetired(): Boolean {
        val network = comparisonNetwork ?: return false
        val manager = getSystemService(android.net.ConnectivityManager::class.java)
        return ClientPrimarySelection.selected(this) != "singbox" || DirectAccessCheck.physical(this)?.networkHandle != network ||
            McrfVpnService.hasActiveSession() || McrfVpnService.cleanupPending() || manager.allNetworks.any {
                manager.getNetworkCapabilities(it)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) == true
            }
    }

    private fun cancelProbe() {
        cancelled = true
        // Nonblocking: wakes blocking health/start calls; the worker thread awaits death.
        core?.requestStop()
        steerWorkers.forEach { it.requestStop() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) { stopSelf(startId); return START_NOT_STICKY }
        @Suppress("DEPRECATION") val receiver = intent.getParcelableExtra<ResultReceiver>("result")
        if (intent.action == QUIESCE) {
            lifetime.quiesce { cleaned, values ->
                try { receiver?.send(if (cleaned) 0 else 1, Bundle().apply {
                    putBundle("delays", Bundle().apply { values.forEach { (id, delay) -> putLong(id, delay) } })
                }) } finally { if (!running.get()) stopSelf(startId) }
            }
            return START_NOT_STICKY
        }
        if (cancelled) {
            receiver?.send(1, Bundle().apply { putString("error", "Предыдущий замер ещё останавливается.") })
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val run = lifetime.begin { cancelProbe() }
        if (run == null) {
            receiver?.send(1, Bundle().apply { putString("error", "Предыдущий замер ещё выполняется или останавливается.") })
            return START_NOT_STICKY
        }
        running.set(true)
        if (EngineUpdates.installationPending(this) || EngineUpdateScripts.mutationPending()) {
            running.set(false)
            lifetime.finish(run, true, emptyMap())
            receiver?.send(1, Bundle().apply { putString("error", "Завершите установку движка перед замером серверов.") })
            stopSelf(startId); return START_NOT_STICKY
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("probe", "Замеры серверов", NotificationManager.IMPORTANCE_LOW))
        val notification = AndroidNotification.Builder(this, "probe").setSmallIcon(R.drawable.status_icon)
            .setContentTitle("MCRF · замер серверов").setContentText("Активное соединение не переключается").setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(21, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(21, notification)
        val input = intent.getStringExtra("input")
        val comparisonId = intent.getStringExtra("transportComparisonRun")
        val comparisonDeadline = intent.getLongExtra("transportComparisonDeadline", 0)
        // Bound only this accepted run; never cancel a different service owner's probe.
        val comparisonTimer = if (comparisonId != null) diagnosticDeadlines.schedule({ cancelProbe() },
            (comparisonDeadline - SystemClock.elapsedRealtime()).coerceIn(1, 25_000), TimeUnit.MILLISECONDS) else null
        val comparisonPathWatcher = if (comparisonId != null) diagnosticDeadlines.scheduleWithFixedDelay({
            try { if (comparisonRetired()) cancelProbe() } catch (_: Exception) { cancelProbe() }
        }, 0, 100, TimeUnit.MILLISECONDS) else null
        worker.execute {
            var optionalProbe: OptionalCoreProbe.Session? = null
            var transport: NativeCarrier? = null
            var engineUsage: EngineUpdateGate.Usage? = null
            var results: ClientPrimaryProbeResults? = null
            val diagnostic = AtomicReference("")
            val singBoxFailures = java.util.concurrent.ConcurrentHashMap<String, Int>()
            val singBoxWorkerFailures = java.util.concurrent.ConcurrentHashMap<String, Int>()
            val singBoxRejectedProfiles = java.util.concurrent.ConcurrentHashMap<String, Int>()
            var nativeStage = ""
            var completionCode = 1
            var errorText = "Не удалось проверить серверы. Сохранённые подключения не изменены."
            var failureDetail = ""
            var phase = "Чтение запроса на замер"
            var cleanupComplete = false
            var providerDiagnostic=false
            var providerVersion=1
            val providerStage=AtomicReference("")
            val completedAt=java.util.concurrent.ConcurrentHashMap<String,Long>()
            var steerIds: Set<String> = emptySet()
            var backend="singbox";var moduleSha="";var probeNetwork=0L
            try {
                val file = File(input ?: throw IOException("PROBE_INPUT"))
                require(file.canonicalFile.parentFile == cacheDir.canonicalFile &&
                    file.name.matches(Regex("mcrf-probe-input-[0-9a-f-]{36}\\.json"))) { "PROBE_INPUT_PATH" }
                val request = file.inputStream().use { JSONObject(String(ImportIO.read(it), Charsets.UTF_8)) }
                if (comparisonId != null) {
                    require(comparisonId.matches(Regex("[0-9a-f-]{36}")) && request.getString("transportComparisonRun") == comparisonId &&
                        request.getLong("transportComparisonDeadline") == comparisonDeadline &&
                        SystemClock.elapsedRealtime() < comparisonDeadline && request.getJSONArray("servers").length() == 1 &&
                        request.getJSONArray("carriers").length() == 0 && !request.optBoolean("providerDiagnostic") &&
                        request.optString("backend", "singbox") == "singbox" && request.getString("url") == TransportComparisonPlan.ENDPOINT) { "TRANSPORT_COMPARISON_REQUEST" }
                    comparisonNetwork = request.getLong("transportComparisonNetwork")
                    require(transportComparisonIdentity(this) == request.getString("transportComparisonIdentity")) { "TRANSPORT_COMPARISON_IDENTITY" }
                    ensureActive()
                }
                val array = request.getJSONArray("servers")
                require(array.length() in 1..256) { "PROBE_SERVER_COUNT" }
                val servers = (0 until array.length()).map {
                    val item = array.getJSONObject(it)
                    item.getString("id") to item.getString("tag").also { tag -> require(tag.isNotEmpty() && tag.length <= 8192) }
                }
                val expiresAt = request.optLong("expiresAt", Long.MAX_VALUE)
                fun started(id: String) {
                    ensureActive()
                    if (expiresAt == Long.MAX_VALUE) return
                    if (SystemClock.elapsedRealtime() >= expiresAt) {
                        cancelProbe()
                        throw CancellationException("PROBE_WINDOW_EXPIRED")
                    }
                    receiver?.send(2, Bundle().apply { putString("id", id); putBoolean("started", true) })
                }
                val ledger = ClientPrimaryProbeResults(servers.map { it.first }) { count, id, delay ->
                    completedAt[id]=SystemClock.elapsedRealtime()
                    receiver?.send(2, Bundle().apply { putInt("completed", count); putString("id", id); putLong("delay", delay) })
                }
                results = ledger
                val extras = request.optJSONArray("carriers") ?: org.json.JSONArray()
                require(extras.length() <= servers.size) { "PROBE_CARRIER_COUNT" }
                val carriers = (0 until extras.length()).map { extras.getJSONObject(it) }.associateBy { it.getString("id") }
                require(carriers.size == extras.length() && carriers.all { (id, item) -> servers.contains(id to item.getString("tag")) }) {
                    "PROBE_CARRIER_IDS"
                }
                providerDiagnostic=request.optBoolean("providerDiagnostic",false)
                providerVersion=request.optInt("providerDiagnosticVersion",1)
                require(providerDiagnostic||providerVersion==1)
                if(providerDiagnostic){
                    require(BuildConfig.DEBUG&&servers.size==1&&carriers.size==1&&
                        request.getString("providerDiagnosticOriginalSha")==ClientOpenFluxProviderGate.APPROVED_ORIGINAL_SHA&&
                        carriers.values.single().getJSONObject("profile").getString("type")=="openflux")
                    ClientOpenFluxProviderGate.verify(this,providerVersion)
                    providerStage.set(JSONObject().put("state","not_reported").toString())
                }
                val url = request.optString("url", "https://www.gstatic.com/generate_204")
                val scheme=java.net.URI(url).scheme
                require(url.length <= 8192 && scheme in setOf("https", "http")) { "PROBE_URL" }
                phase = "Проверка модулей для замера"
                engineUsage = EngineUpdateGate.acquireUsage(this) ?: throw IOException("PROBE_MODULE_UPDATE")
                ensureActive()
                backend=request.optString("backend","singbox")
                require(backend in setOf("singbox","steer","carrier")) {"PROBE_BACKEND"}
                val independentCarriers=if(ProbePlan.usesIndependentCarriers(scheme,providerDiagnostic))
                    carriers.filterValues {ProbePlan.independentCarrier(it.getJSONObject("profile"))} else emptyMap()
                val legacyCarriers=carriers.filterKeys {it !in independentCarriers}
                val protectSockets = request.optBoolean("protectSockets")
                val probeOutcomeCodes = if (BuildConfig.DEBUG) java.util.concurrent.ConcurrentHashMap<String, String>() else null
                fun singBoxHealth(primary: ClientPrimaryWorker, tag: String, id: String? = null): Long {
                    val outcome = try { primary.trafficDiagnostic(tag, url, ProbeConcurrency.NATIVE_HEALTH_MILLIS) }
                    catch (error: Exception) {
                        val category = when (error.message) {
                            "PRIMARY_WORKER_COMMAND_TIMEOUT" -> "модуль не ответил приложению вовремя"
                            "PRIMARY_WORKER_IPC_DIED" -> "связь с модулем прервалась"
                            "PRIMARY_WORKER_STOPPING" -> "модуль завершал работу"
                            else -> "приложение не получило результат от модуля"
                        }
                        diagnostic.set("urltest: worker command failed")
                        if (!cancelled) singBoxWorkerFailures.merge(category, 1, Int::plus)
                        if (id != null) probeOutcomeCodes?.put(id, "IPC")
                        return -1L
                    }
                    if (!outcome.successful && !cancelled) singBoxFailures.merge(outcome.code, 1) { first, second -> first + second }
                    if (id != null) probeOutcomeCodes?.put(id, TrafficProbeOutcome.debugCategory(outcome.code))
                    return outcome.delayMs ?: -1L
                }
                fun measureCarrier(id:String,item:JSONObject,independent:Boolean=false,latency:(NativeCarrier)->Long){
                    started(id)
                    val startedAt=android.os.SystemClock.elapsedRealtime()
                    var readyAt:Long?=null
                    var requestFinishedAt:Long?=null
                    var ownedTransport:NativeCarrier?=null
                    try {
                        ensureActive()
                        val profile=JSONObject(item.getJSONObject("profile").toString()).put("probe_only",true)
                        val vk=if(profile.optString("type") in SwgProfile.TYPES)VkCredentialBackoffStore(this)else null
                        val ticket=vk?.serverPingTicket()
                        val cancel=java.util.function.BooleanSupplier {cancelled}
                        val activeTransport=if(vk!=null) {
                            if(independent)NativeCarrier.startForServerProbe(this,profile,cancel,ProbeConcurrency.INDEPENDENT_CARRIER_START_MILLIS,
                                interactive=request.optBoolean("interactiveCarriers"))
                            else NativeCarrier.startForServerProbe(this,profile,cancel,interactive=request.optBoolean("interactiveCarriers"))
                        } else NativeCarrier.start(this,profile,cancel,60_000L,providerDiagnostic,providerVersion){events->
                            providerStage.set(if(events==null)JSONObject().put("state","not_reported").toString()
                                else JSONObject().put("state","reported").put("events",JSONObject(events)).toString())
                        }
                        ownedTransport=activeTransport
                        if(!independent)transport=activeTransport
                        readyAt=android.os.SystemClock.elapsedRealtime()
                        ensureActive()
                        val delay=latency(activeTransport)
                        requestFinishedAt=android.os.SystemClock.elapsedRealtime()
                        ensureActive()
                        val accepted=delay>=0&&vk?.confirmServerPing(ticket,profile)!=false
                        ledger.record(id,if(accepted)delay else -1)
                    }catch(error:Exception){
                        diagnostic.set("carrier/core: other")
                        if(!independent)nativeStage=EngineUpdateOpenFluxDiagnostics.nativeFailure(error)
                        if(!cancelled && readyAt == null) {
                            val reason = when {
                                error is VkCredentialLimit.Blocked -> "действует пауза запросов VK"
                                error is QwdttConnectionTrace.CredentialBootstrapFailed -> error.message.orEmpty()
                                error is VkCallTurnSession.LoginRequired -> VkCallTurnSession.LOGIN_REQUIRED
                                error is CarrierStartupFailure.TurnQuota -> "исчерпана квота TURN для выбранного звонка"
                                error is java.net.SocketTimeoutException -> "истекло время подготовки транспорта"
                                error.message == CarrierStartupFailure.verificationRequired -> "VK запросил подтверждение"
                                error.message?.startsWith(CarrierStartupFailure.wrapTimeoutCode + " · ") == true ->
                                    "истекло время согласования WRAP/DTLS"
                                error.message?.startsWith(CarrierStartupFailure.timeout(transportReady=false,verificationSeen=false)) == true ->
                                    "движок не сообщил о готовности транспорта в отведённое время"
                                else -> "причина не установлена · тип="+error.javaClass.simpleName.take(80).replace(Regex("[^A-Za-z0-9_$]"),"_")
                            }
                            ClientEvents.record(this, "Замеры", "Ошибка запуска дополнительного транспорта · $reason")
                        }
                        ledger.record(id,-1)
                        check(core==null){"PROBE_PRIMARY_CLEANUP"}
                    }finally{
                        if(independent)ownedTransport?.let {OptionalCoreRetirement.drain(it)}
                        else if(core==null){transport?.close();transport=null}
                        if(independent){
                            val finishedAt=android.os.SystemClock.elapsedRealtime()
                            val total=finishedAt-startedAt
                            val setup=readyAt?.minus(startedAt)
                            val request=requestFinishedAt
                            ClientEvents.record(this,"Замеры",if(setup==null)
                                "Транспорт не запустился за ${total} мс"
                            else if(request==null) "Запуск транспорта: ${setup} мс · сбой запроса или остановки: ${total-setup} мс"
                            else "Запуск транспорта: ${setup} мс · HTTPS: ${request-startedAt-setup} мс · остановка: ${finishedAt-request} мс")
                        }
                    }
                }
                if(backend=="carrier"){
                    require(independentCarriers.size==servers.size){"PROBE_CARRIER_SCOPE"}
                }else if(backend=="steer") {
                    phase = "Подготовка замера Steer"
                    errorText="Не удалось проверить серверы собственным движком Steer. Замена на sing-box не выполнялась."
                    require(!providerDiagnostic&&legacyCarriers.isEmpty()) {"STEER_PROBE_NO_CARRIER"}
                    moduleSha=request.getString("moduleSha256");probeNetwork=request.getLong("networkHandle")
                    require(request.opt("protectSockets") is Boolean) {"STEER_PROBE_PROTECTION"}
                    val installed=EngineUpdatePrimary.installation(this,"steer")
                    val contract = ClientPrimarySelection.steerContract(this)
                    require(contract.independentProbe&&
                        ClientPrimaryWorkerWire.hashFile(File(installed.sourceDir))==moduleSha&&probeNetwork>0) {"STEER_PROBE_MODULE_IDENTITY"}
                    val profiles=request.getJSONArray("steerProfiles")
                    steerIds=servers.mapNotNull { (id,_) -> id.takeUnless(independentCarriers::containsKey) }.toSet()
                    require(steerIds.isNotEmpty()&&profiles.length()==steerIds.size) {"STEER_PROBE_PROFILES"}
                    val captured=(0 until profiles.length()).map {profiles.getJSONObject(it)}
                    require(captured.map {it.getString("id")}.toSet()==steerIds) {"STEER_PROBE_IDS"}
                    phase = "HTTPS-проверка через Steer"
                    measureSteer(captured, url, probeNetwork, protectSockets, moduleSha, contract.parallelProbe,
                        ::started, ledger, diagnostic)
                }else {
                val preparationStarted = SystemClock.elapsedRealtime()
                // Probes explicitly require the real installed sing-box, independent of VPN choice.
                // This loads no native code into this service and never falls back to a base core.
                val installedSingBox = try { EngineUpdatePrimary.installation(this, "sing-box") } catch (_: Exception) {
                    errorText = "Для замера нужен установленный совместимый движок sing-box. Установи или обнови его отдельный пакет."
                    throw IOException("PROBE_SINGBOX_UNAVAILABLE")
                }
                phase = "Подготовка настроек sing-box"
                val untuned = OptionalCoreProbe.isolatedConfig(request.getJSONObject("config"))
                val extensionSettings = request.optJSONObject("extraSettings")?.let(OptionalCoreSettings::fromJson) ?: OptionalCoreSettings()
                val transportSettings = request.optJSONObject("transportSettings")?.let(CoreTuningSettings::fromJson) ?: CoreTuningSettings()
                val extraKinds = OptionalCoreProbe.needed(untuned, extensionSettings)
                val probeConfig = if (extraKinds.isEmpty()) untuned else OptionalCoreProbe.start(this, untuned, extensionSettings,
                    transportSettings, java.util.function.BooleanSupplier { cancelled }).also { optionalProbe = it }.config
                val config = CoreTuningConfig.applyTransportOnly(probeConfig, transportSettings)

                fun measure(primary: ClientPrimaryWorker, id: String, tag: String, stopped: () -> Boolean) {
                    if (cancelled || stopped()) return
                    started(id)
                    val delay = singBoxHealth(primary, tag, id)
                    if (!cancelled) ledger.record(id, delay)
                }

                val ordinary = servers.filter { it.first !in carriers }
                val rejected=hashSetOf<String>()
                if (ordinary.isNotEmpty()) {
                    val batchStarted = SystemClock.elapsedRealtime()
                    val network = DirectAccessCheck.physical(this)?.networkHandle
                    // A cold run does not need the exact snapshot hash before dispatch.
                    // Compute it only for a usable recent plan or a completed result to cache.
                    val plan by lazy(LazyThreadSafetyMode.NONE) {
                        ProbePlanKey(network, url, protectSockets, installedSingBox.sourceDir,
                            ClientPrimaryWorkerWire.sha256(config.toString().toByteArray(Charsets.UTF_8)), ordinary.toSet())
                    }
                    val matched = recentProbePlan.get()?.takeIf {
                        network != null && batchStarted - it.completedAt < PROBE_PLAN_TTL_MILLIS &&
                            it.key.network == network && it.key.url == url && it.key.protectSockets == protectSockets &&
                            it.key.modulePath == installedSingBox.sourceDir && it.key == plan
                    }
                    val hints = matched?.let { ClientPrimaryProbeConfig.mergeRecentDurations(it.durations, it.previousDurations) }.orEmpty()
                    val startup = if (BuildConfig.DEBUG) ProbeStartupTiming() else null
                    val rejectedReasons = mutableMapOf<String,String>()
                    val durations = java.util.concurrent.ConcurrentHashMap<String, Long>()
                    var dispatched = batchStarted
                    var checksFinished = batchStarted
                    val phaseStopped = AtomicBoolean()
                    val jobs = ArrayList<Future<*>>()
                    val idsByTag=ordinary.associate { (id,tag)->tag to id }
                    try {
                        phase = "Запуск sing-box и допуск профилей"
                        withCore(config, protectSockets, ordinary.map {it.second}, matched?.rejected.orEmpty(), {tag,reason->
                            rejected.add(tag)
                            rejectedReasons[tag] = reason
                            singBoxRejectedProfiles.merge(reason,1,Int::plus)
                            ledger.record(idsByTag.getValue(tag),-1)
                        }, startup) { primary ->
                            phase = "HTTPS-проверка через sing-box"
                            val admitted=ClientPrimaryProbeConfig.prioritizeHandshakes(
                                config,ordinary.filterNot {it.second in rejected},hints)
                            dispatched = SystemClock.elapsedRealtime()
                            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(ProbeConcurrency.budgetMillis(admitted.size))
                            admitted.forEach { (id, tag) -> jobs.add(probes.submit {
                                val started = SystemClock.elapsedRealtime()
                                measure(primary, id, tag) { phaseStopped.get() }
                                durations[id] = SystemClock.elapsedRealtime() - started
                            }) }
                            try {
                                jobs.forEach { it.get((deadline - System.nanoTime()).coerceAtLeast(1), TimeUnit.NANOSECONDS) }
                                checksFinished = SystemClock.elapsedRealtime()
                            } finally {
                                phaseStopped.set(true)
                                if (jobs.any { !it.isDone }) primary.requestStop()
                            }
                        }
                        val finished = SystemClock.elapsedRealtime()
                        if (!cancelled && network != null && DirectAccessCheck.physical(this)?.networkHandle == network &&
                            durations.size + rejected.size == ordinary.size) {
                            recentProbePlan.set(RecentProbePlan(plan,finished,durations.toMap(),matched?.durations.orEmpty(),rejectedReasons.toMap()))
                        }
                        if (startup != null && durations.isNotEmpty()) {
                            ordinary.mapIndexed { index, (id, tag) ->
                                val outcome = rejectedReasons[tag] ?: probeOutcomeCodes?.get(id) ?: "UNRECORDED"
                                "$index=$outcome"
                            }.chunked(40).forEach { batch ->
                                android.util.Log.i("McrfProbeOutcome", batch.joinToString(" "))
                            }
                            val byTag = config.optJSONArray("outbounds")
                            val kinds = if (byTag == null) emptyMap() else (0 until byTag.length()).mapNotNull { index ->
                                byTag.optJSONObject(index)?.let { outbound ->
                                    val transport = outbound.optJSONObject("transport")?.optString("type")
                                    val kind = when {
                                        transport == "xhttp" -> "XHTTP"
                                        outbound.optJSONObject("tls")?.optJSONObject("reality")?.optBoolean("enabled") == true -> "REALITY"
                                        outbound.optString("type") in setOf("hysteria", "hysteria2", "tuic", "masque") || transport == "quic" -> "QUIC"
                                        else -> "OTHER"
                                    }
                                    outbound.optString("tag") to kind
                                }
                            }.toMap()
                            val tail = ordinary.asSequence().filter { (id, _) -> durations.containsKey(id) && completedAt[id] != null }
                                .sortedByDescending { completedAt.getValue(it.first) }.take(6).joinToString(",") { (id, tag) ->
                                    val duration = durations.getValue(id)
                                val outcome = probeOutcomeCodes?.get(id) ?: "UNRECORDED"
                                "${kinds[tag] ?: "OTHER"}/${(completedAt.getValue(id)-dispatched-duration).coerceAtLeast(0)}+$duration@$outcome"
                                }
                            android.util.Log.i("McrfProbePlan",
                                "count=${durations.size}; hints=${hints.size}; setup_ms=${dispatched-batchStarted}; " +
                                    "checks_ms=${checksFinished-dispatched}; cleanup_ms=${finished-checksFinished}; " +
                                    "prepare_ms=${batchStarted-preparationStarted}; init_ms=${startup.initMillis}; " +
                                    "envelope_ms=${startup.envelopeMillis}; validation_ms=${startup.validationMillis}; " +
                                    "validations=${startup.validations}; start_ms=${startup.startMillis}; tail=$tail")
                        }
                    } catch (error: Exception) {
                        diagnostic.set("urltest: closed")
                        // A failed cleanup must be retried before any next native run/child.
                        check(core == null) { "PROBE_PRIMARY_CLEANUP" }
                        throw error
                    } finally {
                        phaseStopped.set(true)
                        // withCore closes the process first, waking all pending health calls.
                        // Do not release optional children while any native command is in flight.
                        jobs.forEach { try { it.get() } catch (_: Exception) { } }
                    }
                }
                // Exactly one carrier and one fresh native worker at a time; no native reload.
                phase = "Запуск дополнительных транспортов"
                val carrierConfig=if(rejected.isEmpty())config else ClientPrimaryProbeConfig.subset(config,rejected)
                for ((id, item) in legacyCarriers) measureCarrier(id,item){activeTransport->
                    val tag=item.getString("tag")
                    val profile=item.getJSONObject("profile")
                    val copied=CarrierAddressFamily.apply(ClientPrimaryProbeConfig.carrier(carrierConfig,tag,activeTransport.port,activeTransport.username,activeTransport.password),EngineModules.carrierKind(profile))
                    var delay=-1L
                    withCore(copied, protectSockets){primary->if(!cancelled)delay=singBoxHealth(primary,tag)}
                    delay
                }
                }
                // Each probe owns its own transport. Bound simultaneous handshakes
                // because these profiles can share an account and provider quota.
                phase = "HTTPS-проверка дополнительных транспортов"
                ProbeConcurrency.runQueue(probes, independentCarriers.entries.toList(),
                    ProbeConcurrency.INDEPENDENT_CARRIERS, { cancelled }) { _, (id, item) ->
                    measureCarrier(id,item,independent=true){carrier->
                        CarrierSocksSwitch.probe(carrier,url,ProbeConcurrency.NATIVE_HEALTH_MILLIS,requireSuccessfulHttp=true){stages->
                            ClientEvents.record(this,"Замеры",stages)
                        }
                    }
                }
                completionCode = if (cancelled) 3 else 0
            } catch (error: Exception) {
                completionCode = if (cancelled) 3 else 1
                if (completionCode == 1) {
                    val workerCode = ClientPrimaryPreparationFailure.code(error)
                    val probeCode = generateSequence<Throwable>(error) { it.cause }.take(8)
                        .mapNotNull { it.message }
                        .firstOrNull { it.matches(Regex("(?:PRIMARY|PROBE|STEER_PROBE)_[A-Z0-9_]{1,96}")) }
                    val reason = when {
                        workerCode != null -> "${ClientPrimaryPreparationFailure.message(workerCode)} · $workerCode"
                        probeCode != null -> probeCode
                        else -> error.javaClass.simpleName
                    }
                    val location = if (BuildConfig.DEBUG) {
                        generateSequence<Throwable>(error) { it.cause }.take(8).last().stackTrace
                            .firstOrNull { it.className.startsWith("org.mcrf.client.") }
                            ?.let { " · ${it.fileName}:${it.lineNumber}" }.orEmpty()
                    } else ""
                    failureDetail = " · Этап «$phase» · $reason$location"
                }
            } finally {
                val primary=core
                val retiringTransport=transport
                val retiringOptional=optionalProbe
                val retiringUsage=engineUsage
                val retirement=ClientPrimaryRetirement(primary,
                    requestStop={primary?.requestStop()},
                    retireCallbacks={closePlatform(keepTun=true)},
                    closeOwner={it.close()},
                    dependents=listOf({closePlatform()},{retiringTransport?.close();Unit},
                        {retiringOptional?.close();Unit},{retiringUsage?.close();Unit}),
                    completed={
                        if(core===primary)core=null
                        transport=null;optionalProbe=null;engineUsage=null
                        cleanupComplete=true
                    })
                // Never return from this scope with an unadopted local carrier,
                // optional worker or usage lease after a failed close attempt.
                var interrupted=Thread.interrupted()
                try {
                    while(!retirement.attempt()) {
                        try{Thread.sleep(retirement.retryDelayMillis())}catch(_:InterruptedException){interrupted=true}
                    }
                }finally{if(interrupted)Thread.currentThread().interrupt()}
                if (!cleanupComplete) {
                    completionCode = 1
                    errorText = "Замер ещё останавливается. Повторите подключение после его завершения."
                } else if (cancelled) completionCode = 3
                val values = if (completionCode == 0) results?.finish().orEmpty() else results?.completedValues().orEmpty()
                if (completionCode == 1) ClientEvents.record(this, "Замеры", "Ошибка замера · $errorText$failureDetail")
                if (!cancelled) {
                    fun logFailures(title: String, counts: Map<String, Int>, label: (String) -> String = { it }) {
                        if (counts.isEmpty()) return
                        val summary = counts.toSortedMap().entries.joinToString("\n") { (reason, count) ->
                            "$count — ${label(reason)}"
                        }
                        ClientEvents.record(this, "Замеры", "$title\n$summary")
                    }
                    logFailures("Ошибки контрольных запросов sing-box", singBoxFailures) {
                        "$it · ${TrafficProbeOutcome(it).description}"
                    }
                    logFailures("Ошибки связи приложения с модулем sing-box", singBoxWorkerFailures)
                    logFailures("Профили отклонены до замера sing-box", singBoxRejectedProfiles)
                }
                val delays = Bundle().apply { values.forEach { (id, delay) -> putLong(id, delay) } }
                val completion = Bundle().apply {
                    putString("backend",backend);if(backend=="steer"){putString("moduleSha256",moduleSha);putLong("networkHandle",probeNetwork)}
                    if(backend=="steer")putBundle("completedAt",Bundle().apply {steerIds.forEach {id->completedAt[id]?.let {putLong(id,it)}}})
                    putBundle("delays", delays)
                    if (completionCode != 0) putString("error", if (completionCode == 3)
                        "Замер отменён. Предыдущие результаты сохранены." else errorText)
                    if (BuildConfig.DEBUG) { putString("diagnostic", diagnostic.get()); putString("nativeStage", nativeStage) }
                    if(BuildConfig.DEBUG&&providerDiagnostic)putString("providerStage",providerStage.get())
                }
                stopForeground(STOP_FOREGROUND_REMOVE)
                cancelled = true
                comparisonTimer?.cancel(false)
                comparisonPathWatcher?.cancel(false)
                running.set(false)
                lifetime.finish(run, cleanupComplete, values)
                // A rapid next measurement must start a fresh service instance,
                // after Android destroys this already retired owner.
                val notify = { try { receiver?.send(completionCode, completion); Unit } catch (_: Exception) { } }
                val deliverNow = synchronized(completionLock) {
                    if (destroyed) true else { completionCallback = notify; false }
                }
                if (deliverNow) notify()
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun ensureActive() { if (cancelled || comparisonRetired()) throw CancellationException("PROBE_CANCELLED") }

    private fun measureSteer(items: List<JSONObject>, url: String, network: Long, protectSockets: Boolean,
                             moduleSha: String, parallel: Boolean, started: (String) -> Unit,
                             ledger: ClientPrimaryProbeResults, diagnostic: AtomicReference<String>) {
        ensureActive()
        check(core == null && steerWorkers.isEmpty()) { "STEER_PROBE_PRIMARY_STILL_RUNNING" }
        val runGeneration = generation.incrementAndGet()
        val pinned = AtomicBoolean()
        val changed = AtomicBoolean()
        fun retired() = cancelled || changed.get() || pinned.get() && underlying?.networkHandle != network
        fun checkNetwork() {
            ensureActive()
            if (retired() || DirectAccessCheck.physical(this)?.networkHandle != network) {
                changed.set(true)
                throw IllegalStateException("STEER_PROBE_NETWORK_CHANGED")
            }
        }
        // forRun retires its predecessor. Share only the physical monitor and DNS
        // gate, giving every fresh worker its own socket-only platform and generation.
        val platform = forRun(runGeneration, ::retired, { throw IOException("STEER_PROBE_TUN_DISABLED") },
            { _, _ -> }, protectSockets)
        try {
            pinned.set(true)
            checkNetwork()
            (platform as ClientPrimaryPlatformLifetime).onClose { steerWorkers.forEach { it.requestStop() } }
            fun resolve(name:String,v4:Boolean):String {
                RouteRules.literal(name)?.let {literal->
                    require(!v4||literal is java.net.Inet4Address) {"STEER_PROBE_IPV4_DIAL"}
                    return requireNotNull(literal.hostAddress)
                }
                for(type in if(v4)listOf(1)else listOf(1,28)) {
                    ensureActive()
                    val query=PacketDnsWire.query(name.trimEnd('.'),type,java.security.SecureRandom().nextInt(65536))
                    val answer=platform.exchangeDns(runGeneration,org.mcrf.engine.spi.v1.Platform.DnsQuery(
                        generation.incrementAndGet(),query,5000))
                    if(answer.errno==0&&answer.rcode==0)PacketDnsWire.addresses(query,answer.packet()).firstOrNull()?.hostAddress?.let {return it}
                }
                throw IOException("STEER_PROBE_DNS_UNAVAILABLE")
            }
            val target = SteerProbeSpec(url, "192.0.2.1")
            ProbeConcurrency.runQueue(probes, items, ProbeConcurrency.steerWorkers(parallel), ::retired) { slot, item ->
                checkNetwork()
                SteerProbePlan.captured(item)
                val id = item.getString("id")
                val component = if (parallel) ClientPrimaryWorkerWire.steerProbeWorkers[slot]
                    else ClientPrimaryProbeWorkerService::class.java
                started(id)
                val delay = try {
                    val dial = resolve(item.getString("host"), true)
                    val spec = SteerProbeSpec(url, resolve(target.host, false))
                    checkNetwork()
                    val workerGeneration = generation.incrementAndGet()
                    val child = NativeRoutePlatforms.independentlyPinned(workerGeneration, ::retired) { _, fd ->
                        platform.protectAndBind(runGeneration, fd)
                    }.child(slot)
                    try {
                        val primary = ClientPrimaryWorker.connect(this, "steer", workerGeneration, child, component, moduleSha)
                        steerWorkers.add(primary)
                        try {
                            checkNetwork() // cancellation could have raced bind/INIT
                            primary.probeSteer(item.getString("profile"), spec, dial)
                        } finally {
                            OptionalCoreRetirement.drain(primary)
                            steerWorkers.remove(primary)
                        }
                    } finally {
                        OptionalCoreRetirement.drain(child)
                    }
                } catch (pending: ClientPrimaryWorker.CleanupPending) {
                    OptionalCoreRetirement.drain(pending.worker)
                    throw pending
                } catch (error: Exception) {
                    if (retired()) throw error
                    diagnostic.set("Steer HTTPS: unavailable")
                    -1L
                }
                checkNetwork()
                ledger.record(id, delay)
            }
            checkNetwork()
            check(steerWorkers.isEmpty()) { "STEER_PROBE_CLEANUP_PENDING" }
        } finally {
            closePlatform()
        }
    }

    private class ProbeStartupTiming {
        var initMillis = 0L
        var envelopeMillis = 0L
        var validationMillis = 0L
        var validations = 0
        var startMillis = 0L
    }

    private fun withCore(config:JSONObject,protectSockets:Boolean,tags:List<String> = emptyList(),
        knownRejected:Map<String,String> = emptyMap(),
        rejected:(String,String)->Unit = {_,_->},startup:ProbeStartupTiming? = null,action:(ClientPrimaryWorker)->Unit) {
        ensureActive()
        check(core == null) { "PROBE_PRIMARY_STILL_RUNNING" }
        val runGeneration = generation.incrementAndGet()
        val port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        fun envelope(snapshot:JSONObject): String {
            val started = if (startup != null) SystemClock.elapsedRealtime() else 0L
            val result = ClientPrimarySelection.envelope(ClientPrimaryProbeConfig.isolated(snapshot,port),false,false)
            if (startup != null) startup.envelopeMillis += SystemClock.elapsedRealtime() - started
            return result
        }
        var settings = envelope(config)
        val platform = forRun(runGeneration, { cancelled || comparisonRetired() }, { throw IOException("PROBE_TUN_DISABLED") }, { _, _ -> }, protectSockets)
        try {
            val initStarted = if (startup != null) SystemClock.elapsedRealtime() else 0L
            val primary = try {
                ClientPrimaryWorker.connect(this, "singbox", runGeneration, platform, ClientPrimaryProbeWorkerService::class.java)
            } catch (pending: ClientPrimaryWorker.CleanupPending) {
                core = pending.worker
                throw pending
            }
            if (startup != null) startup.initMillis = SystemClock.elapsedRealtime() - initStarted
            core = primary
            if (cancelled) primary.requestStop()
            ensureActive()
            fun validate(settings: String): Engine.Validation {
                if (startup == null) return primary.validateProbe(settings)
                val started = SystemClock.elapsedRealtime()
                val result = primary.validateProbe(settings)
                startup.validationMillis += SystemClock.elapsedRealtime() - started
                startup.validations++
                return result
            }
            // Revalidate the combined accepted configuration even on a matching recent plan.
            val validatedSubset = knownRejected.takeIf { it.isNotEmpty() && it.size < tags.size &&
                it.keys.all(tags::contains) }?.let {
                envelope(ClientPrimaryProbeConfig.subset(config, it.keys)).takeIf { candidate ->
                    validate(candidate).supported
                }
            }
            if (validatedSubset != null) {
                settings = validatedSubset
                knownRejected.forEach { (tag,reason) -> rejected(tag,reason) }
            } else {
                val validation = validate(settings)
                if(!validation.supported) {
                    require(tags.isNotEmpty()&&validation.code in setOf("SINGBOX_CONFIG","PRIMARY_CORE_CONFIG_REJECTED")) {"PROBE_NATIVE_CONFIG_REJECTED"}
                    var indexedSettings: String? = null
                    val indexed=ClientPrimaryProbeConfig.admitIndexed(config,tags,validation.field){candidate->
                        ensureActive()
                        val prepared=envelope(candidate)
                        val tested=validate(prepared)
                        if(tested.supported){
                            indexedSettings=prepared
                            null
                        }else tested.field
                    }
                    var hintedSettings: String? = null
                    val hinted = if (indexed == null) ClientPrimaryProbeConfig.admitRawXhttpExtra(
                        config, JSONObject(settings).getJSONObject("config"), tags
                    ) { candidate ->
                        ensureActive()
                        val prepared = envelope(candidate)
                        val tested = validate(prepared)
                        when {
                            tested.supported -> {
                                hintedSettings = prepared
                                true
                            }
                            tested.code == validation.code -> false
                            else -> null
                        }
                    } else null
                    val reasons=indexed ?: hinted ?: ClientPrimaryProbeConfig.admit(config,tags){candidate->
                        ensureActive()
                        val tested=validate(envelope(candidate))
                        check(tested.supported||tested.code==validation.code) {"PROBE_ADMISSION_VALIDATION_CHANGED"}
                        tested.supported
                    }.rejected
                    ensureActive()
                    reasons.forEach { (tag,reason)->rejected(tag,reason) }
                    if(reasons.size==tags.size)return
                    settings=indexedSettings ?: hintedSettings.takeIf { hinted != null }
                        ?: envelope(ClientPrimaryProbeConfig.subset(config,reasons.keys)).also {
                        require(validate(it).supported) {"PROBE_ADMISSION_COMBINED_REJECTED"}
                    }
                }
            }
            ensureActive()
            val startStarted = if (startup != null) SystemClock.elapsedRealtime() else 0L
            primary.startProbe(settings)
            if (startup != null) startup.startMillis = SystemClock.elapsedRealtime() - startStarted
            ensureActive()
            action(primary)
        } finally {
            check(closePrimary()) { "PROBE_PRIMARY_CLEANUP" }
            closePlatform()
        }
    }

    private fun closePrimary(): Boolean {
        val primary = core ?: return true
        return try {
            primary.close() // idempotent, synchronized and awaits actual worker process death
            if (core === primary) core = null
            true
        } catch (_: Exception) { false }
    }

    override fun onDestroy() {
        cancelProbe()
        // Existing jobs must reach their finally blocks; do not interrupt native child cleanup.
        probes.shutdown()
        diagnosticDeadlines.shutdownNow()
        worker.shutdown()
        super.onDestroy()
        val notify = synchronized(completionLock) {
            destroyed = true; completionCallback.also { completionCallback = null }
        }
        notify?.invoke()
    }

    companion object {
        const val QUIESCE = "org.mcrf.client.PROBE_QUIESCE"
        private val lifetime = ClientPrimaryProbeLifecycle()
        private const val PROBE_PLAN_TTL_MILLIS = 5 * 60_000L
        private data class ProbePlanKey(val network:Long?,val url:String,val protectSockets:Boolean,
                                        val modulePath:String,val configHash:String,val servers:Set<Pair<String,String>>)
        private data class RecentProbePlan(val key:ProbePlanKey,val completedAt:Long,val durations:Map<String,Long>,
                                           val previousDurations:Map<String,Long>,val rejected:Map<String,String>)
        private val recentProbePlan = AtomicReference<RecentProbePlan?>()

        /** Beta A/B capability: one disposable sing-box PROXY diagnostic. No active
         * TUN isolation is claimed by that provider; refuse instead of switching it.
         * Fixed 204 endpoint, one node/call, existing finite native URLTest budget.
         * Ordinary failures are samples; path/provider/ownership changes abort the run. */
        internal fun transportComparisonIdentity(context: android.content.Context): String {
            require(ClientPrimarySelection.selected(context) == "singbox") { "TRANSPORT_COMPARISON_PROVIDER" }
            val network = DirectAccessCheck.physical(context)?.networkHandle ?: error("TRANSPORT_COMPARISON_NETWORK")
            val installed = EngineUpdatePrimary.installation(context, "sing-box")
            return "$network:${ClientPrimaryWorkerWire.hashFile(File(installed.sourceDir))}"
        }
        internal fun transportComparisonDiagnostic(context: android.content.Context, profile: ServerImport.Server,
                                                   expectedCancellation: Long, expectedIdentity: String): Long? {
            require(TransportComparisonPlan.supported(profile)) { "TRANSPORT_COMPARISON_UNSUPPORTED_PROFILE" }
            val manager = context.getSystemService(android.net.ConnectivityManager::class.java)
            val physical = DirectAccessCheck.physical(context)?.networkHandle ?: error("Нет физической сети.")
            fun admitted() {
                require(ClientPrimarySelection.selected(context) == "singbox") { "A/B: установленный провайдер не поддерживает этот изолированный замер." }
                require(DirectAccessCheck.physical(context)?.networkHandle == physical && !McrfVpnService.hasActiveSession() &&
                    !McrfVpnService.cleanupPending() && manager.allNetworks.none {
                        manager.getNetworkCapabilities(it)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) == true
                    }) { "A/B: изоляция при активном VPN или изменении сети недоступна. Соединение не переключалось." }
                require(!SafeModeStore(context).enabled() && !CaptivePortalMonitor.blocksAutomatic(context)) { "A/B: безопасный режим или сеть не готова." }
                require(ProbeCoordinator.cancellationToken() == expectedCancellation) { "TRANSPORT_COMPARISON_RETIRED" }
                require(transportComparisonIdentity(context) == expectedIdentity) { "TRANSPORT_COMPARISON_IDENTITY_CHANGED" }
                require(!EngineUpdates.installationPending(context) && !EngineUpdateScripts.mutationPending()) { "TRANSPORT_COMPARISON_UPDATE" }
            }
            admitted()
            require(ProbeCoordinator.measurements == null) { "Другая диагностика уже выполняется." }
            val generated = ServerImport.build(listOf(profile), profile.id, false, 60, 50, "Cloudflare")
            val extensions = OptionalCoreStore(context).load()
            val tuning = CoreTuningStore(context).load()
            require(!OptionalCorePlan(generated, extensions, tuning).requiresWorkers) { "A/B: профиль требует дополнительного диагностического провайдера." }
            // Use the existing provider service directly. Its lifetime.begin rejects
            // contention immediately, avoiding the general coordinator's blocking queue.
            val runId = java.util.UUID.randomUUID().toString()
            val deadline = SystemClock.elapsedRealtime() + 25_000
            val port = ServerSocket(0, 1, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))).use { it.localPort }
            val config = ProfileConfig.build(generated.toString(), false, port).put("inbounds", org.json.JSONArray())
                .put("log", JSONObject().put("disabled", true))
            val request = JSONObject().put("config", config).put("extraSettings", extensions.json())
                .put("transportSettings", tuning.json()).put("carriers", org.json.JSONArray())
                .put("url", TransportComparisonPlan.ENDPOINT).put("transportComparisonRun", runId).put("transportComparisonDeadline", deadline)
                .put("transportComparisonNetwork", physical).put("transportComparisonIdentity", expectedIdentity)
                .put("servers", org.json.JSONArray().put(JSONObject().put("id", profile.id).put("tag", ServerImport.tag(profile))))
            val file = File(context.cacheDir, "mcrf-probe-input-$runId.json")
            val latch = java.util.concurrent.CountDownLatch(1)
            val result = AtomicReference<Long?>(); val completed = AtomicBoolean()
            val replies = ProbeReplyWindow()
            var ownsInput = false
            val receiver = object : ResultReceiver(Handler(Looper.getMainLooper())) {
                override fun onReceiveResult(code: Int, data: Bundle?) { replies.deliver {
                    if (code != 2) {
                        val delays = data?.getBundle("delays")
                        if (code == 0 && delays != null && delays.keySet() == setOf(profile.id)) {
                            @Suppress("DEPRECATION") val delay = delays.get(profile.id)
                            if (delay is Long && delay in -1..60_000) { result.set(delay.takeIf { it >= 0 }); completed.set(true) }
                        }
                        latch.countDown()
                    }
                } }
            }
            try {
                val bytes = request.toString().toByteArray(Charsets.UTF_8)
                require(bytes.size <= ServerImport.MAX_BYTES)
                check(file.createNewFile()); ownsInput = true
                android.system.Os.chmod(file.absolutePath, 0x180); file.writeBytes(bytes)
                admitted()
                context.startForegroundService(Intent(context, ProbeService::class.java).putExtra("input", file.absolutePath)
                    .putExtra("result", receiver).putExtra("transportComparisonRun", runId).putExtra("transportComparisonDeadline", deadline))
                require(latch.await(30, TimeUnit.SECONDS) && completed.get()) { "TRANSPORT_COMPARISON_PROVIDER_UNAVAILABLE" }
                admitted()
                return result.get()
            } finally {
                replies.close(); if (ownsInput) file.delete()
                // A late worker drains under its own deadline/lifetime. No global STOP.
            }
        }

        /** Local Beta helper, NOT a service command: never instantiates a core or starts VPN.
         * Async Android DNS has a cancellation signal and a hard wait deadline. */
        internal fun sampleHealth(context: android.content.Context, host: String, port: Int,
                                  network: android.net.Network, cancellation: HealthCancellation): ProtocolHealthCheck.TcpSample {
            require(host.length in 1..253 && host.matches(Regex("[A-Za-z0-9._:-]+")) && port in 1..65535)
            val addresses = AtomicReference<List<InetAddress>>(emptyList())
            val dnsDone = java.util.concurrent.CountDownLatch(1)
            val signal = CancellationSignal()
            val ownership = cancellation.attach { signal.cancel(); dnsDone.countDown() }
            try {
                cancellation.check()
                val literal = RouteRules.literal(host)
                if (literal != null) { addresses.set(listOf(literal)); dnsDone.countDown() }
                else android.net.DnsResolver.getInstance().query(network, host, android.net.DnsResolver.FLAG_EMPTY,
                    java.util.concurrent.Executor { it.run() }, signal,
                    object : android.net.DnsResolver.Callback<List<InetAddress>> {
                        override fun onAnswer(answer: List<InetAddress>, rcode: Int) {
                            if (rcode == 0) addresses.set(answer.take(8))
                            dnsDone.countDown()
                        }
                        override fun onError(error: android.net.DnsResolver.DnsException) { dnsDone.countDown() }
                    })
                if (!dnsDone.await(HealthSettings.TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS))
                    throw IOException("HEALTH_DNS_TIMEOUT")
                cancellation.check()
                require(DirectAccessCheck.physical(context)?.networkHandle == network.networkHandle) { "HEALTH_NETWORK_CHANGED" }
                return ProtocolHealthCheck.sampleAddresses(addresses.get(), cancellation) { address ->
                    cancellation.check()
                    if (DirectAccessCheck.physical(context)?.networkHandle != network.networkHandle)
                        throw java.util.concurrent.CancellationException("HEALTH_NETWORK_CHANGED")
                    ProtocolHealthCheck.tcpPing(java.net.InetSocketAddress(address, port), cancellation) { network.bindSocket(it) }
                }
            } finally { signal.cancel(); ownership.close() }
        }
    }
}
