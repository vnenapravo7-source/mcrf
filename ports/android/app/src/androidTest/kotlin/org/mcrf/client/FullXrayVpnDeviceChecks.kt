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

/** Real full-provider graphs through the ordinary Xray primary system VPN; fixture receipt restored. */
internal object FullXrayVpnDeviceChecks {
 fun run(test:Instrumentation,name:String):String {
  val only:String?=null;val uotOverride:String?=null
  val app=test.targetContext;check(BuildConfig.DEBUG&&BuildConfig.ISOLATED_UI_FIXTURE)
  require(name.matches(Regex("qa-xray-vpn-[0-9a-f]{32}\\.json")))
  val input=File(app.cacheDir,name);val plan=try {JSONObject(input.readText())}finally{check(input.delete())}
  check(plan.getString("host")=="179.254.154.28")
  val address=InetAddress.getByName(plan.getString("host")) as Inet4Address
  val originName=plan.optString("originServerName",address.hostAddress!!)
  require(originName==address.hostAddress||originName=="179.254.154.28.sslip.io")
  val publicTraffic=plan.optBoolean("publicTraffic")
  val publicHost=plan.optString("publicHost","httpbingo.org");require(publicHost in setOf("httpbingo.org","httpbin.org"))
  val cert=File(app.cacheDir,"qa-uot-cert.pem");check(cert.isFile)
  val ca=KeyStore.getInstance(KeyStore.getDefaultType()).apply {load(null);setCertificateEntry("owned",cert.inputStream().use {CertificateFactory.getInstance("X.509").generateCertificate(it)})}
  val managers=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {init(ca)}
  val pinned=SSLContext.getInstance("TLS").apply {init(null,managers.trustManagers,null)}.socketFactory
  val abi=plan.getString("abi")
  val commit="e662c22ab1096883c4df200a0e8068a89da04df1"
  val pin=ClientXrayPrimaryIdentity.Pin(plan.getString("apkSha256"),9,commit,plan.getString("sourceSha256"),setOf(abi))
  check(ClientXrayPrimaryLoader.matchesInstalledReceipt(app,pin)){"FULL_XRAY_VPN_RECEIPT"}
  val module=app.packageManager.getApplicationInfo(ClientXrayPrimaryIdentity.PACKAGE,0)
  val assetName=checkNotNull(ClientXrayPrimaryIdentity.assetName(abi))
  val tag=EnginePackage.ANDROID_STABLE_RELEASE
  val metadata=JSONObject().put("name",assetName).put("state","uploaded").put("size",File(module.sourceDir).length())
   .put("digest","sha256:${pin.apkSha256}").put("browser_download_url","https://github.com/${EnginePackage.REPOSITORY}/releases/download/$tag/$assetName")
   .put("label","mcrf-source-commit=$commit; mcrf-source-sha256=${pin.sourceSha256}; mcrf-version-code=9")
  val asset=EnginePackage.find(JSONArray().put(JSONObject().put("tag_name",tag).put("assets",JSONArray().put(metadata))),abi,ClientXrayPrimaryIdentity.KIND)
  check(EnginePackages.exactInstalledReceipt(app,asset))
  val ordinaryOwned=plan.has("ownedUri")
  val standaloneNetwork=plan.optString("standaloneNetwork");require(standaloneNetwork in setOf("","tcp","xhttp"))
  val userAgent=if(standaloneNetwork.isBlank())"Happ" else "v2rayTun"
  val entries=if(ordinaryOwned)ServerImport.read(plan.getString("ownedUri"))else if(plan.has("ownedProfile"))listOf(XrayFullProfile.fromJson(plan.getJSONObject("ownedProfile")))else {
  val feed=plan.getString("url");require(SubscriptionClient.address(feed).scheme=="https")
  val fetched=try {SubscriptionUpdates.fetch(app,feed,userAgent)}catch(error:Exception){
   val types=generateSequence(error as Throwable?){it.cause}.take(4).joinToString(","){it.javaClass.simpleName}
   val at=error.stackTrace.firstOrNull {it.className.startsWith("org.mcrf.") }?.let {"${it.className.substringAfterLast('.')}:${it.lineNumber}"}.orEmpty()
   // Read only the explicit QA source; report positions/size and code lines,
   // never provider data, error messages, names or URLs.
   var shape="unavailable"
   val connection=URL(feed).openConnection() as HttpsURLConnection
   try {
    connection.instanceFollowRedirects=false;connection.connectTimeout=10000;connection.readTimeout=10000
    connection.setRequestProperty("User-Agent",userAgent)
    if(connection.responseCode==200){
     val bytes=connection.inputStream.use {it.readNBytes(ServerImport.MAX_BYTES+1)}
     check(bytes.size<=ServerImport.MAX_BYTES)
     val raw=JSONArray(String(bytes,Charsets.UTF_8));var bad=-1;var badAt="";var size=0
     for(i in 0 until raw.length())try {XrayFullProfile.fromJson(raw.getJSONObject(i))}catch(problem:Exception){
      bad=i;size=XrayFullProfile.canonical(raw.getJSONObject(i)).toByteArray().size
      badAt=problem.stackTrace.firstOrNull {it.className.startsWith("org.mcrf.") }?.let {"${it.className.substringAfterLast('.')}:${it.lineNumber}"}.orEmpty();break
     }
     shape="count=${raw.length()} badIndex=$bad badBytes=$size badAt=$badAt"
    }
   }catch(_:Exception){}finally{connection.disconnect()}
   error("FULL_XRAY_VPN_FETCH types=$types at=$at $shape")
  }
   fetched.servers
  };check(entries.isNotEmpty()&&(ordinaryOwned||standaloneNetwork.isNotBlank()||entries.all {XrayFullProfile.contains(it.configuration)}))
  if(ordinaryOwned)check(entries.size==1&&entries.single().protocol=="vless"&&plan.optString("onlyMode")=="mcrf")
  val graphs=entries.filter {entry->XrayFullProfile.wrapper(entry.configuration)?.optJSONObject("profile")?.optJSONObject("routing")?.optJSONArray("balancers")?.length()?.let {it>0}==true}
  val graphIndex=plan.optInt("graphIndex",0);require(graphIndex in 0..2)
  val selected=if(ordinaryOwned)entries.single()else if(standaloneNetwork.isNotBlank()) {
   check(plan.optString("onlyMode")=="mcrf")
   checkNotNull(entries.firstOrNull {entry->
    val wrapper=XrayFullProfile.wrapper(entry.configuration)
    wrapper?.optBoolean("standalone_uri")==true&&wrapper.optJSONObject("profile")?.optJSONArray("outbounds")?.optJSONObject(0)?.optJSONObject("streamSettings")?.optString("network")==standaloneNetwork
   }){"FULL_XRAY_STANDALONE_EXPECTED"}
  }else checkNotNull(graphs.getOrNull(graphIndex)){"FULL_XRAY_BALANCER_EXPECTED"}
  val receipts=app.getSharedPreferences("xray-primary-receipts",Context.MODE_PRIVATE);val oldReceipt=receipts.getString("9",null)
  val physical=checkNotNull(DirectAccessCheck.physical(app))
  val publicAddress=if(publicTraffic)physical.getAllByName(publicHost).first {it is Inet4Address} as Inet4Address else null
  val baselineConnection=physical.openConnection(URL("https://1.1.1.1/cdn-cgi/trace")) as HttpURLConnection
  val baselineExit=try {baselineConnection.connectTimeout=10000;baselineConnection.readTimeout=10000;baselineConnection.inputStream.bufferedReader().use {it.readText()}.lineSequence().first {it.startsWith("ip=")}.substringAfter('=')}finally{baselineConnection.disconnect()}
  val ownedExit=if(ordinaryOwned||plan.has("ownedProfile"))plan.getString("host")else null
  fun expectedExit(value:String?)=value!=null&&value!=baselineExit&&(ownedExit==null||value==ownedExit)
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
   check(VpnService.prepare(app)==null){"FULL_XRAY_VPN_CONSENT"}
  }
  val prefs=app.getSharedPreferences("MainActivity",Context.MODE_PRIVATE)
  val touched=listOf(ClientPrimarySelection.KEY,ClientPrimarySelection.DUAL_CONFIRMED,"automatic","catalogueProfile","selected",BsDetectionMonitor.KEY,PrimaryFallbackPolicy.KEY,VpnOwnerIsolation.KEY,"wantedRunning",PrimaryFallbackPolicy.ORDER_KEY,ExperienceModeStore.KEY)
  val saved=prefs.all.filterKeys {it in touched}
  val profile=ProfileStore(app);val routing=ProfileStore(app,"routing.enc");val settings=ProfileStore(app,"preferences.enc")
  val savedProfile=profile.read();val savedRouting=routing.read()
  val settingKeys=listOf(ConditionProfiles.KEY,ClientTunSettings.KEY,CoreTuningSettings.KEY,ClientBehaviorSettings.KEY)
  val savedSettings=JSONObject(settings.read().ifBlank {"{}"});val oldFailure=LastConnectionFailure.detail()
  val baselineDns=runCatching {checkNotNull(DirectAccessCheck.physical(app)).getAllByName("example.com").any {it is Inet4Address}}.getOrDefault(false)
  var lastCallbackEvidence:JSONObject?=null
  fun callbackEvidence():JSONObject=try {
   val service=McrfVpnService::class.java.getDeclaredField("currentService").apply {isAccessible=true}.get(null)
   val platform=ClientPrimaryHostPlatform::class.java.getDeclaredField("active").apply {isAccessible=true}.get(service)
   val acks=platform.javaClass.getDeclaredField("debugProtectAndBindAcks").apply {isAccessible=true}.get(platform) as java.util.concurrent.atomic.AtomicLong
   val handle=platform.javaClass.getDeclaredField("debugLastBoundNetworkHandle").apply {isAccessible=true}.getLong(platform)
   JSONObject().put("available",true).put("protectBindAcks",acks.get()).put("lastBoundIsBaselinePhysical",handle==physical.networkHandle).put("lastBoundIsVpn",vpn()?.networkHandle==handle).also {lastCallbackEvidence=it}
  }catch(error:Exception){lastCallbackEvidence?:JSONObject().put("available",false).put("failureType",error.javaClass.simpleName)}
  val rows=JSONArray();var phase="prepare";var current="none";var started=false;var failures=0;var ownedOriginBaseline=false
  var host:MainActivity?=null
  try {
   phase="owned-origin-baseline"
   val baselineOwned=RemoteUotTrafficDeviceChecks.request(-1,"",address,plan.getInt("originPort"),originName,pinned,"GET","/download",null,plan.getString("probeSecret"))
   check(baselineOwned.body.size==1048576&&baselineOwned.body.indices.all {(baselineOwned.body[it].toInt()and 255)==it%251}&&baselineOwned.headers["x-qa-source"]==baselineExit)
   ownedOriginBaseline=true
   phase="public-origin-baseline"
   val baselinePublic=publicAddress?.let {
    RemoteUotTrafficDeviceChecks.request(-1,"",it,443,publicHost,SSLSocketFactory.getDefault() as SSLSocketFactory,"GET","/bytes/65536?seed=13",null,null).body.also {bytes->check(bytes.size==65536)}
   }
   ClientXrayPrimaryReceipt.remember(app,asset)
   host=test.startActivitySync(Intent(app,MainActivity::class.java).putExtra("test_no_prompts",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
   test.waitForIdleSync()
   val modes=plan.optString("onlyMode").let { if(it.isBlank()) listOf("server","mcrf") else { require(it in setOf("server","mcrf"));listOf(it) } }
   for(protocol in modes){
    current=protocol;phase="profile"
    val source=selected.configuration
    val entry=ServerImport.Server(selected.original,selected.name,selected.protocol,selected.host,selected.port,selected.outbound,selected.endpoint,source,selected.carrier,selected.profileDns,selected.whitelists,protocol)
    val rules=RouteRules.defaults().put("appMode","include").put("vpnApps",JSONArray(listOf(app.packageName,test.context.packageName)))
    ProfileStore.withoutHistory {
     profile.write(ServerImport.build(listOf(entry),entry.id,false,60,50,"Cloudflare").toString());routing.write(rules.toString())
     val edited=JSONObject(settings.read().ifBlank {"{}"});settingKeys.forEach(edited::remove)
     if(plan.has("mtu")){val mtu=plan.getInt("mtu");require(mtu in 1280..1500);edited.put(ClientTunSettings.KEY,ClientTunSettings(mtu=mtu).json())}
     edited.put(ClientBehaviorSettings.KEY,ClientBehaviorSettings().withRecovery(false).json());settings.write(edited.toString())
    }
    ClientPrimarySelection.select(app,"xray-primary",checkTrafficChoice=false)
    check(prefs.edit().putString("selected",entry.id).putBoolean("automatic",false).putBoolean("catalogueProfile",false)
     .putBoolean(BsDetectionMonitor.KEY,false).putBoolean(PrimaryFallbackPolicy.KEY,false).putBoolean(VpnOwnerIsolation.KEY,false)
     .putBoolean("wantedRunning",false).putString(PrimaryFallbackPolicy.ORDER_KEY,PrimaryFallbackPolicy.NO_RESERVE)
     .putString(ExperienceModeStore.KEY,ExperienceMode.EXPERT.id).commit())
    if(host==null)host=test.startActivitySync(Intent(app,MainActivity::class.java).putExtra("test_no_prompts",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
    test.runOnMainSync {host?.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)}
    lastCallbackEvidence=null
    LastConnectionFailure.clear();phase="start";val begin=SystemClock.elapsedRealtime();started=true
    app.startForegroundService(Intent(app,McrfVpnService::class.java).setAction(McrfVpnService.START).putExtra("tun",true).putExtra("applyRoutes",true).putExtra(McrfVpnService.MANUAL_VPN,true))
    var httpsPassed=false;var uploadPassed=false;var downloadPassed=false;var systemDns=false
    try {
     await(45000){callbackEvidence();McrfVpnService.ownsSystemTunnel()&&vpn()!=null&&cm.activeNetwork==vpn()&&McrfVpnService.status.startsWith("VPN подключён")||LastConnectionFailure.detail()!=null}
     check(LastConnectionFailure.detail()==null&&McrfVpnService.ownsSystemTunnel())
     val ready=SystemClock.elapsedRealtime()-begin
     phase="system-dns";systemDns=runCatching {InetAddress.getAllByName("example.com").any {it is Inet4Address}}.getOrDefault(false)
     phase="public-https"
     val trace=RemoteUotTrafficDeviceChecks.request(-1,"",InetAddress.getByName("1.1.1.1") as Inet4Address,443,"one.one.one.one",SSLSocketFactory.getDefault() as SSLSocketFactory,"GET","/cdn-cgi/trace",null,null){phase="public-https-$it"}
     check(String(trace.body).lineSequence().any {it.startsWith("ip=")&&expectedExit(it.substringAfter('=').trim())})
     httpsPassed=true
     if(publicTraffic){
      phase="public-vpn-dns"
      val target=InetAddress.getAllByName(publicHost).filterIsInstance<Inet4Address>().first()
      phase="public-upload";val body=ByteArray(131072).also {SecureRandom().nextBytes(it)}
      val echo=RemoteUotTrafficDeviceChecks.request(-1,"",target,443,publicHost,SSLSocketFactory.getDefault() as SSLSocketFactory,"POST","/post",body,null){phase="public-upload-$it"}
      val echoed=JSONObject(String(echo.body));val encoded=echoed.getString("data")
      phase="public-upload-echo-verify"
      check(encoded.startsWith("data:application/octet-stream;base64,"))
      val encodedBody=encoded.substringAfter(',')
      check(android.util.Base64.decode(encodedBody,if('-' in encodedBody||'_' in encodedBody)android.util.Base64.URL_SAFE else android.util.Base64.DEFAULT).contentEquals(body))
      check(echoed.getString("origin").isNotBlank()&&echoed.getString("origin").split(',').none {it.trim()==baselineExit})
      uploadPassed=true;phase="public-download"
      val downloaded=RemoteUotTrafficDeviceChecks.request(-1,"",target,443,publicHost,SSLSocketFactory.getDefault() as SSLSocketFactory,"GET","/bytes/65536?seed=13",null,null){phase="public-download-$it"}
      check(downloaded.body.contentEquals(checkNotNull(baselinePublic)));downloadPassed=true
      phase="public-udp-dns"
      DatagramSocket().use {udp->
       udp.soTimeout=8000
       val query=byteArrayOf(0x71,0x39,1,0,0,1,0,0,0,0,0,0,7)+"example".toByteArray()+byteArrayOf(3)+"com".toByteArray()+byteArrayOf(0,0,1,0,1)
       udp.send(DatagramPacket(query,query.size,InetAddress.getByName("1.1.1.1"),53))
       val packet=DatagramPacket(ByteArray(4096),4096);udp.receive(packet)
       check(packet.length>=12&&packet.data[0]==query[0]&&packet.data[1]==query[1]&&(packet.data[3].toInt()and 15)==0&&((packet.data[6].toInt()and 255)*256+(packet.data[7].toInt()and 255))>0)
      }
      rows.put(JSONObject().put("protocol",protocol).put("vpnReadyMs",ready).put("systemDns",systemDns).put("udpDnsPackets",1).put("egressProvider",true).put("publicUploadBytes",body.size).put("publicDownloadBytes",downloaded.body.size).put("echoBytesVerified",true).put("downloadMatchesPhysicalControl",true))
      if(!systemDns)failures++
      continue
     }
     phase="upload";val body=ByteArray(1048576).also {SecureRandom().nextBytes(it)}
     val response=RemoteUotTrafficDeviceChecks.request(-1,"",address,plan.getInt("originPort"),originName,pinned,"POST","/upload",body,plan.getString("probeSecret")){phase="upload-$it"}
     val receipt=JSONObject(String(response.body));val hash=MessageDigest.getInstance("SHA-256").digest(body).joinToString(""){"%02x".format(it.toInt()and 255)}
     check(receipt.getInt("bytes")==body.size&&receipt.getString("sha256")==hash&&expectedExit(receipt.getString("source")))
     uploadPassed=true
     phase="download"
     val download=RemoteUotTrafficDeviceChecks.request(-1,"",address,plan.getInt("originPort"),originName,pinned,"GET","/download",null,plan.getString("probeSecret")){phase="download-$it"}
     check(download.body.size==1048576&&download.body.indices.all {(download.body[it].toInt()and 255)==it%251}&&expectedExit(download.headers["x-qa-source"]))
     downloadPassed=true
     phase="udp"
     DatagramSocket().use {udp->udp.soTimeout=8000
      for(size in listOf(64,512,1200)){
       val payload=ByteArray(size).also {SecureRandom().nextBytes(it)}
       val request=plan.getString("probeSecret").toByteArray()+byteArrayOf(':'.code.toByte())+payload
       udp.send(DatagramPacket(request,request.size,address,plan.getInt("echoPort")))
       val response=DatagramPacket(ByteArray(65535),65535);udp.receive(response)
       val bytes=response.data.copyOf(response.length);val split=bytes.indexOf('\n'.code.toByte())
       check(split>0&&expectedExit(String(bytes.copyOfRange(0,split)))&&bytes.copyOfRange(split+1,bytes.size).contentEquals(payload))
      }
     }
     rows.put(JSONObject().put("protocol",protocol).put("uot",uotOverride?:"default").put("vpnReadyMs",ready).put("systemDns",systemDns).put("udpPackets",3).put("egressProvider",true).put("uploadBytes",body.size).put("downloadBytes",download.body.size))
     if(!systemDns)failures++
    }catch(error:Exception){
     failures++;rows.put(JSONObject().put("protocol",protocol).put("phase",phase).put("failureType",error.javaClass.simpleName)
      .put("socketCallbacks",callbackEvidence())
      .put("remoteHttpStatus",Regex("^REMOTE_HTTP_STATUS_([0-9]{3})$").matchEntire(error.message.orEmpty())?.groupValues?.get(1)?:JSONObject.NULL)
      .put("causeTypes",JSONArray(generateSequence(error as Throwable?){it.cause}.take(5).map {it.javaClass.simpleName}.toList()))
      .put("tlsCodes",JSONArray(generateSequence(error as Throwable?){it.cause}.take(5).flatMap {Regex("\\b[A-Z][A-Z_]{5,}\\b").findAll(it.message.orEmpty()).map {match->match.value}}.distinct().take(8).toList()))
      .put("httpsEgressProvider",httpsPassed).put("uploadVerified",uploadPassed).put("downloadVerified",downloadPassed)
      .put("systemDns",systemDns)
      .put("failureCodes",JSONArray(Regex("\\b(?:XRAY|PRIMARY|CORE|FULL|ENGINE|TUN)_[A-Z0-9_]{2,}\\b").findAll(LastConnectionFailure.detail().orEmpty()).map {it.value}.distinct().take(8).toList()))
      .put("failureText",LastConnectionFailure.detail().orEmpty().replace(Regex("https?://\\S+"),"[url]").replace(Regex("[A-Za-z0-9_+/=\\-]{16,}"),"[data]").take(200))
      .put("defaultNetworkIsVpn",vpn()!=null&&cm.activeNetwork==vpn()).put("connectedStatus",McrfVpnService.status.startsWith("VPN подключён"))
      .put("at",error.stackTrace.take(3).joinToString("|"){it.className.substringAfterLast('.')+":"+it.lineNumber}))
    }finally{
     app.startService(Intent(app,McrfVpnService::class.java).setAction(McrfVpnService.STOP))
     await(15000){!McrfVpnService.hasActiveSession()&&!McrfVpnService.cleanupPending()&&vpn()==null};started=false
    }
   }
   check(failures==0){"FULL_XRAY_VPN_CASE_FAILURES_$failures"}
   if(publicTraffic)return "FULL_XRAY_PUBLIC_TRAFFIC_PASS cases=${rows.length()} systemDNS=true UDP_DNS=true HTTPS_egress=provider uploadEchoBytes=${rows.length()*131072} downloadVerifiedBytes=${rows.length()*65536} isolatedAppScope=true"
   return "FULL_XRAY_VPN_PASS cases=${rows.length()} systemDNS=true UDP=true HTTPS_egress=provider uploadBytes=${rows.length()*1048576} downloadBytes=${rows.length()*1048576} isolatedAppScope=true"
  }catch(error:Throwable){throw IllegalStateException("FULL_XRAY_VPN_FAIL phase=$phase case=$current completed=${rows.length()} type=${error.javaClass.simpleName} code=${error.message?.takeIf {it.matches(Regex("REMOTE_HTTP_(EMPTY|STATUS_[0-9]{3}|STATUS_unknown)"))}?:"none"} at=${error.stackTrace.take(3).joinToString("|"){it.className.substringAfterLast('.')+":"+it.lineNumber}}")
  }finally{
   if(started){app.startService(Intent(app,McrfVpnService::class.java).setAction(McrfVpnService.STOP));await(15000){!McrfVpnService.hasActiveSession()&&!McrfVpnService.cleanupPending()&&vpn()==null}}
   check(vpn()==null&&!McrfVpnService.hasActiveSession()&&!McrfVpnService.cleanupPending())
   ProfileStore.withoutHistory {
    profile.write(savedProfile);routing.write(savedRouting)
    val latest=JSONObject(settings.read().ifBlank {"{}"});settingKeys.forEach {key->latest.remove(key);if(savedSettings.has(key))latest.put(key,savedSettings.get(key))};settings.write(latest.toString())
   }
   val edit=prefs.edit();for(key in touched){edit.remove(key);when(val value=saved[key]){is String->edit.putString(key,value);is Boolean->edit.putBoolean(key,value);null->Unit;else->error("FULL_XRAY_VPN_PREF_TYPE")}};check(edit.commit())
   if(oldFailure==null)LastConnectionFailure.clear()else LastConnectionFailure.remember(oldFailure)
   val receiptEdit=receipts.edit();if(oldReceipt==null)receiptEdit.remove("9")else receiptEdit.putString("9",oldReceipt);check(receiptEdit.commit())
   test.runOnMainSync {host?.finish()};cert.delete()
   File(app.getExternalFilesDir(null),"qa-full-xray-vpn-results.json").writeText(JSONObject().put("cases",rows).put("baselinePhysicalDns",baselineDns).put("ownedOriginBaseline",ownedOriginBaseline).put("failures",failures).put("phase",phase).put("case",current).put("uot",uotOverride?:"default").put("restored",true).toString())
  }
 }
}
