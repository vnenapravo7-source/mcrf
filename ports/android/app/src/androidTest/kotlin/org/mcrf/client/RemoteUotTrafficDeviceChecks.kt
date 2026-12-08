package org.mcrf.client

import android.app.Instrumentation
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import org.mcrf.engine.spi.v1.Engine
import java.io.*
import java.net.*
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.util.UUID
import javax.net.ssl.*

/** WAN traffic through authenticated peers on the user's owned test server. No profile/token writes. */
internal object RemoteUotTrafficDeviceChecks {
 internal data class Response(val headers:Map<String,String>,val body:ByteArray)
 fun run(test:Instrumentation,name:String,sniff:Boolean=false):String {
  val context=test.targetContext
  check(BuildConfig.DEBUG&&BuildConfig.ISOLATED_UI_FIXTURE)
  require(name.matches(Regex("qa-remote-uot-[0-9a-f]{32}\\.json")))
  val file=File(context.cacheDir,name);check(file.length() in 1..16384)
  val plan=try {JSONObject(file.readText())}finally{check(file.delete())}
  check(plan.getString("host")=="179.254.154.28")
  val host=InetAddress.getByName(plan.getString("host")) as Inet4Address
  val certificate=File(context.cacheDir,"qa-uot-cert.pem");check(certificate.isFile)
  val trust=KeyStore.getInstance(KeyStore.getDefaultType()).apply {load(null);setCertificateEntry("owned",certificate.inputStream().use {CertificateFactory.getInstance("X.509").generateCertificate(it)})}
  val factory=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {init(trust)}
  val tls=SSLContext.getInstance(if(plan.optBoolean("tls12"))"TLSv1.2" else "TLS").apply {init(null,factory.trustManagers,null)}.socketFactory
  val network=checkNotNull(DirectAccessCheck.physical(context))
  val resultName=if(sniff)"qa-remote-uot-sniff-results.json" else "qa-remote-uot-results.json"
  val rows=JSONArray();var phase="prepare";var current="none";var failures=0
  try {
   for(protocol in listOf("shadowsocks","naive-tcp","naive-quic"))for(version in listOf(0,1,2,-1)) {
    if(sniff&&(protocol!="shadowsocks"||version!=0))continue
    if(plan.optBoolean("singleCase")&&(protocol!="shadowsocks"||version!=0))continue
    current="$protocol/$version";phase="configure"
    val localSecret=UUID.randomUUID().toString();val port=ServerSocket(0).use {it.localPort}
    val outbound=JSONObject().put("type",if(protocol=="shadowsocks")protocol else "naive").put("tag","remote")
     .put("server",host.hostAddress).put("server_port",plan.getJSONObject("ports").getInt(protocol)).put("password",plan.getString("password"))
    if(protocol=="shadowsocks")outbound.put("method","chacha20-ietf-poly1305")
    else outbound.put("username",plan.getString("username")).put("quic",protocol=="naive-quic")
     .put("tls",JSONObject().put("enabled",true).put("server_name","qa-naive.invalid").put("certificate_path",certificate.path))
    outbound.put("udp_over_tcp",when(version){-1->false;0->true;else->JSONObject().put("enabled",true).put("version",version)})
    val config=JSONObject().put("inbounds",JSONArray().put(JSONObject().put("type","mixed").put("listen","127.0.0.1").put("listen_port",port)
     .put("users",JSONArray().put(JSONObject().put("username","owned").put("password",localSecret)))))
     .put("outbounds",JSONArray().put(outbound)).put("route",JSONObject().put("final","remote"))
    if(sniff)config.getJSONObject("route").put("rules",JSONArray().put(JSONObject().put("action","sniff").apply {
     if(plan.optBoolean("slowSniff"))put("timeout","3s")
    }))
    val debugPort=if(sniff&&plan.optBoolean("stacks"))ServerSocket(0).use {it.localPort}else 0
    if(debugPort>0)config.put("experimental",JSONObject().put("debug",JSONObject().put("listen","127.0.0.1:$debugPort")))
    val sampler=java.util.concurrent.Executors.newSingleThreadScheduledExecutor()
    var sample:java.util.concurrent.Future<*>?=null
    fun captureStacks(){
     val connection=URL("http://127.0.0.1:$debugPort/debug/pprof/goroutine?debug=2").openConnection() as HttpURLConnection
     try {
      connection.connectTimeout=2000;connection.readTimeout=2000
      val raw=connection.inputStream.bufferedReader().use {it.readText()};check(raw.length<=2097152)
      val safe=raw.lineSequence().mapNotNull {line->
       if(line.matches(Regex("goroutine [0-9]+ \\[[a-zA-Z0-9 ,:]+]:")))line else {
        val symbol=line.substringBeforeLast('(',"")
        symbol.takeIf {it.isNotBlank()&&it.matches(Regex("[A-Za-z0-9_./()*\\[\\]{}<>:-]+"))}
       }
      }.joinToString("\n")
      File(context.getExternalFilesDir(null),"qa-ss-sniff-stacks.txt").writeText(safe)
     }catch(error:Exception){File(context.getExternalFilesDir(null),"qa-ss-sniff-stacks.txt").writeText("CAPTURE_FAIL ${error.javaClass.simpleName}")}
     finally{connection.disconnect()}
    }
    val settings=ClientPrimarySelection.envelope(config,false,false);val generation=System.nanoTime().coerceAtLeast(1)
    val platform=PhysicalProxyPlatform(context,network,generation){}
    phase="bind"
    val worker=try {ClientPrimaryWorker.connect(context,"singbox",generation,platform,ClientPrimaryProbeWorkerService::class.java)}catch(error:Throwable){platform.close();throw error}
    try {
     phase="validate";check(worker.validate("",settings,Engine.Mode.PROXY).supported)
     phase="start";worker.start("",settings,Engine.Mode.PROXY)
     val begin=SystemClock.elapsedRealtime();val expectedUdp=version>=0||protocol=="shadowsocks"
     phase="udp"
     var echoed=0;var dns=false;var rawOversize:Boolean?=null
     if(!plan.optBoolean("diagnosticTcpOnly"))QaOwnedSocks.open(port,localSecret).use {control->DatagramSocket(InetSocketAddress("127.0.0.1",0)).use {udp->
      val relay=QaOwnedSocks.command(control,3,InetAddress.getByName("127.0.0.1") as Inet4Address,udp.localPort)
      udp.soTimeout=if(expectedUdp)8000 else 1500
      for(index in 0 until if(expectedUdp)16 else 1){
       val sizes=if(version<0)listOf(64,512,1000,1200)else listOf(64,512,1200,4000)
       val body=ByteArray(sizes[index%4]).also {SecureRandom().nextBytes(it)}
       val payload=plan.getString("probeSecret").toByteArray()+byteArrayOf(':'.code.toByte())+body
       val received=try {QaOwnedSocks.udp(udp,relay,host,plan.getInt("echoPort"),payload)}catch(_:SocketTimeoutException){null}
       if(!expectedUdp){check(received==null){"REMOTE_UDP_DISABLED_BYPASSED"};break}
       check(received!=null)
       val split=received.indexOf('\n'.code.toByte());check(split>0&&String(received.copyOfRange(0,split))==host.hostAddress)
       check(received.copyOfRange(split+1,received.size).contentEquals(body));echoed++
      }
      if(expectedUdp){
       phase="dns";udp.soTimeout=8000
       val query=byteArrayOf(0x71,0x39,1,0,0,1,0,0,0,0,0,0,7)+"example".toByteArray()+byteArrayOf(3)+"com".toByteArray()+byteArrayOf(0,0,1,0,1)
       val reply=QaOwnedSocks.udp(udp,relay,InetAddress.getByName("1.1.1.1") as Inet4Address,53,query)
       check(reply.size>=12&&reply[0]==query[0]&&reply[1]==query[1]&&(reply[3].toInt() and 15)==0&&((reply[6].toInt() and 255)*256+(reply[7].toInt() and 255))>0)
       dns=true
       if(version<0){
        // Plain UDP is subject to WAN PMTU/fragmentation. Measure its oversized
        // behavior separately; standard datagrams above remain mandatory.
        val body=ByteArray(4000).also {SecureRandom().nextBytes(it)}
        udp.soTimeout=1500
        rawOversize=try {
         val reply=QaOwnedSocks.udp(udp,relay,host,plan.getInt("echoPort"),plan.getString("probeSecret").toByteArray()+byteArrayOf(':'.code.toByte())+body)
         val split=reply.indexOf('\n'.code.toByte());split>0&&reply.copyOfRange(split+1,reply.size).contentEquals(body)
        }catch(_:SocketTimeoutException){false}
       }
      }
     }}
     phase="public-https"
     val trace=request(port,localSecret,InetAddress.getByName("1.1.1.1") as Inet4Address,443,"one.one.one.one",SSLSocketFactory.getDefault() as SSLSocketFactory,"GET","/cdn-cgi/trace",null,null)
     check(String(trace.body).lineSequence().any {it.trim()=="ip=${host.hostAddress}"}){"REMOTE_EGRESS_MISMATCH"}
     phase="upload"
     val upload=ByteArray(1048576).also {SecureRandom().nextBytes(it)}
     val originName=if(plan.optBoolean("numericOrigin"))plan.getString("host")else"qa-naive.invalid"
     val sent=request(port,localSecret,host,plan.getInt("originPort"),originName,tls,"POST","/upload",upload,plan.getString("probeSecret")){
      phase="upload-$it"
      if(it=="tls"&&debugPort>0)sample=sampler.schedule(::captureStacks,4,java.util.concurrent.TimeUnit.SECONDS)
     }
     val receipt=JSONObject(String(sent.body));check(receipt.getInt("bytes")==upload.size&&receipt.getString("sha256")==sha(upload)&&receipt.getString("source")==host.hostAddress)
     phase="download"
     val downloaded=request(port,localSecret,host,plan.getInt("originPort"),originName,tls,"GET","/download",null,plan.getString("probeSecret")){phase="download-$it"}
     check(downloaded.body.size==1048576&&downloaded.body.indices.all {(downloaded.body[it].toInt() and 255)==it%251})
     check(downloaded.headers["x-qa-source"]==host.hostAddress)
     rows.put(JSONObject().put("case",current).put("udpPackets",echoed).put("udpExpected",expectedUdp).put("dns",dns)
      .put("httpsEgressOwned",true).put("uploadBytes",upload.size).put("downloadBytes",downloaded.body.size).put("hashVerified",true)
      .put("rawUdp4000",rawOversize?:JSONObject.NULL)
      .put("elapsedMs",SystemClock.elapsedRealtime()-begin))
    }catch(error:Exception){
     failures++;rows.put(JSONObject().put("case",current).put("phase",phase).put("failureType",error.javaClass.simpleName).put("passed",false)
      .put("at",error.stackTrace.take(3).joinToString("|"){it.className.substringAfterLast('.')+":"+it.lineNumber}))
    }finally{sample?.cancel(true);sampler.shutdownNow();try {worker.close()}finally{platform.close()}}
    File(context.getExternalFilesDir(null),resultName).writeText(JSONObject().put("cases",rows).put("failures",failures).toString())
   }
   check(failures==0){"REMOTE_UOT_CASES_FAILED_$failures"}
   File(context.getExternalFilesDir(null),resultName).writeText(JSONObject().put("cases",rows).toString())
   return if(plan.optBoolean("diagnosticTcpOnly"))"REMOTE_SS_TCP_DIAGNOSTIC_PASS cases=${rows.length()} sniff=$sniff UDP_and_DNS_not_tested=true HTTPS_egress=owned uploadBytes=${rows.length()*1048576L} downloadBytes=${rows.length()*1048576L} sha256=true"
    else "REMOTE_UOT_TRAFFIC_PASS cases=${rows.length()} sniff=$sniff DNS=true HTTPS_egress=owned uploadBytes=${rows.length()*1048576L} downloadBytes=${rows.length()*1048576L} sha256=true"
  }catch(error:Throwable){
   File(context.getExternalFilesDir(null),resultName).writeText(JSONObject().put("cases",rows).put("phase",phase).put("case",current).put("failureType",error.javaClass.simpleName).toString())
   throw IllegalStateException("REMOTE_UOT_FAIL phase=$phase case=$current completed=${rows.length()} type=${error.javaClass.simpleName} at=${error.stackTrace.take(3).joinToString("|"){it.className.substringAfterLast('.')+":"+it.lineNumber}}")
  }finally{certificate.delete()}
 }
 private fun sha(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it.toInt() and 255)}
 internal fun request(socks:Int,password:String,address:Inet4Address,port:Int,name:String,factory:SSLSocketFactory,method:String,path:String,body:ByteArray?,bearer:String?,stage:(String)->Unit={}):Response {
  stage("connect")
  (if(socks<0)Socket().apply {connect(InetSocketAddress(address,port),15000)}else QaOwnedSocks.open(socks,password)).use {plain->
   if(socks>=0)QaOwnedSocks.command(plain,1,address,port)
   (factory.createSocket(plain,name,port,true) as SSLSocket).use {socket->
    socket.soTimeout=20000
    socket.sslParameters=socket.sslParameters.apply {endpointIdentificationAlgorithm="HTTPS";serverNames=if(name.matches(Regex("[0-9.]+")))emptyList()else listOf(SNIHostName(name))}
    stage("tls");socket.startHandshake()
    val output=socket.getOutputStream()
    val headers="$method $path HTTP/1.1\r\nHost: $name\r\nUser-Agent: MCRF-Android-QA/2.1.1\r\nConnection: close\r\n"+(bearer?.let {"Authorization: Bearer $it\r\n"}?:"")+(body?.let {"Content-Length: ${it.size}\r\nContent-Type: application/octet-stream\r\n"}?:"")+"\r\n"
    output.write(headers.toByteArray());body?.let {output.write(it)};output.flush()
    stage("headers");val input=DataInputStream(socket.getInputStream())
    @Suppress("DEPRECATION") val status=checkNotNull(input.readLine()) {"REMOTE_HTTP_EMPTY"};check(status.startsWith("HTTP/1.1 200")||status.startsWith("HTTP/1.0 200")){"REMOTE_HTTP_STATUS_"+(Regex("HTTP/1\\.[01] ([0-9]{3})").find(status)?.groupValues?.get(1)?:"unknown")}
    val fields=linkedMapOf<String,String>();var total=0
    while(true){@Suppress("DEPRECATION") val line=input.readLine()?:error("REMOTE_HTTP_HEADERS");if(line.isEmpty())break;total+=line.length;check(total<16384);fields[line.substringBefore(':').lowercase()]=line.substringAfter(':').trim()}
    stage("body");val data=ByteArrayOutputStream()
    if(fields["transfer-encoding"]?.contains("chunked")==true){
     while(true){@Suppress("DEPRECATION") val size=input.readLine().substringBefore(';').toInt(16);check(size in 0..2097152);if(size==0)break
      val block=ByteArray(size);input.readFully(block);data.write(block);check(input.readUnsignedByte()==13&&input.readUnsignedByte()==10);check(data.size()<=2097152)}
    }else{
     val size=fields["content-length"]?.toInt()?:-1
     if(size>=0){check(size<=2097152);val block=ByteArray(size);input.readFully(block);data.write(block)}else{val block=ByteArray(8192);while(true){val n=input.read(block);if(n<0)break;data.write(block,0,n);check(data.size()<=2097152)}}
    }
    return Response(fields,data.toByteArray())
   }
  }
 }
}
