package org.mcrf.client

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutManager
import android.os.Bundle
import android.os.SystemClock

/** Only the disposable fixture may mutate preferences during this test. */
class LauncherActionsInstrumentation:Instrumentation(){
    override fun onCreate(args:Bundle?){super.onCreate(args);start()}
    override fun onStart(){
        val result=Bundle()
        try{
            val context=targetContext
            check(context.packageName.endsWith(".onboardingfixture"))
            val activity=startActivitySync(Intent(context,MainActivity::class.java).putExtra("test_no_prompts",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            val loading=MainActivity::class.java.getDeclaredField("loading").apply {isAccessible=true}
            val deadline=SystemClock.elapsedRealtime()+20000
            while(loading.getBoolean(activity)&&SystemClock.elapsedRealtime()<deadline)Thread.sleep(100)
            check(!loading.getBoolean(activity))
            val manager=context.getSystemService(ShortcutManager::class.java)
            LauncherActions.publish(context)
            val ids=setOf(LauncherActions.VPN,LauncherActions.AUTO_SELECTION,LauncherActions.AUTO_BS)
            val actions=manager.dynamicShortcuts.filter {it.id in ids}
            check(actions.size==3)
            check(actions.all {it.activity?.className==LauncherIcons.current(context).alias})
            val component=android.content.ComponentName(context,LauncherActionActivity::class.java)
            check(!context.packageManager.getActivityInfo(component,0).exported)
            check(actions.all {it.intent?.component==component})
            val prefs=context.getSharedPreferences("MainActivity",Context.MODE_PRIVATE)
            check(activity.catalogue.entries().isEmpty())
            activity.catalogue.add("csqtt://connect?v=2&host=fixture.invalid&peer=46000&password=fixture-only&hashes=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA")
            val fixtureId=activity.catalogue.entries().single().id
            val before=prefs.getBoolean(BsDetectionMonitor.KEY,false)
            fun launch(action:String){
                context.startActivity(Intent(context,LauncherActionActivity::class.java).setAction(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                Thread.sleep(750);waitForIdleSync()
            }
            launch(LauncherActions.AUTO_BS);check(prefs.getBoolean(BsDetectionMonitor.KEY,false)!=before)
            launch(LauncherActions.AUTO_BS);check(prefs.getBoolean(BsDetectionMonitor.KEY,false)==before)
            val mode=AutoControlsUi.mode(context,prefs,true)
            launch(LauncherActions.AUTO_SELECTION)
            check((AutoControlsUi.mode(context,prefs,true)==BsAutoSelectionPolicy.OFF)!=(mode==BsAutoSelectionPolicy.OFF))
            launch(LauncherActions.AUTO_SELECTION)
            check((AutoControlsUi.mode(context,prefs,true)==BsAutoSelectionPolicy.OFF)==(mode==BsAutoSelectionPolicy.OFF))
            // Empty fixture cannot start a VPN or accidentally select a user server.
            activity.catalogue.remove(fixtureId)
            check(Connections(context).apply {load()}.entries().isEmpty())
            launch(LauncherActions.VPN);check(!activity.active())
            launch("invalid");check(prefs.getBoolean(BsDetectionMonitor.KEY,false)==before)
            result.putString("result","PASS: 3 private shortcuts, real detection/auto toggles twice, empty VPN safe")
            runOnMainSync {activity.finish()}
            finish(Activity.RESULT_OK,result)
        }catch(error:Throwable){result.putString("failure",error.stackTraceToString());finish(Activity.RESULT_CANCELED,result)}
    }
}
