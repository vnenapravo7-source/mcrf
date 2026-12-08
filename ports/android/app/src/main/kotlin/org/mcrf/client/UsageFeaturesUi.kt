package org.mcrf.client

import android.app.AlertDialog
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView

object UsageFeaturesUi {
    private const val ADVANCED_ROUTING = "showAdvancedRouting"
    fun advancedRouting(activity:MainActivity)=activity.prefs.getBoolean(ADVANCED_ROUTING,true)

    fun selected(activity:MainActivity)=UsageFeatures.decode(activity.prefs.getString(UsageFeatures.KEY,null))
    private fun form(activity:MainActivity,initial:Set<UsageFeatures.Feature>,autoSave:Boolean=false,save:(Set<UsageFeatures.Feature>)->Unit):LinearLayout=with(activity) {
        val chosen=initial.toMutableSet()
        LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL;tag="usage-features-form"
            addView(text("Можно выбрать несколько. Ненужные настройки скроются; серверы, сохранённые значения и работающие соединения останутся.",12,Loft.MUTED),space(0,12))
            UsageFeatures.Feature.values().forEach {feature->
                addView(CheckBox(this@with).apply {
                    text=feature.title;tag="usage-feature-${feature.id}"
                    textSize=14f;setTextColor(Loft.INK);minHeight=dp(48)
                    buttonTintList=android.content.res.ColorStateList.valueOf(Loft.ACCENT)
                    isChecked=feature in chosen
                    var restoring=false
                    setOnCheckedChangeListener {_,checked->
                        if(!restoring) {
                            if(autoSave&&working()){restoring=true;isChecked=!checked;restoring=false}
                            else if(autoSave&&!checked&&chosen.size==1) {
                                restoring=true;isChecked=true;restoring=false
                                toast("Оставьте хотя бы одну возможность")
                            }
                            else {
                                if(checked)chosen.add(feature)else chosen.remove(feature)
                                if(autoSave)try {save(chosen.toSet())}catch(error:Exception){alert("Что использовать",error.message?:"Не удалось сохранить выбор.")}
                            }
                        }
                    }
                },space(0,0))
                addView(text(feature.detail,12,Loft.MUTED).apply {setPadding(dp(12),0,dp(8),0)},space(0,8))
            }
            if(!autoSave)addView(button("Продолжить",false).apply {tag="usage-features-save";setOnClickListener {
                try {save(chosen.toSet())}catch(error:Exception){alert("Что использовать",error.message?:"Не удалось сохранить выбор.")}
            }},space(8,0))
        }
    }
    private fun save(activity:MainActivity,chosen:Set<UsageFeatures.Feature>,saved:()->Unit) {
        val encoded=UsageFeatures.encode(chosen)
        if(activity.working())return
        var committed=false
        activity.run(MainActivity.Operation {
            check(activity.prefs.edit().putString(UsageFeatures.KEY,encoded).putBoolean(UsageFeatures.ASKED,true).commit()) {"Не удалось сохранить выбор."}
            committed=true;""
        },false,Runnable {
            if(committed){
                // UI caches are invalidated on the UI thread, not the preference writer.
                activity.routingScreenCache.clear()
                saved()
            }
        })
    }
    fun settings(activity:MainActivity,title:String="Скрыть разделы"):LinearLayout=with(activity) {
        card().apply {
            tag="usage-features-settings"
            addView(text(title,17,Loft.INK).apply {isAccessibilityHeading=true},space(0,12))
            val chosen=selected(this@with).toMutableSet()
            val columns=if(contentWidthDp()<350||resources.configuration.fontScale>1.3f)2 else 3
            UsageFeatures.Feature.values().toList().chunked(columns).forEach {features->
                addView(LinearLayout(this@with).apply {
                    isBaselineAligned=false
                    repeat(columns) {column->
                        val feature=features.getOrNull(column)
                        val tile=if(feature==null) android.view.View(this@with) else CheckBox(this@with).apply {
                            tag="usage-feature-${feature.id}"
                            text=feature.title.replace("S3 Bypass","S3\u00a0Bypass")
                            textSize=12f
                            minHeight=dp(56)
                            setTextColor(Loft.INK)
                            buttonTintList=android.content.res.ColorStateList.valueOf(Loft.ACCENT)
                            isChecked=feature in chosen
                            setOnClickListener {
                                if(working()||!isChecked&&chosen.size==1) {
                                    isChecked=feature in chosen
                                    if(!working())toast("Оставьте хотя бы одну возможность")
                                } else {
                                    if(isChecked)chosen.add(feature)else chosen.remove(feature)
                                    save(this@with,chosen){refreshUsageFeaturesUi()}
                                }
                            }
                        }
                        addView(tile,LinearLayout.LayoutParams(0,-2,1f))
                    }
                },space(0,4))
            }
            addView(CheckBox(this@with).apply {
                tag="usage-advanced-routing"
                text="Расширенные настройки маршрутизации"
                setTextColor(Loft.INK)
                minHeight=dp(48)
                isChecked=advancedRouting(this@with)
                setOnClickListener {
                    prefs.edit().putBoolean(ADVANCED_ROUTING,isChecked).apply()
                    routingScreenCache.clear()
                    refreshUsageFeaturesUi()
                }
            },space(4,0))
        }
    }
    fun firstLaunch(activity:MainActivity,done:()->Unit):AlertDialog {
        var dialog:AlertDialog?=null
        val content=form(activity,UsageFeatures.firstLaunchDefaults){chosen->save(activity,chosen){dialog?.dismiss();activity.render();done()}}
        content.setPadding(activity.dp(20),activity.dp(8),activity.dp(20),activity.dp(12))
        dialog=ThemedDialogBuilder(activity).setTitle("Чем будешь пользоваться?")
            .setView(ScrollView(activity).apply {addView(content)})
            .setNegativeButton("Позже",null).setCancelable(false).create()
        dialog.show()
        // Keep the dialog owned until the writer completes; Android's default negative
        // button would dismiss it even when another save is already in flight.
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
            if(!activity.working()){
                var committed=false
                activity.run(MainActivity.Operation {
                    check(activity.prefs.edit()
                        .putString(UsageFeatures.KEY,UsageFeatures.encode(UsageFeatures.firstLaunchDefaults))
                        .putBoolean(UsageFeatures.ASKED,true).commit()) {"Не удалось сохранить выбор."}
                    committed=true;""
                },false,Runnable {if(committed){dialog?.dismiss();activity.render();done()}})
            }
        }
        return dialog
    }
}
