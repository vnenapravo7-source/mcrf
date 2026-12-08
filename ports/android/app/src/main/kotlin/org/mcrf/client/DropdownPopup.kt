package org.mcrf.client

import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView

/** Anchored choice list shared by settings, route groups and log retention. */
internal object DropdownPopup {
    private fun visibleBounds(anchor:View)=android.graphics.Rect().also {rect->
        if(anchor.getGlobalVisibleRect(rect)){
            // Global-visible coordinates belong to this window's root. Dialogs
            // and popup roots have a nonzero screen origin.
            val rootLocation=IntArray(2).also(anchor.rootView::getLocationOnScreen)
            rect.offset(rootLocation[0],rootLocation[1])
        }else{
            val location=IntArray(2).also(anchor::getLocationOnScreen)
            rect.set(location[0],location[1],location[0]+anchor.width,location[1]+anchor.height)
        }
    }
    data class Item(val label:String,val help:String?=null,val icon:String?=null,val selectable:Boolean=true)
    /** Custom editor with its own fixed footer; position uses screen coordinates. */
    fun showContent(activity:MainActivity,anchor:View,content:View,widthDp:Int=360,attachedToField:Boolean=false,surface:android.graphics.drawable.Drawable=Loft.popupBackground(activity)):PopupWindow {
        if(content is android.view.ViewGroup&&!content.isClickable)content.defaultFocusHighlightEnabled=false
        AppTypography.watch(content)
        val frame=android.graphics.Rect().also {anchor.getWindowVisibleDisplayFrame(it)}
        if(frame.isEmpty)frame.set(0,0,activity.resources.displayMetrics.widthPixels,activity.resources.displayMetrics.heightPixels)
        val location=IntArray(2).also {anchor.getLocationOnScreen(it)}
        val bounds=visibleBounds(anchor)
        val xOffset=if(attachedToField)bounds.left-location[0]else bounds.right-location[0]-anchor.width
        val yOffset=bounds.bottom-location[1]-anchor.height
        val gap=if(attachedToField)0 else activity.dp(4)
        val footer=if(attachedToField)anchor.rootView.findViewById<View>(android.R.id.button1)else null
        val bottom=if(footer!=null&&footer.isShown)minOf(frame.bottom,IntArray(2).also {footer.getLocationOnScreen(it)}[1]-activity.dp(12))else frame.bottom
        val below=(bottom-bounds.bottom-gap).coerceAtLeast(0)
        val above=(location[1]-frame.top-gap).coerceAtLeast(0)
        val maximum=(if(attachedToField)below else maxOf(above,below)).coerceAtLeast(1)
        val width=(if(attachedToField)bounds.width() else maxOf(bounds.width(),activity.dp(widthDp))).coerceAtMost((frame.width()-activity.dp(24)).coerceAtLeast(1))
        content.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(maximum,View.MeasureSpec.AT_MOST))
        val popup=PopupWindow(content,width,content.measuredHeight.coerceAtMost(maximum),true).apply {
            isOutsideTouchable=true;setBackgroundDrawable(surface);elevation=activity.dp(8).toFloat()
        }
        // PopupWindow performs the screen-to-parent-window translation. Feeding
        // screen coordinates to showAtLocation inside a Dialog added its offset twice.
        popup.showAsDropDown(anchor,xOffset,gap+yOffset,if(attachedToField)Gravity.START else Gravity.END)
        // Automatic controls can expand after opening; remeasure the scroll and
        // footer together and keep the popup beside its original anchor.
        TvUi.outlineFocus(content)
        val observer=content.viewTreeObserver
        val listener=android.view.ViewTreeObserver.OnGlobalLayoutListener {
            if(popup.isShowing) {
                runCatching {
                    content.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(maximum,View.MeasureSpec.AT_MOST))
                    val height=content.measuredHeight.coerceAtMost(maximum)
                    if(height!=popup.height)popup.update(anchor,xOffset,gap+yOffset,width,height)
                }
            }
        }
        observer.addOnGlobalLayoutListener(listener)
        content.addOnAttachStateChangeListener(object:View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view:View)=Unit
            override fun onViewDetachedFromWindow(view:View){if(observer.isAlive)observer.removeOnGlobalLayoutListener(listener)}
        })
        return popup
    }
    fun show(activity:MainActivity,anchor:View,title:String?,items:List<Item>,selected:Int,startAtTop:Boolean=false,
        surface:android.graphics.drawable.Drawable=Loft.popupBackground(activity),attachedToField:Boolean=false,
        changed:(Int)->Unit):PopupWindow {
        val body=LinearLayout(activity).apply {
            orientation=LinearLayout.VERTICAL;setPadding(activity.dp(8),activity.dp(8),activity.dp(8),activity.dp(8))
        }
        val frame=android.graphics.Rect().also {anchor.getWindowVisibleDisplayFrame(it)}
        val availableWidth=frame.width().takeIf {it>0}?:activity.resources.displayMetrics.widthPixels
        val bounds=visibleBounds(anchor)
        val width=maxOf(bounds.width(),activity.dp(224)).coerceAtMost((availableWidth-activity.dp(24)).coerceAtLeast(1))
        val popup=PopupWindow(activity).apply {
            isFocusable=true;isOutsideTouchable=true;this.width=width;height=android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            setBackgroundDrawable(surface);elevation=activity.dp(8).toFloat()
        }
        title?.let {body.addView(activity.text(it,14,Loft.MUTED).apply {
            gravity=Gravity.START or Gravity.CENTER_VERTICAL
            textAlignment=View.TEXT_ALIGNMENT_VIEW_START
            setPaddingRelative(activity.dp(12),activity.dp(8),activity.dp(12),activity.dp(12))
        })}
        items.forEachIndexed {index,item->
            val row=LinearLayout(activity).apply {
                gravity=Gravity.CENTER_VERTICAL;isBaselineAligned=false
            }
            row.addView(activity.button(item.label,false).apply {
                tag="dropdown-option-$index"
                DropdownStyle.apply(activity,this);maxLines=3;gravity=Gravity.START or Gravity.CENTER_VERTICAL
                item.icon?.let {name->setCompoundDrawablesRelative(activity.icon(name,Loft.INK).apply {setBounds(0,0,activity.dp(20),activity.dp(20))},null,null,null);compoundDrawablePadding=activity.dp(8)}
                setTextColor(if(index==selected)Loft.ACCENT else Loft.INK)
                isSelected=index==selected;contentDescription=item.label+if(index==selected)" · выбрано"else""
                setOnClickListener {popup.dismiss();if(index!=selected)changed(index)}
            },LinearLayout.LayoutParams(0,-2,1f))
            row.addView(View(activity).apply {
                importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
                background=if(!item.selectable)android.graphics.drawable.InsetDrawable(activity.icon("arrow",Loft.MUTED),activity.dp(6),activity.dp(14),activity.dp(6),activity.dp(14))else object:android.graphics.drawable.Drawable(){
                    private val paint=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
                    override fun draw(canvas:android.graphics.Canvas){
                        val x=bounds.exactCenterX();val y=bounds.exactCenterY()
                        paint.color=if(index==selected)Loft.ACCENT else Loft.MUTED
                        paint.style=android.graphics.Paint.Style.STROKE;paint.strokeWidth=activity.resources.displayMetrics.density*1.5f
                        canvas.drawCircle(x,y,activity.dp(6).toFloat(),paint)
                        if(index==selected){paint.style=android.graphics.Paint.Style.FILL;canvas.drawCircle(x,y,activity.dp(3).toFloat(),paint)}
                    }
                    override fun setAlpha(alpha:Int){paint.alpha=alpha;invalidateSelf()}
                    override fun setColorFilter(filter:android.graphics.ColorFilter?){paint.colorFilter=filter;invalidateSelf()}
                    @Suppress("DEPRECATION") override fun getOpacity()=android.graphics.PixelFormat.TRANSLUCENT
                }
                setOnClickListener {popup.dismiss();if(index!=selected)changed(index)}
            },LinearLayout.LayoutParams(activity.dp(32),activity.dp(48)))
            item.help?.let {help->row.addView(activity.button("i",false).apply {
                DropdownStyle.apply(activity,this);contentDescription="Справка: ${item.label}"
                setOnClickListener {activity.alert(item.label,help)}
            },LinearLayout.LayoutParams(activity.dp(48),activity.dp(48)))}
            body.addView(row,LinearLayout.LayoutParams(-1,-2).apply {topMargin=activity.dp(3);bottomMargin=activity.dp(3)})
            if(index<items.lastIndex)body.addView(View(activity).apply {setBackgroundColor(Loft.LINE)},
                LinearLayout.LayoutParams(-1,maxOf(1,activity.dp(1))).apply {marginStart=activity.dp(8);marginEnd=activity.dp(8)})
        }
        val location=IntArray(2).also {anchor.getLocationOnScreen(it)}
        val gap=activity.dp(4)
        val below=(frame.bottom-bounds.bottom-gap).coerceAtLeast(0)
        val above=(location[1]-frame.top-gap).coerceAtLeast(0)
        val maximum=minOf(activity.dp(360),maxOf(above,below)).coerceAtLeast(1)
        val scroll=object:ScrollView(activity){
            override fun onMeasure(widthMeasureSpec:Int,heightMeasureSpec:Int){
                super.onMeasure(widthMeasureSpec,View.MeasureSpec.makeMeasureSpec(maximum,View.MeasureSpec.AT_MOST))
            }
        }.apply {addView(body);isFillViewport=false;defaultFocusHighlightEnabled=false}
        AppTypography.watch(body)
        popup.contentView=scroll
        scroll.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(maximum,View.MeasureSpec.AT_MOST))
        popup.height=scroll.measuredHeight.coerceAtMost(maximum)
        val x=(bounds.right-width).coerceIn(frame.left+activity.dp(12),(frame.right-width-activity.dp(12)).coerceAtLeast(frame.left+activity.dp(12)))
        val y=if(below>=popup.height)bounds.bottom+gap else (bounds.top-gap-popup.height).coerceAtLeast(frame.top)
        // A popup anchor can be inside another popup. Its subwindow token is
        // invalid for a sibling window; use the owning application decor.
        val token=anchor.applicationWindowToken
        val windowAnchor=if(anchor.windowToken==token)anchor else
            android.view.inspector.WindowInspector.getGlobalWindowViews().firstOrNull {it.windowToken==token}
                ?:activity.window.decorView
        if(attachedToField)popup.showAsDropDown(anchor,bounds.right-location[0]-anchor.width,gap+bounds.bottom-location[1]-anchor.height,Gravity.END)
        else popup.showAtLocation(windowAnchor,Gravity.TOP or Gravity.LEFT,x,y)
        if (TvUi.enabled(activity)) {
            TvUi.outlineFocus(scroll)
            val first=if(startAtTop||selected !in items.indices)0 else selected
            body.findViewWithTag<View>("dropdown-option-$first")?.requestFocus()
        }
        if(!startAtTop&&selected in items.indices)scroll.post {
            val choice=body.getChildAt((if(title==null)0 else 1)+selected*2)
            scroll.scrollTo(0,(choice.top-(popup.height-choice.height)/2).coerceAtLeast(0))
        }
        return popup
    }
}
