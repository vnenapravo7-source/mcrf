package org.mcrf.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSearchTargetTest {
    private fun target(query: String) = AssistantDestinations.search(query, includeSections = false).first().anchor

    @Test fun exactSettingsOpenTheirOwnEditor() {
        assertEquals("dns-setting.remoteNoAAAA", target("DNS IPv6 AAAA"))
        assertEquals("setting.mtu", target("MTU"))
        assertEquals("advanced-tls", target("TLS фрагментация"))
        assertEquals("setting.xrayMuxDefault", target("Xray mux"))
        assertEquals("geo-databases-card", target("geosite"))
        assertEquals("advanced-core", target("multiplex"))
        assertEquals("dns-setting.cache", target("  кЭШ "))
        assertEquals("behavior.recovery", target("автовосстановление"))
        assertEquals("proxy-edit-auth", target("авторизация пароль"))
        assertEquals("lan-sharing-addresses", target("hotspot адрес телефона"))
    }

    @Test fun settingsAcceptTyposWrongLayoutVoiceAndOmittedSpaces() {
        for (query in listOf("kill", "KiLl SwItCh", "killswitch", "килл свитч", "киллсвитч", "лшдд ыцшеср", "где включить kill switch")) {
            assertEquals(query, "vpn-kill-switch", target(query))
        }
        assertTrue(AssistantDestinations.search("klil swtich").any { it.anchor == "vpn-kill-switch" })
        assertEquals("dns-setting.timeout", target("таймаутднс"))
        assertTrue(AssistantDestinations.search("автавосстановление").any { it.anchor == "behavior.recovery" })
        assertTrue(AssistantDestinations.search("жщъйфываюжщъ").isEmpty())
        assertTrue(AssistantDestinations.search("   ").isEmpty())
    }

    @Test fun anExactAssistantSectionDoesNotHideSettingsResults() {
        val context = SettingsSearchIndex.Context(features = UsageFeatures.Feature.entries.toSet())
        val settings = AssistantDestinations.search("WARP", context, includeSections = false)
        val assistant = AssistantDestinations.search("WARP", context)
        assertTrue(settings.any { it.anchor == "additional-engine-warpscout" })
        assertEquals("WARP", assistant.first().page)
        assertEquals(settings, assistant.filter { it in settings })
    }

    @Test fun filtersMirrorModeFeaturesDeviceAndLayout() {
        val expert = SettingsSearchIndex.Context()
        val simple = expert.copy(mode = ExperienceMode.SIMPLE)
        val proxyOnly = expert.copy(features = setOf(UsageFeatures.Feature.PROXY))
        val vpnOnly = expert.copy(features = setOf(UsageFeatures.Feature.VPN))
        fun has(query: String, anchor: String, context: SettingsSearchIndex.Context) =
            AssistantDestinations.search(query, context).any { it.anchor == anchor }

        assertTrue(has("kill", "vpn-kill-switch", expert))
        assertFalse(has("kill", "vpn-kill-switch", simple))
        assertTrue(has("автовосстановление", "behavior.recovery", simple))
        assertTrue(has("бета обновления", "mobile-beta-updates", simple))
        assertFalse(has("порт локального прокси", "setting.mixedPort", vpnOnly))
        assertTrue(has("порт локального прокси", "setting.mixedPort", proxyOnly))
        assertFalse(has("ipv6 в tun", "setting.ipv6", proxyOnly))
        assertFalse(has("fakeip", "dns-setting.fakeIp", proxyOnly))
        assertTrue(has("fakeip", "dns-setting.fakeIp", proxyOnly.copy(configuredFakeIp = true)))
        assertFalse(has("android http proxy", "setting.httpProxy", proxyOnly))
        assertTrue(has("android http proxy", "setting.httpProxy", proxyOnly.copy(configuredHttpProxy = true)))
        assertFalse(has("подсеть turn", "vk-turn-subnet-row", vpnOnly))
        assertTrue(has("разрешить работу в фоне", "background-settings", simple.copy(tv = true)))
        assertTrue(has("шрифт акцентов", "appearance-display-font", simple.copy(tv = true)))
        assertFalse(has("свайпы", "section-swipes-enabled", expert.copy(expressive = true)))
        assertTrue(has("свайпы", "sectionSwipesEnabled", expert.copy(expressive = true)))
        assertFalse(has("плотность карточек", "expressiveWallpaperSurfaceOpacity", expert.copy(expressive = true)))
        assertTrue(has("плотность карточек", "expressiveWallpaperSurfaceOpacity", expert.copy(expressive = true, wallpaper = true)))
        assertFalse(has("интенсивность размытия", "expressiveNavigationBlurIntensity", expert.copy(expressive = true, blurSupported = true, blurEnabled = false)))
        assertTrue(has("интенсивность размытия", "expressiveNavigationBlurIntensity", expert.copy(expressive = true, blurSupported = true)))
    }
}
