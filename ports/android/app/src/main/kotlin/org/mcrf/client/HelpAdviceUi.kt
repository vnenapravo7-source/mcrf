package org.mcrf.client

import android.widget.LinearLayout

internal object HelpAdviceUi {
    fun show(
        activity: MainActivity,
        title: String,
        message: String,
        actionTitle: String? = "Открыть настройку",
        action: () -> Unit = {},
    ) = with(activity) {
        lateinit var dialog: android.app.AlertDialog
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(16))
        }
        body.addView(CompactUi.scroll(this, text(message, 16, Loft.INK), .48f), space(0, 16))
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.END
        }
        fun add(label: String, weight: Float, separated: Boolean, click: () -> Unit) {
            val button = StandardButtons.compact(this, button(label, false)).apply {
                textSize = 13f
                minHeight = dp(48)
                setPadding(dp(6), dp(5), dp(6), dp(5))
                setOnClickListener { click() }
            }
            actions.addView(button, LinearLayout.LayoutParams(if (weight > 0f) 0 else -2, -2, weight).apply {
                if (separated) marginStart = dp(10)
            })
        }
        add("Назад", if (actionTitle == null) 0f else 1f, false) { dialog.dismiss() }
        if (actionTitle != null) add(actionTitle, 1.5f, true) {
            dialog.dismiss()
            action()
        }
        body.addView(actions)
        dialog = ThemedDialogBuilder(this).setTitle(title).setView(body).create()
        dialog.show()
    }
}
