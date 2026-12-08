package org.mcrf.client

import android.animation.ValueAnimator
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.RippleDrawable
import android.os.SystemClock
import android.text.TextUtils
import android.view.HapticFeedbackConstants
import android.view.animation.PathInterpolator
import android.widget.Button

/** The progress fill uses the existing button surface in both transitional states. */
internal class ExpressivePowerButton(private val activity:MainActivity, toggleConnection:()->Unit=activity::toggleConnection):Button(activity) {
    enum class Phase(val transitioning:Boolean,val tonal:Boolean) {
        IDLE(false,false), STARTING(true,true), CONNECTED(false,false), STOPPING(true,true), PAUSED(false,true);

        companion object {
            fun from(connected:Boolean,starting:Boolean,stopping:Boolean,active:Boolean)=when {
                stopping->STOPPING
                starting->STARTING
                connected->CONNECTED
                active->PAUSED
                else->IDLE
            }
        }
    }

    private enum class Label(val value:String) {
        START("Подключиться"), STOP("Отключить")
    }

    private data class MeasuredLabel(val text:String,val width:Float)

    private val progressClip=Path()
    private val waveFill=Path()
    private val progressPaint=Paint(Paint.ANTI_ALIAS_FLAG)
    private var waveGradient:LinearGradient?=null
    private var waveGradientKey=0
    private val buttonRadius=activity.dp(32).toFloat()
    private val play=context.getDrawable(R.drawable.melodico_play)?.mutate()
    private val surface=DashboardUi.surface(activity,Loft.ACCENT,32)
    private val easing=PathInterpolator(.23f,1f,.32f,1f)
    private val playSize=activity.dp(26)
    private val playGap=activity.dp(10)
    private val labelOpacity=FloatArray(Label.entries.size) {if(it==Label.START.ordinal)1f else 0f}
    private var measuredLabels=emptyList<MeasuredLabel>()
    private var measuredWidth=-1
    private var measuredTypeface:Typeface?=null
    private var measuredTextSize=0f
    private var phase:Phase?=null
    private var indicatorOpacity=0f
    private var indicatorStopping=false
    private var animation:ValueAnimator?=null
    private var autonomousMotion=false
    private var contentColor=Loft.onAccent()
    private var fillColor=Loft.ACCENT
    private var strokeStart=0L
    private var progressFrom=0f

    init {
        tag="dashboard-vpn-power"
        isAllCaps=false
        textSize=16f
        typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
        maxLines=1
        setPaddingRelative(activity.dp(24),0,activity.dp(24),0)
        backgroundTintList=null
        stateListAnimator=null
        background=RippleDrawable(ColorStateList.valueOf(Loft.ripple()),surface,DashboardUi.surface(activity,Color.WHITE,32))
        play?.setTint(contentColor)
        setOnClickListener {performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);toggleConnection()}
    }

    fun submit(next:Phase,enabled:Boolean,hasServer:Boolean,modeVpn:Boolean) {
        val previous=phase
        phase=next
        val available=enabled&&(hasServer||next!=Phase.IDLE)
        if(isEnabled!=available)isEnabled=available
        val buttonAlpha=if(available||next.transitioning||next==Phase.STOPPING)1f else .48f
        if(alpha!=buttonAlpha)alpha=buttonAlpha
        val description=when(next) {
            Phase.IDLE->if(modeVpn)"Подключить VPN"else "Включить прокси"
            Phase.STARTING->"Подключение…"
            Phase.STOPPING->"Отключение…"
            Phase.PAUSED,Phase.CONNECTED->if(modeVpn)"Отключить VPN"else "Выключить прокси"
        }
        if(contentDescription!=description)contentDescription=description
        refreshMotion()
        if(previous==next)return

        val nextLabel=labelFor(next)

        val nextFill=DashboardUi.wallpaperSurface(activity,if(next.tonal)Loft.selection()else Loft.ACCENT)
        val nextContent=if(next.tonal)Loft.INK else Loft.onAccent()
        val nextOpacity=if(next.transitioning)1f else 0f
        if(next.transitioning&&previous!=next) {
            val now=SystemClock.uptimeMillis()
            progressFrom=if(previous?.transitioning==true)progressAt(now)
                else if(next==Phase.STOPPING)1f else 0f
            strokeStart=now
            indicatorStopping=next==Phase.STOPPING
        }
        animation?.cancel()
        animation=null
        val fromOpacity=labelOpacity.copyOf()
        if(previous==null||!autonomousMotion||!isLaidOut) {
            paintFrame(nextOpacity,nextFill,nextContent,nextLabel,fromOpacity,1f)
            return
        }
        val fromIndicator=indicatorOpacity
        val fromFill=fillColor
        val fromContent=contentColor
        animation=ValueAnimator.ofFloat(0f,1f).apply {
            duration=if(next.transitioning)240L else 220L
            interpolator=easing
            addUpdateListener {frame->
                val fraction=frame.animatedValue as Float
                val exiting=nextLabel!=null&&fromIndicator>.001f
                val fillFraction=if(exiting)(fraction/.65f).coerceAtMost(1f) else fraction
                val labelFraction=if(exiting)((fraction-.65f)/.35f).coerceAtLeast(0f) else fraction
                paintFrame(mix(fromIndicator,nextOpacity,fillFraction),
                    blend(fromFill,nextFill,fraction),blend(fromContent,nextContent,fraction),
                    nextLabel,fromOpacity,labelFraction)
            }
            start()
        }
    }

    private fun mix(from:Float,to:Float,fraction:Float)=from+(to-from)*fraction

    private fun blend(from:Int,to:Int,fraction:Float):Int {
        if(from==to)return from
        val tint=Loft.mix(from,to,fraction)
        val alpha=(mix(Color.alpha(from).toFloat(),Color.alpha(to).toFloat(),fraction)+.5f).toInt()
        return (tint and 0xffffff) or (alpha shl 24)
    }

    private fun paintFrame(opacity:Float,color:Int,content:Int,targetLabel:Label?,
        fromOpacity:FloatArray,fraction:Float) {
        indicatorOpacity=opacity
        for(index in labelOpacity.indices) {
            labelOpacity[index]=mix(fromOpacity[index],if(index==targetLabel?.ordinal)1f else 0f,fraction)
        }
        if(fillColor!=color) {
            fillColor=color
            surface.setColor(color)
        }
        if(contentColor!=content) {
            contentColor=content
            play?.setTint(content)
        }
        invalidate()
    }

    override fun onWindowFocusChanged(hasWindowFocus:Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        refreshMotion()
    }

    override fun onVisibilityAggregated(isVisible:Boolean) {
        super.onVisibilityAggregated(isVisible)
        refreshMotion()
    }

    override fun onDetachedFromWindow() {
        animation?.end()
        animation=null
        autonomousMotion=false
        super.onDetachedFromWindow()
    }

    private fun refreshMotion() {
        val available=isAttachedToWindow&&isShown&&windowVisibility==VISIBLE&&hasWindowFocus()&&
            DashboardUi.motionEnabled(context)
        if(available==autonomousMotion)return
        autonomousMotion=available
        if(available) {
            invalidate()
        }else if(animation?.isRunning==true)animation?.end()
    }

    override fun onDraw(canvas:Canvas) {
        val hasProgress=indicatorOpacity>.001f
        if(hasProgress)drawIndicator(canvas)
        val transitioning=phase?.transitioning==true
        if(transitioning&&autonomousMotion&&SystemClock.uptimeMillis()-strokeStart<progressDuration())
            postInvalidateOnAnimation()
        if(transitioning||hasProgress)return
        measureLabels()
        for(label in Label.entries) {
            val opacity=labelOpacity[label.ordinal]
            if(opacity>.001f)drawLabel(canvas,label,measuredLabels[label.ordinal],opacity)
        }
    }

    override fun onSizeChanged(width:Int,height:Int,oldWidth:Int,oldHeight:Int) {
        super.onSizeChanged(width,height,oldWidth,oldHeight)
        progressClip.rewind()
        val radius=minOf(buttonRadius,height/2f)
        progressClip.addRoundRect(0f,0f,width.toFloat(),height.toFloat(),radius,radius,Path.Direction.CW)
    }

    private fun progressDuration()=if(indicatorStopping)380L else 680L

    private fun progressAt(now:Long):Float {
        val elapsed=(now-strokeStart).coerceAtLeast(0)
        val fraction=(elapsed.toFloat()/progressDuration()).coerceIn(0f,1f)
        val destination=if(indicatorStopping)0f else 1f
        val sweep=fraction*fraction*(3f-2f*fraction)
        return mix(progressFrom,destination,sweep)
    }

    private fun drawIndicator(canvas:Canvas) {
        val filled=if(autonomousMotion)progressAt(SystemClock.uptimeMillis())
            else if(indicatorStopping).28f else .72f
        val rtl=layoutDirection==LAYOUT_DIRECTION_RTL
        val edge=if(rtl)width*(1f-filled) else width*filled
        val accent=Loft.ACCENT
        val track=Loft.mix(Loft.SURFACE,Loft.selection(),.30f)
        val start=Loft.mix(accent,Loft.SURFACE,.22f)
        val end=Loft.mix(accent,Loft.INK,.16f)
        canvas.save()
        canvas.clipPath(progressClip)
        progressPaint.color=track
        progressPaint.alpha=(indicatorOpacity*255).toInt()
        canvas.drawRect(0f,0f,width.toFloat(),height.toFloat(),progressPaint)
        if(filled>0f) {
            val key=(((width*31+height)*31+start)*31+end)*31+if(rtl)1 else 0
            if(waveGradient==null||key!=waveGradientKey){
                waveGradientKey=key
                val origin=if(rtl)width.toFloat()else 0f
                val target=if(rtl)0f else width.toFloat()
                waveGradient=LinearGradient(origin,0f,target,0f,
                    intArrayOf(start,accent,end),floatArrayOf(0f,.65f,1f),Shader.TileMode.CLAMP)
            }
            waveFill.rewind()
            val h=height.toFloat()
            val origin=if(rtl)width.toFloat() else 0f
            val amplitude=minOf(h*.25f,width*filled,width*(1f-filled))*(if(rtl)-1 else 1)
            waveFill.moveTo(origin,0f)
            waveFill.lineTo(edge,0f)
            waveFill.cubicTo(edge+amplitude, h*.20f,edge+amplitude,h*.30f,edge,h*.50f)
            waveFill.cubicTo(edge-amplitude,h*.70f,edge-amplitude,h*.80f,edge,h)
            waveFill.lineTo(origin,h)
            waveFill.close()
            progressPaint.shader=waveGradient
            progressPaint.alpha=(indicatorOpacity*255).toInt()
            canvas.drawPath(waveFill,progressPaint)
            progressPaint.shader=null
        }
        canvas.restore()
    }

    private fun measureLabels() {
        val available=width-paddingLeft-paddingRight
        if(measuredWidth==available&&measuredTypeface===typeface&&measuredTextSize==textSize)return
        measuredWidth=available
        measuredTypeface=typeface
        measuredTextSize=textSize
        measuredLabels=Label.entries.map {label->
            val allowance=available-(if(label==Label.START)playSize+playGap else 0)
            val value=TextUtils.ellipsize(label.value,paint,allowance.coerceAtLeast(0).toFloat(),
                TextUtils.TruncateAt.END).toString()
            MeasuredLabel(value,paint.measureText(value))
        }
    }

    private fun drawLabel(canvas:Canvas,label:Label,measured:MeasuredLabel,labelAlpha:Float) {
        val iconSize=if(label==Label.START)playSize else 0
        val gap=if(iconSize==0)0 else playGap
        val left=(width-measured.width-iconSize-gap)/2f
        val rtl=layoutDirection==LAYOUT_DIRECTION_RTL
        val mid=height/2f
        if(iconSize>0) {
            val x=(if(rtl)left+measured.width+gap else left).toInt()
            val y=(mid-iconSize/2f).toInt()
            play?.alpha=(labelAlpha*255).toInt()
            play?.setBounds(x,y,x+iconSize,y+iconSize)
            play?.draw(canvas)
        }
        val oldColor=paint.color
        paint.color=ExpressiveBackdrop.withOpacity(contentColor,(labelAlpha*100).toInt())
        canvas.drawText(measured.text,if(rtl)left else left+iconSize+gap,mid-(paint.ascent()+paint.descent())/2f,paint)
        paint.color=oldColor
    }

    private fun labelFor(phase:Phase)=when(phase) {
        Phase.CONNECTED,Phase.PAUSED->Label.STOP
        Phase.STARTING,Phase.STOPPING->null
        else->Label.START
    }
}
