package org.mcrf.client

import android.app.AlertDialog
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.LinearLayout
import android.widget.ScrollView

internal object PrimaryFallbackOrderUi {
    fun show(
        activity: MainActivity,
        primary: ClientPrimaryCorePolicy.Core,
        available: List<ClientPrimaryCorePolicy.Core>,
        onSaved: () -> Unit,
    ) = with(activity) {
        val saved = prefs.getString(PrimaryFallbackPolicy.ORDER_KEY, "").orEmpty()
        val draft = PrimaryFallbackPolicy.order(primary.id, saved).drop(1).toMutableList()
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPaddingRelative(dp(16), dp(8), dp(16), dp(12))
        }
        body.addView(text("1. ${primary.label} · основной", 15, Loft.INK), space(0, 8))
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            tag = "primary-fallback-draft"
        }
        body.addView(list)
        val add = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(add)
        fun render() {
            list.removeAllViews()
            add.removeAllViews()
            if (draft.isEmpty()) list.addView(text("Запасных движков нет", 13, Loft.MUTED), space(6, 8))
            draft.forEachIndexed { index, id ->
                val engine = ClientPrimaryCorePolicy.Core.parse(id)
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    tag = "primary-fallback-row-$id"
                    background = Loft.glass(activity, 12)
                }
                row.addView(iconButton("more", "Переместить ${engine.label}").apply {
                    tag = "primary-fallback-move-$id"
                    var startY=0f
                    var dragging=false
                    val slop=ViewConfiguration.get(activity).scaledTouchSlop
                    setOnTouchListener { handle,event->
                        when(event.actionMasked){
                            MotionEvent.ACTION_DOWN->{
                                startY=event.rawY
                                dragging=false
                                handle.isPressed=true
                                handle.parent.requestDisallowInterceptTouchEvent(true)
                                true
                            }
                            MotionEvent.ACTION_MOVE->{
                                val offset=event.rawY-startY
                                if(draft.size>1&&(dragging||kotlin.math.abs(offset)>slop)){
                                    dragging=true
                                    handle.isPressed=false
                                    row.translationZ=dp(8).toFloat()
                                    row.translationY=offset.coerceIn(-row.top.toFloat(),(list.height-row.bottom).coerceAtLeast(0).toFloat())
                                }
                                true
                            }
                            MotionEvent.ACTION_UP,MotionEvent.ACTION_CANCEL->{
                                val from=draft.indexOf(id)
                                val center=row.top+row.height/2f+row.translationY
                                val drop=dragging&&event.actionMasked==MotionEvent.ACTION_UP
                                val to=if(drop)(0 until list.childCount).minByOrNull {position->
                                    val candidate=list.getChildAt(position)
                                    kotlin.math.abs(center-candidate.top-candidate.height/2f)
                                }?:from else from
                                val click=!dragging&&event.actionMasked==MotionEvent.ACTION_UP
                                val reorder=drop&&from>=0&&to in draft.indices&&to!=from
                                dragging=false
                                handle.isPressed=false
                                row.translationZ=0f
                                row.translationY=0f
                                handle.parent.requestDisallowInterceptTouchEvent(false)
                                if(click)handle.performClick()
                                if(reorder){
                                    draft.add(to,draft.removeAt(from))
                                    list.post {if(list.isAttachedToWindow)render()}
                                }
                                true
                            }
                            else->false
                        }
                    }
                    setOnClickListener {
                        if (draft.size < 2) return@setOnClickListener
                        val destination = if (index == 0) 1 else 0
                        val direction = if (index == 0) "Переместить ниже" else "Переместить выше"
                        DropdownPopup.show(activity, this, null, listOf(DropdownPopup.Item(direction)), -1) {
                            draft.add(destination, draft.removeAt(index))
                            render()
                        }
                    }
                }, LinearLayout.LayoutParams(dp(48), dp(48)))
                row.addView(text("${index + 2}. ${engine.label}", 14, Loft.INK),
                    LinearLayout.LayoutParams(0, -2, 1f))
                row.addView(iconButton("close", "Убрать ${engine.label} из резерва").apply {
                    tag = "primary-fallback-remove-$id"
                    setOnClickListener {
                        draft.remove(id)
                        render()
                    }
                }, LinearLayout.LayoutParams(dp(48), dp(48)))
                list.addView(row, space(0, 6))
            }
            available.filterNot { it.id in draft }.forEach { engine ->
                add.addView(button("Добавить ${engine.label}", false).apply {
                    tag = "primary-fallback-add-${engine.id}"
                    setOnClickListener {
                        draft.add(engine.id)
                        render()
                    }
                }, space(0, 6))
            }
        }
        render()
        val dialog = ThemedDialogBuilder(this)
            .setTitle("Порядок запасных движков")
            .setView(ScrollView(this).apply { addView(body) })
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Сохранить", null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val current = prefs.getString(PrimaryFallbackPolicy.ORDER_KEY, "").orEmpty()
            if (current != saved) {
                toast("Порядок изменился. Откройте настройки резерва снова.")
                dialog.dismiss()
                return@setOnClickListener
            }
            val value = draft.joinToString(",").ifEmpty { PrimaryFallbackPolicy.NO_RESERVE }
            if (prefs.edit().putString(PrimaryFallbackPolicy.ORDER_KEY, value).commit()) {
                onSaved()
                dialog.dismiss()
            } else toast("Не удалось сохранить порядок.")
        }
    }
}
