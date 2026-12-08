package org.mcrf.client

import android.app.Activity
import android.app.AlertDialog
import android.app.Instrumentation
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/** Destructive choices are exercised only against owned sandbox directories, never live app data/modules. */
class BackupResetInstrumentation:Instrumentation() {
    private var routingUpgradeOnly=false
    override fun onCreate(arguments:Bundle?){
        super.onCreate(arguments)
        routingUpgradeOnly=arguments?.getString("mode")=="routing-upgrade"
        start()
    }
    override fun onStart() {
        val report=Bundle();var result=Activity.RESULT_CANCELED
        if(targetContext.packageName!="org.mcrf.client.onboardingfixture"){finish(result,report);return}
        val notes=mutableListOf<String>()
        val directoryName="backup-reset-${UUID.randomUUID()}"
        val directory=File(targetContext.cacheDir,directoryName).apply {check(mkdir())}
        val preferenceNames=mutableSetOf<String>()
        val roots=mutableListOf<File>()
        fun main(block:()->Unit){val failure=AtomicReference<Throwable?>();runOnMainSync {try{block()}catch(t:Throwable){failure.set(t)}};failure.get()?.let {throw it}}
        fun sandbox(name:String):Context {
            val root=File(directory,name).apply {check(mkdir())};roots.add(root)
            val prefix="backup-reset-${UUID.randomUUID()}-"
            return object:ContextWrapper(targetContext) {
                override fun getApplicationContext():Context=this
                override fun getFilesDir()=root
                override fun getNoBackupFilesDir()=File(root,"no-backup").apply {mkdirs()}
                override fun getCacheDir()=File(root,"cache").apply {mkdirs()}
                override fun getSharedPreferences(name:String,mode:Int):android.content.SharedPreferences {
                    val key=prefix+name;preferenceNames.add(key);return targetContext.getSharedPreferences(key,mode)
                }
            }
        }
        fun seed(context:Context):ServerImport.Server {
            val catalogue=ConnectionCatalogue("");catalogue.add("socks://127.0.0.1:18081#reset-sandbox")
            val entry=catalogue.entries().single()
            ProfileStore.withoutHistory {
                ProfileStore(context,"connections.enc").write(catalogue.serialize())
                val routes=RouteRules.defaults();routes.getJSONArray("rules").put(JSONObject().put("id","manual").put("name","Manual fixture").put("text","fixture.invalid").put("mode","addresses").put("target","direct").put("enabled",true))
                ExperienceRouting.ensure(routes)
                ProfileStore(context,"routing.enc").write(routes.toString())
                ProfileStore(context,"preferences.enc").write(JSONObject().put("androidDeploy",JSONObject().put("vk",JSONObject().put("token","fixture-token").put("user","fixture-user").put("expires",0)))
                    .put("clientTun",JSONObject().put("mtu",1500).put("bypassPrivate",true)).toString())
            }
            context.getSharedPreferences("MainActivity",0).edit().putString("theme","dark").putInt("port",18080)
                .putString(BottomNavigationStyle.POSITION,BottomNavigationStyle.TOP).putString(ExperienceModeStore.KEY,ExperienceMode.EXPERT.id).commit()
            return entry
        }
        try {
            check(!targetContext.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked){"Unlock device"}
            if(routingUpgradeOnly) {
                val source=sandbox("legacy-source");seed(source)
                val destination=sandbox("legacy-destination");seed(destination)
                val oldPrefs=source.getSharedPreferences("MainActivity",0)
                check(oldPrefs.edit().putBoolean(VpnOwnerIsolation.KEY,true).commit())
                val oldRouting=ProfileStore(source,"routing.enc")
                oldRouting.write(JSONObject(oldRouting.read()).apply {
                    remove(ExperienceRouting.KEY)
                    put("defaultTarget","direct")
                }.toString())
                val prefs=destination.getSharedPreferences("MainActivity",0)
                VpnOwnerIsolation.migrateDefaultOff(prefs)
                val bytes=AndroidBackup.export(source,charArrayOf())
                try {AndroidBackup.restore(destination,bytes,charArrayOf())}finally {java.util.Arrays.fill(bytes,0)}
                AndroidBackup.applyRestoredPreferences(destination)
                check(!prefs.getBoolean(VpnOwnerIsolation.KEY,true)&&prefs.getInt("port",0)==18080)
                check(!AndroidBackup.applyRestoredPreferences(destination))
                val restored=RoutingStore(destination).apply {load()}.snapshot()
                check(restored.optString("defaultTarget")=="direct"&&
                    restored.getJSONArray("rules").getJSONObject(0).getString("id")=="manual")
                val data=RouteRules.defaults()
                val country=RussianDirectRoutes.countryList(destination)
                RussianDirectRoutes.apply(data,country,fromNotice=false)
                val paths=PresetAssets.resolve(destination,data)
                check(PresetAssets.catalogue(destination)[1].id==PresetRules.IP_CHECKERS)
                check(paths.keys==setOf(PresetRules.IP_CHECKERS)&&File(paths.getValue(PresetRules.IP_CHECKERS)).isFile)
                val base=JSONObject("""{"route":{"rules":[],"final":"proxy"},"outbounds":[{"type":"direct","tag":"direct"},{"type":"socks","tag":"proxy","server":"127.0.0.1","server_port":1080}],"inbounds":[]}""")
                val route=RouteRules.apply(base,data,false,paths).getJSONObject("route").getJSONArray("rules")
                check((0 until route.length()).map(route::getJSONObject).any {
                    it.optString("outbound")=="direct"&&it.optJSONArray("rule_set")?.optString(0)==PresetRules.tag(PresetRules.IP_CHECKERS)
                })
                report.putString("result","PASS legacy backup stays opt-out and keeps manual direct fallback; packaged IP checkers resolve by SHA and compile as direct")
                result=Activity.RESULT_OK
                return
            }
            // The installed fixture's own real settings are only read/validated.
            AndroidBackup.validatePreferences(JSONObject(ProfileStore.historySnapshot(targetContext).getValue("preferences.enc")))
            notes.add("Actual fixture preference schema validates without changing it")
            for(choice in SettingsResetPlan.Choice.entries) {
                val context=sandbox(choice.name);val entry=seed(context)
                val owner=ReceivedServerRouting.owner(context,entry)
                check(ReceivedServerRouting.record(context,owner,JSONObject().put("domains",JSONArray().put("receipt-fixture.invalid")),1))
                val before=ProfileStore.historySnapshot(context)
                BackupDefaults.reset(context,choice)
                val after=ProfileStore.historySnapshot(context)
                AndroidBackup.validatePreferences(JSONObject(after.getValue("preferences.enc")))
                check(!ReceivedServerRouting.record(context,owner,JSONObject(),2)){"Old receipt writer survived scoped reset"}
                val receipts=ReceivedServerRouting.snapshots(context,ConnectionCatalogue(after.getValue("connections.enc")).entries(),emptyList())
                check(receipts.size==if(choice==SettingsResetPlan.Choice.CONNECTION_DATA)0 else 1){"Unrelated reset lost received server rules"}
                if(choice==SettingsResetPlan.Choice.APPEARANCE) {
                    check(before.getValue("routing.enc")==after.getValue("routing.enc"))
                    check(context.getSharedPreferences("MainActivity",0).getInt("port",10808)==18080)
                    check(!context.getSharedPreferences("MainActivity",0).contains("theme"))
                }
                if(choice!=SettingsResetPlan.Choice.CONNECTION_DATA)check(ConnectionCatalogue(after.getValue("connections.enc")).entries().single().id==entry.id)
                val bytes=AndroidBackup.export(context,charArrayOf())
                try {
                    check(BackupCodec.isPortable(bytes));AndroidBackup.prepareRestore(context,bytes,charArrayOf())
                }finally {bytes.fill(0)}
                // Restore/rollback the exact pre-reset values through the real atomic transaction.
                AndroidBackup.applyRestore(context,ChangePreview.prepare(ProfileStore.historySnapshot(context),before))
                AndroidBackup.applyRestoredPreferences(context)
                check(ProfileStore.historySnapshot(context)==before){"Reset rollback did not recover the exact source"}
                notes.add("${choice.name}: scoped reset, data boundary, encrypted receipt, export/prepare/rollback PASS")
            }
            val host=startActivitySync(Intent(targetContext,MainActivity::class.java).putExtra("test_no_prompts",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            val until=SystemClock.elapsedRealtime()+15000
            while(host.working()&&SystemClock.elapsedRealtime()<until)Thread.sleep(50)
            val prefs=host.getSharedPreferences("MainActivity",0);val previous=prefs.all[HomeUiTheme.MODE_KEY]
            val previousExperience=prefs.all[ExperienceModeStore.KEY]
            fun capture(name:String,dialog:AlertDialog?=null) {
                val windows=listOfNotNull(host.window,dialog?.window)
                val flags=windows.map {it.attributes.flags}
                try {
                    main {windows.forEach {it.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)}}
                    waitForIdleSync();Thread.sleep(400)
                    val bitmap=checkNotNull(uiAutomation.takeScreenshot())
                    File(targetContext.getExternalFilesDir(null),"$name.png").outputStream().use {bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)}
                    bitmap.recycle()
                }finally {main {windows.forEachIndexed {index,window->window.setFlags(flags[index],android.view.WindowManager.LayoutParams.FLAG_SECURE)}}}
            }
            var historyLease:AppearanceHistoryRecorderLease?=null
            val recorderDeadline=SystemClock.elapsedRealtime()+8_000
            while(historyLease==null&&SystemClock.elapsedRealtime()<recorderDeadline) {
                main {
                    try { historyLease=AppearanceHistoryRecorderLease.acquire(host) }
                    catch(error:IllegalStateException) {
                        if(error.message!="Appearance history recorder is busy")throw error
                    }
                }
                if(historyLease==null)Thread.sleep(80)
            }
            checkNotNull(historyLease) {"Appearance history recorder did not become idle"}
            try {
                main {prefs.edit().putString(ExperienceModeStore.KEY,ExperienceMode.EXPERT.id).commit()}
                for(theme in HomeUiTheme.Mode.entries) {
                    var dialog:AlertDialog?=null
                    main {
                        prefs.edit().putString(HomeUiTheme.MODE_KEY,theme.key).commit();host.applyUserThemeColors();host.navigate("Настройки")
                    }
                    waitForIdleSync()
                    main {
                        val reset=checkNotNull(host.window.decorView.findViewWithTag<android.view.View>("backup-reset"))
                        val parent=reset.parent as android.view.ViewGroup
                        val share=checkNotNull(parent.findViewWithTag<android.view.View>("config-share"))
                        check(share.width>0&&kotlin.math.abs(reset.width-share.width)<=1&&share.right<=reset.left){
                            "Share and Reset do not occupy the same action row"
                        }
                        check(host.window.decorView.findViewWithTag<android.view.View>("version-history")==null)
                        reset.requestRectangleOnScreen(android.graphics.Rect(0,0,reset.width,reset.height),true)
                    }
                    waitForIdleSync()
                    if(theme in setOf(HomeUiTheme.Mode.DARK,HomeUiTheme.Mode.LIGHT))capture("backup-card-${theme.key}")
                    main {BackupUi(host){dialog=it}.resetDefaults()}
                    waitForIdleSync()
                    if(theme in setOf(HomeUiTheme.Mode.DARK,HomeUiTheme.Mode.LIGHT))capture("backup-reset-menu-${theme.key}",dialog)
                    main {
                        val menu=checkNotNull(dialog);val decor=menu.window!!.decorView
                        SettingsResetPlan.Choice.entries.forEach {choice->
                            check(decor.findViewWithTag<android.view.View>("reset-option-${choice.name}")!=null)
                            check(decor.findViewWithTag<android.view.View>("reset-option-info-${choice.name}")!=null)
                        }
                        decor.findViewWithTag<android.view.View>("reset-option-info-NETWORK").performClick()
                        val info=checkNotNull(dialog);check(info!==menu)
                        val explanation=info.findViewById<android.widget.TextView>(android.R.id.message).text.toString()
                        check(explanation.contains("Сохранятся")&&explanation.contains("полученные серверные правила"))
                        info.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
                        decor.findViewWithTag<android.view.View>("reset-option-ALL_WITH_ENGINES").performClick()
                    }
                    waitForIdleSync()
                    main {
                        val confirmation=checkNotNull(dialog)
                        val message=confirmation.findViewById<android.widget.TextView>(android.R.id.message).text.toString()
                        check(message.contains("Подключения")||message.contains("подключений"))
                        EngineStorage.allRemovalKinds(host).forEach {check(message.contains(EngineStorage.removalPackageId(it)))}
                        confirmation.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
                    }
                    notes.add("${theme.key}: six reset choices, concrete engine list and cancel without uninstall PASS")
                }
            }finally {main {
                prefs.edit().apply {
                    if(previous is String)putString(HomeUiTheme.MODE_KEY,previous)else remove(HomeUiTheme.MODE_KEY)
                    if(previousExperience is String)putString(ExperienceModeStore.KEY,previousExperience)else remove(ExperienceModeStore.KEY)
                }.commit()
                host.applyUserThemeColors();historyLease?.expectRestored(prefs.all);historyLease?.close()
            }}
            report.putString("result",notes.joinToString("\n"));result=Activity.RESULT_OK
        }catch(error:Throwable){val out=java.io.StringWriter();error.printStackTrace(java.io.PrintWriter(out));report.putString("failure",out.toString())}
        finally {
            // Detach only recorders created for these exact sandbox roots before deleting them.
            waitForIdleSync()
            val field=ChangeHistoryRecorder::class.java.getDeclaredField("recorders").apply {isAccessible=true}
            @Suppress("UNCHECKED_CAST") val registry=field.get(null) as java.util.concurrent.ConcurrentHashMap<String,Any>
            for(root in roots)registry.remove(root.absolutePath)?.let {recorder->
                val type=recorder.javaClass
                val prefs=type.getDeclaredField("preferences").apply {isAccessible=true}.get(recorder) as android.content.SharedPreferences
                prefs.unregisterOnSharedPreferenceChangeListener(recorder as android.content.SharedPreferences.OnSharedPreferenceChangeListener)
                val worker=type.getDeclaredField("worker").apply {isAccessible=true}.get(recorder) as java.util.concurrent.ExecutorService
                worker.shutdown();check(worker.awaitTermination(10,java.util.concurrent.TimeUnit.SECONDS))
            }
            preferenceNames.forEach(targetContext::deleteSharedPreferences)
            check(directory.canonicalFile==File(targetContext.cacheDir.canonicalFile,directoryName))
            val paths=java.nio.file.Files.walk(directory.toPath())
            try {
                paths.sorted(java.util.Comparator.reverseOrder()).forEach(java.nio.file.Files::delete)
            }finally {paths.close()}
            finish(result,report)
        }
    }
}
