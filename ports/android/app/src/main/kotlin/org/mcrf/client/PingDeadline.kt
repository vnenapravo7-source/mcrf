package org.mcrf.client

import android.view.View

enum class PingDeadline(val millis: Int?, val label: String) {
    FIVE(5_000, "5 сек"),
    SEVEN(7_000, "7 сек"),
    NINE(9_000, "9 сек"),
    TWELVE(12_000, "12 сек"),
    ENGINE(null, "Без ограничений");

    companion object {
        private const val KEY = "pingDeadline"

        internal fun selected(activity: MainActivity): PingDeadline =
            entries.firstOrNull { it.name == activity.prefs.getString(KEY, null) } ?: SEVEN

        internal fun bind(activity: MainActivity, button: View) {
            button.setOnLongClickListener { anchor ->
                DropdownPopup.show(activity, anchor, "Лимит всего замера",
                    entries.map { DropdownPopup.Item(it.label) }, selected(activity).ordinal) { index ->
                    activity.prefs.edit().putString(KEY, entries[index].name).apply()
                }
                true
            }
        }
    }
}
