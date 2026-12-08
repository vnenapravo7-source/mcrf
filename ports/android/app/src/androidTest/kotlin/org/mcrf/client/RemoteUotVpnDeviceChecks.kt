package org.mcrf.client

import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.*
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import javax.net.ssl.*

/** Ordinary MCRF system-VPN path, scoped to the disposable app UID. Never changes VK data. */
internal object RemoteUotVpnDeviceChecks {
 fun run(test:Instrumentation,name:String,only:String?=null,uotOverride:String?=null):String {
  val app=test.targetContext;check(BuildConfig.DEBUG&&BuildConfig.ISOLATED_UI_FIXTURE)
  require(uotOverride==null||only=="shadowsocks"&&uotOverride in setOf("off","v1","v2"))
  require(name.matches(Regex("qa-remote-uot-[0-9a-f]{32}\\.json")))
  val input=File(app.cacheDir,name);val plan=try {JSONObject(input.readText())}finally{check(input.delete())}
  check(plan.getString("host")=="179.254.154.28")
  val address=InetAddress.getByName(plan.getString("host")) as Inet4Address
  val cert=File(app.cacheDir,"qa-uot-cert.pem");check(cert.isFile)
  val ca=KeyStore.getInstance(KeyStore.getDefaultType()).apply {load(null);setCertificateEntry("owned",cert.inputStream().use {CertificateFactory.getInstance("X.509").generateCertificate(it)})}
  val managers=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {init(ca)}
  val pinned=SSLContext.getInstance("TLS").apply {init(null,managers.trustManagers,null)}.socketFactory
  val cm=app.getSystemService(ConnectivityManager::class.java)
  fun vpn()=cm.allNetworks.firstOrNull {cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)==true}
  fun await(ms:Long,predicate:()->Boolean){val until=SystemClock.elapsedRealtime()+ms;while(!predicate()&&SystemClock.elapsedRealtime()<until)SystemClock.sleep(60);check(predicate())}
  check(vpn()==null&&!McrfVpnService.hasActiveSession()&&!McrfVpnService.cleanupPending())
  VpnService.prepare(app)?.let {permission->
   app.startActivity(permission.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
   val until=SystemClock.elapsedRealtime()+15000
   while(VpnService.prepare(app)!=null&&SystemClock.elapsedRealtime()<until){
    val root=test.uiAutomation.rootInActiveWindow
    if(root?.packageName?.toString()=="com.android.vpndialogs")root.findAccessibilityNodeInfosByViewId("android:id/button1").firstOrNull()?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
    SystemClock.sleep(150)
   }
   check(VpnService.prepare(app)==null){"REMOTE_VPN_CONSENT"}
  }
  val prefs=app.getSharedPreferences("MainActivity",Context.MODE_PRIVATE)
  val touched=listOf(ClientPrimarySelection.KEY,ClientPrimarySelection.DUAL_CONFIRMED,"automatic","catalogueProfile","selected",BsDetectionMonitor.KEY,PrimaryFallbackPolicy.KEY,VpnOwnerIsolation.KEY,"wantedRunning",PrimaryFallbackPolicy.ORDER_KEY,ExperienceModeStore.KEY)
  val saved=prefs.all.filterKeys {it in touched}
  val profile=ProfileStore(app);val routing=ProfileStore(app,"routing.enc");val settings=ProfileStore(app,"preferences.enc")
  val savedProfile=profile.read();val savedRouting=routing.read()
  val settingKeys=listOf(ConditionProfiles.KEY,ClientTunSettings.KEY,CoreTuningSettings.KEY,ClientBehaviorSettings.KEY)
  val savedSettings=JSONObject(settings.read().ifBlank {"{}"});val oldFailure=LastConnectionFailure.detail()
  val baselineDns=runCatching {checkNotNull(DirectAccessCheck.physical(app)).getAllByName("example.com").any {it is Inet4Address}}.getOrDefault(false)
  val rows=JSONArray();var phase="prepare";var current="none";var started=false;var failures=0
  var host:MainActivity?=null
  try {
   val protocols=listOf("shadowsocks","naive-tcp","naive-quic")
   require(only==null||only in protocols)
   for(protocol in if(only==null)protocols else listOf(only)){
    current=protocol;phase="profile"
    val node=JSONObject().put("type",if(protocol=="shadowsocks")protocol else "naive").put("name","Owned WAN $protocol")
     .put("server",address.hostAddress).put("server_port",plan.getJSONObject("ports").getInt(protocol)).put("password",plan.getString("password")).put("udp_over_tcp",true)
    if(uotOverride!=null)node.put("udp_over_tcp",if(uotOverride=="off")false else JSONObject().put("enabled",true).put("version",if(uotOverride=="v1")1 else 2))
    if(protocol=="shadowsocks")node.put("method","chacha20-ietf-poly1305")
    else node.put("username",plan.getString("username")).put("quic",protocol=="naive-quic")
     .put("tls",JSONObject().put("enabled",true).put("server_name","qa-naive.invalid").put("certificate",JSONArray().put(cert.readText())))
    val entry=ServerImport.read(node.toString()).single()
    val rules=RouteRules.defaults().put("appMode","include").put("vpnApps",JSONArray(listOf(app.packageName,test.context.packageName)))
    ProfileStore.withoutHistory {
     profile.write(ServerImport.build(listOf(entry),entry.id,false,60,50,"Cloudflare").toString());routing.write(rules.toString())
     val edited=JSONObject(settings.read().ifBlank {"{}"});settingKeys.forEach(edited::remove)
     edited.put(ClientBehaviorSettings.KEY,ClientBehaviorSettings().withRecovery(false).json());settings.write(edited.toString())
    }
    ClientPrimarySelection.select(app,"singbox",checkTrafficChoice=false)
    check(prefs.edit().putString("selected",entry.id).putBoolean("automatic",false).putBoolean("catalogueProfile",false)
     .putBoolean(BsDetectionMonitor.KEY,false).putBoolean(PrimaryFallbackPolicy.KEY,false).putBoolean(VpnOwnerIsolation.KEY,false)
     .putBoolean("wantedRunning",false).putString(PrimaryFallbackPolicy.ORDER_KEY,PrimaryFallbackPolicy.NO_RESERVE)
     .putString(ExperienceModeStore.KEY,ExperienceMode.EXPERT.id).commit())
    if(host==null)host=test.startActivitySync(Intent(app,MainActivity::class.java).putExtra("test_no_prompts",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
    test.runOnMainSync {host?.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)}
    LastConnectionFailure.clear();phase="start";val begin=SystemClock.elapsedRealtime();started=true
    app.startForegroundService(Intent(app,McrfVpnService::class.java).setAction(McrfVpnService.START).putExtra("tun",true).putExtra("applyRoutes",true).putExtra(McrfVpnService.MANUAL_VPN,true))
    try {
     await(45000){McrfVpnService.ownsSystemTunnel()&&vpn()!=null&&cm.activeNetwork==vpn()&&McrfVpnService.status.startsWith("VPN подключён")||LastConnectionFailure.detail()!=null}
     check(LastConnectionFailure.detail()==null&&McrfVpnService.ownsSystemTunnel())
     val ready=SystemClock.elapsedRealtime()-begin
     phase="system-dns";val systemDns=runCatching {InetAddress.getAllByName("example.com").any {it is Inet4Address}}.getOrDefault(false)
     phase="udp"
     DatagramSocket().use {udp->udp.soTimeout=8000
      for(size in if(uotOverride=="off")listOf(64,512,1200)else listOf(64,512,1200,4000)){
       val body=ByteArray(size).also {SecureRandom().nextBytes(it)}
       val request=plan.getString("probeSecret").toByteArray()+byteArrayOf(':'.code.toByte())+body
       udp.send(DatagramPacket(request,request.size,address,plan.getInt("echoPort")))
       val response=DatagramPacket(ByteArray(65535),65535);udp.receive(response)
       val bytes=response.data.copyOf(response.length);val split=bytes.indexOf('\n'.code.toByte())
       check(split>0&&String(bytes.copyOfRange(0,split))==address.hostAddress&&bytes.copyOfRange(split+1,bytes.size).contentEquals(body))
      }
     }
     phase="public-https"
     val trace=RemoteUotTrafficDeviceChecks.request(-1,"",InetAddress.getByName("1.1.1.1") as Inet4Address,443,"one.one.one.one",SSLSocketFactory.getDefault() as SSLSocketFactory,"GET","/cdn-cgi/trace",null,null){phase="public-https-$it"}
     check(String(trace.body).lineSequence().any {it.trim()=="ip=${address.hostAddress}"})
     phase="upload";val body=ByteArray(1048576).also {SecureRandom().nextBytes(it)}
     val response=RemoteUotTrafficDeviceChecks.request(-1,"",address,plan.getInt("originPort"),"qa-naive.invalid",pinned,"POST","/upload",body,plan.getString("probeSecret")){phase="upload-$it"}
     val receipt=JSONObject(String(response.body));val hash=MessageDigest.getInstance("SHA-256").digest(body).joinToString(""){"%02x".format(it.toInt()and 255)}
     check(receipt.getInt("bytes")==body.size&&receipt.getString("sha256")==hash&&receipt.getString("source")==address.hostAddress)
     phase="download"
     val download=RemoteUotTrafficDeviceChecks.request(-1,"",address,plan.getInt("originPort"),"qa-naive.invalid",pinned,"GET","/download",null,plan.getString("probeSecret")){phase="download-$it"}
     check(download.body.size==1048576&&download.body.indices.all {(download.body[it].toInt()and 255)==it%251}&&download.headers["x-qa-source"]==address.hostAddress)
     rows.put(JSONObject().put("protocol",protocol).put("uot",uotOverride?:"default").put("vpnReadyMs",ready).put("systemDns",systemDns).put("udpPackets",if(uotOverride=="off")3 else 4).put("egressOwned",true).put("uploadBytes",body.size).put("downloadBytes",download.body.size))
     if(!systemDns)failures++
    }catch(error:Exception){
     failures++;rows.put(JSONObject().put("protocol",protocol).put("phase",phase).put("failureType",error.javaClass.simpleName)
      .put("defaultNetworkIsVpn",vpn()!=null&&cm.activeNetwork==vpn()).put("connectedStatus",McrfVpnService.status.startsWith("VPN подключён"))
      .put("at",error.stackTrace.take(3).joinToString("|"){it.className.substringAfterLast('.')+":"+it.lineNumber}))
    }finally{
     app.startService(Intent(app,McrfVpnService::class.java).setAction(McrfVpnService.STOP))
     await(15000){!McrfVpnService.hasActiveSession()&&!McrfVpnService.cleanupPending()&&vpn()==null};started=false
    }
   }
   check(failures==0){"REMOTE_SYSTEM_VPN_CASE_FAILURES_$failures"}
   return "REMOTE_SYSTEM_VPN_PASS protocols=${only?:"SS,NaiveTCP,NaiveQUIC"} cases=${rows.length()} uot=${uotOverride?:"default"} systemDNS=true maxUdpBytes=${if(uotOverride=="off")1200 else 4000} HTTPS_egress=owned uploadBytes=${rows.length()*1048576} downloadBytes=${rows.length()*1048576} isolatedAppScope=true"
  }catch(error:Throwable){throw IllegalStateException("REMOTE_SYSTEM_VPN_FAIL phase=$phase case=$current completed=${rows.length()} type=${error.javaClass.simpleName} at=${error.stackTrace.take(3).joinToString("|"){it.className.substringAfterLast('.')+":"+it.lineNumber}}")
  }finally{
   if(started){app.startService(Intent(app,McrfVpnService::class.java).setAction(McrfVpnService.STOP));await(15000){!McrfVpnService.hasActiveSession()&&!McrfVpnService.cleanupPending()&&vpn()==null}}
   check(vpn()==null&&!McrfVpnService.hasActiveSession()&&!McrfVpnService.cleanupPending())
   ProfileStore.withoutHistory {
    profile.write(savedProfile);routing.write(savedRouting)
    val latest=JSONObject(settings.read().ifBlank {"{}"});settingKeys.forEach {key->latest.remove(key);if(savedSettings.has(key))latest.put(key,savedSettings.get(key))};settings.write(latest.toString())
   }
   val edit=prefs.edit();for(key in touched){edit.remove(key);when(val value=saved[key]){is String->edit.putString(key,value);is Boolean->edit.putBoolean(key,value);null->Unit;else->error("REMOTE_VPN_PREF_TYPE")}};check(edit.commit())
   if(oldFailure==null)LastConnectionFailure.clear()else LastConnectionFailure.remember(oldFailure)
   test.runOnMainSync {host?.finish()};cert.delete()
   File(app.getExternalFilesDir(null),"qa-remote-vpn-results${only?.let {"-$it"}?:""}${uotOverride?.let {"-$it"}?:""}.json").writeText(JSONObject().put("cases",rows).put("baselinePhysicalDns",baselineDns).put("failures",failures).put("phase",phase).put("case",current).put("uot",uotOverride?:"default").put("restored",true).toString())
  }
 }
}
