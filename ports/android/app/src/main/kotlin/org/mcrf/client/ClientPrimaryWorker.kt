package org.mcrf.client

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.ResultReceiver
import android.system.Os
import android.system.OsConstants
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.mcrf.engine.spi.v1.Engine
import org.mcrf.engine.spi.v1.Platform
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/** Blocking client: connect/validate/start/controls/close must run off the UI thread.
 * A session may validate repeatedly before its single run. Reconfiguration/reload means close,
 * await death, then connect a new session (and supply a fresh generation/platform from main).
 * requestStop alone is nonblocking and safe on UI. It is never a termination acknowledgement.
 */
class ClientPrimaryWorker private constructor(
    private val context: Context,
    val choiceId: String,
    val generation: Long,
    private val hostPlatform: Platform?,
    private val serviceClass: Class<out ClientPrimaryWorkerService>,
    private val usage: EngineUpdateGate.Usage,
    private val probeLease:AutoCloseable?,
    private val onDeath: () -> Unit
) : AutoCloseable {
    /** A failed connect/start must never hide an owned worker whose death is still pending.
     * Callers must retain worker and retry close before releasing their carrier/TUN resources.
     */
    class CleanupPending(val worker: ClientPrimaryWorker) : IllegalStateException("PRIMARY_WORKER_CLEANUP_PENDING")
    private val publication=PrimaryWorkerPublication()
    private val stopping = publication.stopping
    private val started = AtomicBoolean()
    private val released = publication.retired
    private val boundReady = CountDownLatch(1)
    private val dead = CountDownLatch(1)
    private val connected = CompletableFuture<IBinder>()
    private val pending = ConcurrentHashMap.newKeySet<CompletableFuture<Bundle>>()
    private val inputs = ConcurrentHashMap.newKeySet<File>()
    private val directories = ConcurrentHashMap.newKeySet<File>()
    // Access is serialized by commandLock. The module fingerprints the complete
    // config, so VALIDATE, ATTACH and START must see the same generated paths.
    private val compactSingBoxSettings = mutableMapOf<String, String>()
    private val owner = Binder()
    private val commandLock = Any()
    private val resourceLock = Any()
    private val slot = serviceClass.name
    private val processName = context.packageName + ClientPrimaryWorkerWire.processSuffix(serviceClass)
    @Volatile private var remote: IBinder? = null
    @Volatile private var pid = -1
    @Volatile private var processBirth: String? = null
    @Volatile private var bound = false
    @Volatile private var handshake = false
    val remotePid: Int get() = pid
    /** Lifecycle only. STARTING (Steer) and RUNNING (sing-box) never assert reachability. */
    val state:String get()=publication.snapshot.status
    val steerProxyPort:Int get()=publication.snapshot.proxyPort
    val routeBackendPort:Int get()=publication.snapshot.routePort
    private fun publish(status:String,proxyPort:Int=0,routePort:Int=0) {
        check(publication.publish(status,proxyPort,routePort){remote?.isBinderAlive==true}) {"PRIMARY_WORKER_STOPPED_BEFORE_PUBLICATION"}
    }
    private val deathRecipient = IBinder.DeathRecipient { observedDeath() }
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            if (!connected.complete(service)) return
        }
        override fun onServiceDisconnected(name: ComponentName) {
            // Framework disconnect alone is not proof of native death; DeathRecipient is authoritative.
            failPending("PRIMARY_WORKER_DISCONNECTED")
        }
        override fun onBindingDied(name: ComponentName) {
            connected.completeExceptionally(IllegalStateException("PRIMARY_WORKER_BINDING_DIED"))
            failPending("PRIMARY_WORKER_BINDING_DIED")
            if (remote?.isBinderAlive == false) observedDeath()
        }
        override fun onNullBinding(name: ComponentName) {
            connected.completeExceptionally(IllegalStateException("PRIMARY_WORKER_NULL_BINDING"))
        }
    }

    fun tunPlan(profile: String, settings: String, mode: Engine.Mode): String {
        offUi()
        synchronized(commandLock) {
            check(!started.get()) { "PRIMARY_WORKER_ALREADY_RUN" }
            val output = synchronized(resourceLock) {
                check(!stopping.get()) { "PRIMARY_WORKER_STOPPING" }
                ClientPrimaryWorkerWire.createOutput(context).also { inputs.add(it) }
            }
            try {
                withInput(profile, settings) { file ->
                    call("PLAN", 15000) {
                        putString("file", file.path); putString("output", output.path); putString("mode", mode.name)
                    }
                }
                return ClientPrimaryWorkerWire.readOutput(context, output)
            } finally { removeOwnedInput(output) }
        }
    }

    private var preparedProbeInput: Pair<String, String>? = null

    fun validate(profile: String, settings: String, mode: Engine.Mode): Engine.Validation {
        offUi()
        synchronized(commandLock) {
            check(!started.get()) { "PRIMARY_WORKER_ALREADY_RUN" }
            preparedProbeInput = null
            return withInput(profile, settings) { file -> validateInput(profile, settings, mode, file) }
        }
    }

    internal fun validateProbe(settings: String): Engine.Validation {
        offUi()
        synchronized(commandLock) {
            check(choiceId == "singbox" && serviceClass == ClientPrimaryProbeWorkerService::class.java &&
                !started.get() && !stopping.get()) { "PRIMARY_WORKER_VALIDATED_START_STATE" }
            preparedProbeInput = null
            return withInput("", settings) { file ->
                validateInput("", settings, Engine.Mode.PROXY, file, retainForStart = true).also { result ->
                    if (result.supported) preparedProbeInput = settings to file.name
                }
            }
        }
    }

    internal fun startProbe(settings: String) {
        offUi()
        synchronized(commandLock) {
            check(choiceId == "singbox" && serviceClass == ClientPrimaryProbeWorkerService::class.java) {
                "PRIMARY_WORKER_VALIDATED_START_STATE"
            }
            val token = preparedProbeInput?.takeIf { it.first == settings }?.second
            preparedProbeInput = null
            startWithInput("", settings, Engine.Mode.PROXY, null, "", emptyArray(), 0, token)
        }
    }

    private fun validateInput(profile: String, settings: String, mode: Engine.Mode, file: File,
                              retainForStart: Boolean = false): Engine.Validation {
        val reply = call("VALIDATE", 15000) {
            putString("file", file.path)
            putString("mode", mode.name)
            if (retainForStart) putBoolean("retainForStart", true)
        }
        if (!reply.getBoolean("supported")) {
            val rejection = PrimaryValidationDiagnostic.reject(reply.getString("code"), reply.getString("field"))
            return Engine.Validation(false, rejection.code, rejection.field)
        }
        check(reply.getString("mode") == mode.name) { "PRIMARY_WORKER_VALIDATION_MODE" }
        val acquisition = ClientPrimaryWorkerWire.acquisition(ClientPrimaryCorePolicy.Core.parse(choiceId), mode)
        check(reply.getString("acquisition") == acquisition.name) { "PRIMARY_WORKER_VALIDATION_MODE" }
        // START checks its own input and uses the worker's validation DTO.
        return when (acquisition) {
            Engine.TunAcquisition.NONE -> Engine.Validation.proxyValidated(profile, settings)
            Engine.TunAcquisition.DEFERRED -> Engine.Validation.deferredVpnValidated(profile, settings,
                requireNotNull(reply.getString("capabilitySha256")))
            Engine.TunAcquisition.PROVIDED -> Engine.Validation(true, "", "")
        }
    }

    internal fun startValidated(profile: String, settings: String, mode: Engine.Mode, beforeStart: () -> Unit) {
        offUi()
        synchronized(commandLock) {
            check(ClientPrimaryCorePolicy.Core.acceptsConfigEnvelope(choiceId) && !started.get()) { "PRIMARY_WORKER_VALIDATED_START_STATE" }
            // The worker unlinks the input as it reads it. Only the validated in-memory payload survives.
            val token = ConnectTiming.measure(context, "worker_validate") {
                withInput(profile, settings) { file ->
                    val validation = validateInput(profile, settings, mode, file, retainForStart = true)
                    require(validation.supported) { "Движок не поддерживает профиль (${validation.code})." }
                    file.name
                }
            }
            try {
                beforeStart()
                ConnectTiming.measure(context, "worker_start") {
                    startWithInput(profile, settings, mode, null, "", emptyArray(), 0, token)
                }
            } catch (error: Throwable) {
                requestStop()
                throw error
            }
        }
    }

    @JvmOverloads
    fun start(profile: String, settings: String, mode: Engine.Mode,
              providedTun: ParcelFileDescriptor? = null, dial: String = "",
              dnsBootstrap: Array<String> = emptyArray(), vpnNetworkHandle: Long = 0) =
        startWithInput(profile, settings, mode, providedTun, dial, dnsBootstrap, vpnNetworkHandle, null)

    private fun startWithInput(profile: String, settings: String, mode: Engine.Mode,
                               providedTun: ParcelFileDescriptor?, dial: String,
                               dnsBootstrap: Array<String>, vpnNetworkHandle: Long, preparedInput: String?) {
        offUi()
        synchronized(commandLock) {
            check(hostPlatform != null) { "PRIMARY_WORKER_PLATFORM_REQUIRED" }
            check(!stopping.get()) { "PRIMARY_WORKER_STOPPING" }
            val acquisition = ClientPrimaryWorkerWire.acquisition(ClientPrimaryCorePolicy.Core.parse(choiceId), mode)
            require((acquisition == Engine.TunAcquisition.PROVIDED) == (providedTun != null)) { "PRIMARY_WORKER_TUN_MODE" }
            require(vpnNetworkHandle >= 0 && (acquisition == Engine.TunAcquisition.PROVIDED || vpnNetworkHandle == 0L)) { "PRIMARY_WORKER_TUN_MODE" }
            require(choiceId != "steer" || vpnNetworkHandle > 0L) { "PRIMARY_WORKER_VPN_NETWORK_REQUIRED" }
            require(dnsBootstrap.size <= 8) { "PRIMARY_WORKER_BOOTSTRAP" }
            check(started.compareAndSet(false, true)) { "PRIMARY_WORKER_ALREADY_RUN" }
            try {
                // Main remembers this path so even forced worker death cannot orphan native state files.
                val directory = synchronized(resourceLock) {
                    check(!stopping.get()) { "PRIMARY_WORKER_STOPPING" }
                    ClientPrimaryWorkerWire.makeRunDirectory(context).also { directories.add(it) }
                }
                val start: (File?) -> Bundle = { file ->
                    call("START", 25000) {
                        if (file != null) putString("file", file.path)
                        else putString("preparedInput", preparedInput)
                        putString("mode", mode.name)
                        putString("stateDirectory", directory.path)
                        // Binder duplicates this descriptor. Main's original remains main-owned.
                        if (providedTun != null) putParcelable("tun", providedTun)
                    }
                }
                val result = if (preparedInput != null) start(null)
                    else withInput(profile, settings, dial, dnsBootstrap, vpnNetworkHandle, start)
                val actualState = result.getString("status")
                check(ClientPrimaryWorkerWire.acknowledgesStart(ClientPrimaryCorePolicy.Core.parse(choiceId), actualState) &&
                    !stopping.get() && remote?.isBinderAlive == true) { "PRIMARY_WORKER_NOT_RUNNING" }
                val port=if(choiceId=="steer")ClientSteerStartMetadata.workerPort(result.get("steerProxyPort"),JSONObject(settings)) else 0
                publish(requireNotNull(actualState),proxyPort=port)
            } catch (error: Throwable) {
                requestStop()
                try { close() } catch (_: Exception) { throw CleanupPending(this) }
                throw error
            }
        }
    }

    internal var packetOwnerIsolationSupported=false
        private set
    internal var primaryOwnerIsolationSupported=false
        private set

    /** Candidate packet path: existing owner, private process and death barrier, no primary switch. */
    fun startPacket(profile: String, providedTun: ParcelFileDescriptor, dial: String, settings:String="{}",ownedBlockFixture:Boolean=false,vpnNetworkHandle:Long=0,ownerIsolation:Boolean=false) {
        offUi()
        require(!ownedBlockFixture||BuildConfig.DEBUG) {"PACKET_BLOCK_FIXTURE_DEBUG_ONLY"}
        val managed=JSONObject(settings).optInt("schema",1)==3
        require(if(managed)vpnNetworkHandle>0 else vpnNetworkHandle==0L){"PACKET_DNS_VPN_HANDLE"}
        synchronized(commandLock) {
            check(choiceId == "wg-awg" && hostPlatform != null && !stopping.get() && started.compareAndSet(false,true)) { "PACKET_WORKER_START_STATE" }
            try {
                val result = withInput(profile,settings,dial,vpnNetworkHandle=vpnNetworkHandle) { file ->
                    call("START_PACKET",25000) {
                        putString("file",file.path);putParcelable("tun",providedTun);putBoolean("ownedBlockFixture",ownedBlockFixture)
                        putBoolean("ownerIsolation",ownerIsolation)
                    }
                }
                check(result.getString("status") == "PACKET_RUNNING" && !stopping.get() && remote?.isBinderAlive == true) { "PACKET_WORKER_NOT_RUNNING" }
                check(result.getString("routeSettingsSha256")==ClientPrimaryWorkerWire.sha256(settings.toByteArray(Charsets.UTF_8))&&
                    result.get("ownedBlockFixture")==ownedBlockFixture&&result.get("managedDns")==managed&&
                    result.get("vpnNetworkHandle")==vpnNetworkHandle&&result.getBoolean("ownerIsolation")==ownerIsolation) {"PACKET_WORKER_ROUTE_ACK"}
                publish("PACKET_RUNNING")
            } catch(error: Throwable) {
                requestStop()
                try {close()} catch(_: Exception) {throw CleanupPending(this)}
                throw error
            }
        }
    }

    /** One-shot Steer native HTTPS probe. A numeric result alone is not
     * completion: this method publishes it only AFTER observed worker death.
     * Caller must retain CleanupPending.worker until retirement completes. */
    internal fun probeSteer(profile:String,spec:SteerProbeSpec,dial:String):Long {
        offUi()
        try {
            val result=synchronized(commandLock) {
                check(choiceId=="steer" && (serviceClass == ClientPrimaryProbeWorkerService::class.java ||
                    serviceClass in ClientPrimaryWorkerWire.steerProbeWorkers) && hostPlatform!=null&&
                    !stopping.get()&&started.compareAndSet(false,true)) {"STEER_PROBE_FRESH_WORKER"}
                require(RouteRules.literal(dial) is java.net.Inet4Address) {"STEER_PROBE_IPV4_DIAL"}
                val settings=spec.json().toString()
                val directory=synchronized(resourceLock) {
                    check(!stopping.get()) {"PRIMARY_WORKER_STOPPING"}
                    ClientPrimaryWorkerWire.makeRunDirectory(context).also {directories.add(it)}
                }
                publish("PROBING")
                val reply=withInput(profile,settings,dial) {file->
                    call("PROBE_STEER",spec.timeoutMs.toLong()+5000) {
                        putString("file",file.path);putString("stateDirectory",directory.path)
                    }
                }
                check(reply.getString("requestSha256")==SteerProbeSpec.requestSha(profile,settings,dial)&&
                    reply.get("latency") is Long) {"STEER_PROBE_REPLY"}
                reply.getLong("latency").also {check(it in -1..spec.timeoutMs.toLong()) {"STEER_PROBE_RESULT"}}
            }
            close()
            return result
        }catch(error:Throwable){
            requestStop()
            try {close()}catch(_:Exception){throw CleanupPending(this)}
            throw error
        }
    }
    /** Source-only private backend. Listener readiness is not target reachability,
     * DNS support, routing acceptance or permission to release this worker. */
    internal fun openSteerRoute(profile:String,spec:SteerRouteBackendSpec,dial:String):Int {
        offUi()
        synchronized(commandLock) {
            check(choiceId=="steer"&&ClientPrimaryWorkerWire.isRouteWorker(serviceClass)&&hostPlatform!=null&&
                !stopping.get()&&started.compareAndSet(false,true)) {"STEER_ROUTE_FRESH_WORKER"}
            require(RouteRules.literal(dial) is java.net.Inet4Address) {"STEER_ROUTE_IPV4_DIAL"}
            try {
                val settings=spec.json().toString()
                val directory=synchronized(resourceLock) {
                    check(!stopping.get()){ "PRIMARY_WORKER_STOPPING" }
                    ClientPrimaryWorkerWire.makeRunDirectory(context).also {directories.add(it)}
                }
                val result=withInput(profile,settings,dial) {file->
                    call("OPEN_ROUTE",25000) {
                        putString("file",file.path);putString("stateDirectory",directory.path)
                    }
                }
                check(result.getString("status")=="ROUTE_LISTENING"&&
                    result.getString("requestSha256")==SteerProbeSpec.requestSha(profile,settings,dial)&&
                    result.get("routePort") is Int&&result.getInt("routePort") in 1024..65535&&
                    !stopping.get()&&remote?.isBinderAlive==true) {"STEER_ROUTE_REPLY"}
                val port=result.getInt("routePort")
                publish("ROUTE_LISTENING",routePort=port)
                return port
            }catch(error:Throwable){
                requestStop()
                try {close()}catch(_:Exception){throw CleanupPending(this)}
                throw error
            }
        }
    }
    /** Private AF_UNIX packet role, NOT another Android VPN/TUN or a stream proxy. */
    internal fun openPacketRoute(profile:String,pipe:ParcelFileDescriptor,dial:String,
                                 relay:org.mcrf.engine.protocol.pipe.v1.PacketPipeBackend.RelayEntry?=null) {
        offUi()
        synchronized(commandLock) {
            check(choiceId=="wg-awg"&&ClientPrimaryWorkerWire.isRouteWorker(serviceClass)&&hostPlatform!=null&&
                !stopping.get()&&started.compareAndSet(false,true)){"PACKET_PIPE_FRESH_WORKER"}
            try {
                val settings=JSONObject().put("schema",1).put("destinationDns","owned_by_dispatcher").apply {
                    relay?.let {entry->put("relay",JSONObject().put("peer",entry.peerAddress()).put("port",entry.port)
                        .put("username",entry.username()).put("password",entry.password()))}
                }.toString()
                val reply=withInput(profile,settings,dial) {file->
                    call("OPEN_PACKET_ROUTE",25000){putString("file",file.path);putParcelable("pipe",pipe)}
                }
                check(reply.getString("status")=="PACKET_PIPE_STARTED"&&
                    reply.getString("requestSha256")==SteerProbeSpec.requestSha(profile,settings,dial)&&
                    !stopping.get()&&remote?.isBinderAlive==true){"PACKET_PIPE_REPLY"}
                publish("PACKET_PIPE_STARTED")
            }catch(error:Throwable){
                requestStop();try {close()}catch(_:Exception){throw CleanupPending(this)};throw error
            }
        }
    }
    internal fun attachRoutePipe(settings:String,spec:PacketRoutePipeSpec,pipe:ParcelFileDescriptor) {
        offUi()
        synchronized(commandLock) {
            check(choiceId=="singbox"&&serviceClass==ClientPrimaryWorkerService::class.java&&hostPlatform!=null&&
                !stopping.get()&&!started.get()){ "PACKET_ROUTE_DISPATCHER_PRESTART" }
            try {
                val profile=spec.json().toString()
                val prepared=prepareSingBoxSettings(settings)
                val reply=withInput(profile,prepared){file->call("ATTACH_ROUTE_PIPE",25000){putString("file",file.path);putParcelable("pipe",pipe)}}
                check(reply.getString("status")=="PACKET_ROUTE_ATTACHED"&&reply.getString("requestSha256")==SteerProbeSpec.requestSha(profile,prepared,"")&&
                    !stopping.get()&&remote?.isBinderAlive==true){"PACKET_ROUTE_PIPE_REPLY"}
            }catch(error:Throwable){requestStop();try {close()}catch(_:Exception){throw CleanupPending(this)};throw error}
        }
    }
    internal fun attachOriginalCarrier(settings:String,spec:OriginalCarrierPacketSpec,pipe:ParcelFileDescriptor,peerPid:Int,endpointGeneration:Long) {
        offUi()
        synchronized(commandLock) {
            check(choiceId=="singbox"&&serviceClass==ClientPrimaryWorkerService::class.java&&hostPlatform!=null&&
                !stopping.get()&&!started.get()&&peerPid>0&&endpointGeneration==generation){"ORIGINAL_CARRIER_PRESTART"}
            try {
                val profile=spec.json()
                val prepared=prepareSingBoxSettings(settings)
                val reply=withInput(profile,prepared){file->call("ATTACH_ORIGINAL_CARRIER",25000){
                    putString("file",file.path);putParcelable("pipe",pipe);putInt("peerPid",peerPid)
                }}
                check(reply.getString("status")=="ORIGINAL_CARRIER_ATTACHED"&&
                    reply.getString("requestSha256")==SteerProbeSpec.requestSha(profile,prepared,"")&&
                    !stopping.get()&&remote?.isBinderAlive==true){"ORIGINAL_CARRIER_REPLY"}
            }catch(error:Throwable){requestStop();try {close()}catch(_:Exception){throw CleanupPending(this)};throw error}
        }
    }
    internal fun dropRoutePipe(spec:PacketRoutePipeSpec) {
        offUi()
        check(choiceId=="singbox"&&serviceClass==ClientPrimaryWorkerService::class.java){"PACKET_ROUTE_DISPATCHER_ROLE"}
        check(call("DROP_ROUTE_PIPE",5000){putString("tag",spec.tag);putString("nonce",spec.nonce)}.getString("status")=="PACKET_ROUTE_FAILED_CLOSED"){"PACKET_ROUTE_PIPE_REPLY"}
    }
    private var bsPrepared:String?=null
    internal fun validateBs(payload:JSONObject):String {
        offUi();synchronized(commandLock){check(choiceId==BsNativeContract.CHOICE&&!started.get()&&!stopping.get()){"BS_NATIVE_VALIDATE_STATE"}
            val file=synchronized(resourceLock){check(!stopping.get());ClientPrimaryWorkerWire.writeBsInput(context,payload).also {inputs.add(it)}}
            val expected=ClientPrimaryWorkerWire.sha256(payload.toString().toByteArray(Charsets.UTF_8))
            val reply=try{call("VALIDATE_BS",20000){putString("file",file.path)}}finally{removeOwnedInput(file)}
            check(reply.getString("status")=="BS_NATIVE_VALIDATED"&&reply.getString("digest")==expected&&!stopping.get()){"BS_NATIVE_PREPARATION_ACK"}
            bsPrepared=expected;return expected
        }
    }
    internal fun startBs() {
        offUi();synchronized(commandLock){val digest=checkNotNull(bsPrepared)
            check(choiceId==BsNativeContract.CHOICE&&hostPlatform!=null&&!stopping.get()&&started.compareAndSet(false,true)){"BS_NATIVE_START_STATE"}
            try{val result=call("START_BS",70000){putString("digest",digest)}
                check(result.getString("status")=="BS_NATIVE_RUNNING"&&result.getString("digest")==digest&&!stopping.get()&&remote?.isBinderAlive==true){"BS_NATIVE_NOT_RUNNING"};publish("RUNNING")
            }catch(error:Throwable){
                requestStop();try{close()}catch(_:Exception){throw CleanupPending(this)}
                if(error.message==VkCallTurnSession.LOGIN_REQUIRED_WIRE)throw VkCallTurnSession.LoginRequired()
                if(error.message==CarrierStartupFailure.TURN_QUOTA_WIRE)throw CarrierStartupFailure.TurnQuota()
                throw error
            }
        }
    }

    /** Actual native URL test through the verified installed sing-box entry. Milliseconds. */
    fun health(tag: String, url: String, timeout: Int): Long {
        offUi()
        ClientPrimaryWorkerWire.smallString(tag, 512); ClientPrimaryWorkerWire.smallString(url, 8192)
        require(timeout in 1..30000) { "PRIMARY_WORKER_TIMEOUT" }
        val reply=call("HEALTH", timeout.toLong() + ProbeConcurrency.HEALTH_REPLY_MARGIN_MILLIS) {
            putString("tag", tag); putString("url", url); putInt("timeout", timeout)
        }
        val delay=reply.get("latency")
        check(delay is Long&&delay>=-1L){"PRIMARY_WORKER_HEALTH_REPLY"}
        return delay
    }
    internal fun trafficDiagnostic(tag:String,url:String,timeout:Int):TrafficProbeOutcome {
        offUi()
        require(choiceId == "singbox" && timeout in 1..10000)
        ClientPrimaryWorkerWire.smallString(tag,512);ClientPrimaryWorkerWire.smallString(url,8192)
        val reply = call("TRAFFIC_DIAGNOSTIC",timeout.toLong()+3000) {
            putString("tag",tag);putString("url",url);putInt("timeout",timeout)
        }
        val code = reply.getString("outcome")
        return TrafficProbeOutcome.parse(if(code == "OK")"OK:${reply.getLong("delay",-1)}" else code)
    }
    internal fun bsStartupHealth(tag:String,urls:List<String>,timeout:Int):Long {
        offUi()
        require(choiceId==BsNativeContract.CHOICE&&urls.size in 1..2&&timeout in 1..30000)
        return call("BS_STARTUP_HEALTH",timeout.toLong()+3000){
            putString("tag",ClientPrimaryWorkerWire.smallString(tag,512))
            putStringArrayList("urls",ArrayList(urls.map {ClientPrimaryWorkerWire.smallString(it,8192)}))
            putInt("timeout",timeout)
        }.getLong("latency")
    }
    internal fun xrayExitHealth(site:Int,address:String,timeout:Int):Long {
        offUi()
        require(choiceId==ClientXrayPrimaryIdentity.KIND&&site in 1..2&&timeout in 1..10000)
        return call("XRAY_EXIT_HEALTH",timeout.toLong()+2000) {
            putInt("site",site)
            putString("address",ClientPrimaryWorkerWire.smallString(address,64))
            putInt("timeout",timeout)
        }.getLong("latency",-1)
    }
    fun resetNetwork() { offUi(); call("RESET", 8000) }
    fun selectOutbound(group: String, tag: String) {
        offUi(); ClientPrimaryWorkerWire.smallString(group, 512); ClientPrimaryWorkerWire.smallString(tag, 512)
        call("SELECT", 8000) { putString("group", group); putString("tag", tag) }
    }
    fun selectedOutbound(group: String): String {
        offUi(); ClientPrimaryWorkerWire.smallString(group, 512)
        return requireNotNull(call("SELECTED", 8000) { putString("group", group) }.getString("tag"))
    }
    internal fun activeConnections():LiveConnectionSnapshot {
        offUi()
        if(choiceId !in setOf("wg-awg",BsNativeContract.CHOICE)&&ClientPrimaryCorePolicy.Core.values().none {it.id==choiceId}||serviceClass!=ClientPrimaryWorkerService::class.java)
            return LiveConnectionSnapshot.Unsupported
        return try {LiveConnectionSnapshot.read(call("ACTIVE_CONNECTIONS",2500))}
        catch(_:Exception) {LiveConnectionSnapshot.Unavailable}
    }

    fun stats(): Engine.Stats = stats { }
    internal fun stats(onStreams:(Int)->Unit): Engine.Stats {
        offUi()
        val result = call("STATS", 5000)
        if(choiceId==BsNativeContract.CHOICE)onStreams(result.getInt("streams",-1))
        fun metric(key: String): Engine.Metric = if (result.containsKey(key)) Engine.Metric.of(result.getLong(key)) else Engine.Metric.unavailable()
        return Engine.Stats(metric("tx"), metric("rx"), metric("blocked"))
    }

    /** Safe from any thread; wake blocking calls immediately. close() still must be awaited. */
    fun requestStop() {
        if (!publication.stop()) return
        failPending("PRIMARY_WORKER_STOPPING")
        val target = remote ?: return
        if (!handshake || !target.isBinderAlive) return
        try {
            send(target, "STOP", object : ResultReceiver(null) {}, Bundle())
        } catch (_: Exception) {
            if (!target.isBinderAlive) observedDeath()
        }
    }

    /** Returns only after actual Binder death, main onDeath cleanup, unbind and usage release.
     * On an unverifiable/unresponsive process, throws while retaining binding/lease until death.
     * Idempotent and concurrent-safe; does not hold commandLock while waiting for native shutdown.
     */
    override fun close() {
        offUi()
        requestStop()
        var interrupted = Thread.interrupted()
        try {
            fun waitForDeath(timeout: Long): Boolean {
                val deadline = System.nanoTime() + timeout * 1_000_000
                while (true) {
                    val remaining = deadline - System.nanoTime()
                    if (remaining <= 0) return dead.count == 0L
                    try { return dead.await(remaining, TimeUnit.NANOSECONDS) }
                    catch (_: InterruptedException) { interrupted = true }
                }
            }
            if (waitForDeath(6000)) return
            val target = remote
            // isBinderAlive may turn false before its death callback gets scheduled.
            if (handshake && target != null && !target.isBinderAlive) observedDeath()
            if (dead.count == 0L) return
            if (handshake && target?.isBinderAlive == true && verifiedProcess()) Process.killProcess(pid)
            if (!waitForDeath(4000)) throw IllegalStateException("PRIMARY_WORKER_DEATH_TIMEOUT_LEASE_RETAINED")
        } finally { if (interrupted) Thread.currentThread().interrupt() }
    }

    private fun verifiedProcess(): Boolean = try {
        pid > 0 && pid != Process.myPid() && Os.stat("/proc/$pid").st_uid == Process.myUid() &&
            File("/proc/$pid/cmdline").inputStream().use { input ->
                val bytes = ByteArray(1024); val size = input.read(bytes)
                size > 0 && String(bytes, 0, size, Charsets.UTF_8).substringBefore('\u0000') == processName
            } && processBirth != null && birth(pid) == processBirth
    } catch (_: Exception) { false }

    private fun call(command: String, timeout: Long, fields: Bundle.() -> Unit = {}): Bundle {
        check(!stopping.get()) { "PRIMARY_WORKER_STOPPING" }
        val target = requireNotNull(remote) { "PRIMARY_WORKER_NOT_CONNECTED" }
        val observational = command in setOf("TRAFFIC_DIAGNOSTIC","ACTIVE_CONNECTIONS","XRAY_EXIT_HEALTH") ||
            (command == "HEALTH" && serviceClass == ClientPrimaryProbeWorkerService::class.java)
        val future = CompletableFuture<Bundle>()
        pending.add(future)
        try {
            if (stopping.get()) throw IllegalStateException("PRIMARY_WORKER_STOPPING")
            val receiver = object : ResultReceiver(null) {
                override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
                    if (resultData == null || resultData.getLong("generation") != generation) {
                        future.completeExceptionally(IllegalStateException("PRIMARY_WORKER_STALE_REPLY")); return
                    }
                    val error = resultData.getString("error")
                    if (error != null) future.completeExceptionally(IllegalStateException(safeError(error)))
                    else future.complete(resultData)
                }
            }
            send(target, command, receiver, Bundle().apply(fields))
            return try { future.get(timeout, TimeUnit.MILLISECONDS) }
            catch (_: TimeoutException) {
                // A timed-out observation cannot retire the working VPN or the
                // shared probe worker. Their owners keep the native stop deadline.
                if(!observational)requestStop()
                throw IllegalStateException("PRIMARY_WORKER_COMMAND_TIMEOUT")
            } catch (error: ExecutionException) {
                throw IllegalStateException(safeError(error.cause?.message))
            } catch (_: InterruptedException) {
                if(!observational)requestStop()
                Thread.currentThread().interrupt()
                throw IllegalStateException("PRIMARY_WORKER_INTERRUPTED")
            }
        } catch (error: android.os.RemoteException) {
            if (!target.isBinderAlive) observedDeath()
            throw IllegalStateException("PRIMARY_WORKER_IPC_DIED")
        } finally { pending.remove(future) }
    }

    private fun send(target: IBinder, command: String, receiver: ResultReceiver, fields: Bundle) {
        fields.putString("command", command); fields.putLong("generation", generation); fields.putParcelable("receiver", receiver)
        // Oneway Binder calls deliberately have no caller PID. The kernel-backed owner
        // capability from the synchronous handshake authenticates every queued command.
        fields.putBinder("owner", owner)
        val parcel = Parcel.obtain()
        try {
            parcel.writeInterfaceToken(ClientPrimaryWorkerWire.DESCRIPTOR); parcel.writeBundle(fields)
            check(target.transact(ClientPrimaryWorkerWire.TRANSACTION, parcel, null, IBinder.FLAG_ONEWAY)) { "PRIMARY_WORKER_IPC_REJECTED" }
        } finally { parcel.recycle() }
    }

    private inline fun <T> withInput(profile: String, settings: String, dial: String = "",
                                   dnsBootstrap: Array<String> = emptyArray(), vpnNetworkHandle: Long = 0,
                                   work: (File) -> T): T {
        val singBox = choiceId == "singbox"
        val prepared = if (singBox) prepareSingBoxSettings(settings) else settings
        require(profile.length.toLong() + prepared.length <= ClientPrimaryWorkerWire.inputLimit(singBox) &&
            dial.length <= 1024 && dnsBootstrap.size <= 8 && dnsBootstrap.all { it.length <= 1024 }) { "PRIMARY_WORKER_INPUT_SIZE" }
        val file = synchronized(resourceLock) {
            check(!stopping.get()) { "PRIMARY_WORKER_STOPPING" }
            ClientPrimaryWorkerWire.writeInput(context, JSONObject().put("profile", profile).put("settings", prepared)
                .put("dial", dial).put("dnsBootstrap", JSONArray(dnsBootstrap.toList())).put("vpnNetworkHandle", vpnNetworkHandle), singBox)
                .also { inputs.add(it) }
        }
        try { return work(file) }
        finally { removeOwnedInput(file) }
    }

    private fun prepareSingBoxSettings(settings: String): String {
        if (settings.length <= SingBoxLargeRuleSets.ENVELOPE_LIMIT / 3) return settings
        require(settings.length <= ClientPrimaryWorkerWire.MAX_SINGBOX_SETTINGS) { "PRIMARY_CORE_CONFIG_SIZE" }
        val bytes = settings.toByteArray(Charsets.UTF_8)
        if (bytes.size <= SingBoxLargeRuleSets.ENVELOPE_LIMIT) return settings
        require(bytes.size <= ClientPrimaryWorkerWire.MAX_SINGBOX_SETTINGS) { "PRIMARY_CORE_CONFIG_SIZE" }
        val inputHash = ClientPrimaryWorkerWire.sha256(bytes)
        return compactSingBoxSettings.getOrPut(inputHash) {
            var directory: File? = null
            try {
                SingBoxLargeRuleSets.compact(settings) { index, source ->
                    synchronized(resourceLock) {
                        check(!stopping.get()) { "PRIMARY_WORKER_STOPPING" }
                        val root = directory ?: ClientPrimaryWorkerWire.makeRunDirectory(context).also {
                            directories.add(it)
                            directory = it
                        }
                        val file = File(root, "rules-$index.json")
                        try {
                            val flags = OsConstants.O_WRONLY or OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_NOFOLLOW
                            val fd = Os.open(file.path, flags, 0x180)
                            FileOutputStream(fd).use { out -> out.write(source) }
                        } catch (_: Exception) {
                            throw IllegalStateException("PRIMARY_CORE_RULE_SOURCE_WRITE")
                        }
                        file.path
                    }
                }
            } catch (error: Exception) {
                // No command has seen these paths. Published sources are instead retired
                // by the standard verified worker-death barrier, including forced exits.
                synchronized(resourceLock) {
                    directory?.let { root ->
                        ClientPrimaryWorkerWire.removeRunDirectory(context, root)
                        if (!java.nio.file.Files.exists(root.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) directories.remove(root)
                    }
                }
                if (error is JSONException) throw IllegalArgumentException("PRIMARY_CORE_CONFIG_ENVELOPE")
                throw error
            }
        }
    }

    private fun removeOwnedInput(file:File) {
        ClientPrimaryWorkerWire.removeInput(context,file)
        if(!java.nio.file.Files.exists(file.toPath(),java.nio.file.LinkOption.NOFOLLOW_LINKS))inputs.remove(file)
    }

    private fun failPending(code: String) { pending.forEach { it.completeExceptionally(IllegalStateException(code)) } }

    private fun observedDeath() = retireOwnedResources(true)

    /** notifyDeath=false is allowed only before INIT/verified handshake: no
     * native run was admitted. Resource release still requires real cleanup. */
    private fun retireOwnedResources(notifyDeath:Boolean) {
        if (!publication.retire()) return
        failPending("PRIMARY_WORKER_DIED")
        // Never run main cleanup inside the platform's Binder callback stack.
        Thread({
            var interrupted=Thread.interrupted()
            val cleanup=ClientPrimaryRetirement<Unit>(Unit,requestStop={},
                retireCallbacks={(hostPlatform as? AutoCloseable)?.close()},
                closeOwner={
                    synchronized(resourceLock) {
                        inputs.toList().forEach {file->removeOwnedInput(file);check(file !in inputs) {"PRIMARY_INPUT_CLEANUP_PENDING"}}
                        directories.toList().forEach {file->
                            ClientPrimaryWorkerWire.removeRunDirectory(context,file)
                            check(!java.nio.file.Files.exists(file.toPath(),java.nio.file.LinkOption.NOFOLLOW_LINKS)) {"PRIMARY_DIRECTORY_CLEANUP_PENDING"}
                            directories.remove(file)
                        }
                    }
                },dependents=listOf(
                    {
                        boundReady.await()
                        if(bound){
                            try {context.unbindService(connection)}catch(_:IllegalArgumentException){/* Already unbound is idempotent. */}
                            bound=false
                        }
                        try{remote?.unlinkToDeath(deathRecipient,0)}catch(_:java.util.NoSuchElementException){/* Dead recipient already removed. */}
                    },
                    {usage.close()},
                    {probeLease?.close()},
                    {if(notifyDeath)try{onDeath()}catch(_:Throwable){/* Notification only; exact platform/resources are already retired. */}}
                ),completed={slots.remove(slot,this)})
            try {
                while(!cleanup.attempt()) {
                    if(Thread.interrupted())interrupted=true
                    try{Thread.sleep(cleanup.retryDelayMillis())}catch(_:InterruptedException){interrupted=true}
                }
                dead.countDown() // After the retirement registry also dropped its pending entry.
            }finally{if(interrupted)Thread.currentThread().interrupt()}
        }, "mcrf-primary-death").start()
    }

    private fun bindAndInitialize(digest: String, xrayPin: ClientXrayPrimaryIdentity.Pin?) {
        val info = context.packageManager.getServiceInfo(ComponentName(context, serviceClass), 0)
        check(!info.exported && info.enabled && info.applicationInfo.uid == Process.myUid() && info.processName == processName &&
            processName != android.app.Application.getProcessName()) { "PRIMARY_WORKER_MANIFEST_PROCESS" }
        try {
            // The live VPN worker is part of the foreground connection, not an
            // unrelated cached package. Probe workers retain ordinary binding.
            val priority=if(serviceClass==ClientPrimaryWorkerService::class.java||ClientPrimaryWorkerWire.isRouteWorker(serviceClass))Context.BIND_IMPORTANT else 0
            bound = context.bindService(Intent(context, serviceClass), connection, Context.BIND_AUTO_CREATE or priority)
            check(bound) { "PRIMARY_WORKER_BIND_FAILED" }
        } finally { boundReady.countDown() }
        val target = try { connected.get(8000, TimeUnit.MILLISECONDS) }
            catch (_: Exception) { throw IllegalStateException("PRIMARY_WORKER_BIND_TIMEOUT") }
        remote = target
        val request = Parcel.obtain(); val reply = Parcel.obtain()
        try {
            request.writeInterfaceToken(ClientPrimaryWorkerWire.DESCRIPTOR)
            request.writeBundle(Bundle().apply { putString("command", "BIND"); putBinder("owner", owner); putLong("generation", generation) })
            check(target.transact(ClientPrimaryWorkerWire.TRANSACTION, request, reply, 0)) { "PRIMARY_WORKER_HANDSHAKE" }
            reply.readException()
            val result = requireNotNull(reply.readBundle(javaClass.classLoader))
            pid = result.getInt("pid", -1)
            check(result.getInt("uid", -1) == Process.myUid() && result.getString("process") == processName &&
                result.getLong("generation") == generation && pid > 0 && pid != Process.myPid()) { "PRIMARY_WORKER_PID_IDENTITY" }
            // The authenticated worker can read /proc/self even when Android
            // hides sibling /proc entries. This proof never authorizes PID kills.
            val selfBirth = result.getString("birth")
            check(ClientPrimaryIdentityProof.validSelfProof(result.getString("identity"), selfBirth)) { "PRIMARY_WORKER_PID_IDENTITY" }
            processBirth = selfBirth
            handshake = true
            try { target.linkToDeath(deathRecipient, 0) }
            catch (_: android.os.RemoteException) { observedDeath(); throw IllegalStateException("PRIMARY_WORKER_DIED") }
        } finally { request.recycle(); reply.recycle() }
        val initialized=call(when(choiceId){BsNativeContract.CHOICE->"INIT_BS";"wg-awg"->"INIT_PACKET";else->"INIT"}, 20000) {
            putString("choice", choiceId); putString("apkSha256", digest)
            xrayPin?.let {
                putLong("artifactVersion", it.versionCode)
                putString("sourceCommit", it.sourceCommit)
                putString("sourceSha256", it.sourceSha256)
                putStringArrayList("artifactAbis", ArrayList(it.abis))
            }
            hostPlatform?.let { putBinder("platform", ClientPrimaryPlatformBinder.stub(it, generation)) }
        }
        packetOwnerIsolationSupported=choiceId=="wg-awg"&&initialized.getBoolean("ownerIsolation")
        primaryOwnerIsolationSupported=initialized.getBoolean("vpnOwnerIsolation")
        publish("READY")
    }

    private fun abandonBeforeHandshake() {
        // INIT cannot run before a verified handshake. No native code/worker lease exists yet.
        boundReady.countDown()
        check(!handshake) {"PRIMARY_HANDSHAKE_ALREADY_ADMITTED"}
        retireOwnedResources(false)
        var interrupted=Thread.interrupted()
        try {while(dead.count!=0L)try{dead.await()}catch(_:InterruptedException){interrupted=true}}
        finally{if(interrupted)Thread.currentThread().interrupt()}
    }

    companion object {
        private val slots = ConcurrentHashMap<String, ClientPrimaryWorker>()
        /** Each close retains its verified Binder/process owner until real death. */
        internal fun stopAllOwned():Int {
            offUi()
            val owners=slots.values.toList().distinct()
            owners.forEach {it.requestStop()}
            var failure:Exception?=null
            owners.forEach {try {it.close()}catch(error:Exception){if(failure==null)failure=error else failure?.addSuppressed(error)}}
            failure?.let {throw it}
            return owners.size
        }
        private fun offUi() { check(Looper.myLooper() != Looper.getMainLooper()) { "PRIMARY_WORKER_OFF_UI_REQUIRED" } }
        private fun safeError(code: String?): String = if (code != null && code.matches(Regex("PRIMARY_[A-Z0-9_]{1,96}"))) code else "PRIMARY_WORKER_FAILED"
        private fun birth(pid: Int): String {
            val stat = File("/proc/$pid/stat").readText()
            return stat.substringAfterLast(") ").split(' ')[19]
        }

        /** platform=null permits preflight only. expectedApkSha256 may pin a durable verified receipt.
         * Otherwise pin the installed same-signer snapshot
         * inspected under this lease; the worker independently verifies those exact bytes again.
         * The exact AutoCloseable host platform is retired after real death,
         * before file/binding/lease release. onDeath is then a notification only;
         * it must not close resources belonging to a newer run or block on close().
         */
        @JvmStatic @JvmOverloads
        fun connect(context: Context, choiceId: String, generation: Long, platform: Platform? = null,
                    serviceClass: Class<out ClientPrimaryWorkerService> = ClientPrimaryWorkerService::class.java,
                    expectedApkSha256: String? = null, onDeath: () -> Unit = {}): ClientPrimaryWorker {
            ClientPrimaryCorePolicy.Core.parse(choiceId)
            return connectOwned(context,choiceId,generation,platform,serviceClass,expectedApkSha256,onDeath,false)
        }

        internal fun connectBs(context:Context,generation:Long,platform:Platform?,expectedApkSha256:String,
                               validationOnly:Boolean=false,onDeath:()->Unit={}):ClientPrimaryWorker {
            require(if(validationOnly)platform==null else platform!=null){"BS_NATIVE_VALIDATION_PLATFORM"}
            return connectOwned(context,BsNativeContract.CHOICE,generation,platform,
                if(validationOnly)ClientPrimaryValidationWorkerService::class.java else ClientPrimaryWorkerService::class.java,
                expectedApkSha256,onDeath,false,true)
        }

        fun connectPacket(context: Context, generation: Long, platform: Platform, expectedApkSha256: String,
                          onDeath: () -> Unit = {}): ClientPrimaryWorker =
            connectOwned(context,"wg-awg",generation,platform,ClientPrimaryWorkerService::class.java,expectedApkSha256,onDeath,true)

        internal fun connectRoute(context:Context,generation:Long,platform:Platform,expectedApkSha256:String,
                                  slot:Int,onDeath:()->Unit={}):ClientPrimaryWorker {
            require(slot in ClientPrimaryWorkerWire.routeWorkers.indices){"STEER_ROUTE_SLOT"}
            return connectOwned(context,"steer",generation,platform,ClientPrimaryWorkerWire.routeWorkers[slot],expectedApkSha256,onDeath,false)
        }

        internal fun connectPacketRoute(context:Context,generation:Long,platform:Platform,expectedApkSha256:String,
                                        slot:Int,onDeath:()->Unit={}):ClientPrimaryWorker {
            require(slot in ClientPrimaryWorkerWire.routeWorkers.indices){"PACKET_PIPE_SLOT"}
            return connectOwned(context,"wg-awg",generation,platform,ClientPrimaryWorkerWire.routeWorkers[slot],expectedApkSha256,onDeath,true)
        }

        internal fun availableRouteSlot(candidates:List<Int>):Int = candidates.firstOrNull {slot->
            slot in ClientPrimaryWorkerWire.routeWorkers.indices && !slots.containsKey(ClientPrimaryWorkerWire.routeWorkers[slot].name)
        }?:error("PRIMARY_WORKER_COMPONENT_BUSY")

        internal fun connectXray(context: Context, generation: Long, pin: ClientXrayPrimaryIdentity.Pin,
                                 platform: Platform? = null, onDeath: () -> Unit = {}): ClientPrimaryWorker =
            connectOwned(context, ClientPrimaryCorePolicy.Core.XRAY.id, generation, platform,
                if (platform == null) ClientPrimaryValidationWorkerService::class.java else ClientPrimaryWorkerService::class.java,
                pin.apkSha256, onDeath, false, xrayPin = pin)

        private fun connectOwned(context: Context, choiceId: String, generation: Long, platform: Platform?,
                    serviceClass: Class<out ClientPrimaryWorkerService>, expectedApkSha256: String?,
                    onDeath: () -> Unit, packet: Boolean,bs:Boolean=false,
                    xrayPin: ClientXrayPrimaryIdentity.Pin? = null): ClientPrimaryWorker {
            offUi()
            val recoveryTicket=EngineProcessRecovery.ticket()
            require(generation > 0) { "PRIMARY_WORKER_GENERATION" }
            val app = context.applicationContext
            val core = if(packet||bs) null else ClientPrimaryCorePolicy.Core.parse(choiceId)
            check((core == ClientPrimaryCorePolicy.Core.XRAY) == (xrayPin != null)) { "XRAY_PRIMARY_PIN_REQUIRED" }
            require(!bs||!packet&&choiceId==BsNativeContract.CHOICE&&serviceClass in setOf(ClientPrimaryWorkerService::class.java,ClientPrimaryValidationWorkerService::class.java)){"BS_NATIVE_WORKER_ROLE"}
            ClientPrimaryWorkerWire.processSuffix(serviceClass)
            // Dedicated probe slots are owned exclusively by :probe. The shared
            // :primaryProbe component still needs its cross-process file lease.
            require(serviceClass !in ClientPrimaryWorkerWire.steerProbeWorkers ||
                choiceId == "steer" && platform != null && expectedApkSha256 != null &&
                android.app.Application.getProcessName() == app.packageName + ":probe") { "STEER_PROBE_WORKER_ROLE" }
            require(!ClientPrimaryWorkerWire.isRouteWorker(serviceClass)||
                (platform!=null&&expectedApkSha256!=null&&((packet&&choiceId=="wg-awg")||(!packet&&choiceId=="steer")))) {"ROUTE_WORKER_ROLE"}
            val lease = EngineUpdateGate.acquireUsage(app) ?: throw IllegalStateException("PRIMARY_CORE_UPDATE_BUSY")
            var session: ClientPrimaryWorker? = null
            var probeLease:AutoCloseable?=null
            try {
                if(serviceClass==ClientPrimaryProbeWorkerService::class.java)
                    probeLease=ClientPrimaryProbeLease.acquire(app.noBackupFilesDir)
                val digest = if (xrayPin != null) xrayPin.apkSha256 else if(bs) BsNativeContract.workerPin(app,requireNotNull(expectedApkSha256)) else {
                    val info=if(packet) app.packageManager.getApplicationInfo(ClientPacketBackendLoader.PACKAGE,0)
                        else EngineUpdatePrimary.installation(app, requireNotNull(core).kind)
                    ClientPrimaryWorkerWire.hashFile(File(info.sourceDir).canonicalFile)
                }
                require(expectedApkSha256 == null || expectedApkSha256.matches(Regex("[0-9a-fA-F]{64}")) &&
                    digest.equals(expectedApkSha256, true)) { "PRIMARY_CORE_APK_HASH" }
                val worker = ClientPrimaryWorker(app, choiceId, generation, platform, serviceClass, lease, probeLease, onDeath)
                check(slots.putIfAbsent(serviceClass.name, worker) == null) { "PRIMARY_WORKER_COMPONENT_BUSY" }
                session = worker
                worker.bindAndInitialize(digest, xrayPin)
                check(EngineProcessRecovery.permits(recoveryTicket)){"PRIMARY_WORKER_RECOVERY_CANCELLED"}
                return worker
            } catch (error: Throwable) {
                val worker = session
                if (worker == null) try {probeLease?.close()} finally {lease.close()}
                else if (worker.handshake) {
                    // Preflight/editor callers have no external resource bundle
                    // to adopt a failed connect's owner. Keep it on this stack
                    // and in the shared barrier until real death is observed.
                    val retirement=ClientPrimaryRetirement(worker,
                        requestStop={worker.requestStop()},
                        retireCallbacks={(platform as? ClientPrimaryPlatformLifetime)?.close()},
                        closeOwner={it.close()},dependents=emptyList(),completed={})
                    var interrupted=Thread.interrupted()
                    try {
                        while(!retirement.attempt()){
                            try{Thread.sleep(retirement.retryDelayMillis())}catch(_:InterruptedException){interrupted=true}
                        }
                    }finally{if(interrupted)Thread.currentThread().interrupt()}
                }
                else worker.abandonBeforeHandshake()
                throw IllegalStateException(safeError(error.message))
            }
        }
    }
}
