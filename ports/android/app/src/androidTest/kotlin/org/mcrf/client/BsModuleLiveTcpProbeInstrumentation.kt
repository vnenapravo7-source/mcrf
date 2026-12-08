package org.mcrf.client

import android.app.Activity
import android.app.Application
import android.app.Instrumentation
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.LocalServerSocket
import android.os.Bundle
import android.os.IBinder
import android.os.SystemClock
import java.io.File
import java.io.DataInputStream
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** Debug AndroidTest only. Bind the real ordinary worker BEFORE starting a saved
 * profile from main/UI. This never changes the production module allowlist.
 * Explicit APK/native SHA arguments are mandatory; bundled/diagnostic paths fail.
 */
class BsModuleLiveTcpProbeInstrumentation:Instrumentation() {
    private var args=Bundle()
    private var ownedCertificate:ByteArray?=null
    override fun onCreate(arguments:Bundle?){super.onCreate(arguments);args=arguments?:Bundle();start()}
    private fun field(owner:Any,name:String)=owner.javaClass.getDeclaredField(name).apply {isAccessible=true}
    private fun value(owner:Any,name:String):Any?=field(owner,name).get(owner)
    override fun onStart() {
        val report=Bundle();var code=Activity.RESULT_CANCELED
        val context=targetContext
        val ready=File(context.cacheDir,"bs-module-live-probe.ready")
        val verdict=File(context.cacheDir,"bs-module-live-probe.result")
        val release=File(context.cacheDir,"bs-module-live-probe.release")
        val service=AtomicReference<ClientPrimaryWorkerService?>()
        val bound=CountDownLatch(1)
        var binding=false;var native:CsqttDirectTunSession?=null
        var oldChannel:BsLiveTcpOwnerChannel?=null;var probe:BsLiveTcpOwnerChannel?=null
        val connection=object:ServiceConnection {
            override fun onServiceConnected(name:ComponentName,binder:IBinder) {
                val owner=binder.javaClass.declaredFields.firstOrNull {ClientPrimaryWorkerService::class.java.isAssignableFrom(it.type)}
                service.set(owner?.apply {isAccessible=true}?.get(binder) as? ClientPrimaryWorkerService)
                bound.countDown()
            }
            override fun onServiceDisconnected(name:ComponentName){service.set(null)}
        }
        try {
            check(BuildConfig.DEBUG&&BuildConfig.ISOLATED_UI_FIXTURE&&args.getString("allowCandidateProbe")=="true")
            verdict.delete();release.delete()
            check(context.packageName=="org.mcrf.client.onboardingfixture")
            check(Application.getProcessName()==context.packageName+":primary")
            val expected=args.getString("moduleSha256").orEmpty()
            val executableSha=args.getString("nativeSha256").orEmpty()
            check(listOf(expected,executableSha).all {it.matches(Regex("[0-9a-f]{64}"))})
            check(BsNativeContract.pin(context)==expected)
            val app=BsEnginePackage.installation(context)
            check(app.metaData?.get("org.mcrf.engines.bs_live_tcp")==1)
            check(context.packageManager.getPackageInfo("org.mcrf.engines.bs",0).longVersionCode>40)
            if(args.getString("ownedTarget")=="true") {
                val expectedCert=args.getString("ownedCertSha256").orEmpty()
                check(expectedCert.matches(Regex("[0-9a-f]{64}")))
                ownedCertificate=LocalServerSocket("mcrf.bs41.probe.input").use {input->
                    sendStatus(1,Bundle().apply {putString("stage","READY_FOR_BS41_PROBE_CERT")})
                    input.accept().use {channel->
                        check(channel.peerCredentials.uid in setOf(0,2000));channel.soTimeout=8_000
                        val reader=DataInputStream(channel.inputStream)
                        ByteArray(reader.readUnsignedShort().also {check(it in 32..4096)}).also {der->
                            reader.readFully(der)
                            check(java.security.MessageDigest.getInstance("SHA-256").digest(der)
                                .joinToString(""){"%02x".format(it.toInt()and 255)}==expectedCert)
                            channel.outputStream.write(1);channel.outputStream.flush()
                        }
                    }
                }
            }
            runOnMainSync {binding=context.bindService(Intent(context,ClientPrimaryWorkerService::class.java),connection,Context.BIND_AUTO_CREATE)}
            check(binding&&bound.await(10,TimeUnit.SECONDS)&&service.get()!=null)
            ready.writeText("WAITING_FOR_ORDINARY_MODULE_WORKER")
            sendStatus(1,Bundle().apply {putString("stage","START_SAVED_BS_PROFILE_NOW")})
            val deadline=SystemClock.elapsedRealtime()+120_000
            var backend:BsNativeWorkerBackend?=null
            while(SystemClock.elapsedRealtime()<deadline) {
                backend=service.get()?.let {value(it,"bsBackend") as? BsNativeWorkerBackend}
                native=backend?.let {value(it,"session") as? CsqttDirectTunSession}
                if(native?.isAlive()==true)break
                Thread.sleep(100)
            }
            val worker=checkNotNull(backend)
            val session=checkNotNull(native)
            check(session.isAlive()&&value(session,"nativeRouting")!=null&&value(session,"routerOnly")==false)
            val executable=checkNotNull(value(session,"executable") as? File)
            check(executable.canonicalFile==File(app.nativeLibraryDir,"libcsqtt_transport.so").canonicalFile)
            check(ClientPrimaryWorkerWire.hashFile(executable)==executableSha)
            val token=value(session,"token") as Long
            val ipc=value(session,"ipc") as CarrierIpcWriter
            oldChannel=value(session,"liveTcp") as BsLiveTcpOwnerChannel
            probe=BsLiveTcpOwnerChannel(token,BsLiveTcpReply.CONTRACT,
                {service.get()!=null&&value(worker,"session")===session&&session.isAlive()},SystemClock::elapsedRealtime,ipc::offer)
            field(session,"liveTcp").set(session,probe)
            check(worker.activeConnections() is LiveConnectionSnapshot.Available)
            verifyHttps(context,worker,report)
            report.putString("moduleSha256",expected)
            report.putString("nativeSha256",executableSha)
            report.putString("result","BS_MODULE_LIVE_TCP_PHYSICAL_PASS")
            code=Activity.RESULT_OK
        }catch(error:Throwable){report.putString("result","BS_MODULE_LIVE_TCP_NOT_ACCEPTED");report.putString("failureType",error.javaClass.simpleName)}
        finally {
            if(ready.exists()&&args.getString("holdAfterResult")=="true") {
              runCatching {
                val value=org.json.JSONObject().put("result",report.getString("result"))
                    .put("moduleSha256",args.getString("moduleSha256"))
                val file=android.util.AtomicFile(verdict)
                file.startWrite().also {out->out.write(value.toString().toByteArray(Charsets.UTF_8));file.finishWrite(out)}
                sendStatus(2,report)
                val deadline=SystemClock.elapsedRealtime()+120_000
                while(!release.exists()&&SystemClock.elapsedRealtime()<deadline)Thread.sleep(100)
                if(!release.exists())code=Activity.RESULT_CANCELED
              }.onFailure {report.putString("probeCoordinationFailure",it.javaClass.simpleName);code=Activity.RESULT_CANCELED}
            }
            probe?.close()
            if(native!=null&&oldChannel!=null)field(native!!,"liveTcp").set(native,oldChannel)
            ready.delete()
            release.delete()
            if(binding)runOnMainSync {context.unbindService(connection)}
            ownedCertificate?.fill(0);ownedCertificate=null
        }
        finish(code,report)
    }

    private fun verifyHttps(context:Context,worker:BsNativeWorkerBackend,report:Bundle) {
        val manager=context.getSystemService(ConnectivityManager::class.java)
        val network=checkNotNull(manager.activeNetwork)
        check(manager.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)==true)
        val owned=ownedCertificate!=null
        val host=if(owned)"192.0.2.80"else "speed.cloudflare.com"
        val address=if(owned)android.net.InetAddresses.parseNumericAddress(host)else network.getAllByName(host).first()
        fun await(open:Boolean) {
            val deadline=SystemClock.elapsedRealtime()+7_000
            do {
                val snapshot=worker.activeConnections()
                if(snapshot is LiveConnectionSnapshot.Available) {
                    check(snapshot.protectedTcp)
                    val matching=snapshot.rows.filter {it.network=="tcp"&&it.destination.endsWith(":443")&&runCatching {
                        android.net.InetAddresses.parseNumericAddress(it.destination.substringBeforeLast(':').removeSurrounding("[","]"))==address
                    }.getOrDefault(false)}
                    check(matching.all {it.sent==null&&it.received==null})
                    if(open&&matching.isNotEmpty()||!open&&!snapshot.truncated&&matching.isEmpty())return
                }
                Thread.sleep(150)
            }while(SystemClock.elapsedRealtime()<deadline)
            error("BS_MODULE_LIVE_TCP_ROW_MISMATCH")
        }
        await(false)
        network.socketFactory.createSocket().use {tcp->
            tcp.connect(InetSocketAddress(address,443),9_000)
            val factory=ownedCertificate?.let {der->
                val certificate=java.security.cert.CertificateFactory.getInstance("X.509").generateCertificate(der.inputStream())
                val store=java.security.KeyStore.getInstance(java.security.KeyStore.getDefaultType()).apply {
                    load(null,null);setCertificateEntry("owned-bs41-target",certificate)
                }
                val trust=javax.net.ssl.TrustManagerFactory.getInstance(javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm()).apply {init(store)}
                javax.net.ssl.SSLContext.getInstance("TLS").apply {init(null,trust.trustManagers,null)}.socketFactory
            }?: (SSLSocketFactory.getDefault() as SSLSocketFactory)
            (factory.createSocket(tcp,host,443,true) as SSLSocket).use {tls->
                tls.sslParameters=tls.sslParameters.apply {endpointIdentificationAlgorithm="HTTPS"};tls.soTimeout=9_000
                tls.startHandshake()
                // The owned HTTP/1.0 peer closes after its response. Prove the
                // separately held TLS socket exists BEFORE asking it for 204.
                if(owned)await(true)
                val path=if(owned)"/generate_204"else"/__down?bytes=8388608"
                tls.outputStream.write("GET $path HTTP/1.1\r\nHost: $host\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                val status=tls.inputStream.bufferedReader().readLine().orEmpty()
                val expected=if(owned)204 else 200
                check(status.startsWith("HTTP/1.1 $expected ")||status.startsWith("HTTP/1.0 $expected "))
                if(!owned)await(true)
            }
        }
        await(false)
        report.putBoolean("httpsVerified",true);report.putInt("httpsStatus",if(owned)204 else 200)
        report.putBoolean("rowRetired",true)
    }
}
