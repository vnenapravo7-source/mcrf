package org.mcrf.client

import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputFilter
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future

internal object SmartHelpUi {
    private const val RESOURCE_MONITOR_TAG = "help-resource-monitor"

    fun advice(activity: MainActivity, article: HelpCatalogue.Article, close: () -> Unit = {}) {
        val target = if (article.page == "Главная") serverDestination(activity) else article.page
        val label = when {
            article.page == "Логи" || article.id == "play-protect-install" -> null
            article.anchor == RESOURCE_MONITOR_TAG -> "Открыть монитор"
            article.page == "Главная" -> "Открыть серверы"
            article.anchor != null -> "Открыть настройку"
            else -> "Открыть раздел"
        }
        HelpAdviceUi.show(activity, article.title, article.advice, label) {
            if (article.anchor == RESOURCE_MONITOR_TAG) {
                close()
                activity.resourceMonitor.openShortcut()
                return@show
            }
            val proxyAnchor = article.anchor?.let {
                it.startsWith("lan-") || it.startsWith("proxy-") ||
                    it in setOf("setting.mixedPort", "setting.mixedEnabled", "setting.randomPort", "setting.dnsPort", "setting.shareLan")
            } == true
            val expertRoutes = target == ClientSettingsNavigation.ROUTES && article.anchor != null &&
                article.anchor != "simple-routing-direction" && ExperienceModeStore(activity).load() == ExperienceMode.SIMPLE
            if (expertRoutes) {
                HelpAdviceUi.show(activity, "Открыть экспертные маршруты?",
                    "Эта настройка есть в экспертном режиме. При переходе включится сохранённый набор экспертных маршрутов. Простой набор останется сохранён.",
                    "Переключить") {
                    if (!activity.working()) activity.runAfterSuccess(MainActivity.Operation {
                        ExperienceModeStore(activity).save(ExperienceMode.EXPERT)
                        "Включён экспертный режим"
                    }, false, Runnable {
                        close()
                        activity.routingScreenCache.clear()
                        activity.openHelpSetting(target, article.anchor)
                    })
                }
            } else if (proxyAnchor && UsageFeatures.Feature.PROXY !in UsageFeaturesUi.selected(activity)) {
                HelpAdviceUi.show(activity, "Нужна функция VPN Proxy",
                    "Этот пункт появляется после выбора функции «VPN Proxy». Открыть выбор функций?", "Открыть") {
                    close()
                    activity.openHelpSetting(ClientSettingsNavigation.MINIMALISM, null)
                }
            } else if (!available(activity, target)) {
                activity.alert("Раздел скрыт", "Проверьте выбранные функции в разделе «Скрыть разделы».")
            } else {
                close()
                activity.openHelpSetting(target, article.anchor)
            }
        }
    }

    private fun serverDestination(activity: MainActivity): String {
        val features = UsageFeaturesUi.selected(activity)
        return if (!activity.dashboardLayout() && !UsageFeatures.visible("Главная", features) &&
            UsageFeatures.whitelists(features)) ClientSettingsNavigation.WHITELISTS
        else ClientSettingsNavigation.SERVERS
    }

    private fun available(activity: MainActivity, page: String): Boolean {
        val features = UsageFeaturesUi.selected(activity)
        return UsageFeatures.visible(page, features) &&
            (page != ClientSettingsNavigation.SERVERS || activity.dashboardLayout() ||
                UsageFeatures.visible("Главная", features) || UsageFeatures.whitelists(features)) &&
            (!TvUi.enabled(activity) || TvUi.settingsVisible(activity, page))
    }

    fun searchField(activity: MainActivity, query: EditText) = with(activity) {
        val startPadding = query.paddingStart
        val topPadding = query.paddingTop
        val bottomPadding = query.paddingBottom
        FrameLayout(this).apply {
            addView(query, FrameLayout.LayoutParams(-1, -2))
            addView(iconButton("microphone", "Голосовой ввод без сети").apply {
                tag = "help-voice"
                tooltipText = "Голосовой ввод без сети"
                setOnClickListener { LocalVoiceSearch.show(this@with, query) }
            }, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.END or Gravity.CENTER_VERTICAL))
            val clear = iconButton("close", "Очистить поиск").apply {
                tag = "help-clear"
                setOnClickListener {
                    query.text.clear()
                    query.requestFocus()
                }
            }
            addView(clear, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.END or Gravity.CENTER_VERTICAL).apply {
                marginEnd = dp(48)
            })
            fun updateClear(empty: Boolean) {
                clear.visibility = if (empty) View.GONE else View.VISIBLE
                query.setPaddingRelative(startPadding, topPadding, dp(if (empty) 52 else 100), bottomPadding)
            }
            updateClear(query.text.isEmpty())
            query.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = updateClear(s.isNullOrEmpty())
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }
    }

    fun results(
        activity: MainActivity,
        query: EditText,
        onMatches: ((Int) -> Unit)? = null,
        showEmpty: Boolean = true,
        includeDestinations: Boolean = false,
        includeSettings: Boolean = false,
        close: () -> Unit = {},
    ): LinearLayout = with(activity) {
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            tag = "help-search-results"
        }
        val pending = Handler(Looper.getMainLooper())
        var worker: ExecutorService? = null
        var searchJob: Future<*>? = null
        var revision = 0L
        val networkOptions by lazy {
            // Read the switch directly: a normal routing snapshot can run migration or prune leases.
            runCatching {
                val raw = ProfileStore(applicationContext, "routing.enc").read()
                raw.isNotBlank() && org.json.JSONObject(raw).optJSONObject("advancedDns")?.optBoolean("fakeIp") == true
            }.getOrDefault(false) to
                runCatching { ClientTunStore(applicationContext).load().httpProxy }.getOrDefault(false)
        }
        val nodes = SettingsUiNodes(this)
        fun showHits(destinations: List<AssistantDestinations.Destination>, hits: List<HelpCatalogue.Hit>,
                     appendAdvice:Boolean=false) {
            val visible = destinations.take(10)
            if(!appendAdvice)body.removeAllViews()
            onMatches?.invoke(hits.size + visible.size)
            if (visible.isEmpty() && hits.isEmpty() && showEmpty) {
                body.addView(text("Совпадений нет. Укажите название раздела или опишите проблему подробнее.", 13, Loft.MUTED), space(0, 8))
            }
            if(!appendAdvice)visible.forEach { destination ->
                val page = if (destination.page == ClientSettingsNavigation.SERVERS) serverDestination(this) else destination.page
                val detail = if (destination.anchor == null || destination.title == page) "Раздел приложения" else "Настройка · $page"
                body.addView(nodes.actionRow(destination.title, detail, destination.icon, "Открыть " + destination.title) {
                    close()
                    openHelpSetting(page, destination.anchor)
                }.apply { tag = "help-destination-" + (destination.anchor ?: destination.page) }, space(0, 8))
            }
            hits.forEach { hit ->
                val article = hit.article
                val detail = if (article.page == "Логи") "Подсказка" else
                    "Подсказка · " + ClientSettingsNavigation.tabTitle(article.page)
                body.addView(nodes.actionRow(article.title, detail, "arrow", article.title) {
                    advice(this, article, close)
                }.apply { tag = "help-answer-" + article.id }, space(0, 8))
            }
        }
        fun render() {
            val needle = query.text.toString()
            val stamp = ++revision
            searchJob?.cancel(true)
            if (needle.isBlank()) {
                body.removeAllViews()
                onMatches?.invoke(0)
                return
            }
            val searchSettings = includeSettings || includeDestinations
            val context = if (searchSettings) SettingsSearchIndex.Context(
                mode = searchExperience(),
                features = UsageFeaturesUi.selected(this),
                tv = TvUi.enabled(this),
                expressive = dashboardLayout(),
                orbit = orbitEnabled(),
                wallpaper = prefs.getBoolean(ExpressiveWallpaper.ENABLED, false),
                blurSupported = Build.VERSION.SDK_INT >= 31,
                blurEnabled = prefs.getBoolean(ExpressiveBackdrop.ENABLED, true),
                trafficCounters = prefs.getBoolean(NotificationTrafficSettings.ENABLED, true),
                edgePinned = EdgePanelAppearance.pinned(prefs),
                customConnectionSwitch = ConnectionAppearanceUi.style(this) in ConnectionAppearance.customToggleChoices,
            ) else null
            val tvVk = context?.tv == true && TvUi.showVkTurn(this)
            searchJob = worker?.submit {
                val destinations = if (context != null) {
                    val resolved = if (context.expert && (!context.vpn || !context.proxy)) {
                        val (fakeIp, httpProxy) = networkOptions
                        context.copy(configuredFakeIp = fakeIp, configuredHttpProxy = httpProxy)
                    } else context
                    AssistantDestinations.search(needle, resolved, includeSections = includeDestinations) { page ->
                        (!resolved.tv || page != ClientSettingsNavigation.DEPLOY && (page != ClientSettingsNavigation.VK || tvVk)) &&
                            (page != ClientSettingsNavigation.SERVERS || resolved.expressive ||
                                UsageFeatures.visible("Главная", resolved.features) || UsageFeatures.whitelists(resolved.features))
                    }
                } else emptyList()
                if (Thread.currentThread().isInterrupted) return@submit
                fun current()=revision==stamp&&body.isAttachedToWindow&&query.text.toString()==needle&&!isDestroyed
                if(destinations.isNotEmpty())pending.post {
                    if(current())showHits(destinations,emptyList())
                }
                val hits = HelpCatalogue.search(needle)
                if (!Thread.currentThread().isInterrupted) pending.post {
                    if(current())showHits(destinations,hits,appendAdvice=destinations.isNotEmpty())
                }
            }
        }
        val update = Runnable { render() }
        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                revision++
                searchJob?.cancel(true)
                if (body.childCount != 0) body.removeAllViews()
                pending.removeCallbacks(update)
                pending.postDelayed(update, 160)
            }
            override fun afterTextChanged(s: Editable?) = Unit
        }
        body.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                worker = Executors.newSingleThreadExecutor { r -> Thread(r, "mcrf-help-search").apply { isDaemon = true } }
                query.addTextChangedListener(watcher)
                render()
            }
            override fun onViewDetachedFromWindow(v: View) {
                revision++
                searchJob?.cancel(true)
                worker?.shutdownNow()
                searchJob = null
                worker = null
                pending.removeCallbacksAndMessages(null)
                query.removeTextChangedListener(watcher)
            }
        })
        body
    }

    private fun tools(activity: MainActivity, close: () -> Unit) = with(activity) {
        val buttons = LinearLayout(this).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            orientation = LinearLayout.HORIZONTAL
        }
        fun addTool(id: String, title: String, glyph: String, open: () -> Unit) {
            buttons.addView(iconButton(glyph, title, 24).apply {
                tag = id
                tooltipText = title
                setOnClickListener {
                    close()
                    open()
                }
            }, LinearLayout.LayoutParams(dp(48), dp(48)).apply {
                if (buttons.childCount > 0) marginStart = dp(4)
            })
        }
        addTool(RESOURCE_MONITOR_TAG, "Монитор нагрузки и расход батареи", "monitor") {
            resourceMonitor.openShortcut()
        }
        addTool("help-history", "История изменений", "history") {
            LogsPage(activity).showLocalDiagnostics("history")
        }
        addTool("help-quotas", "Контроль расхода трафика", "sim-card") {
            AdaptivePolicyUi.show(activity)
        }
        addTool("help-diagnostics", "Диагностика", "diagnostic-test") {
            ConnectionDiagnosticsUi.show(activity)
        }
        addTool("help-traffic-capture", "Запись трафика", "traffic-record") {
            activity.openTrafficCapture(fromAssistant = true)
        }
        HorizontalScrollView(this).apply {
            tag = "help-tools"
            isFillViewport = true
            isHorizontalScrollBarEnabled = false
            addView(buttons, FrameLayout.LayoutParams(-2, -2))
        }
    }

    fun show(activity: MainActivity, initialQuery: String = "") = with(activity) {
        lateinit var dialog: android.app.AlertDialog
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(12))
        }
        fun disclosure(title: String, tagValue: String, content: View): LinearLayout {
            val chevron = ImageView(this).apply {
                setImageDrawable(Loft.Icon("arrow", Loft.MUTED, resources.displayMetrics.density))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            return LinearLayout(this).apply {
                tag = tagValue
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(48)
                isFocusable = true
                background = Loft.foldHeaderBackground(this@with)
                setPaddingRelative(dp(12), 0, dp(12), 0)
                addView(text(title, 14, Loft.INK), LinearLayout.LayoutParams(0, -2, 1f))
                addView(chevron, LinearLayout.LayoutParams(dp(18), dp(18)))
                fun showState() {
                    val expanded = content.visibility == View.VISIBLE
                    chevron.rotation = if (expanded) -90f else 90f
                    val state = if (expanded) "Развёрнуто" else "Свёрнуто"
                    if (Build.VERSION.SDK_INT >= 30) stateDescription = state
                    else contentDescription = title + ". " + state
                }
                setOnClickListener {
                    content.visibility = if (content.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                    showState()
                    dialog.window?.let { window ->
                        if (window.attributes.height > 0) window.setLayout(window.attributes.width, ViewGroup.LayoutParams.WRAP_CONTENT)
                    }
                }
                showState()
            }
        }
        val query = editor("Что найти?").apply {
            tag = "help-query"
            setSingleLine(true)
            gravity = Gravity.CENTER_VERTICAL
            filters = arrayOf(InputFilter.LengthFilter(256))
            setText(initialQuery)
        }
        val nodes = SettingsUiNodes(this)
        body.addView(nodes.actionRow(
            "Guard",
            "Сеть, IP и настройки маршрутизации",
            "shield",
            "Открыть Guard",
        ) {
            GuardUi.show(this@with) {
                dialog.dismiss()
                ConnectionDiagnosticsUi.show(this@with)
            }
        }.apply { tag = "help-guard" }, space(0, 8))
        body.addView(searchField(this, query), space(0, 8))
        val scrollBody = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scrollBody.addView(results(this, query, includeDestinations = true) { dialog.dismiss() })
        val frequent = RoutingProblemsUi.content(this) { dialog.dismiss() }
        scrollBody.addView(disclosure("Частые проблемы", "help-frequent-toggle", frequent), space(2, 0))
        scrollBody.addView(frequent)
        val problemList = object : ScrollView(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val limit = (resources.displayMetrics.heightPixels * .55f).toInt()
                val available = if (View.MeasureSpec.getMode(heightMeasureSpec) == View.MeasureSpec.UNSPECIFIED) limit
                    else minOf(limit, View.MeasureSpec.getSize(heightMeasureSpec))
                super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(available, View.MeasureSpec.AT_MOST))
            }
        }
        problemList.isVerticalScrollBarEnabled = false
        problemList.addView(scrollBody)
        body.addView(problemList, LinearLayout.LayoutParams(-1, -2, 1f))
        body.addView(tools(this) { dialog.dismiss() }, space(8, 0))
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(dp(20), dp(6), dp(8), 0)
            addView(text("Помощник", 21, Loft.INK).apply {
                isAccessibilityHeading = true
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(iconButton("close", "Закрыть помощник").apply {
                setOnClickListener { dialog.dismiss() }
            }, LinearLayout.LayoutParams(dp(48), dp(48)))
        }
        dialog = ThemedDialogBuilder(this).setCustomTitle(header).setView(body).create()
        dialog.show()
    }
}
