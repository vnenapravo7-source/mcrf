package org.mcrf.client

import android.text.TextUtils
import android.view.Gravity
import android.widget.LinearLayout

/** Manual entries keep server actions and never acquire subscription fields. */
internal object ManualServersUi {
    class Actions(
        val entries: () -> List<ServerImport.Server>,
        val edit: (ServerImport.Server, () -> Unit) -> Unit,
        val toggle: (ServerImport.Server, () -> Unit) -> Unit,
    )

    fun append(activity: MainActivity, parent: LinearLayout, actions: Actions, changed: () -> Unit) = with(activity) {
        val entries = actions.entries()
        val hidden = ServerVisibility.hidden(this)
        parent.addView(text("Ручные серверы · ${entries.size}", 15, Loft.INK).apply {
            tag = "subscriptions-manual-heading"
            isAccessibilityHeading = true
        }, space(12, 8))
        parent.addView(text("Без источника обновления. Параметры можно изменить карандашом.", 12, Loft.MUTED), space(4, 8))
        entries.forEach { entry ->
            val isHidden = entry.id in hidden
            parent.addView(LinearLayout(this).apply {
                tag = "subscriptions-manual-${entry.id}"
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(56)
                addView(LinearLayout(this@with).apply {
                    orientation = LinearLayout.VERTICAL
                    setPaddingRelative(dp(8), dp(6), dp(4), dp(6))
                    addView(text(ServerDisplay.name(entry), 14, Loft.INK).apply {
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                    })
                    addView(text(ServerDisplay.protocol(entry) + if (isHidden) " · скрыт" else "", 12, Loft.MUTED))
                }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(iconButton(if (isHidden) "eye-off" else "eye",
                    if (isHidden) "Показать сервер ${entry.name}" else "Скрыть сервер ${entry.name}", 20).apply {
                    tag = "subscriptions-manual-visibility-${entry.id}"
                    setOnClickListener { actions.toggle(entry, changed) }
                }, LinearLayout.LayoutParams(dp(48), dp(48)))
                addView(iconButton("edit", "Редактировать сервер ${entry.name}", 20).apply {
                    tag = "subscriptions-manual-edit-${entry.id}"
                    setOnClickListener { actions.edit(entry, changed) }
                }, LinearLayout.LayoutParams(dp(48), dp(48)))
            }, LinearLayout.LayoutParams(-1, -2))
        }
    }
}
