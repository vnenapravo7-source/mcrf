package org.mcrf.client

import android.app.Activity
import android.app.AlertDialog
import android.app.Instrumentation
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.ListView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/** Android Keystore, isolated profile generations, real QR matrices and fixture-only dialogs. */
class ConfigShareInstrumentation : Instrumentation() {
    private val checks = mutableListOf<String>()
    private val preferenceNames = mutableSetOf<String>()
    private lateinit var root: File
    private var step = "fixture gate"
    private var mode: String? = null
    private var lanCode: String? = null
    private var lastFixtureActivity: MainActivity? = null

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        mode = arguments?.getString("mode")
        lanCode = arguments?.getString("code")
        start()
    }

    override fun onStart() {
        val result = Bundle()
        val target = targetContext
        var passed = false
        try {
            check(target.packageName == "org.mcrf.client.onboardingfixture")
            root = File(target.cacheDir, "config-share-${UUID.randomUUID()}").apply { check(mkdir()) }
            when (mode) {
                null -> checkAcceptance()
                "share-layout" -> checkCase("Share dialog controls across native themes") { checkThemeButtons() }
                "large-clipboard" -> checkCase("Large Share key clipboard paste bypasses editable text") { checkLargeClipboardKey() }
                "lan-receive" -> checkCase("LAN receiving, preview and apply") { checkLanReceive() }
                "lan-send" -> checkCase("LAN sending and acknowledgement") { checkLanSend() }
                else -> error("Unknown fixture mode")
            }
            passed = true
        } catch (error: Throwable) {
            result.putString("failure", "$step (${error.javaClass.simpleName})")
            result.putString("location", error.stackTrace.take(8).joinToString("\n"))
        } finally {
            preferenceNames.forEach(target::deleteSharedPreferences)
            if (::root.isInitialized) root.deleteRecursively()
        }
        result.putString("result", checks.joinToString("\n"))
        finish(if (passed) Activity.RESULT_OK else Activity.RESULT_CANCELED, result)
    }

    private fun checkAcceptance() {
            val source = seed("source", sending = true)
            val before = snapshot(source.context)
            checkCase("Single and multi-server transfer, duplicate and stale approval") {
                checkServers(source)
            }
            checkCase("Subscription cache, selected URL and local metadata preservation") {
                checkSubscriptions(source)
            }
            val scopeCases = listOf(
                SettingsCase("network", setOf(ConfigShare.Scope.NETWORK), network = true),
                SettingsCase("routing", setOf(ConfigShare.Scope.ROUTING), routing = true),
                SettingsCase("appearance", setOf(ConfigShare.Scope.APPEARANCE), appearance = true),
                SettingsCase("all settings", setOf(ConfigShare.Scope.ALL_SETTINGS), true, true, true),
                SettingsCase("combined", setOf(ConfigShare.Scope.NETWORK, ConfigShare.Scope.APPEARANCE), true, false, true)
            )
            scopeCases.forEach { scope ->
                checkCase("Settings scope ${scope.name} and recipient-owned data") { checkSettings(source, scope) }
            }
            checkCase("Mixed server, subscription and settings are applied in one preview") { checkMixedScopes(source) }
            val single = ConfigShare.export(source.context, setOf(ConfigShare.Scope.SERVERS), setOf(source.manual.first().id))
            checkCase("Malformed, oversized and cross-format keys leave recipient unchanged") { checkBadKeys(source, single) }
            checkCase("Copied key content is marked sensitive") {
                val clip = AndroidDeployClipboard.sensitive(single, "Ключ MCRF")
                check(clip.getItemAt(0).text.toString() == single)
                check(clip.description.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true)
            }
            checkCase("Single and multipart QR decode, duplicates, missing part and checksum") { checkQr(single, source) }
            checkCase("Portable backup file and restore key read back the same bytes and configuration") { checkBackup(source) }
            checkCase("Share scope picker, key input, preview cancellation and approval") { checkDialogs(single) }
            checkCase("Large Share key clipboard paste bypasses editable text") { checkLargeClipboardKey() }
            checkCase("Server and subscription Share menus export the requested rows through QR") { checkShareMenus() }
            checkCase("Android VIEW handles Share and restore links with cancellable previews") { checkViewLinks(single, source) }
            checkCase("Source configuration unchanged after exports") { check(snapshot(source.context) == before) }
    }

    private fun checkCase(name: String, check: () -> Unit) {
        step = name
        check()
        checks.add("$name PASS")
    }

    private fun sandbox(name: String): Context {
        val files = File(root, name).apply { check(mkdir()) }
        val base = targetContext
        return object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = files
            override fun getNoBackupFilesDir(): File = File(files, "no-backup").apply { check(isDirectory || mkdir()) }
            override fun getCacheDir(): File = File(files, "cache").apply { check(isDirectory || mkdir()) }
            override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences {
                val key = "${root.name}-${files.name}-$name"
                preferenceNames.add(key)
                return base.getSharedPreferences(key, mode)
            }
        }
    }

    private data class Fixture(
        val context: Context,
        val manual: List<ServerImport.Server>,
        val subscription: JSONObject,
        val account: String
    )

    private fun server(port: Int, name: String, password: String = "fixture-only"): String =
        "socks://fixture:$password@192.0.2.1:$port#$name"

    private fun seed(name: String, sending: Boolean = false, sameSubscription: Boolean = true): Fixture {
        val context = sandbox(name)
        val connection = ConnectionCatalogue("")
        val manualLinks = if (sending) (18101..18103).map { server(it, "Source-$it") }
            else listOf(server(18201, "Destination"))
        manualLinks.forEach { check(connection.add(it) == 1) }
        val manual = connection.entries()
        val subscription = addSubscription(
            connection,
            if (sameSubscription) "https://fixture.invalid/shared" else "https://fixture.invalid/destination",
            if (sending) 18104 else 18204,
            if (sending) "Source" else "Destination"
        )
        if (sending) addSubscription(connection, "https://fixture.invalid/other", 18105, "Other")
        val account = if (sending) "fixture-source-account" else "fixture-destination-account"
        val preferences = JSONObject()
            .put(AndroidDeployBackupSettings.SECTION, JSONObject().put("vk", JSONObject()
                .put("token", account).put("user", "fixture-user").put("expires", 0)))
            .put(ClientTunSettings.KEY, JSONObject().put("mtu", if (sending) 1500 else 1400).put("bypassPrivate", sending))
            .put("localProxy", LocalProxyConfig.generate())
        val routes = RouteRules.defaults()
        routes.getJSONObject("globalDns").put("provider", if (sending) "Quad9" else "Cloudflare")
        routes.getJSONArray("rules").put(JSONObject().put("id", if (sending) "source-rule" else "destination-rule")
            .put("name", "Fixture rule").put("text", "route.fixture.invalid").put("mode", "addresses")
            .put("target", "direct").put("enabled", true))
        ExperienceRouting.ensure(routes)
        ProfileStore.withoutHistory {
            ProfileStore(context, "connections.enc").write(connection.serialize())
            ProfileStore(context, "routing.enc").write(routes.toString())
            ProfileStore(context, "preferences.enc").write(preferences.toString())
        }
        check(context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE).edit()
            .putInt("port", if (sending) 18180 else 18280)
            .putString("theme", if (sending) "dark" else "light")
            .putBoolean("applyRoutes", sending)
            .commit())
        return Fixture(context, manual, subscription, account)
    }

    private fun addSubscription(catalogue: ConnectionCatalogue, url: String, port: Int, title: String): JSONObject {
        val metadata = JSONObject().put("fixture", title)
        catalogue.replaceSubscription(url, ServerImport.read(server(port, "$title-subscription")), metadata,
            userAgent = "MCRF-Share-Fixture/$title")
        val id = catalogue.subscriptions().single { it.getString("url") == url }.getString("id")
        catalogue.renameSubscription(id, title)
        catalogue.setSubscriptionHidden(id, title == "Source")
        return catalogue.subscriptions().single { it.getString("id") == id }
    }

    private fun snapshot(context: Context): Map<String, String> = ProfileStore.historySnapshot(context)

    private fun catalogue(context: Context): ConnectionCatalogue =
        ConnectionCatalogue(ProfileStore(context, "connections.enc").read())

    private fun ids(context: Context): Set<String> = catalogue(context).entries().mapTo(hashSetOf()) { it.id }

    private fun apply(context: Context, preview: ChangePreview) {
        check(preview.hasChanges)
        ConfigShare.applyImport(context, preview)
        AndroidBackup.applyRestoredPreferences(context)
    }

    private fun expectRejected(action: () -> Unit) {
        try {
            action()
        } catch (_: IllegalArgumentException) {
            return
        }
        error("Unexpected acceptance")
    }

    private fun checkServers(source: Fixture) {
        val destination = seed("servers")
        val initial = snapshot(destination.context)
        val originalIds = ids(destination.context)
        val scope = setOf(ConfigShare.Scope.SERVERS)
        val chosen = source.manual.first()
        val single = ConfigShare.export(source.context, scope, setOf(chosen.id))
        check(ConfigShare.prepareImport(destination.context, single).hasChanges)
        check(snapshot(destination.context) == initial)
        apply(destination.context, ConfigShare.prepareImport(destination.context, single))
        check(ids(destination.context) == originalIds + chosen.id)
        check(!ConfigShare.prepareImport(destination.context, single).hasChanges)

        val selection = source.manual.drop(1).mapTo(hashSetOf()) { it.id }
        val multiple = ConfigShare.export(source.context, scope, selection)
        val stale = ConfigShare.prepareImport(destination.context, multiple)
        val prefs = destination.context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE)
        check(prefs.edit().putInt("port", 18281).commit())
        val afterEdit = snapshot(destination.context)
        expectRejected { ConfigShare.applyImport(destination.context, stale) }
        check(snapshot(destination.context) == afterEdit)
        apply(destination.context, ConfigShare.prepareImport(destination.context, multiple))
        check(ids(destination.context) == originalIds + source.manual.map { it.id })
        check(prefs.getInt("port", 0) == 18281)
        check(catalogue(destination.context).subscriptions().single().toString() == destination.subscription.toString())
        expectRejected { ConfigShare.export(source.context, scope, setOf("missing")) }
    }

    private fun checkSubscriptions(source: Fixture) {
        val scope = setOf(ConfigShare.Scope.SUBSCRIPTIONS)
        val link = ConfigShare.export(source.context, scope, subscriptionId = source.subscription.getString("id"))
        val destination = seed("new-subscription", sameSubscription = false)
        apply(destination.context, ConfigShare.prepareImport(destination.context, link))
        val rows = catalogue(destination.context).subscriptions().associateBy { it.getString("url") }
        check(rows.keys == setOf(destination.subscription.getString("url"), source.subscription.getString("url")))
        val imported = rows.getValue(source.subscription.getString("url"))
        for (key in listOf("url", "title", "hidden", "userAgent", "servers")) {
            check(imported.get(key).toString() == source.subscription.get(key).toString())
        }
        check(!imported.has("metadata") && !imported.has("updatedAt"))
        check(ids(destination.context).none { id -> source.manual.any { it.id == id } })

        val existing = seed("existing-subscription")
        apply(existing.context, ConfigShare.prepareImport(existing.context, link))
        val merged = catalogue(existing.context).subscriptions().single()
        for (key in listOf("id", "title", "hidden", "userAgent", "metadata", "updatedAt")) {
            check(merged.get(key).toString() == existing.subscription.get(key).toString())
        }
        check(merged.getJSONArray("servers").length() == 2)
        check(!ConfigShare.prepareImport(existing.context, link).hasChanges)
    }

    private data class SettingsCase(
        val name: String,
        val scopes: Set<ConfigShare.Scope>,
        val network: Boolean = false,
        val routing: Boolean = false,
        val appearance: Boolean = false
    )

    private fun checkSettings(source: Fixture, case: SettingsCase) {
        val destination = seed("settings-${case.name}")
        val context = destination.context
        val localServer = destination.manual.single()
        val receipt = ReceivedServerRouting.owner(context, localServer)
        val policy = JSONObject().put("domains", JSONArray().put("receipt.fixture.invalid"))
        check(ReceivedServerRouting.record(context, receipt, policy, 1))
        val before = snapshot(context)
        val link = ConfigShare.export(source.context, case.scopes)
        val preview = ConfigShare.prepareImport(context, link)
        check(snapshot(context) == before)
        apply(context, preview)

        val restored = snapshot(context)
        val prefs = JSONObject(restored.getValue("preferences.enc"))
        val tun = prefs.getJSONObject(ClientTunSettings.KEY)
        check(prefs.getInt("port") == if (case.network) 18180 else 18280)
        check(tun.getInt("mtu") == if (case.network) 1500 else 1400)
        check(prefs.getBoolean("applyRoutes") == case.routing)
        check(tun.getBoolean("bypassPrivate") == case.routing)
        check(prefs.getString("theme") == if (case.appearance) "dark" else "light")
        check(prefs.getJSONObject(AndroidDeployBackupSettings.SECTION).getJSONObject("vk").getString("token") == destination.account)
        check(prefs.getJSONObject("localProxy").toString() ==
            JSONObject(before.getValue("preferences.enc")).getJSONObject("localProxy").toString())
        val routes = JSONObject(restored.getValue("routing.enc"))
        check(routes.getJSONObject("globalDns").getString("provider") == if (case.network) "Quad9" else "Cloudflare")
        check(routes.getJSONArray("rules").getJSONObject(0).getString("id") == if (case.routing) "source-rule" else "destination-rule")
        for (store in listOf("profile.enc", "connections.enc")) {
            check(ChangeHistoryStore.equivalent(restored.getValue(store), before.getValue(store)))
        }
        check(ReceivedServerRouting.snapshots(context, listOf(localServer), emptyList()).single()
            .getJSONObject("policy").toString() == policy.toString())
    }

    private fun checkBadKeys(source: Fixture, valid: String) {
        val destination = seed("bad-key").context
        val before = snapshot(destination)
        val prefix = ConfigShare.LINK_PREFIX
        val bytes = AndroidBackup.export(source.context, charArrayOf())
        try {
            val restore = BackupRestoreLink.encode(bytes)
            val bad = listOf(prefix, prefix + "###", prefix + "AAAA", "$valid=", prefix + "A".repeat(ConfigShare.MAX_LINK_CHARS), restore)
            bad.forEach { expectRejected { ConfigShare.prepareImport(destination, it) } }
            expectRejected { BackupRestoreLink.decode(valid) }
        } finally {
            bytes.fill(0)
        }
        check(snapshot(destination) == before)
    }

    private fun checkMixedScopes(source: Fixture) {
        val chosen = source.manual.last()
        val context = seed("mixed-scopes", sameSubscription = false).context
        val oldIds = ids(context)
        val oldGeneration = ProfileStore.generation(context)
        val link = ConfigShare.export(source.context,
            setOf(ConfigShare.Scope.SERVERS, ConfigShare.Scope.SUBSCRIPTIONS, ConfigShare.Scope.ALL_SETTINGS),
            setOf(chosen.id), source.subscription.getString("id"))
        apply(context, ConfigShare.prepareImport(context, link))
        check(ProfileStore.generation(context) != oldGeneration)
        val cached = ServerImport.read(source.subscription.getJSONArray("servers").getString(0)).single()
        check(ids(context) == oldIds + setOf(chosen.id, cached.id))
        check(catalogue(context).subscriptions().size == 2)
        check(JSONObject(snapshot(context).getValue("preferences.enc")).getInt("port") == 18180)
        check(!ConfigShare.prepareImport(context, link).hasChanges)
    }

    private fun checkQr(single: String, source: Fixture) {
        val small = checkNotNull(ConfigShareQr.prepare(single))
        check(small.count == 1 && scan(small, 0) == single)
        check(ConfigShareQr.Collector().accept(scan(small, 0)) == ConfigShareQr.Scan.Ordinary)
        val destination = seed("single-qr")
        apply(destination.context, ConfigShare.prepareImport(destination.context, scan(small, 0)))
        check(source.manual.first().id in ids(destination.context))

        val sender = sandbox("multipart-qr")
        val catalogue = ConnectionCatalogue("")
        repeat(26) { index ->
            val entropy = List(4) { UUID.randomUUID().toString() }.joinToString("-")
            check(catalogue.add(server(18300 + index, "QR-$index", entropy)) == 1)
        }
        ProfileStore.withoutHistory {
            ProfileStore(sender, "connections.enc").write(catalogue.serialize())
        }
        val link = ConfigShare.export(sender, setOf(ConfigShare.Scope.SERVERS))
        val frames = checkNotNull(ConfigShareQr.prepare(link))
        check(frames.count > 1)
        val decoded = List(frames.count) { scan(frames, it) }
        val collector = ConfigShareQr.Collector()
        val progress = ConfigShareQr.Scan.Progress(1, frames.count, 1)
        check(collector.accept(decoded.last()) == progress)
        check(collector.accept(decoded.last()) == progress)
        check(collector.accept(single) == ConfigShareQr.Scan.Mismatch)
        check(collector.progress == progress)
        val corrupt = decoded.first().dropLast(1) + if (decoded.first().last() == 'A') "B" else "A"
        decoded.dropLast(1).drop(1).forEach { check(collector.accept(it) is ConfigShareQr.Scan.Progress) }
        check(collector.accept(corrupt) == ConfigShareQr.Scan.Corrupt)
        check(collector.progress == null)

        var joined: ConfigShareQr.Scan = ConfigShareQr.Scan.Invalid
        decoded.asReversed().forEach { joined = collector.accept(it) }
        check(joined is ConfigShareQr.Scan.Complete)
        val reconstructed = (joined as ConfigShareQr.Scan.Complete).link
        check(reconstructed == link && collector.progress == null)
        val recipient = seed("multipart-recipient").context
        val before = ids(recipient)
        apply(recipient, ConfigShare.prepareImport(recipient, reconstructed))
        check(ids(recipient) == before + catalogue.entries().map { it.id })
        check(ConfigShareQr.prepare(ConfigShare.LINK_PREFIX + "A".repeat(16_001)) == null)
    }

    private fun scan(frames: ConfigShareQr.Frames, index: Int): String {
        val matrix = frames.matrix(index)
        val pixels = IntArray(matrix.width * matrix.height) { offset ->
            if (matrix[offset % matrix.width, offset / matrix.width]) android.graphics.Color.BLACK else android.graphics.Color.WHITE
        }
        return checkNotNull(QrCodec.decodePixels(matrix.width, matrix.height, pixels))
    }

    private fun checkBackup(source: Fixture) {
        val destination = seed("backup-destination").context
        val original = AndroidBackup.export(source.context, charArrayOf())
        try {
            val file = File(source.context.cacheDir, "fixture-backup.enc")
            file.writeBytes(original)
            val fromFile = file.inputStream().use(BackupCodec::read)
            try {
                val key = BackupRestoreLink.encode(fromFile)
                val fromKey = BackupRestoreLink.decode(key)
                try {
                    check(original.contentEquals(fromFile) && fromFile.contentEquals(fromKey))
                    val before = snapshot(destination)
                    check(AndroidBackup.prepareRestore(destination, fromFile, charArrayOf()).hasChanges)
                    check(snapshot(destination) == before)
                    val approved = AndroidBackup.prepareRestore(destination, fromKey, charArrayOf())
                    AndroidBackup.applyRestore(destination, approved)
                    AndroidBackup.applyRestoredPreferences(destination)
                    check(ids(destination) == ids(source.context))
                    check(catalogue(destination).subscriptions().size == catalogue(source.context).subscriptions().size)
                    val after = snapshot(destination)
                    check(JSONObject(after.getValue("preferences.enc")).getString("theme") == "dark")
                    check(JSONObject(after.getValue("routing.enc")).getJSONArray("rules").getJSONObject(0)
                        .getString("id") == "source-rule")
                } finally {
                    fromKey.fill(0)
                }
            } finally {
                fromFile.fill(0)
            }
        } finally {
            original.fill(0)
        }
    }

    private fun fixtureActivity(): MainActivity {
        lastFixtureActivity?.let { previous -> await { previous.isDestroyed } }
        val fixturePrefs = targetContext.getSharedPreferences("MainActivity", Context.MODE_PRIVATE)
        check(!fixturePrefs.getBoolean("wantedRunning", false))
        check(catalogue(targetContext).subscriptions().isEmpty())
        return startActivitySync(Intent(targetContext, MainActivity::class.java)
            .putExtra("test_no_prompts", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).let { it as MainActivity }
            .also { lastFixtureActivity = it }
    }

    private fun checkDialogs(link: String) {
        val activity = fixtureActivity()
        try {
            await { !activity.working() && activity.window.decorView.isShown }
            check(!main { activity.active() })
            main { ConfigShareUi.open(activity) }
            await { tagged<View>("config-share-send") != null }
            main { check(checkNotNull(tagged<View>("config-share-send")).performClick()) }
            await { tagged<CheckBox>("config-share-scope-all_settings") != null }
            main {
                val network = checkNotNull(tagged<CheckBox>("config-share-scope-network"))
                val all = checkNotNull(tagged<CheckBox>("config-share-scope-all_settings"))
                val next = checkNotNull(button(android.R.id.button1))
                check(!next.isEnabled)
                network.isChecked = true
                check(next.isEnabled)
                all.isChecked = true
                check(!network.isEnabled && !network.isChecked)
                check(next.performClick())
            }
            await { tagged<View>("config-share-method-key") != null }
            main {
                check(tagged<View>("config-share-method-lan") != null && tagged<View>("config-share-method-qr") != null)
                check(checkNotNull(button(android.R.id.button2)).performClick())
                ConfigShareUi.input(activity)
            }
            await { tagged<EditText>("config-share-key-input") != null }
            val storedBefore = ProfileStore.snapshot(targetContext)
            main {
                val key = checkNotNull(tagged<EditText>("config-share-key-input"))
                check(!key.isSaveEnabled)
                key.setText("invalid key")
                check(checkNotNull(button(android.R.id.button1)).performClick())
                check(key.error != null)
                key.setText(link)
                check(checkNotNull(button(android.R.id.button1)).performClick())
            }
            await { hasText("Принять конфигурацию Share?") }
            main { check(checkNotNull(button(android.R.id.button2)).performClick()) }
            await { !hasText("Принять конфигурацию Share?") }
            check(ProfileStore.snapshot(targetContext) == storedBefore)

            main { ConfigShareQrUi.show(activity, link) }
            await {
                windowsContain { view ->
                    view is ImageView && view.contentDescription == "QR-код конфигурации MCRF" && view.drawable != null
                }
            }
            main { check(checkNotNull(button(android.R.id.button2)).performClick()) }
            await { !hasText("Передать конфигурацию по QR") }

            val destination = seed("ui-approve").context
            val preview = ConfigShare.prepareImport(destination, link)
            val approved = AtomicReference<ChangePreview?>()
            val confirm = main {
                ChangePreviewUi.show(activity, "Fixture approval", preview) { approved.set(preview) }
            }
            main { check(confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick()) }
            apply(destination, checkNotNull(approved.get()))
            check(!ConfigShare.prepareImport(destination, link).hasChanges)
        } finally {
            main { activity.finish() }
        }
    }

    private fun checkLargeClipboardKey() {
        val source = sandbox("clipboard-source")
        val catalogue = ConnectionCatalogue("")
        repeat(160) { index ->
            check(catalogue.add(server(19000 + index, "Clipboard-$index", UUID.randomUUID().toString())) == 1)
        }
        ProfileStore.withoutHistory { ProfileStore(source, "connections.enc").write(catalogue.serialize()) }
        val link = ConfigShare.export(source, setOf(ConfigShare.Scope.SERVERS))
        check(link.length in (ConfigShareUi.MAX_EDIT_CHARS + 1)..ConfigShare.MAX_LINK_CHARS)
        val activity = fixtureActivity()
        val clipboard = checkNotNull(activity.getSystemService(ClipboardManager::class.java))
        try {
            await { !activity.working() && activity.hasWindowFocus() }
            val before = ProfileStore.snapshot(targetContext)
            main { ConfigShareUi.copyKey(activity, link) }
            await { !activity.working() && activity.hasWindowFocus() }
            main {
                val clip = checkNotNull(clipboard.primaryClip)
                check(clip.getItemAt(0).text.toString() == link)
                check(clip.description.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true)
                ConfigShareUi.input(activity)
            }
            await { tagged<EditText>("config-share-key-input") != null }
            main {
                val input = checkNotNull(tagged<EditText>("config-share-key-input"))
                input.setText(link)
                check(input.text.isEmpty())
                check(input.onTextContextMenuItem(android.R.id.paste))
                check(input.text.isEmpty())
            }
            await { hasText("Принять конфигурацию Share?") }
            dismiss("Принять конфигурацию Share?")
            check(ProfileStore.snapshot(targetContext) == before)

            main { activity.importDialog() }
            await { tagged<EditText>("subscription-import-source") != null }
            main {
                val input = checkNotNull(tagged<EditText>("subscription-import-source"))
                input.setText(link)
                check(input.text.isEmpty())
            }
            await { hasText("Принять конфигурацию Share?") }
            dismiss("Принять конфигурацию Share?")
            check(ProfileStore.snapshot(targetContext) == before)
        } finally {
            main {
                if (clipboard.primaryClip?.getItemAt(0)?.text?.toString() == link) clipboard.clearPrimaryClip()
                if (!activity.isDestroyed) activity.finish()
            }
        }
    }

    private fun checkThemeButtons() {
        val source = seed("layout-source", sending = true)
        val link = ConfigShare.export(source.context, setOf(ConfigShare.Scope.SERVERS), setOf(source.manual.first().id))
        val activity = fixtureActivity()
        val prefs = targetContext.getSharedPreferences("MainActivity", Context.MODE_PRIVATE)
        val themeKeys = setOf(HomeUiTheme.MODE_KEY, "theme", HomeUiTheme.LEGACY_LAYOUT_KEY)
        val initial = prefs.all.filterKeys { it in themeKeys }
        fun verify(find: () -> TextView?) {
            await {
                val control = find() ?: return@await false
                val layout = control.layout ?: return@await false
                val visible = Rect()
                control.isShown && control.height >= activity.dp(48) && control.getGlobalVisibleRect(visible) &&
                    visible.width() == control.width && visible.height() == control.height &&
                    (0 until layout.lineCount).all { layout.getEllipsisCount(it) == 0 }
            }
        }
        fun verifyTags(vararg tags: String) = tags.forEach { tag -> checkCase("Visible $tag") { verify { tagged<TextView>(tag) } } }
        fun verifyFooter(vararg ids: Int) = ids.forEach { id -> checkCase("Visible footer $id") { verify { button(id) as? TextView } } }
        try {
            await { !activity.working() }
            for (theme in HomeUiTheme.Mode.entries) {
                step = "Share dialog controls in ${theme.key}"
                main {
                    check(HomeUiTheme.editMode(prefs, theme).commit())
                    activity.applyUserThemeColors()
                    ConfigShareUi.open(activity)
                }
                verifyTags("config-share-send", "config-share-receive-lan", "config-share-receive-key")
                if (!TvUi.enabled(activity)) verifyTags("config-share-scan")
                verifyFooter(android.R.id.button2)
                clickTag("config-share-send")
                verifyTags("config-share-scope-all_settings")
                verifyFooter(android.R.id.button1, android.R.id.button2)
                dismiss("Что передать?")

                main { ConfigShareUi.open(activity) }
                await { tagged<View>("config-share-receive-key") != null }
                clickTag("config-share-receive-key")
                verifyTags("config-share-key-paste")
                verifyFooter(android.R.id.button1, android.R.id.button2)
                dismiss("Вставить ключ MCRF")

                main { ConfigShareUi.chooseMethod(activity, setOf(ConfigShare.Scope.SERVERS)) }
                verifyTags("config-share-method-lan", "config-share-method-qr", "config-share-method-key")
                verifyFooter(android.R.id.button2)
                dismiss("Как передать?")

                main { TvPairingUi.sendConfig(activity, link) }
                verifyFooter(android.R.id.button1, android.R.id.button2)
                dismiss("Отправить по локальной сети")
            }
        } finally {
            main { if (!activity.isDestroyed) activity.finish() }
            check(prefs.edit().apply {
                themeKeys.forEach(::remove)
                initial.forEach { (key, value) ->
                    when (value) {
                        is String -> putString(key, value)
                        is Boolean -> putBoolean(key, value)
                    }
                }
            }.commit())
        }
    }

    private fun checkShareMenus() {
        val activity = fixtureActivity()
        val prefs = targetContext.getSharedPreferences("MainActivity", Context.MODE_PRIVATE)
        val uiKeys = setOf(HomeUiTheme.MODE_KEY, "theme", HomeUiTheme.LEGACY_LAYOUT_KEY, ServerGroupDisclosure.key(null))
        val initialUi = prefs.all.filterKeys { it in uiKeys }
        val storedCatalogue = ProfileStore(targetContext, "connections.enc")
        var originalCatalogue: String? = null
        val marker = UUID.randomUUID().toString().take(8)
        val manual = (1..2).map { ServerImport.read(server(18500 + it, "Manual-$marker-$it")).single() }
        val primary = (3..4).map { ServerImport.read(server(18500 + it, "Subscription-$marker-$it")).single() }
        val other = ServerImport.read(server(18505, "Other-$marker")).single()
        val primaryUrl = "https://fixture.invalid/share-menu-$marker"
        val otherUrl = "https://fixture.invalid/other-menu-$marker"
        try {
            await { !activity.working() && !activity.active() }
            val baseline = storedCatalogue.read().also { originalCatalogue = it }
            val seeded = ConnectionCatalogue(baseline).apply {
                manual.forEach { check(add(it.original) == 1) }
                replaceSubscription(primaryUrl, primary)
                replaceSubscription(otherUrl, listOf(other))
            }
            ProfileStore.withoutHistory { storedCatalogue.write(seeded.serialize()) }
            activity.catalogue.load()
            val subscription = activity.catalogue.subscriptions().single { it.getString("url") == primaryUrl }
            val subscriptionId = subscription.getString("id")
            main {
                check(HomeUiTheme.editMode(prefs, HomeUiTheme.Mode.DARK)
                    .putBoolean(ServerGroupDisclosure.key(null), false).commit())
                activity.applyUserThemeColors()
                activity.navigate("Главная")
            }

            fun serverMenu() = openRowShare(manual.first().id, "server-swipe-${manual.first().id}")
            serverMenu()
            clickTag("server-share-config")
            checkQrServers(setOf(manual.first().id))

            serverMenu()
            clickTag("server-share-multiple")
            await { tagged<ListView>("config-share-server-list") != null }
            main {
                val list = checkNotNull(tagged<ListView>("config-share-server-list"))
                val first = serverPosition(list, manual.first())
                check(list.isItemChecked(first) && list.checkedItemCount == 1)
            }
            togglePickerServer(manual.last())
            main {
                val list = checkNotNull(tagged<ListView>("config-share-server-list"))
                check(list.isItemChecked(serverPosition(list, manual.last())) && list.checkedItemCount == 2)
                check(checkNotNull(button(android.R.id.button1)).performClick())
            }
            checkQrServers(manual.mapTo(hashSetOf()) { it.id })

            fun subscriptionMenu(choice: String) {
                openRowShare("subscription-$subscriptionId", "server-group-toggle-$subscriptionId")
                await { hasText(choice) }
                main {
                    val item = checkNotNull(findWindowView<TextView> { it.text.toString() == choice && it.isClickable })
                    check(item.performClick())
                }
            }
            val transfer = "По локальной сети, QR или ключ"
            subscriptionMenu(transfer)
            val exported = readShareQr()
            check(exported.getJSONArray("scopes").let { it.length() == 1 && it.getString(0) == "SUBSCRIPTIONS" })
            val rows = exported.getJSONArray("subscriptions")
            check(rows.length() == 1)
            val shared = rows.getJSONObject(0)
            check(shared.getString("url") == primaryUrl)
            val cached = shared.getJSONArray("servers")
            check((0 until cached.length()).map { ServerImport.read(cached.getString(it)).single().id }.toSet() ==
                primary.mapTo(hashSetOf()) { it.id })

            subscriptionMenu(transfer)
            clickTag("config-share-method-lan")
            await { hasText("Отправить по локальной сети") }
            dismiss("Отправить по локальной сети")

            subscriptionMenu("Поделиться несколькими")
            await { tagged<ListView>("config-share-server-list") != null }
            main {
                val list = checkNotNull(tagged<ListView>("config-share-server-list"))
                check(list.adapter.count == primary.size && list.checkedItemCount == 0)
                primary.forEach { serverPosition(list, it) }
                check(checkNotNull(button(android.R.id.button1)).isEnabled.not())
            }
            primary.forEach(::togglePickerServer)
            main { check(checkNotNull(button(android.R.id.button1)).performClick()) }
            checkQrServers(primary.mapTo(hashSetOf()) { it.id })
        } finally {
            main { activity.finish() }
            originalCatalogue?.let { baseline -> ProfileStore.withoutHistory { storedCatalogue.write(baseline) } }
            check(prefs.edit().apply {
                uiKeys.forEach(::remove)
                initialUi.forEach { (key, value) ->
                    when (value) {
                        is String -> putString(key, value)
                        is Boolean -> putBoolean(key, value)
                    }
                }
            }.commit())
        }
    }

    private fun openRowShare(id: String, anchorTag: String) {
        await { tagged<View>(anchorTag) != null }
        main {
            val anchor = checkNotNull(tagged<View>(anchorTag))
            anchor.requestRectangleOnScreen(Rect(0, 0, anchor.width, anchor.height), true)
        }
        await { tagged<View>(anchorTag)?.getGlobalVisibleRect(Rect()) == true }
        main {
            val row = checkNotNull(tagged<View>("server-swipe-$id"))
            val action = row.createAccessibilityNodeInfo().actionList.single {
                it.label?.toString()?.startsWith("Поделиться") == true
            }
            check(row.performAccessibilityAction(action.id, null))
        }
        clickTag("server-share-$id")
    }

    private fun clickTag(tag: String) {
        await { tagged<View>(tag)?.isShown == true }
        main { check(checkNotNull(tagged<View>(tag)).performClick()) }
    }

    private fun serverPosition(list: ListView, server: ServerImport.Server): Int =
        (0 until list.adapter.count).single { list.adapter.getItem(it).toString() == "${server.name} · SOCKS" }

    private fun togglePickerServer(server: ServerImport.Server) {
        val position = main {
            val list = checkNotNull(tagged<ListView>("config-share-server-list"))
            serverPosition(list, server).also(list::setSelection)
        }
        await {
            val list = checkNotNull(tagged<ListView>("config-share-server-list"))
            position in list.firstVisiblePosition..list.lastVisiblePosition
        }
        main {
            val list = checkNotNull(tagged<ListView>("config-share-server-list"))
            val row = checkNotNull(list.getChildAt(position - list.firstVisiblePosition))
            check(list.performItemClick(row, position, list.adapter.getItemId(position)))
        }
    }

    private fun checkQrServers(expected: Set<String>) {
        val exported = readShareQr()
        check(exported.getJSONArray("scopes").let { it.length() == 1 && it.getString(0) == "SERVERS" })
        val rows = exported.getJSONArray("servers")
        check(rows.length() == expected.size)
        check((0 until rows.length()).map { ServerImport.read(rows.getJSONObject(it).getString("source")).single().id }
            .toSet() == expected)
    }

    private fun readShareQr(): JSONObject {
        clickTag("config-share-method-qr")
        fun image(): ImageView? = findWindowView { it.contentDescription == "QR-код конфигурации MCRF" && it.drawable is BitmapDrawable }
        await { image() != null }
        val data = main {
            val bitmap = (checkNotNull(image()).drawable as BitmapDrawable).bitmap
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            Triple(bitmap.width, bitmap.height, pixels)
        }
        dismiss("Передать конфигурацию по QR")
        val link = checkNotNull(QrCodec.decodePixels(data.first, data.second, data.third))
        return ConfigShare.decode(link)
    }

    private fun dismiss(title: String, buttonId: Int = android.R.id.button2) {
        main { check(checkNotNull(button(buttonId)).performClick()) }
        await { !hasText(title) }
    }

    private fun checkViewLinks(share: String, source: Fixture) {
        val target = targetContext
        check(!target.getSharedPreferences("MainActivity", Context.MODE_PRIVATE).getBoolean("wantedRunning", false))
        check(catalogue(target).subscriptions().isEmpty())
        fun intent(link: String): Intent {
            val view = Intent(Intent.ACTION_VIEW, Uri.parse(link)).setPackage(target.packageName)
                .addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("test_no_prompts", true)
            val resolved = checkNotNull(view.resolveActivity(target.packageManager))
            check(resolved.packageName == target.packageName && resolved.className == MainActivity::class.java.name)
            return view
        }
        val activity = startActivitySync(intent(share)) as MainActivity
        try {
            val shareTitle = "Принять конфигурацию Share?"
            await { hasText(shareTitle) }
            val beforeShare = ProfileStore.snapshot(target)
            check(source.manual.first().id !in ids(target))
            dismiss(shareTitle)
            check(ProfileStore.snapshot(target) == beforeShare)

            val backup = AndroidBackup.export(source.context, charArrayOf())
            val restore = try { BackupRestoreLink.encode(backup) } finally { backup.fill(0) }
            main { target.startActivity(intent(restore)) }
            val restoreTitle = "Изменения из бэкапа"
            await { hasText(restoreTitle) }
            check(ProfileStore.snapshot(target) == beforeShare)
            dismiss(restoreTitle)
            check(ProfileStore.snapshot(target) == beforeShare)
        } finally {
            main { activity.finish() }
        }
    }

    private fun lanFixture(): ServerImport.Server =
        ServerImport.read(server(18401, "LAN-Fixture")).single()

    private fun checkLanReceive() {
        val activity = fixtureActivity()
        try {
            await { !activity.working() && !activity.active() }
            val before = ProfileStore.snapshot(targetContext)
            val originalIds = ids(targetContext)
            val expected = lanFixture().id
            check(expected !in originalIds)
            main { TvPairingUi.receiveConfig(activity) }
            await {
                hasText("Принять по локальной сети") &&
                    windowsContain { it is TextView && LAN_CODE.matches(it.text) }
            }
            sendStatus(1, Bundle().apply { putString("phase", "LAN receive dialog visible") })
            val previewTitle = "Принять конфигурацию Share?"
            await(115_000) { hasText(previewTitle) || hasText("Передача по локальной сети") }
            check(main { hasText(previewTitle) })
            check(ProfileStore.snapshot(targetContext) == before)
            main { check(checkNotNull(button(android.R.id.button1)).performClick()) }
            val deadline = SystemClock.elapsedRealtime() + 15_000
            while (expected !in ids(targetContext) && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(100)
            check(ids(targetContext) == originalIds + expected)
        } finally {
            main { if (!activity.isDestroyed) activity.finish() }
        }
    }

    private fun checkLanSend() {
        val code = checkNotNull(lanCode)
        check(LAN_CODE.matches(code))
        val source = sandbox("lan-source")
        val chosen = lanFixture()
        val catalogue = ConnectionCatalogue("").apply { check(add(chosen.original) == 1) }
        ProfileStore.withoutHistory { ProfileStore(source, "connections.enc").write(catalogue.serialize()) }
        val link = ConfigShare.export(source, setOf(ConfigShare.Scope.SERVERS), setOf(chosen.id))
        val activity = fixtureActivity()
        try {
            await { !activity.working() && !activity.active() }
            main { TvPairingUi.sendConfig(activity, link) }
            await { hasText("Отправить по локальной сети") }
            main {
                val input = checkNotNull(findWindowView<EditText> { it.hint == "Код с принимающего устройства" })
                input.setText(code)
                check(checkNotNull(button(android.R.id.button1)).performClick())
            }
            val success = "Данные переданы. Подтвердите импорт на принимающем устройстве."
            await(25_000) { hasText(success) || hasText("Передача по локальной сети") }
            check(main { hasText(success) })
        } finally {
            main { activity.finish() }
        }
    }

    private fun <T> main(action: () -> T): T {
        val value = AtomicReference<Result<T>>()
        runOnMainSync { value.set(runCatching(action)) }
        return value.get().getOrThrow()
    }

    private fun await(timeout: Long = 12_000, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeout
        while (SystemClock.elapsedRealtime() < deadline) {
            if (main(condition)) return
            SystemClock.sleep(60)
        }
        error("Fixture window did not reach expected state")
    }

    private inline fun <reified T : View> tagged(tag: String): T? =
        WindowInspector.getGlobalWindowViews().asReversed().firstNotNullOfOrNull { window ->
            window.findViewWithTag<View>(tag) as? T
        }

    private fun button(id: Int): View? =
        WindowInspector.getGlobalWindowViews().asReversed().firstNotNullOfOrNull { it.findViewById<View>(id) }

    private fun hasText(text: String): Boolean = windowsContain { it is TextView && it.text.toString() == text }

    private fun windowsContain(matches: (View) -> Boolean): Boolean {
        fun contains(view: View): Boolean = matches(view) ||
            (view is ViewGroup && (0 until view.childCount).any { contains(view.getChildAt(it)) })
        return WindowInspector.getGlobalWindowViews().any(::contains)
    }

    private inline fun <reified T : View> findWindowView(crossinline matches: (T) -> Boolean): T? {
        var found: T? = null
        windowsContain { view ->
            if (view is T && matches(view)) found = view
            found != null
        }
        return found
    }

    private companion object {
        val LAN_CODE = Regex("[0-9]{6}")
    }
}
