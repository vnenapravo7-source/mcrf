package org.mcrf.client

import android.app.Instrumentation
import android.content.Intent
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.webkit.WebView

/** One user-authorized duration upgrade using the existing VK browser session. Never enters credentials. */
internal object VkLongAccessDeviceChecks {
 fun run(test:Instrumentation):String {
  val app=test.targetContext;check(BuildConfig.DEBUG&&BuildConfig.ISOLATED_UI_FIXTURE)
  val store=AndroidDeployStore(app)
  val before=store.get("vk");check(before.optString("token").isNotEmpty())
  val settings=store.get("vkSettings").toString();val consent=store.get(AndroidDeployBackupSettings.VK_CALL_CONSENT).toString()
  val activity=test.startActivitySync(Intent(app,VkRelayLoginActivity::class.java)
   .putExtra(VkRelayLoginActivity.SCOPED_EXISTING_CALLS,true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as VkRelayLoginActivity
  test.runOnMainSync {activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)}
  // The native confirmation starts OAuth even when the browser already has an account.
  test.runOnMainSync {
   check(activity.window.decorView.findViewWithTag<android.view.View>("vk-login-link")?.performClick()==true)
  }
  val information=test.uiAutomation.serviceInfo
  information.flags=information.flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
  test.uiAutomation.serviceInfo=information
  val webField=VkRelayLoginActivity::class.java.getDeclaredField("web").apply {isAccessible=true}
  val startedField=VkRelayLoginActivity::class.java.getDeclaredField("oauthStarted").apply {isAccessible=true}
  val durationField=VkRelayLoginActivity::class.java.getDeclaredField("longLivedLogin").apply {isAccessible=true}
  fun editable(node:AccessibilityNodeInfo):Boolean {
   if(node.isEditable||node.className?.toString()?.endsWith("EditText")==true)return true
   for(index in 0 until node.childCount)node.getChild(index)?.let {if(editable(it))return true}
   return false
  }
  var granted=false;var host="";var page="";var clickedPage="";var fallback=false;var needsCredentials=false
  val seen=linkedSetOf<String>();val until=SystemClock.elapsedRealtime()+90000
  while(!activity.isFinishing&&!activity.isDestroyed&&SystemClock.elapsedRealtime()<until){
   var mayAllow=false
   test.runOnMainSync {
    val url=(webField.get(activity) as WebView).url.orEmpty()
    page=url;fallback=!durationField.getBoolean(activity)
    val parsed=android.net.Uri.parse(url);host=parsed.host.orEmpty()
    mayAllow=host in setOf("oauth.vk.com","oauth.vk.ru")&&parsed.path=="/authorize"&&
     parsed.getQueryParameter("client_id")=="6287487"&&parsed.getQueryParameter("response_type")=="token"&&
     parsed.getQueryParameter("scope")?.split(',')?.toSet() in setOf(setOf("messages","offline"),setOf("messages"))
    mayAllow=mayAllow||host in setOf("id.vk.com","id.vk.ru")&&startedField.getBoolean(activity)
   }
   if(mayAllow){
    val root=test.uiAutomation.rootInActiveWindow
    if(root?.packageName?.toString()==app.packageName){
     needsCredentials=editable(root)
     for(text in listOf("Разрешить","Allow","Продолжить","Continue")){
      val node=root.findAccessibilityNodeInfosByText(text).firstOrNull {it.text?.toString()==text||it.contentDescription?.toString()==text||
       text=="Продолжить"&&it.text?.toString()?.startsWith("Продолжить как ")==true||text=="Continue"&&it.text?.toString()?.startsWith("Continue as ")==true}
      if(node!=null)seen+=text
      var button=node;var depth=0
      while(button!=null&&!button.isClickable&&depth++<3)button=button.parent
      if(!needsCredentials&&page!=clickedPage&&button?.isClickable==true){granted=button.performAction(AccessibilityNodeInfo.ACTION_CLICK)||granted;clickedPage=page;break}
     }
    }
   }
   SystemClock.sleep(200)
  }
  val completed=activity.isFinishing||activity.isDestroyed
  if(!completed)test.runOnMainSync {activity.finish()}
  val after=store.get("vk")
  check(after.optString("user")==before.optString("user")){"VK_DURATION_ACCOUNT_CHANGED"}
  check(store.get("vkSettings").toString()==settings&&store.get(AndroidDeployBackupSettings.VK_CALL_CONSENT).toString()==consent){"VK_DURATION_CHANGED_PROFILE_GRANTS"}
  val expires=after.optLong("expires");val remaining=if(expires==Long.MAX_VALUE)Long.MAX_VALUE else (expires-System.currentTimeMillis())/1000
  return "VK_DURATION_LIVE completed=$completed authorizationButtonClicked=$granted tokenChanged=${after.optString("token")!=before.optString("token")} nonExpiring=${expires==Long.MAX_VALUE} remainingSeconds=$remaining profileGrantsUnchanged=true lastHost=$host ordinaryFallback=$fallback credentialInput=$needsCredentials knownButtons=${seen.joinToString(",")}"
 }
}
