package org.mcrf.client

import java.util.concurrent.CancellationException

/** A single clock and result window for all backends of one manual measurement. */
internal class CatalogueProbeWindow(ids: Set<String>, millis: Int, private val now: () -> Long) {
    class Expired : CancellationException()

    private val ids = ids.toSet()
    private val expiresAt = now() + millis
    private val completed = LinkedHashMap<String, Long>()
    private var closed = false
    @Volatile var primary: String? = null

    fun remainingMillis() = (expiresAt - now()).coerceAtLeast(0L)
    fun checkOpen() { if (remainingMillis() == 0L) throw Expired() }

    @Synchronized fun record(id: String, delay: Long) {
        if (!closed && remainingMillis() > 0 && id in ids && delay >= -1)
            completed.putIfAbsent(id, delay)
    }

    @Synchronized fun finish(): Map<String, Long> {
        closed = true
        return TimedCatalogueProbeDelays(ids.associateWith { completed[it] ?: PingStatus.SLOW_RESPONSE }, primary)
    }
}

internal class TimedCatalogueProbeDelays(values: Map<String, Long>, val primary: String?) : Map<String, Long> by values
