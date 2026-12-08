package org.mcrf.client

import android.app.Activity
import android.app.Dialog
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ListView
import android.view.inspector.WindowInspector
import java.io.File
import org.json.JSONObject
import org.json.JSONArray

/** Local layout and navigation acceptance, with the login Activity intercepted before networking. */
internal object VkUpgradeNoticeDeviceChecks {
 fun run(test:Instrumentation):String {
  val context=test.targetContext
  check(BuildConfig.DEBUG&&BuildConfig.ISOLATED_UI_FIXTURE)
  val host=test.startActivitySync(Intent(context,MainActivity::class.java).putExtra("test_no_prompts",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
  val ack="vkExistingCallsUpgrade210Acknowledged";val pending="vkUpgradeScopedLoginPending"
  val oldAck=host.prefs.all[ack];val oldPending=host.prefs.all[pending]
  fun main(action:()->Unit){var fail:Throwable?=null;test.runOnMainSync{try{action()}catch(e:Throwable){fail=e}};fail?.let{throw it};test.waitForIdleSync()}
  val monitor=test.addMonitor(VkRelayLoginActivity::class.java.name,Instrumentation.ActivityResult(Activity.RESULT_CANCELED,null),true)
  var dialog:Dialog?=null
  val catalogueStore=ProfileStore(context,"connections.enc");val savedCatalogue=catalogueStore.read()
  fun listIn(view:View):ListView? {
   if(view is ListView)return view
   if(view is ViewGroup)repeat(view.childCount){listIn(view.getChildAt(it))?.let {found->return found}}
   return null
  }
  fun taggedId(id:Int):View?=WindowInspector.getGlobalWindowViews().asReversed().firstNotNullOfOrNull {
   if(id==android.R.id.list)listIn(it)else it.findViewById<View>(id)
  }
  fun awaitView(id:Int):View {
   val until=SystemClock.elapsedRealtime()+5000
   while(SystemClock.elapsedRealtime()<until){var found:View?=null;main{found=taggedId(id)};if(found!=null)return found!!;SystemClock.sleep(40)}
   error("VK_SCOPE_VIEW_$id")
  }
  try {
   val ready=SystemClock.elapsedRealtime()+15000
   while(SystemClock.elapsedRealtime()<ready){var ok=false;main{ok=!host.working()};if(ok)break;SystemClock.sleep(40)}
   val source=JSONObject().put("type","qwdtt").put("name","Local UI fixture").put("server","192.0.2.1")
    .put("server_port",56000).put("password","fixture-password").put("hashes",JSONArray().put("A".repeat(43)))
   val entry=SwgProfile.fromJson("local-ui-fixture",source)
   ProfileStore.withoutHistory {host.catalogue.add(SwgProfile.share(source))}
   val expectedCatalogue=catalogueStore.read()
   lateinit var parent:LinearLayout
   fun show(width:Int) {main{
    host.prefs.edit().putBoolean(ack,false).apply()
    dialog?.dismiss()
    parent=LinearLayout(host).apply {orientation=LinearLayout.VERTICAL}
    VkUpgradeNotice.add(host,parent){listOf(entry)}
    check(parent.childCount==1){"VK_NOTICE_MISSING"}
    dialog=Dialog(host).apply {setContentView(parent);show();window!!.setLayout(host.dp(width),ViewGroup.LayoutParams.WRAP_CONTENT)}
    host.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
   };SystemClock.sleep(160);test.waitForIdleSync()}
   for(width in listOf(280,360)) {
    show(width)
    main {
     val row=parent.findViewWithTag<LinearLayout>("vk-upgrade-actions")
     check(row.childCount==3&&row.orientation==LinearLayout.HORIZONTAL)
     check((0..2).map {(row.getChildAt(it) as Button).text.toString()}==listOf("Vk Teams","Войти","Игнор"))
     for(index in 0..2){val b=row.getChildAt(index) as Button
      check(b.width>0&&b.height>=host.dp(48)&&b.right<=row.width){"VK_ACTION_BOUNDS_$width"}
      check(b.layout!=null&&(0 until b.layout.lineCount).none {b.layout.getEllipsisCount(it)>0}){"VK_ACTION_TRUNCATED_$width"}
     }
     check(row.height<=host.dp(72)){"VK_ACTION_ROW_HEIGHT_$width"}
    }
    test.uiAutomation.takeScreenshot()?.let {image->try {File(context.getExternalFilesDir(null),"vk-upgrade-$width.png").outputStream().use {image.compress(Bitmap.CompressFormat.PNG,100,it)}}finally{image.recycle()}}
   }
   show(280)
   main {(parent.findViewWithTag<LinearLayout>("vk-upgrade-actions").getChildAt(0) as Button).performClick()}
   val scope=awaitView(android.R.id.list) as ListView
   main {
    check(scope.adapter.count==3)
    check((0..2).map {scope.adapter.getItem(it).toString()}==listOf("Все подходящие QWDTT / WDTT / CSQTT","Текущее подключение","Выбрать подключения…"))
    scope.performItemClick(null,2,2)
   }
   val choices=awaitView(android.R.id.list) as ListView
   main {check(choices.adapter.count>=1);check(!(taggedId(android.R.id.button1) as Button).isEnabled)}
   main {(taggedId(android.R.id.button2) as Button).performClick()}
   check(catalogueStore.read()==expectedCatalogue){"VK_SCOPE_CANCEL_CHANGED_CATALOGUE"}
   main {host.prefs.edit().putBoolean(pending,true).apply();VkUpgradeNotice.loginReturned(host,true)}
   val callsScope=awaitView(android.R.id.list) as ListView
   main {check(callsScope.adapter.count==3);(taggedId(android.R.id.button2) as Button).performClick()}
   check(catalogueStore.read()==expectedCatalogue){"VK_LOGIN_SCOPE_CANCEL_CHANGED_CATALOGUE"}
   main {(parent.findViewWithTag<LinearLayout>("vk-upgrade-actions").getChildAt(1) as Button).performClick()}
   val until=SystemClock.elapsedRealtime()+3000
   while(SystemClock.elapsedRealtime()<until&&monitor.hits==0)SystemClock.sleep(40)
   check(monitor.hits==1){"VK_LOGIN_NOT_DIRECT"}
   main {check(!host.prefs.getBoolean(ack,false)){"VK_LOGIN_CANCEL_ACKNOWLEDGED"}}
   main {VkUpgradeNotice.startScopedLogin(host,retryCallLogin=true)}
   val settingsUntil=SystemClock.elapsedRealtime()+3000
   while(SystemClock.elapsedRealtime()<settingsUntil&&monitor.hits<2)SystemClock.sleep(40)
   check(monitor.hits==2){"VK_SETTINGS_LOGIN_NOT_DIRECT"}
   main {host.prefs.edit().putBoolean(pending,true).apply();VkUpgradeNotice.loginReturned(host,true)}
   val settingsScope=awaitView(android.R.id.list) as ListView
   main {check(settingsScope.adapter.count==3);(taggedId(android.R.id.button2) as Button).performClick()}
   check(catalogueStore.read()==expectedCatalogue){"VK_SETTINGS_SCOPE_CANCEL_CHANGED_CATALOGUE"}
   show(280)
   main {(parent.findViewWithTag<LinearLayout>("vk-upgrade-actions").getChildAt(2) as Button).performClick();check(host.prefs.getBoolean(ack,false))}
   return "VK_UPGRADE_UI_PASS compactWidths=280,360 oneRow=3 directLogin=true settingsLoginScope=true cancelDoesNotAcknowledge=true ignore=true teamsAndCallsScope=all,current,choose cancelCatalogueUnchanged=true providerRequests=0"
  }finally{
   test.removeMonitor(monitor)
   ProfileStore.withoutHistory {catalogueStore.write(savedCatalogue)}
   main {dialog?.dismiss();val editor=host.prefs.edit();if(oldAck is Boolean)editor.putBoolean(ack,oldAck)else editor.remove(ack);if(oldPending is Boolean)editor.putBoolean(pending,oldPending)else editor.remove(pending);check(editor.commit());host.finish()}
  }
 }
}
