package org.mcrf.client
import android.app.Instrumentation
import android.app.Dialog
import android.app.AlertDialog
import android.content.Intent
import android.os.SystemClock
import android.graphics.Rect
import android.view.View
import android.view.inspector.WindowInspector
import android.widget.Switch
import java.io.File

/** Focused native settings/import layout acceptance; no deployment or carrier start. */
internal object BsFormSpacingDeviceChecks {
 fun run(test:Instrumentation):String {
  val context=test.targetContext;check(BuildConfig.DEBUG&&context.packageName=="org.mcrf.client.onboardingfixture")
  val host=test.startActivitySync(Intent(context,MainActivity::class.java).putExtra("test_no_prompts",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
  val prefs=host.prefs;val savedStyle=prefs.all[ConnectionAppearance.STYLE];val savedHome=prefs.all[EdgePanelAppearance.HOME_CONTROLS]
  fun main(action:()->Unit){var fail:Throwable?=null;test.runOnMainSync{try{action()}catch(e:Throwable){fail=e}};fail?.let{throw it};test.waitForIdleSync()}
  fun await(label:String,ready:()->Boolean){val until=SystemClock.elapsedRealtime()+10000;while(SystemClock.elapsedRealtime()<until){var ok=false;main{ok=ready()};if(ok)return;SystemClock.sleep(40)};error("BS_FORM_$label")}
  fun tagged(tag:String)=WindowInspector.getGlobalWindowViews().asReversed().firstNotNullOfOrNull{it.findViewWithTag<View>(tag)}
  var settings:Dialog?=null;var importer:EngineImportUi?=null
  fun dialog():AlertDialog {val f=EngineImportUi::class.java.getDeclaredField("dialog").apply{isAccessible=true};return f.get(importer) as AlertDialog}
  try {
   main{host.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)};await("READY"){!host.working()}
   main{
    check(prefs.edit().putString(ConnectionAppearance.STYLE,ConnectionAppearance.SIDE_ONLY).putBoolean(EdgePanelAppearance.HOME_CONTROLS,false).commit())
    val view=EdgePanelAppearance.view(host);settings=Dialog(host).apply{setContentView(view);show()}
    view.findViewWithTag<Switch>(EdgePanelAppearance.HOME_CONTROLS).performClick()
    check(view.findViewWithTag<Switch>(EdgePanelAppearance.HOME_CONTROLS).isChecked){"BS_FORM_SWITCH_NOT_CHECKED"}
    check(prefs.getString(ConnectionAppearance.STYLE,null)==ConnectionAppearance.BLUEPRINT){"BS_FORM_SAVED_STYLE"}
    check(ConnectionAppearanceUi.style(host)==ConnectionAppearance.BLUEPRINT){"BS_FORM_EFFECTIVE_STYLE"}
    settings!!.dismiss();settings=null
    check(prefs.edit().putString(ConnectionAppearance.STYLE,ConnectionAppearance.SIDE_ONLY).putBoolean(EdgePanelAppearance.HOME_CONTROLS,true).commit())
    check(ConnectionAppearanceUi.style(host)==ConnectionAppearance.BLUEPRINT){"BS_FORM_EFFECTIVE_STYLE"}
   }
   val before=ProfileStore.historySnapshot(context)
   val link="csqtt://connect?v=2&host=fixture.invalid&peer=46000&password=fixture-only&hashes="+"A".repeat(43)
   val id=ServerImport.read(link).single().id
   main{importer=EngineImportUi(host){VkRelayAccount.Status.SIGNED_OUT};importer!!.show(link)}
   await("ADD_ENABLED"){dialog().getButton(AlertDialog.BUTTON_POSITIVE).isEnabled}
   main{dialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick()}
   await("PICKERS"){tagged("import-csqtt-version.$id")!=null&&tagged("import-routing-rules.$id")!=null}
   var gap=0
   main{
    val generation=checkNotNull(tagged("import-csqtt-version.$id"));val rules=checkNotNull(tagged("import-routing-rules.$id"))
    rules.requestRectangleOnScreen(Rect(0,0,rules.width,rules.height),true)
   }
   main{
    val generation=checkNotNull(tagged("import-csqtt-version.$id"));val rules=checkNotNull(tagged("import-routing-rules.$id"));val a=IntArray(2);val b=IntArray(2);generation.getLocationOnScreen(a);rules.getLocationOnScreen(b);gap=b[1]-a[1]-generation.height
    check(gap in host.dp(8)..host.dp(80)){"BS_FORM_RULE_GAP_$gap"}
    for(view in listOf(generation,rules)){val parent=view.parent as View;check(view.left>=0&&view.right<=parent.width&&view.height>=host.dp(44)){"BS_FORM_BOUNDS left=${view.left} right=${view.right} parent=${parent.width} height=${view.height}"}}
   }
   test.uiAutomation.takeScreenshot()?.let{image->try{File(context.getExternalFilesDir(null),"bs-generation-rules-spacing.png").outputStream().use{image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)}}finally{image.recycle()}}
   main{dialog().getButton(AlertDialog.BUTTON_NEGATIVE).performClick()}
   check(ProfileStore.historySnapshot(context)==before)
   return "BS_FORM_SPACING_PASS replacementSelectsMcrf=true legacyCombinationUsesMcrf=true generationRulesGapPx=$gap noHorizontalOverflow=true catalogueUnchanged=true carrierStarts=0"
  }finally{main{settings?.dismiss();importer?.let{runCatching{dialog().getButton(AlertDialog.BUTTON_NEGATIVE).performClick()}};val e=prefs.edit();if(savedStyle is String)e.putString(ConnectionAppearance.STYLE,savedStyle)else e.remove(ConnectionAppearance.STYLE);if(savedHome is Boolean)e.putBoolean(EdgePanelAppearance.HOME_CONTROLS,savedHome)else e.remove(EdgePanelAppearance.HOME_CONTROLS);check(e.commit());host.finish()}}
 }
}
