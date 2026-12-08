package org.mcrf.client

import android.app.AlertDialog
import android.app.Instrumentation
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import java.io.File

/** Real views, device fonts and app-only sensor permissions in the isolated fixture. No production data. */
internal object AppearanceBatchChecks {
    private fun main(instrumentation:Instrumentation,block:()->Unit){
        var failure:Throwable?=null
        instrumentation.runOnMainSync {try{block()}catch(t:Throwable){failure=t}}
        failure?.let {throw it};instrumentation.waitForIdleSync()
    }
    fun findText(view:View,text:String):TextView? {
        if(view is TextView&&view.text.toString()==text)return view
        if(view is ViewGroup)for(index in 0 until view.childCount)findText(view.getChildAt(index),text)?.let {return it}
        return null
    }
    fun capture(activity:MainActivity,view:View,name:String){
        check(activity.packageName=="org.mcrf.client.onboardingfixture")
        check(view.width>0&&view.height>0){"View $name has no rendered bounds"}
        val bitmap=Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888)
        try {
            view.draw(Canvas(bitmap))
            val dir=File(activity.filesDir,"ui-qa").apply {mkdirs()}
            File(dir,"$name.png").outputStream().use {check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))}
        }finally{bitmap.recycle()}
    }
    fun defaults(instrumentation:Instrumentation,activity:MainActivity){
        main(instrumentation){
            val prefs=activity.prefs
            check(AppTypography.selected(activity,AppTypography.Scope.INTERFACE)=="Jura")
            check(AppTypography.selected(activity,AppTypography.Scope.DISPLAY)=="Jura")
            check(BottomNavigationStyle.position(prefs.getString(BottomNavigationStyle.POSITION,null))==BottomNavigationStyle.BOTTOM)
            check(!prefs.getBoolean(AppearanceMotion.MATH,false)&&!prefs.getBoolean(AppearanceMotion.MATH_BODY,false))
            check(!prefs.getBoolean(ColdLaunchSwarm.KEY,false)&&!prefs.getBoolean(AppearanceMotion.GRID,false))
            check(prefs.getBoolean(ExperienceFirstLaunch.PENDING,false)){"Fresh-install interface choice was not scheduled"}
        }
    }
    fun run(instrumentation:Instrumentation,activity:MainActivity,report:Bundle){
        var dialog:AlertDialog?=null;var chosen=false
        main(instrumentation){dialog=ExperienceFirstLaunch.show(activity){chosen=true}}
        main(instrumentation){
            capture(activity,dialog!!.window!!.decorView,"interface-first-choice")
            dialog!!.window!!.decorView.findViewWithTag<RadioButton>("first-mode-expert").performClick()
            dialog!!.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            check(chosen&&ExperienceModeStore(activity).load()==ExperienceMode.EXPERT)
            check(!activity.prefs.getBoolean(ExperienceFirstLaunch.PENDING,true))
        }
        val deadline=SystemClock.uptimeMillis()+15000
        while(activity.working()&&SystemClock.uptimeMillis()<deadline)Thread.sleep(100)
        check(!activity.working())
        activity.catalogue.add((1..20).joinToString("\n"){
            "vless://00000000-0000-4000-8000-%012d@127.0.0.1:443?security=none&type=tcp#Fixture%%20%d".format(it,it)
        })
        for(theme in listOf("light","dark")){
            main(instrumentation){
                activity.prefs.edit().putString(HomeUiTheme.MODE_KEY,theme)
                    .putString(ConnectionAppearance.STYLE,ConnectionAppearance.TOGGLE)
                    .putString(BottomNavigationStyle.POSITION,BottomNavigationStyle.BOTTOM)
                    .putBoolean(EdgePanelAppearance.PINNED,false).putBoolean(EdgePanelAppearance.HIDDEN,false)
                    .putBoolean(ConnectionControlsDock.HIDDEN,false).commit()
                activity.applyUserThemeColors();activity.navigate("Главная");activity.render()
            }
            Thread.sleep(250)
            var scroll:ScrollView?=null;var bottom=0
            main(instrumentation){
                val root=activity.window.decorView
                val header=root.findViewWithTag<View>("vpn-connection-card") ?: error("No connection card in $theme")
                check(header.height<activity.dp(280)){"Connection card stretched: ${header.height}px"}
                val status=root.findViewWithTag<View>("connection-status-row")
                check(status==null||status.paddingTop<=activity.dp(4)){"Sidebar-dependent status padding returned"}
                root.findViewWithTag<View>("edge-hide").performClick()
                val edge=root.findViewWithTag<View>("connection-edge")
                check(edge.elevation==0f)
                scroll=generateSequence(header.parent as? View){it.parent as? View}.filterIsInstance<ScrollView>().first()
                scroll!!.scrollTo(0,0);bottom=header.bottom
            }
            Thread.sleep(150)
            main(instrumentation){check(!activity.window.decorView.findViewWithTag<View>("mini-connection-bar").isShown){"Mini shown at top in $theme"};capture(activity,activity.window.decorView,"$theme-connection")
                scroll!!.scrollTo(0,bottom+activity.dp(16))}
            Thread.sleep(150)
            main(instrumentation){
                val root=activity.window.decorView
                val mini=root.findViewWithTag<View>("mini-connection-bar")
                check(mini.isShown){"Compact bar did not appear in $theme"}
                check(root.findViewWithTag<TextView>("mini-connection-status").maxLines==1)
                check(mini.height==activity.dp(48))
                val header=root.findViewWithTag<View>("vpn-connection-card")
                val cardPosition=IntArray(2);val miniPosition=IntArray(2)
                header.getLocationOnScreen(cardPosition);mini.getLocationOnScreen(miniPosition)
                check(mini.width==(mini.parent as View).width){"Mini must span the viewport"}
                check((mini.background as android.graphics.drawable.GradientDrawable).cornerRadius==0f){"Mini corners rounded"}
                val toggle=root.findViewWithTag<View>("mini-connection-toggle")
                val caption=root.findViewWithTag<TextView>("mini-connection-status")
                check(toggle.width==activity.dp(ToggleConnectionButton.COMPACT_WIDTH_DP)&&caption.width>0)
                check(caption.left>=toggle.right){"Status overlaps toggle"}
                check((scroll!!.layoutParams as android.widget.FrameLayout.LayoutParams).topMargin>=activity.dp(60))
                capture(activity,root,"$theme-mini-connection")
                scroll!!.scrollTo(0,0)
            }
            Thread.sleep(150)
            main(instrumentation){check(!activity.window.decorView.findViewWithTag<View>("mini-connection-bar").isShown)}
        }
        main(instrumentation){activity.navigate(ClientSettingsNavigation.APPEARANCE)}
        Thread.sleep(250)
        var speedScroll:ScrollView?=null
        main(instrumentation){
            val root=activity.window.decorView
            val speed=root.findViewWithTag<SeekBar>("appearance-glitch-speed") ?: error("Glitch speed control is missing")
            val old=activity.prefs.getInt(GlitchAnimationSpeed.KEY,GlitchAnimationSpeed.DEFAULT)
            speed.requestFocus()
            speed.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_DPAD_RIGHT))
            speed.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP,KeyEvent.KEYCODE_DPAD_RIGHT))
            check(activity.prefs.getInt(GlitchAnimationSpeed.KEY,GlitchAnimationSpeed.DEFAULT)>old)
            speedScroll=generateSequence(speed.parent as? View){it.parent as? View}.filterIsInstance<ScrollView>().first()
            val bounds=android.graphics.Rect(0,0,speed.width,speed.height)
            speedScroll!!.offsetDescendantRectToMyCoords(speed,bounds)
            speedScroll!!.scrollTo(0,(bounds.top-activity.dp(160)).coerceAtLeast(0))
        }
        Thread.sleep(200)
        main(instrumentation){capture(activity,activity.window.decorView,"appearance-glitch-speed")}
        report.putString("appearance","PASS: fresh Jura/bottom/disabled effects; explicit expert choice; light/dark intrinsic card height, collapsed edge, mini show/hide and one-line metrics; shared glitch speed persists")
    }
}
