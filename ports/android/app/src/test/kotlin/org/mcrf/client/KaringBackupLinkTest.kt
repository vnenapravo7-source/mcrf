package org.mcrf.client

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.URLEncoder
import java.security.cert.Certificate
import java.util.concurrent.CancellationException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.net.ssl.HttpsURLConnection
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class KaringBackupLinkTest {
    private val archiveUrl = "https://download.fixture.invalid:8444/releases/config.zip?sig=a%2Bb%26c"
    private val subscriptionUrl = "https://subscription.fixture.invalid/path?token=synthetic"
    private val profiles = "karing_subscribe.json"

    private fun link(url: String) = "karing://restore-backup?url=" + URLEncoder.encode(url, "UTF-8")

    private fun group(vararg nodes: JSONObject, url: String = "", title: String = "Fixture subscription") = JSONObject()
        .put("groupid", "fixture").put("enable", true).put("remark", title)
        .put("urlOrPath", url).put("servers", JSONArray(nodes.toList()))

    private fun node(tag: String) = JSONObject().put("type", "socks").put("tag", tag)
        .put("server", "proxy.fixture.invalid").put("server_port", 1080).put("version", "5")
        .put("groupid", "fixture").put("latency", 17).put("attach", "synthetic-private-cache")

    private fun profileData(vararg groups: JSONObject) = JSONObject().put("items", JSONArray(groups.toList())).toString().toByteArray()

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray = ByteArrayOutputStream().apply {
        ZipOutputStream(this).use { out -> entries.forEach { (name, value) ->
            out.putNextEntry(ZipEntry(name))
            out.write(value)
            out.closeEntry()
        } }
    }.toByteArray()

    @Test fun onlyRestoreActionAcceptsOneEncodedHttpsAddress() {
        assertTrue(KaringBackupLink.matches(link(archiveUrl)))
        assertFalse(KaringBackupLink.matches("karing://connect"))
        assertFalse(KaringBackupLink.matches("karing://restore-backup.example?url=bad"))
        assertEquals(archiveUrl, KaringBackupLink.address(link(archiveUrl)).toString())
        for (value in listOf(link("http://fixture.invalid/config.zip"), link("file:///data/local/config.zip"),
            link("https://credentials:secret@fixture.invalid/config.zip"), link("https://fixture.invalid/config.zip#private"),
            link("https://fixture.invalid:0/config.zip"), link("https://fixture.invalid:65536/config.zip"),
            "${link(archiveUrl)}&url=second", "${link(archiveUrl)}&other=bad", "${link(archiveUrl)}#fragment",
            "karing://restore-backup/extra?url=bad", "karing://restore-backup?url=%C0%AF")) {
            val failure = assertThrows(IllegalArgumentException::class.java) { KaringBackupLink.address(value) }
            assertFalse(failure.message.orEmpty().contains("secret"))
        }
    }

    @Test fun mixedGroupsKeepCachedEntriesAndSubscriptionTitleInOrdinaryImportPlan() {
        val unsupported = JSONObject().put("type", "shadowsocksr").put("tag", "Synthetic legacy")
        val dependent = node("File-based").put("tls", JSONObject().put("certificate_path", "/private/file.pem"))
        val disabled = group(node("Disabled")).put("enable", false)
        val data = profileData(group(node("Manual"), unsupported, dependent),
            group(node("Remote"), url = subscriptionUrl), group(node("Cached locally"), url = "http://fixture.invalid/sub"), disabled)
        val parsed = KaringBackupLink.read(zip(profiles to data, "karing_setting.json" to "{}".toByteArray()))
        assertEquals(listOf("Manual", "Cached locally"), parsed.manual.map { it.name })
        assertEquals(listOf("Remote"), parsed.subscriptions.getValue(subscriptionUrl).servers.map { it.name })
        assertEquals("Fixture subscription", parsed.subscriptions.getValue(subscriptionUrl).metadata.getString("title"))
        assertEquals(2, parsed.skippedNodes)
        assertEquals(1, parsed.disabledNodes)
        assertEquals(1, parsed.skippedSubscriptions)
        assertFalse(parsed.entries.first().original.contains("synthetic-private-cache"))
        assertFalse(parsed.summary.contains("synthetic"))
        val plan = ImportPlan.forKaring(parsed)
        assertEquals(parsed.manual.map { it.id }, ServerImport.read(plan.manual).map { it.id })
        assertEquals(parsed.entries.map { it.id }, plan.entries.map { it.id })
    }

    @Test fun existingSubscriptionAndItsCachedEntriesAreSkippedBeforePreview() {
        val data = profileData(group(node("Manual")), group(node("Archive version"), url = subscriptionUrl))
        val parsed = KaringBackupLink.read(zip(profiles to data), setOf(subscriptionUrl))
        assertEquals(listOf("Manual"), parsed.entries.map { it.name })
        assertEquals(1, parsed.existingSubscriptions)
        assertTrue(parsed.subscriptions.isEmpty())
        assertTrue(KaringBackupLink.ServerRef("fixture", "Archive version") in parsed.serverRefs)
    }

    @Test fun generatedBackupPreservesUrlWithoutServerCacheAndRegularRefreshCanFillIt() {
        val archive = zip(profiles to profileData(group(url = subscriptionUrl)))
        val parsed = KaringBackupLink.read(archive)
        assertTrue(parsed.requiresConfigurationTransfer)
        assertTrue(parsed.entries.isEmpty())
        assertTrue(parsed.summary.contains("Подписок без сохранённых серверов: 1"))
        val before = mapOf("connections.enc" to ConnectionCatalogue("").serialize(),
            "preferences.enc" to "{}", "routing.enc" to RouteRules.defaults().toString())
        val saved = KaringBackupTransfer.merge(before, parsed, "org.mcrf.fixture").stores
        val catalogue = ConnectionCatalogue(saved.getValue("connections.enc"))
        val source = catalogue.subscriptions().single()
        assertEquals(subscriptionUrl, source.getString("url"))
        assertEquals(0, source.getJSONArray("servers").length())
        assertFalse(source.has("updatedAt"))
        assertEquals("Fixture subscription", SubscriptionGrouping.title(source))
        val downloaded = KaringBackupLink.read(zip(profiles to profileData(group(node("Fresh"), url = subscriptionUrl))))
        catalogue.refreshFetched(downloaded.subscriptions, true)
        assertEquals("Fresh", catalogue.entries().single().name)
        assertEquals(source.getString("id"), catalogue.subscriptions().single().getString("id"))
    }

    @Test fun parallelDnsPoolRetainsExistingResolversWithoutLosingPortableIpStrategy() {
        val settings = """{"dns":{"proxy_addresses":["udp://1.1.1.1","udp://9.9.9.9"],
          "direct_addresses":["udp://1.0.0.1","udp://149.112.112.112"],"proxy_resolve_mode":"proxy"},"ip_strategy":"ipv4_only"}"""
        val parsed = KaringBackupLink.read(zip("karing_setting.json" to settings.toByteArray()))
        val local = JSONObject().put("provider", "Свой").put("protocol", "UDP").put("custom", "udp://8.8.4.4")
        val routes = RouteRules.defaults().apply {
            put("advancedDns", AdvancedDnsConfig.defaults().put("direct", local).put("fakeIp", true).put("final", "direct"))
        }
        val before = mapOf("connections.enc" to ConnectionCatalogue("").serialize(), "preferences.enc" to "{}",
            "routing.enc" to routes.toString())
        val draft = KaringBackupTransfer.merge(before, parsed, "org.mcrf.fixture")
        val restored = JSONObject(draft.stores.getValue("routing.enc"))
        assertEquals(routes.getJSONObject("globalDns").toString(), restored.getJSONObject("globalDns").toString())
        val advanced = restored.getJSONObject("advancedDns")
        assertEquals("udp://8.8.4.4", advanced.getJSONObject("direct").getString("custom"))
        assertEquals("ipv4_only", advanced.getString("strategy"))
        assertEquals("remote", advanced.getString("final"))
        assertFalse(advanced.getBoolean("fakeIp"))
        assertTrue(draft.notes.any { it.contains("Параллельные группы DNS") })
    }

    @Test fun rejectsUnsafeZipPathsBrokenDirectoryAndOversizeExpansion() {
        val data = profileData(group(node("Manual")))
        for (path in listOf("../settings.json", "/settings.json", "C:/settings.json", "safe/../settings.json", "safe\\settings.json")) {
            assertThrows(IllegalArgumentException::class.java) {
                KaringBackupLink.read(zip(profiles to data, path to byteArrayOf(0)))
            }
        }
        val valid = zip(profiles to data)
        assertThrows(IllegalArgumentException::class.java) { KaringBackupLink.read(valid.copyOf(valid.size - 3)) }
        assertThrows(IllegalArgumentException::class.java) { KaringBackupLink.read(ByteArray(KaringBackupLink.MAX_ARCHIVE_BYTES + 1)) }
        val bomb = zip(profiles to data, "other.bin" to ByteArray(KaringBackupLink.MAX_EXPANDED_BYTES + 1))
        assertTrue(bomb.size < KaringBackupLink.MAX_ARCHIVE_BYTES)
        assertThrows(IllegalArgumentException::class.java) { KaringBackupLink.read(bomb) }
    }

    @Test fun malformedSupportedContentAndEmptyTransferAreExplicitErrors() {
        val broken = zip(profiles to profileData(group(node("Bad").put("server_port", 0))))
        assertTrue(assertThrows(IllegalArgumentException::class.java) { KaringBackupLink.read(broken) }
            .message.orEmpty().contains("Повреждено подключение"))
        val badJson = zip(profiles to "{\"items\": [}".toByteArray())
        assertThrows(IllegalArgumentException::class.java) { KaringBackupLink.read(badJson) }
        val badUtf8 = zip(profiles to byteArrayOf(0xc0.toByte(), 0xaf.toByte()))
        assertThrows(IllegalArgumentException::class.java) { KaringBackupLink.read(badUtf8) }
        val unsupported = zip(profiles to profileData(group(JSONObject().put("type", "direct"))))
        assertTrue(assertThrows(IllegalArgumentException::class.java) { KaringBackupLink.read(unsupported) }
            .message.orEmpty().contains("нет поддерживаемых"))
        assertThrows(CancellationException::class.java) { KaringBackupLink.read(unsupported, cancelled = { true }) }
    }

    private class Response(uri: URI, val status: Int, val location: String? = null, val bytes: ByteArray = byteArrayOf()) :
        HttpsURLConnection(uri.toURL()) {
        var released = false
        override fun getHeaderField(name: String?) = if (name == "Location") location else null
        override fun getResponseCode(): Int {
            assertFalse(instanceFollowRedirects)
            assertEquals("identity", getRequestProperty("Accept-Encoding"))
            assertEquals("", getRequestProperty("Cookie"))
            assertEquals("", getRequestProperty("Authorization"))
            assertNull(getRequestProperty("Referer"))
            assertNull(getRequestProperty("X-HWID"))
            return status
        }
        override fun getContentLengthLong() = bytes.size.toLong()
        override fun getInputStream() = ByteArrayInputStream(bytes)
        override fun usingProxy() = false
        override fun disconnect() { released = true }
        override fun connect() = Unit
        override fun getCipherSuite() = "TLS_FIXTURE"
        override fun getLocalCertificates(): Array<Certificate>? = null
        override fun getServerCertificates(): Array<Certificate> = emptyArray()
    }

    @Test fun boundedHttpsRedirectsPreserveSignedTargetAndNeverFetchNestedSubscriptions() {
        val redirected = "https://cdn.fixture.invalid/archive?sig=a%2Bb%26c"
        val responses = mutableListOf<Response>()
        val archive = zip(profiles to profileData(group(node("Remote"), url = subscriptionUrl)))
        val result = KaringBackupLink.fetch(URI(archiveUrl), emptySet(), { false }) { address ->
            when (address.toString()) {
                archiveUrl -> Response(address, 302, redirected)
                redirected -> Response(address, 200, bytes = archive)
                else -> error("Unexpected network request")
            }.also(responses::add)
        }
        assertEquals(listOf(subscriptionUrl), result.subscriptions.keys.toList())
        assertEquals(2, responses.size)
        assertTrue(responses.all { it.released })
        for (location in listOf("http://cdn.fixture.invalid/", "https://private:secret@cdn.fixture.invalid/", "https://cdn.fixture.invalid/#private")) {
            assertThrows(IllegalArgumentException::class.java) { KaringBackupLink.redirect(URI(archiveUrl), location) }
        }
        var requests = 0
        assertThrows(IllegalArgumentException::class.java) {
            KaringBackupLink.fetch(URI(archiveUrl), emptySet(), { false }) { address ->
                requests++
                Response(address, 302, "/repeat")
            }
        }
        assertEquals(4, requests)
    }
}
