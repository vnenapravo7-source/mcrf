package org.mcrf.client

import android.app.Instrumentation
import android.content.Intent
import android.os.SystemClock
import org.json.JSONObject
import java.io.File
import java.util.function.BooleanSupplier

/** An explicit foreground check of the supplied real link; grants only its disposable runtime copy. */
internal object ManualBsForegroundDeviceChecks {
 fun run(test:Instrumentation,name:String,probeOnly:Boolean=false,teams:Boolean=false,numeric:Boolean=false):String {
  val app=test.targetContext
  check(BuildConfig.DEBUG&&BuildConfig.ISOLATED_UI_FIXTURE)
  require(name.matches(Regex("qa-bs-live-[0-9a-f]{32}\\.txt")))
  check(!McrfVpnService.hasActiveSession()&&!McrfVpnService.cleanupPending())
  val file=File(app.cacheDir,name)
  val entry=try {ServerImport.read(file.readText()).single()}finally{check(file.delete())}
  val profile=JSONObject(requireNotNull(entry.carrier).toString())
  if(probeOnly)profile.put("probe_only",true)
  check(profile.optString("type") in setOf("qwdtt","wdtt","csqtt"))
  val store=AndroidDeployStore(app);val account=VkRelayAccount(store)
  if(!teams)check(account.status()==VkRelayAccount.Status.LINKED)
  val settings=store.get("vkSettings");val consent=store.get(AndroidDeployBackupSettings.VK_CALL_CONSENT)
  val saved=ProfileStore.snapshot(app)
  val session=store.get("vk")
  val expireApi=!teams&&account.browserSessionProof()!=null
  val host=test.startActivitySync(Intent(app,MainActivity::class.java).putExtra("test_no_prompts",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
  test.runOnMainSync {host.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)}
  var owner:NativeCarrier?=null;var phase="consent";var probeStage="none"
  val until=SystemClock.elapsedRealtime()+90000
  val stopped=BooleanSupplier {SystemClock.elapsedRealtime()>=until}
  try {
   if(expireApi){
    store.update("vk"){it.put("expires",1)}
    check(account.status()==VkRelayAccount.Status.LINKED&&account.browserSessionAllowed())
   }
   account.setCallEntryMode(if(teams)VkCallEntryPolicy.TEAMS else VkCallEntryPolicy.SERVER)
   if(!teams)account.grantExistingCalls(listOf(profile))
   phase="start"
   val began=SystemClock.elapsedRealtime()
   owner=NativeCarrier.startForServerProbe(app,profile,stopped,45000,interactive=true)
   val ready=SystemClock.elapsedRealtime()-began
   phase="https"
   val elapsed=CarrierSocksSwitch.probe(owner,if(numeric)"https://1.1.1.1/cdn-cgi/trace"else"https://www.gstatic.com/generate_204",10000,true,onStages={probeStage=it})
   check(elapsed>=0)
   return "MANUAL_BS_FOREGROUND_PASS type=${profile.optString("type")} account=${!teams} expiredApi=$expireApi probeOnly=$probeOnly numeric=$numeric readyMs=$ready httpsMs=$elapsed"
  }catch(error:Exception){
   val types=generateSequence(error as Throwable?){it.cause}.take(4).joinToString(","){it.javaClass.simpleName}
   val native=generateSequence(error as Throwable?){it.cause}.filterIsInstance<CsqttNativeFailure.Rejected>().firstOrNull()?.kind?.name?:"none"
   val detail="MANUAL_BS_FOREGROUND_FAIL phase=$phase type=${profile.optString("type")} probeStage=$probeStage types=$types native=$native"
   test.sendStatus(0,android.os.Bundle().apply {putString("safeFailure",detail)})
   throw IllegalStateException(detail)
  }
  finally {
   owner?.let(OptionalCoreRetirement::drain)
   if(expireApi)store.update("vk") {current->check(current.optString("token")==session.optString("token")&&current.optString("user")==session.optString("user"));current.put("expires",session.getLong("expires"))}
   store.update("vkSettings") {value->value.keys().asSequence().toList().forEach(value::remove);settings.keys().forEach {value.put(it,settings.get(it))}}
   store.update(AndroidDeployBackupSettings.VK_CALL_CONSENT) {value->value.keys().asSequence().toList().forEach(value::remove);consent.keys().forEach {value.put(it,consent.get(it))}}
   test.runOnMainSync {host.finish()}
   fun comparable(values:Map<String,String>)=values.mapValues {(name,value)->
    if(name!="preferences.enc"||value.isBlank())value else JSONObject(value).apply {
     optJSONObject(AndroidDeployBackupSettings.SECTION)?.optJSONObject("vk")?.remove("browserLoginRequired")
    }.toString()
   }
   check(comparable(ProfileStore.snapshot(app))==comparable(saved)){"MANUAL_BS_PROFILE_CHANGED"}
  }
 }
}
