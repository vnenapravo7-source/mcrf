package org.mcrf.client

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle

/** Local booleans only. Never accesses another package, exports a profile/token,
 * reads or copies cookies, starts VPN, creates a call or launches login. */
class IsolatedBsLivePreflightInstrumentation:Instrumentation() {
    override fun onCreate(arguments:Bundle?){super.onCreate(arguments);start()}
    override fun onStart() {
        val report=Bundle();var code=Activity.RESULT_CANCELED
        try {
            val app=targetContext
            check(BuildConfig.DEBUG&&BuildConfig.ISOLATED_UI_FIXTURE&&app.packageName=="org.mcrf.client.onboardingfixture")
            check(!McrfVpnService.hasActiveSession())
            val account=VkRelayAccount(AndroidDeployStore(app))
            val entries=Connections(app).apply {load()}.entries()
            val selected=app.getSharedPreferences("MainActivity",0).getString("selected",null)
            val authorized=entries.singleOrNull {it.id==selected}?.carrier?.let {
                Csqtt25Profile.isProfile(it)&&account.joinsExistingCall(it)
            }==true
            report.putString("vkStatus",account.status().name)
            report.putBoolean("selectedAuthorizedCarrier",authorized)
            report.putString("result",if(account.callSessionOwner()!=null&&authorized)"ISOLATED_VK_READY"else"ISOLATED_VK_SETUP_REQUIRED")
            code=Activity.RESULT_OK
        }catch(error:Throwable){report.putString("result","ISOLATED_PREFLIGHT_FAILED");report.putString("failureType",error.javaClass.simpleName)}
        finish(code,report)
    }
}
