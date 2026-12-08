package org.mcrf.client

/** Checks one outbound through the current engine, including when a control origin is unavailable. */
internal object ConnectionStartupProbe {
    const val PRIMARY = "https://www.gstatic.com/generate_204"
    const val PACKET_EXIT = "https://1.1.1.1/cdn-cgi/trace"
    const val SECONDARY = "https://www.cloudflare.com/cdn-cgi/trace"

    fun measure(
        configuredUrl: String,
        budgetMs: Int,
        now: () -> Long,
        cancelled: () -> Boolean,
        probe: (String, Int) -> Long,
        onSecondarySuccess: () -> Unit = {}
    ): Long {
        if (budgetMs <= 0 || cancelled()) return -1
        val canRetry = configuredUrl == PRIMARY && budgetMs >= 2000
        val deadline = now() + budgetMs
        val first = probe(configuredUrl, if (canRetry) budgetMs / 2 else budgetMs)
        if (cancelled()) return -1
        if (first >= 0 || !canRetry) return first

        val remaining = (deadline - now()).coerceIn(0L, budgetMs.toLong()).toInt()
        if (remaining < 1000) return -1
        val second = probe(SECONDARY, remaining)
        if (cancelled()) return -1
        if (second >= 0) onSecondarySuccess()
        return second
    }
}
