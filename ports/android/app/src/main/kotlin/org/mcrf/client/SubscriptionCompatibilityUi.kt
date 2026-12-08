package org.mcrf.client

import android.app.AlertDialog
import android.content.Context
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.widget.*

/** Edits one subscription (or an uncommitted import choice). Cancel writes nothing. */
object SubscriptionCompatibilityUi {
    fun show(context: Context,initialAgent:String,onSelected:(String)->Unit): AlertDialog? {
        return show(context,initialAgent,SubscriptionOptionsStore.load(context).sendDeviceHeaders){agent,_->onSelected(agent)}
    }
    fun show(context: Context,initialAgent:String,initialSendDeviceHeaders:Boolean,onSelected:(String,Boolean)->Unit): AlertDialog? {
        val activity = context as? MainActivity ?: return null
        val field=EditText(activity).apply {
            setSingleLine();inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            filters=arrayOf(InputFilter.LengthFilter(512));setText(initialAgent);setTextColor(Loft.INK)
            textSize=16f;minimumHeight=activity.dp(48);background=Loft.fieldBackground(activity)
            setPadding(activity.dp(12),activity.dp(10),activity.dp(12),activity.dp(10))
            contentDescription="User-Agent этой подписки";tag="subscription-client-user-agent"
        }
        val selected=TextView(activity).apply {
            text=SubscriptionClientProfiles.title(initialAgent);textSize=16f;setTextColor(Loft.INK)
        }
        val picker=LinearLayout(activity).apply {
            gravity=Gravity.CENTER_VERTICAL;minimumHeight=activity.dp(52);background=Loft.fieldBackground(activity)
            setPadding(activity.dp(12),activity.dp(8),activity.dp(12),activity.dp(8));isFocusable=true
            tag="subscription-client-picker"
            addView(selected,LinearLayout.LayoutParams(0,-2,1f))
            addView(ImageView(activity).apply {setImageDrawable(Loft.Icon("arrow",Loft.MUTED,resources.displayMetrics.density));rotation=90f},LinearLayout.LayoutParams(activity.dp(24),activity.dp(24)))
        }
        fun updateTitle(){selected.text=SubscriptionClientProfiles.title(field.text.toString());picker.contentDescription="Представляться как: ${selected.text}"}
        field.addTextChangedListener(object:TextWatcher {
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int)=Unit
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){updateTitle()}
            override fun afterTextChanged(s:Editable?)=Unit
        })
        picker.setOnClickListener {
            val profiles=SubscriptionClientProfiles.presets
            DropdownPopup.show(activity,picker,null,profiles.map {DropdownPopup.Item(it.title)}+DropdownPopup.Item("Свой User-Agent"),
                SubscriptionClientProfiles.selected(field.text.toString())) {index->
                profiles.getOrNull(index)?.let {field.setText(it.userAgent)} ?: run {field.requestFocus();field.selectAll()}
            }
        }
        fun label(value:String)=TextView(activity).apply {text=value;textSize=13f;setTextColor(Loft.MUTED);setPadding(0,activity.dp(12),0,activity.dp(8))}
        val deviceHeaders=CheckBox(activity).apply {
            text="Разрешить отдавать HWID";isChecked=initialSendDeviceHeaders
            setTextColor(Loft.INK);textSize=16f;minimumHeight=activity.dp(48)
            buttonTintList=android.content.res.ColorStateList.valueOf(Loft.ACCENT)
            tag="subscription-send-hwid"
        }
        val body=LinearLayout(activity).apply {
            orientation=LinearLayout.VERTICAL;setPadding(activity.dp(20),0,activity.dp(20),activity.dp(8))
            addView(label("Представляться как · для этой подписки"));addView(picker,LinearLayout.LayoutParams(-1,-2))
            addView(label("User-Agent"));addView(field,LinearLayout.LayoutParams(-1,-2))
            addView(label("Меняет заголовок запроса подписки. Формат ответа и ограничения провайдера зависят от сервиса."))
            addView(deviceHeaders,LinearLayout.LayoutParams(-1,-2))
            addView(label("Только этой подписке: идентификатор установки, модель устройства и версия Android. При выключенной галочке эти данные не отправляются."))
        }
        val dialog=ThemedDialogBuilder(activity).setTitle("Клиент подписки")
            .setView(CompactUi.scroll(activity,body,.65f)).setNegativeButton("Отмена",null).setPositiveButton("Сохранить",null).create()
        dialog.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        dialog.setOnShowListener {dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            try {
                val agent=field.text.toString();SubscriptionOptions.header(agent)
                onSelected(agent,deviceHeaders.isChecked)
                dialog.dismiss()
            } catch(error:Exception){field.error=error.message ?: "Не удалось сохранить настройки"}
        }}
        updateTitle();dialog.show();return dialog
    }
}
