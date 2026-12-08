package org.mcrf.client

import android.app.Instrumentation
import android.app.Dialog
import android.app.AlertDialog
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.TextView
import java.io.File
import java.util.UUID

/** Disposable UI state only; no SSH, server deployment or production preferences. */
internal object DeployStatusDeviceChecks {
 fun run(test:Instrumentation):String {
  val base=test.targetContext;check(base.packageName=="org.mcrf.client.onboardingfixture")
  val root=File(base.cacheDir,"deploy-status-${UUID.randomUUID()}").apply{check(mkdir())}
  val prefix="deploy-status-${UUID.randomUUID()}-";val prefs=mutableSetOf<String>()
  val context=object:ContextWrapper(base){override fun getFilesDir()=root;override fun getApplicationContext():Context=this
   override fun getSharedPreferences(name:String,mode:Int)=base.getSharedPreferences(prefix+name,mode).also{prefs+=prefix+name}}
  val store=AndroidDeployStore(context);val backend=AndroidDeployBackend(store)
  val id=store.newDeployment("3xui","Fixture status")
  val host=test.startActivitySync(Intent(base,MainActivity::class.java).putExtra("test_no_prompts",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
  fun main(action:()->Unit){var failure:Throwable?=null;test.runOnMainSync{try{action()}catch(e:Throwable){failure=e}};failure?.let{throw it};test.waitForIdleSync()}
  fun texts(v:View):List<TextView> = if(v is ViewGroup)(0 until v.childCount).flatMap{texts(v.getChildAt(it))}else if(v is TextView)listOf(v)else emptyList()
  fun matching(value:String)=WindowInspector.getGlobalWindowViews().flatMap(::texts).filter{it.isShown&&it.text.toString()==value}
  val publish=AndroidDeployBackend::class.java.getDeclaredMethod("publish",AndroidDeployState::class.java).apply{isAccessible=true}
  var editor:AndroidDeployUi?=null;var dialog:Dialog?=null
  try {
   main{editor=AndroidDeployUi(host,store,backend){error("No import")};dialog=Dialog(host).apply{setContentView(editor!!.deploy("3xui"));show()}}
   val deadline=android.os.SystemClock.elapsedRealtime()+8000
   var loaded=false
   while(!loaded&&android.os.SystemClock.elapsedRealtime()<deadline){main{loaded=dialog!!.window!!.decorView.findViewWithTag<View>("androidDeploy.submit")!=null};if(!loaded)android.os.SystemClock.sleep(40)}
   check(loaded){"async-deploy-form-not-loaded"}
   main{publish.invoke(backend,AndroidDeployState(running=true,phase="Fixture: connecting",recipeId="3xui",deploymentId=id))}
   main{check(matching("Fixture: connecting").size==1){"initial-status-count=${matching("Fixture: connecting").size}"};matching("Fixture: connecting").single().performClick()}
   main{check(matching("Fixture: connecting").size==2){"opened-status-count=${matching("Fixture: connecting").size}"};publish.invoke(backend,AndroidDeployState(running=true,phase="Fixture: downloading",recipeId="3xui",deploymentId=id))}
   main{check(matching("Fixture: downloading").size==2){"live-or-reopened-count=${matching("Fixture: downloading").size}"};matching("Свернуть").single().performClick()}
   main{check(matching("Fixture: downloading").size==1){"folded-count=${matching("Fixture: downloading").size}"};matching("Fixture: downloading").single().performClick()}
   main{check(matching("Fixture: downloading").size==2){"live-or-reopened-count=${matching("Fixture: downloading").size}"};publish.invoke(backend,AndroidDeployState(phase="Fixture: validation failed",error="Fixture external validation error",recipeId="3xui",deploymentId=id))}
   main{check(matching("Fixture: validation failed\nFixture external validation error").size==2){"error-count=${matching("Fixture: validation failed\nFixture external validation error").size}"}}
   test.uiAutomation.takeScreenshot()?.let{image->try{File(base.getExternalFilesDir(null),"deploy-status-error.png").outputStream().use{image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)}}finally{image.recycle()}}
   main{matching("Свернуть").single().performClick()}
   check(!backend.state.running)
   return "DEPLOY_STATUS_UI_PASS liveUpdates=true fold=true reopen=true errorVisible=true remoteOperations=0"
  }finally{main{editor?.detach();dialog?.dismiss();host.finish()};backend.close();prefs.forEach{base.deleteSharedPreferences(it)};root.deleteRecursively()}
 }
}
