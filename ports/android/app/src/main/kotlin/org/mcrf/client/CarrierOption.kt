package org.mcrf.client

import android.view.Gravity
import android.widget.LinearLayout

/** Compact option row; help belongs to the setting, not individual values. */
internal class CarrierOption(private val activity:MainActivity,private val values:List<Value>,selected:Int,
    private val changed:()->Unit):LinearLayout(activity) {
    data class Value(val label:String,val help:String)
    var selectedItemPosition=selected.coerceIn(values.indices)
        private set
    var onSelectionChanged:((Int)->Unit)?=null
    private var title=""
    private var choicesDialog:android.widget.PopupWindow?=null
    private var routeStyle=false
    private var routeWideMenu=false
    private var editorWrapped=false
    private val label=activity.text("",13,Loft.INK)
    private val info=activity.button("i",false).apply {DropdownStyle.apply(activity,this);gravity=Gravity.CENTER}
    private val select=activity.button("",false).apply {
        isAllCaps=false;textSize=13f;gravity=Gravity.CENTER;includeFontPadding=false
        setSingleLine(false);setHorizontallyScrolling(false);ellipsize=null
        DropdownStyle.value(activity,this)
        minWidth=0;minimumWidth=0
        setCompoundDrawablesRelative(null,null,activity.icon("down",Loft.MUTED).apply {setBounds(0,0,activity.dp(12),activity.dp(12))},null)
        compoundDrawablePadding=activity.dp(4);setOnClickListener {choose()}
    }
    init {
        require(values.isNotEmpty());orientation=HORIZONTAL;gravity=Gravity.CENTER_VERTICAL;isBaselineAligned=false
        minimumHeight=activity.dp(48)
        addView(info,LayoutParams(activity.dp(48),activity.dp(48)))
        label.apply {
            setSingleLine(false);setHorizontallyScrolling(false);ellipsize=null
            gravity=Gravity.CENTER_VERTICAL;minimumHeight=activity.dp(48)
        }
        addView(label,LayoutParams(0,LayoutParams.WRAP_CONTENT,1f).apply {marginEnd=activity.dp(8)})
        addView(select,LayoutParams(0,LayoutParams.WRAP_CONTENT,1.2f))
        refresh()
    }
    fun describe(name:String,help:String,wrap:Boolean=false){
        if(wrap)wrapEditorLabel()
        title=name;label.text=name;info.contentDescription="Справка: $name"
        info.setOnClickListener {activity.alert(name,help)};refresh()
    }
    fun describeStacked(name:String){
        title=name
        label.text=name
        label.minimumHeight=0
        label.setPaddingRelative(0,0,0,activity.dp(4))
        info.visibility=GONE
        orientation=VERTICAL
        label.layoutParams=LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT)
        select.layoutParams=LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT)
        refresh()
    }
    /** Give the selected value room for its text, padding and the dropdown icon. */
    private fun wrapEditorLabel(){
        if(editorWrapped)return
        editorWrapped=true
        (select.layoutParams as LayoutParams).apply {weight=1.5f}.also {select.layoutParams=it}
        select.setPaddingRelative(select.paddingStart,select.paddingTop,select.paddingEnd,activity.dp(12))
    }
    private fun refresh(){select.text=values[selectedItemPosition].label;select.contentDescription="$title: ${values[selectedItemPosition].label}"}
    fun setSelection(index:Int){
        val next=index.coerceIn(values.indices);if(next==selectedItemPosition)return
        selectedItemPosition=next;refresh();onSelectionChanged?.invoke(next);changed()
    }
    private fun choose(){
        choicesDialog?.dismiss()
        if(routeStyle) {
            choicesDialog=RouteChoicePopup.choices(activity,if(routeWideMenu)this else select,values.map {it.label},selectedItemPosition,::setSelection)
            return
        }
        choicesDialog=DropdownPopup.show(activity,select,null,values.map {DropdownPopup.Item(it.label)},selectedItemPosition){index->
            selectedItemPosition=index;refresh();onSelectionChanged?.invoke(index);changed()
        }
    }
    /** Explicit opt-in; other pages retain their existing dropdown and styling. */
    fun routeChoices(compact:Boolean=false,fullWidth:Boolean=false,alignMenuToRow:Boolean=false,stacked:Boolean=false) {
        routeStyle=true
        routeWideMenu=fullWidth||alignMenuToRow||stacked
        RouteChoiceUi.style(activity,select)
        RouteChoiceUi.style(activity,info)
        label.visibility=if(fullWidth)GONE else VISIBLE
        if(stacked&&orientation!=VERTICAL){
            removeAllViews()
            orientation=VERTICAL
            addView(LinearLayout(activity).apply {
                gravity=Gravity.CENTER_VERTICAL
                addView(info,LayoutParams(activity.dp(48),activity.dp(48)))
                addView(label,LayoutParams(0,LayoutParams.WRAP_CONTENT,1f))
            },LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT))
            addView(select,LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT))
        }
        if(compact){
            label.textSize=12f
            select.textSize=12f
            select.setPadding(activity.dp(2),select.paddingTop,activity.dp(2),select.paddingBottom)
            select.compoundDrawablePadding=activity.dp(2)
        }
    }
    override fun onDetachedFromWindow(){choicesDialog?.dismiss();choicesDialog=null;super.onDetachedFromWindow()}
}
