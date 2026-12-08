package org.mcrf.client

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSearchIndexTest {
    private fun source(name: String) = listOf(
        File("app/src/main/kotlin/org/mcrf/client/$name.kt"),
        File("src/main/kotlin/org/mcrf/client/$name.kt"),
    ).first { it.isFile }.readText()

    @Test fun everyIndexedLabelAndAliasResolvesInAnAvailableLayout() {
        val classic = SettingsSearchIndex.Context(edgePinned = true, customConnectionSwitch = true)
        val layouts = listOf(
            classic,
            classic.copy(orbit = true),
            classic.copy(expressive = true, wallpaper = true, blurSupported = true),
            classic.copy(mode = ExperienceMode.SIMPLE),
            classic.copy(mode = ExperienceMode.SIMPLE, tv = true),
        )
        val separators = Regex("[^\\p{L}\\p{N}]+")
        for (entry in SettingsSearchIndex.entries) {
            val context = layouts.firstOrNull { layout ->
                entry.visible(layout) && ClientSettingsNavigation.visible(entry.page, layout.mode) &&
                    UsageFeatures.visible(entry.page, layout.features)
            } ?: error("No supported layout puts ${entry.title} on ${entry.page}")
            for (name in listOf(entry.title) + entry.aliases) {
                assertTrue("${entry.title} is missing for $name", entry in AssistantDestinations.search(name, context, includeSections = false))
                assertTrue("${entry.title} is missing from Assistant for $name", entry in AssistantDestinations.search(name, context))
                val joined = name.replace(separators, "")
                assertTrue("${entry.title} is missing for $joined", entry in AssistantDestinations.search(joined, context, includeSections = false))
                assertTrue("${entry.title} is missing from Assistant for $joined", entry in AssistantDestinations.search(joined, context))
            }
        }
        assertEquals(SettingsSearchIndex.entries.size, SettingsSearchIndex.entries.distinctBy { Triple(it.page, it.anchor, it.title) }.size)
    }

    @Test fun sharedIndexCoversEverySettingsRootPageAndItsStructuredControls() {
        val sourcePages = Regex("link\\(ClientSettingsNavigation\\.([A-Z_]+),")
        val root = source("MainActivity").substringAfter("private fun settings(page:").substringBefore("private fun settingsPage(")
        val rendered = sourcePages.findAll(root).map { it.groupValues[1] }.toSet()
        val pages = mapOf(
            "VPN" to ClientSettingsNavigation.VPN,
            "BEHAVIOR" to ClientSettingsNavigation.BEHAVIOR,
            "DIAGNOSTICS" to ClientSettingsNavigation.DIAGNOSTICS,
            "ADVANCED" to ClientSettingsNavigation.ADVANCED,
            "UPDATES" to ClientSettingsNavigation.UPDATES,
        )
        assertEquals(pages.keys, rendered)
        val indexed = SettingsSearchIndex.entries.map { it.page }.toSet()
        assertTrue(indexed.containsAll(pages.values + ClientSettingsNavigation.rootLeading + ClientSettingsNavigation.ROUTES))
        assertEquals(ClientSettingsNavigation.ROUTES, AssistantDestinations.search("маршрутизация", includeSections = false).first().page)

        val formFields = Regex("form\\.(?:field|toggle)\\(\"([^\"]+)\"")
        val dnsFields = Regex("(?:toggle|input)\\(\"([^\"]+)\"")
        val anchors = SettingsSearchIndex.entries.map { it.anchor }.toSet()
        for (form in listOf("ClientTunUi", "CoreTuningUi", "OptionalCoreUi", "LanSharingUi")) {
            for (field in formFields.findAll(source(form))) {
                val anchor = "setting.${field.groupValues[1]}"
                assertTrue("$form is missing $anchor", anchor in anchors)
            }
        }
        for (field in dnsFields.findAll(source("AdvancedDnsEditor"))) {
            val anchor = "dns-setting.${field.groupValues[1]}"
            assertTrue("AdvancedDnsEditor is missing $anchor", anchor in anchors)
        }
        assertTrue("dns-setting.strategy" in anchors)
    }
}
