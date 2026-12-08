package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.Base64

/** Private request/reply for one call in one native child. */
internal object VkCallTurnWire {
    const val REQUEST = "VK_AUTH_REQUIRED|"
    const val RESPONSE = "TURN_CREDS|"
    const val CSQTT_CONTRACT = "MCRF_CSQTT_VK_ACCOUNT_BRIDGE_1"
    fun capability(kind: String): String? = when (kind) {
        "qwdtt" -> "MCRF_QWDTT_VK_ACCOUNT_BRIDGE_1"
        "wdtt" -> "MCRF_WDTT_VK_ACCOUNT_BRIDGE_1"
        "csqtt", "csqtt20", "csqtt215", "csqtt25" -> CSQTT_CONTRACT
        else -> null
    }
    private val requestId = Regex("[0-9a-f]{32}")
    private val callHosts = setOf("vk.ru", "vk.com", "m.vk.ru", "m.vk.com")

    class Request private constructor(private val key: String, val hash: String, private val nonce: String) {
        fun cancellation(): ByteArray = command("cancel")

        fun credentials(page: String, json: String): ByteArray? {
            if (!matchesPage(page, hash)) return null
            return encodeCredentials(json)
        }

        internal fun teamsCredentials(json: JSONObject): ByteArray? = encodeCredentials(json.toString())

        private fun encodeCredentials(json: String): ByteArray? {
            if (json.length > 12_288) return null
            return runCatching {
                val response = JSONObject(json)
                val user = response.getString("username")
                val password = response.getString("credential")
                require(validField(user) && validField(password))
                val addresses = response.getJSONArray("urls")
                require(addresses.length() in 1..16)
                val urls = (0 until addresses.length()).map(addresses::getString)
                require(urls.all(::validTurnUrl))
                val payload = JSONObject().put("u", user).put("p", password).put("urls", JSONArray(urls))
                    .toString().toByteArray(Charsets.UTF_8)
                try {
                    command(Base64.getEncoder().encodeToString(payload)).also { require(it.size <= 16_384) }
                } finally {
                    payload.fill(0)
                }
            }.getOrNull()
        }

        private fun command(data: String) = "$RESPONSE$key|$nonce|$data\n".toByteArray(Charsets.US_ASCII)

        override fun toString() = "VkCallTurnRequest(redacted)"

        companion object {
            fun parse(line: String, allowedHashes: Set<String>): Request? {
                if (!line.startsWith(REQUEST) || line.length > 1024) return null
                val fields = line.removePrefix(REQUEST).split('|')
                if (fields.size != 2 || !requestId.matches(fields[1])) return null
                val key = fields[0]
                val hash = runCatching { VkRelayProtocol.hash(key) }.getOrNull() ?: return null
                if (hash !in allowedHashes || (key != hash && !matchesPage(key, hash))) return null
                return Request(key, hash, fields[1])
            }
        }
    }

    fun matchesPage(page: String, hash: String): Boolean = runCatching {
        val uri = URI(page)
        uri.scheme == "https" && uri.host in callHosts && uri.userInfo == null &&
            uri.port in listOf(-1, 443) && uri.rawPath == "/call/join/$hash"
    }.getOrDefault(false)

    internal fun validCredentials(value: JSONObject): Boolean = runCatching {
        validField(value.getString("username")) && validField(value.getString("credential")) &&
            value.getJSONArray("urls").let { urls -> urls.length() in 1..16 && (0 until urls.length()).all { validTurnUrl(urls.getString(it)) } }
    }.getOrDefault(false)

    private fun validField(value: String) = value.isNotBlank() &&
        value.toByteArray(Charsets.UTF_8).size <= 1024 && value.none(Char::isISOControl)

    private fun validTurnUrl(value: String): Boolean = runCatching {
        if (value.length > 512 || ':' !in value) return@runCatching false
        val scheme = value.substringBefore(':')
        if (scheme !in setOf("turn", "turns")) return@runCatching false
        val address = URI("https://" + value.substringAfter(':').removePrefix("//"))
        address.host != null && address.userInfo == null && address.port in 1..65535 &&
            address.rawPath.isEmpty() && address.rawFragment == null &&
            address.rawQuery in listOf(null, "transport=udp", "transport=tcp")
    }.getOrDefault(false)
}
