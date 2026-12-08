package org.mcrf.client

import android.content.Context
import android.content.pm.PackageManager
import android.system.Os
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.BooleanSupplier

/** Own optional-core lifecycle. Call from the service/probe worker, never the UI thread. */
class OptionalCoreProcess private constructor(val port: Int,val username: String,val password: String,val kind: String,
                                             private val verifiedUdpRelay:Boolean=false) : AutoCloseable {
    private var process: Process?=null
    private var directory: File?=null
    private val ready=AtomicBoolean(false)
    private val closed=AtomicBoolean(false)
    private val trustRejected=AtomicBoolean(false)
    private var failureDetail:CarrierFailureDetail?=null
    private var outputThread:Thread?=null
    private var app:Context?=null
    private fun watch(child:Process,config:JSONObject,acceptReady:Boolean=false){
        val detail=CarrierFailureDetail(kind,config,listOf(username,password));failureDetail=detail
        val journal=app?.let {EngineOutputJournal(it,kind)}
        ready.set(false)
        outputThread=ChildFailureOutput.start(child.inputStream,detail){line->
            if(acceptReady&&line=="MCRF_READY")ready.set(true)
            if(journal!=null)detail.journalLine(line,allowInfo=true)?.let(journal::record)
            if(kind=="protocols"&&CompactProtocolFailure.trustFailure(line))trustRejected.set(true)
        }
    }
    fun failure(stage:String="работающее соединение"):String? {
        if(closed.get()||process?.isAlive!=false)return null
        return failureDetail?.describe(stage,process?.let {runCatching {it.exitValue()}.getOrNull()})
    }
    /** A live SDK can reject a dial/TLS handshake without exiting its listener.
     * Attach the retained safe category when an actual transfer probe fails. */
    fun diagnostic(stage:String):String?=failureDetail?.describe(stage,process?.takeIf {!it.isAlive}?.let {runCatching {it.exitValue()}.getOrNull()})
    fun transferFailure(stage:String):Exception {
        val detail=diagnostic(stage)?:"Протокольный модуль не сообщил причину."
        return if(trustRejected.get())SecurityException(detail)else java.io.IOException(detail)
    }
    private fun checkExit(child:Process,cancelled:BooleanSupplier,stage:String) {
        val code=try{waitExit(child,cancelled,10000)}catch(error:IllegalArgumentException){
            if(cancelled.asBoolean)throw error
            throw IllegalArgumentException("${error.message} ${failureDetail?.describe(stage,null).orEmpty()}",error)
        }
        outputThread?.join(250)
        require(code==0){failureDetail?.describe(stage,code)?:"$kind · $stage · код=$code · причина недоступна"}
    }
    @Synchronized override fun close() {
        val first=closed.compareAndSet(false,true)
        process?.let { child ->
            OptionalCoreTermination.release(child,first)
        };process=null
        directory?.let { root ->
            // This directory only ever contains the generated config. Refuse
            // symlinks/foreign children rather than recursively following them.
            if(root.exists()) {
                check(root.isDirectory && !Files.isSymbolicLink(root.toPath())){"Некорректная папка optional core."}
                val files=checkNotNull(root.listFiles()){"Не удалось прочитать папку optional core."}
                files.forEach {file ->
                    check(file.name=="config.json" && file.isFile && file.canonicalFile.parentFile==root.canonicalFile && !Files.isSymbolicLink(file.toPath())){"Чужой файл в папке optional core; очистка остановлена."}
                    check(file.delete() || !file.exists()){"Не удалось удалить конфигурацию optional core."}
                }
                check(root.delete() || !root.exists()){"Не удалось удалить папку optional core."}
            }
        };directory=null
    }
    fun isAlive():Boolean= !closed.get() && ready.get() && process?.isAlive==true
    @Synchronized fun isClosed():Boolean=closed.get() && process==null && directory==null
    fun bridgeOutbound(tag: String): JSONObject = OptionalCoreConfig.bridgeOutbound(tag,port,username,password,kind)
    internal fun bsEgress(serverId:String):BsNativeRoutingSnapshot.Egress {
        check(isAlive()) { "Подготовленный транспорт уже завершился." }
        return BsNativeRoutingSnapshot.Egress(serverId,port,username,password,verifiedUdpRelay)
    }
    /** All upstream connections close; the service recreates with fresh credentials. */
    fun networkChanged()=close()
    companion object {
        val kinds=setOf("xray","tls-core","protocols")
        private const val PHYSICAL_NETWORK="android-child-physical-network-v1"
        private const val PHYSICAL_METADATA="org.mcrf.engines.optional-physical-network"
        private fun strictIngressCapability(kind:String)=if(kind=="tls-core")"socks5-tcp-only-v1"else "udp-authenticated-source-port-v1"
        internal fun advertisesPhysicalNetwork(context:Context,kind:String):Boolean =
            context.packageManager.getApplicationInfo(packageName(kind),PackageManager.GET_META_DATA)
                .metaData?.getInt(PHYSICAL_METADATA)==1
        fun packageName(kind: String):String {require(kind in kinds);return "org.mcrf.engines.${if(kind=="tls-core") "tlscore" else kind}"}
        fun libraryName(kind: String):String {require(kind in kinds);return when(kind){"tls-core"->"libtls_core.so";"protocols"->"libprotocols.so";else->"libxray.so"}}
        internal fun requireStrictIngress(context:Context,kind:String) {
            executable(context,kind,strictIngress=true)
        }
        internal fun requirePhysicalNetwork(context:Context,kind:String) {
            executable(context,kind,requirePhysical=true)
        }
        private fun executable(context:Context,kind:String,requirePhysical:Boolean=false,strictIngress:Boolean=false):File {
            val pm=context.packageManager
            val plugin=try {pm.getApplicationInfo(packageName(kind),PackageManager.GET_META_DATA)} catch(_:PackageManager.NameNotFoundException){throw IllegalArgumentException("Установи отдельный подписанный пакет $kind для архитектуры телефона.")}
            val sourceCommit=EngineModules.sourceCommit(kind)
            val sourceRepository=EngineModules.sourceRepository(kind)
            require(plugin.enabled && plugin.metaData?.getInt("org.mcrf.engines.interface")==1 && plugin.metaData?.getString("org.mcrf.engines.kind")==kind &&
                plugin.metaData?.getInt("org.mcrf.engines.optional-core")==1 && plugin.metaData?.getString("org.mcrf.engines.source.commit")==sourceCommit && plugin.metaData?.getString("org.mcrf.engines.source.repository")==sourceRepository &&
                pm.checkSignatures(context.packageName,plugin.packageName)==PackageManager.SIGNATURE_MATCH) {"Подпись, исходник или интерфейс optional core не совпадает с MCRF."}
            require(!requirePhysical||kind=="protocols"||plugin.metaData?.getInt(PHYSICAL_METADATA)==1){"Обнови $kind для привязки к физической сети."}
            // The protocols module already requires the exact source-port
            // capability in its descriptor regardless of isolation policy.
            require(!strictIngress||kind=="protocols"||plugin.metaData?.getInt("org.mcrf.engines.socks_udp_source.$kind")==1) {
                "Обнови $kind для строгой изоляции VPN."
            }
            val base=File(plugin.nativeLibraryDir).canonicalFile
            return File(base,libraryName(kind)).canonicalFile.also {require(it.parentFile==base&&it.isFile&&it.canExecute()) {"Нет optional core для архитектуры Android."}}
        }
        private fun waitExit(child: Process,cancelled: BooleanSupplier,timeoutMillis: Long):Int {
            val deadline=System.nanoTime()+timeoutMillis*1_000_000
            while(System.nanoTime()<deadline){if(cancelled.asBoolean)throw IllegalArgumentException("Подключение отменено.");if(child.waitFor(50,TimeUnit.MILLISECONDS))return child.exitValue()}
            throw IllegalArgumentException("Optional core не ответил вовремя.")
        }
        private fun describe(binary: File,kind: String,cancelled: BooleanSupplier,certificateStore: String?=null,serverDns:Boolean=false,physical:Boolean=false,
                             strictIngress:Boolean=false,entryChainCapability:String?=null):JSONObject {
            val child=ProcessBuilder(binary.absolutePath,"--mcrf-describe").start()
            val detail=CarrierFailureDetail(kind,JSONObject())
            val errors=ChildFailureOutput.start(child.errorStream,detail)
            try {
            child.outputStream.close()
            val bytes=ByteArrayOutputStream();val reader=Thread({try {child.inputStream.use { input ->val buffer=ByteArray(512);while(bytes.size()<=8192){val n=input.read(buffer);if(n<0)break;bytes.write(buffer,0,n)}}}catch(_:Exception){}},"mcrf-optional-descriptor").apply {isDaemon=true;start()}
            val descriptorExit=try{waitExit(child,cancelled,3000)}catch(error:IllegalArgumentException){
                if(cancelled.asBoolean)throw error
                throw IllegalArgumentException("${error.message} ${detail.describe("проверка интерфейса движка",null)}",error)
            };errors.join(250)
            require(descriptorExit==0) {detail.describe("проверка интерфейса движка",descriptorExit)};reader.join(1000)
            require(!reader.isAlive && bytes.size() in 1..8192) {"Некорректный descriptor optional core."}
            val descriptor=JSONObject(bytes.toString("UTF-8"));val upstream=EngineModules.sourceCommit(kind)
            val ingress=EngineModules.ingress(kind)
            require(descriptor.getInt("api")==1 && descriptor.getString("kind")==kind && descriptor.getString("upstream")==upstream && descriptor.getString("ingress")==ingress) {"Обнови optional core: несовместимый API или исходник."}
            if(kind=="protocols"){
                val required=setOf("tuic","anytls","naive-cronet","ssh-host-key","udp-authenticated-source-port-v1","android-child-physical-network-v1")
                val values=descriptor.getJSONArray("capabilities")
                require(required.all {need->(0 until values.length()).any {values.getString(it)==need}}){"Протокольный модуль не подтверждает исходные протоколы и защищённый UDP."}
            }
            if(strictIngress&&kind!="protocols"){
                val values=descriptor.getJSONArray("capabilities")
                require((0 until values.length()).any {values.getString(it)==strictIngressCapability(kind)}) {
                    "Модуль $kind не подтвердил защищённый локальный вход."
                }
            }
            if(certificateStore!=null){val capabilities=descriptor.getJSONArray("capabilities");require((0 until capabilities.length()).any {capabilities.getString(it)=="certificate-store"}) {"Обнови TLS core для выбранного CA store."}}
            if(serverDns){val capabilities=descriptor.getJSONArray("capabilities");require((0 until capabilities.length()).any {capabilities.getString(it)=="server-address-dns-v1"}) {"Обнови внешний движок для передачи выбранного DNS адресов серверов."}}
            if(entryChainCapability!=null){val capabilities=descriptor.getJSONArray("capabilities");require((0 until capabilities.length()).any {capabilities.getString(it)==entryChainCapability}) {NativeDefaultExit.missingCapability(entryChainCapability)}}
            if(physical){val capabilities=descriptor.getJSONArray("capabilities");require((0 until capabilities.length()).any {capabilities.getString(it)==PHYSICAL_NETWORK}) {"Модуль $kind не подтвердил привязку к физической сети."}}
            OptionalCoreTermination.release(child,false)
            return descriptor
            }catch(error:Throwable){OptionalCoreRetirement.fail(error,AutoCloseable {OptionalCoreTermination.release(child,false)})}
        }
        /** Same-signer, metadata and API checked read-only capability discovery. */
        fun capabilities(context:Context,kind:String,cancelled:BooleanSupplier):Set<String> {
            val descriptor=describe(executable(context,kind),kind,cancelled)
            val capabilities=descriptor.getJSONArray("capabilities")
            return (0 until capabilities.length()).map {capabilities.getString(it)}.toSet()
        }
        /** vpn=true requires the service to exclude this application's UID from
         * TUN. A subprocess cannot use the in-process libbox FD protector. */
        fun start(context:Context,request:OptionalCoreConfig.Request,cancelled:BooleanSupplier,vpn:Boolean,vpnUidBypassConfigured:Boolean,
                  strictIngress:Boolean):OptionalCoreProcess {
            val physical=request.physicalNetworkHandle!=null
            require(!vpn || vpnUidBypassConfigured || request.physicalNetworkHandle?.let {it>0}==true) {"VPN требует привязки дополнительного ядра к физической сети."}
            val binary=executable(context,request.kind,physical,strictIngress)
            describe(binary,request.kind,cancelled,request.certificateStore,request.serverDns!=null,physical,strictIngress,
                NativeDefaultExit.capability(request.outbound))
            val port=ServerSocket(0,1,InetAddress.getByName("127.0.0.1")).use {it.localPort}
            val owner=OptionalCoreProcess(port,UUID.randomUUID().toString(),UUID.randomUUID().toString(),request.kind,
                verifiedUdpRelay=strictIngress&&request.kind=="xray").apply {app=context.applicationContext}
            try {
                if(cancelled.asBoolean)throw IllegalArgumentException("Подключение отменено.")
                val dir=File(context.cacheDir,"mcrf-optional-${UUID.randomUUID()}");require(dir.mkdir());owner.directory=dir;Os.chmod(dir.absolutePath,0x1c0)
                val config=OptionalCoreConfig.privateConfig(request,port,owner.username,owner.password)
                val file=File(dir,"config.json");val data=config.toString().toByteArray()
                require(data.size<=65536) {"Профиль optional core больше 64 КБ."};require(file.createNewFile());Os.chmod(file.absolutePath,0x180);FileOutputStream(file).use {it.write(data)}
                // Native parsing is mandatory, even after model validation.
                val check=ProcessBuilder(binary.absolutePath,"--mcrf-check",file.absolutePath).directory(dir).redirectErrorStream(true).start()
                owner.process=check;owner.watch(check,config);check.outputStream.close();owner.checkExit(check,cancelled,"проверка профиля")
                val child=ProcessBuilder(binary.absolutePath,"--mcrf-config",file.absolutePath).directory(dir).redirectErrorStream(true).start();owner.process=child
                owner.watch(child,config,true)
                val deadline=System.nanoTime()+10_000_000_000L
                while(System.nanoTime()<deadline){
                    if(cancelled.asBoolean)throw IllegalArgumentException("Подключение отменено.")
                    if(!child.isAlive){owner.outputThread?.join(250);throw IllegalArgumentException(owner.failure("выход до готовности")?:"${request.kind}: процесс завершился, причина недоступна")}
                    if(owner.ready.get()&&NativeCarrier.socksReady(port,owner.username,owner.password))return owner
                    Thread.sleep(50)
                }
                throw IllegalArgumentException("Optional core не открыл защищённый SOCKS listener. ${owner.failureDetail?.describe("ожидание готовности истекло",null).orEmpty()}")
            } catch(error:Throwable){OptionalCoreRetirement.fail(error,owner)}
        }
        /** Read-only module/config preflight. Native construction/close only;
         * this does not bind a SOCKS/TUN/UDP listener or consume a server token. */
        fun check(context:Context,request:OptionalCoreConfig.Request,cancelled:BooleanSupplier,strictIngress:Boolean=false) {
            val physical=request.physicalNetworkHandle!=null
            val binary=executable(context,request.kind,physical,strictIngress)
            describe(binary,request.kind,cancelled,request.certificateStore,request.serverDns!=null,physical,strictIngress,
                NativeDefaultExit.capability(request.outbound))
            val owner=OptionalCoreProcess(10900,UUID.randomUUID().toString(),UUID.randomUUID().toString(),request.kind).apply {app=context.applicationContext}
            try {
                if(cancelled.asBoolean)throw IllegalArgumentException("Проверка отменена.")
                val dir=File(context.cacheDir,"mcrf-optional-${UUID.randomUUID()}");require(dir.mkdir());owner.directory=dir;Os.chmod(dir.absolutePath,0x1c0)
                val config=OptionalCoreConfig.privateConfig(request,owner.port,owner.username,owner.password)
                val data=config.toString().toByteArray();require(data.size<=65536)
                val file=File(dir,"config.json");require(file.createNewFile());Os.chmod(file.absolutePath,0x180);FileOutputStream(file).use {it.write(data)}
                val child=ProcessBuilder(binary.absolutePath,"--mcrf-check",file.absolutePath).directory(dir).redirectErrorStream(true).start();owner.process=child
                owner.watch(child,config);child.outputStream.close();owner.checkExit(child,cancelled,"проверка профиля")
            }catch(error:Throwable){OptionalCoreRetirement.fail(error,owner)}
            OptionalCoreRetirement.drain(owner)
        }
    }
}
