package org.mcrf.client

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.widget.EditText

/** Isolated package only. Never opens a VPN or changes a production preference. */
class ThermalCompatibilityInstrumentation: Instrumentation() {
    private var preview=false
    override fun onCreate(arguments:Bundle?){super.onCreate(arguments);preview=arguments?.getString("preview")=="true";start()}
    private fun main(action:()->Unit){var error:Throwable?=null;runOnMainSync {try{action()}catch(t:Throwable){error=t}};error?.let {throw it}}
    override fun onStart(){
        val report=Bundle();var host:MainActivity?=null
        try {
            check(targetContext.packageName=="org.mcrf.client.onboardingfixture")
            host=startActivitySync(Intent(targetContext,MainActivity::class.java).putExtra("test_no_prompts",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            val activity=host!!
            main {activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)}
            AppearanceBatchChecks.defaults(this,activity)
            main {activity.prefs.edit().putBoolean("primaryOnboardingDeclined",true).commit()}
            val original=SubscriptionOptionsStore.load(activity)
            var selectedAgent=original.userAgent
            var dialog:android.app.AlertDialog?=null
            main {
                dialog=SubscriptionCompatibilityUi.show(activity,selectedAgent){selectedAgent=it}
                check(dialog?.isShowing==true)
                val field=dialog!!.window!!.decorView.findViewWithTag<EditText>("subscription-client-user-agent")
                check(field.text.toString()==original.userAgent)
                field.setText("FixtureAgent/1")
                dialog!!.getButton(android.app.AlertDialog.BUTTON_NEGATIVE).performClick()
                check(SubscriptionOptionsStore.load(activity)==original)
                dialog=SubscriptionCompatibilityUi.show(activity,selectedAgent){selectedAgent=it}
                val field2=dialog!!.window!!.decorView.findViewWithTag<EditText>("subscription-client-user-agent")
                field2.setText("Happ")
            }
            waitForIdleSync() // Dialog OnShow callbacks install the real validation/save listener.
            main {
                dialog!!.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()
                val changed=SubscriptionOptionsStore.load(activity)
                check(changed==original&&selectedAgent=="Happ")
                dialog=SubscriptionCompatibilityUi.show(activity,selectedAgent){selectedAgent=it}
            }
            waitForIdleSync()
            main {
                dialog!!.window!!.decorView.findViewWithTag<android.view.View>("subscription-client-picker").performClick()
            }
            sendStatus(0,Bundle().apply {putString("stage","COMPATIBILITY_VISIBLE")})
            waitForIdleSync()
            main {
                val roots=android.view.inspector.WindowInspector.getGlobalWindowViews()
                val option=roots.asSequence().mapNotNull {AppearanceBatchChecks.findText(it,"INCY")}.first()
                AppearanceBatchChecks.capture(activity,option.rootView,"client-choices")
                var click:android.view.View=option
                while(!click.isClickable)click=click.parent as? android.view.View ?: error("INCY option is not clickable")
                check(click.performClick())
            }
            waitForIdleSync()
            main {
                val field=dialog!!.window!!.decorView.findViewWithTag<EditText>("subscription-client-user-agent")
                check(field.text.toString()=="INCY/4.0.3/android"){"Profile choice did not populate User-Agent"}
                dialog!!.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()
                check(SubscriptionOptionsStore.load(activity)==original&&selectedAgent=="INCY/4.0.3/android")
            }
            main {dialog?.dismiss();activity.resourceMonitor.setEnabled(true);activity.resourceMonitor.openShortcut()}
            val deadline=SystemClock.uptimeMillis()+15000;var sampled=false
            while(!sampled&&SystemClock.uptimeMillis()<deadline){main {sampled=activity.resourceMonitor.snapshot().temperature.batteryCelsius!=null};if(!sampled)Thread.sleep(100)}
            check(sampled){"Battery temperature unavailable in actual Android app context"}
            val renderDeadline=SystemClock.uptimeMillis()+5000;var rendered=false
            while(!rendered&&SystemClock.uptimeMillis()<renderDeadline){
                waitForIdleSync()
                main {
                    rendered=android.view.inspector.WindowInspector.getGlobalWindowViews().any {root->
                        val field=root.findViewWithTag<android.widget.TextView>("resource-monitor-metric-temperature-battery")
                        field!=null&&field.text.toString()!="—"
                    }
                }
                if(!rendered)Thread.sleep(100)
            }
            check(rendered){"Live temperature sample did not reach monitor UI"}
            main {
                val value=activity.resourceMonitor.snapshot().temperature
                check(value.batteryCelsius!! in -40.0..100.0)
                check(value.thermalStatus in 0..6)
                report.putString("temperature",value.toString())
                val hud=ResourceMonitorText.hud(activity.resourceMonitor.snapshot())
                check(hud.lines().size==3)
                report.putString("hud",hud)
                android.view.inspector.WindowInspector.getGlobalWindowViews().firstOrNull {
                    it.findViewWithTag<android.view.View>("resource-monitor-inline-metrics")!=null
                }?.let {AppearanceBatchChecks.capture(activity,it,"temperature-monitor")}
            }
            sendStatus(0,Bundle().apply {putString("stage","TEMPERATURE_VISIBLE")})
            if(preview)Thread.sleep(20000)
            main {
                android.view.inspector.WindowInspector.getGlobalWindowViews().firstOrNull {
                    it.findViewWithTag<android.view.View>("resource-monitor-inline-metrics")!=null
                }?.let {root->AppearanceBatchChecks.findText(root,"Закрыть")?.performClick()}
                activity.resourceMonitor.setEnabled(false)
            }
            AppearanceBatchChecks.run(this,activity,report)
            main {SubscriptionOptionsStore.save(activity,original)}
            report.putString("result","PASS: actual per-subscription choice save/cancel, INCY selection autofill, unrelated settings preserved, battery and thermal status sampled, three-line HUD, appearance batch")
            finish(Activity.RESULT_OK,report)
        }catch(t:Throwable){report.putString("failure",t.stackTraceToString());finish(Activity.RESULT_CANCELED,report)}
        finally {main {host?.let {it.resourceMonitor.close();it.finish()}}}
    }
}
