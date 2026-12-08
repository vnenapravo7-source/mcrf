package org.mcrf.client

import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.MotionEvent
import android.view.InputDevice
import android.view.inspector.WindowInspector
import android.view.WindowManager
import android.widget.ScrollView
import android.widget.Spinner
import java.io.File
import kotlin.math.abs

/** Render the requested widths on the actual device, confined to the UI fixture. */
internal object EdgePanelWidthDeviceChecks {
    fun run(test:Instrumentation):String {
        val context=test.targetContext
        check(BuildConfig.DEBUG&&BuildConfig.ISOLATED_UI_FIXTURE&&context.packageName=="org.mcrf.client.onboardingfixture")
        val prefs=context.getSharedPreferences("MainActivity",0)
        val saved=prefs.all.toMap()
        var host:MainActivity?=null
        var phase="launch"
        var geometry=""
        fun main(action:()->Unit){var failure:Throwable?=null;test.runOnMainSync {try{action()}catch(t:Throwable){failure=t}};failure?.let {throw it};test.waitForIdleSync()}
        fun await(tag:String):View {
            val until=SystemClock.elapsedRealtime()+8000
            while(SystemClock.elapsedRealtime()<until){
                var found:View?=null
                main {found=WindowInspector.getGlobalWindowViews().asReversed().firstNotNullOfOrNull {it.findViewWithTag<View>(tag)}}
                if(found!=null)return requireNotNull(found)
                SystemClock.sleep(40)
            }
            error("EDGE_MISSING_$tag phase=$phase")
        }
        fun selectedChoice(view:View):View? {
            if(view.tag?.toString()?.startsWith("dropdown-option-")==true&&view.isSelected)return view
            if(view is ViewGroup)repeat(view.childCount){selectedChoice(view.getChildAt(it))?.let {found->return found}}
            return null
        }
        try {
            check(HomeUiTheme.editMode(prefs,HomeUiTheme.Mode.AMOLED)
                .putBoolean("primaryOnboardingDeclined",true).putBoolean(ExperienceFirstLaunch.PENDING,false)
                .putString(ExperienceModeStore.KEY,ExperienceMode.EXPERT.id)
                .putBoolean(EdgePanelAppearance.HOME_CONTROLS,false).putBoolean(EdgePanelAppearance.PINNED,true)
                .putBoolean(EdgePanelAppearance.HIDDEN,false).putBoolean(EdgePanelAppearance.ORBIT_COLLAPSED,false)
                .putBoolean("edgeLeft",false).putString(UsageFeatures.KEY,UsageFeatures.encode(UsageFeatures.all)).commit())
            host=test.startActivitySync(Intent(context,MainActivity::class.java).putExtra("test_no_prompts",true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            val activity=requireNotNull(host)
            main {activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE);activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);activity.navigate("Главная")}
            val readyBy=SystemClock.elapsedRealtime()+15000
            while(SystemClock.elapsedRealtime()<readyBy){var ready=false;main {ready=!activity.working()};if(ready)break;SystemClock.sleep(40)}
            main {check(!activity.working()){"EDGE_LAUNCH_BUSY"}}
            main {
                check(prefs.edit().putInt(EdgePanelAppearance.WIDTH,64).remove(EdgePanelAppearance.SCALE_VERSION).commit())
                check(EdgePanelAppearance.width(prefs)==48){"EDGE_LEGACY_DEFAULT"}
                check(EdgePanelAppearance.pinned(prefs)){"EDGE_LEGACY_PINNED"}
            }
            val measurements=mutableListOf<String>()
            for(width in EdgePanelAppearance.widths){
                phase="settings-$width"
                main {activity.navigate(ClientSettingsNavigation.APPEARANCE)}
                val picker=await("edge-panel-width") as Spinner
                main {
                    check((0 until picker.count).map {picker.adapter.getItem(it).toString()}==EdgePanelAppearance.widths.map(EdgePanelAppearance::scaleLabel))
                    picker.requestRectangleOnScreen(Rect(0,0,picker.width,picker.height),true)
                }
                SystemClock.sleep(120)
                main {check(picker.performClick())}
                phase="width-choice-$width"
                val choice=await("dropdown-option-${EdgePanelAppearance.widths.indexOf(width)}")
                main {
                    check(choice.performClick())
                }
                main {check(EdgePanelAppearance.width(prefs)==width);check(prefs.getInt(EdgePanelAppearance.SCALE_VERSION,0)==1);activity.navigate("Главная")}
                phase="panel-$width"
                SystemClock.sleep(350)
                main {
                    val root=activity.window.decorView
                    val panel=checkNotNull(root.findViewWithTag<EdgeConnectionControls>("connection-edge")){"EDGE_PANEL_$width"}
                    val bounds=Rect();check(panel.getGlobalVisibleRect(bounds))
                    check(abs(bounds.width()-activity.dp(width))<=1){"EDGE_WIDTH_$width actual=${bounds.width()}"}
                    val footer=checkNotNull(root.findViewWithTag<View>("server-orbit-footer")){"EDGE_FOOTER_$width"}
                    val footerBounds=Rect();check(footer.getGlobalVisibleRect(footerBounds))
                    check(footerBounds.right<=bounds.left){"EDGE_FOOTER_OVERLAP_$width footer=$footerBounds panel=$bounds"}
                    val content=panel.editContent()
                    panel.findViewWithTag<ScrollView>("edge-pinned-scroll").scrollTo(0,0)
                    check(abs(content.scaleX-width/64f)<0.001f&&abs(content.scaleY-width/64f)<0.001f){"EDGE_SCALE_$width"}
                    val action=checkNotNull(panel.findViewWithTag<View>("edge-action-clipboard")){"EDGE_ACTION_$width"}
                    check(action.isShown&&action.width>0&&action.height>0)
                    check(activity.isEdgePanelPinned()&&activity.resources.configuration.screenWidthDp-activity.contentWidthDp()==width)
                    measurements.add("$width:${bounds.width()}:${(action.width*content.scaleX).toInt()}")
                }
                val bitmap=checkNotNull(test.uiAutomation.takeScreenshot())
                try {File(checkNotNull(context.getExternalFilesDir(null)),"edge-width-$width.png").outputStream().use {check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))}}finally{bitmap.recycle()}
                phase="routing-touch-$width"
                main {activity.window.decorView.findViewWithTag<ScrollView>("edge-pinned-scroll").apply {isSmoothScrollingEnabled=false;fullScroll(View.FOCUS_DOWN)}}
                SystemClock.sleep(120)
                val target=Rect()
                main {
                    val button=activity.window.decorView.findViewWithTag<View>("edge-routing-group")
                    check(button.getGlobalVisibleRect(target))
                    geometry="target=$target buttonEnabled=${button.isEnabled} busy=${activity.working()}"
                }
                val now=SystemClock.uptimeMillis()
                for(action in listOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP)){
                    val event=MotionEvent.obtain(now,now+if(action==MotionEvent.ACTION_UP)40 else 0,action,target.exactCenterX(),target.exactCenterY(),0)
                    event.source=InputDevice.SOURCE_TOUCHSCREEN
                    try{test.sendPointerSync(event)}finally{event.recycle()}
                }
                test.waitForIdleSync()
                val firstOption=await("dropdown-option-0")
                main {
                    val popup=Rect();check(firstOption.getGlobalVisibleRect(popup))
                    check(popup.left>=0&&popup.right<=activity.resources.displayMetrics.widthPixels&&popup.top>=0&&popup.bottom<=activity.resources.displayMetrics.heightPixels){"EDGE_POPUP_BOUNDS_$width"}
                }
                phase="popup-dismiss-$width"
                main {
                    val selected=checkNotNull(WindowInspector.getGlobalWindowViews().asReversed().firstNotNullOfOrNull(::selectedChoice))
                    check(selected.performClick()) // Selecting the active group closes without changing routes.
                }
                val dismissedBy=SystemClock.elapsedRealtime()+3000
                while(SystemClock.elapsedRealtime()<dismissedBy){
                    var gone=false
                    main {gone=WindowInspector.getGlobalWindowViews().none {it.findViewWithTag<View>("dropdown-option-0")!=null}}
                    if(gone)break
                    SystemClock.sleep(40)
                }
                main {check(WindowInspector.getGlobalWindowViews().none {it.findViewWithTag<View>("dropdown-option-0")!=null}){"EDGE_POPUP_NOT_DISMISSED_$width"}}
            }
            return "EDGE_WIDTH_RENDER_PASS widthsPxButtonPx=${measurements.joinToString(",")} captures=5 settingsPickerAndPersistence=true scaledPhysicalTouchAndScroll=true popupBounds=true"
        }catch(error:Throwable){
            val bitmap=test.uiAutomation.takeScreenshot()
            if(bitmap!=null)try{File(checkNotNull(context.getExternalFilesDir(null)),"edge-width-failure.png").outputStream().use {bitmap.compress(Bitmap.CompressFormat.PNG,100,it)}}finally{bitmap.recycle()}
            throw IllegalStateException("$phase $geometry ${error.message}")
        }finally{
            main {host?.finish()}
            val editor=prefs.edit().clear()
            saved.forEach {(key,value)->when(value){is String->editor.putString(key,value);is Boolean->editor.putBoolean(key,value);is Int->editor.putInt(key,value);is Long->editor.putLong(key,value);is Float->editor.putFloat(key,value);is Set<*>->editor.putStringSet(key,value.filterIsInstance<String>().toSet())}}
            check(editor.commit())
        }
    }
}
