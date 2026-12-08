package org.mcrf.client

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.util.AtomicFile
import android.view.View
import android.view.WindowManager
import android.view.animation.PathInterpolator
import java.io.File
import java.lang.ref.WeakReference
import java.util.concurrent.Executors
import kotlin.math.roundToInt

internal object ExpressiveWallpaper {
    const val REQUEST=6117
    const val ENABLED="expressiveWallpaperEnabled"
    const val MATCH_COLORS="expressiveWallpaperMatchColors"
    const val GRAYSCALE_OFFLINE="expressiveWallpaperGrayscaleOffline"
    private const val MAX_PIXELS=80_000_000L
    private const val MAX_IMAGE_SIDE=2560
    private const val MAX_BLUR_SIDE=384
    private const val MAX_BLUR_DP=32

    data class Preset(val resource:Int,val preview:Int)

    val presets=listOf(
        Preset(R.raw.expressive_wallpaper_violet,R.drawable.expressive_wallpaper_preview_violet),
        Preset(R.raw.expressive_wallpaper_rain,R.drawable.expressive_wallpaper_preview_rain),
        Preset(R.raw.expressive_wallpaper_lantern,R.drawable.expressive_wallpaper_preview_lantern),
    )

    enum class Option(val key:String,val title:String,val default:Int,val minimum:Int=0) {
        HOME_DIM("expressiveWallpaperDimHome","Затемнение на главной",10),
        SCREEN_DIM("expressiveWallpaperDimScreens","Затемнение на других экранах",60),
        SCREEN_BLUR("expressiveWallpaperBlurScreens","Размытие на других экранах",30),
        SURFACE_OPACITY("expressiveWallpaperSurfaceOpacity","Плотность карточек",85,30);

        val range get()=minimum..100
        fun read(prefs:android.content.SharedPreferences)=prefs.getInt(key,default).coerceIn(range)
    }

    internal data class BlurSpec(val percent:Int,val width:Int,val height:Int,val density:Float) {
        fun radius(image:Bitmap):Int {
            val (blurWidth,blurHeight)=scaled(image.width,image.height,MAX_BLUR_SIDE)
            val cover=maxOf(width.toFloat()/blurWidth,height.toFloat()/blurHeight)*zoom(false,percent)
            return if(percent==0||cover<=0f)0 else (MAX_BLUR_DP*density*percent/100/cover).roundToInt()
                .coerceIn(0,MAX_BLUR_SIDE)
        }
    }
    private data class PreparedBlur(val source:Bitmap,val radius:Int,val image:Bitmap)
    private data class Preparation(val context:Context,val host:WeakReference<View>,val spec:BlurSpec)
    private val preparationLock=Any()
    private val worker=Executors.newSingleThreadExecutor { work -> Thread(work,"mcrf-appearance-wallpaper").apply {isDaemon=true} }
    private var pending:Preparation?=null
    private var preparing=false
    private var desiredBlur:BlurSpec?=null
    @Volatile private var bitmap:Bitmap?=null
    @Volatile private var imageLuminance:Float?=null
    @Volatile private var colors:UserThemeColors.Choice?=null
    @Volatile private var blurred:PreparedBlur?=null
    @Volatile private var loaded=false
    private fun file(context:Context)=AtomicFile(File(context.noBackupFilesDir,"expressive-wallpaper.jpg"))
    private fun scaled(width:Int,height:Int,maxSide:Int):Pair<Int,Int> {
        val scale=(maxSide.toDouble()/maxOf(width,height)).coerceAtMost(1.0)
        return (width*scale).roundToInt().coerceAtLeast(1) to (height*scale).roundToInt().coerceAtLeast(1)
    }

    @Synchronized fun import(context:Context,uri:Uri) {
        val source=ImageDecoder.createSource(context.contentResolver,uri)
        val image=try {
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                val size=info.size
                require(size.width.toLong()*size.height<=MAX_PIXELS) {"Изображение слишком большое."}
                val (width,height)=scaled(size.width,size.height,MAX_IMAGE_SIDE)
                decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                decoder.setTargetSize(width,height)
            }
        } catch(error:java.io.IOException) {
            throw IllegalArgumentException("Не удалось прочитать изображение.",error)
        }
        val target=file(context)
        val output=target.startWrite()
        try {
            check(image.compress(Bitmap.CompressFormat.JPEG,92,output)) {"Не удалось сохранить фон."}
            target.finishWrite(output)
        } catch(error:Exception) {
            target.failWrite(output)
            throw error
        }
        imageLuminance=averageLuminance(image)
        colors=sampleColors(image)
        bitmap=image
        blurred=null
        loaded=true
    }

    @Synchronized fun installPreset(context:Context,preset:Preset) {
        val image=checkNotNull(BitmapFactory.decodeResource(context.resources,preset.resource))
        val target=file(context)
        val output=target.startWrite()
        try {
            context.resources.openRawResource(preset.resource).use {it.copyTo(output)}
            target.finishWrite(output)
        } catch(error:Exception) {
            target.failWrite(output)
            throw error
        }
        imageLuminance=averageLuminance(image)
        colors=sampleColors(image)
        bitmap=image
        blurred=null
        loaded=true
    }

    @Synchronized fun remove(context:Context) {
        file(context).delete()
        bitmap=null
        imageLuminance=null
        colors=null
        blurred=null
        loaded=true
    }

    fun background(activity:MainActivity,host:View,home:Boolean,previous:Backdrop?):Backdrop {
        val prefs=activity.prefs
        val metrics=activity.resources.displayMetrics
        val bounds=if(Build.VERSION.SDK_INT>=30)activity.getSystemService(WindowManager::class.java)?.currentWindowMetrics?.bounds else null
        val spec=BlurSpec(if(home)0 else Option.SCREEN_BLUR.read(prefs),
            bounds?.width()?:metrics.widthPixels,bounds?.height()?:metrics.heightPixels,metrics.density)
        if(!home)synchronized(preparationLock) {desiredBlur=spec}
        val image=bitmap
        val radius=image?.let(spec::radius)?:0
        if(!loaded||image!=null&&radius>0&&matchingBlur(image,radius)==null)enqueue(activity.applicationContext,host,spec)
        val dim=(if(home)Option.HOME_DIM else Option.SCREEN_DIM).read(prefs)
        val online=ConnectionPresentation.connected(McrfVpnService.status)
        val target=saturation(prefs.getBoolean(GRAYSCALE_OFFLINE,false),online)
        return (previous?:Backdrop(target)).apply {
            configure(Loft.BACKGROUND,dim,zoom(home,spec.percent),spec)
            updateSaturation(target,DashboardUi.motionEnabled(activity))
        }
    }

    fun saturation(enabled:Boolean,connected:Boolean)=if(enabled&&!connected)0f else 1f

    fun zoom(home:Boolean,blurPercent:Int)=if(home)1f else 1f+.08f*(1f+blurPercent/100f)

    fun darkBackdrop(dim:Int,scrim:Int):Boolean?=imageLuminance?.let {luminance->
        val strength=dim/100f
        luminance*(1f-strength)+Color.luminance(scrim)*strength<.50f
    }

    private fun averageLuminance(image:Bitmap):Float {
        val steps=24
        var total=0f
        for(y in 0 until steps) for(x in 0 until steps) {
            total+=Color.luminance(image.getPixel(x*(image.width-1)/(steps-1),y*(image.height-1)/(steps-1)))
        }
        return total/(steps*steps)
    }

    fun colorChoice():UserThemeColors.Choice?=colors

    private fun sampleColors(image:Bitmap):UserThemeColors.Choice? {
        val hsv=FloatArray(3)
        val weights=FloatArray(24)
        val steps=24
        for(y in 0 until steps)for(x in 0 until steps) {
            Color.colorToHSV(image.getPixel(x*(image.width-1)/(steps-1),y*(image.height-1)/(steps-1)),hsv)
            if(hsv[1]<.16f||hsv[2]<.14f)continue
            val bucket=(hsv[0]/15f).toInt().coerceIn(weights.indices)
            weights[bucket]+=hsv[1]*hsv[1]*hsv[2]
        }
        val primary=weights.indices.maxBy {weights[it]}
        if(weights[primary]==0f)return null
        val secondary=weights.indices.filter {bucket->
            val distance=kotlin.math.abs(bucket-primary)
            minOf(distance,weights.size-distance)>=3
        }.maxBy {weights[it]}
        fun color(bucket:Int)=Color.HSVToColor(floatArrayOf(bucket*15f+7.5f,.58f,.71f))
        return UserThemeColors.Choice(color(primary),color(secondary.takeIf {weights[it]>=weights[primary]*.2f}?:primary))
    }

    private fun matchingBlur(image:Bitmap,radius:Int)=blurred?.takeIf {it.source===image&&it.radius==radius}?.image

    private fun enqueue(context:Context,host:View,spec:BlurSpec) {
        synchronized(preparationLock) {
            pending=Preparation(context,WeakReference(host),spec)
            if(preparing)return
            preparing=true
            worker.execute(::prepare)
        }
    }

    private fun prepare() {
        while(true) {
            val request=synchronized(preparationLock) {
                val next=pending
                pending=null
                if(next==null)preparing=false
                next
            }?:return
            val previousColors=colors
            val source=load(request.context)
            val paletteChanged=colors!=previousColors
            val radius=source?.let(request.spec::radius)?:0
            if(source!=null&&radius>0&&matchingBlur(source,radius)==null) {
                val (width,height)=scaled(source.width,source.height,MAX_BLUR_SIDE)
                val scaled=Bitmap.createScaledBitmap(source,width,height,true)
                val result=try {blur(scaled,radius)} finally {if(scaled!==source)scaled.recycle()}
                synchronized(preparationLock) {
                    if(desiredBlur==request.spec&&bitmap===source)blurred=PreparedBlur(source,radius,result)
                }
            }
            request.host.get()?.let {host->host.post {
                (host.rootView.background as? Backdrop)?.refresh()
                if(paletteChanged)(host.context as? MainActivity)?.applyWallpaperPaletteIfEnabled()
            }}
        }
    }

    @Synchronized private fun load(context:Context):Bitmap? {
        if(!loaded) {
            bitmap=try {file(context).openRead().use(BitmapFactory::decodeStream)}
                catch(_:java.io.IOException){null}
            imageLuminance=bitmap?.let(::averageLuminance)
            colors=bitmap?.let(::sampleColors)
            loaded=true
        }
        return bitmap
    }

    private fun blur(source:Bitmap,radius:Int):Bitmap {
        val width=source.width;val height=source.height
        val pixels=IntArray(width*height)
        val intermediate=IntArray(pixels.size)
        source.getPixels(pixels,0,width,0,0,width,height)
        // Two separable passes run once per option/image change, outside rendering.
        blurPass(pixels,intermediate,width,height,1,width,radius)
        blurPass(intermediate,pixels,height,width,width,1,radius)
        return Bitmap.createBitmap(pixels,width,height,Bitmap.Config.ARGB_8888)
    }

    private fun blurPass(input:IntArray,output:IntArray,length:Int,lines:Int,step:Int,lineStep:Int,radius:Int) {
        val count=2*radius+1
        for(line in 0 until lines) {
            val base=line*lineStep
            fun pixel(index:Int)=input[base+index.coerceIn(0,length-1)*step]
            var alpha=0;var red=0;var green=0;var blue=0
            fun add(color:Int,sign:Int) {
                alpha+=(color ushr 24)*sign
                red+=((color ushr 16) and 255)*sign
                green+=((color ushr 8) and 255)*sign
                blue+=(color and 255)*sign
            }
            for(index in -radius..radius)add(pixel(index),1)
            for(index in 0 until length) {
                output[base+index*step]=(alpha/count shl 24) or (red/count shl 16) or (green/count shl 8) or (blue/count)
                add(pixel(index-radius),-1)
                add(pixel(index+radius+1),1)
            }
        }
    }

    internal class Backdrop(initialSaturation:Float):Drawable() {
        private val paint=Paint(Paint.FILTER_BITMAP_FLAG)
        private val colorMatrix=ColorMatrix()
        private val area=RectF()
        private var background=0
        private var scrim=0
        private var zoom=1f
        private var spec=BlurSpec(0,0,0,1f)
        private var saturation=initialSaturation
        private var saturationTarget=initialSaturation
        private var transition:ValueAnimator?=null
        private var scene:WeakReference<View>?=null
        var sampleRevision=0
            private set

        init {paintSaturation(initialSaturation)}

        fun configure(color:Int,dim:Int,scale:Float,blur:BlurSpec) {
            background=color
            scrim=ExpressiveBackdrop.withOpacity(color,dim)
            zoom=scale
            spec=blur
            refresh()
        }

        fun bindScene(view:View?) {scene=view?.let(::WeakReference)}

        fun refresh() {
            sampleRevision++
            invalidateSelf()
            scene?.get()?.invalidate()
        }

        fun updateSaturation(target:Float,motion:Boolean) {
            if(target==saturationTarget&&(motion||saturation==target))return
            stopAnimation()
            saturationTarget=target
            if(!motion||saturation==target) {
                paintSaturation(target)
                return
            }
            transition=ValueAnimator.ofFloat(saturation,target).apply {
                duration=250L
                interpolator=PathInterpolator(.20f,0f,0f,1f)
                addUpdateListener {paintSaturation(it.animatedValue as Float)}
                start()
            }
        }

        fun stopAnimation() {
            transition?.cancel()
            transition=null
            saturationTarget=saturation
        }

        private fun paintSaturation(value:Float) {
            saturation=value
            paint.colorFilter=if(value>=.999f)null else ColorMatrixColorFilter(colorMatrix.apply {setSaturation(value)})
            refresh()
        }

        fun textInk(preferred:Int,left:Int,top:Int,right:Int,bottom:Int):Int {
            val source=bitmap?:return preferred
            if(bounds.isEmpty||left>=right||top>=bottom)return preferred
            val radius=spec.radius(source)
            val image=if(radius>0)matchingBlur(source,radius)?:source else source
            val scale=maxOf(bounds.width().toFloat()/image.width,bounds.height().toFloat()/image.height)*zoom
            val offsetX=bounds.exactCenterX()-image.width*scale/2
            val offsetY=bounds.exactCenterY()-image.height*scale/2
            val dim=Color.alpha(scrim)/255f
            var accent=Double.MAX_VALUE
            var light=Double.MAX_VALUE
            var dark=Double.MAX_VALUE
            for(row in 0..2)for(column in 0..4){
                val x=(left+(right-left)*column/4f-offsetX)/scale
                val y=(top+(bottom-top)*row/2f-offsetY)/scale
                val pixel=image.getPixel(x.toInt().coerceIn(0,image.width-1),y.toInt().coerceIn(0,image.height-1))
                val gray=(.213f*Color.red(pixel)+.715f*Color.green(pixel)+.072f*Color.blue(pixel)).roundToInt()
                val visible=Loft.mix(Loft.mix(Color.rgb(gray,gray,gray),pixel,saturation),background,dim)
                accent=minOf(accent,UserThemeColors.contrast(preferred,visible))
                light=minOf(light,UserThemeColors.contrast(Color.WHITE,visible))
                dark=minOf(dark,UserThemeColors.contrast(Color.BLACK,visible))
            }
            return when {
                accent>=4.5->preferred
                light>=dark->Color.WHITE
                else->Color.BLACK
            }
        }

        override fun draw(canvas:Canvas) {
            if(bounds.isEmpty)return
            val state=canvas.save()
            canvas.clipRect(bounds)
            canvas.drawColor(background)
            val source=bitmap
            if(source==null){
                canvas.restoreToCount(state)
                return
            }
            val radius=spec.radius(source)
            val image=if(radius>0)matchingBlur(source,radius)?:source else source
            val scale=maxOf(bounds.width().toFloat()/image.width,bounds.height().toFloat()/image.height)*zoom
            val width=image.width*scale
            val height=image.height*scale
            val left=bounds.exactCenterX()-width/2
            val top=bounds.exactCenterY()-height/2
            area.set(left,top,left+width,top+height)
            canvas.drawBitmap(image,null,area,paint)
            canvas.drawColor(scrim)
            canvas.restoreToCount(state)
        }
        override fun setAlpha(alpha:Int)=Unit
        override fun setColorFilter(colorFilter:ColorFilter?)=Unit
        @Deprecated("Platform drawable opacity hint")
        override fun getOpacity()=PixelFormat.OPAQUE
    }
}
