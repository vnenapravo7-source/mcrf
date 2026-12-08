package org.mcrf.client

import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup

/** Captured before default preferences are materialized; upgrades/restored configurations are not onboarding. */
internal object ExperienceFirstLaunch {
    const val PENDING="experienceFirstChoicePending"
    val INITIAL_METADATA_KEYS=setOf(SafeModeStore.KEY,"restoreAppliedGeneration","anubisExistingInstallAtCompanionIntro")
    fun fresh(keys:Set<String>,hasSavedData:Boolean)=!hasSavedData &&
        keys.none {it !in INITIAL_METADATA_KEYS}
    fun prepare(context:Context) {
        val prefs=context.getSharedPreferences("MainActivity",Context.MODE_PRIVATE)
        if(prefs.contains(PENDING))return
        val hasSavedData=runCatching {ProfileStore.snapshot(context).values.any(String::isNotBlank)}.getOrDefault(true)
        val pending=!TvUi.enabled(context)&&fresh(prefs.all.keys,hasSavedData)
        check(prefs.edit().putBoolean(PENDING,pending).commit())
    }
    fun show(activity:MainActivity,done:()->Unit):AlertDialog {
        var selected:ExperienceMode?=ExperienceMode.SIMPLE
        val group=RadioGroup(activity).apply {
            tag="experience-first-choice";orientation=LinearLayout.VERTICAL
            setPadding(activity.dp(20),activity.dp(8),activity.dp(20),activity.dp(12))
            (ExperienceMode.entries.map<ExperienceMode,ExperienceMode?> {it}+null).forEach {mode->
                addView(RadioButton(activity).apply {
                    id=android.view.View.generateViewId()
                    tag="first-mode-"+(mode?.id?:"tv")
                    text=(mode?.title?:TvUi.TITLE)+"\n"+when(mode){
                        ExperienceMode.SIMPLE->"Подключения и основные настройки"
                        ExperienceMode.EXPERT->"Все настройки, маршруты и диагностика"
                        null->"Интерфейс для телевизора и пульта"
                    }
                    textSize=14f;setTextColor(Loft.INK);buttonTintList=ColorStateList.valueOf(Loft.ACCENT)
                    minHeight=activity.dp(64);setPadding(0,activity.dp(8),0,activity.dp(8))
                    isChecked=mode==selected
                    setOnCheckedChangeListener {_,checked->if(checked)selected=mode}
                },LinearLayout.LayoutParams(-1,-2))
            }
        }
        val dialog=ThemedDialogBuilder(activity).setTitle("Какой интерфейс использовать?")
            .setView(group).setCancelable(false).setPositiveButton("Продолжить",null).create()
        dialog.setOnShowListener {dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val mode=selected
            if(activity.prefs.edit().putString(ExperienceModeStore.KEY,(mode?:ExperienceMode.SIMPLE).id)
                    .putBoolean(TvUi.MANUAL,mode==null).putBoolean(PENDING,false).commit()){
                dialog.dismiss()
                if(mode==null)activity.recreate()else done()
            }else activity.toast("Не удалось сохранить режим интерфейса")
        }}
        dialog.show();return dialog
    }
}
