package org.mcrf.client

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.util.UUID
import java.util.function.Consumer

/** Actual private preferences and kernel gate in a disposable target UID.
 * Directly injects handler inputs, NOT real Android results/process death.
 * No package installation, provider calls, module hashing, VPN or UI launch. */
object Post55EngineConsentDeviceChecks {
    @JvmStatic fun disabledModuleReceipt(base: Context, temporary: File) {
        check(base.packageName == "org.mcrf.client.onboardingfixture")
        check(temporary.canonicalFile.parentFile == base.cacheDir.canonicalFile && temporary.mkdir())
        val kind = "sing-box"
        val manager = base.packageManager
        val info = manager.getApplicationInfo(EngineModules.packageName(kind), android.content.pm.PackageManager.MATCH_DISABLED_COMPONENTS)
        check(!info.enabled) { "This fixture requires an installed, disabled sing-box module" }
        val apk = File(info.sourceDir)
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        apk.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val bytes = input.read(buffer)
                if (bytes < 0) break
                digest.update(buffer, 0, bytes)
            }
        }
        val hash = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        val expected = EnginePackage("x86_64", "fixture", java.net.URI("https://github.com/"), apk.length(), hash, kind)
        val isolated = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir() = temporary
        }
        val lease = checkNotNull(EngineUpdateGate.beginMutation(isolated, "engine_import", "apk", kind, expected.sha256, expected.bytes))
        try {
            val request = lease.pending.requestCode
            check(!EnginePackages.installed(isolated, expected))
            check(!EnginePackages.exactInstalledReceipt(isolated, expected.copy(sha256="0".repeat(64))))
            check(EnginePackages.exactInstalledReceipt(isolated, expected))
            check(!EngineUpdates.recoverImportedApk(isolated, request + 1, expected))
            check(!EngineUpdates.recoverImportedApk(isolated, request, expected.copy(sha256 = "0".repeat(64))))
            check(EngineUpdateGate.pending(isolated)?.token == lease.pending.token)
            check(EngineUpdates.recoverImportedApk(isolated, request, expected))
            check(EngineUpdateGate.pending(isolated) == null)
            checkNotNull(EngineUpdateGate.acquireUsage(isolated)).close()
        } finally {
            EngineUpdateGate.complete(isolated, lease.pending.token) { true }
            lease.close()
        }
    }

    @JvmStatic fun installerRejection(base: Context, temporary: File) {
        check(base.packageName == "org.mcrf.client.onboardingfixture")
        check(temporary.canonicalFile.parentFile == base.cacheDir.canonicalFile && temporary.mkdir())
        val preferencePrefix = "mcrf-installer-rejection-${UUID.randomUUID()}"
        val names = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val isolated = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getCacheDir() = temporary
            override fun getFilesDir() = temporary
            override fun getNoBackupFilesDir() = temporary
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                val isolatedName = "$preferencePrefix-$name"
                names.add(isolatedName)
                return base.getSharedPreferences(isolatedName, mode)
            }
        }
        val lease = checkNotNull(EngineUpdateGate.beginMutation(isolated, "engine_import", "apk", "fixture", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", 17))
        try {
            val pending = lease.pending
            val expected = EnginePackage("arm64-v8a", "fixture", java.net.URI("https://example.test/engine.apk"),
                pending.bytes, pending.digest, pending.kind)
            check(!EngineUpdates.recoverImportedApk(isolated, pending.requestCode, expected))
            check(EngineUpdateGate.pending(isolated)?.token == pending.token)
            check(EngineUpdates.applyInstallerResult(isolated, pending.requestCode + 1, Activity.RESULT_FIRST_USER))
            check(EngineUpdateGate.pending(isolated)?.token == pending.token)
            check(!EngineUpdates.applyInstallerResult(isolated, pending.requestCode, Activity.RESULT_OK))
            check(EngineUpdateGate.pending(isolated)?.token == pending.token)

            fun await(test: () -> Boolean) {
                val deadline = android.os.SystemClock.elapsedRealtime() + 5000
                while (!test()) {
                    check(android.os.SystemClock.elapsedRealtime() < deadline)
                    Thread.sleep(50)
                }
            }
            val success = pending.requestCode to Activity.RESULT_OK
            EngineUpdates.installerReturned(isolated, success.first, success.second)
            // A success response cannot release the gate before the verified APK is visible.
            EngineUpdates.installerReturned(isolated, pending.requestCode + 1, Activity.RESULT_CANCELED)
            await { EngineInstallerResults.read(temporary) == listOf(success) }
            check(EngineUpdateGate.pending(isolated)?.token == pending.token)
            EngineUpdates.installerReturned(isolated, pending.requestCode, Activity.RESULT_FIRST_USER)
            await { EngineUpdateGate.pending(isolated) == null && EngineInstallerResults.read(temporary).isEmpty() }
            checkNotNull(EngineUpdateGate.acquireUsage(isolated)).close()
            val retry = checkNotNull(EngineUpdateGate.beginMutation(isolated, "engine_import", "apk", "fixture", "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb", 18))
            try {
                check(retry.pending.requestCode != pending.requestCode)
                EngineUpdates.applyInstallerResult(isolated, pending.requestCode, 42)
                check(EngineUpdateGate.pending(isolated)?.token == retry.pending.token)
                EngineUpdates.applyInstallerResult(isolated, retry.pending.requestCode, 42)
                check(EngineUpdateGate.pending(isolated) == null)
                checkNotNull(EngineUpdateGate.acquireUsage(isolated)).close()
            } finally {
                EngineUpdateGate.complete(isolated, retry.pending.token) { true }
                retry.close()
            }
        } finally {
            EngineUpdateGate.complete(isolated, lease.pending.token) { true }
            lease.close()
            names.forEach(base::deleteSharedPreferences)
        }
    }

    @JvmStatic fun run(base:Context,temporary:File,passed:Consumer<String>) {
        check(base.packageName=="org.mcrf.p3test")
        check(base.packageManager.getPackageInfo(base.packageName,0).longVersionCode>=10056)
        check(Application.getProcessName()==base.applicationInfo.processName)
        check(!RemoteServerOperationGate.busy()&&!EngineUpdates.isBusy()&&!EngineUpdateScripts.mutationPending())
        check("fixture" !in EngineModules.allKinds)
        val live=EngineUpdates::class.java.getDeclaredField("livePreparedToken").apply{isAccessible=true}
        check(live.get(EngineUpdates)==null) {"An existing preparation must not be overwritten by the fixture"}
        check(temporary.canonicalFile.parentFile==base.cacheDir.canonicalFile&&!temporary.exists()&&temporary.mkdir())
        val ownCache=File(temporary,"cache").apply{check(mkdir())}
        val ownNoBackup=File(temporary,"no-backup").apply{check(mkdir())}
        val preferenceName="mcrf-post55-consent-${UUID.randomUUID()}"
        val prefs=base.getSharedPreferences(preferenceName,Context.MODE_PRIVATE)
        var rejectJournalRemoval=false
        val guarded=object:SharedPreferences by prefs {
            override fun edit():SharedPreferences.Editor {
                val editor=prefs.edit();var removesJournal=false
                return object:SharedPreferences.Editor by editor {
                    override fun putString(key:String,value:String?)=apply{editor.putString(key,value)}
                    override fun remove(key:String)=apply{if(key=="consentJournal")removesJournal=true;editor.remove(key)}
                    override fun clear()=apply{removesJournal=true;editor.clear()}
                    // This is a pre-delegate failure, not fsync/power-loss emulation.
                    override fun commit()=if(rejectJournalRemoval&&removesJournal)false else editor.commit()
                }
            }
        }
        val isolated=object:ContextWrapper(base) {
            override fun getApplicationContext():Context=this
            override fun getCacheDir()=ownCache
            override fun getNoBackupFilesDir()=ownNoBackup
            override fun getSharedPreferences(name:String,mode:Int):SharedPreferences {
                check(name=="engine-updates") {"Unexpected preferences access"}
                return guarded
            }
        }
        val recover=EngineUpdates::class.java.getDeclaredMethod("recoverNow",Context::class.java).apply{isAccessible=true}
        fun recover() {
            try{recover.invoke(EngineUpdates,isolated)}catch(error:InvocationTargetException){throw (error.cause?:error)}
        }
        fun verify(ok:Boolean,message:String){check(ok){message};passed.accept(message)}
        fun usable():Boolean {
            val usage=EngineUpdateGate.acquireUsage(isolated)?:return false
            usage.close();return true
        }
        fun withMutation(action:(EngineUpdateGate.Pending)->Unit) {
            check(prefs.edit().clear().putString("phase","CONSENT").commit())
            // Unknown fixture kind makes gateReceipt return false BEFORE package
            // lookup/hash. It cannot be mistaken for a real installed engine.
            val lease=requireNotNull(EngineUpdateGate.beginMutation(isolated,"openflux_update","apk","fixture","a".repeat(64),17))
            try{action(lease.pending)}finally{
                rejectJournalRemoval=false
                try{
                    val pending=EngineUpdateGate.pending(isolated)
                    check(pending==null||pending.token==lease.pending.token)
                    if(pending!=null)check(EngineUpdateGate.complete(isolated,pending.token){true})
                }finally{lease.close()}
            }
        }
        fun journal(pending:EngineUpdateGate.Pending,stage:EngineConsentJournal.Stage) {
            check(prefs.edit().putString("consentJournal",EngineConsentJournal.Entry(pending.token,stage).encode()).commit())
        }
        var oldRequest=0
        try {
            withMutation { pending ->
                oldRequest=pending.requestCode
                val sentinel=File(ownCache,"owned-sentinel.apk").apply{writeBytes(byteArrayOf(1,2,3))}
                check(prefs.edit().putString("installerFile",sentinel.name).commit())
                EngineUpdates.abortPreparedConsent(isolated,pending.token)
                val cancelled=EngineUpdates.cancel(isolated)
                recover()
                verify(!cancelled&&EngineUpdateGate.pending(isolated)?.token==pending.token&&!usable()&&sentinel.readBytes().contentEquals(byteArrayOf(1,2,3)),
                    "Missing journal retains the real private gate and queued bytes despite CONSENT UI phase")
            }
            withMutation { pending ->
                journal(pending,EngineConsentJournal.Stage.LAUNCHING)
                EngineUpdates.abortPreparedConsent(isolated,pending.token)
                verify(!EngineUpdates.cancel(isolated)&&EngineUpdateGate.pending(isolated)?.token==pending.token&&!usable(),
                    "LAUNCHING cannot be aborted by ordinary UI cancellation or a false CONSENT phase")
            }
            withMutation { pending ->
                journal(pending,EngineConsentJournal.Stage.PREPARED)
                val stale=UUID.randomUUID().toString()
                EngineUpdates.abortPreparedConsent(isolated,stale);EngineUpdates.installerLaunchFailed(isolated,stale)
                verify(EngineUpdateGate.pending(isolated)?.token==pending.token&&EngineConsentJournal.parse(prefs.getString("consentJournal",null))?.token==pending.token,
                    "Stale preparation and failed-launch callbacks cannot clear a replacement token")
            }
            withMutation { pending ->
                journal(pending,EngineConsentJournal.Stage.PREPARED)
                check(prefs.edit().putString("phase","INSTALLING").commit())
                EngineUpdates.abortPreparedConsent(isolated,pending.token)
                verify(EngineUpdateGate.pending(isolated)==null&&!prefs.contains("consentJournal")&&usable(),
                    "Exact never-launched evidence releases the kernel gate independently of a misleading UI phase")
            }
            withMutation { pending ->
                journal(pending,EngineConsentJournal.Stage.PREPARED)
                check(prefs.edit().putString("phase","INSTALLING").commit())
                recover() // No live token: models reconstruction, not an actual killed/recreated process.
                verify(EngineUpdateGate.pending(isolated)==null&&!prefs.contains("consentJournal")&&usable(),
                    "Actual recovery handler clears matching PREPARED evidence with no live owner")
            }
            withMutation { pending ->
                journal(pending,EngineConsentJournal.Stage.PREPARED)
                val before=prefs.getString("consentJournal",null)
                rejectJournalRemoval=true
                val failed=try{EngineUpdates.abortPreparedConsent(isolated,pending.token);false}catch(_:IllegalStateException){true}
                rejectJournalRemoval=false
                verify(failed&&EngineUpdateGate.pending(isolated)==null&&prefs.getString("consentJournal",null)==before&&usable(),
                    "Rejected journal cleanup does not retain a released kernel lease or claim journal persistence")
            }
            withMutation { pending ->
                journal(pending,EngineConsentJournal.Stage.LAUNCHING)
                check(oldRequest!=pending.requestCode)
                EngineUpdates.applyInstallerResult(isolated,oldRequest,Activity.RESULT_CANCELED)
                verify(EngineUpdateGate.pending(isolated)?.token==pending.token&&prefs.contains("consentJournal")&&!usable(),
                    "Injected late Android request code cannot cancel a different outstanding installer")
            }
            withMutation { pending ->
                journal(pending,EngineConsentJournal.Stage.LAUNCHING)
                EngineUpdates.applyInstallerResult(isolated,pending.requestCode,Activity.RESULT_CANCELED)
                verify(EngineUpdateGate.pending(isolated)==null&&!prefs.contains("consentJournal")&&usable(),
                    "Injected matching system cancellation clears only its exact journal and mutation")
            }
            withMutation { pending ->
                journal(pending,EngineConsentJournal.Stage.LAUNCHING)
                EngineUpdates.applyInstallerResult(isolated,oldRequest,Activity.RESULT_FIRST_USER)
                verify(EngineUpdateGate.pending(isolated)?.token==pending.token&&!usable(),
                    "A late Android failure cannot clear a different installer")
                EngineUpdates.applyInstallerResult(isolated,pending.requestCode,Activity.RESULT_FIRST_USER)
                verify(EngineUpdateGate.pending(isolated)==null&&!prefs.contains("consentJournal")&&usable(),
                    "A matching Android failure releases the barrier so installation can be retried")
            }
            withMutation { pending ->
                journal(pending,EngineConsentJournal.Stage.LAUNCHING)
                EngineUpdates.applyInstallerResult(isolated,pending.requestCode,Activity.RESULT_OK)
                verify(EngineUpdateGate.pending(isolated)?.token==pending.token&&prefs.contains("consentJournal")&&!usable(),
                    "Injected RESULT_OK without an exact installed APK receipt cannot unblock engine usage")
            }
        } finally {
            rejectJournalRemoval=false
            check(EngineUpdateGate.pending(isolated)==null)
            check(base.deleteSharedPreferences(preferenceName))
        }
    }
}
