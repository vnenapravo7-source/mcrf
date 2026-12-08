package org.mcrf.client

/** Version 1 is a snapshot of BS-owned protected TCP forwards, without byte counters.
 * Enable parsing only after verifying the exact signed module's scope. */
internal sealed interface BsLiveTcpReply {
    data object Unavailable : BsLiveTcpReply
    data class Available(val destinations: List<String>, val truncated: Boolean) : BsLiveTcpReply

    companion object {
        const val CONTRACT = 1
        private const val PREFIX = "MCRF_BS_LIVE_TCP_RESULT"
        private const val MAX_BYTES = 4096
        private const val MAX_ROWS = 64
        private val hexWord = Regex("[0-9a-f]{1,4}")

        fun isReply(line: String): Boolean = line == PREFIX || line.startsWith("$PREFIX ")

        fun parse(line: String, contract: Int, generation: Long, requestId: Long): BsLiveTcpReply? {
            if (contract != CONTRACT || generation <= 0 || requestId <= 0 ||
                line.length > MAX_BYTES || line.any { it !in ' '..'~' }) return null
            val header = "$PREFIX $generation $requestId "
            if (!line.startsWith(header)) return null
            val fields = line.substring(header.length).split(' ', limit = MAX_ROWS + 2)
            val status = fields.first()
            if (status == "unavailable") return Unavailable.takeIf { fields.size == 1 }
            if (status !in setOf("complete", "truncated") || fields.size > MAX_ROWS + 1) return null
            val destinations = fields.drop(1)
            if (!destinations.all(::canonicalEndpoint)) return null
            return Available(destinations, truncated = status == "truncated")
        }

        private fun canonicalEndpoint(text: String): Boolean {
            if (text.length !in 7..53) return false
            val portAt = text.lastIndexOf(':')
            if (portAt <= 0 || decimal(text.substring(portAt + 1), 1, 65535) == null) return false
            val host = text.substring(0, portAt)
            return if (host.startsWith('[') && host.endsWith(']')) canonicalIpv6(host.substring(1, host.length - 1))
            else canonicalIpv4(host, allowUnspecified = false)
        }

        private fun decimal(text: String, minimum: Int, maximum: Int): Int? {
            if (text.isEmpty() || text.length > 5 || text.any { it !in '0'..'9' } ||
                text.length > 1 && text.startsWith('0')) return null
            return text.toInt().takeIf { it in minimum..maximum }
        }

        private fun canonicalIpv4(text: String, allowUnspecified: Boolean): Boolean {
            val parts = text.split('.')
            return parts.size == 4 && parts.all { decimal(it, 0, 255) != null } &&
                (allowUnspecified || text != "0.0.0.0")
        }

        private fun canonicalIpv6(text: String): Boolean {
            if (text.length !in 2..45 || text == "::") return false
            // Rust's SocketAddr display uses dotted notation only for IPv4-mapped IPv6.
            if ('.' in text) return text.startsWith("::ffff:") &&
                canonicalIpv4(text.removePrefix("::ffff:"), allowUnspecified = true)
            val halves = text.split("::", limit = 3)
            if (halves.size > 2) return false
            fun segment(value: String): List<Int>? = if (value.isEmpty()) emptyList()
                else value.split(':').map { word ->
                    if (!hexWord.matches(word)) return null
                    word.toInt(16)
                }
            val left = segment(halves.first()) ?: return false
            val right = segment(halves.getOrElse(1) { "" }) ?: return false
            val zeros = 8 - left.size - right.size
            if (halves.size == 1 && zeros != 0 || halves.size == 2 && zeros < 2) return false
            val words = left + List(zeros) { 0 } + right
            if (words.take(5).all { it == 0 } && words[5] == 0xffff) return false
            return text == renderIpv6(words)
        }

        private fun renderIpv6(words: List<Int>): String {
            var bestStart = 0
            var bestLength = 1
            var runStart = 0
            for ((index, word) in words.withIndex()) {
                if (word != 0) {
                    runStart = index + 1
                } else if (index - runStart + 1 > bestLength) {
                    bestStart = runStart
                    bestLength = index - runStart + 1
                }
            }
            fun render(values: List<Int>) = values.joinToString(":") { it.toString(16) }
            if (bestLength == 1) return render(words)
            return render(words.take(bestStart)) + "::" + render(words.drop(bestStart + bestLength))
        }
    }
}
