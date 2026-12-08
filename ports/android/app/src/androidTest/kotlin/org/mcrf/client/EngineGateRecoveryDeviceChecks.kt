package org.mcrf.client

import android.app.Instrumentation
import java.io.File

/** Only disposable fixture gate files; installed modules remain untouched. */
internal object EngineGateRecoveryDeviceChecks {
 fun run(test:Instrumentation,catalogueFixture:String?=null,processRecovery:Boolean=false):String {
  val context=test.targetContext
  check(BuildConfig.DEBUG&&BuildConfig.ISOLATED_UI_FIXTURE&&context.packageName=="org.mcrf.client.onboardingfixture")
  check(EngineUpdateGate.pending(context)==null){"GATE_FIXTURE_ALREADY_BUSY"}
  val expected=if(catalogueFixture==null)EnginePackages.published("tls-core")else {
   require(catalogueFixture.matches(Regex("qa-engine-catalogue-[a-f0-9]{32}\\.json")))
   val input=File(context.cacheDir,catalogueFixture)
   require(input.canonicalFile.parentFile==context.cacheDir.canonicalFile&&input.length() in 1..2_097_152)
   val releases=try{org.json.JSONArray(input.readText())}finally{check(input.delete())}
   EnginePackage.find(releases,EnginePackage.abi(android.os.Build.SUPPORTED_ABIS.toList(),android.os.Process.is64Bit()),"tls-core")
  }
  check(EnginePackages.exactInstalledReceipt(context,expected)){"GATE_FIXTURE_PUBLISHED_TLS_RECEIPT_REQUIRED"}
  val packageId="org.mcrf.engines.tlscore"
  val before=context.packageManager.getPackageInfo(packageId,0).longVersionCode
  var created:String?=null
  try {
   val lease=checkNotNull(EngineUpdateGate.beginMutation(context,"engine_import","apk","tls-core",expected.sha256,expected.bytes))
   created=lease.pending.token;val oldRequest=lease.pending.requestCode
   lease.close()
   check(EngineUpdates.installationPending(context))
   if(processRecovery) {
    EngineProcessRecovery.request(context)
    val deadline=android.os.SystemClock.elapsedRealtime()+20000
    while(EngineProcessRecovery.running()&&android.os.SystemClock.elapsedRealtime()<deadline)android.os.SystemClock.sleep(50)
    check(!EngineProcessRecovery.running()&&!EngineProcessRecovery.failure()){"GATE_PROCESS_RECOVERY_PENDING"}
    check(EngineUpdateGate.pending(context)==null){"GATE_PROCESS_RECOVERY_EXACT_RECEIPT"}
   }
   check(EngineUpdates.recoverImportedApk(context,oldRequest,expected)){"GATE_LOST_CALLBACK_NOT_RECOVERED"}
   check(EngineUpdateGate.pending(context)==null&&!EngineUpdates.installationPending(context))
   created=null
   val different=expected.copy(sha256=if(expected.sha256=="0".repeat(64))"1".repeat(64)else"0".repeat(64))
   val next=checkNotNull(EngineUpdateGate.beginMutation(context,"engine_import","apk","tls-core",different.sha256,different.bytes))
   created=next.pending.token;val request=next.pending.requestCode;next.close()
   check(!EngineUpdates.recoverImportedApk(context,oldRequest,expected)){"GATE_STALE_CALLBACK_RELEASED_NEW_REQUEST"}
   check(!EngineUpdates.recoverImportedApk(context,request,different)){"GATE_WRONG_APK_ACCEPTED"}
   check(EngineUpdates.installationPending(context))
   check(!EngineUpdateGate.skipEngineImport(context,created!!,60000)){"GATE_EARLY_SKIP"}
   val marker=File(context.noBackupFilesDir,"engine-update-gate/pending.json")
   check(marker.setLastModified(System.currentTimeMillis()-61000))
   check(EngineUpdateGate.skipEngineImport(context,created!!,60000)){"GATE_COMPATIBLE_RUNTIME_SKIP_FAILED"}
   check(!EngineUpdates.installationPending(context));created=null
   check(context.packageManager.getPackageInfo(packageId,0).longVersionCode==before)
   return "ENGINE_GATE_RECOVERY_PASS processRecovery=$processRecovery lostCallbackExactReceipt=true staleCallbackRejected=true wrongApkRejected=true earlySkipRejected=true agedCompatibleSkip=true moduleInstallRemove=0"
  }finally{
   created?.let {owned->if(EngineUpdateGate.pending(context)?.token==owned)check(EngineUpdateGate.complete(context,owned){true})}
  }
 }
}
