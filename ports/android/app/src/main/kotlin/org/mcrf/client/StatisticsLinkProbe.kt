package org.mcrf.client

import android.os.SystemClock
import android.view.View
import kotlin.math.roundToInt

internal data class StatisticsRoute(val ownerId:Long,val epoch:Long,val generation:Long,val serverId:String,val path:DiagnosticPath)

/** HTTPS observations on the active MCRF path, collected only on the visible Stats screen. */
internal class StatisticsLinkProbe(
    private val view:View,
    private val history:LinkProbeHistory,
    private val update:()->Unit
) {
    private val target=checkNotNull(ServiceTestCatalog.find("google-site"))
    private val main=android.os.Handler(android.os.Looper.getMainLooper())
    private var route:StatisticsRoute?=null
    private var cancellation:DiagnosticCancellation?=null
    private var pending=false
    private var nextAt=0L
    private val scheduled=Runnable {
        pending=false
        start()
    }
    var supported=true
        private set
    val running get()=cancellation!=null
    val observations get()=history.recent(SystemClock.elapsedRealtime())
    private fun visible()=view.isAttachedToWindow&&view.isShown&&view.windowVisibility==View.VISIBLE&&view.hasWindowFocus()

    fun sync() {
        val next=McrfVpnService.statisticsRoute()
        if(next!=route) {
            stop()
            history.select(next)
            route=next
            supported=true
            nextAt=SystemClock.elapsedRealtime()+INITIAL_MS
        }
        if(!visible()||next==null) {
            stop()
            return
        }
        if(next.path==DiagnosticPath.DIRECT&&android.os.Build.VERSION.SDK_INT<30) {
            supported=false
            return
        }
        if(!pending&&!running) {
            pending=true
            view.postDelayed(scheduled,(nextAt-SystemClock.elapsedRealtime()).coerceAtLeast(0))
        }
    }

    fun stop(){
        view.removeCallbacks(scheduled)
        pending=false
        val old=cancellation
        cancellation=null
        old?.cancel()
    }

    private fun start() {
        val current=route?:return
        if(!visible()||McrfVpnService.statisticsRoute()!=current||running)return
        val application=view.context.applicationContext
        val token=DiagnosticCancellation(4500)
        cancellation=token
        val began=SystemClock.elapsedRealtime()
        update()
        Thread({
            val probe=runCatching {
                if(current.path==DiagnosticPath.DIRECT)RealServiceProbe.captureSystemVpn(application)
                else RealServiceProbe.capture(application).takeIf {it.available(DiagnosticPath.CURRENT_MCRF)}
            }.getOrNull()
            val outcome=probe?.let {DiagnosticsPipeline(it).execute(DiagnosticRequest(target,current.path),token)}
            val stillBound=probe?.live(current.path)==true
            token.cancel()
            main.post {
                if(cancellation!==token)return@post
                cancellation=null
                if(visible()&&McrfVpnService.statisticsRoute()==current) {
                    supported=probe!=null
                    if(stillBound&&outcome!=null)history.record(SystemClock.elapsedRealtime(),outcome)
                    nextAt=began+INTERVAL_MS
                    update()
                }
                sync()
            }
        },"mcrf-stats-link-check").apply {isDaemon=true}.start()
    }

    companion object {
        private const val INITIAL_MS=5000L
        private const val INTERVAL_MS=15000L
    }
}

internal class LinkProbeHistory {
    data class Sample(val at:Long,val missed:Boolean,val delayMs:Long?)
    private val samples=ArrayDeque<Sample>()
    private var route:StatisticsRoute?=null

    fun select(next:StatisticsRoute?) {
        if(next==null||route==next)return
        samples.clear()
        route=next
    }

    fun record(at:Long,result:DiagnosticResult) {
        val sample=when {
            result.state==DiagnosticState.AVAILABLE->Sample(at,false,result.elapsedMs)
            result.state==DiagnosticState.ERROR&&result.issue in measuredFailures->Sample(at,true,null)
            else->return
        }
        samples.addLast(sample)
        while(samples.size>60||samples.first().at<at-WINDOW_MS)samples.removeFirst()
    }

    fun recent(now:Long)=samples.filter {it.at in (now-WINDOW_MS)..now}

    companion object {
        const val WINDOW_MS=900_000L
        private val measuredFailures=setOf(DiagnosticIssue.NO_ADDRESS,DiagnosticIssue.DNS_FAILED,
            DiagnosticIssue.CONNECT_FAILED,DiagnosticIssue.TLS_FAILED,DiagnosticIssue.HTTP_REJECTED,DiagnosticIssue.TIMEOUT)
        fun percent(samples:List<Sample>)=(100.0*samples.count {it.missed}/samples.size.coerceAtLeast(1)).roundToInt()
    }
}
