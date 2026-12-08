package org.mcrf.client

import android.app.Application
import android.app.Activity
import android.os.Bundle

class McrfApplication : Application() {
    private val anubisWatchListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if(key==null || key==UsageFeatures.KEY || key==AppLaunchGroupsUi.Mode.WITH_VPN.key ||
            key==AppLaunchGroupsUi.Mode.WITHOUT_VPN.key) AnubisLaunchObserver.refreshWatch(this)
    }
    override fun onCreate() {
        super.onCreate()
        if (Application.getProcessName() == "$packageName:openfluxVerification") {
            OpenFluxVerificationWebProfile.ready = try {
                android.webkit.WebView.setDataDirectorySuffix("openflux-verification"); true
            } catch (_: Exception) { false } // Never fall back to VK's WebView profile.
        }
        ClientSettingsRegistry.register()
        if(Application.getProcessName()==packageName) {
            val restoredPreferences = runCatching {AndroidBackup.applyRestoredPreferences(this)}
            val preferences = getSharedPreferences("MainActivity", MODE_PRIVATE)
            VpnOwnerIsolation.migrateDefaultOff(preferences)
            restoredPreferences.onSuccess {NetworkProfilesRuntime.start(this)}
            AnubisModuleInstall.isExistingInstall(this)
            preferences.registerOnSharedPreferenceChangeListener(anubisWatchListener)
            ManagedAppFreezeUi.observe(this)
            LauncherActions.refresh(this)
            AppTypography.configure(this)
            McrfHomeWidget.observePreferences(this)
            registerActivityLifecycleCallbacks(object:ActivityLifecycleCallbacks{
                override fun onActivityCreated(activity:Activity,state:Bundle?){
                    AppTypography.watch(activity.window.decorView)
                }
                override fun onActivityStarted(activity:Activity)=Unit
                override fun onActivityResumed(activity:Activity)=Unit
                override fun onActivityPaused(activity:Activity)=Unit
                override fun onActivityStopped(activity:Activity)=Unit
                override fun onActivitySaveInstanceState(activity:Activity,state:Bundle)=Unit
                override fun onActivityDestroyed(activity:Activity)=Unit
            })
        }
    }
}
