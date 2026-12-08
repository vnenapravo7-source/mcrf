package org.mcrf.client

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.view.View
import android.view.inspector.WindowInspector
import android.widget.Button
import android.widget.TextView
import java.net.URL
import java.net.URLEncoder
import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory

/** Launches the real manifest handler and accepts real ZIP bytes from the owned TLS fixture. */
internal object KaringBackupDeviceChecks {
    private fun fixtureTls(certificate: String): javax.net.ssl.SSLSocketFactory {
        val cert = CertificateFactory.getInstance("X.509").generateCertificate(
            android.util.Base64.decode(certificate, android.util.Base64.DEFAULT).inputStream()
        )
        val trust = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null); setCertificateEntry("fixture", cert) }
        val manager = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(trust) }
        return SSLContext.getInstance("TLS").apply { init(null, manager.trustManagers, null) }.socketFactory
    }

    fun runExternal(host: MainActivity, link: String, expectedSubscriptions: Int, expectedRules: Int, expectedSets: Int,
                    certificate: String?, main: (() -> Unit) -> Unit, expectedApps: Pair<Int,String>? = null,
                    onSaved: () -> Unit = {}): String {
        check(host.packageName == "org.mcrf.client.onboardingfixture" && !McrfVpnService.hasActiveSession()) {
            "Karing check requires the fixture and an idle VPN"
        }
        val archive = KaringBackupLink.address(link)
        val snapshot = ProfileStore.snapshot(host)
        val connections = ProfileStore(host, "connections.enc")
        val routing = ProfileStore(host, "routing.enc")
        fun root() = WindowInspector.getGlobalWindowViews().firstOrNull { it.findViewWithTag<View>("subscription-import-source") != null }
        fun hasText(view: View, value: String): Boolean = when (view) {
            is TextView -> view.text.toString().contains(value)
            is android.view.ViewGroup -> (0 until view.childCount).any { hasText(view.getChildAt(it), value) }
            else -> false
        }
        fun waitFor(stage: String, predicate: () -> Boolean) {
            val until = SystemClock.elapsedRealtime() + 40000L
            do {
                var finished = false
                main { finished = predicate() }
                if (finished) return
                Thread.sleep(100)
            } while (SystemClock.elapsedRealtime() < until)
            error("External Karing import did not reach $stage")
        }
        fun accept() = main {
            val button = checkNotNull(root()).findViewById<Button>(android.R.id.button1)
            check(button.isEnabled && button.performClick())
        }
        val previousTls = HttpsURLConnection.getDefaultSSLSocketFactory()
        if (certificate != null) HttpsURLConnection.setDefaultSSLSocketFactory(fixtureTls(certificate))
        try {
            waitFor("activity readiness") { !host.working() }
            val before = connections.read()
            val beforeRouting = routing.read()
            val beforeIds = ConnectionCatalogue(before).subscriptions().mapTo(hashSetOf()) { it.getString("id") }
            main { host.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)).addCategory(Intent.CATEGORY_BROWSABLE)
                .setPackage(host.packageName).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("test_no_prompts", true)) }
            waitFor("download consent") { root()?.let { hasText(it, "Скачать ZIP") && hasText(it, archive.host) } == true }
            accept()
            waitFor("import preview") { root()?.let {
                hasText(it, "Будет добавлено") && hasText(it, "Маршруты: $expectedRules.") &&
                    (expectedSubscriptions == 0 || hasText(it, "Подписки: $expectedSubscriptions")) &&
                    (expectedApps == null || hasText(it, "Приложения Android: ${expectedApps.first}") &&
                        hasText(it, "Пропущено строк списка приложений: 1"))
            } == true }
            val previewCatalogue = connections.read()
            check(ChangeHistoryStore.equivalent("connections.enc", previewCatalogue, before)) {
                val initial = ConnectionCatalogue(before)
                val after = ConnectionCatalogue(previewCatalogue)
                "Catalogue state changed before Karing confirmation: ${initial.entries().size} → ${after.entries().size} servers, ${initial.subscriptions().size} → ${after.subscriptions().size} subscriptions"
            }
            val afterPreview = routing.read()
            check(ChangeHistoryStore.equivalent("routing.enc", afterPreview, beforeRouting)) {
                val beforeKeys = org.json.JSONObject(beforeRouting)
                val afterKeys = org.json.JSONObject(afterPreview)
                val modified = (beforeKeys.keys().asSequence() + afterKeys.keys().asSequence()).distinct().filter {
                    !ChangeHistoryStore.equivalent(beforeKeys.opt(it)?.toString().orEmpty(), afterKeys.opt(it)?.toString().orEmpty())
                }.toList()
                "Routing changed before Karing confirmation: $modified"
            }
            accept()
            waitFor("saved configuration") { root() == null && routing.read() != beforeRouting }
            val newSubs = ConnectionCatalogue(connections.read()).subscriptions().filter { it.getString("id") !in beforeIds }
            check(newSubs.size == expectedSubscriptions && newSubs.all { it.getJSONArray("servers").length() == 0 }) {
                "Karing saved ${newSubs.size} subscriptions, expected $expectedSubscriptions without cached servers"
            }
            val rules = org.json.JSONObject(routing.read())
            check(RoutingGroups.isImported(RoutingGroups.active(rules))) { "Karing routing group was not active" }
            val rows = rules.getJSONArray("rules").length()
            val tags = KaringRuleSets.needed(rules, activeOnly = false)
            val sets = if (tags.isEmpty()) emptyList() else KaringRuleSets.required(host, tags)
            check(rows == expectedRules && sets.size == expectedSets) { "Restore saved $rows routing rows and ${sets.size} rule sets" }
            val advanced = AdvancedDnsConfig.value(rules)
            check(advanced.getString("strategy") == "ipv4_only" && advanced.getBoolean("fakeIp")) {
                "Unexpected Karing DNS strategy ${advanced.optString("strategy")} or FakeIP state ${advanced.optBoolean("fakeIp")}"
            }
            val apps = if (expectedApps != null) {
                check(rules.getString("appMode") == "include" && rules.getJSONArray("excludedApps").length() == 0) {
                    "Karing application mode is ${rules.optString("appMode")}"
                }
                val allowed = rules.getJSONArray("vpnApps")
                val packages = (0 until allowed.length()).map(allowed::getString)
                check(packages.size == expectedApps.first && PresetAssets.sha256(packages.joinToString("\n").encodeToByteArray()) == expectedApps.second) {
                    "Karing saved ${packages.size} Android packages with an unexpected count or order"
                }
                ", ${packages.size} apps in VPN and 1 skipped row"
            } else ""
            onSaved()
            return "PASS: HTTPS ZIP, preview before writes, saved $rows routing rows, ${sets.size} rule sets and ${newSubs.size} uncached subscriptions$apps"
        } finally {
            HttpsURLConnection.setDefaultSSLSocketFactory(previousTls)
            ProfileStore.replaceAll(host, snapshot)
        }
    }

    fun run(host: MainActivity, port: Int, certificate: String, checkRequests: Boolean, full: Boolean, main: (() -> Unit) -> Unit) {
        check(host.packageName == "org.mcrf.client.onboardingfixture")
        val previousTls = HttpsURLConnection.getDefaultSSLSocketFactory()
        val origin = "https://localhost:$port"
        val source = "$origin/karing-fixture${if (full) "-full" else ""}.zip"
        val link = "karing://restore-backup?url=" + URLEncoder.encode(source, "UTF-8")
        val subscription = "https://fixture.invalid/sub"
        val store = ProfileStore(host, "connections.enc")

        fun root(): View? = WindowInspector.getGlobalWindowViews().firstOrNull {
            it.findViewWithTag<View>("subscription-import-source") != null
        }
        fun hasText(view: View, value: String): Boolean = when (view) {
            is TextView -> view.text.toString().contains(value)
            is android.view.ViewGroup -> (0 until view.childCount).any { hasText(view.getChildAt(it), value) }
            else -> false
        }
        fun await(stage: String, condition: () -> Boolean) {
            val deadline = SystemClock.elapsedRealtime() + 15000
            do {
                var ready = false
                main { ready = condition() }
                if (ready) return
                Thread.sleep(100)
            } while (SystemClock.elapsedRealtime() < deadline)
            error("Karing fixture stage timed out: $stage")
        }
        fun show() {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(link)).addCategory(Intent.CATEGORY_BROWSABLE)
                .setPackage(host.packageName).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("test_no_prompts", true)
            check(intent.resolveActivity(host.packageManager)?.className == MainActivity::class.java.name)
            main { host.startActivity(intent) }
            await("download confirmation") {
                root()?.let { hasText(it, "Скачать ZIP") && hasText(it, "localhost:$port") } == true
            }
        }
        fun click(positive: Boolean) = main {
            val button = checkNotNull(root()).findViewById<Button>(if (positive) android.R.id.button1 else android.R.id.button2)
            check(button.isEnabled && button.performClick())
        }
        fun downloadToPreview() {
            click(true)
            await("archive preview") { root()?.let {
                hasText(it, "Будет добавлено") && hasText(it, "Серверы: 1") && hasText(it, "Подписки: 1") &&
                    (!full || hasText(it, "Группа «Karing» станет активной."))
            } == true }
        }
        fun count(): Int = URL("$origin/qa-count").openConnection().apply {
            connectTimeout = 3000
            readTimeout = 3000
        }.getInputStream().bufferedReader().use { it.readText().trim().toInt() }

        await("activity ready") { !host.working() }
        val before = store.read()
        val routing = ProfileStore(host, "routing.enc")
        val beforeRouting = routing.read()
        fun priorRoutes() = if (beforeRouting.isBlank()) RouteRules.defaults() else org.json.JSONObject(beforeRouting)
        val previousSelection = host.prefs.getString("selected", null)
        val previousJournal = host.prefs.getString("warpSelectionJournal", null)
        val saved = ProfileStore.snapshot(host)
        check(host.catalogue.subscriptions().none { it.getString("url") == subscription })
        HttpsURLConnection.setDefaultSSLSocketFactory(fixtureTls(certificate))
        try {
            val requests = if (checkRequests) count() else 0
            fun requestCount(additional: Int): Boolean = !checkRequests || count() == requests + additional
            show()
            check(requestCount(0) && store.read() == before)
            click(false)
            await("cancelled download confirmation") { root() == null }
            check(requestCount(0) && store.read() == before)

            show()
            downloadToPreview()
            check(requestCount(1) && store.read() == before && routing.read() == beforeRouting)
            click(false)
            await("cancelled preview") { root() == null }
            check(store.read() == before && routing.read() == beforeRouting)

            show()
            downloadToPreview()
            check(requestCount(2) && store.read() == before)
            if (full) {
                val concurrent = priorRoutes()
                concurrent.getJSONArray("rules").put(org.json.JSONObject().put("id", "fixture-concurrent")
                    .put("name", "Local edit").put("target", "direct").put("text", "local.example.invalid")
                    .put("mode", "addresses").put("enabled", true))
                routing.write(concurrent.toString())
                click(true)
                await("concurrent edits rejected") { root()?.let { hasText(it, "Настройки изменились") } == true }
                check(store.read() == before && org.json.JSONObject(routing.read()).getJSONArray("rules").toString()
                    .contains("fixture-concurrent"))
                downloadToPreview()
                check(requestCount(3))
            }
            click(true)
            await("committed catalogue") {
                root() == null && host.catalogue.subscriptions().any { it.getString("url") == subscription }
            }
            val savedSubscription = host.catalogue.subscriptions().single { it.getString("url") == subscription }
            check(SubscriptionGrouping.title(savedSubscription) == "Karing fixture")
            val entry = host.catalogue.entries().single { it.name == "Karing test node" }
            check(entry.protocol == "socks" && entry.host == "fixture.invalid" && entry.port == 1080)
            check(store.read() != before && requestCount(if (full) 3 else 2))
            if (full) {
                val prefs = org.json.JSONObject(ProfileStore(host, "preferences.enc").read())
                check(prefs.getString("theme") == "light")
                check(ClientTunSettings.fromJson(prefs.getJSONObject(ClientTunSettings.KEY)).mtu == 1450)
                val appliedRoute = org.json.JSONObject(routing.read())
                check(RoutingGroups.isImported(RoutingGroups.active(appliedRoute)))
                val rule = appliedRoute.getJSONArray("rules").getJSONObject(0)
                check(rule.getString("name") == "Fixture direct" && rule.getString("target") == "direct")
                check(appliedRoute.getJSONObject("globalDns").getString("custom") == "https://dns.example/dns-query")
                RoutingGroups.select(appliedRoute, RoutingGroups.active(priorRoutes()))
                check(appliedRoute.getJSONArray("rules").toString().contains("fixture-concurrent"))
            }
        } finally {
            HttpsURLConnection.setDefaultSSLSocketFactory(previousTls)
            ProfileStore.replaceAll(host, saved)
            main { host.prefs.edit().putString("selected", previousSelection).putString("warpSelectionJournal", previousJournal).commit() }
        }
    }
}
