package org.mcrf.client

import android.content.SharedPreferences
import android.widget.LinearLayout
import android.widget.Switch

internal object EdgePanelAppearance {
    const val WIDTH="edgePanelWidthDp"
    const val SCALE_VERSION="edgePanelScaleVersion"
    const val SCALE_REVISION=1
    val widths=listOf(45,48,52,56,64)
    val legacyWidths=listOf(64,56,45,37,30)
    fun selectedWidth(value:Any?,version:Any?):Int =
        if(version==SCALE_REVISION)(value as? Int)?.takeIf {it in widths}?:48 else 48
    fun width(prefs:SharedPreferences)=selectedWidth(prefs.all[WIDTH],prefs.all[SCALE_VERSION])
    fun scaleLabel(width:Int)="${(width*100+24)/48}%"
    const val HIDDEN="edgePanelHidden"
    const val PINNED="edgePanelPinned"
    const val CLASSIC_PINNED="edgeClassicPanelPinned"
    const val ORBIT_COLLAPSED="edgeOrbitCollapsed"
    const val HOME_CONTROLS="edgeReplaceWithHomeControls"
    const val TELEGRAM="edgeShowTelegram"
    const val AUTO="edgeShowAuto"
    fun hidden(prefs:SharedPreferences)=prefs.getBoolean(HIDDEN,false)
    private fun pinKey(mode:HomeUiTheme.Mode)=if(mode.orbit)PINNED else CLASSIC_PINNED
    fun pinned(prefs:SharedPreferences):Boolean {
        val mode=HomeUiTheme.mode(prefs)
        return !homeControls(prefs)&&prefs.getBoolean(pinKey(mode),false)
    }
    fun homeControls(prefs:SharedPreferences)=prefs.getBoolean(HOME_CONTROLS,false)
    fun left(prefs:SharedPreferences)=prefs.getBoolean("edgeLeft",false)
    val items=linkedMapOf("edgeShowVpn" to "VPN","edgeShowBs" to "БС",TELEGRAM to "TGWS Proxy",
        "edgeShowRoutes" to "Группа маршрутов",AUTO to "Авто")
    fun shown(prefs:SharedPreferences,key:String)=prefs.getBoolean(key,true)
    fun view(activity:MainActivity)=LinearLayout(activity).apply {
        val orbit=activity.orbitEnabled()
        val pinKey=pinKey(HomeUiTheme.mode(activity.prefs))
        orientation=LinearLayout.VERTICAL;tag="edge-appearance-settings"
        addView(activity.text("Масштаб боковой панели",16,Loft.INK),activity.space(0,8))
        addView(activity.picker(widths.map(::scaleLabel).toTypedArray(),widths.indexOf(width(activity.prefs))).apply {
            tag="edge-panel-width"
            var previous=selectedItemPosition
            onItemSelectedListener=activity.selectedListener {position->
                if(position!=previous&&position in widths.indices){
                    previous=position
                    activity.prefs.edit().putInt(WIDTH,widths[position]).putInt(SCALE_VERSION,SCALE_REVISION).apply()
                    activity.render()
                }
            }
        },LinearLayout.LayoutParams(-1,activity.dp(48)))
        addView(Switch(activity).apply {
            tag=HOME_CONTROLS;text="Заменить боковую панель блоком управления";activity.tune(this)
            isChecked=homeControls(activity.prefs)
            setOnCheckedChangeListener {_,checked->
                activity.prefs.edit().apply {
                    putBoolean(HOME_CONTROLS,checked)
                    if(checked&&ConnectionAppearanceUi.style(activity)==ConnectionAppearance.SIDE_ONLY)
                        putString(ConnectionAppearance.STYLE,ConnectionAppearance.BLUEPRINT)
                }.apply()
                activity.render()
            }
        },LinearLayout.LayoutParams(-1,-2))
        if(!homeControls(activity.prefs))addView(Switch(activity).apply {
            tag=PINNED;text="Закрепить боковую панель";activity.tune(this)
            isChecked=pinned(activity.prefs)
            setOnCheckedChangeListener {_,checked->
                activity.prefs.edit().apply {
                    putBoolean(pinKey,checked)
                    if(checked)putBoolean(if(orbit)ORBIT_COLLAPSED else HIDDEN,false)
                }.apply()
                if(checked&&!orbit)activity.edgeConnectionState.collapsed=false
                activity.render()
            }
        },LinearLayout.LayoutParams(-1,-2))
        if(pinned(activity.prefs))addView(ModeSwitch(activity,left(activity.prefs),java.util.function.Consumer {left->
            activity.prefs.edit().putBoolean("edgeLeft",left).apply()
            activity.render()
        },listOf("Слева","Справа"),listOf("",""),compact=true).apply {
            tag="edge-pinned-side";contentDescription="Сторона закреплённой панели"
        },LinearLayout.LayoutParams(-1,activity.dp(48)))
        val telegram=UsageFeatures.telegram(UsageFeaturesUi.selected(activity))
        items.filterKeys {it!=TELEGRAM||telegram}.forEach {(key,label)->addView(Switch(activity).apply {
            tag=key;text=label;activity.tune(this);isChecked=shown(activity.prefs,key)
            setOnCheckedChangeListener {_,checked->activity.prefs.edit().putBoolean(key,checked).apply();activity.refreshEdgeMenu()}
        },LinearLayout.LayoutParams(-1,-2))}
        addView(Switch(activity).apply {
            tag=AppearanceMotion.EYE;text="Помощник";activity.tune(this)
            isChecked=activity.prefs.getBoolean(AppearanceMotion.EYE,true)
            setOnCheckedChangeListener {_,checked->
                activity.prefs.edit().putBoolean(AppearanceMotion.EYE,checked).apply()
                activity.render()
            }
        },LinearLayout.LayoutParams(-1,-2))
    }
}
