package org.mcrf.client

import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketException
import java.net.URL
import java.util.concurrent.atomic.AtomicReference

/** Exercises production controls with two private peers and an origin owned by the host runner. */
internal object Classic2LiveUiChecks {
    fun run(test:Instrumentation,args:Bundle):String {
        val context=test.targetContext
        val manager=context.getSystemService(ConnectivityManager::class.java)
        val prefs=context.getSharedPreferences("MainActivity",0)
        val endpoint=requireNotNull(args.getString("origin"))
        fun vpn()=manager.allNetworks.singleOrNull {network->manager.getNetworkCapabilities(network)?.let {
            it.hasTransport(NetworkCapabilities.TRANSPORT_VPN)&&it.ownerUid==Process.myUid()
        }==true}
        fun await(label:String,timeout:Long=12000,condition:()->Boolean) {
            val expires=SystemClock.elapsedRealtime()+timeout
            while(SystemClock.elapsedRealtime()<expires){if(condition())return;SystemClock.sleep(100)}
            error("$label: ${McrfVpnService.status}")
        }
        fun <T> main(action:()->T):T {
            val result=AtomicReference<Result<T>>()
            test.runOnMainSync {result.set(runCatching(action))}
            return result.get().getOrThrow()
        }
        fun views(root:View):Sequence<View> = sequence {
            yield(root)
            if(root is ViewGroup)for(index in 0 until root.childCount)yieldAll(views(root.getChildAt(index)))
        }
        fun capture(name:String) {
            test.waitForIdleSync()
            // The state assertion runs before Android composites the next frame.
            SystemClock.sleep(300)
            val bitmap=checkNotNull(test.uiAutomation.takeScreenshot())
            try {File(context.getExternalFilesDir(null),"classic2-live-$name.png").outputStream().use {check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))}}
            finally {bitmap.recycle()}
        }
        fun palette(view:View):Pair<Int,Int> {
            val bitmap=Bitmap.createBitmap(96,48,Bitmap.Config.ARGB_8888)
            try {
                view.draw(Canvas(bitmap).apply {scale(96f/view.width,48f/view.height)})
                val pixels=IntArray(96*48)
                bitmap.getPixels(pixels,0,96,0,0,96,48)
                val painted=pixels.filter {it ushr 24 !=0}
                return painted.toSet().size to painted.count {pixel->
                    val r=pixel ushr 16 and 255;val g=pixel ushr 8 and 255;val b=pixel and 255
                    maxOf(r,g,b)-minOf(r,g,b)>4
                }
            }finally {bitmap.recycle()}
        }
        OwnedUiProbeTarget.install(context,endpoint).use {
            check(VpnService.prepare(context)==null && vpn()==null && !McrfVpnService.hasActiveSession())
            val origin=URL(endpoint)
            val ports=listOf("aPort","bPort").map {requireNotNull(args.getString(it)).toInt()}
            require(ports.distinct().size==2 && ports.all {it in 1024..65535 && it!=origin.port})
            val links=ports.mapIndexed {index,port->
                val name=if(index==0)"Alpha-owned" else "Beta-owned"
                "trojan://classic2-owned-$index@${origin.host}:$port?allowInsecure=1#$name"
            }
            val (alpha,beta)=links.map {ServerImport.read(it).single()}
            val profiles=ProfileStore.snapshot(context)
            val preferences=prefs.all.toMap()
            val hidden=ServerVisibility.hidden(context)
            val defaultDeadline=args.getString("defaultDeadline")=="true"
            var activity:MainActivity?=null
            val results=mutableListOf<String>()
            try {
                ProfileStore(context,"preferences.enc").write("{}")
                ProfileStore(context,"connections.enc").write("")
                ProfileStore(context,"routing.enc").write(RouteRules.defaults().put("defaultTarget","proxy").toString())
                // Import UI also schedules an exit-country check. Seed the owned
                // catalogue directly so no unrelated lookup contends for its worker.
                val catalogue=ConnectionCatalogue("").apply {links.forEach {add(it)};setAuto(alpha.id,false);setAuto(beta.id,true)}
                ProfileStore(context,"connections.enc").write(catalogue.serialize())
                ServerVisibility.update(context,restore=setOf(alpha.id,beta.id))
                ClientPrimarySelection.select(context,"singbox")
                VpnOwnerIsolation.migrateDefaultOff(prefs)
                for(theme in listOf(HomeUiTheme.Mode.TERMINAL,HomeUiTheme.Mode.BRUTALIST,HomeUiTheme.Mode.SWISS)) {
                    HomeUiTheme.editMode(prefs,theme).putString(ExperienceModeStore.KEY,ExperienceMode.EXPERT.id)
                        .putBoolean(VpnOwnerIsolation.KEY,false).putString("selected",alpha.id)
                        .putBoolean("automatic",false).putBoolean("catalogueProfile",true)
                        .putBoolean("wantedRunning",false).putBoolean("tun",true).putBoolean("applyRoutes",true)
                        .putBoolean(BsDetectionMonitor.KEY,true).putString(BsAutoSelectionPolicy.KEY,BsAutoSelectionPolicy.RECENT)
                        .putString(BsAutoSelectionPolicy.LAST_VPN,beta.id).putBoolean(ClientPrimarySelection.DUAL_CONFIRMED,true)
                        .putBoolean(ClientPrimarySelection.DNS_MODEL_V2_ACCEPTED,true)
                        .putBoolean("primaryOnboardingDeclined",true).putBoolean(ExperienceFirstLaunch.PENDING,false)
                        .apply {if(defaultDeadline)remove("pingDeadline") else putString("pingDeadline",PingDeadline.ENGINE.name)}
                        .putString(UsageFeatures.KEY,UsageFeatures.encode(UsageFeatures.firstLaunchDefaults)).commit()
                    val host=test.startActivitySync(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        .putExtra("test_no_prompts",true)) as MainActivity
                    activity=host
                    fun tagged(tag:String):View?=host.window.decorView.findViewWithTag(tag)
                    fun texts(tag:String)=tagged(tag)?.let {view->views(view).filterIsInstance<TextView>().map {it.text.toString()}.toList()}.orEmpty()
                    fun action(label:String)=main {(tagged("concept-connection-action") as? Button)?.text?.toString()==label}
                    await("${theme.key} initial UI") {main {!host.working() && tagged("concept-server-ping")!=null} && action("Подключиться")}
                    val terminal=theme==HomeUiTheme.Mode.TERMINAL
                    fun artColors()=main {tagged("concept-server-art")?.takeIf {it.width>0&&it.height>0}?.let(::palette)}
                    if(!terminal)await("${theme.key} grayscale artwork") {artColors()?.let {(unique,color)->unique>20&&color==0}==true}
                    val started=System.currentTimeMillis()
                    main {check((tagged("concept-server-ping") as ViewGroup).getChildAt(0).performClick())}
                    await("${theme.key} real probe",40000) {
                        val probes=host.catalogue.probes()
                        listOf(alpha,beta).all {node->probes.optJSONObject(node.id)?.let {
                            it.optLong("at")>=started && it.optLong("delay",-1)>=0
                        }==true}
                    }
                    await("${theme.key} rendered measured latency") {main {
                        listOf(alpha,beta).all {node->texts("server-row-${node.id}").contains(PingStatus.label(host.catalogue.presentationProbeDelay(node.id)))}
                    }}
                    val aDelay=host.catalogue.presentationProbeDelay(alpha.id)
                    val bDelay=host.catalogue.presentationProbeDelay(beta.id)
                    main {check(checkNotNull(tagged("concept-connection-action")).performClick())}
                    await("${theme.key} actual auto-selected VPN",40000) {
                        vpn()!=null && McrfVpnService.liveConnectionSession()!=null &&
                            McrfVpnService.selectedId==beta.id && action("Отключиться")
                    }
                    val liveVpn=checkNotNull(vpn())
                    val session=checkNotNull(McrfVpnService.liveConnectionSession())
                    val path=origin.path.substringBeforeLast('/')+"/traffic-${theme.key}"
                    Socket().use {socket->
                        await("${theme.key} VPN socket admitted",8000) {
                            check(vpn()==liveVpn&&McrfVpnService.liveConnectionSession()==session)
                            try {liveVpn.bindSocket(socket);true}catch(error:SocketException){
                                if(error.message.orEmpty().let {"EPERM" in it||"ENONET" in it})false else throw error
                            }
                        }
                        socket.soTimeout=6000
                        socket.connect(InetSocketAddress(origin.host,origin.port),6000)
                        socket.getOutputStream().write("GET $path HTTP/1.0\r\nHost: ${origin.host}\r\n\r\n".toByteArray())
                        val reader=socket.getInputStream().bufferedReader()
                        check(reader.readLine()?.startsWith("HTTP/1.0 200")==true)
                        while(!reader.readLine().isNullOrEmpty()) { /* skip origin response headers */ }
                        check(reader.readText()==path)
                    }
                    check(vpn()==liveVpn && McrfVpnService.selectedId==beta.id)
                    if(terminal)await("Terminal active server") {main {texts("terminal-globe").any {it.startsWith(beta.name)}}}
                    else {
                        await("${theme.key} active summary") {main {texts("concept-connection-summary").contains(beta.name)}}
                        await("${theme.key} connected artwork in color") {artColors()?.second?.let {it>20}==true}
                    }
                    capture("${theme.key}-connected")
                    ServerVisibility.update(context,hide=setOf(beta.id))
                    main {host.render()}
                    await("${theme.key} hidden active row") {main {tagged("server-row-${beta.id}")==null}}
                    check(McrfVpnService.selectedId==beta.id && vpn()==liveVpn)
                    if(terminal)await("Terminal hidden active caption") {main {texts("terminal-globe").contains("Активный сервер не отображается в списке")}}
                    main {check(checkNotNull(tagged("concept-connection-action")).performClick())}
                    await("${theme.key} disconnected",20000) {vpn()==null&&!McrfVpnService.hasActiveSession()&&action("Подключиться")}
                    if(terminal)check(main {texts("terminal-globe").contains("Сервер не выбран")}) {
                        "Terminal must clear the hidden-active caption as soon as the disconnected action is shown"
                    }else await("${theme.key} grayscale restored") {artColors()?.let {(unique,color)->unique>20&&color==0}==true}
                    capture("${theme.key}-disconnected")
                    results.add("${theme.key}: ${if(defaultDeadline)"default 7s" else "engine deadline"} real probe Alpha=$aDelay ms Beta=$bDelay ms; auto Beta VPN, routed origin HTTP, hidden active row and disconnect PASS")
                    ServerVisibility.update(context,restore=setOf(beta.id))
                    main {host.finish()}
                    activity=null
                }
            } finally {
                if(McrfVpnService.hasActiveSession()||vpn()!=null) {
                    context.startService(Intent(context,McrfVpnService::class.java).setAction(McrfVpnService.STOP))
                    await("Fixture VPN retirement",20000) {vpn()==null&&!McrfVpnService.hasActiveSession()}
                }
                activity?.let {main {it.finish()}}
                check(!McrfVpnService.hasActiveSession()&&vpn()==null)
                ProfileStore.replaceAll(context,profiles)
                ServerVisibility.update(context,hide=hidden,restore=setOf(alpha.id,beta.id)-hidden)
                check(prefs.edit().clear().apply {preferences.forEach { (key,value)->
                    when(value){
                        is Boolean->putBoolean(key,value)
                        is String->putString(key,value)
                        is Int->putInt(key,value)
                        is Long->putLong(key,value)
                        is Float->putFloat(key,value)
                        is Set<*>->putStringSet(key,value.filterIsInstance<String>().toSet())
                    }
                }}.commit())
            }
            return results.joinToString("\n")
        }
    }
}
