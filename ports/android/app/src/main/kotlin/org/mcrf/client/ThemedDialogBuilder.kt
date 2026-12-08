package org.mcrf.client

import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.LinearLayout
import kotlin.math.ceil

/** Uses attach, not OnShowListener: owners keep their validation and consent callbacks. */
class ThemedDialogBuilder(context:Context,private val maxHeightFraction:Float=.85f,private val compactActions:Boolean=false,private val widthFraction:Float=1f,private val surface:((Context)->android.graphics.drawable.Drawable)?=null,private val singleRowActions:Boolean=false,private val centeredWrap:Boolean=false,private val outlineActions:Boolean=false):AlertDialog.Builder(context) {
    override fun setCustomTitle(customTitleView:View?):ThemedDialogBuilder=apply {
        fun align(node:View) {
            node.textAlignment=View.TEXT_ALIGNMENT_VIEW_START
            if(node is TextView)node.gravity=android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
            if(node is ViewGroup)repeat(node.childCount){align(node.getChildAt(it))}
        }
        customTitleView?.let(::align)
        super.setCustomTitle(customTitleView)
    }
    override fun create():AlertDialog=super.create().also {dialog->
        fun dialogWidth(view:View):Int {
            val metrics=view.resources.displayMetrics
            val widthDp=if(TvUi.enabled(view.context))800 else 560
            return (minOf((widthDp*metrics.density).toInt(),metrics.widthPixels-(32*metrics.density).toInt())*widthFraction).toInt()
        }
        if(centeredWrap)dialog.window?.let {window->
            window.setGravity(android.view.Gravity.CENTER)
            window.setLayout(dialogWidth(window.decorView),ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        fun reserveActions(root:View) {
            val buttons=listOf(AlertDialog.BUTTON_NEGATIVE,AlertDialog.BUTTON_NEUTRAL,AlertDialog.BUTTON_POSITIVE)
                .mapNotNull(dialog::getButton).filter {it.visibility==View.VISIBLE}
            val bar=buttons.firstOrNull()?.parent as? LinearLayout?:return
            val density=root.resources.displayMetrics.density
            fun dp(n:Int)=(n*density).toInt()
            if(singleRowActions) {
                if(bar.orientation!=LinearLayout.HORIZONTAL)bar.orientation=LinearLayout.HORIZONTAL
                val spacerId=root.resources.getIdentifier("spacer","id","android")
                bar.findViewById<View>(spacerId)?.visibility=View.GONE
            }
            bar.setPadding(dp(12),dp(DialogActionLayout.VERTICAL_PADDING_DP),dp(12),dp(DialogActionLayout.VERTICAL_PADDING_DP))
            val heights=buttons.map {button->
                // Native AlertDialogLayout measures buttonPanel by minHeight first.
                // Set it explicitly after styling; margins must not steal button height.
                (button.layoutParams as? ViewGroup.MarginLayoutParams)?.let {lp->
                    if(singleRowActions&&lp is LinearLayout.LayoutParams&&(lp.width!=0||lp.weight!=1f)){
                        lp.width=0;lp.weight=1f;button.layoutParams=lp
                    }
                    if(lp.height!=ViewGroup.LayoutParams.WRAP_CONTENT||lp.leftMargin!=dp(4)||lp.rightMargin!=dp(4)||lp.topMargin!=0||lp.bottomMargin!=0){
                        lp.height=ViewGroup.LayoutParams.WRAP_CONTENT
                        lp.setMargins(dp(4),0,dp(4),0);button.layoutParams=lp
                    }
                }
                val metrics=button.paint.fontMetrics
                val textHeight=button.layout?.height?:ceil(metrics.bottom-metrics.top).toInt()
                maxOf(dp(DialogActionLayout.MIN_BUTTON_DP),textHeight+button.compoundPaddingTop+button.compoundPaddingBottom)
            }
            val height=DialogActionLayout.requiredHeight(heights,bar.orientation==LinearLayout.VERTICAL,bar.paddingTop,bar.paddingBottom)
            // Do not fight ButtonBarLayout's own peek-height calculation on each
            // measure. The containing panel alone reserves our complete footer.
            val panelId=root.resources.getIdentifier("buttonPanel","id","android")
            val panel=root.findViewById<View>(panelId)
            val fullHeight=height+if(panel!=null&&panel!==bar)panel.paddingTop+panel.paddingBottom else 0
            if(panel!=null&&panel.minimumHeight!=fullHeight)panel.minimumHeight=fullHeight
        }
        dialog.window?.decorView?.addOnAttachStateChangeListener(object:View.OnAttachStateChangeListener {
            override fun onViewDetachedFromWindow(view:View)=Unit
            override fun onViewAttachedToWindow(view:View){
                AppTypography.watch(view)
                TvUi.outlineFocus(view)
                fun background(){dialog.window?.setBackgroundDrawable(surface?.invoke(view.context)?:android.graphics.drawable.GradientDrawable().apply {
                    setColor(Loft.dialogSurface());cornerRadius=24*view.resources.displayMetrics.density
                })}
                background()
                dialog.window?.setDimAmount(.5f)
                fun boundWindow() {
                    val metrics=view.resources.displayMetrics
                    val width=dialogWidth(view)
                    val cap=(metrics.heightPixels*maxHeightFraction.coerceIn(.3f,.85f)).toInt()
                    dialog.window?.let {window->
                        val height=if(centeredWrap)ViewGroup.LayoutParams.WRAP_CONTENT else if(view.height>cap)cap else window.attributes.height
                        if(window.attributes.width!=width||window.attributes.height!=height)window.setLayout(width,height)
                    }
                    val titleId=view.resources.getIdentifier("alertTitle","id","android")
                    val templateId=view.resources.getIdentifier("title_template","id","android")
                    (view.findViewById<View>(templateId) as? LinearLayout)?.apply {
                        val start=android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
                        if(gravity!=start)gravity=start
                        val side=dpFor(this,20)
                        if(paddingStart!=side||paddingEnd!=side)setPaddingRelative(side,paddingTop,side,paddingBottom)
                    }
                    view.findViewById<TextView>(titleId)?.apply {
                        if(gravity!=android.view.Gravity.START)gravity=android.view.Gravity.START
                        if(textAlignment!=View.TEXT_ALIGNMENT_VIEW_START)textAlignment=View.TEXT_ALIGNMENT_VIEW_START
                        (layoutParams as? ViewGroup.MarginLayoutParams)?.let {params->
                            if(params.marginStart!=0){params.marginStart=0;layoutParams=params}
                        }
                        // setMaxLines always requests layout, even for the same value.
                        if(maxLines!=3)maxLines=3
                    }
                }
                // Android can install its default inset background after attaching decor.
                // Reapply after show completes without replacing the owner's OnShowListener.
                fun tint(node:View){
                    // Scroll/custom panels may own focus without being actions.
                    // Their native rectangular highlight must not cover the modal.
                    if(node is ViewGroup&&!node.isClickable)node.defaultFocusHighlightEnabled=false
                    when(node){
                        is EditText->{
                            node.setTextColor(Loft.INK);node.setHintTextColor(Loft.MUTED)
                            if(node.background !is CompactUi.FieldSurface)node.background=Loft.fieldBackground(node.context)
                        }
                        is Button->if(node.id in listOf(android.R.id.button1,android.R.id.button2,android.R.id.button3)){
                            if(compactActions)StandardButtons.compact(node.context,node)else StandardButtons.style(node.context,node,node.text.toString())
                            if(outlineActions)RouteChoiceUi.outline(node)
                            if(singleRowActions) {
                                node.setSingleLine(true)
                                node.setHorizontallyScrolling(false)
                                node.setPaddingRelative(dpFor(node,4),node.paddingTop,dpFor(node,4),node.paddingBottom)
                                node.setAutoSizeTextTypeUniformWithConfiguration(9,13,1,android.util.TypedValue.COMPLEX_UNIT_SP)
                            }
                        }
                        // Native alert labels need tinting. App-owned labels already
                        // carry semantic title/secondary/selection colors; keep those.
                        is TextView->if(node.id!=View.NO_ID)node.setTextColor(Loft.INK)
                    }
                    if(node is android.widget.CompoundButton)node.buttonTintList=ColorStateList.valueOf(Loft.ACCENT)
                    if(node is ViewGroup)repeat(node.childCount){tint(node.getChildAt(it))}
                }
                tint(view)
                MathTextMotion.bindTree(view)
                reserveActions(view)
                view.addOnLayoutChangeListener {_,_,_,_,_,_,_,_,_->if(dialog.isShowing){reserveActions(view);boundWindow()}}
                view.post {if(dialog.isShowing){background();tint(view);reserveActions(view);boundWindow()}}
            }
        })
    }
    private fun dpFor(view:View,value:Int)=(value*view.resources.displayMetrics.density).toInt()
}
