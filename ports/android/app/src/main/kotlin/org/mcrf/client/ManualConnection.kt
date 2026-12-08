package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.UUID

/** Volatile templates for the existing editor. Only the validated output reaches the catalogue. */
internal object ManualConnection {
    val protocols = linkedMapOf(
        "vless" to "VLESS", "vmess" to "VMess", "trojan" to "Trojan", "shadowsocks" to "Shadowsocks",
        "hysteria2" to "Hysteria2", "tuic" to "TUIC", "anytls" to "AnyTLS", "socks" to "SOCKS5",
        "http" to "HTTP", "wireguard" to "WireGuard"
    )
    private val requiredTls = setOf("trojan", "hysteria2", "tuic", "anytls")
    fun optionalTls(protocol: String) = protocol in setOf("vless", "vmess", "http")

    fun draft(protocol: String): ServerImport.Server {
        val label = protocols.getValue(protocol)
        val endpoint = if (protocol == "wireguard") JSONObject().put("type", protocol)
            .put("peers", JSONArray().put(JSONObject().put("port", 0).put("public_key", "")
                .put("allowed_ips", JSONArray()))) else null
        val outbound = if (endpoint == null) JSONObject().put("type", protocol).apply {
            if (protocol == "shadowsocks" || protocol in requiredTls) put("password", "")
            if (protocol == "shadowsocks") put("method", "")
            if (protocol == "vless") put("flow", "")
            if (protocol == "vmess") put("security", "auto")
            if (protocol == "socks") put("version", "5")
            if (protocol in requiredTls || optionalTls(protocol))
                put("tls", JSONObject().put("enabled", protocol in requiredTls))
        } else null
        return ServerImport.Server("", label, protocol, "", 0, outbound, endpoint, null, routingRules = "mcrf")
    }

    fun prepare(candidate: ServerImport.Server, source: String): ImportPlan {
        val plan = ImportPlan.prepare(source) { error("Ручной ввод не загружает подписки.") }
        val parsed = plan.entries.single()
        require(parsed.protocol == candidate.protocol)
        return plan.withRoutingChoices(mapOf(parsed.id to (candidate.routingRules ?: "mcrf")), emptySet())
    }

    fun source(candidate: ServerImport.Server): String {
        candidate.endpoint?.let { return WireGuardProfile.fromEndpoint(it, candidate.name, candidate.profileDns).conf() }
        val node = JSONObject(requireNotNull(candidate.outbound).toString())
        val host = if (':' in candidate.host) "[${candidate.host}]" else candidate.host
        val address = runCatching { URI("tcp://$host:${candidate.port}") }.getOrNull()
        require(address?.host != null && address.port == candidate.port && address.rawUserInfo == null &&
            address.rawPath.isNullOrEmpty() && address.rawQuery == null && address.rawFragment == null) {
            "Введите домен или IP без схемы, пути и порта."
        }
        val protocol = candidate.protocol
        if (protocol in setOf("vless", "vmess", "tuic")) {
            val uuid = node.optString("uuid").trim()
            require(runCatching { UUID.fromString(uuid).toString().equals(uuid, true) }.getOrDefault(false)) {
                "Укажите полный UUID подключения."
            }
            node.put("uuid", uuid)
        }
        if (protocol in requiredTls || protocol == "shadowsocks") {
            require(node.optString("password").isNotEmpty()) { "Укажите пароль подключения." }
        }
        if (protocol == "shadowsocks") require(node.optString("method").isNotEmpty()) { "Укажите шифр Shadowsocks." }
        if (protocol in setOf("socks", "http")) {
            if (node.optString("username").isEmpty()) {
                require(node.optString("password").isEmpty()) { "Укажите логин для доступа с паролем." }
                node.remove("username")
                node.remove("password")
            }
        }
        node.optJSONObject("tls")?.let { tls ->
            if (!tls.optBoolean("enabled")) node.remove("tls")
            else if (tls.optString("server_name").isEmpty()) tls.remove("server_name")
        }
        return node.put("name", candidate.name).toString()
    }
}
