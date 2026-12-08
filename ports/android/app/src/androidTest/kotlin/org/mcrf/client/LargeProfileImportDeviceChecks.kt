package org.mcrf.client

import android.app.AlertDialog
import android.app.Instrumentation
import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.view.inspector.WindowInspector
import org.json.JSONArray
import org.json.JSONObject

/** Real import UI and cancellation, using only private synthetic provider graphs. */
internal object LargeProfileImportDeviceChecks {
 fun run(test:Instrumentation,hold:Boolean):String {
  val app=test.targetContext;check(BuildConfig.DEBUG&&BuildConfig.ISOLATED_UI_FIXTURE)
  val host=test.startActivitySync(Intent(app,MainActivity::class.java).putExtra("test_no_prompts",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
  var ui:EngineImportUi?=null
  fun main(action:()->Unit){var failure:Throwable?=null;test.runOnMainSync{try{action()}catch(e:Throwable){failure=e}};failure?.let{throw it};test.waitForIdleSync()}
  fun await(label:String,predicate:()->Boolean){val until=SystemClock.elapsedRealtime()+20000;while(SystemClock.elapsedRealtime()<until){var ok=false;main{ok=predicate()};if(ok)return;SystemClock.sleep(50)};error("LARGE_IMPORT_UI_$label")}
  fun window():AlertDialog {val field=EngineImportUi::class.java.getDeclaredField("dialog").apply{isAccessible=true};return field.get(ui) as AlertDialog}
  fun entry(name:String,large:Boolean):ServerImport.Server {
   val hosts=JSONObject();if(large)repeat(1000){hosts.put("fixture-$it.${"a".repeat(40)}.owned.invalid","192.0.2.1")}
   return XrayFullProfile.fromJson(JSONObject().put("remarks",name)
    .put("inbounds",JSONArray().put(JSONObject().put("protocol","socks").put("tag","socks")))
    .put("outbounds",JSONArray().put(JSONObject().put("protocol","freedom").put("tag","direct")))
    .put("dns",JSONObject().put("hosts",hosts)))
  }
  val small=entry("Обычный профиль",false);val first=entry("Крупный профиль A",true);val second=entry("Крупный профиль Б",true)
  val address="https://large-profile.owned.invalid/sub"
  fun open(entries:List<ServerImport.Server>){
   val plan=ImportPlan.prepare(address){SubscriptionClient.Downloaded(entries,JSONObject(),"Happ")}
   main{ui=EngineImportUi(host);ui!!.show(address);ui!!.state!!.apply {subscriptionAgents=mapOf(address to "Happ");baseSource=address;basePlan=plan}}
   await("ADD_ENABLED"){window().getButton(AlertDialog.BUTTON_POSITIVE).isEnabled}
   main{window().getButton(AlertDialog.BUTTON_POSITIVE).performClick()}
   await("PROMPT"){ui!!.state?.phase=="large-profile"&&window().getButton(AlertDialog.BUTTON_NEGATIVE).text.toString()=="Пропустить"}
  }
  val before=ProfileStore.historySnapshot(app)
  try {
   main{host.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)}
   await("COLD_READY"){!host.working()}
   open(listOf(small,first,second))
   main{
    check(ui!!.state!!.largeProfile?.id==first.id)
    val add=window().getButton(AlertDialog.BUTTON_POSITIVE);val skip=window().getButton(AlertDialog.BUTTON_NEGATIVE)
    check(add.text.toString()=="Добавить")
    val a=IntArray(2);val b=IntArray(2);add.getLocationOnScreen(a);skip.getLocationOnScreen(b)
    check(kotlin.math.abs((a[1]+add.height/2)-(b[1]+skip.height/2))<=1)
   }
   if(hold){test.sendStatus(0,android.os.Bundle().apply{putString("ui","LARGE_PROFILE_PROMPT_READY")});SystemClock.sleep(12000)}
   main{window().getButton(AlertDialog.BUTTON_NEGATIVE).performClick()}
   await("SECOND_PROMPT"){ui!!.state?.phase=="large-profile"&&ui!!.state?.largeProfile?.id==second.id&&window().getButton(AlertDialog.BUTTON_POSITIVE).isEnabled}
   main{window().getButton(AlertDialog.BUTTON_POSITIVE).performClick()}
   await("RULES"){ui!!.state?.phase=="routing-choice"}
   await("RULES_RENDERED"){WindowInspector.getGlobalWindowViews().any{it.findViewWithTag<View>("import-routing-rules.subscription-0")!=null}}
   main{
    check(ui!!.state!!.routingRequired.map {it.id}==listOf(small.id,second.id))
    check(ui!!.state!!.basePlan!!.entries.size==3)
    window().getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
   }
   check(ProfileStore.historySnapshot(app)==before)
   open(listOf(first))
   main{window().getButton(AlertDialog.BUTTON_NEGATIVE).performClick()}
   await("ALL_SKIPPED"){ui!!.state?.phase=="nothing-selected"&&window().getButton(AlertDialog.BUTTON_POSITIVE).text.toString()=="Готово"}
   main{window().getButton(AlertDialog.BUTTON_POSITIVE).performClick()}
   check(ui!!.state==null&&ProfileStore.historySnapshot(app)==before)
   open(listOf(first));main{window().cancel()}
   check(ui!!.state==null&&ProfileStore.historySnapshot(app)==before)
   return "LARGE_PROFILE_IMPORT_UI_PASS individualAddSkip=true oneRow=true otherProfilesRetained=true allSkipped=true cancelNoWrite=true providerRequests=0"
  }finally{main{ui?.let{if(it.state!=null)runCatching{window().cancel()}};host.finish()}}
 }
}
