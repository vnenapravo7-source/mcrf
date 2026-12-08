package org.mcrf.client

import android.app.Activity
import android.app.AlertDialog
import android.app.Instrumentation
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inspector.WindowInspector
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

/** UI geometry and navigation on the isolated app, with no restore or VPN action. */
class UiReview202Instrumentation : Instrumentation() {
    private var captureScreens = false
    private var launchTheme: String? = null
    private var microphoneDecision: String? = null
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        captureScreens = arguments?.getString("capture") == "true"
        launchTheme = arguments?.getString("launchTheme")
        microphoneDecision = arguments?.getString("microphoneDecision")
        start()
    }

    override fun onStart() {
        val result = Bundle()
        val context = targetContext
        check(context.packageName == "org.mcrf.client.onboardingfixture")
        val prefs = context.getSharedPreferences("MainActivity", 0)
        val modeBefore = prefs.getString(HomeUiTheme.MODE_KEY, null)
        val themeBefore = prefs.getString("theme", null)
        val experienceBefore = prefs.getString(ExperienceModeStore.KEY, null)
        val featuresBefore = prefs.getString(UsageFeatures.KEY, null)
        val orbitPinBefore = prefs.all[EdgePanelAppearance.PINNED] as? Boolean
        val classicPinBefore = prefs.all[EdgePanelAppearance.CLASSIC_PINNED] as? Boolean
        var activity: MainActivity? = null
        var dialog: AlertDialog? = null
        var fixtureSubscription: String? = null
        var outcome = Activity.RESULT_CANCELED
        fun main(action: () -> Unit) {
            val failure = AtomicReference<Throwable?>()
            runOnMainSync { try { action() } catch (error: Throwable) { failure.set(error) } }
            failure.get()?.let { throw it }
        }
        fun bounds(view: View): Rect {
            val point = IntArray(2).also(view::getLocationOnScreen)
            return Rect(point[0], point[1], point[0] + view.width, point[1] + view.height)
        }
        fun capture(name: String) {
            if (!captureScreens) return
            Thread.sleep(300)
            val screen = checkNotNull(uiAutomation.takeScreenshot())
            try {
                File(checkNotNull(context.getExternalFilesDir(null)), "ui-review-$name.png").outputStream().use {
                    check(screen.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            } finally { screen.recycle() }
        }
        fun windowView(tag: String): View? =
            WindowInspector.getGlobalWindowViews().asReversed().firstNotNullOfOrNull { it.findViewWithTag<View>(tag) }
        fun hasLabel(view: View, label: String): Boolean =
            view is TextView && view.text.toString() == label ||
                view is ViewGroup && (0 until view.childCount).any { hasLabel(view.getChildAt(it), label) }
        fun assertRow(actions: List<TextView>) {
            val first = actions.first()
            check(first.width > 0 && actions.all { it.isShown && bounds(it).centerY() == bounds(first).centerY() })
            val sorted = actions.sortedBy { bounds(it).left }
            check(sorted.zipWithNext().all { (left, right) -> bounds(left).right <= bounds(right).left })
            check(actions.all { it.layout?.getEllipsisCount(0) == 0 && it.layout?.lineCount == 1 })
        }
        try {
            check(!McrfVpnService.hasActiveSession())
            val coldMode = launchTheme?.let { key -> HomeUiTheme.Mode.entries.single { it.key == key } }
            if (coldMode != null) check(HomeUiTheme.editMode(prefs, coldMode).commit())
            activity = startActivitySync(Intent(context, MainActivity::class.java)
                .putExtra("test_no_prompts", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            val host = checkNotNull(activity)
            val root = host.window.decorView
            val deadline = System.nanoTime() + 15_000_000_000
            while (host.working() && System.nanoTime() < deadline) Thread.sleep(40)
            check(!host.working())
            val decision = microphoneDecision
            if (decision != null) {
                check(decision == "deny" || decision == "allow")
                val permission = android.Manifest.permission.RECORD_AUDIO
                val denied = android.content.pm.PackageManager.PERMISSION_DENIED
                val granted = android.content.pm.PackageManager.PERMISSION_GRANTED
                val expectedPermission = if (decision == "deny") denied else granted
                check(host.checkSelfPermission(permission) == denied) { "Clear the fixture microphone permission first" }
                main { SmartHelpUi.show(host) }
                waitForIdleSync()
                lateinit var query: EditText
                main {
                    query = checkNotNull(windowView("help-query")) as EditText
                    query.setText("WARP")
                    check(checkNotNull(windowView("help-voice")).performClick())
                    check(host.fragmentManager.findFragmentByTag("local-voice-search") != null)
                }
                // The harness answers Android's dialog. Poll the app state without waiting
                // for global UI idle while the system window owns focus.
                sendStatus(1, Bundle().apply { putString("stage", "AWAITING_ANDROID_MICROPHONE_DECISION") })
                val decisionBy = SystemClock.elapsedRealtime() + 45_000
                var resumed = false
                var cancelled = false
                do {
                    main {
                        val voice = host.fragmentManager.findFragmentByTag("local-voice-search") as? LocalVoiceSearch
                        val window = voice?.dialog?.window
                        if (decision == "allow" && !cancelled && voice != null &&
                            host.checkSelfPermission(permission) == granted &&
                            window?.decorView?.hasWindowFocus() == true
                        ) {
                            val cancel = checkNotNull((voice.dialog as android.app.AlertDialog)
                                .getButton(android.content.DialogInterface.BUTTON_NEGATIVE))
                            check(cancel.performClick())
                            cancelled = true
                        }
                        resumed = !host.isFinishing && !host.isDestroyed && query.hasWindowFocus() &&
                            voice == null && host.checkSelfPermission(permission) == expectedPermission
                    }
                    if (!resumed) Thread.sleep(80)
                } while (!resumed && SystemClock.elapsedRealtime() < decisionBy)
                check(resumed) { "Assistant did not resume after the microphone decision" }
                main {
                    check(query.text.toString() == "WARP")
                    query.setText("kill")
                    check(query.text.toString() == "kill")
                    checkNotNull(windowView("help-query"))
                }
                result.putString("result", "PASS: microphone permission $decision, Assistant resumed and preserved editable search text")
                result.putBoolean("cancelledVoiceDialog", cancelled)
                outcome = Activity.RESULT_OK
                return
            }
            val initialIcon = LauncherIcons.current(host).id
            if (coldMode != null) check(initialIcon == LauncherIcons.forTheme(coldMode.family))
            val subscriptions = host.catalogue.subscriptions()
            val subscriptionId = if (subscriptions.isEmpty()) {
                val url = "https://fixture.invalid/classic-subscription-dialog"
                val entries = ServerImport.read("socks://127.0.0.1:18401#Subscription-visual-fixture")
                host.catalogue.importFetched("", mapOf(url to SubscriptionClient.Downloaded(entries,
                    org.json.JSONObject().put("title", "Тестовая подписка"))))
                host.catalogue.subscriptions().single { it.getString("url") == url }
                    .getString("id").also { fixtureSubscription = it }
            } else subscriptions.first().getString("id")
            var checkedPicker = false
            if (EnginePackages.missing(host, setOf("sing-box")).isEmpty()) main {
                var selected: String? = null
                var validated = 0
                val picker = EngineUpdatePrimaryUi.updatesView(host, object : EngineUpdatePrimaryUi.Host {
                    override fun selected() = selected
                    override fun validateFullSnapshot(choiceId: String): List<String> {
                        validated++
                        return emptyList()
                    }
                    override fun selectValidated(choiceId: String) { selected = choiceId }
                }, firstLaunch = true, onDraft = {}, optionalOnboarding = true)
                picker.findViewWithTag<View>("primary-choice-action-sing-box").performClick()
                check(validated == 1 && selected == "singbox")
                checkedPicker = true
            }
            check(prefs.edit().putString(ExperienceModeStore.KEY, ExperienceMode.EXPERT.id).commit())
            check(prefs.edit().putBoolean(EdgePanelAppearance.PINNED,true)
                .remove(EdgePanelAppearance.CLASSIC_PINNED).commit())
            val modes = listOf(HomeUiTheme.Mode.DARK, HomeUiTheme.Mode.LIGHT, HomeUiTheme.Mode.AMOLED, HomeUiTheme.Mode.AMOLED_BACKGROUND,
                HomeUiTheme.Mode.EXPRESSIVE_DARK, HomeUiTheme.Mode.EXPRESSIVE_LIGHT)
            for (mode in modes) {
                main {
                    check(HomeUiTheme.editMode(prefs, mode).commit())
                    host.applyUserThemeColors()
                    host.navigate(ClientSettingsNavigation.SERVERS)
                }
                waitForIdleSync()
                val entriesBefore=host.catalogue.entries().size
                val pasteDeadline=SystemClock.elapsedRealtime()+5_000
                var paste:View?=null
                while(paste==null&&SystemClock.elapsedRealtime()<pasteDeadline){
                    main {
                        paste=root.findViewWithTag<View>("server-action-clipboard")?.takeIf(View::isShown)
                            ?:root.findViewWithTag<View>("edge-action-clipboard")?.takeIf(View::isShown)
                        if(paste==null&&!host.working()){
                            val open=listOf("edge-open-controls","edge-restore").firstNotNullOfOrNull {tag->
                                root.findViewWithTag<View>(tag)?.takeIf(View::isShown)
                            }
                            open?.performClick()
                        }
                    }
                    if(paste==null)Thread.sleep(80)
                }
                main {
                    check(checkNotNull(paste){"No paste action in ${mode.key}"}.performLongClick())
                }
                waitForIdleSync()
                main {
                    val windows=WindowInspector.getGlobalWindowViews()
                    check(windows.any {hasLabel(it,"Сканировать QR-код")})
                    check(windows.any {hasLabel(it,"Ввести вручную")})
                }
                sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                waitForIdleSync()
                check(host.catalogue.entries().size==entriesBefore)
                main {
                    check(HomeUiTheme.editMode(prefs, mode).commit())
                    host.applyUserThemeColors()
                    host.navigate(ClientSettingsNavigation.ROOT)
                    check(LauncherIcons.current(host).id == initialIcon)
                }
                waitForIdleSync()
                main {
                    val backup = checkNotNull(root.findViewWithTag<LinearLayout>("backup-actions"))
                    check(backup.childCount == 4)
                    assertRow(List(backup.childCount) { backup.getChildAt(it) as TextView })
                    val invite = checkNotNull(root.findViewWithTag<View>("settings-invite"))
                    check(invite.contentDescription == "Инвайт" && (invite !is TextView || invite.text.isNullOrEmpty()))
                    if(mode.family == HomeUiTheme.Family.CLASSIC){
                        check(!host.isEdgePanelPinned())
                        check(root.findViewWithTag<View>("edge-pinned-scroll")==null)
                        check(host.contentWidthDp()==host.resources.configuration.screenWidthDp)
                    }
                    val panel = checkNotNull(root.findViewWithTag<EdgeConnectionControls>("connection-edge"))
                    fun checkPanelActions(features: Set<UsageFeatures.Feature>, expectVk: Boolean) {
                        check(prefs.edit().putString(UsageFeatures.KEY, UsageFeatures.encode(features)).commit())
                        panel.applyAppearance()
                        for (tag in listOf("edge-action-clipboard", "edge-action-ping", "edge-action-refresh")) {
                            check(panel.findViewWithTag<View>(tag)?.visibility == View.VISIBLE) { "${mode.key}: $tag hidden" }
                        }
                        check((panel.findViewWithTag<View>("edge-action-vk")?.visibility == View.VISIBLE) == expectVk)
                    }
                    try {
                        checkPanelActions(UsageFeatures.all, expectVk = true)
                        checkPanelActions(UsageFeatures.all - UsageFeatures.Feature.WHITELIST, expectVk = false)
                    } finally {
                        check(prefs.edit().putString(UsageFeatures.KEY, featuresBefore).commit())
                        panel.applyAppearance()
                    }
                }
                val backup = BackupUi(host) { dialog = it }
                for ((index, open) in listOf(backup::export, backup::chooseRestore).withIndex()) {
                    main(open)
                    waitForIdleSync()
                    if (mode == HomeUiTheme.Mode.DARK && index == 0 || mode == HomeUiTheme.Mode.EXPRESSIVE_LIGHT && index == 1) {
                        capture(if (index == 0) "create-dark" else "restore-material-light")
                    }
                    main {
                        val shown = checkNotNull(dialog)
                        val buttons = listOf(AlertDialog.BUTTON_NEUTRAL, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_POSITIVE)
                            .map { shown.getButton(it) }
                        check(buttons.map { it.text.toString() }.toSet() == setOf("Ключ", "Файл", "Отмена"))
                        assertRow(buttons)
                        buttons.single { it.text.toString() == "Отмена" }.performClick()
                    }
                    waitForIdleSync()
                }
                if (mode.family == HomeUiTheme.Family.CLASSIC) {
                    main { host.navigate("Главная") }
                    waitForIdleSync()
                    main { check(checkNotNull(root.findViewWithTag<View>("classic-subscriptions")).performClick()) }
                    waitForIdleSync()
                    main {
                        val content = checkNotNull(windowView("classic-subscriptions-dialog"))
                        val row = checkNotNull(content.findViewWithTag<LinearLayout>("classic-subscription-$subscriptionId"))
                        val refresh = checkNotNull(row.findViewWithTag<View>("classic-subscription-refresh-$subscriptionId"))
                        val actions = checkNotNull(row.findViewWithTag<View>("classic-subscription-actions-$subscriptionId"))
                        check(refresh.width >= host.dp(48) && actions.width >= host.dp(48))
                        check(bounds(refresh).centerY() == bounds(actions).centerY())
                    }
                    if (fixtureSubscription != null) capture("subscriptions-${mode.key}")
                    main { windowView("classic-subscription-actions-$subscriptionId")!!.performClick() }
                    waitForIdleSync()
                    main {
                        check(WindowInspector.getGlobalWindowViews().any { hasLabel(it, "Группа правил и автообновление") })
                        check(WindowInspector.getGlobalWindowViews().any { hasLabel(it, "User-Agent") })
                    }
                    sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                    waitForIdleSync()
                    main {
                        windowView("classic-subscriptions-dialog")?.rootView
                            ?.findViewById<View>(android.R.id.button2)?.performClick()
                    }
                    waitForIdleSync()
                    main {
                        check(windowView("classic-subscriptions-dialog") == null)
                        SubscriptionPolicyUi.show(host, subscriptionId)
                    }
                    waitForIdleSync()
                    main {
                        val policy = checkNotNull(windowView("subscription-rules-update-action"))
                        check(policy.rootView.findViewById<View>(android.R.id.button2).performClick())
                    }
                    waitForIdleSync()
                    main {
                        check(windowView("classic-subscriptions-dialog") == null)
                        check(windowView("subscription-rules-update-action") == null)
                    }
                }
                main { host.navigate("Логи") }
                waitForIdleSync()
                main {
                    val retention = checkNotNull(root.findViewWithTag<View>("logs-retention"))
                    check(retention.isShown && root.findViewWithTag<View>("logs-detailed") == null)
                    val logFilter = checkNotNull(root.findViewWithTag<android.widget.Spinner>("logs-filter"))
                    val engineTags = (0 until logFilter.count).map { logFilter.getItemAtPosition(it).toString() }.toSet()
                    check(EngineLogInventory.kinds.all { it.uppercase(java.util.Locale.ROOT) in engineTags })
                    val modes=checkNotNull(root.findViewWithTag<TrafficCaptureSegments>("logs-mode"))
                    check((0 until modes.childCount).map {
                        (modes.getChildAt(it) as android.widget.TextView).text.toString()
                    }==listOf("Журнал","Соединения","Статистика"))
                    modes.getChildAt(2).performClick()
                }
                waitForIdleSync()
                main {
                    val statistics = checkNotNull(root.findViewWithTag<ScrollView>("logs-statistics"))
                    check(statistics.isShown && statistics.height >= host.dp(80))
                    check(statistics.findViewWithTag<View>("dashboard-http-loss") != null)
                    check(statistics.findViewWithTag<View>("dashboard-latency") == null)
                    check(statistics.findViewWithTag<View>("dashboard-latency-measure") == null)
                    val modes=checkNotNull(root.findViewWithTag<TrafficCaptureSegments>("logs-mode"))
                    check(modes.childCount==3 && modes.getChildAt(1).performClick())
                    val live=checkNotNull(root.findViewWithTag<View>("logs-live"))
                    check(live.isShown && !statistics.isShown && !root.findViewWithTag<View>("logs-table").isShown)
                    checkNotNull(live.findViewWithTag<View>("logs-live-status"))
                    check(modes.getChildAt(0).performClick())
                    check(!live.isShown && !statistics.isShown && root.findViewWithTag<View>("logs-table").isShown)
                }
                if(mode.expressive) {
                    main { host.navigate(ClientSettingsNavigation.TRAFFIC) }
                    waitForIdleSync()
                    main {
                        val statistics=checkNotNull(root.findViewWithTag<View>("screen-${ClientSettingsNavigation.TRAFFIC}"))
                        check(statistics.findViewWithTag<View>("dashboard-http-loss")!=null)
                        check(statistics.findViewWithTag<View>("dashboard-latency")==null)
                        check(!hasLabel(statistics,"Задержка"))
                    }
                }
            }
            fun awaitUi(timeoutMs: Long = 3_000, condition: () -> Boolean): Boolean {
                val deadline = SystemClock.elapsedRealtime() + timeoutMs
                do {
                    var ready = false
                    main { ready = condition() }
                    if (ready) return true
                    Thread.sleep(40)
                } while (SystemClock.elapsedRealtime() < deadline)
                return false
            }
            fun visibleViewport(target: View): Rect? {
                val scroll = generateSequence(target.parent) { it.parent }.filterIsInstance<ScrollView>().firstOrNull()
                    ?: return null
                val viewport = bounds(scroll).apply {
                    left += scroll.paddingLeft
                    top += scroll.paddingTop
                    right -= scroll.paddingRight
                    bottom -= scroll.paddingBottom
                }
                return viewport.takeIf { it.intersect(Rect().also(scroll::getWindowVisibleDisplayFrame)) }
            }
            fun requireCentered(targetTag: String, phase: String, viewportReady: (Rect) -> Boolean = { true }): Rect {
                var measured: Rect? = null
                var positions = "target unavailable"
                check(awaitUi {
                    val target = root.findViewWithTag<View>(targetTag) ?: return@awaitUi false
                    val viewport = visibleViewport(target) ?: return@awaitUi false
                    val targetBounds = bounds(target)
                    positions = "target=$targetBounds, visible viewport=$viewport"
                    val centered = viewportReady(viewport) && target.isShown && target.height > 0 &&
                        viewport.contains(targetBounds.centerX(), targetBounds.centerY()) &&
                        abs(targetBounds.centerY() - viewport.centerY()) <= host.dp(8)
                    if (centered) measured = viewport
                    centered
                }) { "$phase / $targetTag: $positions" }
                return checkNotNull(measured)
            }
            val helpAnchors = listOf("settings-invite", "backup-settings")
            val input = checkNotNull(host.getSystemService(InputMethodManager::class.java))
            fun verifyHelpTargetWithIme(mode: HomeUiTheme.Mode): String {
                val anchor = helpAnchors.last()
                val keyboardClosed = requireCentered(anchor, "${mode.key}, before IME")
                fun viewportReduced(viewport: Rect) = keyboardClosed.height() - viewport.height() >= host.dp(24)
                fun viewportRestored(viewport: Rect) =
                    (Build.VERSION.SDK_INT < 30 || root.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == false) &&
                        abs(viewport.height() - keyboardClosed.height()) <= host.dp(8)
                val keyboardOpened = try {
                    main {
                        val search = checkNotNull(root.findViewWithTag<EditText>("settings-search"))
                        if (search.requestFocus()) search.post {
                            input.showSoftInput(search, InputMethodManager.SHOW_IMPLICIT)
                        }
                    }
                    val opened = awaitUi(2_500) {
                        if (Build.VERSION.SDK_INT >= 30) {
                            val insets = root.rootWindowInsets ?: return@awaitUi false
                            val type = WindowInsets.Type.ime()
                            insets.isVisible(type) && insets.getInsets(type).bottom >= host.dp(24)
                        } else {
                            val target = root.findViewWithTag<View>(anchor) ?: return@awaitUi false
                            visibleViewport(target)?.let(::viewportReduced) == true
                        }
                    }
                    if (opened) requireCentered(anchor, "${mode.key}, IME open", ::viewportReduced)
                    opened
                } finally {
                    main { input.hideSoftInputFromWindow(root.windowToken, 0) }
                }
                if (keyboardOpened) {
                    requireCentered(anchor, "${mode.key}, IME closed", ::viewportRestored)
                    return "open and closed centering checked"
                }
                check(awaitUi {
                    val target = root.findViewWithTag<View>(anchor) ?: return@awaitUi false
                    visibleViewport(target)?.let(::viewportRestored) == true
                }) { "${mode.key}: settings viewport did not return after dismissing the IME" }
                val configuration = host.resources.configuration
                val hardwareKeyboard = configuration.hardKeyboardHidden == Configuration.HARDKEYBOARDHIDDEN_NO &&
                    configuration.keyboard in listOf(Configuration.KEYBOARD_QWERTY, Configuration.KEYBOARD_12KEY)
                return if (hardwareKeyboard) "skipped, hardware keyboard active and no resizing soft keyboard observed"
                else "skipped, no resizing soft keyboard observed"
            }
            fun verifySearchNavigationWithIme(mode: HomeUiTheme.Mode): String {
                main { host.navigate(ClientSettingsNavigation.ROOT) }
                val search = checkNotNull(root.findViewWithTag<EditText>("settings-search"))
                val tapStarted = SystemClock.uptimeMillis()
                main {
                    check(search.isShown && search.width > 0)
                    for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
                        android.view.MotionEvent.obtain(tapStarted, SystemClock.uptimeMillis(), action,
                            search.width / 2f, search.height / 2f, 0).let { event ->
                            event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                            try { search.dispatchTouchEvent(event) } finally { event.recycle() }
                        }
                    }
                }
                val imeOpen = awaitUi(2_500) {
                    if (Build.VERSION.SDK_INT >= 30)
                        root.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true
                    else root.height - search.height > 0 && Rect().also(root::getWindowVisibleDisplayFrame).height() <
                        host.resources.displayMetrics.heightPixels - host.dp(160)
                }
                val imeMs = SystemClock.uptimeMillis() - tapStarted
                main { search.setText("kill") }
                val tag = "help-destination-vpn-kill-switch"
                check(awaitUi { root.findViewWithTag<View>(tag)?.isShown == true }) { "${mode.key}: kill search result missing" }
                main { check(root.findViewWithTag<View>(tag).performClick()) }
                requireCentered("vpn-kill-switch", "${mode.key}, search result")
                return if (imeOpen) "opened from active keyboard, IME after ${imeMs}ms" else "opened, software keyboard unavailable"
            }
            val imeResults = mutableListOf<String>()
            val outlineFailures = mutableListOf<String>()
            for (mode in HomeUiTheme.Mode.entries) {
                main {
                    check(HomeUiTheme.editMode(prefs, mode).commit())
                    host.applyUserThemeColors()
                }
                for (tag in helpAnchors) {
                    main { host.openHelpSetting(ClientSettingsNavigation.ROOT, tag) }
                    requireCentered(tag, mode.key)
                    lateinit var sample: Rect
                    var accent = 0
                    main {
                        val target = checkNotNull(root.findViewWithTag<View>(tag))
                        val origin = IntArray(2).also(target::getLocationOnScreen)
                        val middle = origin[0] + target.width / 2
                        sample = Rect(middle - 1, origin[1] - host.dp(7), middle + 2, origin[1] - host.dp(2))
                        accent = Loft.ACCENT
                    }
                    if (!readsOutline(sample, accent)) {
                        val item = mode.key + "-" + tag
                        outlineFailures += item + " expected " + Integer.toHexString(accent) + " at " + sample
                        if (captureScreens) {
                            val image = uiAutomation.takeScreenshot()
                            image?.let {
                                File(targetContext.getExternalFilesDir(null), "outline-$item.png").outputStream().use { output ->
                                    it.compress(Bitmap.CompressFormat.PNG, 100, output)
                                }
                                it.recycle()
                            }
                        }
                    }
                }
                val resize = verifyHelpTargetWithIme(mode)
                imeResults += "${mode.key}: $resize, ${verifySearchNavigationWithIme(mode)}"
                result.putString("helpTargetIme", imeResults.joinToString("\n"))
                result.putString("outlineFailures", outlineFailures.joinToString("\n"))
            }
            main {
                check(HomeUiTheme.editMode(prefs, HomeUiTheme.Mode.DARK).commit())
                host.applyUserThemeColors()
                host.openHelpSetting(ClientSettingsNavigation.ROOT, helpAnchors.first())
            }
            result.putString("helpTargets", "${HomeUiTheme.Mode.entries.size} themes, ${helpAnchors.size} anchors, centered and outline sampled.")
            result.putString("sidePanelActions", "PASS: paste, ping and subscription refresh in six themes; VK Turn follows whitelist feature.")
            check(outlineFailures.isEmpty()) { outlineFailures.joinToString() }
            requireCentered(helpAnchors.first(), "return to assistant")
            main { SmartHelpUi.show(host) }
            waitForIdleSync()
            main {
                val tools = listOf("help-resource-monitor", "help-history", "help-quotas", "help-diagnostics", "help-traffic-capture")
                check(tools.map { checkNotNull(windowView(it)) }.all {
                    it.width >= host.dp(48) && it.getGlobalVisibleRect(Rect()) &&
                        it.tooltipText?.isNotBlank() == true && it.tooltipText == it.contentDescription
                })
                check(windowView("help-battery") == null)
            }
            capture("assistant")
            main {
                check(prefs.edit().putString(UsageFeatures.KEY, UsageFeatures.encode(UsageFeatures.all)).commit())
                (checkNotNull(windowView("help-query")) as EditText).setText("WARP")
            }
            check(awaitUi {
                windowView("help-destination-WARP")?.isShown == true &&
                    windowView("help-destination-additional-engine-warpscout")?.isShown == true
            }) { "Assistant section shortcut hid the WARP Scanner setting" }
            main {
                check(prefs.edit().putString(UsageFeatures.KEY, featuresBefore).commit())
                (checkNotNull(windowView("help-query")) as EditText).text.clear()
            }
            result.putString("assistantSearch", "PASS: exact WARP section and relevant engine setting are visible together")
            main {
                check(!host.isFinishing && !host.isDestroyed)
                val query = windowView("help-query") as EditText
                query.setText("не устанавливается движок")
                check(query.text.isNotBlank())
                check(checkNotNull(windowView("help-traffic-capture")).performClick())
            }
            waitForIdleSync()
            val secureFlag=android.view.WindowManager.LayoutParams.FLAG_SECURE
            main {
                check(root.findViewWithTag<View>("traffic-capture-page").isShown)
                check(root.findViewWithTag<View>("connection-edge").isShown)
                check(host.window.attributes.flags and secureFlag != 0)
                check(root.findViewWithTag<View>("traffic-capture-back").performClick())
            }
            waitForIdleSync()
            main {
                check(root.findViewWithTag<View>("settings-invite").isShown)
                check(windowView("help-query")!=null)
                check(host.window.attributes.flags and secureFlag == 0)
                check(checkNotNull(windowView("help-resource-monitor")).performClick())
            }
            check(awaitUi {
                windowView("resource-monitor-battery-charge") is TextView &&
                    windowView("resource-monitor-battery") is LinearLayout
            }) { "Assistant did not open the combined load and battery monitor" }
            result.putString("result", "PASS: backup, subscriptions and logs layouts, centered help target, three engine/panel contexts, five assistant tools, combined battery monitor, private capture page/sidebar/return. Display width ${host.resources.configuration.screenWidthDp} dp. Direct first-launch engine selection tested: $checkedPicker.")
            outcome = Activity.RESULT_OK
        } catch (error: Throwable) {
            result.putString("failure", error.stackTraceToString())
        } finally {
            main {
                dialog?.dismiss()
                prefs.edit().putString(HomeUiTheme.MODE_KEY, modeBefore).putString("theme", themeBefore)
                    .putString(ExperienceModeStore.KEY, experienceBefore).putString(UsageFeatures.KEY, featuresBefore).apply {
                        if(orbitPinBefore==null)remove(EdgePanelAppearance.PINNED)else putBoolean(EdgePanelAppearance.PINNED,orbitPinBefore)
                        if(classicPinBefore==null)remove(EdgePanelAppearance.CLASSIC_PINNED)else putBoolean(EdgePanelAppearance.CLASSIC_PINNED,classicPinBefore)
                    }.commit()
                activity?.finish()
            }
            fixtureSubscription?.let { activity?.catalogue?.removeSubscription(it) }
            finish(outcome, result)
        }
    }

    private fun readsOutline(sample: Rect, accent: Int): Boolean {
        val deadline = SystemClock.elapsedRealtime() + 2_000
        do {
            val screenshot = uiAutomation.takeScreenshot()
            if (screenshot != null) {
                try {
                    if (sample.left >= 0 && sample.top >= 0 && sample.right <= screenshot.width &&
                        sample.bottom <= screenshot.height && (sample.top until sample.bottom).any { y ->
                            (sample.left until sample.right).all { x ->
                                val pixel = screenshot.getPixel(x, y)
                                abs(Color.red(pixel) - Color.red(accent)) <= 16 &&
                                    abs(Color.green(pixel) - Color.green(accent)) <= 16 &&
                                    abs(Color.blue(pixel) - Color.blue(accent)) <= 16
                            }
                        }) return true
                } finally {
                    screenshot.recycle()
                }
            }
            Thread.sleep(40)
        } while (SystemClock.elapsedRealtime() < deadline)
        return false
    }
}
