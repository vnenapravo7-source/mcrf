package org.mcrf.client

import android.app.Instrumentation
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import org.mcrf.engine.spi.v1.Engine
import java.io.DataInputStream
import java.io.File
import java.net.*
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/** Real installed sing-box, authenticated private SOCKS ingress, owned TLS/SS peers and UDP echo. */
internal object UdpOverTcpTrafficDeviceChecks {
 fun run(test:Instrumentation):String {
  val context=test.targetContext
  check(BuildConfig.DEBUG&&BuildConfig.ISOLATED_UI_FIXTURE)
  val cert=File(context.cacheDir,"qa-uot-cert.pem");val key=File(context.cacheDir,"qa-uot-key.pem")
  check(cert.isFile&&key.isFile)
  val network=checkNotNull(DirectAccessCheck.physical(context))
  val address=checkNotNull(context.getSystemService(android.net.ConnectivityManager::class.java).getLinkProperties(network))
   .linkAddresses.map {it.address}.filterIsInstance<Inet4Address>().first {it.isSiteLocalAddress}
  val echo=DatagramSocket(InetSocketAddress(address,0));val echoed=AtomicInteger()
  val echoThread=Thread {
   val data=ByteArray(4096)
   try {while(!echo.isClosed){val packet=DatagramPacket(data,data.size);echo.receive(packet);echo.send(packet);echoed.incrementAndGet()}}
   catch(_:SocketException){check(echo.isClosed)}
  }.apply {isDaemon=true;start()}
  fun port()=ServerSocket(0,1,address).use {it.localPort}
  val passed=mutableListOf<String>()
  var phase="prepare";var current="none"
  try {
   for(protocol in listOf("shadowsocks","naive-tcp","naive-quic"))for(version in listOf(0,1,2,-1)) {
    current="$protocol/$version";phase="configure"
    val secret=UUID.randomUUID().toString();val relayPort=port();val socksPort=port()
    val inbound=JSONObject().put("type",if(protocol=="shadowsocks")protocol else "naive")
     .put("tag","owned-provider").put("listen",address.hostAddress).put("listen_port",relayPort)
    val outbound=JSONObject().put("type",if(protocol=="shadowsocks")protocol else "naive")
     .put("tag","through-provider").put("server",address.hostAddress).put("server_port",relayPort)
    if(protocol=="shadowsocks") {
     inbound.put("method","chacha20-ietf-poly1305").put("password",secret)
     outbound.put("method","chacha20-ietf-poly1305").put("password",secret)
    }else {
     inbound.put("users",JSONArray().put(JSONObject().put("username","owned").put("password",secret)))
      .put("network",if(protocol=="naive-quic")"udp" else "tcp")
      .put("tls",JSONObject().put("enabled",true).put("certificate_path",cert.path).put("key_path",key.path))
     outbound.put("username","owned").put("password",secret).put("quic",protocol=="naive-quic")
      .put("tls",JSONObject().put("enabled",true).put("server_name","qa-naive.invalid").put("certificate_path",cert.path))
    }
    outbound.put("udp_over_tcp",when(version){-1->false;0->true;else->JSONObject().put("enabled",true).put("version",version)})
    val config=JSONObject().put("inbounds",JSONArray().put(JSONObject().put("type","mixed").put("tag","owned-socks")
     .put("listen","127.0.0.1").put("listen_port",socksPort).put("users",JSONArray().put(JSONObject().put("username","owned").put("password",secret))))
     .put(inbound)).put("outbounds",JSONArray().put(outbound).put(JSONObject().put("type","direct").put("tag","direct")))
     .put("route",JSONObject().put("final","direct").put("rules",JSONArray().put(JSONObject()
      .put("inbound",JSONArray().put("owned-socks")).put("outbound","through-provider"))))
    val settings=ClientPrimarySelection.envelope(config,false,false)
    phase="bind"
    val generation=System.nanoTime().coerceAtLeast(1)
    val platform=PhysicalProxyPlatform(context,network,generation){}
    val session=try {ClientPrimaryWorker.connect(context,"singbox",generation,platform,ClientPrimaryProbeWorkerService::class.java)}
     catch(error:Throwable){platform.close();throw error}
    try {
     phase="validate"
     val validation=session.validate("",settings,Engine.Mode.PROXY)
     check(validation.supported){"UOT_TRAFFIC_VALIDATE_${protocol}_$version ${validation.code}"}
     phase="start";session.start("",settings,Engine.Mode.PROXY)
     val expected=version>=0||protocol=="shadowsocks"
     val before=echoed.get()
     phase="exchange"
     val received=exchange(socksPort,secret,address,echo.localPort,"$protocol/$version".toByteArray())
     check(received==expected){"UOT_TRAFFIC_RESULT_${protocol}_$version expected=$expected actual=$received"}
     if(expected)check(echoed.get()>before){"UOT_TRAFFIC_BYPASSED_OWNED_ECHO"}
     passed+="$protocol/$version"
    }finally{try {session.close()}finally{platform.close()}}
   }
   return "UOT_TRAFFIC_PASS cases=${passed.size} protocols=shadowsocks,naive-tcp,naive-quic versions=default,1,2,off authenticatedIngress=true ownedEcho=true VPN=false externalPeers=0"
  }catch(error:Throwable){throw IllegalStateException("UOT_TRAFFIC_FAIL phase=$phase case=$current type=${error.javaClass.simpleName} at=${error.stackTrace.take(4).joinToString("|"){it.className.substringAfterLast('.')+":"+it.lineNumber}}")
  }finally{echo.close();echoThread.join(2000);cert.delete();key.delete()}
 }
 private fun exchange(port:Int,secret:String,address:Inet4Address,echoPort:Int,payload:ByteArray):Boolean {
  val until=SystemClock.elapsedRealtime()+5000
  var control:Socket?=null
  while(control==null) {
   val attempt=Socket()
   try {attempt.connect(InetSocketAddress("127.0.0.1",port),500);control=attempt}catch(error:Exception){
    attempt.close()
    if(SystemClock.elapsedRealtime()>=until)throw error;SystemClock.sleep(40)
   }
  }
  checkNotNull(control).use {socket->
   socket.soTimeout=5000
   val input=DataInputStream(socket.getInputStream());val output=socket.getOutputStream()
   output.write(byteArrayOf(5,1,2));output.flush();check(input.readUnsignedByte()==5&&input.readUnsignedByte()==2)
   val user="owned".toByteArray();val pass=secret.toByteArray()
   output.write(byteArrayOf(1,user.size.toByte())+user+byteArrayOf(pass.size.toByte())+pass);output.flush()
   check(input.readUnsignedByte()==1&&input.readUnsignedByte()==0)
   DatagramSocket(InetSocketAddress("127.0.0.1",0)).use {udp->
    output.write(byteArrayOf(5,3,0,1,127,0,0,1,(udp.localPort shr 8).toByte(),udp.localPort.toByte()));output.flush()
    check(input.readUnsignedByte()==5);check(input.readUnsignedByte()==0);input.readUnsignedByte()
    val host=when(input.readUnsignedByte()){1->ByteArray(4).also {input.readFully(it)};4->ByteArray(16).also {input.readFully(it)};else->error("SOCKS_UDP_ADDRESS")}
    val relayHost=InetAddress.getByAddress(host).let {if(it.isAnyLocalAddress)InetAddress.getByName("127.0.0.1") else it}
    val relay=InetSocketAddress(relayHost,input.readUnsignedShort())
    val frame=byteArrayOf(0,0,0,1)+address.address+byteArrayOf((echoPort shr 8).toByte(),echoPort.toByte())+payload
    udp.soTimeout=4000
    udp.send(DatagramPacket(frame,frame.size,relay))
    return try {val reply=DatagramPacket(ByteArray(4096),4096);udp.receive(reply)
     check(reply.length>=10&&reply.data[3].toInt()==1){"SOCKS_UDP_REPLY_FRAME"}
     reply.data.copyOfRange(10,reply.length).contentEquals(payload)
    }catch(_:SocketTimeoutException){false}
   }
  }
 }
}
