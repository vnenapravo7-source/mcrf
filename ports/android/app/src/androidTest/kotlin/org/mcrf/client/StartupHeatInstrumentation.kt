package org.mcrf.client

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.os.Debug
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/** Separate diagnostic controls; never mix profiler-affected numbers with traffic acceptance. */
class StartupHeatInstrumentation:Instrumentation(){
    private var traceEnabled=true
    override fun onCreate(args:Bundle?){super.onCreate(args);traceEnabled=args?.getString("profile")!="false";start()}
    override fun onStart(){
        val result=Bundle();var activity:MainActivity?=null
        try{
            check(targetContext.packageName=="org.mcrf.client.onboardingfixture")
            val sensors=(0 until 128).map {File("/sys/class/thermal/thermal_zone$it")}.mapNotNull {zone->
                try{val type=File(zone,"type").readText().trim();if(ResourceMonitorTemperatureValues.cpuSensor(type))zone to type else null}catch(_:Exception){null}
            }.take(16)
            val output=File(targetContext.filesDir,"startup-heat.jsonl").apply {writeText("")}
            fun phase(name:String,seconds:Int,profile:Boolean=false,action:()->Unit={}){
                val began=SystemClock.elapsedRealtime()
                if(profile&&traceEnabled)Debug.startMethodTracingSampling(File(targetContext.filesDir,"heat-$name.trace").absolutePath,16*1024*1024,1000)
                val stop=java.util.concurrent.atomic.AtomicBoolean()
                val sampler=Thread({
                    while(!stop.get()&&SystemClock.elapsedRealtime()-began<seconds*1000){
                        val values=JSONArray()
                        sensors.forEach {(zone,type)->values.put(JSONObject().put("type",type).put("value",try{File(zone,"temp").readText().trim().toInt()/1000.0}catch(_:Exception){JSONObject.NULL}))}
                        output.appendText(JSONObject().put("phase",name).put("elapsedMs",SystemClock.elapsedRealtime()-began).put("sensors",values).toString()+"\n")
                        Thread.sleep(200)
                    }
                },"qa-heat-sampler").apply {start()}
                try{action();sampler.join((seconds+5)*1000L);check(!sampler.isAlive)}
                finally{stop.set(true);sampler.join(1000);if(profile&&traceEnabled)Debug.stopMethodTracing()}
                sendStatus(0,Bundle().apply {putString("phase",name+" complete")})
            }
            phase("baseline",8)
            val threads=mutableListOf<Thread>()
            val failures=java.util.concurrent.atomic.AtomicInteger()
            phase("network",12,true){
                repeat(4){i->threads+=Thread({
                    var connection:HttpsURLConnection?=null
                    try{
                        connection=URL("https://speed.cloudflare.com/__down?bytes=32768&qaheat=$i").openConnection() as HttpsURLConnection
                        connection.connectTimeout=8000;connection.readTimeout=8000
                        check(connection.responseCode==200);connection.inputStream.use {it.copyTo(java.io.OutputStream.nullOutputStream())}
                    }catch(_:Exception){failures.incrementAndGet()}finally{connection?.disconnect()}
                },"qa-heat-tls-$i").apply {start()}}
            }
            threads.forEach {it.join(10000)};check(threads.none {it.isAlive});check(failures.get()==0)
            phase("cooldown",25)
            phase("ui",15,true){
                activity=startActivitySync(Intent(targetContext,MainActivity::class.java).putExtra("test_no_prompts",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            }
            var fontFailure:Throwable?=null
            runOnMainSync {try{
                val context=targetContext
                val prefs=context.getSharedPreferences("MainActivity",android.content.Context.MODE_PRIVATE)
                val originalInterface=prefs.getString(AppTypography.INTERFACE,null)
                val originalDisplay=prefs.getString(AppTypography.DISPLAY,null)
                val root=android.widget.LinearLayout(context)
                val sample=android.widget.TextView(context).apply {typeface=android.graphics.Typeface.DEFAULT_BOLD;root.addView(this)}
                val originalFace=sample.typeface
                val originalFakeBold=sample.paint.isFakeBoldText
                try{
                    AppTypography.applyTree(root);val applied=sample.typeface
                    repeat(20){AppTypography.applyTree(root);check(sample.typeface===applied)}
                    check(sample.typeface.weight==originalFace.weight)
                    check(sample.typeface.isItalic==originalFace.isItalic)
                    check(sample.paint.isFakeBoldText==originalFakeBold)
                    prefs.edit().putString(AppTypography.INTERFACE,"").putString(AppTypography.DISPLAY,"").commit()
                    AppTypography.configure(context);AppTypography.applyTree(root)
                    check(sample.typeface==originalFace)
                }finally{
                    prefs.edit().putString(AppTypography.INTERFACE,originalInterface).putString(AppTypography.DISPLAY,originalDisplay).commit()
                    AppTypography.configure(context)
                }
            }catch(error:Throwable){fontFailure=error}}
            fontFailure?.let {throw it}
            result.putString("result","PASS: diagnostic controls+font repeat/restore saved")
            finish(Activity.RESULT_OK,result)
        }catch(error:Throwable){result.putString("failure",error.stackTraceToString());finish(Activity.RESULT_CANCELED,result)}
        finally{activity?.let {runOnMainSync {it.finish()}}}
    }
}
