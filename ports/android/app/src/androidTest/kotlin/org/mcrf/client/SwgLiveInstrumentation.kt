package org.mcrf.client

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import android.content.Intent
import android.net.LocalServerSocket
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.view.WindowManager
import android.view.inspector.WindowInspector
import org.json.JSONObject

/** Live backend checks in a separate app UID. No invite code/token/key in arguments, files or reports. */
class SwgLiveInstrumentation:Instrumentation(){
    private var phase="START"
    private var probeSaved=false
    private var probeQwdtt=false
    private var replaceQwdtt=false
    override fun onCreate(args:Bundle?){
        super.onCreate(args)
        val mode=args?.getString("mode")
        probeSaved=mode=="probe-saved"||mode=="probe-replacement"
        probeQwdtt=mode=="probe-qwdtt"
        replaceQwdtt=mode=="probe-replacement"
        start()
    }
    private fun main(block:()->Unit){var error:Throwable?=null;runOnMainSync {try{block()}catch(t:Throwable){error=t}};error?.let {throw it};waitForIdleSync()}
    private fun root(tag:String)=WindowInspector.getGlobalWindowViews().firstOrNull {it.findViewWithTag<android.view.View>(tag)!=null}
    private fun progress(value:String){phase=value;sendStatus(0,Bundle().apply {putString("phase",value)})}
    private fun uiFailure():Boolean {
        var found=false
        main {found=WindowInspector.getGlobalWindowViews().any {it.findViewById<TextView>(android.R.id.message)?.text?.isNotBlank()==true}}
        return found
    }
    override fun onStart(){
        val report=Bundle();var activity:MainActivity?=null
        try{
            check(BuildConfig.DEBUG&&targetContext.packageName=="org.mcrf.client.swglivefixture")
            if(probeQwdtt) {
                phase="QWDTT_TCP_UDP"
                val saved=Connections(targetContext).apply {load()}
                val node=checkNotNull(saved.entries().firstOrNull {it.carrier?.optString("type")=="qwdtt"})
                val original=checkNotNull(node.carrier)
                report.putString("settings","mode="+original.optString("mode")+" tcp="+original.optBoolean("turn_tcp")+
                    " calls="+(original.optJSONArray("hashes")?.length()?:0))
                val rounds=mutableListOf<String>()
                for (tcp in listOf(true,false,true,false)) {
                    val next=SwgProfile.fromJson(node.original,JSONObject(original.toString()).put("turn_tcp",tcp))
                    val start=SystemClock.elapsedRealtime()
                    val result=ProbeCoordinator.measureCatalogue(targetContext,listOf(next),ProbeCoordinator.cancellationToken())
                    rounds.add("tcp="+tcp+" elapsed_ms="+(SystemClock.elapsedRealtime()-start)+
                        " delays="+result.delays.values.joinToString()+" unavailable="+result.unavailable.joinToString())
                    sendStatus(0,Bundle().apply {putString("round",rounds.last())})
                }
                report.putString("rounds",rounds.joinToString("\n"))
                report.putString("result","COMPLETE")
                finish(Activity.RESULT_OK,report)
                return
            }
            if(probeSaved) {
                phase="SAVED_SWG_PROBES"
                check(!McrfVpnService.hasActiveSession()) { "An active fixture VPN would affect the measure" }
                val saved=Connections(targetContext).apply {load()}
                val baseline=saved.entries().filter {ProbePlan.independentCarrier(it.carrier)}.distinctBy {it.id}.take(4)
                val replacement=if(replaceQwdtt)receiveProbeReplacement() else null
                if(replacement!=null)check(baseline.size==4&&baseline.count {it.carrier?.optString("type")=="qwdtt"}==1)
                val nodes=baseline.map {if(replacement!=null&&it.carrier?.optString("type")=="qwdtt")replacement else it}
                report.putInt("eligible",nodes.size)
                if(nodes.isEmpty()) {
                    report.putString("result","NO_SAVED_SWG_PROFILES")
                    finish(Activity.RESULT_CANCELED,report)
                    return
                }
                val rounds=mutableListOf<String>()
                repeat(3) {
                    val start=SystemClock.elapsedRealtime()
                    val result=ProbeCoordinator.measureCatalogue(targetContext,nodes,ProbeCoordinator.cancellationToken())
                    val delays=result.delays.values.filter {it>=0}.sorted()
                    rounds.add((it+1).toString()+": "+delays.size+"/"+nodes.size+
                        " elapsed_ms="+(SystemClock.elapsedRealtime()-start)+" response_ms="+delays.joinToString()+
                        (replacement?.let {" qwdtt_ms="+(result.delays[it.id]?:-1)}?:"")+
                        " unavailable="+result.unavailable.joinToString())
                }
                report.putString("rounds",rounds.joinToString("\n"))
                report.putString("result","COMPLETE")
                finish(Activity.RESULT_OK,report)
                return
            }
            check(InviteCodeSync.state(targetContext)==null){"Fixture already linked"}
            progress("OPEN_ISOLATED_INVITE_UI")
            val host=startActivitySync(Intent(targetContext,MainActivity::class.java).putExtra("test_no_prompts",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            activity=host
            main {
                host.prefs.edit().putBoolean("primaryOnboardingDeclined",true).putBoolean(ExperienceFirstLaunch.PENDING,false).putString(ExperienceModeStore.KEY,ExperienceMode.EXPERT.id).commit()
                host.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_SECURE)
            }
            val loading=MainActivity::class.java.getDeclaredField("loading").apply {isAccessible=true}
            val readyDeadline=SystemClock.elapsedRealtime()+30000
            while(SystemClock.elapsedRealtime()<readyDeadline){var ready=false;main {ready=!loading.getBoolean(host)};if(ready)break;Thread.sleep(100)}
            check(!loading.getBoolean(host))
            host.catalogue.add("socks://127.0.0.1:9#QA-preserved-manual")
            val sentinel=host.catalogue.entries().first {it.original.contains("QA-preserved-manual")}.id
            main {InviteCodeUi(host,{ /* Native engine installation is outside this binding test. */ }).show()}
            LocalServerSocket("mcrf.swg.live.input").use {server->
                progress("READY_FOR_LOCAL_INPUT")
                server.accept().use {socket->
                    check(socket.peerCredentials.uid in setOf(0,2000)){"Shell input required"}
                    socket.soTimeout=30000
                    val bytes=ByteArray(6)
                    try{
                        java.io.DataInputStream(socket.inputStream).readFully(bytes)
                        check(bytes.all {it.toInt() in 48..57})
                        main {
                            val window=requireNotNull(root("invite-code-input"))
                            val input=window.findViewWithTag<EditText>("invite-code-input")
                            input.setText(String(bytes,Charsets.US_ASCII))
                            check(window.findViewWithTag<Button>("invite-bind").performClick())
                            input.text?.clear()
                        }
                        socket.outputStream.write(1);socket.outputStream.flush()
                    }finally{bytes.fill(0)}
                }
            }
            progress("WAIT_REAL_REDEEM_AND_INITIAL_IMPORT")
            var deadline=SystemClock.elapsedRealtime()+180000
            while(SystemClock.elapsedRealtime()<deadline){
                val state=InviteCodeSync.state(targetContext)
                if(state!=null&&state.lastSync>0&&state.ruAppsApplied)break
                if(uiFailure())error("UI rejected activation")
                Thread.sleep(250)
            }
            val first=requireNotNull(InviteCodeSync.state(targetContext));check(first.lastSync>0&&first.ruAppsApplied)
            val catalogue=Connections(targetContext).apply {load()}
            check(catalogue.entries().any {it.id==sentinel})
            report.putBoolean("activation",true);report.putInt("initialImported",first.lastCount)
            progress("REAL_REFRESH_VIA_UI")
            main {
                val window=requireNotNull(root("invite-refresh"))
                check(window.findViewWithTag<Button>("invite-refresh").performClick())
            }
            deadline=SystemClock.elapsedRealtime()+180000
            while(SystemClock.elapsedRealtime()<deadline){
                if((InviteCodeSync.state(targetContext)?.lastSync?:0)>first.lastSync)break
                if(uiFailure())error("UI rejected refresh")
                Thread.sleep(250)
            }
            val refreshed=requireNotNull(InviteCodeSync.state(targetContext));check(refreshed.lastSync>first.lastSync&&refreshed.token==first.token)
            catalogue.load();check(catalogue.entries().any {it.id==sentinel})
            report.putBoolean("refresh",true);report.putInt("refreshedImported",refreshed.lastCount)
            report.putBoolean("manualPreserved",true);report.putBoolean("bindingPreserved",true)
            progress("LIVE_SWG_COMMON_IMPORT")
            // Read the user's linked manifest only within the owning test process; never export its URLs or keys.
            val request=InviteCodeSync::class.java.getDeclaredMethod("request",JSONObject::class.java).apply {isAccessible=true}
            val manifest=request.invoke(InviteCodeSync,JSONObject().put("action","sync").put("token",refreshed.token)) as InviteCodeSync.Manifest
            val swg=manifest.bypass
            if(swg==null){report.putString("swg","NO_SWG_URL_IN_MANIFEST")}
            else{
                val endpoint=SwgInviteSubscription.endpoint(swg)
                check(endpoint.rawFragment==null)
                val existing=catalogue.entries().associateBy {it.id}
                var plan=ImportPlan.prepare(swg){SubscriptionUpdates.fetch(targetContext,it,"MCRF-Android")}
                val choices=plan.entries.filter {CsqttImportResolution.ambiguous(it)}.associate {it.id to "legacy"}
                plan=plan.resolveCsqtt(choices,existing)
                plan=plan.withRoutingChoices(plan.entries.filter {it.protocol=="csqtt"}.associate {it.id to "mcrf_first"},existing.keys)
                val imported=plan.commit(catalogue)
                catalogue.load();check(catalogue.entries().any {it.id==sentinel})
                check(catalogue.subscriptions().any {it.getString("url")==swg})
                val sources=catalogue.subscriptions().associate {it.getString("url") to it.getString("id")}
                val downloaded=SubscriptionUpdates.fetch(targetContext,swg,"MCRF-Android")
                catalogue.refreshFetched(mapOf(swg to downloaded),sources)
                val reloaded=Connections(targetContext).apply {load()}
                check(reloaded.subscriptions().any {it.getString("url")==swg})
                check(reloaded.entries().any {it.id==sentinel})
                report.putString("swg","PASS_REAL_HTTPS_IMPORT_PERSIST_REFRESH")
                report.putInt("swgImported",imported);report.putInt("swgRefetched",downloaded.servers.size)
                report.putBoolean("keyNotInApiUri",true)
            }
            progress("COMPLETE")
            report.putString("result","PASS")
            main {WindowInspector.getGlobalWindowViews().forEach {view->if(view.findViewWithTag<android.view.View>("invite-code-settings")!=null)view.findViewById<Button>(android.R.id.button2)?.performClick()}}
            finish(Activity.RESULT_OK,report)
        }catch(error:Throwable){
            report.putString("result","FAIL");report.putString("phase",phase)
            report.putString("exceptionType",(if(error is java.lang.reflect.InvocationTargetException)error.targetException else error).javaClass.simpleName)
            report.putBoolean("bindingExists",runCatching {InviteCodeSync.state(targetContext)!=null}.getOrDefault(false))
            report.putBoolean("initialSyncCompleted",runCatching {(InviteCodeSync.state(targetContext)?.lastSync?:0)>0}.getOrDefault(false))
            finish(Activity.RESULT_CANCELED,report)
        }finally{activity?.let {main {it.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);it.finish()}}}
    }

    private fun receiveProbeReplacement():ServerImport.Server =
        LocalServerSocket("mcrf.swg.live.input").use {server->
            progress("READY_FOR_QWDTT_INPUT")
            server.accept().use {socket->
                check(socket.peerCredentials.uid in setOf(0,2000))
                socket.soTimeout=15_000
                val input=java.io.DataInputStream(socket.inputStream)
                val bytes=ByteArray(input.readUnsignedShort().also {check(it in 1..4096)})
                try {
                    input.readFully(bytes)
                    val node=SwgProfile.fromJson("owned-qwdtt-batch",JSONObject(String(bytes,Charsets.UTF_8)))
                    check(node.carrier?.optString("type")=="qwdtt")
                    socket.outputStream.write(1)
                    node
                }catch(_:Exception){error("Invalid isolated QWDTT input")}
                finally {bytes.fill(0)}
            }
        }
}
