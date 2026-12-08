package org.mcrf.client

import android.app.Instrumentation

/** Metadata-only check against the actual saved session; never prints or replaces cookies. */
internal object VkBrowserSessionDeviceChecks {
 fun run(test:Instrumentation):String {
  val app=test.targetContext;check(BuildConfig.DEBUG&&BuildConfig.ISOLATED_UI_FIXTURE)
  check(!McrfVpnService.hasActiveSession()&&!McrfVpnService.cleanupPending())
  val store=AndroidDeployStore(app);val account=VkRelayAccount(store)
  val before=store.get("vk");val settings=store.get("vkSettings").toString()
  val consent=store.get(AndroidDeployBackupSettings.VK_CALL_CONSENT).toString()
  val proof=checkNotNull(account.browserSessionProof()) {"BROWSER_SESSION_RECONFIRM_NEEDED"}
  var snapshot:VkBrowserSessionBinding.Snapshot?=null
  test.runOnMainSync {snapshot=VkBrowserSessionBinding.capture()}
  check(snapshot?.proof==proof){"BROWSER_SESSION_COOKIE_BINDING"}
  check(account.browserSessionAllowed())
  val expires=account.browserSessionExpires()
  try {
   store.update("vk"){it.put("expires",1)}
   check(account.status()==VkRelayAccount.Status.LINKED)
   check(account.callSessionOwner()==before.optString("user")&&account.browserSessionAllowed())
   check(runCatching {account.runtimeToken()}.isFailure){"EXPIRED_API_TOKEN_ACCEPTED"}
   check(store.get("vkSettings").toString()==settings&&store.get(AndroidDeployBackupSettings.VK_CALL_CONSENT).toString()==consent)
  }finally{
   store.update("vk"){current->check(current.optString("token")==before.optString("token")&&current.optString("user")==before.optString("user"));current.put("expires",before.getLong("expires"))}
  }
  val days=if(expires==0L)-1L else (expires-System.currentTimeMillis())/86400000
  return "VK_BROWSER_SESSION_PASS cookieBinding=true expiredApiStillLinked=true expiredApiRejected=true grantsUnchanged=true cookieRemainingDays=$days expiresKnown=${expires>0} restored=true"
 }
}
