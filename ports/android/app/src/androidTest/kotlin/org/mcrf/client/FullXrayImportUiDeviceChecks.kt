package org.mcrf.client
import android.app.Instrumentation
import android.app.AlertDialog
import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import java.io.File
import org.json.JSONObject

/** Actual private subscription import dialog, cancelled before any catalogue/install mutation. */
internal object FullXrayImportUiDeviceChecks {
 fun run(test:Instrumentation,name:String):String {
  val context=test.targetContext;check(BuildConfig.DEBUG&&context.packageName=="org.mcrf.client.onboardingfixture")
  require(name.matches(Regex("mcrf-full-xray-input-[0-9a-f-]{36}\\.json")))
  val file=File(context.cacheDir,name);require(file.canonicalFile.parentFile==context.cacheDir.canonicalFile&&!java.nio.file.Files.isSymbolicLink(file.toPath()))
  val address=try{JSONObject(file.readText()).getString("url")}finally{check(file.delete())}
  require(SubscriptionClient.address(address).scheme=="https")
  val host=test.startActivitySync(Intent(context,MainActivity::class.java).putExtra("test_no_prompts",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
  val before=ProfileStore.historySnapshot(context)
  var ui:EngineImportUi?=null
  fun main(action:()->Unit){var failure:Throwable?=null;test.runOnMainSync{try{action()}catch(e:Throwable){failure=e}};failure?.let{throw it};test.waitForIdleSync()}
  fun tagged(tag:String)=WindowInspector.getGlobalWindowViews().asReversed().firstNotNullOfOrNull{it.findViewWithTag<View>(tag)}
  fun await(label:String,condition:()->Boolean){val until=SystemClock.elapsedRealtime()+60000;var ok=false;while(SystemClock.elapsedRealtime()<until){main{ok=condition()};if(ok)return;SystemClock.sleep(50)};error("FULL_XRAY_UI_$label")}
  fun dialog():AlertDialog {val field=EngineImportUi::class.java.getDeclaredField("dialog").apply{isAccessible=true};return field.get(ui) as AlertDialog}
  fun rulePickers(view:View):Int=(if(view.tag?.toString()?.startsWith("import-routing-rules.")==true)1 else 0)+(if(view is ViewGroup)(0 until view.childCount).sumOf{rulePickers(view.getChildAt(it))}else 0)
  try {
   main{host.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)}
   await("COLD_READY"){!host.working()}
   main{ui=EngineImportUi(host);ui!!.show(address);ui!!.state!!.subscriptionAgents=mapOf(address to "Happ")}
   await("ADD_ENABLED"){dialog().getButton(AlertDialog.BUTTON_POSITIVE).isEnabled}
   main{check(dialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick()){"FULL_XRAY_UI_ADD_NOT_CLICKED"}}
   await("RULES_DIALOG"){ui!!.state?.phase=="routing-choice"}
   await("RULES_RENDERED"){tagged("import-routing-rules.subscription-0")!=null}
   val state=checkNotNull(ui!!.state);val profiles=state.routingRequired
   check(profiles.isNotEmpty()&&profiles.all{XrayFullProfile.contains(it.configuration)}){"FULL_XRAY_UI_PROFILE_EXPECTED"}
   main{check(rulePickers(dialog().window!!.decorView)==1){"FULL_XRAY_UI_NOT_ONE_PICKER count=${rulePickers(dialog().window!!.decorView)}"};check(state.routingChoices.values.toSet()==setOf("server"));checkNotNull(tagged("import-routing-rules.subscription-0")).performClick()}
   await("TWO_CHOICES"){tagged("dropdown-option-0")!=null&&tagged("dropdown-option-1")!=null}
   main{check(tagged("dropdown-option-2")==null);checkNotNull(tagged("dropdown-option-1")).performClick()}
   main{check(profiles.all{state.routingChoices[it.id]=="mcrf"}){"FULL_XRAY_UI_GROUP_CHOICE"};dialog().getButton(AlertDialog.BUTTON_NEGATIVE).performClick()}
   check(ProfileStore.historySnapshot(context)==before){"FULL_XRAY_UI_CATALOGUE_MUTATED"}
   return "FULL_XRAY_IMPORT_UI_PASS profiles=${profiles.size} subscriptionPickers=1 choices=2 defaultAllRules=true mcrfAppliedToAll=true cancelledBeforeWrite=true"
  }finally{main{ui?.let{runCatching{dialog().getButton(AlertDialog.BUTTON_NEGATIVE).performClick()}};host.finish()}}
 }
}
