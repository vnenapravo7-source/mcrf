package org.mcrf.client

import android.app.Instrumentation
import org.json.JSONArray
import org.json.JSONObject
import org.mcrf.engine.spi.v1.Engine
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.util.UUID
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory

/** Wrong credentials must fail through the installed engine, without a direct fallback. */
internal object RemoteUotNegativeDeviceChecks {
 fun run(test:Instrumentation,name:String):String {
  val app=test.targetContext;check(BuildConfig.DEBUG&&BuildConfig.ISOLATED_UI_FIXTURE)
  require(name.matches(Regex("qa-remote-uot-[0-9a-f]{32}\\.json")))
  check(!McrfVpnService.hasActiveSession()&&!McrfVpnService.cleanupPending())
  val input=File(app.cacheDir,name);val plan=try {JSONObject(input.readText())}finally{check(input.delete())}
  check(plan.getString("host")=="179.254.154.28")
  val address=InetAddress.getByName(plan.getString("host")) as Inet4Address
  val cert=File(app.cacheDir,"qa-uot-cert.pem")
  val ca=KeyStore.getInstance(KeyStore.getDefaultType()).apply {load(null);setCertificateEntry("owned",cert.inputStream().use {CertificateFactory.getInstance("X.509").generateCertificate(it)})}
  val managers=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {init(ca)}
  val tls=SSLContext.getInstance("TLS").apply {init(null,managers.trustManagers,null)}.socketFactory
  val physical=checkNotNull(DirectAccessCheck.physical(app))
  var rejected=0
  try {
   for(protocol in listOf("shadowsocks","naive-tcp","naive-quic")){
    val secret=UUID.randomUUID().toString();val port=ServerSocket(0).use {it.localPort}
    val outbound=JSONObject().put("type",if(protocol=="shadowsocks")protocol else "naive").put("tag","remote")
     .put("server",address.hostAddress).put("server_port",plan.getJSONObject("ports").getInt(protocol))
     .put("password",UUID.randomUUID().toString()).put("udp_over_tcp",true)
    if(protocol=="shadowsocks")outbound.put("method","chacha20-ietf-poly1305")
    else outbound.put("username",plan.getString("username")).put("quic",protocol=="naive-quic")
     .put("tls",JSONObject().put("enabled",true).put("server_name","qa-naive.invalid").put("certificate_path",cert.path))
    val config=JSONObject().put("inbounds",JSONArray().put(JSONObject().put("type","mixed").put("listen","127.0.0.1").put("listen_port",port)
     .put("users",JSONArray().put(JSONObject().put("username","owned").put("password",secret)))))
     .put("outbounds",JSONArray().put(outbound)).put("route",JSONObject().put("final","remote"))
    val generation=System.nanoTime().coerceAtLeast(1);val platform=PhysicalProxyPlatform(app,physical,generation){}
    val worker=try {ClientPrimaryWorker.connect(app,"singbox",generation,platform,ClientPrimaryProbeWorkerService::class.java)}catch(e:Exception){platform.close();throw e}
    try {
     val settings=ClientPrimarySelection.envelope(config,false,false)
     check(worker.validate("",settings,Engine.Mode.PROXY).supported)
     worker.start("",settings,Engine.Mode.PROXY)
     val response=try {RemoteUotTrafficDeviceChecks.request(port,secret,address,plan.getInt("originPort"),"qa-naive.invalid",tls,"GET","/download",null,plan.getString("probeSecret"))}catch(_:java.io.IOException){null}
     check(response==null){"REMOTE_WRONG_PASSWORD_DELIVERED_TRAFFIC"}
     rejected++
    }finally{worker.close()}
   }
   return "REMOTE_UOT_WRONG_PASSWORD_PASS rejected=$rejected noDirectFallback=true"
  }finally{cert.delete()}
 }
}
