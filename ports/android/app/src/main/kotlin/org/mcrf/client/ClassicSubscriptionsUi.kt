package org.mcrf.client

import android.app.AlertDialog
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import org.json.JSONObject

/** The classic connection list opens the same themed surface as its other editors. */
internal object ClassicSubscriptionsUi {
    fun show(
        activity: MainActivity,
        subscriptions: () -> List<JSONObject>,
        add: () -> Unit,
        refresh: (JSONObject, () -> Unit) -> Unit,
        manual: ManualServersUi.Actions,
        closed: () -> Unit,
        actions: (View, JSONObject, () -> Unit, () -> Unit) -> Unit,
    ) = with(activity) {
        lateinit var dialog: AlertDialog
        val body = EditorLayout.body(this).apply { tag = "classic-subscriptions-dialog" }
        val scroll = CompactUi.scroll(this, body)
        fun redraw() {
            if (!dialog.isShowing) return
            val position = scroll.scrollY
            body.removeAllViews()
            val current = subscriptions()
            if (current.isEmpty()) {
                body.addView(text("Подписок пока нет", 15, Loft.MUTED), space(4, 4))
            }
            for (subscription in current) {
                val id = subscription.getString("id")
                val name = SubscriptionGrouping.title(subscription)
                val count = subscription.getJSONArray("servers").length()
                val summary = buildString {
                    append("Серверов: $count")
                    if (subscription.optBoolean("hidden")) append(" · скрыта")
                    if (SubscriptionRulePolicy.pending(subscription)) append(" · обновлены правила")
                }
                body.addView(card().apply {
                    tag = "classic-subscription-$id"
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPaddingRelative(dp(12), dp(8), dp(4), dp(8))
                    val more = iconButton("more", "Действия подписки $name").apply {
                        tag = "classic-subscription-actions-$id"
                        setOnClickListener { anchor -> actions(anchor, subscription, dialog::dismiss, ::redraw) }
                    }
                    val labels = LinearLayout(this@with).apply {
                        orientation = LinearLayout.VERTICAL
                        minimumHeight = dp(48)
                        gravity = Gravity.CENTER_VERTICAL
                        isFocusable = true
                        contentDescription = "$name. $summary. Действия подписки"
                        setOnClickListener { more.performClick() }
                        addView(text(name, 15, Loft.INK).apply {
                            maxLines = 2
                            ellipsize = TextUtils.TruncateAt.END
                        })
                        addView(text(summary, 12, Loft.MUTED), space(4, 0))
                    }
                    addView(labels, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(iconButton("refresh", "Обновить подписку $name").apply {
                        tag = "classic-subscription-refresh-$id"
                        setOnClickListener { refresh(subscription, ::redraw) }
                    }, LinearLayout.LayoutParams(dp(48), dp(48)))
                    addView(more, LinearLayout.LayoutParams(dp(48), dp(48)))
                }, space(0, 8))
            }
            ManualServersUi.append(activity, body, manual, ::redraw)
            AppTypography.applyTree(body)
            scroll.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    scroll.viewTreeObserver.removeOnPreDrawListener(this)
                    if (dialog.isShowing) scroll.scrollTo(0, position)
                    return true
                }
            })
        }
        dialog = ThemedDialogBuilder(this, compactActions = true).setTitle("Подписки")
            .setView(scroll)
            .setNegativeButton("Закрыть", null)
            .setPositiveButton("Добавить") { _, _ -> add() }
            .show()
        dialog.setOnDismissListener { closed() }
        redraw()
    }
}
