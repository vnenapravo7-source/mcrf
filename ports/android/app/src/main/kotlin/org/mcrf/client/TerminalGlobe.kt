package org.mcrf.client

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.DashPathEffect
import android.graphics.Path
import android.graphics.Region
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.min

internal object TerminalGlobeProjection {
    private val slots=listOf(.28f to .30f,.50f to .20f,.71f to .31f,.38f to .53f,.62f to .54f)
    val capacity:Int get()=slots.size

    fun radius(width:Int,height:Int)=min(width,height)*.41f

    fun markerCenter(width:Int,height:Int,index:Int):Pair<Float,Float> {
        val radius=radius(width,height)
        val (x,y)=slots[index]
        return (width/2f+(2*x-1)*radius) to (height/2f+(2*y-1)*radius)
    }
}

/** Server positions are visual slots, not geographic locations. */
internal class TerminalGlobe(private val host:MainActivity):LinearLayout(host) {
    private val stage=FrameLayout(host)
    private val caption=TextView(host)
    private var ids:List<String> = emptyList()
    private var lastRefresh=0L
    private var lastSelected:String?=null
    private var lastProbing=false
    private var lastSectionWhitelists:Boolean?=null
    private var lastConnected:Boolean?=null
    private val markers=mutableMapOf<String,View>()
    private val targets=mutableListOf<View>()
    private val restartPulses=Runnable {if(isAttachedToWindow&&isShown)startPulses()}
    init {
        orientation=VERTICAL;tag="terminal-globe";contentDescription="Схематический глобус серверов, расположение точек условное"
        stage.addView(object:View(host) {
            private val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply {color=Loft.ACCENT;style=Paint.Style.STROKE;strokeWidth=host.dp(1).toFloat();pathEffect=DashPathEffect(floatArrayOf(host.dp(2).toFloat(),host.dp(2).toFloat()),0f)}
            private val land=Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color=Loft.ACCENT
                strokeWidth=host.dp(2).coerceAtLeast(2).toFloat()
                strokeCap=Paint.Cap.ROUND
            }
            private var points=FloatArray(0)
            private val continents=listOf(
                floatArrayOf(-.95f,-.42f,-.75f,-.75f,-.42f,-.68f,-.25f,-.48f,-.42f,-.22f,-.57f,-.15f,-.68f,.03f,-.82f,-.15f),
                floatArrayOf(-.58f,.02f,-.35f,.04f,-.18f,.24f,-.22f,.46f,-.37f,.78f,-.49f,.50f),
                floatArrayOf(-.10f,-.50f,.14f,-.67f,.52f,-.68f,.86f,-.42f,.74f,-.12f,.45f,-.08f,.30f,.02f,.10f,-.14f,-.08f,-.15f),
                floatArrayOf(-.08f,-.05f,.24f,-.04f,.36f,.20f,.22f,.58f,.05f,.62f,-.08f,.28f),
                floatArrayOf(.48f,.42f,.75f,.39f,.83f,.62f,.60f,.70f))
            override fun onSizeChanged(width:Int,height:Int,oldWidth:Int,oldHeight:Int) {
                super.onSizeChanged(width,height,oldWidth,oldHeight)
                val radius=TerminalGlobeProjection.radius(width,height)
                val x=width/2f
                val y=height/2f
                val clip=Region((x-radius).toInt(),(y-radius).toInt(),(x+radius).toInt()+1,(y+radius).toInt()+1)
                val region=Region()
                continents.forEach {points->
                    val path=Path();path.moveTo(x+points[0]*radius,y+points[1]*radius)
                    for(i in 2 until points.size step 2)path.lineTo(x+points[i]*radius,y+points[i+1]*radius)
                    path.close();val part=Region();part.setPath(path,clip);region.op(part,Region.Op.UNION)
                }
                val step=host.dp(3).coerceAtLeast(2)
                points=buildList {
                    for(py in (y-radius).toInt()..(y+radius).toInt() step step)
                        for(px in (x-radius).toInt()..(x+radius).toInt() step step)
                            if(region.contains(px,py)){add(px.toFloat());add(py.toFloat())}
                }.toFloatArray()
            }
            override fun onDraw(canvas:Canvas) {
                val radius=TerminalGlobeProjection.radius(width,height)
                val x=width/2f
                val y=height/2f
                if(points.isNotEmpty())canvas.drawPoints(points,land)
                canvas.drawCircle(x,y,radius,paint)
                canvas.drawOval(x-radius*.48f,y-radius,x+radius*.48f,y+radius,paint)
                canvas.drawOval(x-radius*.78f,y-radius,x+radius*.78f,y+radius,paint)
                canvas.drawLine(x-radius,y,x+radius,y,paint)
                canvas.drawOval(x-radius,y-radius*.48f,x+radius,y+radius*.48f,paint)
                canvas.drawLine(x,y-radius,x,y+radius,paint)
            }
        },FrameLayout.LayoutParams(-1,-1))
        stage.addOnLayoutChangeListener {_,_,_,_,_,_,_,_,_->placeTargets()}
        addView(stage,LayoutParams(-1,host.dp(190)))
        addView(host.text("Положение точек условное",11,Loft.MUTED),LayoutParams(-1,-2))
        caption.setTextColor(Loft.INK);caption.textSize=13f;caption.setPadding(0,host.dp(8),0,host.dp(8));caption.accessibilityLiveRegion=View.ACCESSIBILITY_LIVE_REGION_POLITE
        addView(caption,LayoutParams(-1,-2))
    }
    fun shouldRefresh(now:Long,selected:String?,probing:Boolean,whitelists:Boolean,connected:Boolean):Boolean {
        if(selected==lastSelected&&probing==lastProbing&&whitelists==lastSectionWhitelists&&connected==lastConnected&&now-lastRefresh<750)return false
        lastSelected=selected;lastProbing=probing;lastSectionWhitelists=whitelists;lastConnected=connected;lastRefresh=now;return true
    }
    fun refresh(entries:List<ServerImport.Server>,connected:Boolean) {
        val selectedEntry=if(connected)entries.firstOrNull {it.id==McrfVpnService.selectedId}
            else host.findSelected()?.takeIf {chosen->entries.any {it.id==chosen.id}}
        val capacity=TerminalGlobeProjection.capacity
        val visible=if(selectedEntry!=null&&entries.indexOfFirst {it.id==selectedEntry.id}>=capacity)
            entries.take(capacity-1)+selectedEntry else entries.take(capacity)
        val next=visible.map {it.id}
        if(next!=ids){
            stopPulses()
            targets.forEach(stage::removeView);targets.clear();markers.clear();ids=next
            visible.forEachIndexed {index,entry->
                val dot=View(host).apply {importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO}
                val target=FrameLayout(host).apply {
                    isFocusable=true;isClickable=true
                    addView(dot,FrameLayout.LayoutParams(host.dp(7),host.dp(7),Gravity.CENTER))
                    setOnClickListener {host.select(entry.id)}
                }
                stage.addView(target,FrameLayout.LayoutParams(host.dp(48),host.dp(48)))
                targets.add(target)
                markers[entry.id]=dot
            }
            stage.post {if(stage.isAttachedToWindow)placeTargets()}
            schedulePulses()
        }
        val selected=selectedEntry
        visible.forEachIndexed {index,entry->targets[index].apply {
            isSelected=entry.id==selected?.id
            val label="Выбрать сервер ${ServerDisplay.name(entry)}"
            if(contentDescription!=label)contentDescription=label
        }}
        markers.forEach {(id,dot)->
            val highlighted=id==selected?.id
            if(dot.background==null||dot.isSelected!=highlighted){
                dot.isSelected=highlighted
                dot.background=GradientDrawable().apply {
                    shape=GradientDrawable.OVAL
                    setColor(Loft.ACCENT)
                    if(highlighted)setStroke(host.dp(2),Loft.INK)
                }
            }
        }
        var probesUnavailable=false
        val saved=try {selected?.let {host.catalogue.presentationProbeDelay(it.id)}}
            catch(_:Exception){probesUnavailable=true;null}
        val current=selected?.let {ProbeCoordinator.measurements?.results?.get(it.id)}
        val delayLabel=if(probesUnavailable&&current==null)"Не удалось прочитать замер" else PingStatus.label(current?:saved)
        val label=selected?.let {"${ServerDisplay.name(it)} · $delayLabel"}
            ?:if(connected)"Активный сервер не отображается в списке" else "Сервер не выбран"
        if(caption.text!=label)caption.text=label
    }
    private fun placeTargets() {
        if(stage.width==0||stage.height==0)return
        val halfTarget=host.dp(48)/2f
        targets.forEachIndexed {index,target->
            val (x,y)=TerminalGlobeProjection.markerCenter(stage.width,stage.height,index)
            target.translationX=x-halfTarget
            target.translationY=y-halfTarget
        }
    }
    private fun startPulses() {
        stopPulses()
        if(!motionStyleAnimationsEnabled(host)){markers.values.forEach {it.alpha=1f};return}
        markers.values.forEachIndexed {index,dot->
            val pulse=object:Runnable {
                override fun run(){if(!dot.isAttachedToWindow||dot.windowVisibility!=VISIBLE||!dot.isShown)return;dot.animate().alpha(if(dot.alpha<.7f)1f else .35f).setDuration(1000L+index*120L).withEndAction(this).start()}
            }
            pulse.run()
        }
    }
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        schedulePulses()
    }
    override fun onWindowVisibilityChanged(visibility:Int) {
        super.onWindowVisibilityChanged(visibility)
        if(visibility==VISIBLE)schedulePulses() else stopPulses()
    }
    override fun onDetachedFromWindow() {
        stopPulses()
        super.onDetachedFromWindow()
    }
    private fun schedulePulses(){
        removeCallbacks(restartPulses)
        if(isAttachedToWindow)post(restartPulses)
    }
    private fun stopPulses(){
        removeCallbacks(restartPulses)
        markers.values.forEach {it.animate().withEndAction(null).cancel();it.alpha=1f}
    }
}
