package org.mcrf.client

import android.app.Instrumentation
import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.Button
import java.util.concurrent.atomic.AtomicBoolean

/** Invalid profile is confined to the disposable fixture, never a user's saved configuration. */
internal object PrimaryChoiceRecoveryDeviceChecks {
 fun run(test:Instrumentation):String {
  val context=test.targetContext;check(BuildConfig.DEBUG&&BuildConfig.ISOLATED_UI_FIXTURE)
  check(!context.getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked){"PRIMARY_FIXTURE_DEVICE_LOCKED"}
  val choice=ClientPrimaryCorePolicy.Core.SINGBOX.id
  EngineUpdatePrimary.installation(context,ClientPrimaryCorePolicy.Core.SINGBOX.kind)
  val host=test.startActivitySync(Intent(context,MainActivity::class.java).putExtra("test_no_prompts",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
  val store=ProfileStore(context,"profile.enc");val savedProfile=store.read();val savedChoice=host.prefs.all[ClientPrimarySelection.KEY];val savedDual=host.prefs.all[ClientPrimarySelection.DUAL_CONFIRMED]
  fun main(action:()->Unit){var fail:Throwable?=null;test.runOnMainSync{try{action()}catch(e:Throwable){fail=e}};fail?.let{throw it};test.waitForIdleSync()}
  fun await(label:String,ready:()->Boolean){val until=SystemClock.elapsedRealtime()+15000;while(SystemClock.elapsedRealtime()<until){if(ready())return;SystemClock.sleep(40)};error("PRIMARY_CHOICE_$label")}
  fun buttonIn(view:View):Button? {
   if(view is Button&&view.isShown&&view.text.toString()=="Выбрать движок")return view
   if(view is ViewGroup)repeat(view.childCount){buttonIn(view.getChildAt(it))?.let {found->return found}}
   return null
  }
  try {
   await("READY"){var ready=false;main{ready=!host.working()};ready}
   check(!host.active())
   val beforeConnections=ProfileStore(context,"connections.enc").read()
   ProfileStore.withoutHistory {store.write("{")}
   check(host.prefs.edit().putString(ClientPrimarySelection.KEY,"steer").putBoolean(ClientPrimarySelection.DUAL_CONFIRMED,true).commit())
   val selected=AtomicBoolean()
   main{host.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);PackageAPrimarySelection.choose(host,choice){selected.set(true)}}
   var fallback:Button?=null
   await("FALLBACK"){main{fallback=WindowInspector.getGlobalWindowViews().asReversed().firstNotNullOfOrNull(::buttonIn)};fallback!=null}
   check(host.prefs.getString(ClientPrimarySelection.KEY,null)=="steer"){"PRIMARY_CHANGED_BEFORE_EXPLICIT_FALLBACK"}
   main{check(fallback!!.performClick())}
   await("SELECTED"){selected.get()&&host.prefs.getString(ClientPrimarySelection.KEY,null)==choice}
   check(store.read()=="{"){"PROFILE_REWRITTEN_TO_HIDE_ERROR"}
   check(runCatching {ClientPrimarySelection.prepared(context,store.read(),true,10808)}.isFailure){"PROFILE_VALIDATION_BYPASSED"}
   check(ProfileStore(context,"connections.enc").read()==beforeConnections)
   check(!host.active())
   return "PRIMARY_CHOICE_RECOVERY_PASS invalidProfileOffersExplicitFallback=true verifiedInstalledSingboxSelected=true profileErrorPreserved=true catalogueUnchanged=true connectionStarts=0"
  }finally{
   ProfileStore.withoutHistory {store.write(savedProfile)}
   main{val editor=host.prefs.edit();if(savedChoice is String)editor.putString(ClientPrimarySelection.KEY,savedChoice)else editor.remove(ClientPrimarySelection.KEY);if(savedDual is Boolean)editor.putBoolean(ClientPrimarySelection.DUAL_CONFIRMED,savedDual)else editor.remove(ClientPrimarySelection.DUAL_CONFIRMED);check(editor.commit());host.finish()}
  }
 }
}
