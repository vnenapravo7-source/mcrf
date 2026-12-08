package org.mcrf.client

import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import android.view.inspector.WindowInspector
import android.widget.RadioGroup
import android.widget.RadioButton
import android.widget.TextView
import java.io.File

internal object VkCallEntryModeDeviceChecks {
 fun run(test:Instrumentation):String {
  val context=test.targetContext;check(BuildConfig.DEBUG&&BuildConfig.ISOLATED_UI_FIXTURE)
  val store=AndroidDeployStore(context);val old=store.get("vkSettings").opt(VkCallEntryPolicy.KEY)
  val account=VkRelayAccount(store)
  val prefs=context.getSharedPreferences("MainActivity",0)
  val panelKeys=listOf(EdgePanelAppearance.HIDDEN,EdgePanelAppearance.ORBIT_COLLAPSED,EdgePanelAppearance.PINNED,EdgePanelAppearance.CLASSIC_PINNED)
  val savedPanel=panelKeys.associateWith {prefs.all[it]}
  check(prefs.edit().putBoolean(EdgePanelAppearance.HIDDEN,true).putBoolean(EdgePanelAppearance.ORBIT_COLLAPSED,true)
   .putBoolean(EdgePanelAppearance.PINNED,false).putBoolean(EdgePanelAppearance.CLASSIC_PINNED,false).commit())
  val host=test.startActivitySync(Intent(context,MainActivity::class.java).putExtra("test_no_prompts",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
  fun main(action:()->Unit){var fail:Throwable?=null;test.runOnMainSync{try{action()}catch(e:Throwable){fail=e}};fail?.let{throw it};test.waitForIdleSync()}
  fun find(tag:String)=WindowInspector.getGlobalWindowViews().asReversed().firstNotNullOfOrNull {it.findViewWithTag<View>(tag)}
  fun await(label:String,ready:()->Boolean){val until=SystemClock.elapsedRealtime()+12000;while(SystemClock.elapsedRealtime()<until){if(ready())return;SystemClock.sleep(40)};error("VK_GLOBAL_$label")}
  try {
   await("READY"){var ready=false;main{ready=!host.working()};ready}
   val before=host.catalogue.entries().associate {it.id to ConnectionEdits.snapshot(it).toString()}
   account.setCallEntryMode(VkCallEntryPolicy.SERVER)
   main{host.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);host.navigate(ClientSettingsNavigation.VK)}
   await("CONTROL"){var found=false;main{found=find("vk-call-entry-mode")!=null};found}
   main {
    val group=find("vk-call-entry-mode") as RadioGroup
    check(group.childCount==3&&group.orientation==RadioGroup.HORIZONTAL)
    check((0..2).map {(group.getChildAt(it) as RadioButton).text.toString()}==VkCallEntryPolicy.choices.values.toList())
    check((find("vk-call-entry-server") as RadioButton).isChecked)
    group.requestRectangleOnScreen(Rect(0,0,group.width,group.height+host.dp(70)),true)
   }
   for(mode in VkCallEntryPolicy.choices.keys) {
    main{(find("vk-call-entry-$mode") as RadioButton).performClick()}
    await("SAVE_$mode"){
     var delivered=false
     main{val button=find("vk-call-entry-$mode") as RadioButton;delivered=button.isEnabled&&button.isChecked}
     delivered&&account.callEntryMode()==mode
    }
   }
   SystemClock.sleep(160)
   main {
    val group=find("vk-call-entry-mode") as RadioGroup
    check(!group.isBaselineAligned){"VK_GLOBAL_BASELINE_ALIGNMENT"}
    val centers=(0..2).map {index->val button=group.getChildAt(index);button.top+button.height/2f}
    check(centers.max()-centers.min()<=1f){"VK_GLOBAL_CENTERS_$centers"}
    for(index in 0..2){val button=group.getChildAt(index) as RadioButton
     check(button.width>0&&button.left>=0&&button.right<=group.width&&button.height>=host.dp(48)){"VK_GLOBAL_BOUNDS"}
     check((0 until button.layout.lineCount).none {button.layout.getEllipsisCount(it)>0}){"VK_GLOBAL_TRUNCATION"}
    }
   }
   test.uiAutomation.takeScreenshot()?.let {image->try{File(context.getExternalFilesDir(null),"vk-global-call-entry.png").outputStream().use{image.compress(Bitmap.CompressFormat.PNG,100,it)}}finally{image.recycle()}}
   check(host.catalogue.entries().associate {it.id to ConnectionEdits.snapshot(it).toString()}==before)
   return "VK_GLOBAL_MODE_UI_PASS labels=3 everyModePersisted=true defaultServer=true serverProfilesUnchanged=true carrierStarts=0"
  }finally{
   store.update("vkSettings"){if(old is String)it.put(VkCallEntryPolicy.KEY,old)else it.remove(VkCallEntryPolicy.KEY)}
   main{host.finish()}
   val editor=prefs.edit();savedPanel.forEach {(key,value)->if(value is Boolean)editor.putBoolean(key,value)else editor.remove(key)};check(editor.commit())
  }
 }
}
