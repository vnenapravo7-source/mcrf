package org.mcrf.client

import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView

/** Rounded Material 3 menu attached to the row or control that opened it. */
internal object ExpressiveContextMenu {
    fun show(activity:MainActivity,anchor:View,title:String?,items:List<DropdownPopup.Item>,selected:Int=-1,
        destructive:Set<Int> = emptySet(),chosen:(Int)->Unit):PopupWindow=with(activity) {
        var popup:PopupWindow?=null
        val body=LinearLayout(this).apply {
            tag="expressive-context-menu"
            orientation=LinearLayout.VERTICAL
            setPaddingRelative(dp(8),dp(8),dp(8),dp(8))
            if(title!=null)addView(text(title,13,Loft.MUTED).apply {
                setPaddingRelative(dp(12),dp(6),dp(12),dp(6))
                gravity=Gravity.START or Gravity.CENTER_VERTICAL
                textAlignment=View.TEXT_ALIGNMENT_VIEW_START
                isAccessibilityHeading=true
            },space(0,4))
            items.forEachIndexed {index,item->
                val current=selected==index
                val tint=when {
                    index in destructive->Loft.ERROR
                    current->Loft.ACCENT
                    else->Loft.INK
                }
                addView(text(item.label,15,tint).apply {
                    tag="dropdown-option-$index"
                    gravity=Gravity.CENTER_VERTICAL or Gravity.START
                    isFocusable=true
                    isSelected=current
                    minHeight=dp(48)
                    setPaddingRelative(dp(12),dp(8),dp(12),dp(8))
                    background=DashboardUi.clickableSurface(activity,if(current)Loft.selection()else Loft.FIELD,if(index==0||index==items.lastIndex)16 else 4)
                    val iconName=if(current&&item.selectable)"check" else item.icon
                    iconName?.let {name->
                        setCompoundDrawablesRelative(icon(name,tint).apply {setBounds(0,0,dp(20),dp(20))},null,null,null)
                        compoundDrawablePadding=dp(10)
                    }
                    accessibilityDelegate=object:View.AccessibilityDelegate(){
                        override fun onInitializeAccessibilityNodeInfo(host:View,info:android.view.accessibility.AccessibilityNodeInfo) {
                            super.onInitializeAccessibilityNodeInfo(host,info)
                            info.className=android.widget.Button::class.java.name
                        }
                    }
                    setOnClickListener {
                        popup?.dismiss()
                        if(!current) {
                            DashboardUi.selectionFeedback(this)
                            chosen(index)
                        }
                    }
                },space(if(index==0)0 else 2,0))
            }
        }
        val scroll=ScrollView(this).apply {
            overScrollMode=View.OVER_SCROLL_IF_CONTENT_SCROLLS
            defaultFocusHighlightEnabled=false
            addView(body)
        }
        val result=DropdownPopup.showContent(activity,anchor,scroll,264,surface=DashboardUi.surface(activity,Loft.SURFACE,24))
        popup=result
        if(anchor.isInTouchMode&&DashboardUi.motionEnabled(this)){
            body.alpha=.78f
            body.animate().alpha(1f).setDuration(145).start()
        }
        result
    }
}
