package org.mcrf.client
import android.app.Instrumentation
import android.os.SystemClock
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Owned synthetic native tree only; no provider, VPN or user process. */
internal object CarrierRetirementDeviceChecks {
 fun run(test:Instrumentation):String {
  val context=test.targetContext;check(BuildConfig.DEBUG&&context.packageName=="org.mcrf.client.onboardingfixture")
  val app=context.packageManager.getApplicationInfo("org.mcrf.retirementfixture211",0)
  val binary=File(app.nativeLibraryDir,"libgroupfixture.so");check(binary.isFile&&binary.canExecute())
  val directory=File(context.cacheDir,"retire-fixture-${UUID.randomUUID()}").apply{check(mkdir())}
  val group=CarrierProcessGroup(binary,directory)
  val process=ProcessBuilder(binary.absolutePath).directory(directory).redirectErrorStream(true).apply{environment()["MCRF_PROCESS_OWNER"]=group.nonce}.start()
  val worker=Executors.newSingleThreadExecutor()
  try {
   val task=worker.submit<String>{
    val output=process.inputStream.bufferedReader()
    val ack=group.bind(checkNotNull(output.readLine()))
    process.outputStream.write(ack.toByteArray(Charsets.US_ASCII));process.outputStream.flush()
    check(output.readLine()=="OWNED_CHILD_READY"){"RETIRE_FIXTURE_CHILD_NOT_READY"}
    val started=SystemClock.elapsedRealtime()
    val retirement=ClientCarrierRetirement(process,0,forceOwnedTree={group.terminateOwnedGroup()})
    retirement.close();group.awaitDeath()
    check(retirement.complete&&retirement.forced&&!process.isAlive)
    "CARRIER_FORCED_TREE_RETIREMENT_PASS exactNonceRoot=true forced=true rootAndChildGone=true elapsedMs=${SystemClock.elapsedRealtime()-started} vpnStarts=0"
   }
   return task.get(20000,TimeUnit.MILLISECONDS)
  }finally{if(process.isAlive){runCatching{group.terminateOwnedGroup()};process.destroyForcibly()};worker.shutdownNow();process.waitFor(5,TimeUnit.SECONDS);directory.deleteRecursively()}
 }
}
