package org.mcrf.client

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/** Composition only: the Activity owns live state, actions and accessibility announcements. */
internal object ConceptConnectionLayout {
    fun swissConnectionButton(context:Context):RippleDrawable {
        fun shape(color:Int)=GradientDrawable().apply {setColor(color);cornerRadius=2*context.resources.displayMetrics.density}
        val states=StateListDrawable().apply {
            addState(intArrayOf(-android.R.attr.state_enabled),shape(0x80a43a20.toInt()))
            addState(intArrayOf(),shape(0xffa43a20.toInt()))
        }
        return RippleDrawable(ColorStateList.valueOf(0x40ffffff),states,null)
    }
    fun surface(panel:LinearLayout,concept:HomeUiTheme.Concept) {
        if(concept==HomeUiTheme.Concept.SWISS) {
            panel.background=null
            val inset=(8*panel.resources.displayMetrics.density+.5f).toInt()
            panel.setPadding(inset,inset,inset,inset)
        }
    }
    fun build(context:MainActivity, concept:HomeUiTheme.Concept, title:String,
              state:View, caption:TextView, target:View, hint:View?, action:View, globe:View?=null):LinearLayout {
        fun dp(value:Int)=(value*context.resources.displayMetrics.density+.5f).toInt()
        fun column()=LinearLayout(context).apply {orientation=LinearLayout.VERTICAL}
        fun label(value:String,size:Float)=TextView(context).apply {
            text=value;textSize=size;setTextColor(Loft.INK);tag="concept-connection-heading"
            typeface=AppTypography.active?:Typeface.DEFAULT
            setTypeface(typeface,Typeface.BOLD)
            isAccessibilityHeading=true
        }
        fun line()=View(context).apply {setBackgroundColor(Loft.LINE);importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO}
        fun LinearLayout.put(view:View,top:Int=0,bottom:Int=0) {
            addView(view,LinearLayout.LayoutParams(-1,-2).apply {topMargin=dp(top);bottomMargin=dp(bottom)})
        }
        caption.gravity=Gravity.START
        caption.setPadding(0,dp(4),0,dp(4))
        caption.maxLines=Int.MAX_VALUE
        caption.ellipsize=null
        val largeText=context.resources.configuration.fontScale>1.3f
        action.minimumHeight=dp(56)
        val result=column().apply {tag="concept-connection-${concept.name.lowercase()}"}
        when(concept) {
            HomeUiTheme.Concept.TERMINAL -> {
                result.put(label("MCRF",30f).apply {tag=null;gravity=Gravity.CENTER},bottom=18)
                result.put(label(title,16f),bottom=12)
                globe?.let {result.put(it,bottom=12)}
                result.addView(line(),LinearLayout.LayoutParams(-1,dp(1)))
                caption.textSize=if(largeText)18f else 22f
                result.put(state,12,8)
                result.put(target,bottom=8)
                hint?.let {result.put(it,bottom=8)}
                result.put(action,8)
            }
            HomeUiTheme.Concept.BRUTALIST -> {
                result.addView(ConceptServerArt(context,concept),LinearLayout.LayoutParams(-1,dp(170)).apply {bottomMargin=dp(16)})
                result.put(label(title,20f),bottom=8)
                caption.textSize=if(largeText)20f else 32f
                caption.setTypeface(caption.typeface,Typeface.BOLD)
                result.put(state,bottom=12)
                result.put(ConceptConnectionSummary(context,concept),bottom=12)
                result.put(action,bottom=16)
                hint?.let {result.put(it,bottom=8)}
            }
            HomeUiTheme.Concept.SWISS -> {
                result.put(label(title,16f),bottom=20)
                caption.textSize=if(largeText)20f else 28f
                caption.setTypeface(caption.typeface,Typeface.BOLD)
                val summary=object:LinearLayout(context) {
                    private var lastWide:Boolean?=null
                    override fun onMeasure(widthMeasureSpec:Int,heightMeasureSpec:Int) {
                        val wide=View.MeasureSpec.getSize(widthMeasureSpec)>=dp(480)&&resources.configuration.fontScale<=1.3f
                        if(lastWide!=wide){
                            lastWide=wide
                            orientation=if(wide)LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
                            state.layoutParams=LinearLayout.LayoutParams(if(wide)0 else -1,-2,if(wide)1f else 0f)
                            action.layoutParams=LinearLayout.LayoutParams(if(wide)dp(180)else -1,-2).apply {topMargin=if(wide)0 else dp(16);marginStart=if(wide)dp(16)else 0}
                        }
                        super.onMeasure(widthMeasureSpec,heightMeasureSpec)
                    }
                }.apply {gravity=Gravity.CENTER_VERTICAL;addView(state);addView(action)}
                result.put(summary,bottom=20)
                result.addView(line(),LinearLayout.LayoutParams(-1,dp(1)))
                result.put(ConceptConnectionSummary(context,concept),16,12)
                hint?.let {result.put(it,bottom=12)}
                result.addView(ConceptServerArt(context,concept),LinearLayout.LayoutParams(-1,dp(155)).apply {topMargin=dp(16)})
            }
        }
        return result
    }
}
