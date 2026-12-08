package org.mcrf.client

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/** Reproducible screenshots and preference timings on the isolated emulator fixture. */
class DecemberVisualStandInstrumentation : Instrumentation() {
    private var mode: String? = null
    private var liveArgs:Bundle?=null
    override fun onCreate(arguments:Bundle?) {
        super.onCreate(arguments)
        mode=arguments?.getString("mode")
        liveArgs=arguments
        start()
    }

    override fun onStart() {
        if(mode=="live-classic2") {
            try {
                val result=Classic2LiveUiChecks.run(this,requireNotNull(liveArgs))
                finish(Activity.RESULT_OK,Bundle().apply {putString("result",result)})
            }catch(error:Throwable){finish(Activity.RESULT_CANCELED,Bundle().apply {putString("failure",error.stackTraceToString())})}
            return
        }
        val report=Bundle()
        var result=Activity.RESULT_CANCELED
        val context=targetContext
        var savedCatalogue:String?=null
        try {
            check(context.packageName=="org.mcrf.client.onboardingfixture"&&Build.HARDWARE.contains("ranchu"))
            val prefs=context.getSharedPreferences("MainActivity",0)
            HomeUiTheme.editMode(prefs,HomeUiTheme.Mode.EXPRESSIVE_DARK)
                .putString(ExperienceModeStore.KEY,ExperienceMode.SIMPLE.id)
                .putBoolean("primaryOnboardingDeclined",true)
                .putBoolean(ExperienceFirstLaunch.PENDING,false)
                .putBoolean(ExpressiveWallpaper.ENABLED,true)
                .putBoolean(ExpressiveWallpaper.MATCH_COLORS,true).commit()
            ExpressiveWallpaper.installPreset(context,ExpressiveWallpaper.presets.first())
            val now=java.time.LocalDate.now().dayOfWeek.value
            val profileStore=ConditionProfilesStore(context)
            val profiles=profileStore.load()
            if(profiles.none {it.id=="visual-work"})profileStore.saveIfUnchanged(profiles,profiles+listOf(
                ConditionProfile("visual-work","Работа",ProfileCondition.WIFI,networkTrigger=false,
                    windows=listOf(ProfileTimeWindow(setOf(now),9*60,18*60))),
                ConditionProfile("visual-night","Ночь",ProfileCondition.WIFI,enabled=false,networkTrigger=false,
                    windows=listOf(ProfileTimeWindow((1..7).toSet(),0,7*60)))
            ))
            val activity=startActivitySync(Intent(context,MainActivity::class.java)
                .putExtra("test_no_prompts",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            fun main(action:()->Unit) {
                val failure=AtomicReference<Throwable?>()
                runOnMainSync {runCatching(action).onFailure(failure::set)}
                failure.get()?.let {throw it}
            }
            fun file(name:String)=File(checkNotNull(context.getExternalFilesDir(null)),"dec2-$name.png")
            fun capture(name:String,settle:Long=280L) {
                if(settle>0)SystemClock.sleep(settle)
                val bitmap=checkNotNull(uiAutomation.takeScreenshot())
                try {file(name).outputStream().use {check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))}}
                finally {bitmap.recycle()}
            }
            fun find(tag:String):View?=WindowInspector.getGlobalWindowViews().asReversed().firstNotNullOfOrNull {it.findViewWithTag<View>(tag)}
            fun await(tag:String) {
                repeat(100) {
                    var ready=false
                    main {ready=find(tag)?.isShown==true}
                    if(ready)return
                    SystemClock.sleep(50)
                }
                error("Missing stand view: $tag")
            }
            if (mode == "schedule") {
                val before=profileStore.load()
                val overnight=ConditionProfile("schedule-overnight-test","Ночная смена",ProfileCondition.WIFI,networkTrigger=false,
                    windows=listOf(ProfileTimeWindow(setOf(7),22*60,2*60)))
                val disabled=ConditionProfile("schedule-disabled-test","Выключено",ProfileCondition.WIFI,enabled=false,networkTrigger=false,
                    windows=listOf(ProfileTimeWindow(setOf(1),7*60,8*60)))
                profileStore.saveIfUnchanged(before,listOf(overnight,disabled))
                try {
                    for(theme in HomeUiTheme.Mode.entries) {
                        main {
                            HomeUiTheme.editMode(prefs,theme).commit()
                            activity.applyUserThemeColors()
                            activity.navigate(ClientSettingsNavigation.SCHEDULE)
                        }
                        await("weekly-schedule-day-1")
                        main {check(checkNotNull(find("weekly-schedule-day-1")).performClick())}
                        await("weekly-schedule-edit-${overnight.id}")
                        main {
                            check(checkNotNull(find("weekly-schedule-day-1")).isSelected)
                            check(checkNotNull(find("weekly-schedule-timeline")).contentDescription=="Включённые интервалы: 00:00–02:00")
                            check((find("weekly-schedule-toggle-${disabled.id}") as android.widget.Switch).isChecked.not())
                        }
                        capture("schedule-${theme.key}",120)
                    }
                    main {(checkNotNull(find("weekly-schedule-toggle-${overnight.id}")) as android.widget.Switch).toggle()}
                    val deadline=SystemClock.elapsedRealtime()+5000
                    var reloaded=false
                    while(!reloaded&&SystemClock.elapsedRealtime()<deadline) {
                        main {
                            reloaded=find("weekly-schedule-timeline")?.contentDescription=="Нет включённых интервалов"
                        }
                        if(reloaded)break
                        SystemClock.sleep(50)
                    }
                    check(reloaded&&profileStore.load().single {it.id==overnight.id}.enabled.not())
                    await("weekly-schedule-edit-${overnight.id}")
                    main {
                        check(checkNotNull(find("weekly-schedule-day-1")).isSelected)
                        check(checkNotNull(find("weekly-schedule-timeline")).contentDescription=="Нет включённых интервалов")
                    }
                } finally {
                    profileStore.saveIfUnchanged(profileStore.load(),before)
                    main {activity.finish()}
                }
                report.putString("result","PASS: weekly schedule in every theme, overnight interval and saved switch")
                finish(Activity.RESULT_OK, report)
                return
            }
            if (mode == "routes") {
                await("dashboard-vpn-power")
                for (theme in HomeUiTheme.Mode.entries) {
                    main {
                        HomeUiTheme.editMode(prefs,theme)
                            .putString(ExperienceModeStore.KEY,ExperienceMode.EXPERT.id).commit()
                        activity.applyUserThemeColors()
                        activity.navigate(ClientSettingsNavigation.ROUTES)
                    }
                    await("routing-content")
                    await("rules-heading")
                    main {
                        val timeline=find("routing-content") as LinearLayout
                        val group=checkNotNull(timeline.findViewWithTag<View>("routing-group-binding-card"))
                        val defaults=checkNotNull(timeline.findViewWithTag<View>("routing-default-traffic"))
                        val rules=checkNotNull(timeline.findViewWithTag<View>("rules-heading"))
                        check(timeline.paddingStart == 0 && group.top < defaults.top && defaults.top < rules.top)
                    }
                    capture("route-timeline-${theme.key}",150)
                }
                main {activity.finish()}
                report.putString("result","PASS: route sections without a left rail in all nine theme variants")
                finish(Activity.RESULT_OK, report)
                return
            }
            if (mode != "themes") {
                await("dashboard-vpn-power")
                SystemClock.sleep(650)
                main {activity.navigate(ClientSettingsNavigation.ROOT)}
                await("settings-search");capture("material-headings",700)
                main {
                    val backup=checkNotNull(find("backup-settings"))
                    backup.requestRectangleOnScreen(android.graphics.Rect(0,0,backup.width,backup.height),true)
                }
                capture("simple-settings")
                main {activity.navigate(ClientSettingsNavigation.SCHEDULE)}
                SystemClock.sleep(850)
                await("weekly-schedule")
                main {
                    val weekly=checkNotNull(find("weekly-schedule"))
                    weekly.requestRectangleOnScreen(android.graphics.Rect(0,0,weekly.width,weekly.height),true)
                }
                capture("weekly-schedule")
                main {SmartHelpUi.show(activity)}
                await("help-guard");capture("guard-entry")
                main {checkNotNull(find("help-guard")).performClick()}
                await("guard-section-Маршрутизация")
                capture("guard-report")
                main {check(checkNotNull(find("guard-section-Маршрутизация")).performClick())}
                capture("guard-expanded")
                main {
                    activity.finish()
                }
                val home=startActivitySync(Intent(context,MainActivity::class.java)
                    .putExtra("test_no_prompts",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
                await("dashboard-vpn-power")
                val updateHome=MainActivity::class.java.getDeclaredMethod("updateHomeControl").apply {isAccessible=true}
                fun status(next:String) {
                    main {McrfVpnService.status=next;updateHome.invoke(home)}
                }
                fun captureWave(name:String,elapsed:Long) {
                    val start=ExpressivePowerButton::class.java.getDeclaredField("strokeStart").apply {isAccessible=true}
                    lateinit var shown:ExpressivePowerButton
                    val pin=android.view.ViewTreeObserver.OnPreDrawListener {
                        start.setLong(shown,SystemClock.uptimeMillis()-elapsed)
                        true
                    }
                    main {
                        shown=checkNotNull(find("dashboard-vpn-power")) as ExpressivePowerButton
                        shown.viewTreeObserver.addOnPreDrawListener(pin)
                        shown.invalidate()
                    }
                    try {
                        capture(name,300)
                        val screen=checkNotNull(android.graphics.BitmapFactory.decodeFile(file(name).absolutePath))
                        try {
                            val position=IntArray(2)
                            main {shown.getLocationOnScreen(position)}
                            val left=screen.getPixel(position[0]+shown.width/5,position[1]+shown.height/2)
                            val right=screen.getPixel(position[0]+shown.width*4/5,position[1]+shown.height/2)
                            check(left!=right) {"Uniform Material fill in $name: ${Integer.toHexString(left)}"}
                        }finally {screen.recycle()}
                    }finally {main {shown.viewTreeObserver.removeOnPreDrawListener(pin)}}
                }
                val previousStatus=McrfVpnService.status
                try {
                    SystemClock.sleep(500)
                    status("Подключение…")
                    captureWave("material-connecting",335)
                    status("VPN подключён")
                    SystemClock.sleep(300)
                    status("Остановка движка…")
                    captureWave("material-disconnecting",190)
                } finally {status(previousStatus)}
                main {home.finish()}
            } else main { activity.finish() }

            val demoLinks=listOf(
                "vless://11111111-1111-4111-8111-111111111111@127.0.0.1:443?security=tls#Zulu%20fixture",
                "vless://22222222-2222-4222-8222-222222222222@127.0.0.1:444?security=tls#Alpha%20fixture"
            )
            val catalogueStore=ProfileStore(context,"connections.enc")
            savedCatalogue=catalogueStore.read()
            catalogueStore.write(ConnectionCatalogue("").serialize())
            val catalogue=Connections(context).apply {load()}
            demoLinks.forEach {catalogue.add(it)}
            val alpha=catalogue.entries().single {ServerDisplay.name(it)=="Alpha fixture"}
            val zulu=catalogue.entries().single {ServerDisplay.name(it)=="Zulu fixture"}
            catalogue.recordProbes(mapOf(alpha.id to 90L,zulu.id to 20L))
            HomeUiTheme.editMode(prefs,HomeUiTheme.Mode.AMOLED).putInt("serverSortOrder",1).commit()
            val orbit=startActivitySync(Intent(context,MainActivity::class.java)
                .putExtra("test_no_prompts",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            fun titleMatches(view:View,expected:String):Boolean {
                if(view is TextView&&view.tag=="orbit-server-title"&&view.text.toString()==expected)
                    return (view.text as? android.text.Spanned)?.getSpans(0,2,android.text.style.ForegroundColorSpan::class.java)?.isNotEmpty()==true
                return view is ViewGroup&&(0 until view.childCount).any {titleMatches(view.getChildAt(it),expected)}
            }
            SystemClock.sleep(700)
            main {orbit.navigate(ClientSettingsNavigation.SERVERS)}
            await("server-orbit-inline")
            main {check(titleMatches(checkNotNull(find("server-orbit-inline")),"1. Alpha fixture"))}
            capture("orbit-name")
            main {check(checkNotNull(find("server-sort")).performClick())}
            await("dropdown-option-2")
            main {check(checkNotNull(find("dropdown-option-2")).performClick())}
            await("server-orbit-inline")
            main {check(titleMatches(checkNotNull(find("server-orbit-inline")),"1. Zulu fixture"))}
            capture("orbit-ping")
            main {orbit.finish()}
            listOf(HomeUiTheme.Mode.TERMINAL,HomeUiTheme.Mode.BRUTALIST,HomeUiTheme.Mode.SWISS).forEach {mode->
                HomeUiTheme.editMode(prefs,mode).putString("selected",alpha.id).putBoolean("automatic",false)
                    .putString(ExperienceModeStore.KEY,ExperienceMode.EXPERT.id)
                    .putBoolean(ConnectionAppearance.MERGED,false)
                    .putBoolean(ConnectionAppearance.MERGED_DEFAULT_APPLIED,true)
                    .putBoolean(ConnectionAppearance.MERGED_DEFAULT_210_APPLIED,true)
                    .putString(UsageFeatures.KEY,UsageFeatures.encode(UsageFeatures.firstLaunchDefaults)).commit()
                val themed=startActivitySync(Intent(context,MainActivity::class.java)
                    .putExtra("test_no_prompts",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
                SystemClock.sleep(850)
                main {themed.navigate("Главная")}
                await("concept-connection-action")
                await("concept-server-actions")
                val terminal=mode==HomeUiTheme.Mode.TERMINAL
                await(if(terminal)"terminal-globe" else "concept-server-art")
                capture("theme-"+mode.key+"-home",500)
                main {
                    check(HomeUiTheme.concept==mode.family.concept)
                    check(find("terminal-routing-shortcut")==null)
                    check(find("terminal-globe-ping")==null)
                    check(find("connection-controls-block")==null)
                    checkNotNull(find("concept-server-ping"))
                    themed.navigate(ClientSettingsNavigation.ROUTES)
                }
                await("routing-content")
                capture("theme-"+mode.key,500)
                main {themed.navigate("Главная")}
                await("concept-connection-action")
                main {themed.navigate(ClientSettingsNavigation.WHITELISTS)}
                await("bs-connection-card")
                main {
                    check((find("concept-connection-heading") as TextView).text.toString()=="Подключение БС")
                    themed.navigate("Главная")
                    check((find("concept-connection-heading") as TextView).text.toString()=="Подключение VPN")
                }
                main {themed.finish()}
            }

            LocalProxySettings.read(context)
            val old=mutableListOf<Long>()
            val new=mutableListOf<Long>()
            fun baseline() {
                val snapshot=LocalProxySettings.read(context)
                check(snapshot.auth.length()>0)
                repeat(3) {JSONObject(ProfileStore(context,"preferences.enc").read())}
            }
            fun current() {
                val snapshot=LocalProxySettings.read(context)
                check(snapshot.auth.length()>0&&snapshot.settings.has("localProxy"))
            }
            fun elapsed(work:()->Unit):Long {
                val start=SystemClock.elapsedRealtimeNanos()
                work()
                return (SystemClock.elapsedRealtimeNanos()-start)/1000
            }
            repeat(5) {baseline();current()}
            repeat(24) {
                if(it%2==0){old+=elapsed(::baseline);new+=elapsed(::current)}
                else {new+=elapsed(::current);old+=elapsed(::baseline)}
            }
            report.putString("preferencesReadP50","four=${old.sorted()[old.size/2]}us one=${new.sorted()[new.size/2]}us samples=24")
            report.putString("result","PASS")
            result=Activity.RESULT_OK
        }catch(error:Throwable){report.putString("result",error.stackTraceToString())}
        finally {savedCatalogue?.let {ProfileStore(context,"connections.enc").write(it)}}
        finish(result,report)
    }
}
