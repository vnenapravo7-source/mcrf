package org.mcrf.client

import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** One private BS child, one observational request, and no socket or worker ownership of its own. */
internal class BsLiveTcpOwnerChannel(
    private val generation: Long,
    private val contract: Int,
    private val current: () -> Boolean,
    private val elapsedMs: () -> Long,
    private val send: (ByteArray) -> Boolean,
    private val timeoutMs: Long = 750
) {
    private data class Pending(val id: Long, val reply: CompletableFuture<BsLiveTcpReply?>)

    private val lock = Any()
    private var pending: Pending? = null
    private var nextId = 0L
    private var lastQueuedAt: Long? = null
    private var closed = false

    init {
        require(generation > 0 && timeoutMs in 1..750)
    }

    val supported: Boolean get() = contract == BsLiveTcpReply.CONTRACT

    fun request(): BsLiveTcpReply? {
        val request = synchronized(lock) {
            if (!supported || closed || pending != null || !current() || nextId == Long.MAX_VALUE) return null
            val now = elapsedMs()
            if (lastQueuedAt?.let { now - it < MIN_INTERVAL_MS } == true) return null
            val created = Pending(++nextId, CompletableFuture())
            pending = created
            val command = "BS_NATIVE_LIVE_TCP|$generation|${created.id}\n".toByteArray(Charsets.US_ASCII)
            val queued = try { send(command) } catch (_: RuntimeException) { false }
            if (!queued) {
                pending = null
                return null
            }
            lastQueuedAt = now
            created
        }
        return try {
            val result = request.reply.get(timeoutMs, TimeUnit.MILLISECONDS)
            synchronized(lock) { result.takeIf { pending === request && !closed && current() } }
        } catch (_: TimeoutException) {
            null
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            null
        } finally {
            synchronized(lock) { if (pending === request) pending = null }
        }
    }

    /** Consumes this private record even if unsolicited, stale, malformed or retired. */
    fun offer(line: String): Boolean {
        if (!BsLiveTcpReply.isReply(line)) return false
        synchronized(lock) {
            val request = pending
            if (request != null && !closed && current()) {
                BsLiveTcpReply.parse(line, contract, generation, request.id)?.let(request.reply::complete)
            }
        }
        return true
    }

    fun close() {
        synchronized(lock) {
            closed = true
            pending?.reply?.complete(null)
            pending = null
        }
    }

    private companion object {
        // Allow for pipe scheduling while remaining below the native one-reply-per-second budget.
        const val MIN_INTERVAL_MS = 1200L
    }
}
