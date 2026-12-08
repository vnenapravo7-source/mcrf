package org.mcrf.client

import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.view.inspector.WindowInspector
import android.widget.Button

/** Real owned validation worker and kernel lease; no network or APK install. */
internal object EngineRecoveryDeviceChecks {
    fun run(test:Instrumentation):String {
        val app=test.targetContext
        check(BuildConfig.DEBUG&&BuildConfig.ISOLATED_UI_FIXTURE)
        check(!McrfVpnService.hasActiveSession()&&!McrfVpnService.cleanupPending())
        val prefs=app.getSharedPreferences("MainActivity",Context.MODE_PRIVATE)
        val saved=prefs.all
        val profiles=ProfileStore.snapshot(app)
        val host=test.startActivitySync(Intent(app,MainActivity::class.java).putExtra("test_no_prompts",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        fun ui(action:()->Unit){test.runOnMainSync(action);test.waitForIdleSync()}
        fun find(tag:String):View?=WindowInspector.getGlobalWindowViews().firstNotNullOfOrNull {it.findViewWithTag<View>(tag)}
        fun button(id:Int):Button?=WindowInspector.getGlobalWindowViews().firstNotNullOfOrNull {it.findViewById<Button>(id)?.takeIf(View::isShown)}
        fun await(ms:Long,predicate:()->Boolean){val until=SystemClock.elapsedRealtime()+ms;while(!predicate()&&SystemClock.elapsedRealtime()<until)SystemClock.sleep(60);check(predicate())}
        var worker:ClientPrimaryWorker?=null
        var phase="layout"
        try {
            ui {host.navigate(ClientSettingsNavigation.ROOT);host.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)}
            await(5000){find("settings-engine-recovery")?.isShown==true}
            ui {
                val icon=checkNotNull(find("settings-engine-recovery"));val invite=checkNotNull(find("settings-invite"))
                val a=IntArray(2);val b=IntArray(2);icon.getLocationOnScreen(a);invite.getLocationOnScreen(b)
                check(a[0]+icon.width<=b[0]&&a[1]==b[1]){"RECOVERY_ICON_ORDER"}
                check(icon.contentDescription?.toString()=="Лаги"){"RECOVERY_ICON_DESCRIPTION"}
                check(icon.performClick())
            }
            phase="popup"
            await(3000){button(android.R.id.button1)?.text?.toString()=="Остановить процессы"}
            val ticket=EngineProcessRecovery.ticket()
            ui {check(checkNotNull(button(android.R.id.button2)).performClick())}
            check(EngineProcessRecovery.permits(ticket)){"RECOVERY_CANCEL_MUST_NOT_STOP"}
            phase="worker"
            worker=ClientPrimaryWorker.connect(app,"singbox",SystemClock.elapsedRealtimeNanos().coerceAtLeast(1),serviceClass=ClientPrimaryValidationWorkerService::class.java)
            check(EngineUpdateGate.beginMutation(app,"qa_recovery","remove","sing-box")==null){"RECOVERY_WORKER_NOT_HOLDING_LEASE"}
            ui {check(checkNotNull(find("settings-engine-recovery")).performClick())}
            await(3000){button(android.R.id.button1)!=null}
            val began=SystemClock.elapsedRealtime()
            phase="stop"
            ui {check(checkNotNull(button(android.R.id.button1)).performClick())}
            await(20000){!EngineProcessRecovery.running()&&!McrfVpnService.cleanupPending()}
            check(!EngineProcessRecovery.failure())
            worker.close();worker=null
            phase="lease"
            val mutation=checkNotNull(EngineUpdateGate.beginMutation(app,"qa_recovery","remove","sing-box")){"RECOVERY_KERNEL_LEASE_NOT_RELEASED"}
            check(EngineUpdateGate.complete(app,mutation.pending.token){it.owner=="qa_recovery"})
            phase="profiles"
            check(ProfileStore.snapshot(app)==profiles){"RECOVERY_CHANGED_PROFILES"}
            return "ENGINE_RECOVERY_UI_PASS iconLeftOfInvite=true cancelNoStop=true ownedWorkerDead=true mutationLeaseReleased=true stopMs=${SystemClock.elapsedRealtime()-began} profilesUnchanged=true"
        }catch(error:Exception){throw IllegalStateException("RECOVERY_UI_FAIL phase=$phase type=${error.javaClass.simpleName} at=${error.stackTrace.take(2).joinToString("|"){it.className.substringAfterLast('.')+":"+it.lineNumber}}")}
        finally {
            worker?.close()
            await(15000){!McrfVpnService.cleanupPending()&&!EngineProcessRecovery.running()}
            val edit=prefs.edit().clear()
            saved.forEach {(key,value)->when(value){is String->edit.putString(key,value);is Boolean->edit.putBoolean(key,value);is Int->edit.putInt(key,value);is Long->edit.putLong(key,value);is Float->edit.putFloat(key,value);is Set<*>->edit.putStringSet(key,value.filterIsInstance<String>().toSet());null->Unit;else->error("RECOVERY_PREF_TYPE")}}
            check(edit.commit())
            ui {host.finish()}
        }
    }
}
