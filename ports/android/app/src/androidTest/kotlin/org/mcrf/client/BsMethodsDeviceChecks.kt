package org.mcrf.client

import android.app.Instrumentation
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import android.view.inspector.WindowInspector
import android.widget.CheckBox
import java.io.File

internal object BsMethodsDeviceChecks {
    fun run(test:Instrumentation):String {
        val context=test.targetContext;val prefs=context.getSharedPreferences("MainActivity",0)
        val saved=prefs.all.toMap()
        check(HomeUiTheme.editMode(prefs,HomeUiTheme.Mode.AMOLED).putBoolean(ConnectionAppearance.SERVER_ORBIT,true)
            .putString(UsageFeatures.KEY,UsageFeatures.encode(UsageFeatures.all)).putBoolean(ConnectionAppearance.MERGED,true)
            .putBoolean("primaryOnboardingDeclined",true).putBoolean(ExperienceFirstLaunch.PENDING,false)
            .putString(ExperienceModeStore.KEY,ExperienceMode.EXPERT.id)
            .putBoolean(EdgePanelAppearance.PINNED,true).putBoolean(EdgePanelAppearance.HIDDEN,false)
            .putBoolean(EdgePanelAppearance.HOME_CONTROLS,false).putInt(EdgePanelAppearance.WIDTH,48).commit())
        var host:MainActivity?=null
        try {
            host=test.startActivitySync(android.content.Intent(context,MainActivity::class.java).putExtra("test_no_prompts",true)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            return run(test,host)
        } finally {
            test.runOnMainSync {host?.finish()}
            val editor=prefs.edit().clear()
            saved.forEach {(key,value)->when(value){is String->editor.putString(key,value);is Boolean->editor.putBoolean(key,value);is Int->editor.putInt(key,value);is Long->editor.putLong(key,value);is Float->editor.putFloat(key,value);is Set<*>->editor.putStringSet(key,value.filterIsInstance<String>().toSet())}}
            check(editor.commit())
        }
    }
    fun run(test:Instrumentation,host:MainActivity):String {
        val context=test.targetContext
        val prefs=host.prefs;val savedPrefs=prefs.all.toMap()
        val store=ProfileStore(context,"connections.enc");val original=store.read()
        fun main(action:()->Unit){var error:Throwable?=null;test.runOnMainSync {try{action()}catch(e:Throwable){error=e}};error?.let {throw it};test.waitForIdleSync()}
        fun tagged(tag:String)=WindowInspector.getGlobalWindowViews().asReversed().firstNotNullOfOrNull {it.findViewWithTag<View>(tag)}
        fun await(label:String,condition:()->Boolean){val until=SystemClock.elapsedRealtime()+15000;while(SystemClock.elapsedRealtime()<until){var ready=false;main {ready=condition()};if(ready)return;SystemClock.sleep(50)};error("BS_UI_$label")}
        fun capture(name:String){SystemClock.sleep(400);val bitmap=checkNotNull(test.uiAutomation.takeScreenshot());try {File(context.getExternalFilesDir(null),name).outputStream().use {check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))}}finally{bitmap.recycle()}}
        val source="socks://127.0.0.77:1080#UI%20BS%20white";val id=ServerImport.read(source).single().id
        try {
            await("READY"){!host.working()}
            main {
                check(HomeUiTheme.editMode(prefs,HomeUiTheme.Mode.AMOLED).putBoolean(ConnectionAppearance.SERVER_ORBIT,true)
                    .putBoolean(EdgePanelAppearance.PINNED,true).putBoolean(EdgePanelAppearance.HIDDEN,false)
                    .putBoolean(EdgePanelAppearance.HOME_CONTROLS,false).putInt(EdgePanelAppearance.WIDTH,48).commit())
                host.catalogue.add(source);host.catalogue.configureBsMethods {BsMethods()}
                check(!McrfVpnService.hasActiveSession()) {"Stop the fixture connection before UI checks"}
                host.select(id)
                host.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
                host.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                host.navigate("Главная")
                host.render()
            }
            await("MARKER"){tagged("server-orbit-marker-$id")!=null}
            main {check(checkNotNull(tagged("server-orbit-marker-$id")).performLongClick())}
            await("LONG_PRESS"){tagged("orbit-server-section")!=null}
            main {
                val action=checkNotNull(tagged("orbit-server-section")) as android.widget.Button
                check(action.text.isEmpty()&&action.height==host.dp(48)&&action.width>=host.dp(48)) {"BS action is not a full touch-sized icon"}
                check((action.parent as android.widget.LinearLayout).childCount==5) {"BS icon must share the action row"}
            }
            capture("bs-amoled-long-press.png")
            main {check(checkNotNull(tagged("orbit-server-section")).performClick())}
            await("MOVE"){!host.working()&&host.catalogue.entries().single {it.id==id}.whitelists}
            check(host.catalogue.entries().single {it.id==id}.original==source)
            SystemClock.sleep(2100)
            main {
                check(tagged("edge-auto-bs")==null&&tagged("edge-auto-selection")==null) {"Old sidebar switches remain"}
                check(checkNotNull(tagged("edge-auto-settings")).performClick())
            }
            await("METHODS_POPUP"){tagged("bs-method-protocols")!=null}
            main {
                check(tagged("edge-auto-combined-popup")!=null)
                val selection=checkNotNull(tagged("auto-selection-enabled"))
                val detection=checkNotNull(tagged("bs-methods-enabled"))
                val a=IntArray(2);val b=IntArray(2);selection.getLocationOnScreen(a);detection.getLocationOnScreen(b)
                check(a[1]<b[1]) {"Autoselection must be above BS detection"}
                check((tagged("bs-method-protocols") as CheckBox).isChecked)
                check((tagged("bs-method-manual") as CheckBox).isChecked)
                check(id in host.catalogue.bsMethods().ids)
                check(!(tagged("bs-method-names") as CheckBox).isChecked)
                val bounds=Rect();check(checkNotNull(tagged("bs-methods-settings")).getGlobalVisibleRect(bounds))
                check(bounds.left>=0&&bounds.right<=host.resources.displayMetrics.widthPixels)
            }
            capture("bs-methods-sidebar.png")
            main {
                val root=checkNotNull(tagged("edge-auto-combined-popup")).rootView
                val location=IntArray(2);root.getLocationOnScreen(location)
                val frame=Rect();host.window.decorView.getWindowVisibleDisplayFrame(frame)
                check(kotlin.math.abs(location[1]+root.height/2-frame.centerY())<=host.dp(24)) {"Auto menu is not centered"}
                check(location[1]>=frame.top&&location[1]+root.height<=frame.bottom) {"Auto menu exceeds screen height"}
            }
            test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);test.waitForIdleSync()
            lateinit var dialog:android.app.AlertDialog
            main {dialog=ThemedDialogBuilder(host).setTitle("Автоопределение БС")
                .setView(CompactUi.scroll(host,android.widget.LinearLayout(host).apply {
                    orientation=android.widget.LinearLayout.VERTICAL;setPadding(host.dp(16),0,host.dp(16),0)
                    addView(BsMethodsUi.view(host));addView(BsDetectionSitesUi.view(host))
                },.8f)).setPositiveButton("Готово",null).create();dialog.show()
                dialog.window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)}
            main {BsDetectionSites.keys.forEach {check(dialog.window?.decorView?.findViewWithTag<View>(it)!=null)}}
            SystemClock.sleep(250);capture("bs-methods-settings.png")
            main {dialog.dismiss()}
            main {check(prefs.edit().putBoolean(EdgePanelAppearance.HOME_CONTROLS,true).commit());host.render()}
            await("CONTROL_BLOCK"){tagged("auto-bs-interval")!=null}
            main {check(checkNotNull(tagged("auto-bs-interval")).performClick())}
            await("CONTROL_BLOCK_BS_MENU"){tagged("bs-method-protocols")!=null}
            main {check(tagged("edge-auto-combined-popup")==null)}
            capture("bs-methods-control-block.png")
            test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);test.waitForIdleSync()
            return "BS_METHODS_UI_PASS: BS inline icon/touch/action/stable identity, one Auto sidebar item/no switches, combined order/defaults/bounds, settings/sites, home-control BS interval opens methods; 4 screenshots"
        } catch(error:Throwable) {
            capture("bs-methods-failure.png")
            throw IllegalStateException("${error.message} orbit=${host.orbitEnabled()} selected=${host.selected==id} orbitView=${tagged("server-orbit-inline")!=null} entry=${host.catalogue.entries().any {it.id==id}}")
        } finally {
            store.write(original);host.catalogue.load()
            val editor=prefs.edit().clear()
            savedPrefs.forEach {(key,value)->when(value){is String->editor.putString(key,value);is Boolean->editor.putBoolean(key,value);is Int->editor.putInt(key,value);is Long->editor.putLong(key,value);is Float->editor.putFloat(key,value);is Set<*>->editor.putStringSet(key,value.filterIsInstance<String>().toSet())}}
            check(editor.commit())
        }
    }
}
