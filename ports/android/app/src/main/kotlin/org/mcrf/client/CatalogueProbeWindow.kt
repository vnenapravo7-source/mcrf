package org.mcrf.client

import java.util.concurrent.CancellationException

/** A single clock and result window for all backends of one manual measurement. */
internal class CatalogueProbeWindow(ids: Set<String>, millis: Int, private val now: () -> Long) {
    class Expired : CancellationException()

    private val ids = ids.toSet()
    val expiresAt = now() + millis
    private val attempted = HashSet<String>()
    private val completed = LinkedHashMap<String, Long>()
    private var closed = false
    @Volatile var primary: String? = null

    fun remainingMillis() = (expiresAt - now()).coerceAtLeast(0L)
    fun checkOpen() { if (remainingMillis() == 0L) throw Expired() }

    @Synchronized fun started(id: String) {
        if (!closed && remainingMillis() > 0 && id in ids) attempted.add(id)
    }

    @Synchronized fun record(id: String, delay: Long) {
        if (!closed && remainingMillis() > 0 && id in ids && delay >= -1)
            completed.putIfAbsent(id, delay)
    }

    @Synchronized fun finish(): Map<String, Long> {
        closed = true
        // A completed admission failure can arrive without a network attempt.
        val measured = ids.filter { it in attempted || it in completed }
            .associateWith { completed[it] ?: PingStatus.SLOW_RESPONSE }
        return TimedCatalogueProbeDelays(measured, primary, ids - measured.keys)
    }
}

internal class TimedCatalogueProbeDelays(values: Map<String, Long>, val primary: String?, val unstarted: Set<String>) : Map<String, Long> by values
