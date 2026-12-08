package org.mcrf.client

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.MotionEvent
import android.view.InputDevice
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/** Synthetic subscription only. Never starts a VPN or touches the production UID. */
class ProviderRoutingUiInstrumentation:Instrumentation() {
    override fun onCreate(arguments:Bundle?){super.onCreate(arguments);start()}
    override fun onStart(){
        val result=Bundle();val context=targetContext
        if(context.packageName!="org.mcrf.client.onboardingfixture"){result.putString("failure","Isolated UI fixture required");finish(Activity.RESULT_CANCELED,result);return}
        val prefs=context.getSharedPreferences("MainActivity",0)
        val keys=listOf(HomeUiTheme.MODE_KEY,ConnectionAppearance.STYLE,ConnectionAppearance.COMPACT,EdgePanelAppearance.PINNED,ConnectionControlsDock.HIDDEN)
        val before=prefs.all.filterKeys {it in keys};var activity:MainActivity?=null;var ownedId:String?=null;var resultCode=Activity.RESULT_CANCELED;var initialTouchMode:Boolean?=null
        fun main(action:()->Unit){val failure=AtomicReference<Throwable?>();runOnMainSync {try{action()}catch(e:Throwable){failure.set(e)}};failure.get()?.let {throw it}}
        fun views(view:View):List<View> = listOf(view)+if(view is ViewGroup)(0 until view.childCount).flatMap {views(view.getChildAt(it))}else emptyList()
        fun capture(name:String){Thread.sleep(250);val bitmap=checkNotNull(uiAutomation.takeScreenshot());File(context.getExternalFilesDir(null),"routing-ui-$name.png").outputStream().use {bitmap.compress(Bitmap.CompressFormat.PNG,100,it)};bitmap.recycle()}
        fun sample(x:Int,y:Int):Int {Thread.sleep(200);val bitmap=checkNotNull(uiAutomation.takeScreenshot());return bitmap.getPixel(x,y).also {bitmap.recycle()}}
        fun drag(x:Float,fromY:Float,toY:Float){
            val down=SystemClock.uptimeMillis()
            fun send(action:Int,y:Float){
                val event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,x,y,0).apply {source=InputDevice.SOURCE_TOUCHSCREEN}
                try {check(uiAutomation.injectInputEvent(event,true)){"Touch injection rejected"}}finally {event.recycle()}
            }
            try {
                send(MotionEvent.ACTION_DOWN,fromY)
                for(step in 1..12){Thread.sleep(35);send(MotionEvent.ACTION_MOVE,fromY+(toY-fromY)*step/12)}
                // Finish a held drag rather than measuring a fling.
                Thread.sleep(140);send(MotionEvent.ACTION_MOVE,toY);send(MotionEvent.ACTION_UP,toY)
            }catch(error:Throwable){
                try {send(MotionEvent.ACTION_CANCEL,toY)}catch(cancel:Throwable){error.addSuppressed(cancel)}
                throw error
            }
            Thread.sleep(350);waitForIdleSync()
        }
        try {
            check(!context.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked){"Unlock the device before rendered UI acceptance"}
            val host=startActivitySync(Intent(context,MainActivity::class.java).putExtra("test_no_prompts",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity;activity=host
            initialTouchMode=host.window.decorView.isInTouchMode
            val deadline=SystemClock.elapsedRealtime()+20000
            var ready=false
            while(!ready&&SystemClock.elapsedRealtime()<deadline){main {ready=views(host.window.decorView).any {it.tag=="vpn-connection-card"||it.tag=="bs-connection-card"}};if(!ready)Thread.sleep(100)}
            check(ready);waitForIdleSync()
            val url="https://fixture.invalid/routing-ui"
            val entries=(0 until 12).map {index->ServerImport.read("vless://11111111-1111-4111-8111-111111111111@fixture.invalid:${4400+index}?security=tls&type=tcp#Routing-UI-$index").single()}
            host.catalogue.importFetched("",mapOf(url to SubscriptionClient.Downloaded(entries,JSONObject().put("routingExpected",true))))
            ownedId=host.catalogue.subscriptions().single {it.getString("url")==url}.getString("id")
            val reports=mutableListOf<String>()
            for(mode in HomeUiTheme.Mode.entries.filterNot {it.expressive}){
                main {
                    prefs.edit().putString(HomeUiTheme.MODE_KEY,mode.key).putString(ConnectionAppearance.STYLE,ConnectionAppearance.BLUEPRINT)
                        .putBoolean(ConnectionAppearance.COMPACT,true).putBoolean(EdgePanelAppearance.PINNED,false).putBoolean(ConnectionControlsDock.HIDDEN,true).commit()
                    host.applyUserThemeColors();host.navigate("Главная")
                }
                Thread.sleep(650);waitForIdleSync()
                // Keyboard focus must not add a rectangular native fill to a page.
                setInTouchMode(false)
                var focusPixel=""
                if(mode==HomeUiTheme.Mode.AMOLED_BACKGROUND){
                    var page:View?=null;val point=IntArray(2)
                    main {
                        page=checkNotNull(host.window.decorView.findViewWithTag<View>("screen-Главная"))
                        check(!page!!.defaultFocusHighlightEnabled)
                        check(page!!.requestFocus());check(page!!.isFocused)
                        page!!.getLocationOnScreen(point);point[0]+=host.dp(4);point[1]+=host.dp(8)
                    }
                    val afterPixel=sample(point[0],point[1])
                    check(android.graphics.Color.red(afterPixel)<12&&android.graphics.Color.green(afterPixel)<12){"AMOLED background washed out"}
                    focusPixel=" focusedGradientPixel=${Integer.toHexString(afterPixel)}"
                }
                var measured=0;var scroll:ScrollView?=null
                main {
                    val root=host.window.decorView
                    if(!mode.orbit)check(views(root).filterIsInstance<TextView>().any {it.text.toString()=="Правила подписки не получены"}){"Missing provider-routing warning in ${mode.key}"}
                    val page=checkNotNull(root.findViewWithTag<View>("screen-Главная"))
                    check(!page.defaultFocusHighlightEnabled);check(page.requestFocus());check(page.isFocused)
                    val rows=views(root).filter {it.tag=="connection-status-row"}.filterIsInstance<LinearLayout>()
                    check(rows.isNotEmpty()){"No status row in ${mode.key}"}
                    for(row in rows){
                        check(!row.isBaselineAligned)
                        val caption=views(row).filterIsInstance<ConnectionCaptionView>().first()
                        val original=caption.text
                        repeat(120){index->
                            caption.label(if(index%3==0)"Подключение…"else if(index%3==1)"VPN подключён"else"Отключено")
                            row.measure(View.MeasureSpec.makeMeasureSpec(row.width.coerceAtLeast(host.dp(140)),View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED))
                            row.layout(0,0,row.measuredWidth,row.measuredHeight)
                            check(row.measuredHeight<=host.dp(120)){"Growing status row ${mode.key}: ${row.measuredHeight}"};measured++
                        }
                        caption.label(original)
                    }
                    scroll=if(mode.orbit)checkNotNull(root.findViewWithTag<ScrollView>("server-orbit-track"))else views(root).filterIsInstance<ScrollView>().first()
                }
                Thread.sleep(300)
                val area=Rect();var initialY=0;var cyclePixels=0
                main {
                    val target=checkNotNull(scroll);val location=IntArray(2).also(target::getLocationOnScreen)
                    area.set(location[0],location[1],location[0]+target.width,location[1]+target.height)
                    val frame=Rect().also(target::getWindowVisibleDisplayFrame);check(area.intersect(frame))
                    check(area.height()>host.dp(240)&&area.width()>host.dp(120));initialY=target.scrollY
                    if(mode.orbit){
                        // The picker recenters repeated visual rows across a cyclic boundary.
                        // Read the rendered repeat distance, not private implementation fields.
                        val line=target.getChildAt(0) as ViewGroup
                        val firstTag=views(line.getChildAt(0)).first {it.tag?.toString()?.startsWith("server-orbit-marker-")==true}.tag
                        val repeats=(0 until line.childCount).map(line::getChildAt).filter {row->views(row).any {it.tag==firstTag}}
                        check(repeats.size>=2);cyclePixels=repeats[1].top-repeats[0].top;check(cyclePixels>0)
                    }
                }
                val touchX=(area.left+area.width()*.4f).coerceAtMost(area.right-host.dp(80).toFloat())
                val top=(area.top+area.height()*.25f);val bottom=(area.top+area.height()*.75f)
                drag(touchX,bottom,top)
                var afterUp=0;main {afterUp=checkNotNull(scroll).scrollY}
                val upDelta=if(cyclePixels>0)Math.floorMod(afterUp-initialY,cyclePixels)else afterUp-initialY
                check(upDelta>host.dp(20)&&(cyclePixels==0||upDelta<cyclePixels/2)){"Upward drag did not scroll ${mode.key}: $initialY→$afterUp cycle=$cyclePixels"}
                drag(touchX,top,bottom)
                var afterDown=0;main {afterDown=checkNotNull(scroll).scrollY}
                val downDelta=if(cyclePixels>0)Math.floorMod(afterUp-afterDown,cyclePixels)else afterUp-afterDown
                check(downDelta>host.dp(20)&&(cyclePixels==0||downDelta<cyclePixels/2)){"Reverse drag did not scroll ${mode.key}: $afterUp→$afterDown cycle=$cyclePixels"}
                capture("${mode.key}-home")
                var dialog:android.app.AlertDialog?=null;var anchor:View?=null
                main {dialog=ConnectionEditor(host,host.catalogue.entries().first {it.id==entries.first().id}).show()}
                Thread.sleep(300)
                main {
                    views(dialog!!.window!!.decorView).filterIsInstance<ScrollView>().forEach {check(!it.defaultFocusHighlightEnabled);it.requestFocus()}
                    anchor=checkNotNull(dialog!!.window!!.decorView.findViewWithTag<View>("server-routing-rules"))
                    check(!dialog!!.window!!.attributes.flags.and(android.view.WindowManager.LayoutParams.FLAG_SECURE).equals(android.view.WindowManager.LayoutParams.FLAG_SECURE))
                    anchor!!.performClick()
                }
                Thread.sleep(300)
                main {
                    val roots=android.view.inspector.WindowInspector.getGlobalWindowViews()
                    val first=roots.firstNotNullOfOrNull {it.findViewWithTag<View>("dropdown-option-0")}
                    checkNotNull(first){"No routing popup in ${mode.key}"}
                    var container=first.parent
                    while(container is View){if(container is ScrollView){check(!container.defaultFocusHighlightEnabled);container.requestFocus()};container=container.parent}
                    fun screen(view:View)=IntArray(2).also(view::getLocationOnScreen).let {Rect(it[0],it[1],it[0]+view.width,it[1]+view.height)}
                    val a=screen(anchor!!);val b=screen(first)
                    check(b.top>=a.bottom&&b.top-a.bottom<=host.dp(40)){"Detached routing menu ${mode.key}: anchor=$a option=$b"}
                }
                capture("${mode.key}-routing")
                main {dialog!!.dismiss()}
                reports.add("${mode.key}: status measurements=$measured, realDragScroll=$initialY→$afterUp→$afterDown deltas=$upDelta/$downDelta cycle=$cyclePixels, focused containers/menu/screenshot PASS$focusPixel")
            }
            result.putString("result",reports.joinToString("\n"));resultCode=Activity.RESULT_OK
        }catch(error:Throwable){val trace=java.io.StringWriter();error.printStackTrace(java.io.PrintWriter(trace));result.putString("failure",trace.toString())}
        finally {
            initialTouchMode?.let(::setInTouchMode)
            ownedId?.let {id->activity?.catalogue?.removeSubscription(id)}
            main {
                prefs.edit().apply {keys.forEach(::remove);before.forEach {(key,value)->when(value){is String->putString(key,value);is Boolean->putBoolean(key,value)}}}.commit()
                activity?.applyUserThemeColors()
            }
        }
        finish(resultCode,result)
    }
}
