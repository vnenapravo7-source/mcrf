package org.mcrf.client

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.inspector.WindowInspector
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.security.KeyStore
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.*
import org.json.JSONObject

/** Production manager, HTTPS parser and persisted refresh with a scoped loopback opener. */
internal object SubscriptionRefreshManagerDeviceCheck {
    fun run(test: Instrumentation, host: MainActivity, report: Bundle) {
        val app = test.targetContext
        check(BuildConfig.DEBUG && BuildConfig.ISOLATED_UI_FIXTURE &&
            app.packageName == "org.mcrf.client.onboardingfixture" && !McrfVpnService.hasActiveSession())
        val saved = ProfileStore.snapshot(app)
        val prefs = host.prefs.all.toMap()
        val failure = AtomicReference<Throwable?>()
        val jobs = Executors.newSingleThreadExecutor()
        var phase = "initialization"
        var fixtureFooter: View? = null
        fun main(action: () -> Unit) {
            test.runOnMainSync { try { action() } catch (error: Throwable) { failure.set(error) } }
            failure.get()?.let { throw it }
            test.waitForIdleSync()
        }
        fun tagged(tag: String): View? = WindowInspector.getGlobalWindowViews()
            .firstNotNullOfOrNull { it.findViewWithTag<View>(tag) }
        fun await(description: String, predicate: () -> Boolean) {
            val end = SystemClock.elapsedRealtime() + 10_000
            while (!predicate() && SystemClock.elapsedRealtime() < end) {
                failure.get()?.let { throw it }; Thread.sleep(25)
            }
            failure.get()?.let { throw it }
            check(predicate()) { description }
        }
        try {
            LocalSubscription().use { server ->
                val url = server.url
                val initial = SubscriptionClient.fetch(url, server.opener)
                check(initial.servers.size == 1)
                ProfileStore.withoutHistory { host.catalogue.importFetched("", mapOf(url to initial)) }
                val id = host.catalogue.subscriptions().single { it.getString("url") == url }.getString("id")
                val manual = ManualServersUi.Actions({ emptyList() }, { _, _ -> error("No manual fixture") },
                    { _, _ -> error("No manual fixture") })
                for (mode in listOf(HomeUiTheme.Mode.AMOLED, HomeUiTheme.Mode.DARK)) {
                    phase = mode.key + "/setup"
                    server.expanded.set(false)
                    ProfileStore.withoutHistory {
                        host.catalogue.refreshFetched(mapOf(url to SubscriptionClient.fetch(url, server.opener)), mapOf(url to id))
                    }
                    val closed = AtomicBoolean()
                    val completed = AtomicInteger()
                    main {
                        check(HomeUiTheme.editMode(host.prefs, mode)
                            .putString(UsageFeatures.KEY, UsageFeatures.encode(UsageFeatures.all))
                            .putBoolean(ConnectionAppearance.MERGED, true)
                            .remove(UiConstructor.KEY).commit())
                        host.applyUserThemeColors()
                        host.navigate("Главная")
                        // Selecting the current page deliberately does not render in production.
                        // Changing fixture theme must explicitly rebuild the native hierarchy.
                        host.render()
                    }
                    phase = mode.key + "/await-render"
                    if (mode.orbit) main {
                        report.putBoolean("subscriptionHostOrbit", host.orbitEnabled())
                        report.putBoolean("subscriptionHostMerged", host.mergedConnections())
                        report.putInt("subscriptionHostEntries", host.catalogue.entries().size)
                        report.putInt("subscriptionHostSubscriptions", host.catalogue.subscriptions().size)
                        report.putInt("subscriptionHostGroups", host.catalogue.materialServerGroups().size)
                        report.putBoolean("subscriptionFixtureGroupPresent", host.catalogue.materialServerGroups()
                            .any { it.subscription?.optString("id") == id })
                        report.putBoolean("subscriptionHostLoading", tagged("servers-loading") != null)
                        report.putBoolean("subscriptionHostHomeCard", tagged("vpn-connection-card") != null)
                        val existing = tagged("orbit-subscriptions")
                        report.putBoolean("subscriptionHostFooterPresent", existing != null)
                        if (existing == null) {
                            // This check owns the manager component, not the host's navigation/layout.
                            // Attach the actual production footer in its bottom area, explicitly reporting
                            // the missing host control rather than pretending that navigation was tested.
                            fixtureFooter = OrbitSubscriptionsUi.footer(host, null, {}).also { footer ->
                                footer.tag = "owned-subscription-fixture-footer"
                                host.window.addContentView(footer, android.widget.FrameLayout.LayoutParams(
                                    -1, host.dp(48), android.view.Gravity.BOTTOM).apply {
                                    leftMargin = host.dp(14); rightMargin = host.dp(14)
                                    bottomMargin = host.dp(96)
                                })
                            }
                            report.putString("subscriptionAnchor", "production-footer component in isolated overlay; host footer absent")
                        } else report.putString("subscriptionAnchor", "actual host Orbit footer")
                    }
                    if (mode.orbit) await("Production footer component did not become visible") {
                        tagged("orbit-subscriptions")?.let { it.isShown && it.width > 0 && it.height > 0 } == true
                    }
                    phase = mode.key + "/open-manager"
                    main {
                        fun refresh(subscription: JSONObject, redraw: () -> Unit) {
                            check(subscription.getString("id") == id && subscription.getString("url") == url)
                            jobs.execute {
                                try {
                                    val download = SubscriptionClient.fetch(url, server.opener)
                                    ProfileStore.withoutHistory {
                                        host.catalogue.refreshFetched(mapOf(url to download), mapOf(url to id))
                                    }
                                    host.runOnUiThread { redraw(); completed.incrementAndGet() }
                                } catch (error: Throwable) { failure.set(error) }
                            }
                        }
                        if (mode.orbit) {
                            val anchor = checkNotNull(tagged("orbit-subscriptions")) { "Production Orbit anchor disappeared" }
                            check(anchor.isShown && anchor.width > 0 && anchor.height > 0)
                            OrbitSubscriptionsUi.show(host, anchor, { host.catalogue.subscriptions().filter { it.getString("id") == id } },
                                toggle = { subscription, redraw ->
                                    host.catalogue.setSubscriptionHidden(id, !subscription.optBoolean("hidden")); redraw()
                                },
                                edit = {}, remove = {}, agent = {}, rules = {}, add = {},
                                refresh = ::refresh, manual = manual, closed = { closed.set(true) })
                        } else {
                            ClassicSubscriptionsUi.show(host, { host.catalogue.subscriptions().filter { it.getString("id") == id } }, add = {},
                                refresh = ::refresh, manual = manual, closed = { closed.set(true) },
                                actions = { _, _, _, _ -> })
                        }
                    }
                    val bodyTag = if (mode.orbit) "orbit-subscriptions-list" else "classic-subscriptions-dialog"
                    val refreshTag = if (mode.orbit) "subscription-refresh-" + id else "classic-subscription-refresh-" + id
                    await("Subscription manager not visible") { tagged(refreshTag) != null }
                    val originalBody = checkNotNull(tagged(bodyTag)) { "Manager body missing: " + bodyTag }
                    phase = mode.key + "/refresh"
                    val requests = server.requests.get()
                    server.expanded.set(true)
                    main {
                        val refresh = checkNotNull(tagged(refreshTag))
                        val visible = android.graphics.Rect()
                        check(refresh.isShown && refresh.width > 0 && refresh.height > 0 &&
                            refresh.getGlobalVisibleRect(visible) && visible.height() >= host.dp(40)) {
                            "Refresh button is not visible in the real manager window"
                        }
                        check(refresh.performClick())
                    }
                    await("Subscription refresh did not finish") { completed.get() == 1 }
                    main {
                        check(!closed.get() && tagged(bodyTag) === originalBody && originalBody.isAttachedToWindow)
                        check(host.catalogue.subscriptions().single { it.getString("id") == id }.getJSONArray("servers").length() == 2)
                        check(Connections(app).apply { load() }.subscriptions().single { it.getString("id") == id }
                            .getJSONArray("servers").length() == 2)
                        check(server.requests.get() == requests + 1)
                        if (mode.orbit) {
                            val row = checkNotNull(tagged("orbit-subscription-" + id)) as android.view.ViewGroup
                            val toggle = (0 until row.childCount).map(row::getChildAt)
                                .single { it.contentDescription?.startsWith("Скрыть серверы ") == true }
                            check(toggle.performClick())
                            check(!closed.get() && tagged(bodyTag) === originalBody)
                            check(host.catalogue.subscriptions().single { it.getString("id") == id }.optBoolean("hidden"))
                        }
                    }
                    phase = mode.key + "/manual-close"
                    if (mode.orbit) {
                        check(test.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK))
                    } else {
                        main {
                            val close = checkNotNull(originalBody.rootView.findViewById<View>(android.R.id.button2))
                            check(close.isShown && close.performClick())
                        }
                    }
                    await("Manager did not close manually") { closed.get() }
                    main {
                        fixtureFooter?.let { (it.parent as? android.view.ViewGroup)?.removeView(it) }
                        fixtureFooter = null
                    }
                }
                report.putInt("localHttpsRequests", server.requests.get())
                report.putString("subscriptionRefresh",
                    "PASS: real loopback HTTPS parser and persisted refresh; Classic/Orbit stay open; Orbit hide stays open")
                report.putString("subscriptionRefreshBoundary",
                    "Manager component with scoped opener; production ServersPage fetch wiring checked separately")
            }
        } catch (error: Throwable) {
            report.putString("subscriptionRefreshFailurePhase", phase)
            report.putString("subscriptionRefreshFailureLocation", error.stackTrace.firstOrNull {
                it.fileName == "SubscriptionRefreshManagerDeviceCheck.kt"
            }?.let { it.fileName + ":" + it.lineNumber } ?: "outside-helper")
            throw error
        } finally {
            jobs.shutdownNow()
            check(jobs.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS))
            test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            ProfileStore.withoutHistory { ProfileStore.replaceAll(app, saved) }
            main {
                fixtureFooter?.let { (it.parent as? android.view.ViewGroup)?.removeView(it) }
                fixtureFooter = null
                val editor = host.prefs.edit().clear()
                prefs.forEach { (key, value) ->
                    when (value) {
                        is String -> editor.putString(key, value)
                        is Boolean -> editor.putBoolean(key, value)
                        is Int -> editor.putInt(key, value)
                        is Long -> editor.putLong(key, value)
                        is Float -> editor.putFloat(key, value)
                        is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
                    }
                }
                check(editor.commit())
                host.catalogue.load(); host.applyUserThemeColors(); host.navigate("Главная"); host.render()
            }
            check(ProfileStore.snapshot(app) == saved)
        }
    }

    private class LocalSubscription : AutoCloseable {
        val expanded = AtomicBoolean()
        val requests = AtomicInteger()
        private val running = AtomicBoolean(true)
        private val failure = AtomicReference<Throwable?>()
        private val accepted = AtomicReference<SSLSocket?>()
        private val server: SSLServerSocket
        private val worker: Thread
        val opener: SubscriptionClient.Opener
        val url: String

        init {
            val (keys, certificate) = CoreTuningLoopbackDeviceChecks.fixtureCertificate()
            val password = java.util.UUID.randomUUID().toString().toCharArray()
            val store = KeyStore.getInstance("PKCS12").apply {
                load(null, password)
                setKeyEntry("fixture", keys.private, password, arrayOf<java.security.cert.Certificate>(certificate))
            }
            val keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, password) }
            password.fill('\u0000')
            val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }
            val tls = SSLContext.getInstance("TLS").apply { init(keyManagers.keyManagers, trust.trustManagers, null) }
            server = tls.serverSocketFactory.createServerSocket(0, 4, InetAddress.getByName("127.0.0.1")) as SSLServerSocket
            server.soTimeout = 250
            url = "https://127.0.0.1:" + server.localPort + "/owned-subscription"
            opener = SubscriptionClient.Opener { endpoint ->
                check(endpoint.toString() == url)
                (endpoint.toURL().openConnection() as HttpsURLConnection).apply { sslSocketFactory = tls.socketFactory }
            }
            worker = Thread({
                try {
                    while (running.get()) {
                        val socket = try { server.accept() as SSLSocket } catch (_: SocketTimeoutException) { continue }
                        accepted.set(socket)
                        socket.use {
                            it.soTimeout = 4_000
                            val reader = it.inputStream.bufferedReader(Charsets.US_ASCII)
                            check(reader.readLine()?.startsWith("GET /owned-subscription HTTP/") == true)
                            var header: String?
                            do { header = reader.readLine() } while (!header.isNullOrEmpty())
                            val body = buildString {
                                append("socks://127.0.0.1:18401#Owned-refresh-one\n")
                                if (expanded.get()) append("socks://127.0.0.1:18402#Owned-refresh-two\n")
                            }.toByteArray(Charsets.UTF_8)
                            requests.incrementAndGet()
                            it.outputStream.write(("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: " +
                                body.size + "\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                            it.outputStream.write(body); it.outputStream.flush()
                        }
                        accepted.set(null)
                    }
                } catch (error: Throwable) { if (running.get()) failure.set(error) }
            }, "owned-subscription-https").apply { isDaemon = true; start() }
        }

        override fun close() {
            running.set(false)
            accepted.get()?.close(); server.close(); worker.join(5_000)
            check(!worker.isAlive)
            failure.get()?.let { throw it }
        }
    }
}
