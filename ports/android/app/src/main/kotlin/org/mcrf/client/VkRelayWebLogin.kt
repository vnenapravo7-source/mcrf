package org.mcrf.client

/** Standard web login, not the embedded-app branch. No injected bridge or credential interception. */
object VkRelayWebLogin {
    private val websiteHosts = setOf("vk.ru", "m.vk.ru", "vk.com", "m.vk.com")
    private val loginHosts = setOf("login.vk.ru", "login.vk.com", "id.vk.ru", "id.vk.com")
    private val sessionCookies = setOf("remixsid", "remixsid6")

    internal fun isWebsite(url: String): Boolean =
        VkRelayProtocol.trusted(url) && runCatching { java.net.URI(url).host in websiteHosts }.getOrDefault(false)

    internal fun requiresBrowserLogin(url: String): Boolean =
        VkRelayProtocol.trusted(url) && runCatching { java.net.URI(url).host in loginHosts }.getOrDefault(false)

    internal fun hasBrowserSession(cookies: String?): Boolean =
        cookies.orEmpty().split(';').any { cookie ->
            val name = cookie.substringBefore('=').trim()
            name in sessionCookies && cookie.substringAfter('=', "").isNotBlank()
        }

    fun browserAgent(default:String)=default.replace("; wv", "").replace(" Version/4.0", "")
    fun desktopAgent(default:String):String {
        val chrome=Regex("Chrome/[0-9.]+").find(default)?.value?:return browserAgent(default)
        return "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) $chrome Safari/537.36"
    }
}
