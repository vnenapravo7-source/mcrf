package org.mcrf.client

import java.net.URI

/** Canonical room URL shared by the DION profile importer and VPS provisioner. */
object DionRoom {
    private val slugPattern = Regex("[A-Za-z0-9_-]{1,256}")

    @JvmStatic fun normalize(raw: String): String {
        val value = raw.trim()
        require(value.isNotEmpty() && value.length <= 8192)
        val normalized = when {
            value.startsWith("https://", true) -> value
            value.startsWith("dion://", true) -> "https://dion.vc/event/${value.substringAfter("://")}"
            value.startsWith("dion.vc/event/", true) -> "https://$value"
            else -> "https://dion.vc/event/$value"
        }
        val uri = URI(normalized)
        require(uri.scheme.equals("https", true) && uri.host.equals("dion.vc", true) && uri.userInfo == null && uri.fragment == null && uri.port in listOf(-1, 443))
        require(uri.rawQuery == null || uri.rawQuery == "showWeb=true")
        val path = uri.path
        require(path.startsWith("/event/"))
        val slug = path.removePrefix("/event/")
        require(slugPattern.matches(slug))
        return "https://dion.vc/event/$slug"
    }
}
