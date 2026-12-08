package org.mcrf.client

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import java.util.concurrent.atomic.AtomicReference

/** Real settings, sidebar and relaunch path; one owned subscription for the isolated presentation check. */
open class EdgePanelVisibilityInstrumentation:Instrumentation() {
    private var allowPhone=false
    override fun onCreate(arguments:Bundle?){super.onCreate(arguments);allowPhone=arguments?.getString("allowPhone")=="true";start()}
    override fun onStart() {
        val report=Bundle();val prefs=targetContext.getSharedPreferences("MainActivity",0)
        val keys=listOf(HomeUiTheme.MODE_KEY,"theme",HomeUiTheme.LEGACY_LAYOUT_KEY,ConnectionAppearance.MERGED,
            EdgePanelAppearance.HIDDEN,EdgePanelAppearance.PINNED,EdgePanelAppearance.CLASSIC_PINNED,
            EdgePanelAppearance.ORBIT_COLLAPSED,ConnectionControlsDock.HIDDEN,UiConstructor.KEY,UsageFeatures.KEY,"edgeShowBs",
            "pingDeadline","expressiveServerGroup",ExperienceModeStore.KEY)
        val before=prefs.all.filterKeys {it in keys}
        var activity:MainActivity?=null
        var subscriptionId:String?=null
        fun main(action:()->Unit){val error=AtomicReference<Throwable?>();runOnMainSync {try{action()}catch(t:Throwable){error.set(t)}};error.get()?.let {throw it};waitForIdleSync()}
        fun dismissStartupPrompt() {
            main {
                fun later(view:View):View? {
                    if(view is android.widget.Button&&view.text.toString()=="Позже")return view
                    if(view is android.view.ViewGroup)repeat(view.childCount){later(view.getChildAt(it))?.let {found->return found}}
                    return null
                }
                android.view.inspector.WindowInspector.getGlobalWindowViews().firstNotNullOfOrNull(::later)?.performClick()
            }
        }
        fun launch():MainActivity {
            val host=startActivitySync(Intent(targetContext,MainActivity::class.java).putExtra("test_no_prompts",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            activity=host
            val deadline=System.nanoTime()+15_000_000_000L
            while(host.working()&&System.nanoTime()<deadline)Thread.sleep(30)
            check(!host.working());return host
        }
        fun settings(host:MainActivity):Switch {
            lateinit var option:Switch
            main {
                host.navigate(ClientSettingsNavigation.APPEARANCE)
                if(host.window.decorView.findViewWithTag<View>("edge-appearance-settings")==null)
                    host.window.decorView.findViewWithTag<View>("appearance-edge-toggle").performClick()
                val panel=host.window.decorView.findViewWithTag<LinearLayout>("edge-appearance-settings")
                option=panel.getChildAt(0) as Switch
                check(option.tag==EdgePanelAppearance.HIDDEN&&option.text=="Скрыть боковой переключатель")
            }
            // Disclosure children must be measured before asking ScrollView to
            // reveal them; a zero-height creation-time rectangle cannot scroll.
            main {option.requestRectangleOnScreen(android.graphics.Rect(0,0,option.width,option.height),true)}
            return option
        }
        fun capture(name:String) {
            repeat(3){Thread.sleep(200);dismissStartupPrompt()};Thread.sleep(300)
            if(name=="settings-hidden")main {
                val option=requireNotNull(activity!!.window.decorView.findViewWithTag<View>(EdgePanelAppearance.HIDDEN))
                option.requestRectangleOnScreen(android.graphics.Rect(0,0,option.width,option.height),true)
                val visible=android.graphics.Rect();check(option.getGlobalVisibleRect(visible)&&visible.height()>=option.height)
            }
            val folder=java.io.File(targetContext.getExternalFilesDir(null),"edge-visibility-test");check(folder.isDirectory||folder.mkdirs())
            val bitmap=requireNotNull(uiAutomation.takeScreenshot())
            java.io.File(folder,"$name.png").outputStream().use {check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it))};bitmap.recycle()
        }
        try {
            check(BuildConfig.DEBUG&&(android.os.Build.MODEL.contains("sdk",true)||allowPhone)&&!McrfVpnService.hasActiveSession())
            check(HomeUiTheme.editMode(prefs,HomeUiTheme.Mode.DARK)
                .putString(ExperienceModeStore.KEY,ExperienceMode.EXPERT.id).commit())
            var host=launch();val option=settings(host)
            main {option.isChecked=true;check(EdgePanelAppearance.hidden(prefs));check(host.window.decorView.findViewWithTag<View>("connection-edge").visibility==View.GONE)}
            capture("settings-hidden")
            main {host.navigate("Главная");check(host.window.decorView.findViewWithTag<View>("connection-edge").visibility==View.GONE)}
            capture("home-hidden")
            main {host.finish()};host=launch()
            main {check(EdgePanelAppearance.hidden(prefs));check(host.window.decorView.findViewWithTag<View>("connection-edge").visibility==View.GONE)}
            val restore=settings(host)
            main {check(restore.isChecked);restore.isChecked=false;check(host.window.decorView.findViewWithTag<View>("connection-edge").visibility==View.VISIBLE)}
            main {host.navigate("Главная");check(host.window.decorView.findViewWithTag<View>("connection-edge").visibility==View.VISIBLE)}
            capture("home-restored")
            fun tagged(tag:String)=checkNotNull(host.window.decorView.findViewWithTag<View>(tag)) {tag}
            fun geometry():List<Int> {
                val page=tagged("screen-${ClientSettingsNavigation.APPEARANCE}")
                val bounds=Rect()
                check(page.getGlobalVisibleRect(bounds))
                return listOf(bounds.left,bounds.right,page.paddingLeft,page.paddingRight)
            }
            fun checkPingMenu(tag:String) {
                main {
                    check(prefs.edit().remove("pingDeadline").commit())
                    val ping=tagged(tag)
                    check(ping.isShown&&ping.performLongClick()) {tag}
                }
                main {
                    val roots=android.view.inspector.WindowInspector.getGlobalWindowViews()
                    val options=(0..4).map {index->roots.firstNotNullOf {
                        it.findViewWithTag<TextView>("dropdown-option-$index")
                    }}
                    check(options.map {it.text.toString()}==listOf("5 сек","7 сек","9 сек","12 сек","Без ограничений"))
                    check(options.withIndex().filter {it.value.isSelected}.map {it.index}==listOf(1))
                    check(options[2].performClick())
                    check(prefs.getString("pingDeadline",null)=="NINE")
                }
            }
            fun checkComparison(tag:String) {
                main {
                    val button=tagged(tag)
                    check(button.isShown&&button.performClick()) {tag}
                    check(tagged("transport-comparison-run").isShown)
                }
                main {
                    check(tagged("transport-comparison-back").performClick())
                    check(host.window.decorView.findViewWithTag<View>("transport-comparison-section")==null)
                }
            }
            if(targetContext.packageName=="org.mcrf.client.onboardingfixture") {
                val url="https://fixture.invalid/material-subscription-presentation"
                val entry=ServerImport.read("socks://127.0.0.1:4591#Fixture-Material").single()
                host.catalogue.importFetched("",mapOf(url to SubscriptionClient.Downloaded(listOf(entry),
                    org.json.JSONObject().put("title","Тестовая подписка"))))
                subscriptionId=host.catalogue.subscriptions().single {it.getString("url")==url}.getString("id")
            }
            for(mode in HomeUiTheme.Mode.entries){
                main {
                    check(HomeUiTheme.editMode(prefs,mode)
                        .remove(EdgePanelAppearance.PINNED).remove(EdgePanelAppearance.CLASSIC_PINNED)
                        .putBoolean(EdgePanelAppearance.HIDDEN,false).putBoolean(EdgePanelAppearance.ORBIT_COLLAPSED,true)
                        .putBoolean(ConnectionControlsDock.HIDDEN,false).putBoolean(ConnectionAppearance.MERGED,false)
                        .putBoolean("edgeShowBs",true).putString(UsageFeatures.KEY,UsageFeatures.encode(UsageFeatures.all))
                        .remove(UiConstructor.KEY).commit())
                    host.edgeConnectionState.collapsed=true
                    host.dashboardEdgeCollapsed=true
                    host.applyUserThemeColors()
                    host.navigate(ClientSettingsNavigation.APPEARANCE)
                }
                lateinit var collapsedGeometry:List<Int>
                main {
                    check(!host.isEdgePanelPinned())
                    check(host.contentWidthDp()==host.resources.configuration.screenWidthDp)
                    collapsedGeometry=geometry()
                    if(!mode.expressive)check(collapsedGeometry[2]==collapsedGeometry[3])
                    check(tagged("connection-edge").width==host.dp(28))
                    check(tagged("edge-restore").performClick())
                }
                main {
                    check(tagged("connection-edge").width==host.dp(64))
                    check(geometry()==collapsedGeometry) {"Opening the sidebar changed page geometry in ${mode.key}"}
                    listOf("clipboard","ping","refresh").forEach {check(tagged("edge-action-$it").isShown)}
                    check(tagged("edge-action-clipboard").isLongClickable&&tagged("edge-action-refresh").isLongClickable)
                    check(tagged("edge-action-vk").isShown)
                    check(host.window.decorView.findViewWithTag<View>("edge-open-controls")==null)
                    check(tagged("edge-action-ping").isLongClickable)
                    check(host.window.decorView.findViewWithTag<View>("edge-action-diagnostic-test")==null)
                    check(prefs.edit().putBoolean("edgeShowBs",false).commit())
                    host.refreshEdgeMenu()
                    check(!tagged("edge-whitelists").isShown && tagged("edge-action-vk").isShown)
                    val withoutBs=UsageFeatures.all-UsageFeatures.Feature.WHITELIST
                    check(prefs.edit().putString(UsageFeatures.KEY,UsageFeatures.encode(withoutBs)).commit())
                    host.refreshEdgeMenu()
                    check(!tagged("edge-action-vk").isShown)
                    listOf("clipboard","ping","refresh").forEach {check(tagged("edge-action-$it").isShown)}
                    fun findMode(view:View):ModeSwitch? {
                        if(view is ModeSwitch)return view
                        if(view is android.view.ViewGroup) {
                            for(index in 0 until view.childCount) {
                                findMode(view.getChildAt(index))?.let {return it}
                            }
                        }
                        return null
                    }
                    val modeSwitch=checkNotNull(findMode(tagged("connection-edge")))
                    check(modeSwitch.isShown)
                    check(prefs.edit().putString(UsageFeatures.KEY,UsageFeatures.encode(withoutBs-UsageFeatures.Feature.PROXY)).commit())
                    host.refreshUsageFeaturesUi()
                    check(!modeSwitch.isShown) {"VPN Proxy toggle remained visible in ${mode.key}"}
                    check(prefs.edit().putString(UsageFeatures.KEY,UsageFeatures.encode(withoutBs)).commit())
                    host.refreshUsageFeaturesUi()
                    check(modeSwitch.isShown)
                }
                checkPingMenu("edge-action-ping")
                main {host.navigate(ClientSettingsNavigation.VPN)}
                checkComparison("vpn-transport-comparison")
                main {check(tagged("vpn-transport-comparison").isShown)}
                if(mode.expressive){
                    main {
                        prefs.edit().remove("expressiveServerGroup").commit()
                        host.navigate(ClientSettingsNavigation.SERVERS)
                    }
                    checkPingMenu("expressive-server-ping-status")
                    var hasCompare=false
                    main {hasCompare=host.window.decorView.findViewWithTag<View>("expressive-server-compare")!=null}
                    if(hasCompare)checkComparison("expressive-server-compare")
                    subscriptionId?.let { id ->
                        main {
                            prefs.edit().putString("expressiveServerGroup",id).commit()
                            host.render()
                        }
                        main {
                            val title=tagged("expressive-subscription-title") as TextView
                            check(title.text.toString()=="Тестовая подписка")
                            check(tagged("expressive-server-groups").height>=host.dp(64))
                            check(host.window.decorView.findViewWithTag<View>("expressive-server-primary-actions")==null)
                        }
                    }
                }
                report.putString("menu-${mode.key}","PASS")
            }
            main {
                val editor=checkNotNull(RoutingPage(host,host.routing).edit(null,addTimeout=true))
                try {
                    val direct=checkNotNull(editor.findViewWithTag<Switch>("route-timeout-direct-rest"))
                    check(direct.isChecked)
                    direct.performClick()
                    check(!direct.isChecked)
                    val ruApps=checkNotNull(editor.findViewWithTag<View>("route-timeout-ru-app"))
                    check(ruApps.performClick())
                    val apps=checkNotNull(editor.findViewWithTag<View>("route-apps"))
                    check(apps.contentDescription.toString().endsWith(RoutingDefaults.russianPackages.distinct().size.toString()))
                } finally { editor.dismiss() }
            }
            report.putString("result","PASS: sidebar geometry and visibility without A/B; ping menu and A/B under VPN and proxy in all themes; selected Material subscription has a 64dp header and no toolbar")
            finish(Activity.RESULT_OK,report)
        }catch(t:Throwable){report.putString("failure",t.javaClass.name+": "+t.message);report.putString("location",t.stackTrace.firstOrNull()?.toString());finish(Activity.RESULT_CANCELED,report)}
        finally {
            subscriptionId?.let {activity?.catalogue?.removeSubscription(it)}
            activity?.let {host->main {host.finish()}}
            prefs.edit().apply {
                keys.forEach {key->when(val value=before[key]){
                    is Boolean->putBoolean(key,value)
                    is String->putString(key,value)
                    null->remove(key)
                    else->error("Unsupported sidebar preference: $key")
                }}
            }.commit()
        }
    }
}

private fun <T:View> android.app.Dialog.findViewWithTag(tag:String):T? =
    window?.decorView?.findViewWithTag(tag)

class EdgePanelFixtureInstrumentation : EdgePanelVisibilityInstrumentation()
