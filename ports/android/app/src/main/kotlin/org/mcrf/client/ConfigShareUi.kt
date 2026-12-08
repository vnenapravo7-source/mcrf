package org.mcrf.client

import android.app.AlertDialog
import android.content.ClipboardManager
import android.content.res.ColorStateList
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView

internal object ConfigShareUi {
    const val MAX_EDIT_CHARS = 4 * 1024
    private const val KEY_TITLE = "Ключ MCRF"

    fun isTransferLink(value: String?): Boolean =
        ConfigShare.isShareLink(value) || BackupRestoreLink.isRestoreLink(value)

    fun hasTransferPrefix(value: CharSequence, start: Int, end: Int): Boolean {
        var first = start
        while (first < end && value[first].isWhitespace()) first++
        fun matches(prefix: String) = end - first >= prefix.length &&
            prefix.indices.all { prefix[it].equals(value[first + it], ignoreCase = true) }
        return matches(ConfigShare.LINK_PREFIX) || matches(BackupRestoreLink.LINK_PREFIX)
    }

    fun open(activity: MainActivity) = with(activity) {
        val body = EditorLayout.body(this)
        val dialog = ThemedDialogBuilder(this).setTitle("Share")
            .setView(CompactUi.scroll(this, body)).setNegativeButton("Закрыть", null).create()
        fun item(title: String, id: String, action: () -> Unit) =
            body.addView(button(title, false).apply {
                tag = id
                minimumHeight = dp(48)
                setOnClickListener { dialog.dismiss(); action() }
            }, space(0, 8))
        item("Выбрать, что передать", "config-share-send") { chooseScopes(this) }
        item("Получить по локальной сети", "config-share-receive-lan") { TvPairingUi.receiveConfig(this) }
        if (!TvUi.enabled(this)) item("Сканировать QR-код", "config-share-scan") { scanServerQr() }
        item("Получить по ключу", "config-share-receive-key") { input(this) }
        dialog.show()
    }

    private fun check(activity: MainActivity, caption: String, id: String) = CheckBox(activity).apply {
        text = caption
        tag = id
        setTextColor(ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(Loft.MUTED, Loft.INK)))
        buttonTintList = ColorStateList.valueOf(Loft.ACCENT)
        minimumHeight = activity.dp(48)
        setPaddingRelative(activity.dp(4), activity.dp(4), activity.dp(4), activity.dp(4))
    }

    private fun chooseScopes(activity: MainActivity) = with(activity) {
        val body = EditorLayout.body(this)
        val selections = ConfigShare.Scope.entries.associateWith { scope ->
            check(this, scope.title, "config-share-scope-${scope.name.lowercase()}").also {
                body.addView(it, LinearLayout.LayoutParams(-1, -2))
            }
        }
        val combined = setOf(ConfigShare.Scope.NETWORK, ConfigShare.Scope.ROUTING, ConfigShare.Scope.APPEARANCE)
        val dialog = ThemedDialogBuilder(this).setTitle("Что передать?")
            .setView(CompactUi.scroll(this, body))
            .setNegativeButton("Отмена", null).setPositiveButton("Далее", null).show()
        val next = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        fun update() { next.isEnabled = selections.values.any { it.isChecked } }
        selections.forEach { (scope, box) ->
            box.setOnCheckedChangeListener { _, selected ->
                if (scope == ConfigShare.Scope.ALL_SETTINGS) combined.forEach { part ->
                    selections.getValue(part).apply { if (selected) isChecked = false; isEnabled = !selected }
                }
                update()
            }
        }
        next.setOnClickListener {
            val scopes = selections.filterValues { it.isChecked }.keys
            dialog.dismiss()
            chooseMethod(this, scopes)
        }
        update()
    }

    fun chooseServers(activity: MainActivity, initialId: String? = null, subscriptionId: String? = null): Unit = with(activity) {
        val subscription = catalogue.subscriptions().firstOrNull { it.optString("id") == subscriptionId }
        if (subscriptionId != null && subscription == null) {
            alert("Share", "Подписка уже удалена.")
            return
        }
        val allowed = subscription?.getJSONArray("servers")?.let { links ->
            (0 until links.length()).flatMap { ServerImport.read(links.getString(it)) }.mapTo(hashSetOf()) { it.id }
        }
        val entries = catalogue.shareableServers().filter { allowed == null || it.id in allowed }
        if (entries.isEmpty()) {
            alert("Share", "Нет серверов, которыми можно поделиться.")
            return
        }
        val labels = entries.map { "${it.name} · ${it.protocol.uppercase(java.util.Locale.ROOT)}" }.toTypedArray()
        val selected = BooleanArray(entries.size) { entries[it].id == initialId }
        val dialog = ThemedDialogBuilder(this).setTitle("Выбрать серверы")
            .setMultiChoiceItems(labels, selected) { window, index, checked ->
                selected[index] = checked
                (window as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = selected.any { it }
            }.setNegativeButton("Отмена", null).setPositiveButton("Далее", null).show()
        dialog.listView.tag = "config-share-server-list"
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).apply {
            isEnabled = selected.any { it }
            setOnClickListener {
                val ids = entries.indices.filter { selected[it] }.mapTo(linkedSetOf()) { entries[it].id }
                dialog.dismiss()
                chooseMethod(this@with, setOf(ConfigShare.Scope.SERVERS), serverIds = ids)
            }
        }
    }

    fun chooseMethod(
        activity: MainActivity,
        scopes: Set<ConfigShare.Scope>,
        serverIds: Set<String>? = null,
        subscriptionId: String? = null
    ) = with(activity) {
        val body = EditorLayout.body(this)
        body.addView(text("Конфигурация может содержать данные доступа. Передавайте её только тем, кому доверяете.", 14, Loft.MUTED), space(0, 12))
        val dialog = ThemedDialogBuilder(this).setTitle("Как передать?")
            .setView(CompactUi.scroll(this, body)).setNegativeButton("Отмена", null).create()
        fun item(title: String, id: String, action: (String) -> Unit) =
            body.addView(button(title, false).apply {
                tag = id
                minimumHeight = dp(48)
                setOnClickListener {
                    if (working()) return@setOnClickListener
                    dialog.dismiss()
                    var payload: String? = null
                    withProgress(this@with, "Share", "Готовим конфигурацию…", MainActivity.Operation {
                        payload = ConfigShare.export(applicationContext, scopes, serverIds, subscriptionId)
                        ""
                    }) { payload?.let(action) }
                }
            }, space(0, 8))
        item("По локальной сети", "config-share-method-lan") { TvPairingUi.sendConfig(this, it) }
        item("QR-код", "config-share-method-qr") { ConfigShareQrUi.show(this, it) }
        item("Копировать ключ", "config-share-method-key") { copyKey(this, it) }
        dialog.show()
    }

    fun input(activity: MainActivity, backupOnly: Boolean = false) = with(activity) {
        val formatHint = if (backupOnly) "Вставьте ключ восстановления MCRF." else "Вставьте ключ Share или восстановления MCRF."
        lateinit var paste: () -> Unit
        val field = object : EditText(this) {
            override fun onTextContextMenuItem(id: Int): Boolean = when (id) {
                android.R.id.paste, android.R.id.pasteAsPlainText -> { paste(); true }
                else -> super.onTextContextMenuItem(id)
            }
        }.apply {
            tag = "config-share-key-input"
            hint = if (backupOnly) "mcrf://restore?key=…" else "mcrf://share?key=…"
            isSaveEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            if (android.os.Build.VERSION.SDK_INT >= 30) importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setTextColor(Loft.INK)
            setHintTextColor(Loft.MUTED)
            textSize = 14f
            gravity = Gravity.TOP or Gravity.START
            minLines = 2
            maxLines = 4
            minimumHeight = dp(48)
            setPaddingRelative(dp(12), dp(10), dp(12), dp(10))
            background = Loft.fieldBackground(activity)
            filters = arrayOf(InputFilter { source, start, end, dest, dstart, dend ->
                if (end - start > MAX_EDIT_CHARS - (dest.length - (dend - dstart))) {
                    error = "Длинный ключ вставьте кнопкой «Из буфера обмена»."
                    dest.subSequence(dstart, dend)
                } else null
            })
        }
        val pasteButton = button("Из буфера обмена", true).apply { tag = "config-share-key-paste" }
        val body = EditorLayout.body(this).apply {
            isFocusableInTouchMode = true
            addView(pasteButton, space(0, 12))
            addView(field, space(0, 0))
        }
        val dialog = ThemedDialogBuilder(this).setTitle(if (backupOnly) "Вставить ключ бэкапа" else "Вставить ключ MCRF")
            .setView(CompactUi.scroll(this, body)).setNegativeButton("Отмена", null).setPositiveButton("Проверить", null).create()
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dialog.setOnDismissListener { field.text.clear() }
        dialog.show()
        body.requestFocus()
        fun submit(link: String) {
            if (!dialog.isShowing) return
            val accepted = if (backupOnly) BackupRestoreLink.isRestoreLink(link) else isTransferLink(link)
            if (!accepted) { field.error = formatHint; return }
            dialog.dismiss()
            importDialog(link)
        }
        paste = paste@{
            if (working()) return@paste
            withClipboardText(this, transferOnly = true, onText = ::submit)
        }
        pasteButton.setOnClickListener { paste() }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (working()) return@setOnClickListener
            submit(field.text.toString().trim())
        }
    }

    fun accept(activity: MainActivity, link: String) = with(activity) {
        if (working()) return
        var preview: ChangePreview? = null
        withProgress(this, "Share", "Проверяем конфигурацию…", MainActivity.Operation {
            preview = ConfigShare.prepareImport(applicationContext, link)
            ""
        }) prepared@{
            val change = preview ?: return@prepared
            if (!change.hasChanges) {
                toast("Эти данные уже есть в MCRF.")
                return@prepared
            }
            ChangePreviewUi.show(this, "Принять конфигурацию Share?", change,
                "После подтверждения MCRF остановит активное подключение и замеры серверов.") {
                applyConfirmed(this, "Share", change, MainActivity.Operation {
                    ConfigShare.applyImport(applicationContext, change)
                    "Конфигурация принята."
                }) { recreate() }
            }
        }
    }

    fun copyKey(activity: MainActivity, link: String) {
        withProgress(activity, KEY_TITLE, "Копируем ключ…", MainActivity.Operation {
            require(link.length <= ConfigShare.MAX_LINK_CHARS) { "Ключ MCRF слишком длинный для буфера обмена." }
            try {
                checkNotNull(activity.getSystemService(ClipboardManager::class.java))
                    .setPrimaryClip(AndroidDeployClipboard.sensitive(link, KEY_TITLE))
            } catch (_: RuntimeException) {
                throw IllegalArgumentException("Не удалось скопировать ключ. Попробуйте ещё раз или передайте конфигурацию по локальной сети.")
            }
            "Ключ скопирован"
        }) {}
    }

    fun withClipboardText(activity: MainActivity, transferOnly: Boolean = false, onText: (String) -> Unit) {
        var clipboardText = ""
        val title = if (transferOnly) KEY_TITLE else "Импорт"
        val status = if (transferOnly) "Читаем ключ из буфера обмена…" else "Читаем буфер обмена…"
        withProgress(activity, title, status, MainActivity.Operation {
            val value = try {
                val clip = activity.getSystemService(ClipboardManager::class.java)?.primaryClip
                val item = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)
                if (transferOnly) item?.text else item?.coerceToText(activity)
            } catch (_: Exception) {
                throw IllegalArgumentException("Не удалось прочитать буфер обмена.")
            }
            if (transferOnly) {
                require(value != null && value.isNotEmpty()) { "В буфере обмена нет ключа MCRF." }
            }
            if (value != null && value.length > ConfigShare.MAX_LINK_CHARS + 32) {
                require(!transferOnly && !hasTransferPrefix(value, 0, value.length)) { "Ключ MCRF слишком длинный." }
            }
            clipboardText = value?.toString().orEmpty()
            if (transferOnly) clipboardText = clipboardText.trim()
            ""
        }) { onText(clipboardText) }
    }

    fun applyConfirmed(activity: MainActivity, title: String, preview: ChangePreview,
                       operation: MainActivity.Operation, onSuccess: () -> Unit) {
        if (activity.working() || activity.isFinishing || activity.isDestroyed) return
        val status = progressLabel(activity, "Готовим импорт…")
        val dialog = progressDialog(activity, title, status)
        activity.runAfterSuccess(MainActivity.Operation {
            val context = activity.applicationContext
            synchronized(ProfileStore.storageLock) { preview.checkCurrent(ProfileStore.historySnapshot(context)) }
            status.post { status.text = "Завершаем активное соединение и замеры…" }
            ConfigShareImportRuntime.stopAndAwait(context, activity::probing)
            status.post { status.text = "Применяем конфигурацию…" }
            operation.run()
        }, false, Runnable { dialog.dismiss(); onSuccess() }, Runnable { dialog.dismiss() })
    }

    fun withProgress(activity: MainActivity, title: String, message: String,
                     operation: MainActivity.Operation, onSuccess: () -> Unit) {
        if (activity.working() || activity.isFinishing || activity.isDestroyed) return
        val dialog = progressDialog(activity, title, progressLabel(activity, message))
        activity.runAfterSuccess(operation, false, Runnable { dialog.dismiss(); onSuccess() }, Runnable { dialog.dismiss() })
    }

    fun progressLabel(activity: MainActivity, message: String): TextView =
        activity.text(message, 14, Loft.INK).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }

    fun progressBar(activity: MainActivity): ProgressBar =
        ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            indeterminateTintList = ColorStateList.valueOf(Loft.ACCENT)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

    private fun progressDialog(activity: MainActivity, title: String, status: TextView): AlertDialog {
        val body = EditorLayout.body(activity).apply {
            addView(status, activity.space(0, 8))
            addView(progressBar(activity), activity.space(0, 0))
        }
        return ThemedDialogBuilder(activity).setTitle(title).setView(CompactUi.scroll(activity, body))
            .setCancelable(false).create().apply {
                window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                show()
            }
    }
}
