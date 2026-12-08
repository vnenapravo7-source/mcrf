package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class ConfigShareTest {
    private val servers = ConfigShare.Scope.SERVERS
    private val subscriptions = ConfigShare.Scope.SUBSCRIPTIONS
    private val network = ConfigShare.Scope.NETWORK
    private val routing = ConfigShare.Scope.ROUTING
    private val appearance = ConfigShare.Scope.APPEARANCE
    private val allSettings = ConfigShare.Scope.ALL_SETTINGS
    private val firstLink = "socks://user:fixture-server-one@first.test:1080#First"
    private val secondLink = "socks://user:fixture-server-two@second.test:1080#Second"

    private fun snapshot(prefs: JSONObject = JSONObject(), routes: JSONObject = RouteRules.defaults(),
                         catalogue: ConnectionCatalogue = ConnectionCatalogue("")): Map<String, String> =
        mapOf("profile.enc" to "", "connections.enc" to catalogue.serialize(),
            "routing.enc" to routes.toString(), "preferences.enc" to prefs.toString())

    private fun configure(vararg links: String) = ConnectionCatalogue("").apply { links.forEach { add(it) } }

    private fun roundTrip(source: Map<String, String>, destination: Map<String, String>, vararg scopes: ConfigShare.Scope,
                          ids: Set<String>? = null, subId: String? = null): ConfigShare.MergeResult {
        val link = ConfigShare.encode(ConfigShare.exportDocument(source, scopes.toSet(), ids, subId))
        assertTrue(ConfigShare.isShareLink(link))
        assertTrue(link.removePrefix(ConfigShare.LINK_PREFIX).all { it.isLetterOrDigit() || it == '-' || it == '_' })
        return ConfigShare.mergeDocument(destination, ConfigShare.decode(link))
    }

    private fun rule(id: String, target: String = "direct") = JSONObject().put("id", id).put("name", id)
        .put("text", "$id.test").put("mode", "addresses").put("target", target).put("enabled", true)

    private fun routes(id: String, provider: String = "Cloudflare") = RouteRules.defaults().apply {
        getJSONArray("rules").put(rule(id))
        put("globalDns", JSONObject().put("provider", provider).put("protocol", "DoH"))
    }

    private fun customDns(domain: String) = """{"servers":[{"tag":"owned","address":"1.1.1.1"}],"final":"owned","rules":[{"domain":["$domain"],"server":"owned"}]}"""

    @Test fun networkSettingsRoundTripKeepsExplicitReserveOrderAndNoReserve() {
        for(order in listOf("xray-primary,steer",PrimaryFallbackPolicy.NO_RESERVE)) {
            val source=snapshot(JSONObject().put(PrimaryFallbackPolicy.KEY,true).put(PrimaryFallbackPolicy.ORDER_KEY,order))
            val restored=JSONObject(roundTrip(source,snapshot(),network).stores.getValue("preferences.enc"))
            assertTrue(restored.getBoolean(PrimaryFallbackPolicy.KEY))
            assertEquals(order,restored.getString(PrimaryFallbackPolicy.ORDER_KEY))
        }
    }

    @Test fun selectedServerAndEditMergeIntoTheExistingCatalogueWithoutReplacingOtherScopes() {
        val sender = configure(firstLink, secondLink)
        val selected = sender.entries().first()
        sender.edit(selected.id, JSONObject().put("name", "Edited"))
        val receiver = snapshot(JSONObject().put("theme", "dark"), routes("receiver"), configure(secondLink))
        val imported = roundTrip(snapshot(catalogue = sender), receiver, servers, ids = setOf(selected.id)).stores
        assertEquals(listOf("Second", "Edited"), ConnectionCatalogue(imported.getValue("connections.enc")).entries().map { it.name })
        listOf("profile.enc", "routing.enc", "preferences.enc").forEach { assertEquals(receiver[it], imported[it]) }
        assertEquals(imported, roundTrip(snapshot(catalogue = sender), imported, servers, ids = setOf(selected.id)).stores)
    }

    @Test fun accountProvisionedInviteServerIsExcludedFromCatalogueSelectionAndPayload() {
        val sender = configure(firstLink)
        val inviteEntry = ServerImport.read(secondLink).single()
        sender.replaceInvite(listOf(inviteEntry))
        assertEquals(listOf("First"), ConfigShare.servers(sender).map { it.name })
        val exported = ConfigShare.exportDocument(snapshot(catalogue = sender), setOf(servers)).toString()
        assertFalse(exported.contains("fixture-server-two"))
        assertThrows(IllegalArgumentException::class.java) {
            ConfigShare.exportDocument(snapshot(catalogue = sender), setOf(servers), setOf(inviteEntry.id))
        }
    }

    @Test fun selectedSubscriptionAddsEntriesWithoutReplacingDestinationOptionsOrOtherSubscriptions() {
        val url = "https://subscriptions.test/customer?token=portable-fixture"
        val sender = ConnectionCatalogue("").apply {
            replaceSubscription(url, ServerImport.read(firstLink),
                JSONObject().put("accountRuntime", "never-export-this"), userAgent = "SenderAgent")
            replaceSubscription("https://sender-only.test/sub", ServerImport.read(secondLink))
            renameSubscription(subscriptions().first().getString("id"), "Sender subscription")
        }
        val receiver = ConnectionCatalogue("").apply {
            replaceSubscription(url, ServerImport.read(secondLink),
                JSONObject().put("received", "keep-this"), userAgent = "ReceiverAgent")
            replaceSubscription("https://receiver-only.test/sub", ServerImport.read(secondLink))
            renameSubscription(subscriptions().first().getString("id"), "Local subscription")
        }
        val subId = sender.subscriptions().first().getString("id")
        val exported = ConfigShare.exportDocument(snapshot(catalogue = sender), setOf(subscriptions), subscriptionId = subId).toString()
        assertTrue(exported.contains("portable-fixture"))
        assertFalse(exported.contains("never-export-this"))
        assertFalse(exported.contains("sender-only.test"))
        val before = snapshot(catalogue = receiver)
        val result = roundTrip(snapshot(catalogue = sender), before, subscriptions, subId = subId).stores
        val imported = ConnectionCatalogue(result.getValue("connections.enc")).subscriptions()
        assertEquals(2, imported.size)
        assertEquals(receiver.subscriptions().first().getString("id"), imported.first().getString("id"))
        assertEquals("Local subscription", imported.first().getString("title"))
        assertEquals("ReceiverAgent", imported.first().getString("userAgent"))
        assertEquals("keep-this", imported.first().getJSONObject("metadata").getString("received"))
        assertEquals(setOf(firstLink, secondLink), (0..1).map(imported.first().getJSONArray("servers")::getString).toSet())
        assertEquals("https://receiver-only.test/sub", imported.last().getString("url"))
    }

    @Test fun networkKeepsAppearanceLocalCredentialFieldsAndCustomRoutingDns() {
        val sender = snapshot(JSONObject().put("theme", "light").put("port", 21080)
            .put(ClientTunSettings.KEY, ClientTunSettings(mtu = 1500).json())
            .put(CoreTuningSettings.KEY, JSONObject().put("muxConcurrency", 16).put("apiSecret", "sender-portable-forbidden"))
            .put(SubscriptionOptions.SECTION, SubscriptionOptions(sendDeviceHeaders = true).json()),
            routes("sender", "Google").put("advancedDns", AdvancedDnsConfig.defaults().put("cache", false)))
        val proxy = LocalProxyConfig.generate()
        val receiver = snapshot(JSONObject().put("theme", "dark").put("port", 22080).put("localProxy", proxy)
            .put(ClientTunSettings.KEY, ClientTunSettings(bypassPrivate = true).json())
            .put(CoreTuningSettings.KEY, JSONObject().put("apiSecret", "keep-destination-secret"))
            .put(SubscriptionOptions.SECTION, SubscriptionOptions(sendDeviceHeaders = false).json()),
            routes("receiver").put("advancedDns", AdvancedDnsConfig.defaults().put("custom", customDns("local.test"))))
        val result = roundTrip(sender, receiver, network).stores
        val prefs = JSONObject(result.getValue("preferences.enc"))
        val routes = JSONObject(result.getValue("routing.enc"))
        assertEquals("dark", prefs.getString("theme"))
        assertEquals(21080, prefs.getInt("port"))
        assertEquals(1500, prefs.getJSONObject(ClientTunSettings.KEY).getInt("mtu"))
        assertTrue(prefs.getJSONObject(ClientTunSettings.KEY).getBoolean("bypassPrivate"))
        assertEquals("keep-destination-secret", prefs.getJSONObject(CoreTuningSettings.KEY).getString("apiSecret"))
        assertEquals(16, prefs.getJSONObject(CoreTuningSettings.KEY).getInt("muxConcurrency"))
        assertEquals(proxy.toString(), prefs.getJSONObject("localProxy").toString())
        assertFalse(prefs.getJSONObject(SubscriptionOptions.SECTION).getBoolean("sendDeviceHeaders"))
        assertEquals("receiver", routes.getJSONArray("rules").getJSONObject(0).getString("id"))
        assertEquals("Google", routes.getJSONObject("globalDns").getString("provider"))
        assertEquals(customDns("local.test"), routes.getJSONObject("advancedDns").getString("custom"))
        assertFalse(routes.getJSONObject("advancedDns").getBoolean("enabled"))
        assertFalse(routes.getJSONObject("advancedDns").getBoolean("cache"))
    }

    @Test fun routingCarriesBothBanksAndCustomDnsWhileKeepingNetwork() {
        val sourceRoutes = routes("sender", "Google")
            .put("advancedDns", AdvancedDnsConfig.defaults().put("custom", customDns("policy.test")).put("enabled", true))
        ExperienceRouting.ensure(sourceRoutes)
        ExperienceRouting.select(sourceRoutes, ExperienceMode.SIMPLE)
        sourceRoutes.getJSONArray("rules").put(rule("simple"))
        ExperienceRouting.select(sourceRoutes, ExperienceMode.EXPERT)
        val sender = snapshot(JSONObject().put("port", 21080).put("theme", "light"), sourceRoutes)
        val receiver = snapshot(JSONObject().put("port", 22080).put("theme", "dark"), routes("receiver"))
        val result = roundTrip(sender, receiver, routing).stores
        val imported = JSONObject(result.getValue("routing.enc"))
        assertEquals("Cloudflare", imported.getJSONObject("globalDns").getString("provider"))
        assertEquals("sender", imported.getJSONArray("rules").getJSONObject(0).getString("id"))
        assertEquals("simple", ExperienceRouting.project(imported, ExperienceMode.SIMPLE).getJSONArray("rules").getJSONObject(0).getString("id"))
        assertEquals(customDns("policy.test"), imported.getJSONObject("advancedDns").getString("custom"))
        assertTrue(imported.getJSONObject("advancedDns").getBoolean("enabled"))
        assertEquals(receiver["preferences.enc"], result["preferences.enc"])
    }

    @Test fun bindingOnlyAppliesAfterTheReferencedServerHasBeenTransferredOrAlreadyExists() {
        val catalogue = configure(firstLink)
        val serverId = catalogue.entries().single().id
        val sourceRoutes = RouteRules.defaults().apply {
            getJSONArray("rules").put(rule("bound", "proxy").put(RouteServerPlan.KEY, serverId))
        }
        val sender = snapshot(routes = sourceRoutes, catalogue = catalogue)
        val partial = roundTrip(sender, snapshot(), routing)
        assertTrue(partial.skippedBindings)
        assertFalse(JSONObject(partial.stores.getValue("routing.enc")).getJSONArray("rules").getJSONObject(0).has(RouteServerPlan.KEY))
        val full = roundTrip(sender, snapshot(), routing, servers, ids = setOf(serverId))
        assertFalse(full.skippedBindings)
        assertEquals(serverId, JSONObject(full.stores.getValue("routing.enc")).getJSONArray("rules").getJSONObject(0).getString(RouteServerPlan.KEY))
    }

    @Test fun allSettingsCombinesSettingsScopesAndDoesNotIncludeAccountOrConnectionData() {
        val sender = snapshot(JSONObject().put("theme", "light").put("port", 21080)
            .put("localProxy", LocalProxyConfig.generate()).put("selected", "a".repeat(64))
            .put(CoreTuningSettings.KEY, JSONObject().put("apiSecret", "sender-portable-forbidden").put("apiEnabled", true))
            .put(WarpSettings.SECTION, WarpSettings(termsAccepted = true).json()),
            routes("sender", "Google"), configure(firstLink))
        val receiver = snapshot(JSONObject().put("theme", "dark").put("port", 22080), routes("receiver"), configure(secondLink))
        val document = ConfigShare.exportDocument(sender, setOf(allSettings, appearance, routing, network))
        assertEquals(listOf("ALL_SETTINGS"), (0 until document.getJSONArray("scopes").length()).map(document.getJSONArray("scopes")::getString))
        val text = document.toString()
        for (forbidden in listOf("localProxy", "apiSecret", "apiEnabled", "termsAccepted", "selected", "fixture-server-one"))
            assertFalse(text.contains(forbidden))
        val result = ConfigShare.mergeDocument(receiver, document).stores
        assertEquals("light", JSONObject(result.getValue("preferences.enc")).getString("theme"))
        assertEquals(21080, JSONObject(result.getValue("preferences.enc")).getInt("port"))
        assertEquals("sender", JSONObject(result.getValue("routing.enc")).getJSONArray("rules").getJSONObject(0).getString("id"))
        assertEquals(receiver["connections.enc"], result["connections.enc"])
    }

    @Test fun unknownScopeFieldsConflictingScopesAndMistypedMembersAreRejected() {
        val before = snapshot(JSONObject().put("theme", "dark"))
        fun theme() = ConfigShare.exportDocument(before, setOf(appearance))
        val documents = listOf(theme().put("servers", JSONArray()),
            theme().put("scopes", JSONArray(listOf("ALL_SETTINGS", "APPEARANCE"))),
            theme().put("scopes", JSONArray(listOf("APPEARANCE", "APPEARANCE"))),
            theme().put("scopes", JSONArray(listOf("ACCOUNT"))),
            theme().put("preferences", JSONObject().put("port", 21080)),
            theme().put("preferences", JSONObject().put("theme", true)),
            ConfigShare.exportDocument(before, setOf(network)).put("networkDns", true),
            ConfigShare.exportDocument(snapshot(catalogue = configure(firstLink)), setOf(servers)).put("servers", true))
        documents.forEach { document ->
            assertThrows(Exception::class.java) { ConfigShare.mergeDocument(before, document) }
        }
        assertEquals("dark", JSONObject(before.getValue("preferences.enc")).getString("theme"))
    }

    @Test fun importRejectsMaliciousLocalAuthAndInvalidServerRecordsEvenForDuplicateServers() {
        val before = snapshot(catalogue = configure(firstLink))
        val inject = ConfigShare.exportDocument(before, setOf(network))
        inject.getJSONObject("preferences").put(CoreTuningSettings.KEY, JSONObject().put("apiSecret", "attacker"))
        assertThrows(IllegalArgumentException::class.java) { ConfigShare.mergeDocument(before, inject) }
        val malformed = ConfigShare.exportDocument(before, setOf(servers))
        malformed.getJSONArray("servers").getJSONObject(0).put("edit", JSONObject().put("carrier", JSONObject()))
        assertThrows(IllegalArgumentException::class.java) { ConfigShare.mergeDocument(before, malformed) }
    }

    @Test fun rejectsNonCanonicalOversizedTamperedAndBombShareLinks() {
        val valid = ConfigShare.encode(ConfigShare.exportDocument(snapshot(), setOf(appearance)))
        val key = valid.removePrefix(ConfigShare.LINK_PREFIX)
        val bytes = Base64.getUrlDecoder().decode(key)
        bytes[8] = (bytes[8].toInt() xor 1).toByte()
        val tampered = ConfigShare.LINK_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        val bomb = ConfigShare.LINK_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(BackupCodec.pack(ByteArray(ServerImport.MAX_BYTES + 1)))
        for (bad in listOf(valid + "=", valid + "&extra=x", valid + "#tail", tampered, bomb,
            ConfigShare.LINK_PREFIX + "a".repeat(ConfigShare.MAX_LINK_CHARS))) {
            assertThrows(IllegalArgumentException::class.java) { ConfigShare.decode(bad) }
        }
    }

    @Test fun restoreLinkRoundTripsTheExistingPortableFileAndRecognizesDistinctHost() {
        val file = BackupCodec.pack("portable fixture".toByteArray())
        val link = BackupRestoreLink.encode(file)
        assertTrue(BackupRestoreLink.isRestoreLink(link))
        assertFalse(ConfigShare.isShareLink(link))
        assertArrayEquals(file, BackupRestoreLink.decode(link))
        assertThrows(IllegalArgumentException::class.java) { BackupRestoreLink.decode(link + "#tail") }
        assertThrows(IllegalArgumentException::class.java) { BackupRestoreLink.encode(ByteArray(64)) }
    }

    @Test fun purePreviewHasNoWritesAndRejectsAChangedDestinationBeforeCommit() {
        val before = snapshot(JSONObject().put("theme", "dark"))
        val incoming = snapshot(JSONObject().put("theme", "light"))
        val after = roundTrip(incoming, before, appearance).stores
        val preview = ChangePreview.prepare(before, after)
        assertTrue(preview.hasChanges)
        var commits = 0
        assertThrows(IllegalArgumentException::class.java) {
            preview.apply({ snapshot(JSONObject().put("theme", "system")) }, {}) { commits++ }
        }
        assertEquals(0, commits)
        preview.apply({ before }, {}) { commits++ }
        assertEquals(1, commits)
        assertThrows(IllegalStateException::class.java) { preview.apply({ before }, {}) { commits++ } }
        assertEquals(1, commits)
    }
}
