package org.mcrf.client

import android.animation.ValueAnimator
import android.content.Context
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.LinearLayout
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Moves and resizes the actual pill views, keeping backdrop pixels anchored to the page. */
internal class ExpressiveNavigationBar(context:Context):LinearLayout(context) {
    data class Slot(val left:Int,val top:Int,val right:Int,val bottom:Int) {
        fun interpolate(end:Slot,fraction:Float)=Slot(
            between(left,end.left,fraction),between(top,end.top,fraction),
            between(right,end.right,fraction),between(bottom,end.bottom,fraction),
        )

        private fun between(start:Int,end:Int,fraction:Float)=(start+(end-start)*fraction).roundToInt()
    }

    data class Geometry(val width:Int,val rtl:Boolean,val first:Slot,val second:Slot)

    private var start:Geometry?=null
    private var target:Geometry?=null
    private var animator:ValueAnimator?=null
    private var fraction=0f

    fun geometry():Geometry? {
        if(width<=0||childCount!=2)return null
        val first=getChildAt(0)
        val second=getChildAt(1)
        if(first.width<=0||second.width<=0)return null
        fun slot(view:View)=Slot(view.left,view.top,view.right,view.bottom)
        return Geometry(width,layoutDirection==LAYOUT_DIRECTION_RTL,slot(first),slot(second))
    }

    fun transitionFrom(geometry:Geometry?) {
        stop()
        start=geometry
    }

    override fun onLayout(changed:Boolean,left:Int,top:Int,right:Int,bottom:Int) {
        super.onLayout(changed,left,top,right,bottom)
        val origin=start?:return
        val end=geometry()
        if(end==null||origin.width!=end.width||origin.rtl!=end.rtl||origin==end||!DashboardUi.motionEnabled(context)) {
            stop()
            return
        }
        target=end
        applyGeometry(origin,end,fraction)
        if(animator==null)animator=ValueAnimator.ofFloat(0f,1f).apply {
            duration=DURATION_MS
            interpolator=LinearInterpolator()
            addUpdateListener {frame->
                val progress=frame.animatedValue as Float
                fraction=springFraction(progress)
                target?.let {applyGeometry(origin,it,fraction)}
                if(progress>=1f) {start=null;target=null;animator=null}
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    private fun stop() {
        animator?.cancel()
        animator=null
        start=null
        target=null
        fraction=0f
    }

    private fun applyGeometry(origin:Geometry,end:Geometry,fraction:Float) {
        place(getChildAt(0),origin.first.interpolate(end.first,fraction))
        place(getChildAt(1),origin.second.interpolate(end.second,fraction))
    }

    private fun place(view:View,bounds:Slot) {
        if(view.left==bounds.left&&view.top==bounds.top&&view.right==bounds.right&&view.bottom==bounds.bottom)return
        view.layout(bounds.left,bounds.top,bounds.right,bounds.bottom)
        view.invalidate()
    }

    companion object {
        val settingsTabs=listOf(ClientSettingsNavigation.ROOT,ClientSettingsNavigation.APPEARANCE)
        val mainTabs=listOf(ConnectionAppearance.TAB,ClientSettingsNavigation.SERVERS,
            ClientSettingsNavigation.ROUTES,ClientSettingsNavigation.TRAFFIC)
        private const val DURATION_MS=400L
        private const val DAMPING=.8
        private val natural=sqrt(380.0)
        private val damped=natural*sqrt(1-DAMPING*DAMPING)

        fun adjacent(tabs:List<String>,selected:String,swipeLeft:Boolean,rtl:Boolean):String? {
            val index=tabs.indexOf(selected)
            val step=if(swipeLeft!=rtl)1 else -1
            return if(index>=0)tabs.getOrNull(index+step)else null
        }

        fun springFraction(progress:Float):Float {
            if(progress>=1f)return 1f
            if(progress<=0f)return 0f
            val seconds=progress*DURATION_MS/1000.0
            val decay=DAMPING*natural
            return (1-exp(-decay*seconds)*(cos(damped*seconds)+decay/damped*sin(damped*seconds))).toFloat()
        }
    }
}
