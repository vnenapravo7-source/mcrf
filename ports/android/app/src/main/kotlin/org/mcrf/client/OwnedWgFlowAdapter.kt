package org.mcrf.client

import android.content.Context
import android.net.LocalServerSocket
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileDescriptor
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Local packet-to-flow helper. The signed executable never receives profile keys. */
internal class OwnedWgFlowAdapter private constructor(
    val port:Int,
    private val packet:ParcelFileDescriptor,
    val username:String,
    val password:String,
    private val child:Process,
    private val retire:RetryingEngineRelease,
):AutoCloseable {
    fun alive()=child.isAlive

    fun duplicatePacket():ParcelFileDescriptor {
        check(child.isAlive) {"PACKET_FLOW_CHILD_EXITED"}
        return ParcelFileDescriptor.dup(packet.fileDescriptor)
    }

    override fun close()=retire.close()
    override fun toString()="OwnedWgFlowAdapter(redacted)"

    companion object {
        private val ready=Regex("READY 127\\.0\\.0\\.1:([1-9][0-9]{0,4})")
        private fun nonce()=UUID.randomUUID().toString().replace("-", "")

        fun open(context:Context,snapshot:EngineUpdatePacket.Snapshot,plan:CompactWireGuardPlan.Plan,
                 cancelled:()->Boolean,verifyPeer:Boolean=false):OwnedWgFlowAdapter {
            check(Looper.myLooper()!=Looper.getMainLooper()&&snapshot.packetFlow) {"PACKET_FLOW_NOT_ADVERTISED"}
            val usage=EngineUpdateGate.acquireUsage(context)?:error("PACKET_BACKEND_UPDATE_BUSY")
            var process:Process?=null
            var packet:ParcelFileDescriptor?=null
            val retire=RetryingEngineRelease {
                process?.let {child ->
                    runCatching {child.outputStream.close()}
                    if(child.isAlive&&!child.waitFor(1,TimeUnit.SECONDS))child.destroyForcibly()
                    check(child.waitFor(3,TimeUnit.SECONDS)&&!child.isAlive) {"PACKET_FLOW_CLEANUP_PENDING"}
                    runCatching {child.inputStream.close()}
                    runCatching {child.errorStream.close()}
                }
                packet?.close()
                packet=null
                usage.close()
            }
            try {
                val executable=ClientPacketBackendLoader.flowExecutable(context,snapshot.apkSha256)
                val dir=context.cacheDir.canonicalFile
                val nonce=nonce()
                val control="mcrf-wgflow-$nonce"
                val username=nonce()
                val password=nonce()
                val config=JSONObject().put("schema",1).put("control",control).put("nonce",nonce)
                    .put("owner_pid",android.os.Process.myPid()).put("mtu",plan.mtu)
                    .put("addresses",JSONArray(plan.addresses.map {it.substringBefore('/')}))
                    .put("allowed_ips",JSONArray(plan.routes.map {ClientTunCidr.parse(it).toString()}))
                    .put("username",username).put("password",password)
                if(verifyPeer)config.put("verify_peer",true)
                val deadline=SystemClock.elapsedRealtime()+5_000
                fun remaining():Int {
                    check(!cancelled()&&!Thread.currentThread().isInterrupted) {"PACKET_FLOW_CANCELLED"}
                    val left=deadline-SystemClock.elapsedRealtime()
                    check(left>0) {"PACKET_FLOW_START_TIMEOUT"}
                    return left.toInt()
                }
                val left=FileDescriptor();val right=FileDescriptor()
                try {
                    remaining()
                    Os.socketpair(OsConstants.AF_UNIX,OsConstants.SOCK_DGRAM or OsConstants.SOCK_CLOEXEC or OsConstants.SOCK_NONBLOCK,0,left,right)
                    packet=ParcelFileDescriptor.dup(left)
                    val child=LocalServerSocket(control).use {server ->
                        val child=ProcessBuilder(executable.absolutePath,"--run").directory(dir).start()
                        process=child
                        val bytes=(config.toString()+"\n").toByteArray(Charsets.UTF_8)
                        try {
                            require(bytes.size<=128*1024) {"PACKET_FLOW_CONFIG_LIMIT"}
                            child.outputStream.apply {write(bytes);flush()}
                        }finally {bytes.fill(0)}
                        var transferred=false
                        while(!transferred) {
                            requireChildAlive(child)
                            val poll=StructPollfd().apply {fd=server.fileDescriptor;events=OsConstants.POLLIN.toShort()}
                            Os.poll(arrayOf(poll),minOf(remaining(),100))
                            if(poll.revents.toInt() and OsConstants.POLLIN==0)continue
                            server.accept().use accept@{client ->
                                val peer=client.peerCredentials
                                if(peer.uid!=android.os.Process.myUid()||!ownedPeer(peer.pid,executable,dir))return@accept
                                client.soTimeout=remaining()
                                check(readBoundedLine(client.inputStream,80)=="WG_FLOW_FD_V1 $nonce") {"PACKET_FLOW_CONTROL_CHALLENGE"}
                                client.setFileDescriptorsForSend(arrayOf(right))
                                client.outputStream.apply {write(1);flush()}
                                client.setFileDescriptorsForSend(null)
                                transferred=true
                            }
                        }
                        child
                    }
                    val result=FutureTask {readBoundedLine(child.inputStream,40)}
                    Thread(result,"mcrf-wg-flow-ready").apply {isDaemon=true;start()}
                    while(!result.isDone) {
                        requireChildAlive(child)
                        Thread.sleep(minOf(remaining(),20).toLong())
                    }
                    remaining()
                    requireChildAlive(child)
                    val port=ready.matchEntire(result.get())?.groupValues?.get(1)?.toIntOrNull()?:error("PACKET_FLOW_READY")
                    require(port in 1..65535&&child.isAlive) {"PACKET_FLOW_READY"}
                    return OwnedWgFlowAdapter(port,requireNotNull(packet),username,password,child,retire)
                }finally {
                    if(left.valid())runCatching {Os.close(left)}
                    if(right.valid())runCatching {Os.close(right)}
                }
            }catch(error:Throwable) {
                try {retire.close()}catch(cleanup:Exception){error.addSuppressed(cleanup)}
                if(error is InterruptedException)Thread.currentThread().interrupt()
                throw error
            }
        }

        private fun ownedPeer(pid:Int,executable:File,directory:File):Boolean = pid>0 && runCatching {
            val stat=CarrierProcessGroupProof.stat(pid,File("/proc/$pid/stat").readText())
            stat.parent==android.os.Process.myPid() && Os.readlink("/proc/$pid/exe")==executable.path &&
                Os.readlink("/proc/$pid/cwd")==directory.path
        }.getOrDefault(false)

        private fun requireChildAlive(child:Process) {
            if(child.isAlive)return
            val code=runCatching {readBoundedLine(child.errorStream,64)}.getOrDefault("")
            val explanation=when(code) {
                "WG_FLOW_CONFIG","WG_FLOW_CONFIG_ADDRESS","WG_FLOW_CONFIG_PREFIX","WG_FLOW_ADDRESS","WG_FLOW_PREFIX" -> "параметры адресов или маршрутов отклонены"
                "WG_FLOW_BROKER_CONNECT","WG_FLOW_BROKER_OWNER","WG_FLOW_BROKER_REQUEST","WG_FLOW_BROKER_FD","WG_FLOW_PIPE_REQUIRED" -> "не удалось передать защищённый канал пакетов"
                "WG_FLOW_INTERFACE","WG_FLOW_PACKET_CLOSED" -> "канал пакетов не запустился или был закрыт"
                "WG_FLOW_SOCKS_AUTH","WG_FLOW_SOCKS_LISTEN","WG_FLOW_READY_WRITE" -> "локальный SOCKS не запустился"
                else -> "дочерний процесс завершился на этапе запуска"
            }
            throw IllegalStateException("Адаптер WG/AWG: $explanation. Код завершения ${child.exitValue()}.")
        }

        private fun readBoundedLine(input:InputStream,limit:Int):String {
            val bytes=ByteArrayOutputStream()
            while(bytes.size()<limit) {
                val next=input.read()
                if(next=='\n'.code)return bytes.toString("US-ASCII")
                check(next in 0x20..0x7e) {"PACKET_FLOW_CONTROL_FRAME"}
                bytes.write(next)
            }
            error("PACKET_FLOW_CONTROL_LIMIT")
        }
    }
}
