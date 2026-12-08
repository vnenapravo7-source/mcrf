package org.mcrf.client

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.LruCache
import android.view.View
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** A single compressed atlas per theme; selection is stable for the saved server ID. */
internal class ConceptServerArt(context:Context, concept:HomeUiTheme.Concept):View(context) {
    private companion object {
        val decoder=Executors.newSingleThreadExecutor {task->Thread(task,"mcrf-concept-atlas").apply {isDaemon=true}}
        val atlases=object:LruCache<String,Bitmap>(8*1024*1024) {
            override fun sizeOf(key:String,value:Bitmap)=value.allocationByteCount
        }
    }
    private val filename=when(concept) {
        HomeUiTheme.Concept.BRUTALIST->"concept/brutalist-atlas.webp"
        HomeUiTheme.Concept.SWISS->"concept/swiss-atlas.webp"
        HomeUiTheme.Concept.TERMINAL->error("Terminal has no server atlas")
    }
    private var atlas:Bitmap?=null
    private var atlasLoad:Future<*>?=null
    private var attachment=0
    private var cell=0
    private var connected=false
    private var saturation=0f
    private var animator:ValueAnimator?=null
    private val grayscale=ColorMatrixColorFilter(ColorMatrix().apply {setSaturation(0f)})
    private val imagePaint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {colorFilter=grayscale}
    private val cropArea=Rect()
    private val drawingArea=RectF()
    init {importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO;tag="concept-server-art"}
    fun update(serverId:String?,isConnected:Boolean) {
        val next=(serverId.orEmpty().hashCode() and Int.MAX_VALUE)%16
        if(cell!=next){cell=next;invalidate()}
        if(connected!=isConnected){
            connected=isConnected
            val destination=if(isConnected)1f else 0f
            animator?.cancel();animator=null
            if(isAttachedToWindow&&windowVisibility==VISIBLE&&isShown&&motionStyleAnimationsEnabled(context)){
                animator=ValueAnimator.ofFloat(saturation,destination).apply {
                    duration=350
                    addUpdateListener {showSaturation(it.animatedValue as Float)}
                    start()
                }
            }else showSaturation(destination)
        }
    }
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val current=++attachment
        atlases.get(filename)?.let {bitmap->atlas=bitmap;invalidate();return}
        val assets=context.applicationContext.assets
        atlasLoad=decoder.submit {
            val bitmap=atlases.get(filename)?:try {
                assets.open(filename).use {BitmapFactory.decodeStream(it)}?.also {atlases.put(filename,it)}
            } catch(_:IOException){null}
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                if(current==attachment&&isAttachedToWindow){
                    atlasLoad=null
                    atlas=bitmap
                    invalidate()
                }
            }
        }
    }
    override fun onDetachedFromWindow() {
        // The hardware renderer may still hold the previous display list briefly.
        // Drop our reference and let Android release the bitmap safely.
        animator?.cancel();animator=null;showSaturation(if(connected)1f else 0f)
        attachment++
        atlasLoad?.cancel(false);atlasLoad=null
        atlas=null
        super.onDetachedFromWindow()
    }
    override fun onWindowVisibilityChanged(visibility:Int) {
        super.onWindowVisibilityChanged(visibility)
        if(visibility!=VISIBLE&&animator!=null){
            animator?.cancel();animator=null
            showSaturation(if(connected)1f else 0f)
        }
    }
    override fun onDraw(canvas:Canvas) {
        super.onDraw(canvas)
        val image=atlas?:return
        val col=cell%4;val row=cell/4
        var left=image.width*col/4;var right=image.width*(col+1)/4
        var top=image.height*row/4;var bottom=image.height*(row+1)/4
        if(width<=0||height<=0)return
        val sourceAspect=(right-left).toFloat()/(bottom-top)
        val targetAspect=width.toFloat()/height
        if(sourceAspect>targetAspect){
            val crop=((right-left)-(bottom-top)*targetAspect).toInt()/2
            left+=crop;right-=crop
        }else{
            val crop=((bottom-top)-(right-left)/targetAspect).toInt()/2
            top+=crop;bottom-=crop
        }
        cropArea.set(left,top,right,bottom)
        drawingArea.set(0f,0f,width.toFloat(),height.toFloat())
        canvas.drawBitmap(image,cropArea,drawingArea,imagePaint)
    }
    private fun showSaturation(value:Float){
        if(saturation==value)return
        saturation=value
        imagePaint.colorFilter=when {
            value>=1f->null
            value<=0f->grayscale
            else->ColorMatrixColorFilter(ColorMatrix().apply {setSaturation(value)})
        }
        invalidate()
    }
}
