package org.mcrf.client

import android.app.Application
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.ResultReceiver
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import org.json.JSONObject
import org.mcrf.engine.spi.v1.Engine
import org.mcrf.engine.spi.v1.Platform
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Bound, same-UID service. Main must declare each component in its own private process.
 * Binding alone never resolves or constructs a module. One owner and one native run per process.
 * No native exception text, native logs, profile, URL or configuration is sent to main.
 */
open class ClientPrimaryWorkerService : Service() {
    private val lifecycle = Executors.newSingleThreadExecutor { Thread(it, "mcrf-primary-run") }
    private val controlThreads:Int=ProbeConcurrency.controls(javaClass==ClientPrimaryProbeWorkerService::class.java)
    private val controls = ThreadPoolExecutor(controlThreads, controlThreads, 0, TimeUnit.MILLISECONDS,
        ArrayBlockingQueue<Runnable>(16), { Thread(it, "mcrf-primary-control") })
    private val packetDiagnostics=ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,
        ArrayBlockingQueue<Runnable>(64),{Thread(it,"mcrf-packet-diagnostics")})
    private val stopping = AtomicBoolean()
    private val validatedInput=WorkerValidationCache<Pair<Engine.Validation,String?>>()
    private val preparedStart = WorkerPreparedStart<JSONObject>()
    private val retired = AtomicBoolean()
    private val reaperArmed = AtomicBoolean()
    private val claimed = AtomicBoolean()
    private val runClaimed = AtomicBoolean()
    private val lock = Any()
    @Volatile private var owner: IBinder? = null
    @Volatile private var ownerPid = -1
    @Volatile private var generation = 0L
    @Volatile private var engine: Engine? = null
    @Volatile private var bsBackend:BsNativeWorkerBackend?=null
    @Volatile private var packetBackend: org.mcrf.engine.protocol.v1.PacketBackend? = null
    private var packetRouteAdmission=PacketRouteEnvelope.Admission.LEGACY_IP
    private var packetManagedDnsAdmission=false
    private var packetPipeAllowed=false
    private var packetRelayAllowed=false
    @Volatile private var packetDns:PacketManagedDnsRuntime?=null
    @Volatile private var platform: Platform? = null
    @Volatile private var running = false
    @Volatile private var core: ClientPrimaryCorePolicy.Core? = null
    // Intentionally retained until process death; the OS releases the worker's shared lock.
    private var usage: EngineUpdateGate.Usage? = null
    private var providedTun: ParcelFileDescriptor? = null
    private var stateDirectory: File? = null
    private var runReceiver: ResultReceiver? = null
    private val runningSent = AtomicBoolean()
    private val ownerDeath = IBinder.DeathRecipient { stopWorker() }

    override fun onCreate() {
        super.onCreate()
        val component = android.content.ComponentName(this, javaClass)
        val info = packageManager.getServiceInfo(component, 0)
        val expected = ClientPrimaryWorkerWire.processSuffix(javaClass)
        check(!info.exported && info.applicationInfo.uid == Process.myUid() &&
            info.processName == packageName + expected && Application.getProcessName() == info.processName &&
            processClaim.compareAndSet(false, true)) { "PRIMARY_WORKER_PRIVATE_PROCESS_REQUIRED" }
    }

    override fun onBind(intent: Intent?): IBinder = endpoint
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY
    override fun onUnbind(intent: Intent?): Boolean { stopWorker(); return false }
    override fun onDestroy() { stopWorker(); super.onDestroy() }

    private val endpoint = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == INTERFACE_TRANSACTION) { reply?.writeString(ClientPrimaryWorkerWire.DESCRIPTOR); return true }
            if (code != ClientPrimaryWorkerWire.TRANSACTION) return super.onTransact(code, data, reply, flags)
            if (Binder.getCallingUid() != Process.myUid() || Binder.getCallingPid() == Process.myPid())
                throw SecurityException("PRIMARY_WORKER_UID")
            require(data.dataSize() <= 64 * 1024) { "PRIMARY_WORKER_IPC_SIZE" }
            data.enforceInterface(ClientPrimaryWorkerWire.DESCRIPTOR)
            val caller = Binder.getCallingPid()
            val input = data.readBundle(this@ClientPrimaryWorkerService.javaClass.classLoader) ?: throw IllegalArgumentException("PRIMARY_WORKER_IPC")
            if (input.getString("command") == "BIND") {
                check(flags and IBinder.FLAG_ONEWAY == 0 && caller > 0) { "PRIMARY_WORKER_HANDSHAKE_SYNC_REQUIRED" }
                val host = input.getBinder("owner") ?: throw IllegalArgumentException("PRIMARY_WORKER_OWNER")
                val gen = input.getLong("generation")
                synchronized(lock) {
                    check(gen > 0 && !stopping.get() && claimed.compareAndSet(false, true)) { "PRIMARY_WORKER_FRESH_REQUIRED" }
                    owner = host; ownerPid = caller; generation = gen
                    try { host.linkToDeath(ownerDeath, 0) } catch (_: Exception) { stopWorker(); throw IllegalStateException("PRIMARY_WORKER_OWNER_DEAD") }
                }
                reply?.writeNoException()
                reply?.writeBundle(Bundle().apply {
                    putInt("pid", Process.myPid()); putInt("uid", Process.myUid())
                    putString("process", Application.getProcessName()); putLong("generation", gen)
                    putString("identity", "private-binder-self-v1")
                    putString("birth", ClientPrimaryIdentityProof.parseBirth(java.io.File("/proc/self/stat").readText()))
                })
                return true
            }
            // getCallingPid() is zero for FLAG_ONEWAY; never weaken this to a PID==0
            // exception alone. Require the exact Binder capability plus generation and UID.
            check(ClientPrimaryWorkerWire.commandOwner(caller,ownerPid,flags and IBinder.FLAG_ONEWAY != 0,
                owner != null && input.getBinder("owner") == owner,input.getLong("generation"),generation)) { "PRIMARY_WORKER_OWNER" }
            val receiver = input.getParcelable<ResultReceiver>("receiver")
                ?: throw IllegalArgumentException("PRIMARY_WORKER_RECEIVER")
            if (input.getString("command") == "STOP") {
                closeReceived(input)
                stopWorker()
                respond(receiver, Bundle().apply { putString("status", "STOP_REQUESTED") })
                return true
            }
            if (stopping.get()) { closeReceived(input);fail(receiver, "PRIMARY_WORKER_STOPPING"); return true }
            // Binder threads only authenticate/enqueue; slow native work never occupies them.
            val command = input.getString("command")
            if(this@ClientPrimaryWorkerService.javaClass==ClientPrimaryBootstrapWorkerService::class.java&&!ClientPrimaryWorkerWire.bootstrapCommand(command)){
                closeReceived(input);fail(receiver,"BOOTSTRAP_WORKER_ROLE");stopWorker();return true
            }
            if(this@ClientPrimaryWorkerService.javaClass==ClientPrimaryValidationWorkerService::class.java&&
                (!ClientPrimaryWorkerWire.validationCommand(command,core == ClientPrimaryCorePolicy.Core.XRAY)||
                    command in setOf("INIT","INIT_BS")&&input.containsKey("platform"))){
                closeReceived(input);fail(receiver,"VALIDATION_WORKER_ROLE");stopWorker();return true
            }
            if (this@ClientPrimaryWorkerService.javaClass in ClientPrimaryWorkerWire.steerProbeWorkers &&
                !ClientPrimaryWorkerWire.steerProbeCommand(command)) {
                closeReceived(input);fail(receiver,"STEER_PROBE_WORKER_ROLE");stopWorker();return true
            }
            if (ClientPrimaryWorkerWire.isRouteWorker(this@ClientPrimaryWorkerService.javaClass) && command !in setOf("INIT","INIT_PACKET","OPEN_ROUTE","OPEN_PACKET_ROUTE")) {
                closeReceived(input);fail(receiver,"ROUTE_WORKER_ROLE");stopWorker();return true
            }
            val task = Runnable {
                try {
                    check(!stopping.get()) { "PRIMARY_WORKER_STOPPING" }
                    when (command) {
                        "INIT" -> initialize(input, receiver)
                        "INIT_BS" -> initializeBs(input,receiver)
                        "VALIDATE_BS" -> validateBs(input,receiver)
                        "START_BS" -> runBs(input,receiver)
                        "INIT_PACKET" -> initializePacket(input, receiver)
                        "START_PACKET" -> runPacket(input, receiver)
                        "VALIDATE" -> validateInput(input, receiver)
                        "PLAN" -> planInput(input, receiver)
                        "START" -> runInput(input, receiver)
                        "PROBE_STEER" -> probeSteerInput(input, receiver)
                        "OPEN_ROUTE" -> openSteerRoute(input, receiver)
                        "OPEN_PACKET_ROUTE" -> openPacketRoute(input,receiver)
                        "ATTACH_ROUTE_PIPE" -> attachRoutePipe(input,receiver)
                        "ATTACH_ORIGINAL_CARRIER" -> attachRoutePipe(input,receiver,true)
                        else -> control(input, receiver)
                    }
                } catch (error: Throwable) {
                    debugFailure(command.orEmpty(),error)
                    fail(receiver, if (error is org.mcrf.engine.protocol.v1.PacketBackend.InvalidTun) "PACKET_NATIVE_TUN_REJECTED"
                        else ClientPrimaryPreparationFailure.wireCode(error,if (command in setOf("INIT", "INIT_PACKET")) "PRIMARY_CORE_LOAD_FAILED" else "PRIMARY_WORKER_COMMAND_FAILED"))
                    if (command in setOf("INIT", "START", "INIT_BS", "START_BS", "INIT_PACKET", "START_PACKET", "PROBE_STEER", "OPEN_ROUTE", "OPEN_PACKET_ROUTE", "ATTACH_ROUTE_PIPE", "ATTACH_ORIGINAL_CARRIER")) stopWorker()
                } finally {
                    // A rejected or malformed START must close its received duplicate too.
                    closeReceived(input)
                }
            }
            try {
                if (command in setOf("INIT", "VALIDATE", "PLAN", "START", "INIT_BS", "VALIDATE_BS", "START_BS", "INIT_PACKET", "START_PACKET", "PROBE_STEER", "OPEN_ROUTE", "OPEN_PACKET_ROUTE", "ATTACH_ROUTE_PIPE", "ATTACH_ORIGINAL_CARRIER")) lifecycle.execute(task) else controls.execute(task)
            } catch (_: RuntimeException) {
                closeReceived(input)
                fail(receiver, "PRIMARY_WORKER_BUSY")
            }
            return true
        }
    }

    private fun closeReceived(input:Bundle) {
        for(key in listOf("tun","pipe"))try {input.getParcelable<ParcelFileDescriptor>(key)?.close()}catch(_:Exception){}
    }

    private fun initialize(input: Bundle, receiver: ResultReceiver) {
        check(engine == null && bsBackend==null && packetBackend == null && core == null && !runClaimed.get()) { "PRIMARY_WORKER_FRESH_REQUIRED" }
        usage = EngineUpdateGate.acquireUsage(this) ?: throw IllegalStateException("PRIMARY_CORE_UPDATE_BUSY")
        val selected = ClientPrimaryCorePolicy.Core.parse(input.getString("choice").orEmpty())
        check(javaClass!=ClientPrimaryBootstrapWorkerService::class.java||selected==ClientPrimaryCorePolicy.Core.SINGBOX){"BOOTSTRAP_WORKER_ROLE"}
        check(javaClass !in ClientPrimaryWorkerWire.steerProbeWorkers ||
            selected == ClientPrimaryCorePolicy.Core.STEER && input.containsKey("platform")) { "STEER_PROBE_WORKER_ROLE" }
        check(!ClientPrimaryWorkerWire.isRouteWorker(javaClass)||selected==ClientPrimaryCorePolicy.Core.STEER) {"STEER_ROUTE_WORKER_ROLE"}
        if (selected == ClientPrimaryCorePolicy.Core.XRAY) {
            check(javaClass == ClientPrimaryWorkerService::class.java && input.containsKey("platform") ||
                javaClass == ClientPrimaryValidationWorkerService::class.java && !input.containsKey("platform")) {
                "XRAY_PRIMARY_WORKER_ROLE"
            }
            val abis = requireNotNull(input.getStringArrayList("artifactAbis"))
            check(abis.size in 1..2 && abis.distinct().size == abis.size) { "XRAY_PRIMARY_ABI_METADATA" }
            val pin = ClientXrayPrimaryIdentity.Pin(
                input.getString("apkSha256").orEmpty(), input.getLong("artifactVersion"),
                input.getString("sourceCommit").orEmpty(), input.getString("sourceSha256").orEmpty(), abis.toSet(),
            )
            engine = ClientXrayPrimaryLoader.load(this, pin)
            core = selected
            input.getBinder("platform")?.let { platform = ClientPrimaryPlatformBinder.proxy(it, generation) }
            check(!stopping.get()) { "PRIMARY_WORKER_STOPPING" }
            respond(receiver, Bundle().apply { putLong("version", pin.versionCode); putBoolean("vpnOwnerIsolation", false) })
            return
        }
        val contract = EngineUpdatePrimary.contract(selected.kind)
        EngineUpdatePrimary.installation(this, selected.kind)
        val resolved = ClientPrimaryCoreLoader.resolve(this, selected, contract.api, input.getString("apkSha256").orEmpty())
        // Loader checks sing-box's JNI classes. Apply the same child identity requirement to Steer.
        if (selected == ClientPrimaryCorePolicy.Core.STEER)
            check(Class.forName("org.steer.core.SteerCore", false, resolved.loader).classLoader === resolved.loader) { "PRIMARY_CORE_NATIVE_CLASSLOADER" }
        core = selected
        engine = ClientPrimaryCoreLoader.instantiate(resolved, this) as Engine
        input.getBinder("platform")?.let { platform = ClientPrimaryPlatformBinder.proxy(it, generation) }
        check(!stopping.get()) { "PRIMARY_WORKER_STOPPING" }
        val capabilities=JSONObject(checkNotNull(engine).capabilitiesJson())
        val ownerIsolation=if(selected==ClientPrimaryCorePolicy.Core.SINGBOX)
            capabilities.opt("vpnOwnerIsolationContract")==2 else capabilities.optBoolean("vpnOwnerIsolation",false)
        respond(receiver, Bundle().apply { putLong("version", resolved.version);putBoolean("vpnOwnerIsolation",ownerIsolation) })
    }

    private fun initializeBs(input:Bundle,receiver:ResultReceiver){
        check(javaClass in setOf(ClientPrimaryWorkerService::class.java,ClientPrimaryValidationWorkerService::class.java)&&engine==null&&bsBackend==null&&packetBackend==null&&core==null&&usage==null&&!runClaimed.get()){"BS_NATIVE_WORKER_FRESH_REQUIRED"}
        usage=EngineUpdateGate.acquireUsage(this)?:error("BS_NATIVE_UPDATE_BUSY")
        val pin=ClientPrimaryWorkerWire.smallString(input.getString("apkSha256"),64)
        BsNativeContract.workerPin(this,pin)
        bsBackend=BsNativeWorkerBackend(this,generation,pin){stopping.get()||owner?.isBinderAlive!=true}
        input.getBinder("platform")?.let {platform=ClientPrimaryPlatformBinder.proxy(it,generation)}
        check(!stopping.get());respond(receiver,Bundle().apply {putString("status","BS_NATIVE_INITIALIZED")})
    }
    private fun validateBs(input:Bundle,receiver:ResultReceiver){
        check(!runClaimed.get()&&!stopping.get()){"BS_NATIVE_ALREADY_RUN"}
        val payload=ClientPrimaryWorkerWire.readBsInput(this,input.getString("file").orEmpty())
        val digest=checkNotNull(bsBackend).prepare(payload)
        respond(receiver,Bundle().apply {putString("status","BS_NATIVE_VALIDATED");putString("digest",digest)})
    }
    private fun runBs(input:Bundle,receiver:ResultReceiver){
        check(javaClass==ClientPrimaryWorkerService::class.java&&runClaimed.compareAndSet(false,true)){"BS_NATIVE_RUN_ROLE"}
        runReceiver=receiver;var acknowledged=false
        try {val digest=ClientPrimaryWorkerWire.smallString(input.getString("digest"),64);require(digest.matches(Regex("[0-9a-f]{64}")))
            checkNotNull(bsBackend).run(digest,checkNotNull(platform)){
                check(!stopping.get());running=true;acknowledged=true;respond(receiver,Bundle().apply {putString("status","BS_NATIVE_RUNNING");putString("digest",digest)})
            }
        }catch(error:Throwable){
            debugFailure("START_BS",error)
            if(!stopping.get()){
                val diagnostic=(error as? CsqttDirectTunDiagnostic.Rejected)?.diagnostic
                if(diagnostic!=null)ClientEvents.record(this,"BS",diagnostic.detail)
                val adoptionTimeout=diagnostic?.phase==CsqttDirectTunDiagnostic.Phase.ADOPTED&&
                    diagnostic.cause==CsqttDirectTunDiagnostic.Cause.TIMEOUT
                fail(receiver,when {
                    error is VkCallTurnSession.LoginRequired -> VkCallTurnSession.LOGIN_REQUIRED_WIRE
                    error is CarrierStartupFailure.TurnQuota -> CarrierStartupFailure.TURN_QUOTA_WIRE
                    adoptionTimeout -> "PRIMARY_BS_TUN_ADOPTION_TIMEOUT"
                    else -> "BS_NATIVE_RUN_FAILED"
                })
            }
        }
        finally{running=false;stopping.set(true);if(!acknowledged)fail(receiver,"BS_NATIVE_EXITED_BEFORE_RUNNING");armReaper();retireWorker()}
    }

    private fun initializePacket(input: Bundle, receiver: ResultReceiver) {
        check(engine == null && bsBackend==null && packetBackend == null && core == null && usage == null && !runClaimed.get()) { "PACKET_WORKER_FRESH_REQUIRED" }
        usage = EngineUpdateGate.acquireUsage(this) ?: error("PACKET_BACKEND_UPDATE_BUSY")
        // Explicit candidate command only; not selected by primary chooser or any profile fallback.
        val expectedPin=input.getString("apkSha256").orEmpty()
        val captured=EngineUpdatePacket.capture(this)
        require(captured.apkSha256==expectedPin){"PACKET_MODULE_PIN_CHANGED"}
        require(!ClientPrimaryWorkerWire.isRouteWorker(javaClass)||captured.packetPipe){"PACKET_PIPE_NOT_ADVERTISED"}
        val journal=EngineOutputJournal(applicationContext,WgAddonPolicy.KIND)
        val eventSink=if(javaClass!=ClientPrimaryWorkerService::class.java)null else java.util.function.BiConsumer<String,String> { code,payload ->
            if(stopping.get()||owner?.isBinderAlive!=true)return@BiConsumer
            val observed=SystemClock.elapsedRealtime()
            val message=PacketNativeEvents.message(code)?.takeIf {payload.isEmpty()}
            val query=if(code=="TCP_ESTABLISHED")PacketNativeEvents.tcpQuery(payload) else null
            if(message==null&&query==null)return@BiConsumer
            try { packetDiagnostics.execute {
                if(stopping.get()||owner?.isBinderAlive!=true)return@execute
                if(message!=null)journal.record(message)
                if(query!=null&&SystemClock.elapsedRealtime()-observed in 0L..250L) {
                    val host=platform?:return@execute
                    val observer=host as? ObservedRouteMetadata?:return@execute
                    runCatching {
                        val uid=host.connectionOwner(generation,query).uid
                        if(uid!=Process.myUid())observer.observedRoute(generation,query,uid,null,true)
                    }
                }
            }} catch(_:java.util.concurrent.RejectedExecutionException) { }
        }
        packetBackend = ClientPacketBackendLoader.load(this,expectedPin,eventSink)
        packetRouteAdmission=captured.admission
        packetManagedDnsAdmission=captured.managedDns
        packetPipeAllowed=captured.packetPipe
        packetRelayAllowed=captured.packetRelay
        input.getBinder("platform")?.let { platform = ClientPrimaryPlatformBinder.proxy(it, generation) }
        check(!stopping.get()) { "PACKET_WORKER_STOPPING" }
        respond(receiver, Bundle().apply {
            putString("status", "PACKET_INITIALIZED")
            putBoolean("ownerIsolation",packetBackend is org.mcrf.engine.protocol.v1.PacketBackend.OwnerBackend)
        })
    }

    private fun runPacket(input: Bundle, receiver: ResultReceiver) {
        val backend = requireNotNull(packetBackend)
        val hostPlatform = requireNotNull(platform) { "PACKET_PLATFORM_REQUIRED" }
        check(engine == null && core == null && runClaimed.compareAndSet(false, true)) { "PACKET_WORKER_ONE_RUN" }
        val payload = ClientPrimaryWorkerWire.readInput(this, input.getString("file").orEmpty())
        // Recompute the exact TUN/peer projection from the original profile and ordered
        // IP rules. Unknown/richer fields and unaccepted captured BLOCK fail closed.
        val originalPlan = CompactWireGuardPlan.prepare(WireGuardProfile.parse(payload.getString("profile")), payload.getString("dial"))
        val settings=payload.getString("settings")
        require(input.get("ownedBlockFixture") is Boolean) {"PACKET_BLOCK_FIXTURE_FLAG"}
        val ownedBlockFixture=input.getBoolean("ownedBlockFixture")
        require(!ownedBlockFixture||BuildConfig.DEBUG) {"PACKET_BLOCK_FIXTURE_DEBUG_ONLY"}
        val plan = if(ownedBlockFixture) PacketRouteEnvelope.ownedBlockFixturePlan(originalPlan,settings)
            else PacketRouteEnvelope.workerPlan(originalPlan,settings,packetRouteAdmission,packetManagedDnsAdmission)
        providedTun = requireNotNull(input.getParcelable<ParcelFileDescriptor>("tun")) { "PACKET_TUN_REQUIRED" }
        val request=org.mcrf.engine.protocol.v1.PacketBackend.Request(generation,requireNotNull(providedTun).fd,plan.mtu,plan.secretConfiguration())
        val ownerIsolation=input.getBoolean("ownerIsolation")
        require(!ownerIsolation||!ownedBlockFixture&&backend is org.mcrf.engine.protocol.v1.PacketBackend.OwnerBackend) {"PACKET_OWNER_ISOLATION_UNSUPPORTED"}
        val baseHost=object : org.mcrf.engine.protocol.v1.PacketBackend.Host {
            override fun stopping(gen: Long) = gen != generation || stopping.get() || owner?.isBinderAlive != true
            override fun prepareSocket(gen: Long, fd: Int) = !stopping(gen) && hostPlatform.protectAndBind(gen, fd) && !stopping(gen)
        }
        val packetHost=if(!ownerIsolation)baseHost else object : org.mcrf.engine.protocol.v1.PacketBackend.OwnerHost {
            override fun stopping(gen:Long)=baseHost.stopping(gen)
            override fun prepareSocket(gen:Long,fd:Int)=baseHost.prepareSocket(gen,fd)
            override fun admitPacketOwner(gen:Long,protocol:Int,source:String,sourcePort:Int,destination:String,destinationPort:Int):Boolean =
                !stopping(gen)&&try {
                    val query=Platform.ConnectionQuery(protocol,source,sourcePort,destination,destinationPort)
                    hostPlatform.connectionOwner(gen,query).uid>=0&&!stopping(gen)
                }catch(_:Exception){false}
        }
        val captured=PacketRouteEnvelope.decode(settings,originalPlan.routes,originalPlan.addresses)
        val handle=payload.getLong("vpnNetworkHandle")
        if(captured.managed!=null){
            require(packetManagedDnsAdmission&&!ownedBlockFixture&&handle>0){"PACKET_MANAGED_DNS_NOT_ADMITTED"}
            val managed=backend as? org.mcrf.engine.protocol.dns.v1.ManagedDnsPacketBackend ?:error("PACKET_DNS_EXTENSION_MISSING")
            val network=android.net.Network.fromNetworkHandle(handle)
            val dns=PacketManagedDnsRuntime(getSystemService(android.net.ConnectivityManager::class.java),network,generation,originalPlan,captured,hostPlatform,managed){packetHost.stopping(generation)}
            packetDns=dns
            if(packetHost.stopping(generation)){dns.close();error("PACKET_WORKER_STOPPING")}
            managed.startManaged(request,packetHost,dns.config);dns.start()
        }else{require(handle==0L){"PACKET_UNEXPECTED_VPN_HANDLE"};backend.start(request,packetHost)}
        check(!stopping.get()) { "PACKET_WORKER_STOPPING" }
        running=true
        respond(receiver, Bundle().apply {
            putString("status", "PACKET_RUNNING")
            putString("routeSettingsSha256",ClientPrimaryWorkerWire.sha256(settings.toByteArray(Charsets.UTF_8)))
            putBoolean("ownedBlockFixture",ownedBlockFixture)
            putBoolean("managedDns",captured.managed!=null)
            putBoolean("ownerIsolation",ownerIsolation)
            putLong("vpnNetworkHandle",handle)
        })
    }

    private fun openPacketRoute(input:Bundle,receiver:ResultReceiver) {
        check(ClientPrimaryWorkerWire.isRouteWorker(javaClass)&&packetPipeAllowed&&engine==null&&core==null&&
            providedTun==null&&packetDns==null&&runClaimed.compareAndSet(false,true)){"PACKET_PIPE_FRESH_WORKER"}
        val backend=packetBackend as? org.mcrf.engine.protocol.pipe.v1.PacketPipeBackend?:error("PACKET_PIPE_ENTRY_MISSING")
        val payload=ClientPrimaryWorkerWire.readInput(this,input.getString("file").orEmpty())
        val profile=payload.getString("profile");val settings=payload.getString("settings");val dial=payload.getString("dial")
        val spec=JSONObject(settings)
        val fields=if(spec.has("relay"))setOf("schema","destinationDns","relay")else setOf("schema","destinationDns")
        require(spec.keys().asSequence().toSet()==fields&&spec.opt("schema")==1&&
            spec.opt("destinationDns")=="owned_by_dispatcher"&&payload.getLong("vpnNetworkHandle")==0L&&
            payload.getJSONArray("dnsBootstrap").length()==0&&!input.containsKey("tun")){"PACKET_PIPE_INPUT"}
        val plan=CompactWireGuardPlan.prepare(WireGuardProfile.parse(profile),dial)
        val relay=if(spec.has("relay")) {
            require(packetRelayAllowed && backend is org.mcrf.engine.protocol.pipe.v1.PacketPipeBackend.Relay) {"PACKET_RELAY_NOT_ADVERTISED"}
            val entry=spec.optJSONObject("relay")?:error("PACKET_RELAY_INPUT")
            require(entry.keys().asSequence().toSet()==setOf("peer","port","username","password") &&
                entry.opt("peer")==plan.endpoint && entry.opt("port") is Int) {"PACKET_RELAY_INPUT"}
            org.mcrf.engine.protocol.pipe.v1.PacketPipeBackend.RelayEntry(plan.endpoint,entry.getInt("port"),
                entry.opt("username") as? String,entry.opt("password") as? String)
        }else null
        val hostPlatform=requireNotNull(platform)
        val host=object:org.mcrf.engine.protocol.v1.PacketBackend.Host {
            override fun stopping(gen:Long)=gen!=generation||stopping.get()||owner?.isBinderAlive!=true
            override fun prepareSocket(gen:Long,fd:Int)=relay==null&&fd>=0&&!stopping(gen)&&
                hostPlatform.protectAndBind(gen,fd)&&!stopping(gen)
        }
        requireNotNull(input.getParcelable<ParcelFileDescriptor>("pipe")){"PACKET_PIPE_REQUIRED"}.use {pipe->
            val request=org.mcrf.engine.protocol.pipe.v1.PacketPipeBackend.Request(
                generation,pipe.fd,plan.mtu,ownerPid,plan.secretConfiguration())
            if(relay==null)backend.startPacketPipe(request,host)
            else (backend as org.mcrf.engine.protocol.pipe.v1.PacketPipeBackend.Relay).startPacketPipeViaRelay(request,relay,host)
        }
        check(!host.stopping(generation)){"PACKET_PIPE_STOPPED"}
        respond(receiver,Bundle().apply {
            putString("status","PACKET_PIPE_STARTED")
            putString("requestSha256",SteerProbeSpec.requestSha(profile,settings,dial))
        }) // Packet channel startup is NOT route/peer reachability or worker-death ACK.
    }
    private fun validated(profile: String, settings: String, mode: Engine.Mode): Pair<Engine.Validation, String?> {
        check(!stopping.get()) {"PRIMARY_WORKER_STOPPING"}
        val selected = requireNotNull(core)
        val native = requireNotNull(engine)
        val freshCapabilities=native.capabilitiesJson()
        check(freshCapabilities.toByteArray(Charsets.UTF_8).size<=65536) {"PRIMARY_CORE_CAPABILITY_SIZE"}
        val acquisition = ClientPrimaryWorkerWire.acquisition(selected, mode)
        var capabilityHash: String? = null
        if (selected == ClientPrimaryCorePolicy.Core.XRAY) {
            val cap = JSONObject(freshCapabilities)
            check(mode == Engine.Mode.VPN && cap.getInt("schema") == 1 && cap.getString("kind") == "xray-primary" &&
                cap.getInt("spi") == 1 && cap.getInt("coreApi") == 1 && cap.getBoolean("oneRunPerProcess") &&
                cap.getString("tunPlanMode") == "provided" && cap.getString("profileProjection") == "vless-raw-tls-v1") {
                "PRIMARY_CORE_CAPABILITIES"
            }
        }
        if (selected.usesConfigEnvelope()) {
            ClientPrimaryWorkerWire.checkSingBoxEnvelope(settings, mode)
            val capabilities = freshCapabilities
            check(capabilities.toByteArray(Charsets.UTF_8).size <= 65536) { "PRIMARY_CORE_CAPABILITY_SIZE" }
            val cap = JSONObject(capabilities)
            check(cap.getInt("schema") == 1 && cap.getString("kind") == selected.kind &&
                cap.getInt("spi") == 1 && cap.getInt("coreApi") == 1 && cap.getBoolean("fullNativeConfig") &&
                cap.getBoolean("oneRunPerProcess") && cap.getString("tunPlanMode") == "deferred-native-options" &&
                (mode != Engine.Mode.PROXY || cap.getBoolean("proxyOnly"))) { "PRIMARY_CORE_CAPABILITIES" }
            capabilityHash = ClientPrimaryWorkerWire.sha256(capabilities.toByteArray(Charsets.UTF_8))
        }
        validatedInput.get(profile,settings,mode.name,freshCapabilities)?.let {cached->
            check(!stopping.get()) {"PRIMARY_WORKER_STOPPING"}
            return cached
        }
        val result = ConnectTiming.measure(this,"native_validate") {native.validate(profile, settings, mode, acquisition)}
        if (result.supported) {
            check(result.mode == mode && result.tunAcquisition == acquisition) { "PRIMARY_CORE_VALIDATION_MODE" }
            if (selected.usesConfigEnvelope()) {
                // Request verifies private validation input/capability fingerprints, including proxy mode.
                Engine.Request(generation, -1, settings, profile, "", cacheDir.path, 0, emptyArray(), mode,
                    result, acquisition, capabilityHash)
            }
        }
        val checked=result to capabilityHash
        if(result.supported&&!stopping.get())validatedInput.put(profile,settings,mode.name,freshCapabilities,checked)
        return checked
    }

    private fun validateInput(input: Bundle, receiver: ResultReceiver) {
        check(!runClaimed.get()) { "PRIMARY_WORKER_ALREADY_RUN" }
        val path = input.getString("file").orEmpty()
        val payload = ClientPrimaryWorkerWire.readInput(this, path, core == ClientPrimaryCorePolicy.Core.SINGBOX)
        val mode = Engine.Mode.valueOf(input.getString("mode").orEmpty())
        check(javaClass!=ClientPrimaryBootstrapWorkerService::class.java||mode==Engine.Mode.PROXY){"BOOTSTRAP_WORKER_PROXY_ONLY"}
        val retainForStart = input.getBoolean("retainForStart")
        check(!retainForStart || core?.usesConfigEnvelope()==true && platform != null) {
            "PRIMARY_WORKER_VALIDATED_START_STATE"
        }
        val checked = try { validated(payload.getString("profile"), payload.getString("settings"), mode) }
            catch (_: Throwable) { Engine.Validation(false, "PRIMARY_CORE_CONFIG_REJECTED", "config") to null }
        val result = checked.first
        if (retainForStart && result.supported && !stopping.get()) preparedStart.put(File(path).name, mode, payload)
        else preparedStart.clear()
        val rejection=PrimaryValidationDiagnostic.reject(result.code,result.field)
        respond(receiver, Bundle().apply {
            putBoolean("supported", result.supported)
            putString("code", if (result.supported) "" else rejection.code)
            putString("field", if (result.supported) "" else rejection.field)
            putString("mode", mode.name)
            putString("acquisition", ClientPrimaryWorkerWire.acquisition(requireNotNull(core), mode).name)
            // Hash only, never config or arbitrary native diagnostics.
            if (result.supported && core?.usesConfigEnvelope()==true && mode == Engine.Mode.VPN)
                putString("capabilitySha256", checked.second)
        })
    }

    private fun planInput(input: Bundle, receiver: ResultReceiver) {
        check(!runClaimed.get()) { "PRIMARY_WORKER_ALREADY_RUN" }
        val payload = ClientPrimaryWorkerWire.readInput(this, input.getString("file").orEmpty(), core == ClientPrimaryCorePolicy.Core.SINGBOX)
        val mode = Engine.Mode.valueOf(input.getString("mode").orEmpty())
        val profile = payload.getString("profile"); val settings = payload.getString("settings")
        check(validated(profile, settings, mode).first.supported) { "PRIMARY_CORE_CONFIG_REJECTED" }
        val plan = requireNotNull(engine).tunPlanJson(profile, settings)
        ClientPrimaryWorkerWire.writeOutput(this, input.getString("output").orEmpty(), plan)
        respond(receiver, Bundle())
    }

    private fun runInput(input: Bundle, receiver: ResultReceiver) {
        check(runClaimed.compareAndSet(false, true)) { "PRIMARY_WORKER_ALREADY_RUN" }
        runReceiver = receiver
        try {
            val hostPlatform = requireNotNull(platform) { "PRIMARY_WORKER_PLATFORM_REQUIRED" }
            val mode = Engine.Mode.valueOf(input.getString("mode").orEmpty())
            val payload = if (input.containsKey("preparedInput")) {
                check(!input.containsKey("file") && core?.usesConfigEnvelope()==true) {
                    "PRIMARY_WORKER_VALIDATED_START_STATE"
                }
                checkNotNull(preparedStart.take(input.getString("preparedInput"), mode)) {
                    "PRIMARY_WORKER_VALIDATED_START_STATE"
                }
            } else {
                preparedStart.clear()
                ClientPrimaryWorkerWire.readInput(this, input.getString("file").orEmpty(), core == ClientPrimaryCorePolicy.Core.SINGBOX)
            }
            check(javaClass!=ClientPrimaryBootstrapWorkerService::class.java||mode==Engine.Mode.PROXY&&!input.containsKey("tun")){"BOOTSTRAP_WORKER_PROXY_ONLY"}
            val profile = payload.getString("profile"); val settings = payload.getString("settings")
            val (validation, hash) = validated(profile, settings, mode)
            check(validation.supported) { "PRIMARY_CORE_CONFIG_REJECTED" }
            val acquisition = ClientPrimaryWorkerWire.acquisition(requireNotNull(core), mode)
            providedTun = input.getParcelable("tun")
            check((acquisition == Engine.TunAcquisition.PROVIDED) == (providedTun != null)) { "PRIMARY_WORKER_TUN_MODE" }
            if (core == ClientPrimaryCorePolicy.Core.STEER && hostPlatform.requiresVpnOwnerIsolation(generation))
                check(JSONObject(requireNotNull(engine).capabilitiesJson()).optBoolean("vpnOwnerIsolation", false)) {
                    "STEER_TUN_OWNER_ISOLATION_REQUIRED"
                }
            val handle = payload.getLong("vpnNetworkHandle")
            check(acquisition == Engine.TunAcquisition.PROVIDED || handle == 0L) { "PRIMARY_WORKER_TUN_MODE" }
            check(core != ClientPrimaryCorePolicy.Core.STEER || handle > 0L) { "PRIMARY_WORKER_VPN_NETWORK_REQUIRED" }
            val bootstrap = payload.getJSONArray("dnsBootstrap")
            check(bootstrap.length() <= 8) { "PRIMARY_WORKER_BOOTSTRAP" }
            if (core == ClientPrimaryCorePolicy.Core.XRAY) {
                check(!hostPlatform.requiresVpnOwnerIsolation(generation) && handle == 0L &&
                    bootstrap.length() == 0 && payload.getString("dial").isEmpty()) { "XRAY_RUN_INPUT_UNSUPPORTED" }
            }
            val dns = Array(bootstrap.length()) { bootstrap.getString(it) }
            val directory = ClientPrimaryWorkerWire.runDirectory(this, input.getString("stateDirectory").orEmpty()).also { stateDirectory = it }
            val request = Engine.Request(generation, providedTun?.fd ?: -1, settings, profile,
                payload.getString("dial"), directory.path, handle, dns, mode, validation, acquisition, hash)
            val logKind = requireNotNull(core).kind
            val diagnostics = lazy {
                val configuration = JSONObject().put("settings", JSONObject(settings)).put("profile", JSONObject(profile))
                CarrierFailureDetail(logKind, configuration) to EngineOutputJournal(applicationContext, logKind)
            }
            check(!stopping.get()) { "PRIMARY_WORKER_STOPPING" }
            requireNotNull(engine).run(request, object : Engine.Host {
                override fun prepareSocket(gen: Long, fd: Int): Boolean =
                    !stopping(gen) && fd >= 0 && try { hostPlatform.protectAndBind(gen, fd) } catch (_: Exception) { false }
                override fun state(gen: Long, state: String, reason: String) {
                    if (gen != generation || stopping.get()) return
                    if (state=="ENGINE_DIAGNOSTIC_OUTPUT_V1") {
                        if (this@ClientPrimaryWorkerService.javaClass == ClientPrimaryWorkerService::class.java) {
                            runCatching {
                                val (clean,journal)=diagnostics.value
                                clean.journalLine(reason,allowInfo=true)?.let(journal::record)
                            }
                        }
                        return
                    }
                    val accepted = ClientPrimaryWorkerWire.acknowledgesStart(requireNotNull(core), state)
                    val steerPort = if (accepted && core == ClientPrimaryCorePolicy.Core.STEER)
                        ClientSteerStartMetadata.moduleReason(reason, JSONObject(settings)) else null
                    if (accepted && runningSent.compareAndSet(false, true)) {
                        running = true
                        respond(receiver, Bundle().apply { putString("status", state); if (steerPort != null) putInt("steerProxyPort", steerPort) })
                        if (this@ClientPrimaryWorkerService.javaClass == ClientPrimaryWorkerService::class.java) {
                            ClientEvents.record(applicationContext, EngineOutputJournal.hostSource(requireNotNull(core).kind),
                                EngineOutputJournal.READY)
                        }
                    } else if (state in setOf("ERROR", "FAILED")) {
                        fail(receiver, "PRIMARY_CORE_RUN_FAILED"); stopWorker()
                    }
                }
                override fun stopping(gen: Long): Boolean = gen != generation || stopping.get() || owner?.isBinderAlive != true
                override fun packageName(): String = this@ClientPrimaryWorkerService.packageName
                override fun platform(): Platform = hostPlatform
            })
        } catch (error: Throwable) {
            debugFailure("RUN",error)
            fail(receiver, ClientPrimaryPreparationFailure.wireCode(error,"PRIMARY_CORE_RUN_FAILED"))
        } finally {
            preparedStart.close()
            running = false; stopping.set(true)
            if (!runningSent.get()) fail(receiver, "PRIMARY_CORE_EXITED_BEFORE_RUNNING")
            armReaper()
            retireWorker()
        }
    }

    private fun probeSteerInput(input:Bundle,receiver:ResultReceiver) {
        val parallel = javaClass in ClientPrimaryWorkerWire.steerProbeWorkers
        check((parallel || this is ClientPrimaryProbeWorkerService)&&core==ClientPrimaryCorePolicy.Core.STEER&&
            providedTun==null&&!running&&runClaimed.compareAndSet(false,true)) {"STEER_PROBE_FRESH_WORKER"}
        val native=requireNotNull(engine)
        val capabilities=native.capabilitiesJson()
        check(capabilities.toByteArray(Charsets.UTF_8).size<=65536) {"STEER_PROBE_NOT_ADVERTISED"}
        val contract = SteerSnapshotContract.parse(JSONObject(capabilities))
        check(contract.independentProbe && contract.parallelProbe == parallel) {"STEER_PROBE_NOT_ADVERTISED"}
        val payload=ClientPrimaryWorkerWire.readInput(this,input.getString("file").orEmpty())
        check(payload.getLong("vpnNetworkHandle")==0L&&payload.getJSONArray("dnsBootstrap").length()==0) {"STEER_PROBE_NO_TUN"}
        val profile=payload.getString("profile");val settings=payload.getString("settings");val dial=payload.getString("dial")
        SteerProbeSpec.parse(settings)
        require(RouteRules.literal(dial) is java.net.Inet4Address) {"STEER_PROBE_IPV4_DIAL"}
        val directory=ClientPrimaryWorkerWire.runDirectory(this,input.getString("stateDirectory").orEmpty()).also {stateDirectory=it}
        val hostPlatform=requireNotNull(platform)
        val host=object:Engine.Host {
            override fun stopping(gen:Long)=gen!=generation||stopping.get()||owner?.isBinderAlive!=true
            override fun prepareSocket(gen:Long,fd:Int)=!stopping(gen)&&fd>=0&&
                try {hostPlatform.protectAndBind(gen,fd)&&!stopping(gen)}catch(_:Exception){false}
            override fun state(gen:Long,state:String,reason:String) { /* Probe cannot acknowledge a VPN lifecycle. */ }
            override fun packageName()=this@ClientPrimaryWorkerService.packageName
            override fun platform()=hostPlatform
        }
        val method=native.javaClass.getMethod("probeHttps",String::class.java,String::class.java,String::class.java,
            String::class.java,Long::class.javaPrimitiveType!!,Engine.Host::class.java)
        check(native.javaClass.name==ClientPrimaryCorePolicy.Core.STEER.entryClass&&method.declaringClass===native.javaClass) {"STEER_PROBE_ENTRY_IDENTITY"}
        val value=method.invoke(native,profile,settings,dial,directory.path,generation,host)
        check(!stopping.get()&&value is Long&&value>=-1&&value<=SteerProbeSpec.parse(settings).timeoutMs) {"STEER_PROBE_RESULT"}
        respond(receiver,Bundle().apply {putLong("latency",value as Long);putString("requestSha256",SteerProbeSpec.requestSha(profile,settings,dial))})
        // Keep the exact worker/usage owner until main's STOP/death barrier.
    }
    /** Persistent INTERNAL backend, never a VPN/probe run or a TUN owner. */
    private fun openSteerRoute(input:Bundle,receiver:ResultReceiver) {
        check(ClientPrimaryWorkerWire.isRouteWorker(javaClass)&&core==ClientPrimaryCorePolicy.Core.STEER&&
            packetBackend==null&&providedTun==null&&!running&&runClaimed.compareAndSet(false,true)) {"STEER_ROUTE_FRESH_WORKER"}
        val native=requireNotNull(engine)
        val capabilities=native.capabilitiesJson()
        check(capabilities.toByteArray(Charsets.UTF_8).size<=65536&&
            SteerSnapshotContract.parse(JSONObject(capabilities)).internalRouteBackend) {"STEER_ROUTE_NOT_ADVERTISED"}
        val payload=ClientPrimaryWorkerWire.readInput(this,input.getString("file").orEmpty())
        check(payload.getLong("vpnNetworkHandle")==0L&&payload.getJSONArray("dnsBootstrap").length()==0&&!input.containsKey("tun")) {"STEER_ROUTE_NO_TUN"}
        val profile=payload.getString("profile");val settings=payload.getString("settings");val dial=payload.getString("dial")
        SteerRouteBackendSpec.parse(settings)
        require(RouteRules.literal(dial) is java.net.Inet4Address) {"STEER_ROUTE_IPV4_DIAL"}
        val directory=ClientPrimaryWorkerWire.runDirectory(this,input.getString("stateDirectory").orEmpty()).also {stateDirectory=it}
        val hostPlatform=requireNotNull(platform)
        val host=object:Engine.Host {
            override fun stopping(gen:Long)=gen!=generation||stopping.get()||owner?.isBinderAlive!=true
            override fun prepareSocket(gen:Long,fd:Int)=!stopping(gen)&&fd>=0&&
                try {hostPlatform.protectAndBind(gen,fd)&&!stopping(gen)}catch(_:Exception){false}
            override fun state(gen:Long,state:String,reason:String) { /* An internal listener is not VPN readiness. */ }
            override fun packageName()=this@ClientPrimaryWorkerService.packageName
            override fun platform()=hostPlatform
        }
        val method=native.javaClass.getMethod("openRoute",String::class.java,String::class.java,String::class.java,
            String::class.java,Long::class.javaPrimitiveType!!,Engine.Host::class.java)
        check(native.javaClass.name==ClientPrimaryCorePolicy.Core.STEER.entryClass&&method.declaringClass===native.javaClass) {"STEER_ROUTE_ENTRY_IDENTITY"}
        val reply=method.invoke(native,profile,settings,dial,directory.path,generation,host)
        check(!stopping.get()&&reply is String){"STEER_ROUTE_STOPPED"}
        val port=SteerRouteBackendSpec.port(reply)
        respond(receiver,Bundle().apply {
            putString("status","ROUTE_LISTENING");putInt("routePort",port)
            putString("requestSha256",SteerProbeSpec.requestSha(profile,settings,dial))
        })
        // No death/resource ACK here. Main retains this exact worker and lease.
    }
    private fun attachRoutePipe(input:Bundle,receiver:ResultReceiver,originalCarrier:Boolean=false) {
        check(javaClass==ClientPrimaryWorkerService::class.java&&core==ClientPrimaryCorePolicy.Core.SINGBOX&&
            !runClaimed.get()&&!running&&providedTun==null&&packetBackend==null){"PACKET_ROUTE_DISPATCHER_PRESTART"}
        val native=requireNotNull(engine);val capabilities=native.capabilitiesJson()
        val capabilityKey=if(originalCarrier)"originalCarrierBridge" else "packetRouteBridge"
        val capability=if(originalCarrier)OriginalCarrierPacketSpec.CAPABILITY else PacketRoutePipeSpec.CAPABILITY
        check(capabilities.toByteArray(Charsets.UTF_8).size<=65536&&JSONObject(capabilities).opt(capabilityKey)==capability){"PACKET_ROUTE_NOT_ADVERTISED"}
        val payload=ClientPrimaryWorkerWire.readInput(this,input.getString("file").orEmpty(),singBox=true)
        check(!input.containsKey("tun")&&payload.getLong("vpnNetworkHandle")==0L&&payload.getJSONArray("dnsBootstrap").length()==0&&payload.getString("dial").isEmpty()){ "PACKET_ROUTE_PIPE_INPUT" }
        val spec=payload.getString("profile");val settings=payload.getString("settings")
        if(originalCarrier)OriginalCarrierPacketSpec.parse(spec) else PacketRoutePipeSpec.parse(spec)
        ClientPrimaryWorkerWire.checkSingBoxEnvelope(settings,Engine.Mode.valueOf(JSONObject(settings).getString("mode").uppercase(java.util.Locale.ROOT)))
        val endpointOwnerPid=if(originalCarrier)input.getInt("peerPid").also {check(it>0 && it!=ownerPid){"ORIGINAL_CARRIER_PEER"}} else ownerPid
        val pipe=requireNotNull(input.getParcelable<ParcelFileDescriptor>("pipe")){"PACKET_ROUTE_PIPE_REQUIRED"}
        val hostPlatform=requireNotNull(platform)
        val host=object:Engine.Host {
            override fun stopping(gen:Long)=gen!=generation||stopping.get()||owner?.isBinderAlive!=true
            override fun prepareSocket(gen:Long,fd:Int)=false // Private AF_UNIX only; no target socket in attach.
            override fun state(gen:Long,state:String,reason:String){}
            override fun packageName()=this@ClientPrimaryWorkerService.packageName
            override fun platform()=hostPlatform
        }
        val method=native.javaClass.getMethod(if(originalCarrier)"attachOriginalCarrier" else "attachPacketRoute",String::class.java,String::class.java,
            Int::class.javaPrimitiveType!!,Int::class.javaPrimitiveType!!,Long::class.javaPrimitiveType!!,Engine.Host::class.java)
        check(method.declaringClass===native.javaClass&&native.javaClass.name==ClientPrimaryCorePolicy.Core.SINGBOX.entryClass){"PACKET_ROUTE_ENTRY_IDENTITY"}
        method.invoke(native,settings,spec,pipe.fd,endpointOwnerPid,generation,host)
        check(!host.stopping(generation)){"PACKET_ROUTE_STOPPED"}
        respond(receiver,Bundle().apply {putString("status",if(originalCarrier)"ORIGINAL_CARRIER_ATTACHED" else "PACKET_ROUTE_ATTACHED");putString("requestSha256",SteerProbeSpec.requestSha(spec,settings,""))})
    }
    private fun control(input: Bundle, receiver: ResultReceiver) {
        packetBackend?.let { backend ->
            check(javaClass==ClientPrimaryWorkerService::class.java&&running&&!stopping.get()&&
                input.getString("command")=="ACTIVE_CONNECTIONS") {"PACKET_WORKER_CONTROL_UNSUPPORTED"}
            val method=try { backend.javaClass.getMethod("activeConnectionRows") }
                catch(_:NoSuchMethodException) { null }
            val snapshot=if(method==null||method.declaringClass!==backend.javaClass||
                method.returnType!=Array<String>::class.java)LiveConnectionSnapshot.Unsupported
                else try { LiveConnectionSnapshot.fromPacketTcp(method.invoke(backend)) }
                catch(_:ReflectiveOperationException) { LiveConnectionSnapshot.Unavailable }
            check(!stopping.get()) {"PACKET_WORKER_STOPPING"}
            respond(receiver,Bundle().apply {LiveConnectionSnapshot.write(snapshot,this)})
            return
        }
        bsBackend?.let {native->
            check(running&&!stopping.get()){"BS_NATIVE_NOT_RUNNING"};val result=Bundle()
            when(input.getString("command")){
                "STATS"->{
                    val counts=native.counters()
                    result.putLong("tx",counts[0]);result.putLong("rx",counts[1])
                    result.putInt("streams",counts[2].takeIf {it in 0L..TurnStreams.MAX.toLong()}?.toInt()?:-1)
                }
                "HEALTH"->{check(ClientPrimaryWorkerWire.smallString(input.getString("tag"),512)==native.selected()){"BS_NATIVE_PROBE_TARGET"};result.putLong("latency",native.health(ClientPrimaryWorkerWire.smallString(input.getString("url"),8192),input.getInt("timeout")))}
                "BS_STARTUP_HEALTH"->{
                    check(ClientPrimaryWorkerWire.smallString(input.getString("tag"),512)==native.selected()){"BS_NATIVE_PROBE_TARGET"}
                    val urls=requireNotNull(input.getStringArrayList("urls"))
                    require(urls.size in 1..2)
                    result.putLong("latency",native.startupHealth(urls.map {ClientPrimaryWorkerWire.smallString(it,8192)},input.getInt("timeout")))
                }
                "SELECTED"->result.putString("tag",native.selected())
                "ACTIVE_CONNECTIONS"->LiveConnectionSnapshot.write(native.activeConnections(),result)
                "RESET"->{stopWorker();error("BS_NATIVE_FRESH_NETWORK_REQUIRED")}
                else->error("BS_NATIVE_CONTROL_UNSUPPORTED")
            };check(!stopping.get());respond(receiver,result);return
        }

        check(running && !stopping.get()) { "PRIMARY_WORKER_NOT_RUNNING" }
        val native = requireNotNull(engine)
        val result = Bundle()
        if(input.getString("command")=="XRAY_EXIT_HEALTH"){
            check(javaClass==ClientPrimaryWorkerService::class.java&&core==ClientPrimaryCorePolicy.Core.XRAY&&
                native.javaClass.name==ClientPrimaryCorePolicy.Core.XRAY.entryClass){"XRAY_EXIT_HEALTH_ROLE"}
            val site=input.getInt("site")
            val timeout=input.getInt("timeout")
            val address=ClientPrimaryWorkerWire.smallString(input.getString("address"),64)
            require(site in 1..2&&timeout in 1..10000&&RouteRules.literal(address)!=null){"XRAY_EXIT_HEALTH_INPUT"}
            val method=native.javaClass.getMethod("exitHealth",Long::class.javaPrimitiveType!!,Int::class.javaPrimitiveType!!,
                String::class.java,Int::class.javaPrimitiveType!!)
            check(method.declaringClass===native.javaClass&&method.returnType==Long::class.javaPrimitiveType){"XRAY_EXIT_HEALTH_IDENTITY"}
            val delay=method.invoke(native,generation,site,address,timeout) as Long
            check(!stopping.get()){"PRIMARY_WORKER_STOPPING"}
            result.putLong("latency",delay.takeIf {it in 0..timeout.toLong()}?:-1)
            respond(receiver,result)
            return
        }
        if(input.getString("command")=="ACTIVE_CONNECTIONS") {
            val choice=core
            val steer=choice==ClientPrimaryCorePolicy.Core.STEER
            val supported=javaClass==ClientPrimaryWorkerService::class.java&&choice!=null&&
                native.javaClass.name==choice.entryClass&&(!steer||runCatching {
                    val capability=native.javaClass.getMethod("activeConnectionRowsSupported")
                    capability.declaringClass===native.javaClass&&capability.returnType==Boolean::class.javaPrimitiveType&&
                        capability.invoke(native)==true
                }.getOrDefault(false))
            val method=if(supported)try {
                native.javaClass.getMethod("activeConnectionRows",Long::class.javaPrimitiveType!!)
            }catch(_:NoSuchMethodException) {null} else null
            val snapshot=if(method==null||method.declaringClass!==native.javaClass||method.returnType!=Array<String>::class.java) {
                LiveConnectionSnapshot.Unsupported
            } else try {
                LiveConnectionSnapshot.fromAdapter(method.invoke(native,generation),allowUnknownCounters=steer||choice==ClientPrimaryCorePolicy.Core.XRAY)
            }catch(_:ReflectiveOperationException) {LiveConnectionSnapshot.Unavailable}
            check(!stopping.get()) {"PRIMARY_WORKER_STOPPING"}
            LiveConnectionSnapshot.write(snapshot,result)
            respond(receiver,result)
            return
        }
        if(input.getString("command")=="DROP_ROUTE_PIPE") {
            check(javaClass==ClientPrimaryWorkerService::class.java&&core==ClientPrimaryCorePolicy.Core.SINGBOX){"PACKET_ROUTE_DISPATCHER_ROLE"}
            val tag=ClientPrimaryWorkerWire.smallString(input.getString("tag"),96)
            val nonce=ClientPrimaryWorkerWire.smallString(input.getString("nonce"),32)
            require(tag.matches(Regex("[A-Za-z0-9._-]{1,96}"))&&nonce.matches(Regex("[0-9a-f]{32}"))){"PACKET_ROUTE_PIPE_INPUT"}
            val method=native.javaClass.getMethod("failPacketRoute",Long::class.javaPrimitiveType!!,String::class.java,String::class.java)
            check(method.declaringClass===native.javaClass&&native.javaClass.name==ClientPrimaryCorePolicy.Core.SINGBOX.entryClass){"PACKET_ROUTE_ENTRY_IDENTITY"}
            method.invoke(native,generation,tag,nonce)
            respond(receiver,Bundle().apply {putString("status","PACKET_ROUTE_FAILED_CLOSED")});return
        }
        when (input.getString("command")) {
            "STATS" -> {
                val stats = native.stats()
                stats.txPayload.value?.let { result.putLong("tx", it) }
                stats.rxPayload.value?.let { result.putLong("rx", it) }
                stats.blockedAttempts.value?.let { result.putLong("blocked", it) }
            }
            "HEALTH", "TRAFFIC_DIAGNOSTIC", "RESET", "SELECT", "SELECTED" -> {
                check(core == ClientPrimaryCorePolicy.Core.SINGBOX && native.javaClass.name == ClientPrimaryCorePolicy.Core.SINGBOX.entryClass) { "PRIMARY_CORE_CONTROL_UNSUPPORTED" }
                fun invoke(name: String, types: Array<Class<*>>, vararg args: Any): Any? {
                    val method = native.javaClass.getMethod(name, *types)
                    check(method.declaringClass === native.javaClass) { "PRIMARY_CORE_CONTROL_IDENTITY" }
                    return method.invoke(native, *args)
                }
                when (input.getString("command")) {
                    "TRAFFIC_DIAGNOSTIC" -> {
                        val tag = ClientPrimaryWorkerWire.smallString(input.getString("tag"),512)
                        val url = ClientPrimaryWorkerWire.smallString(input.getString("url"),8192)
                        val timeout = input.getInt("timeout")
                        require(timeout in 1..10000)
                        val types: Array<Class<*>> = arrayOf(String::class.java,String::class.java,Int::class.javaPrimitiveType!!)
                        val method = try {native.javaClass.getMethod("urlTestDiagnostic",*types)} catch(_:NoSuchMethodException) {null}
                        val outcome = if(method != null) {
                            check(method.declaringClass === native.javaClass)
                            TrafficProbeOutcome.parse(method.invoke(native,tag,url,timeout) as? String)
                        } else {
                            val delay = invoke("urlTest",types,tag,url,timeout) as? Long
                            if(delay != null && delay >= 0)TrafficProbeOutcome("OK",delay) else TrafficProbeOutcome("LEGACY")
                        }
                        result.putString("outcome",outcome.code)
                        outcome.delayMs?.let {result.putLong("delay",it)}
                    }
                    "HEALTH" -> {
                        val tag = ClientPrimaryWorkerWire.smallString(input.getString("tag"), 512)
                        val url = ClientPrimaryWorkerWire.smallString(input.getString("url"), 8192)
                        val timeout = input.getInt("timeout")
                        check(timeout in 1..30000) { "PRIMARY_WORKER_TIMEOUT" }
                        val value = invoke("urlTest", arrayOf(String::class.java, String::class.java, Int::class.javaPrimitiveType!!), tag, url, timeout)
                        check(value is Long && value >= -1L) { "PRIMARY_CORE_HEALTH_RESULT" }
                        result.putLong("latency", value.toLong())
                    }
                    "RESET" -> invoke("resetNetwork", emptyArray())
                    "SELECT" -> {
                        val group = ClientPrimaryWorkerWire.smallString(input.getString("group"), 512)
                        val tag = ClientPrimaryWorkerWire.smallString(input.getString("tag"), 512)
                        val value = invoke("selectOutbound", arrayOf(String::class.java, String::class.java), group, tag)
                        check(value != false) { "PRIMARY_CORE_SELECT_REJECTED" }
                    }
                    "SELECTED" -> {
                        val group = ClientPrimaryWorkerWire.smallString(input.getString("group"), 512)
                        val value = invoke("selectedOutbound", arrayOf(String::class.java), group)
                        result.putString("tag", ClientPrimaryWorkerWire.smallString(value as? String, 512))
                    }
                }
            }
            else -> throw IllegalArgumentException("PRIMARY_WORKER_COMMAND")
        }
        check(!stopping.get()) { "PRIMARY_WORKER_STOPPING" }
        respond(receiver, result)
    }

    private fun stopWorker() {
        validatedInput.close()
        preparedStart.close()
        armReaper()
        if (!stopping.compareAndSet(false, true)) return
        // Dedicated stop lane cannot be starved by slow concurrent URL tests.
        Thread({ try {bsBackend?.requestStop()}catch(_:Throwable){};try { packetDns?.close() } catch (_: Throwable) {};try { packetBackend?.close() } catch (_: Throwable) {}; try { engine?.requestStop() } catch (_: Throwable) {} }, "mcrf-primary-stop").start()
        try { lifecycle.execute { retireWorker() } } catch (_: RuntimeException) {}
    }

    private fun armReaper() {
        if (!reaperArmed.compareAndSet(false, true)) return
        val started=SystemClock.elapsedRealtime()
        // An alive main process may be unable to inspect /proc for a hung child.
        // Authenticated STOP therefore also arms this exact worker's self-retirement.
        Thread({
            var remaining=WorkerSelfRetirement.remaining(SystemClock.elapsedRealtime()-started)
            while(remaining>0){
                try { Thread.sleep(remaining) } catch (_: InterruptedException) {}
                remaining=WorkerSelfRetirement.remaining(SystemClock.elapsedRealtime()-started)
            }
            if (WorkerSelfRetirement.shouldTerminate(SystemClock.elapsedRealtime()-started,
                    stopping.get(),owner?.isBinderAlive==true)) killWorker()
        }, "mcrf-primary-reaper").apply { isDaemon = true; start() }
    }

    private fun retireWorker() {
        if (!retired.compareAndSet(false, true)) return
        try {
            try { bsBackend?.close() } catch (_:Throwable) {}
            try { packetDns?.close() } catch (_: Throwable) {}
            try { packetBackend?.close() } catch (_: Throwable) {}
            try { engine?.requestStop() } finally {
                platform?.let { ClientPrimaryPlatformBinder.closeProxy(it) }
            }
        } catch (_: Throwable) {
            // Process death is still mandatory even if native/transport cleanup failed.
        } finally {
            platform = null; engine = null; bsBackend=null;packetBackend = null; packetDns=null;packetRouteAdmission=PacketRouteEnvelope.Admission.LEGACY_IP;packetManagedDnsAdmission=false;packetPipeAllowed=false;packetRelayAllowed=false
            try { providedTun?.close() } catch (_: Exception) {}; providedTun = null
            // Native multiplexers may still reference this private directory.
            // Only the main owner removes it AFTER observed process death.
            // Every admitted START/PROBE/OPEN_ROUTE path registers the exact
            // directory in main before sending the request; no early unlink.
            packetDiagnostics.shutdownNow(); controls.shutdownNow(); lifecycle.shutdown()
            runReceiver?.let { fail(it, "PRIMARY_WORKER_STOPPED") }; runReceiver = null
            // Never ACK termination here: main must observe actual Binder death before releasing its lease.
            stopSelf()
            killWorker()
        }
    }

    private fun killWorker() {
        // Defense in depth against a missing/incorrect manifest process assignment: never kill UI.
        if (Application.getProcessName() == packageName + ClientPrimaryWorkerWire.processSuffix(javaClass) &&
            Process.myPid() != ownerPid) Process.killProcess(Process.myPid())
    }

    private fun respond(receiver: ResultReceiver, data: Bundle) {
        data.putLong("generation", generation)
        try { receiver.send(0, data) } catch (_: Exception) { stopWorker() }
    }
    private fun fail(receiver: ResultReceiver, code: String) = respond(receiver, Bundle().apply { putString("error", code) })

    private fun debugFailure(phase:String,error:Throwable) {
        if(!BuildConfig.DEBUG)return
        // Do not pass Throwable to Log: native messages can contain full secret profiles.
        // Only fixed phase, exception class and code locations are allowed, never messages.
        val allowedPhase=phase.takeIf {it in setOf("INIT","VALIDATE","PLAN","START","RUN","HEALTH","STATS","RESET","SELECT","SELECTED") }?:"COMMAND"
        val chain=generateSequence(error){it.cause}.take(4).joinToString(" | "){cause->
            cause.javaClass.name+":"+cause.stackTrace.take(5).joinToString(","){frame->
                "${frame.className}.${frame.methodName}:${frame.lineNumber}"
            }
        }
        android.util.Log.w("MCRF.Primary","$allowedPhase $chain")
    }

    companion object { private val processClaim = AtomicBoolean() }
}

/** Main declares :primaryProbe and :primaryWarp; no module code belongs in these components. */
class ClientPrimaryProbeWorkerService : ClientPrimaryWorkerService()
class ClientSteerProbeWorker0Service : ClientPrimaryWorkerService()
class ClientSteerProbeWorker1Service : ClientPrimaryWorkerService()
class ClientSteerProbeWorker2Service : ClientPrimaryWorkerService()
class ClientSteerProbeWorker3Service : ClientPrimaryWorkerService()
class ClientSteerProbeWorker4Service : ClientPrimaryWorkerService()
class ClientSteerProbeWorker5Service : ClientPrimaryWorkerService()
class ClientSteerProbeWorker6Service : ClientPrimaryWorkerService()
class ClientSteerProbeWorker7Service : ClientPrimaryWorkerService()
class ClientPrimaryValidationWorkerService : ClientPrimaryWorkerService()
class ClientPrimaryBootstrapWorkerService : ClientPrimaryWorkerService()
class ClientPrimaryWarpWorkerService : ClientPrimaryWorkerService()
class ClientPrimaryRouteWorker0Service : ClientPrimaryWorkerService()
class ClientPrimaryRouteWorker1Service : ClientPrimaryWorkerService()
class ClientPrimaryRouteWorker2Service : ClientPrimaryWorkerService()
class ClientPrimaryRouteWorker3Service : ClientPrimaryWorkerService()
class ClientPrimaryRouteWorker4Service : ClientPrimaryWorkerService()
class ClientPrimaryRouteWorker5Service : ClientPrimaryWorkerService()
class ClientPrimaryRouteWorker6Service : ClientPrimaryWorkerService()
class ClientPrimaryRouteWorker7Service : ClientPrimaryWorkerService()

/** Private IPC: only small control DTOs cross Binder; complete run inputs travel in 0600 cache files. */
internal object ClientPrimaryWorkerWire {
    const val DESCRIPTOR = "org.mcrf.client.primary.worker.v1"
    const val TRANSACTION = IBinder.FIRST_CALL_TRANSACTION
    const val MAX_INPUT = 4 * 1024 * 1024
    // Compiled sing-box configs can repeat provider matches for routing and DNS.
    // The source import cap and the other workers retain their own limits.
    const val MAX_SINGBOX_SETTINGS = 12 * 1024 * 1024
    private const val MAX_SINGBOX_INPUT = 16 * 1024 * 1024
    const val MAX_BS_INPUT = 28 * 1024 * 1024
    const val MAX_PLAN = 256 * 1024
    private val inputName = Regex("mcrf-primary-input-[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}\\.json")
    private val outputName = Regex("mcrf-primary-output-[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}\\.json")
    private val runName = Regex("mcrf-run-[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")

    val steerProbeWorkers: List<Class<out ClientPrimaryWorkerService>> = listOf(
        ClientSteerProbeWorker0Service::class.java,
        ClientSteerProbeWorker1Service::class.java,
        ClientSteerProbeWorker2Service::class.java,
        ClientSteerProbeWorker3Service::class.java,
        ClientSteerProbeWorker4Service::class.java,
        ClientSteerProbeWorker5Service::class.java,
        ClientSteerProbeWorker6Service::class.java,
        ClientSteerProbeWorker7Service::class.java)
    fun steerProbeCommand(command: String?) = command in setOf("INIT", "PROBE_STEER", "STOP")

    val routeWorkers:List<Class<out ClientPrimaryWorkerService>> = listOf(
        ClientPrimaryRouteWorker0Service::class.java,ClientPrimaryRouteWorker1Service::class.java,
        ClientPrimaryRouteWorker2Service::class.java,ClientPrimaryRouteWorker3Service::class.java,
        ClientPrimaryRouteWorker4Service::class.java,ClientPrimaryRouteWorker5Service::class.java,
        ClientPrimaryRouteWorker6Service::class.java,ClientPrimaryRouteWorker7Service::class.java)
    fun isRouteWorker(type:Class<out ClientPrimaryWorkerService>)=type in routeWorkers

    fun processSuffix(type: Class<out ClientPrimaryWorkerService>): String = when (type) {
        ClientPrimaryWorkerService::class.java -> ":primary"
        ClientPrimaryProbeWorkerService::class.java -> ":primaryProbe"
        ClientPrimaryValidationWorkerService::class.java -> ":primaryValidation"
        ClientPrimaryBootstrapWorkerService::class.java -> ":primaryBootstrap"
        ClientPrimaryWarpWorkerService::class.java -> ":primaryWarp"
        in steerProbeWorkers -> ":steerProbe${steerProbeWorkers.indexOf(type)}"
        else -> routeWorkers.indexOf(type).takeIf {it>=0}?.let {":primaryRoute$it"}
            ?:throw IllegalArgumentException("PRIMARY_WORKER_COMPONENT")
    }
    fun acquisition(core: ClientPrimaryCorePolicy.Core, mode: Engine.Mode): Engine.TunAcquisition = when {
        mode == Engine.Mode.PROXY -> Engine.TunAcquisition.NONE
        core.usesConfigEnvelope() -> Engine.TunAcquisition.DEFERRED
        else -> Engine.TunAcquisition.PROVIDED
    }
    fun validationCommand(command:String?, xray:Boolean=false):Boolean =
        command in setOf("INIT","VALIDATE","INIT_BS","VALIDATE_BS","STOP") || xray && command == "PLAN"
    fun bootstrapCommand(command:String?):Boolean=command in setOf("INIT","VALIDATE","START","STOP")
    fun acknowledgesStart(core: ClientPrimaryCorePolicy.Core, state: String?): Boolean =
        state == "RUNNING" || (core == ClientPrimaryCorePolicy.Core.STEER && state == "STARTING")
    /** Same-UID is checked at the Binder endpoint before this capability/generation policy. */
    fun commandOwner(callerPid:Int,ownerPid:Int,oneway:Boolean,tokenMatches:Boolean,generation:Long,expected:Long):Boolean =
        ownerPid>0 && tokenMatches && generation>0 && generation==expected &&
            (callerPid==ownerPid || callerPid==0 && oneway)
    fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }
    fun hashFile(file: File): String {
        val sha = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input -> val buffer = ByteArray(65536)
            while (true) { val n = input.read(buffer); if (n < 0) break; sha.update(buffer, 0, n) }
        }
        return sha.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }
    fun smallString(value: String?, cap: Int): String = requireNotNull(value).also {
        require(it.length <= cap && it.none { char -> Character.isISOControl(char) }) { "PRIMARY_WORKER_STRING" }
    }
    fun checkSingBoxEnvelope(settings: String, mode: Engine.Mode) {
        check(settings.length <= MAX_SINGBOX_SETTINGS && settings.toByteArray(Charsets.UTF_8).size <= MAX_SINGBOX_SETTINGS) {
            "PRIMARY_CORE_CONFIG_SIZE"
        }
        val json = JSONObject(settings)
        check(json.keys().asSequence().toSet() == setOf("schema", "mode", "metered", "config") &&
            json.get("schema") is Int && json.getInt("schema") == 1 && json.get("metered") is Boolean &&
            json.get("config") is JSONObject && json.getString("mode") == if (mode == Engine.Mode.VPN) "vpn" else "proxy") { "PRIMARY_CORE_CONFIG_ENVELOPE" }
    }
    fun inputLimit(singBox:Boolean):Int=if(singBox) MAX_SINGBOX_INPUT else MAX_INPUT
    fun writeInput(context:Context,payload:JSONObject,singBox:Boolean=false)=writeObject(context,payload,inputLimit(singBox))
    fun writeBsInput(context:Context,payload:JSONObject)=writeObject(context,payload,MAX_BS_INPUT)
    private fun writeObject(context: Context, payload: JSONObject,limit:Int): File {
        val text = payload.toString()
        require(text.length <= limit) { "PRIMARY_WORKER_INPUT_SIZE" }
        val bytes = text.toByteArray(Charsets.UTF_8)
        require(bytes.size <= limit) { "PRIMARY_WORKER_INPUT_SIZE" }
        val base = context.cacheDir.canonicalFile
        val file = File(base, "mcrf-primary-input-${UUID.randomUUID()}.json")
        val fd = Os.open(file.path, OsConstants.O_WRONLY or OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_NOFOLLOW, 0x180)
        try {
            FileOutputStream(fd).use { Os.fchmod(fd, 0x180); it.write(bytes); it.fd.sync() }
        } catch (_: Exception) { removeInput(context, file); throw IllegalStateException("PRIMARY_WORKER_INPUT_WRITE") }
        return file
    }
    fun createOutput(context: Context): File {
        val file = File(context.cacheDir.canonicalFile, "mcrf-primary-output-${UUID.randomUUID()}.json")
        val fd = Os.open(file.path, OsConstants.O_WRONLY or OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_NOFOLLOW, 0x180)
        try { Os.fchmod(fd, 0x180) } catch (_: Exception) {
            removeInput(context, file); throw IllegalStateException("PRIMARY_WORKER_OUTPUT_WRITE")
        } finally { Os.close(fd) }
        return file
    }
    private fun outputFile(context: Context, path: String): File = File(path).also {
        require(outputName.matches(it.name) && it.absoluteFile.parentFile == context.cacheDir.canonicalFile &&
            it.canonicalFile == it.absoluteFile && !Files.isSymbolicLink(it.toPath())) { "PRIMARY_WORKER_OUTPUT_PATH" }
    }
    fun writeOutput(context: Context, path: String, text: String) {
        require(text.length <= MAX_PLAN) { "PRIMARY_WORKER_PLAN_SIZE" }
        val bytes = text.toByteArray(Charsets.UTF_8)
        require(bytes.size in 1..MAX_PLAN) { "PRIMARY_WORKER_PLAN_SIZE" }
        val file = outputFile(context, path)
        val fd = Os.open(file.path, OsConstants.O_WRONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK, 0)
        FileOutputStream(fd).use { output ->
            val stat = Os.fstat(fd)
            require(OsConstants.S_ISREG(stat.st_mode) && stat.st_uid == Process.myUid() &&
                stat.st_mode and 0x1ff == 0x180 && stat.st_size == 0L) { "PRIMARY_WORKER_OUTPUT_FILE" }
            output.write(bytes); output.fd.sync()
        }
    }
    fun readOutput(context: Context, file: File): String {
        outputFile(context, file.path)
        val fd = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK, 0)
        val bytes = FileInputStream(fd).use { input ->
            val stat = Os.fstat(fd)
            require(OsConstants.S_ISREG(stat.st_mode) && stat.st_uid == Process.myUid() &&
                stat.st_mode and 0x1ff == 0x180 && stat.st_size in 1..MAX_PLAN.toLong()) { "PRIMARY_WORKER_OUTPUT_FILE" }
            val bytes = ByteArray(stat.st_size.toInt())
            var offset = 0
            while (offset < bytes.size) { val n = input.read(bytes, offset, bytes.size - offset); require(n > 0); offset += n }
            require(input.read() == -1) { "PRIMARY_WORKER_PLAN_SIZE" }
            bytes
        }
        return Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
    }
    fun readInput(context:Context,path:String,singBox:Boolean=false)=readObject(context,path,inputLimit(singBox)).also {
        require(it.keys().asSequence().toSet()==setOf("profile","settings","dial","dnsBootstrap","vpnNetworkHandle")){"PRIMARY_WORKER_INPUT_FIELDS"}
    }
    fun readBsInput(context:Context,path:String)=readObject(context,path,MAX_BS_INPUT)
    private fun readObject(context: Context, path: String,limit:Int): JSONObject {
        val base = context.cacheDir.canonicalFile
        val file = File(path)
        require(inputName.matches(file.name) && file.absoluteFile.parentFile == base &&
            file.canonicalFile == file.absoluteFile && !Files.isSymbolicLink(file.toPath())) { "PRIMARY_WORKER_INPUT_PATH" }
        val fd = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK, 0)
        val bytes = try {
            val stat = Os.fstat(fd)
            require(OsConstants.S_ISREG(stat.st_mode) && stat.st_uid == Process.myUid() &&
                stat.st_mode and 0x1ff == 0x180 && stat.st_size in 1..limit.toLong()) { "PRIMARY_WORKER_INPUT_FILE" }
            FileInputStream(fd).use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val n = input.read(buffer); if (n < 0) break
                    require(output.size() + n <= limit) { "PRIMARY_WORKER_INPUT_SIZE" }
                    output.write(buffer, 0, n)
                }
                output.toByteArray()
            }
        } catch (error: Throwable) { try { Os.close(fd) } catch (_: Exception) {}; throw error }
        finally { removeInput(context, file) }
        val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
        return JSONObject(text)
    }
    fun removeInput(context: Context, file: File) {
        try {
            if ((inputName.matches(file.name) || outputName.matches(file.name)) && file.absoluteFile.parentFile == context.cacheDir.canonicalFile &&
                file.canonicalFile == file.absoluteFile && !Files.isSymbolicLink(file.toPath())) file.delete()
        } catch (_: Exception) {}
    }
    fun makeRunDirectory(context: Context): File = File(context.cacheDir.canonicalFile, "mcrf-run-${UUID.randomUUID()}").also {
        require(it.mkdir() && it.canonicalFile == it.absoluteFile) { "PRIMARY_WORKER_STATE_DIRECTORY" }
        try { Os.chmod(it.path, 0x1c0) } catch (_: Exception) {
            it.delete(); throw IllegalStateException("PRIMARY_WORKER_STATE_DIRECTORY")
        }
    }
    fun runDirectory(context: Context, path: String): File = File(path).also {
        require(runName.matches(it.name) && it.absoluteFile.parentFile == context.cacheDir.canonicalFile &&
            it.canonicalFile == it.absoluteFile && !Files.isSymbolicLink(it.toPath())) { "PRIMARY_WORKER_STATE_DIRECTORY" }
        val stat = Os.lstat(it.path)
        require(OsConstants.S_ISDIR(stat.st_mode) && stat.st_uid == Process.myUid() &&
            stat.st_mode and 0x1ff == 0x1c0) { "PRIMARY_WORKER_STATE_DIRECTORY" }
    }
    fun removeRunDirectory(context: Context, root: File) {
        try {
            if (!runName.matches(root.name) || root.absoluteFile.parentFile != context.cacheDir.canonicalFile ||
                root.canonicalFile != root.absoluteFile || Files.isSymbolicLink(root.toPath())) return
            // Do not follow native-created symlinks. walkFileTree's default never follows links.
            Files.walkFileTree(root.toPath(), object : java.nio.file.SimpleFileVisitor<java.nio.file.Path>() {
                override fun visitFile(file: java.nio.file.Path, attrs: java.nio.file.attribute.BasicFileAttributes): java.nio.file.FileVisitResult {
                    Files.delete(file); return java.nio.file.FileVisitResult.CONTINUE
                }
                override fun postVisitDirectory(dir: java.nio.file.Path, error: java.io.IOException?): java.nio.file.FileVisitResult {
                    if (error != null) throw error
                    Files.delete(dir); return java.nio.file.FileVisitResult.CONTINUE
                }
            })
        } catch (_: Exception) {}
    }
}
