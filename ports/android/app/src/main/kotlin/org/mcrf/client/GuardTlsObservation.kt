package org.mcrf.client

import java.util.UUID

/** Operator-supplied summary for one capture on an owned network. No packet data is imported. */
internal object GuardTlsObservation {
    private const val validForMs = 15 * 60 * 1000L
    const val maxInputLength = 100
    private val summary = Regex(
        "MCRF-TLS1 ([a-f0-9-]{36}) (OUTER_ONLY|INNER_VISIBLE|INCONCLUSIVE) ([1-9][0-9]{0,2})"
    )

    data class Scope(val profileId: String, val session: LiveConnectionSession)

    data class Request(val id: UUID, val scope: Scope, val startedAtMs: Long) {
        fun accepts(current: Scope?, nowMs: Long): Boolean =
            current == scope && nowMs >= startedAtMs && nowMs - startedAtMs <= validForMs
    }

    enum class Finding { OUTER_ONLY, INNER_VISIBLE, INCONCLUSIVE }

    data class Report(val finding: Finding, val samples: Int)

    sealed interface Status {
        data object Missing : Status
        data object Stale : Status
        data class Current(val report: Report) : Status
    }

    /** Keeps one result in memory. An invalidated result cannot become current again. */
    class Latest {
        private var accepted: Pair<Request, Report>? = null
        private var hadObservation = false

        fun accept(text: String, request: Request, current: Scope?, nowMs: Long): Boolean {
            val report = read(text, request, current, nowMs) ?: return false
            accepted = request to report
            hadObservation = true
            return true
        }

        fun status(current: Scope?, nowMs: Long): Status {
            accepted?.let { (request, report) ->
                if (request.accepts(current, nowMs)) return Status.Current(report)
                accepted = null
            }
            return if (hadObservation) Status.Stale else Status.Missing
        }
    }

    fun read(text: String, request: Request, current: Scope?, nowMs: Long): Report? {
        if (text.length > maxInputLength || !request.accepts(current, nowMs)) return null
        val match = summary.matchEntire(text.trim()) ?: return null
        val (id, finding, samples) = match.destructured
        if (id != request.id.toString()) return null
        return Report(Finding.valueOf(finding), samples.toInt())
    }
}
