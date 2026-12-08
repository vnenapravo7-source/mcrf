package org.mcrf.client

import org.mcrf.engine.spi.v1.Engine

/** One bounded payload owned by the admitted worker until START or shutdown. */
internal class WorkerPreparedStart<T : Any> {
    private data class Entry<T>(val token: String, val mode: Engine.Mode, val payload: T)

    private var entry: Entry<T>? = null
    private var closed = false

    @Synchronized fun put(token: String, mode: Engine.Mode, payload: T) {
        if (!closed) entry = Entry(token, mode, payload)
    }

    @Synchronized fun take(token: String?, mode: Engine.Mode): T? {
        val retained = entry
        entry = null
        return retained?.takeIf { it.token == token && it.mode == mode }?.payload
    }

    @Synchronized fun clear() { entry = null }

    @Synchronized fun close() {
        closed = true
        entry = null
    }
}
