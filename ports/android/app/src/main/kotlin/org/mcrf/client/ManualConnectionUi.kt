package org.mcrf.client

import android.view.View
import android.view.accessibility.AccessibilityNodeInfo

internal fun MainActivity.addConnectionOptionsTo(paste: View) {
    val tv = TvUi.enabled(this)
    val label = "Другие способы добавления подключения"
    paste.setOnLongClickListener {
        if (!working()) {
            val actions = buildList<Pair<String, () -> Unit>> {
                if (!tv) add("Сканировать QR-код" to this@addConnectionOptionsTo::scanServerQr)
                add("Ввести вручную" to this@addConnectionOptionsTo::chooseManualConnectionProtocol)
                add("Импортировать из файла" to this@addConnectionOptionsTo::openConnectionImportFile)
            }
            connectionChoices("Добавить подключение", actions)
        }
        true
    }
    paste.accessibilityDelegate = object : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            val action = AccessibilityNodeInfo.AccessibilityAction.ACTION_LONG_CLICK
            info.removeAction(action)
            info.addAction(AccessibilityNodeInfo.AccessibilityAction(action.id, label))
        }
    }
}

private fun MainActivity.chooseManualConnectionProtocol() {
    connectionChoices("Протокол подключения", ManualConnection.protocols.map { (protocol, label) ->
        label to { if (!working()) ConnectionEditor(this, ManualConnection.draft(protocol), creating = true).show(); Unit }
    })
}

private fun MainActivity.connectionChoices(title: String, actions: List<Pair<String, () -> Unit>>) {
    val body = EditorLayout.body(this)
    val dialog = ThemedDialogBuilder(this).setTitle(title).setView(CompactUi.scroll(this, body))
        .setNegativeButton("Отмена", null).create()
    actions.forEach { (label, selected) ->
        body.addView(button(label, false).apply {
            minimumHeight = dp(48)
            setOnClickListener { dialog.dismiss(); selected() }
        }, space(0, 8))
    }
    dialog.show()
}
