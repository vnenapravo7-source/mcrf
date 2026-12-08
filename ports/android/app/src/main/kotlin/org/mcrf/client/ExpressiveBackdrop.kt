package org.mcrf.client

import android.annotation.TargetApi
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.View
import android.widget.FrameLayout

/** The page and its wallpaper, before the bottom fade and the two navigation pills. */
internal class ExpressiveBackdrop(
    private val activity:MainActivity,
    private val wallpaper:Drawable?,
    private val sceneColor:Int,
    private val intensity:Int,
):FrameLayout(activity) {
    private val source=RenderNode("Expressive page")
    private val frost=RenderNode("Expressive navigation backdrop")
    private val windowPosition=IntArray(2)
    private var frostTop=-1
    private var frostWidth=-1

    init {
        tag="expressive-backdrop"
        clipToPadding=false
        if(Build.VERSION.SDK_INT>=31)applyFrost()
    }

    @TargetApi(31)
    private fun applyFrost() {
        if(intensity>0) {
            val radius=activity.dp(24)*intensity/100f
            frost.setRenderEffect(RenderEffect.createBlurEffect(radius,radius,Shader.TileMode.CLAMP))
        }
    }

    override fun dispatchDraw(canvas:Canvas) {
        if(!canvas.isHardwareAccelerated||width==0||height==0) {
            super.dispatchDraw(canvas)
            return
        }
        getLocationInWindow(windowPosition)
        source.setPosition(0,0,width,height)
        val recording=source.beginRecording(width,height)
        try {
            recording.drawColor(sceneColor)
            if(wallpaper!=null) {
                val state=recording.save()
                recording.translate(-windowPosition[0].toFloat(),-windowPosition[1].toFloat())
                wallpaper.draw(recording)
                recording.restoreToCount(state)
            }
            super.dispatchDraw(recording)
        } finally {
            source.endRecording()
        }
        canvas.drawRenderNode(source)

        // The blur only needs the navigation band and enough leading pixels for its kernel.
        val top=(height-activity.dp(160)).coerceAtLeast(0)
        if(frostTop!=top||frostWidth!=width||frost.height!=height-top) {
            frostTop=top
            frostWidth=width
            frost.setPosition(0,top,width,height)
            val band=frost.beginRecording(width,height-top)
            band.translate(0f,-top.toFloat())
            band.drawRenderNode(source)
            frost.endRecording()
        }
    }

    fun pill(owner:View,color:Int):Drawable=object:Drawable() {
        private val ownerPosition=IntArray(2)
        private val paint=Paint(Paint.ANTI_ALIAS_FLAG)

        override fun draw(canvas:Canvas) {
            val hasFrost=canvas.isHardwareAccelerated&&frost.hasDisplayList()
            if(hasFrost) {
                owner.getLocationInWindow(ownerPosition)
                val save=canvas.save()
                canvas.translate((windowPosition[0]-ownerPosition[0]).toFloat(),
                    (windowPosition[1]-ownerPosition[1]).toFloat())
                canvas.drawRenderNode(frost)
                canvas.restoreToCount(save)
            }
            paint.color=if(hasFrost)withOpacity(color,intensity)else color
            val radius=bounds.height()/2f
            canvas.drawRoundRect(bounds.left.toFloat(),bounds.top.toFloat(),bounds.right.toFloat(),
                bounds.bottom.toFloat(),radius,radius,paint)
        }

        override fun getOutline(outline:Outline) {outline.setRoundRect(bounds,bounds.height()/2f)}
        override fun setAlpha(alpha:Int)=Unit
        override fun setColorFilter(colorFilter:ColorFilter?)=Unit
        @Deprecated("Platform drawable opacity hint")
        override fun getOpacity()=PixelFormat.TRANSLUCENT
    }

    companion object {
        const val ENABLED="expressiveNavigationBlur"
        const val INTENSITY="expressiveNavigationBlurIntensity"
        const val DEFAULT_INTENSITY=60
        val intensityRange=0..100
        private const val WIDE_WIDTH_DP=700

        fun wide(widthDp:Int)=widthDp>=WIDE_WIDTH_DP

        fun enabled(sdk:Int,widthDp:Int,home:Boolean,enabled:Boolean)=
            sdk>=31&&!wide(widthDp)&&!home&&enabled

        fun intensity(prefs:android.content.SharedPreferences)=
            prefs.getInt(INTENSITY,DEFAULT_INTENSITY).coerceIn(intensityRange)

        fun bottomInsets(expressive:Boolean,navigation:Int,keyboard:Int):BottomInsets {
            val shell=if(expressive)keyboard else maxOf(navigation,keyboard)
            return BottomInsets(shell,if(expressive)(navigation-shell).coerceAtLeast(0)else 0)
        }

        fun withOpacity(color:Int,percent:Int)=(color and 0xffffff) or (((percent*255+50)/100) shl 24)
    }

    data class BottomInsets(val shell:Int,val floatingBar:Int)
}
