package org.mcrf.client

import android.app.*
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.app.usage.UsageEventsQuery
import android.content.*
import android.content.pm.ServiceInfo
import android.os.*
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject

/** Isolated experiment only. No Accessibility, shell/root, polling alarms or wake locks. */
internal object AnubisUsageObserver {
    const val INTERVAL="anubisUsageIntervalMs"
    @Volatile var running=false
    @Volatile var queries=0L
    @Volatile var cpuNs=0L
    @Volatile var failures=0L
    private val events=ArrayDeque<JSONObject>()
    fun permitted(context:Context):Boolean = context.getSystemService(AppOpsManager::class.java)
        .unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,android.os.Process.myUid(),context.packageName)==AppOpsManager.MODE_ALLOWED
    fun refresh(context:Context){
        if(!BuildConfig.DEBUG || context.packageName!="org.mcrf.client.usagefixture")return
        val needed=permitted(context)&&AnubisRouteAccess.allowed(context)&&AppLaunchGroupsUi.systemLaunchPackages(context).isNotEmpty()
        if(needed&&!running)runCatching {context.startForegroundService(Intent(context,AnubisUsageService::class.java))}
            .onFailure {ClientEvents.record(context,"Anubis","Не удалось запустить наблюдение за приложениями.")}
        else if(!needed&&running)context.stopService(Intent(context,AnubisUsageService::class.java))
    }
    fun settings(activity:MainActivity){
        activity.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS,android.net.Uri.parse("package:${activity.packageName}")))
    }
    @Synchronized fun record(event:JSONObject){
        if(events.size>=128)events.removeFirst()
        events.addLast(event)
    }
    @Synchronized fun metrics(context:Context)=JSONObject().put("queries",queries).put("queryCpuNs",cpuNs)
        .put("failures",failures).put("running",running).put("tunnel",McrfVpnService.ownsSystemTunnel())
        .put("cleanupPending",McrfVpnService.cleanupPending()).put("status",McrfVpnService.status.toString())
        .put("permitted",permitted(context)).put("allowed",AnubisRouteAccess.allowed(context))
        .put("configured",AppLaunchGroupsUi.systemLaunchPackages(context).size)
        .put("intervalMs",context.getSharedPreferences("MainActivity",0).getInt(INTERVAL,100))
        .put("events",JSONArray(events.toList()))
}

class AnubisUsageService:Service(){
    private lateinit var thread:HandlerThread
    private lateinit var worker:Handler
    private val main=Handler(Looper.getMainLooper())
    @Volatile private var ended=false
    @Volatile private var generation=0L
    @Volatile private var screenActive=false
    private var guardAt=0L
    private var lastWall=0L
    private var lastForeground=""
    private data class Foreground(val timeStamp:Long,val packageName:String,val className:String)
    private val consumed=LinkedHashMap<String,Long>()
    private val receiver=object:BroadcastReceiver(){
        override fun onReceive(context:Context,intent:Intent){
            generation++
            worker.removeCallbacksAndMessages(null)
            screenActive=intent.action!=Intent.ACTION_SCREEN_OFF &&
                !getSystemService(KeyguardManager::class.java).isKeyguardLocked
            if(!screenActive){lastForeground="";return}
            worker.post {lastWall=System.currentTimeMillis();poll.run()}
        }
    }
    private val poll=object:Runnable{
        override fun run(){
            if(ended)return
            if(!screenActive)return
            val monotonic=SystemClock.elapsedRealtime()
            if(monotonic>=guardAt){
                guardAt=monotonic+1000L
                if(!getSystemService(PowerManager::class.java).isInteractive||getSystemService(KeyguardManager::class.java).isKeyguardLocked){screenActive=false;return}
                if(!AnubisUsageObserver.permitted(this@AnubisUsageService) ||
                    !AnubisRouteAccess.allowed(this@AnubisUsageService) ||
                    AppLaunchGroupsUi.systemLaunchPackages(this@AnubisUsageService).isEmpty()){
                    main.post {stopSelf()};return
                }
            }
            val epoch=generation
            val now=System.currentTimeMillis()
            val begin=if(lastWall==0L||now<lastWall)now else (lastWall-1000L).coerceAtLeast(0)
            var newest:Foreground?=null
            val cpu=Debug.threadCpuTimeNanos()
            try{
                val usage=getSystemService(UsageStatsManager::class.java)
                val stream=if(Build.VERSION.SDK_INT>=35)
                    usage.queryEvents(UsageEventsQuery.Builder(begin,now).setEventTypes(UsageEvents.Event.ACTIVITY_RESUMED).build())
                    else usage.queryEvents(begin,now)
                AnubisUsageObserver.queries++
                if(stream!=null){
                    val event=UsageEvents.Event()
                    while(stream.hasNextEvent()){
                        stream.getNextEvent(event)
                        if(event.eventType!=UsageEvents.Event.ACTIVITY_RESUMED || event.packageName.isNullOrEmpty() || event.className.isNullOrEmpty())continue
                        val identity="${event.timeStamp}:${event.packageName}:${event.className}"
                        if(consumed.put(identity,event.timeStamp)!=null)continue
                        // Keep the newest foreground transition; never apply an obsolete open event after a newer app.
                        if(newest==null||event.timeStamp>=newest!!.timeStamp){
                            newest=Foreground(event.timeStamp,event.packageName,event.className)
                        }
                    }
                }
                lastWall=now
                consumed.entries.removeAll {it.value<now-3000L}
            }catch(_:SecurityException){
                AnubisUsageObserver.failures++;main.post {stopSelf()};return
            }catch(_:RuntimeException){
                AnubisUsageObserver.failures++
            }finally {AnubisUsageObserver.cpuNs+=Debug.threadCpuTimeNanos()-cpu}
            newest?.let {event->
                if(event.packageName!=lastForeground){
                    lastForeground=event.packageName
                    main.post {
                        if(ended||generation!=epoch||!getSystemService(PowerManager::class.java).isInteractive||
                            getSystemService(KeyguardManager::class.java).isKeyguardLocked||!AnubisUsageObserver.permitted(this@AnubisUsageService))return@post
                        val mode=AppLaunchGroupsUi.modeFor(this@AnubisUsageService,event.packageName)
                        val before=McrfVpnService.ownsSystemTunnel()
                        val received=SystemClock.elapsedRealtime()
                        val record=JSONObject().put("eventWall",event.timeStamp).put("detectedWall",System.currentTimeMillis())
                            .put("eventDelayMs",(System.currentTimeMillis()-event.timeStamp).coerceAtLeast(0)).put("targetRule",mode?.name?:"none")
                            .put("beforeTunnel",before)
                        AnubisLaunchObserver.onWindow(this@AnubisUsageService,event.packageName,event.className)
                        if(mode!=null){
                            fun completed():Boolean=if(mode.withVpn)McrfVpnService.ownsSystemTunnel()&&ConnectionPresentation.connected(McrfVpnService.status)
                                else !McrfVpnService.ownsSystemTunnel()&&!McrfVpnService.cleanupPending()
                            val watch=object:Runnable{
                                override fun run(){
                                    if(ended||generation!=epoch)return
                                    if(completed()||SystemClock.elapsedRealtime()-received>10_000L){
                                        record.put("completed",completed()).put("transitionMs",SystemClock.elapsedRealtime()-received)
                                            .put("totalMs",System.currentTimeMillis()-event.timeStamp)
                                        AnubisUsageObserver.record(record)
                                    }else main.postDelayed(this,10L)
                                }
                            }
                            main.post(watch)
                        }
                    }
                }
            }
            if(!ended&&generation==epoch){
                val interval=getSharedPreferences("MainActivity",0).getInt(AnubisUsageObserver.INTERVAL,100).coerceIn(50,1000)
                worker.postDelayed(this,interval.toLong())
            }
        }
    }
    override fun onCreate(){
        super.onCreate()
        check(BuildConfig.DEBUG&&packageName=="org.mcrf.client.usagefixture")
        thread=HandlerThread("anubis-usage",android.os.Process.THREAD_PRIORITY_BACKGROUND).apply {start()}
        worker=Handler(thread.looper)
        registerReceiver(receiver,IntentFilter().apply {addAction(Intent.ACTION_SCREEN_OFF);addAction(Intent.ACTION_SCREEN_ON);addAction(Intent.ACTION_USER_PRESENT)})
        val notifications=getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(NotificationChannel("anubis-usage","Переключение VPN для приложений",NotificationManager.IMPORTANCE_LOW))
        val launch=PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE)
        val notification=Notification.Builder(this,"anubis-usage").setSmallIcon(R.drawable.mcrf_logo)
            .setContentTitle("MCRF · переключение VPN").setContentText("Наблюдение за выбранными приложениями при включённом экране")
            .setContentIntent(launch).setOngoing(true).build()
        if(Build.VERSION.SDK_INT>=34)startForeground(94,notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)else startForeground(94,notification)
        AnubisUsageObserver.running=true
        screenActive=getSystemService(PowerManager::class.java).isInteractive&&!getSystemService(KeyguardManager::class.java).isKeyguardLocked
        worker.post(poll)
    }
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int=START_NOT_STICKY
    override fun onBind(intent:Intent?)=null
    override fun onDestroy(){
        ended=true;generation++;AnubisUsageObserver.running=false
        unregisterReceiver(receiver);worker.removeCallbacksAndMessages(null);main.removeCallbacksAndMessages(null)
        thread.quitSafely();super.onDestroy()
    }
}

/** Explicit test entry point exists only in the separate, debuggable experiment package. */
class AnubisUsageFixtureActivity:Activity(){
    override fun onCreate(state:Bundle?){
        super.onCreate(state)
        check(BuildConfig.DEBUG&&packageName=="org.mcrf.client.usagefixture")
        val preferences=getSharedPreferences("MainActivity",0)
        when(intent.getStringExtra("command")){
            "configure"->{
                val target=intent.getStringExtra("target")?:"com.sec.android.app.popupcalculator"
                val mode=intent.getStringExtra("mode")?:"WITHOUT_VPN"
                check(mode in setOf("WITH_VPN","WITHOUT_VPN"))
                val edit=preferences.edit()
                AppLaunchGroupsUi.Mode.entries.forEach {edit.putString(it.key,if(it.name==mode)JSONArray(listOf(target)).toString() else "[]")}
                edit.putInt(AnubisUsageObserver.INTERVAL,intent.getIntExtra("interval",100).coerceIn(50,1000)).commit()
                Handler(Looper.getMainLooper()).postDelayed({AnubisUsageObserver.refresh(this);finish()},350)
                return
            }
            "start"->{
                McrfQuickTile.executeInOrder {
                    runCatching {
                        val store=Connections(this).apply {load()}
                        if(store.entries().isEmpty())store.add("socks://127.0.0.1:19080#Local-Control-Test")
                        McrfQuickTile.startServer(this,store.entries().first(),true)
                    }.onFailure {java.io.File(filesDir,"usage-start-error.txt").writeText(it.javaClass.simpleName+":"+it.message.orEmpty().take(160))}
                }
            }
            "stop"->startService(Intent(this,McrfVpnService::class.java).setAction(McrfVpnService.STOP))
            "metrics"->java.io.File(filesDir,"usage-metrics.json").writeText(AnubisUsageObserver.metrics(this).toString())
            "seedInviteGroup"->{
                val store=Connections(this).apply {load()}
                store.replaceInvite(ServerImport.read("socks://127.0.0.2:19081#Invite-Control-Test"),emptyMap(),emptyMap())
            }
            "benchHelp"->{
                val coldStarted=SystemClock.elapsedRealtimeNanos()
                HelpCatalogue.search("dns")
                val coldMs=(SystemClock.elapsedRealtimeNanos()-coldStarted)/1_000_000.0
                val measurements=JSONArray()
                listOf("нр раббчтает апв6","не грузит сайт","подпсика","подписка 403","не работает vpn","doh bootstrap").forEach {query->
                    val started=SystemClock.elapsedRealtimeNanos()
                    val hits=HelpCatalogue.search(query)
                    measurements.put(JSONObject().put("ms",(SystemClock.elapsedRealtimeNanos()-started)/1_000_000.0)
                        .put("first",hits.firstOrNull()?.article?.id.orEmpty()))
                }
                java.io.File(filesDir,"help-benchmark.json").writeText(JSONObject().put("count",HelpCatalogue.articles.size)
                    .put("phrases",HelpCatalogue.articles.sumOf {it.phrases.size}).put("coldMs",coldMs).put("results",measurements).toString())
            }
            "ui"->{
                val edit=preferences.edit().putBoolean(EdgePanelAppearance.HIDDEN,false).putFloat("edgeY",.5f)
                intent.getStringExtra("theme")?.let {key->
                    require(HomeUiTheme.Mode.entries.any {it.key==key})
                    edit.putString(HomeUiTheme.MODE_KEY,key).putString("theme",if(key=="light")"light"else"dark")
                }
                intent.getStringExtra("experience")?.let {key->
                    require(ExperienceMode.entries.any {it.id==key});edit.putString(ExperienceModeStore.KEY,key)
                }
                check(edit.commit())
            }
            "settings"->startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS,android.net.Uri.parse("package:$packageName")))
            "vpnPermission"->android.net.VpnService.prepare(this)?.let {startActivityForResult(it,47);return}
        }
        finish()
    }
    override fun onActivityResult(request:Int,result:Int,data:Intent?){super.onActivityResult(request,result,data);finish()}
}
