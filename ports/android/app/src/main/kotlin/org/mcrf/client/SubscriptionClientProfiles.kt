package org.mcrf.client

/** Request-header presets only; they do not enable device headers or change response parsing. */
object SubscriptionClientProfiles {
    data class Profile(val title: String, val userAgent: String)
    val presets = listOf(
        Profile("MCRF · по умолчанию", SubscriptionOptions.DEFAULT_USER_AGENT),
        Profile("Happ", "Happ"),
        // INCY public subscription contract: INCY/<version>/<platform>.
        Profile("INCY", "INCY/4.0.3/android"),
        Profile("Mihomo · Clash Meta", "clash.meta"),
        Profile("Clash", "clash"),
        Profile("v2rayNG · Android", "v2rayNG"),
        Profile("v2rayN · Windows", "v2rayN"),
        Profile("Hiddify", "Hiddify"),
        Profile("NekoBox", "NekoBox"),
    )
    fun selected(userAgent: String): Int = presets.indexOfFirst { it.userAgent == userAgent }
        .let { if(it < 0) presets.size else it }
    fun title(userAgent: String): String = presets.getOrNull(selected(userAgent))?.title ?: "Свой User-Agent"
}
