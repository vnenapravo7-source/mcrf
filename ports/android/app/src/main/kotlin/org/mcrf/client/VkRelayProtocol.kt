package org.mcrf.client

import java.net.URI
import java.net.URLDecoder
import java.util.Base64
import java.util.UUID

/** Protocol contract adapted from qThrone v1.4.2-beta.2 (GPL-3.0). */
object VkRelayProtocol {
    const val LOGIN_URL = "https://vk.ru/"
    enum class HashSource { MANUAL, AUTOMATIC }
    data class Authorization(val token: String, val user: String, val expiresIn: Long) {
        override fun toString() = "VkAuthorization(redacted)"
    }
    fun trusted(url: String): Boolean = runCatching {
        val u = URI(url); val h = u.host.orEmpty().lowercase()
        u.scheme == "https" && u.userInfo == null && u.port in listOf(-1,443) &&
            (h == "vk.ru" || h.endsWith(".vk.ru") || h == "vk.com" || h.endsWith(".vk.com"))
    }.getOrDefault(false)
    fun newState() = UUID.randomUUID().toString()
    fun isCallback(url: String): Boolean = runCatching {
        val u=URI(url)
        trusted(url) && u.host in listOf("oauth.vk.com","oauth.vk.ru") && u.path=="/blank.html"
    }.getOrDefault(false)
    fun authorizeUrl(state: String,longLived:Boolean=true): String {
        require(Regex("[a-zA-Z0-9-]{16,128}").matches(state))
        val scope=if(longLived)"messages,offline"else"messages"
        return "https://oauth.vk.com/authorize?client_id=6287487&display=mobile&redirect_uri=https%3A%2F%2Foauth.vk.com%2Fblank.html&response_type=token&scope=$scope&v=5.199&state=$state"
    }
    /** A provider rejecting only the duration scope may retry the ordinary grant.
     * A denied grant, untrusted callback or mismatched state never triggers a retry. */
    internal fun longAccessUnavailable(url:String,state:String):Boolean=runCatching {
        if(!isCallback(url))return@runCatching false
        val uri=URI(url)
        val pairs=(uri.rawFragment?.takeIf {it.isNotEmpty()}?:uri.rawQuery.orEmpty()).split('&').map {part->
            val pair=part.split('=',limit=2)
            java.net.URLDecoder.decode(pair[0],"UTF-8") to java.net.URLDecoder.decode(pair.getOrElse(1){""},"UTF-8")
        }
        if(pairs.map {it.first}.distinct().size!=pairs.size)return@runCatching false
        val values=pairs.toMap()
        values["state"]==state&&!values.containsKey("access_token")&&values["error"] in setOf("invalid_scope","unsupported_scope")
    }.getOrDefault(false)
    fun authorization(url: String, state: String): Authorization? = runCatching {
        val u = URI(url)
        if(!isCallback(url)) return null
        val pairs = u.rawFragment.orEmpty().split('&').map { it.split('=',limit=2) }
        if(pairs.any { it.size != 2 }) return null
        val fields = pairs.map { URLDecoder.decode(it[0],"UTF-8") to URLDecoder.decode(it[1],"UTF-8") }
        if(fields.map { it.first }.distinct().size != fields.size) return null
        val m = fields.toMap(); val token = m["access_token"].orEmpty()
        if(m["state"] != state || token.isBlank() || token.length > 8192 || token.any { it.isISOControl() }) return null
        val user=m["user_id"].orEmpty()
        if(!Regex("[1-9][0-9]{0,31}").matches(user)) return null
        Authorization(token,user,(m["expires_in"]?.toLongOrNull() ?: 0).coerceAtLeast(0))
    }.getOrNull()
    fun hash(value: String, kind: String = "qwdtt"): String {
        val input = value.trim()
        val result = if(input.startsWith("https://")) {
            val u = URI(input)
            require(u.scheme == "https" && u.host in listOf("vk.ru","vk.com") && u.port in listOf(-1,443) && u.userInfo == null && u.query == null && u.fragment == null && u.path.startsWith("/call/join/")) { "Нужна ссылка https://vk.ru/call/join/…" }
            u.path.removePrefix("/call/join/")
        } else input
        require(Regex("[A-Za-z0-9_=-]{16,512}").matches(result)) { "Некорректный хеш звонка VK" }
        if(kind in listOf("wdtt","csqtt")) require(runCatching { Base64.getUrlDecoder().decode(result).size == 32 }.getOrDefault(false)) { "Для WDTT/CSQTT нужен 32-байтный хеш звонка" }
        return result
    }
    fun count(value: Int,kind: String): Int {
        require(kind in setOf("qwdtt","wdtt","csqtt"))
        require(value>0) { "Количество звонков должно быть положительным" };return value
    }
    fun calls(values: List<String>, kind: String): List<String> {
        require(kind in setOf("qwdtt","wdtt","csqtt")) { "Неизвестный протокол звонков" }
        require(values.isNotEmpty()) { "Добавьте звонки VK" }
        val hashes = VkHashPool.unique(values).map { hash(it,kind) }.distinct()
        return hashes.map { "https://vk.ru/call/join/$it" }
    }
}

