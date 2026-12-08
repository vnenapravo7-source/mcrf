package org.mcrf.engines.singbox

/** Only a numeric location for two intrinsic outbound option errors crosses IPC. */
internal object SingBoxValidationField {
    private val location = Regex("""^initialize outbound\[(0|[1-9][0-9]{0,3})\] vless\[[^\]\r\n]{1,256}\]: """)

    fun of(message: String?): String {
        if (message == null || message.length > 4096) return "config"
        val match = location.find(message) ?: return "config"
        val cause = message.substring(match.range.last + 1).removePrefix("create client transport: xhttp: ")
        if (!cause.startsWith("unknown uTLS fingerprint: ") &&
            !cause.startsWith("v2ray-xhttp: session_table/session_length yield fewer than ")) return "config"
        return "outbound_${match.groupValues[1]}"
    }
}
