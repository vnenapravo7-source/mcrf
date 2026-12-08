package org.mcrf.client

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/** Isolated UI only; QR launch is intercepted before camera/permissions, never starts VPN. */
class ClassicServerListUiInstrumentation:Instrumentation(){
    override fun onCreate(arguments:Bundle?){super.onCreate(arguments);start()}
    override fun onStart(){
        val result=Bundle();val context=targetContext
        if(context.packageName!="org.mcrf.client.onboardingfixture"){result.putString("failure","Isolated UI fixture required");finish(Activity.RESULT_CANCELED,result);return}
        val prefs=context.getSharedPreferences("MainActivity",0)
        val keys=listOf(HomeUiTheme.MODE_KEY,"theme",HomeUiTheme.LEGACY_LAYOUT_KEY,ConnectionAppearance.STYLE,ConnectionAppearance.COMPACT,ConnectionAppearance.MERGED,EdgePanelAppearance.PINNED,ConnectionControlsDock.HIDDEN)
        val before=prefs.all.filterKeys {it in keys};val hiddenBefore=ServerVisibility.hidden(context)
        var host:MainActivity?=null;var ownedId:String?=null;var touched=setOf<String>();var code=Activity.RESULT_CANCELED
        fun main(action:()->Unit){val failure=AtomicReference<Throwable?>();runOnMainSync {try{action()}catch(e:Throwable){failure.set(e)}};failure.get()?.let {throw it}}
        fun views(v:View):List<View> = listOf(v)+if(v is ViewGroup)(0 until v.childCount).flatMap {views(v.getChildAt(it))}else emptyList()
        fun roots()=android.view.inspector.WindowInspector.getGlobalWindowViews()
        fun await(message:String,condition:()->Boolean){val deadline=SystemClock.elapsedRealtime()+10000;var ready=false;while(!ready&&SystemClock.elapsedRealtime()<deadline){main {ready=condition()};if(!ready)Thread.sleep(80)};check(ready){message}}
        fun capture(name:String){Thread.sleep(250);val image=checkNotNull(uiAutomation.takeScreenshot());File(context.getExternalFilesDir(null),"classic-server-list-$name.png").outputStream().use {image.compress(Bitmap.CompressFormat.PNG,100,it)};image.recycle()}
        try{
            check(!context.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked){"Unlock the device"}
            check(HomeUiTheme.editMode(prefs,HomeUiTheme.Mode.DARK).commit())
            host=startActivitySync(Intent(context,MainActivity::class.java).putExtra("test_no_prompts",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            val activity=checkNotNull(host)
            await("Startup did not finish"){!activity.working()}
            main{activity.navigate("Главная")}
            await("Home did not load"){views(activity.window.decorView).any {it.tag=="vpn-connection-card"}}
            val entries=(0 until 8).map {ServerImport.read("vless://11111111-1111-4111-8111-111111111111@fixture.invalid:${4500+it}?security=tls&type=tcp#Hidden-UI-$it").single()}
            val url="https://fixture.invalid/classic-hidden-ui"
            activity.catalogue.importFetched("",mapOf(url to SubscriptionClient.Downloaded(entries,JSONObject())))
            ownedId=activity.catalogue.subscriptions().single {it.getString("url")==url}.getString("id")
            touched=activity.catalogue.entries().mapTo(hashSetOf()){it.id}
            val reports=mutableListOf<String>()
            for(mode in listOf(HomeUiTheme.Mode.DARK,HomeUiTheme.Mode.LIGHT)){
                ServerVisibility.update(context,hide=hiddenBefore.intersect(touched),restore=touched-hiddenBefore)
                main{
                    prefs.edit().putString(HomeUiTheme.MODE_KEY,mode.key).putString(ConnectionAppearance.STYLE,ConnectionAppearance.BLUEPRINT)
                        .putBoolean(ConnectionAppearance.COMPACT,true).putBoolean(ConnectionAppearance.MERGED,true)
                        .putBoolean(EdgePanelAppearance.PINNED,false).putBoolean(ConnectionControlsDock.HIDDEN,false).commit()
                    activity.applyUserThemeColors();activity.navigate("Главная")
                }
                Thread.sleep(500);waitForIdleSync()
                main{
                    val root=activity.window.decorView
                    val actions=checkNotNull(root.findViewWithTag<LinearLayout>("server-actions"))
                    val paste=checkNotNull(actions.findViewWithTag<View>("server-action-clipboard"))
                    check(views(actions).contains(paste))
                    check(root.findViewWithTag<View>("connection-controls-hide")==null)
                    check(root.findViewWithTag<View>("edge-open-controls")==null)
                    val sidebarPing=checkNotNull(root.findViewWithTag<View>("edge-action-ping"))
                    check(sidebarPing.isLongClickable)
                    check(root.findViewWithTag<View>("edge-action-diagnostic-test")==null)
                    check(views(actions).none {it.contentDescription?.toString()=="QR камерой или из изображения"})
                    val monitor=addMonitor(QrScanActivity::class.java.name,ActivityResult(Activity.RESULT_CANCELED,Intent()),true)
                    try {
                        check(paste.performLongClick())
                        fun choice(label: String) = roots().flatMap(::views).filterIsInstance<TextView>()
                            .firstOrNull { it.text.toString() == label && it.isClickable }
                        check(choice("Ввести вручную") != null) { "Manual import action is missing" }
                        check(checkNotNull(choice("Сканировать QR-код")) { "QR action is missing" }.performClick())
                        check(monitor.hits == 1) { "The QR choice did not launch the scanner" }
                    } finally { removeMonitor(monitor) }
                    check(root.findViewWithTag<View>("server-list-menu").isShown)
                    check(root.findViewWithTag<View>("server-hidden-restore")==null)
                }
                val bodyTag="server-group-body-$ownedId"
                await("Server flow did not render the test list"){
                    val body=activity.window.decorView.findViewWithTag<LinearLayout>(bodyTag)
                    body?.childCount==entries.size
                }
                main {
                    val body=checkNotNull(activity.window.decorView.findViewWithTag<LinearLayout>(bodyTag))
                    val centralRow=body.getChildAt(3)
                    centralRow.requestRectangleOnScreen(android.graphics.Rect(0,0,centralRow.width,centralRow.height),true)
                }
                await("Vertical Flow did not preserve multiple visible server rows") {
                    val body=checkNotNull(activity.window.decorView.findViewWithTag<LinearLayout>(bodyTag))
                    val visible=(0 until body.childCount).map {body.getChildAt(it)}
                        .filter {it.getGlobalVisibleRect(android.graphics.Rect())}
                    visible.size>=3 && visible.all {it is ServerSwipeRow} &&
                        (!android.animation.ValueAnimator.areAnimatorsEnabled() || visible.any {it.rotation!=0f})
                }
                capture("${mode.key}-visible")
                ServerVisibility.update(context,hide=touched)
                main{activity.setConnectionControlsHidden(true);activity.render()}
                Thread.sleep(650);waitForIdleSync()
                main{
                    val root=activity.window.decorView
                    check(root.findViewWithTag<View>("servers-empty")!=null)
                    val menu=checkNotNull(root.findViewWithTag<View>("server-list-menu"));check(menu.isShown);menu.performClick()
                }
                await("Global hidden menu missing") {roots().any {it.findViewWithTag<View>("dropdown-option-0")!=null}}
                main{
                    val item=roots().firstNotNullOf {it.findViewWithTag<TextView>("dropdown-option-0")}
                    val count=item.text.toString().substringAfterLast(' ').toInt();check(count>=entries.size)
                }
                capture("${mode.key}-menu")
                main{roots().firstNotNullOf {it.findViewWithTag<View>("dropdown-option-0")}.performClick()}
                await("Hidden list did not load") {roots().flatMap(::views).filterIsInstance<CheckBox>().any {it.text.toString().contains("Hidden-UI-0")}}
                main{
                    val rows=roots().flatMap(::views).filterIsInstance<CheckBox>()
                    // The list is global: any installed fixture BS entry is included too.
                    activity.catalogue.entries().firstOrNull {it.whitelists}?.let {bs->check(rows.any {it.text.toString().startsWith(bs.name)})}
                    rows.single {it.text.toString().contains("Hidden-UI-0")}.isChecked=true
                    roots().firstNotNullOf {it.findViewById<View>(android.R.id.button1)}.performClick()
                }
                await("Chosen hidden entry was not restored") {entries.first().id !in ServerVisibility.hidden(context)}
                check(entries.last().id in ServerVisibility.hidden(context))
                reports.add("${mode.key}: direct sidebar, toolbar QR longpress, global menu while controls hidden/all rows hidden, mixed-list selective restore PASS")
            }
            result.putString("result",reports.joinToString("\n"));code=Activity.RESULT_OK
        }catch(error:Throwable){val trace=java.io.StringWriter();error.printStackTrace(java.io.PrintWriter(trace));result.putString("failure",trace.toString())}
        finally{
            ServerVisibility.update(context,hide=hiddenBefore.intersect(touched),restore=touched-hiddenBefore)
            ownedId?.let {host?.catalogue?.removeSubscription(it)}
            main{prefs.edit().apply {keys.forEach(::remove);before.forEach {(key,value)->when(value){is String->putString(key,value);is Boolean->putBoolean(key,value)}}}.commit();host?.applyUserThemeColors()}
        }
        finish(code,result)
    }
}
