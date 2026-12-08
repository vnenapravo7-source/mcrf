package org.mcrf.client

import android.content.Context
import android.os.SystemClock
import java.util.Locale

internal class EngineOutputJournal(private val context: Context, engine: String) {
    private val source = PREFIX + engine.uppercase(Locale.ROOT)
    private var window = -1L
    private var lines = 0

    @Synchronized fun record(line: String) {
        val second = SystemClock.elapsedRealtime() / 1000
        if (second != window) {
            window = second
            lines = 0
        }
        if (lines < 16) {
            lines++
            ClientEvents.record(context, source, line)
        }
    }

    companion object {
        private const val PREFIX = "Движок: "
        private const val HOST_PREFIX = "Хост движка: "
        const val READY = "Ядро сообщило о готовности"

        fun hostSource(engine: String): String = HOST_PREFIX + engine.uppercase(Locale.ROOT)

        fun isOutput(source: String, line: String): Boolean =
            source.startsWith(PREFIX) && line != READY || source == "Xray" &&
                !line.startsWith("Повторяющиеся сообщения: пропущено ")
        fun engineTag(source: String, line: String): String? =
            when {
                source.startsWith(HOST_PREFIX) -> source.removePrefix(HOST_PREFIX)
                source.startsWith(PREFIX) -> source.removePrefix(PREFIX)
                isOutput(source, line) -> source.uppercase(Locale.ROOT)
                else -> null
            }?.takeIf(String::isNotBlank)
    }
}
