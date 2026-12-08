package org.mcrf.client

import android.app.AlertDialog
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.LinearLayout

internal object BsMethodsUi {
    private var activePopup=java.lang.ref.WeakReference<android.widget.PopupWindow>(null)
    private var activeDialog=java.lang.ref.WeakReference<android.app.Dialog>(null)
    fun trackPopup(popup:android.widget.PopupWindow){activeDialog.clear();activePopup=java.lang.ref.WeakReference(popup)}
    fun trackDialog(dialog:android.app.Dialog){activePopup.clear();activeDialog=java.lang.ref.WeakReference(dialog)}
    private fun dismissMenu(){activePopup.get()?.dismiss();activeDialog.get()?.dismiss()}
    private fun save(activity:MainActivity,change:(BsMethods)->BsMethods) {
        dismissMenu()
        activity.run(MainActivity.Operation {activity.catalogue.configureBsMethods(change);"Методы БС сохранены"},true)
    }
    fun view(activity:MainActivity,compact:Boolean=false,showToggle:Boolean=!compact):LinearLayout=with(activity) {
        val selected=catalogue.bsMethods()
        LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL;tag="bs-methods-settings"
            fun title(value:String){addView(text(value,16,Loft.INK).apply {setTypeface(null,android.graphics.Typeface.BOLD);setAccessibilityHeading(true)},space(12,8))}
            fun option(label:String,control:View){addView(LinearLayout(activity).apply {
                gravity=Gravity.CENTER_VERTICAL;isBaselineAligned=false
                addView(text(label,13,Loft.MUTED),LinearLayout.LayoutParams(0,-2,1f))
                addView(control,LinearLayout.LayoutParams(dp(112),-2))
            })}
            fun check(label:String,key:String,enabled:Boolean,edit:(()->Unit)?=null,change:(BsMethods,Boolean)->BsMethods){
                val control=CheckBox(activity).apply {
                    text=label;tag="bs-method-$key";textSize=14f;setTextColor(Loft.INK)
                    minimumHeight=dp(48);buttonTintList=ColorStateList.valueOf(Loft.ACCENT);isChecked=enabled
                    isEnabled=!activity.working()
                    setOnCheckedChangeListener {_,value->save(activity){change(it,value)}}
                }
                if(compact&&edit!=null)addView(LinearLayout(activity).apply {
                    gravity=Gravity.CENTER_VERTICAL;isBaselineAligned=false
                    addView(control,LinearLayout.LayoutParams(0,-2,1f))
                    addView(iconButton("edit","Настроить: $label",18).apply {
                        tag="bs-method-$key-edit";setOnClickListener {edit()}
                    },LinearLayout.LayoutParams(dp(48),dp(48)))
                },LinearLayout.LayoutParams(-1,-2))else addView(control,LinearLayout.LayoutParams(-1,-2))
            }
            if(compact&&!showToggle)title("Автоопределение БС")
            if(showToggle)addView(android.widget.Switch(activity).apply {
                text="Автоопределение БС";tag="bs-methods-enabled";setTextColor(Loft.INK)
                isChecked=prefs.getBoolean(BsDetectionMonitor.KEY,false);minimumHeight=dp(48)
                isEnabled=!activity.working()
                var updating=false
                setOnCheckedChangeListener {_,value->if(!updating&&!setBsDetection(value)){updating=true;isChecked=!value;updating=false}}
                tune(this)
            })
            option(if(compact)"Интервал"else"Интервал проверки сети",AutoControlsUi.interval(activity,AutoCheckIntervals.Kind.DETECTION))
            title("Метод определения БС")
            check("По протоколам","protocols",selected.protocols){old,value->old.copy(protocols=value)}
            addView(text("WDTT · QWDTT · CSQTT · OpenFlux",12,Loft.MUTED),space(0,6))
            check(if(compact)"Выбранные серверы · ${selected.ids.size}"else"Выбранные серверы","manual",selected.manual,edit={choose(activity)}){old,value->old.copy(manual=value)}
            if(!compact)addView(button("Выбрать серверы · ${selected.ids.size}",false).apply {tag="bs-method-manual-edit";setOnClickListener {choose(activity)}},space(0,6))
            check(if(compact)"Символы в названии · ${selected.terms.size}"else"По символам в названии","names",selected.names,edit={names(activity)}){old,value->old.copy(names=value)}
            if(!compact)addView(button(if(selected.terms.isEmpty())"Задать символы…" else "Символы · ${selected.terms.size}",false).apply {
                tag="bs-method-names-edit";setOnClickListener {names(activity)}
            },space(0,6))
            if(!compact)addView(text("Достаточно совпадения хотя бы с одним включённым методом. Иконка БС добавляет сервер в ручной список. Назначение VPN в меню сервера имеет приоритет.",12,Loft.MUTED),space(4,10))
            if(!compact){
                divider(this,8,8);title("Автовыбор сервера")
                option("Интервал автовыбора",AutoControlsUi.interval(activity,AutoCheckIntervals.Kind.SELECTION))
                option("Тип выбора",AutoControlsUi.policy(activity,compact=false))
                option("Отклонение",AutoToleranceUi.button(activity))
            }
        }
    }
    fun popup(activity:MainActivity,anchor:View) {
        val body=view(activity,true).apply {
            setPadding(activity.dp(14),activity.dp(8),activity.dp(14),activity.dp(12))
            addView(activity.button("Все настройки БС",false).apply {setOnClickListener {
                allSettings(activity)
            }})
        }
        trackPopup(DropdownPopup.showContent(activity,anchor,CompactUi.scroll(activity,body,.72f),widthDp=310,
            surface=if(activity.orbitEnabled())ServerOrbitPicker.controlSurface(activity)else Loft.popupBackground(activity)))
    }
    fun allSettings(activity:MainActivity) {
        dismissMenu()
        val dialog=ThemedDialogBuilder(activity).setTitle("Автоопределение БС")
            .setView(CompactUi.scroll(activity,LinearLayout(activity).apply {
                orientation=LinearLayout.VERTICAL;setPadding(activity.dp(16),0,activity.dp(16),0)
                addView(view(activity));addView(BsDetectionSitesUi.view(activity))
            },.8f)).setPositiveButton("Готово",null).create()
        dialog.show();trackDialog(dialog)
    }
    private fun choose(activity:MainActivity)=with(activity) {
        val entries=catalogue.entries().sortedBy {it.name.lowercase(java.util.Locale.ROOT)}
        if(entries.isEmpty()){toast("Сначала добавьте серверы");return@with}
        val draft=catalogue.bsMethods().ids.toMutableSet()
        val checks=entries.map {it.id in draft}.toBooleanArray()
        val body=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL;setPadding(dp(16),0,dp(16),0)
            entries.forEachIndexed {index,entry->addView(CheckBox(activity).apply {
                text="${entry.name} · ${entry.protocol}";setTextColor(Loft.INK);minimumHeight=dp(48);isChecked=checks[index]
                buttonTintList=ColorStateList.valueOf(Loft.ACCENT)
                setOnCheckedChangeListener {_,value->if(value)draft.add(entry.id)else draft.remove(entry.id)}
            })}
        }
        ThemedDialogBuilder(this).setTitle("Считать серверами БС")
            .setView(CompactUi.scroll(this,body,.7f)).setNegativeButton("Отмена",null)
            .setPositiveButton("Сохранить"){_,_->save(activity){it.copy(ids=draft.toSet(),manual=true)}}.show()
    }
    private fun names(activity:MainActivity)=with(activity) {
        val input=editor("Например: БС, white").apply {tag="bs-method-name-input";setText(catalogue.bsMethods().terms.joinToString("\n"));maxLines=8}
        val body=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL;setPadding(dp(20),0,dp(20),dp(8))
            addView(text("Значения через запятую или с новой строки. Совпадение в любой части названия, без учёта регистра.",13,Loft.MUTED),space(0,8));addView(input)}
        val dialog=ThemedDialogBuilder(this).setTitle("Символы в названии").setView(body)
            .setNegativeButton("Отмена",null).setPositiveButton("Сохранить",null).create()
        dialog.setOnShowListener {dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            try {val terms=BsMethods.parseTerms(input.text.toString());save(activity){it.copy(terms=terms,names=terms.isNotEmpty())};dialog.dismiss()}
            catch(error:IllegalArgumentException){input.error=error.message}
        }};dialog.show()
    }
}
