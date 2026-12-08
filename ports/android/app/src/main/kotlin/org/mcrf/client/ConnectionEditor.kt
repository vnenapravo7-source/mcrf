package org.mcrf.client

import android.app.AlertDialog
import android.text.InputType
import android.text.TextWatcher
import android.text.Editable
import android.os.Handler
import android.os.Looper
import android.text.method.PasswordTransformationMethod
import android.view.View
import android.widget.*
import org.json.JSONObject

class ConnectionEditor @JvmOverloads constructor(
    private val activity: MainActivity,
    private val entry: ServerImport.Server,
    private val creating: Boolean = false
) {
    private val form = EditorLayout.body(activity).apply {tag="connection-editor-form";setPadding(activity.dp(16),activity.dp(8),activity.dp(16),activity.dp(16))}
    private var fields = ServerEditorLayout.section(activity,form,"Сервер")
    private val options = ConnectionEdits.snapshot(entry)
    private val name = input(entry.name)
    private val readers = mutableListOf<() -> Unit>()
    private var teamsSelected=false
    private val vkOnlyViews=mutableListOf<View>()
    private val teamsModeUpdates=mutableListOf<()->Unit>()
    private fun updateTeamsViews() { vkOnlyViews.forEach { it.visibility=if(teamsSelected)View.GONE else View.VISIBLE };teamsModeUpdates.forEach {it()} }

    private val handler = Handler(Looper.getMainLooper())
    private val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val revision = java.util.concurrent.atomic.AtomicLong()
    private val pendingWrites = java.util.concurrent.atomic.AtomicInteger()
    private val status = activity.text(
        if (creating) "" else "Изменения сохраняются автоматически после проверки. Применятся при следующем подключении.",
        12, Loft.MUTED
    ).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
    private var watching = false
    private var dirty = false
    private var closeAfterSave=false
    private var editorDialog:AlertDialog?=null
    private val errorBanner=activity.text("",14,Loft.INK).apply {
        tag="connection-editor-error"
        visibility=View.GONE
        accessibilityLiveRegion=View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE
        background=activity.flat(Loft.dialogSurface(),12,Loft.ERROR)
        setPaddingRelative(activity.dp(12),activity.dp(9),activity.dp(12),activity.dp(9))
    }
    private val hideError=Runnable {errorBanner.visibility=View.GONE}
    private var routingPopup:PopupWindow?=null
    private var onCommitted: Runnable? = null
    private var captchaControl: View? = null
    private var csqttGeneration:CarrierOption?=null
    private var csqttReset=false
    private var csqttEpoch=entry.carrier?.optString(CsqttGenerations.EPOCH).orEmpty()
    private var csqttRedetectPending=false
    private var switchToAnonymousVk=false
    @Volatile private var lastSaved = options.toString()
    @Volatile private var lastCommitted = ConnectionEdits.snapshot(entry).toString()
    private val saveLater = Runnable { save() }
    private fun editorBody(scroll:ScrollView=ScrollView(activity).apply {addView(form)})=FrameLayout(activity).apply {
        addView(scroll,FrameLayout.LayoutParams(-1,-2))
        addView(errorBanner,FrameLayout.LayoutParams(-1,-2,android.view.Gravity.TOP).apply {
            setMargins(activity.dp(12),activity.dp(4),activity.dp(12),0)
        })
    }
    private fun showError(message:String) {
        if(!errorBanner.isAttachedToWindow)return
        status.text=""
        handler.removeCallbacks(hideError)
        errorBanner.text=message
        errorBanner.visibility=View.VISIBLE
        handler.postDelayed(hideError,5_000)
    }
    private fun input(value: String, secret: Boolean = false) = activity.editor("").apply {
        setSingleLine(true); setText(value)
        isSaveEnabled=false
        if (secret) { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD; transformationMethod = PasswordTransformationMethod.getInstance() }
        typeface=android.graphics.Typeface.create("sans-serif",android.graphics.Typeface.NORMAL)
    }
    private fun field(label: String, control: View, explanation: String, parent: LinearLayout = fields, wrapLabel: Boolean = false) {
        if(control is CarrierOption){control.describe(label,explanation,wrap=true);parent.addView(control,activity.space(0,8));return}
        ServerEditorLayout.field(activity,parent,label,control,explanation)
    }
    private fun picker(labels:Array<String>,selected:Int,help:String)=CarrierOption(activity,labels.map {CarrierOption.Value(it,optionHelp(it,help))},selected,::changed)
    private fun optionHelp(label:String,fallback:String):String=when {
        label.contains("Ручн",true)->"Используются звонки, указанные в полях этого сервера."
        label.contains("Auto JS",true)||label.contains("Авто VK",true)->"Звонки создаются через авторизованный аккаунт VK. Нужен соответствующий режим и токен."
        label.contains("legacy",true)||label.contains("Капча",true)->"Совместимый способ получения TURN-данных. VK может запросить проверку капчи."
        label.contains("UDP",true)->"Транспорт UDP. Обычно даёт меньшую задержку; сеть должна пропускать UDP до TURN."
        label.contains("TCP",true)->"Транспорт TCP для сетей с ограничениями UDP. Меняет только участок до TURN."
        label.contains("Аудио",true)->"Маскировка трафика под аудиопоток звонка. Должна поддерживаться сервером."
        label.contains("Видео",true)->"Маскировка трафика под видеопоток звонка. Должна поддерживаться сервером."
        else->"$label. $fallback"
    }
    private fun carrierAddress(node:JSONObject) {
        val panel=ServerEditorLayout.section(activity,form,"Адрес и доступ",true).apply {tag="carrier-address-fields"}
        (panel.parent as? LinearLayout)?.getChildAt(0)?.tag="carrier-address"
        scalar(node,"server","Адрес сервера","Домен или IP без схемы и порта.",parent=panel)
        if(node.optString("type")=="qwdtt")scalar(node,"server_port","Порт WG / DTLS","Используется в режиме WG. Для RAW действует поле «Порт RAW».",parent=panel)
        else scalar(node,"server_port","Порт","Порт подключения на сервере.",parent=panel)
        val password=input(node.optString("password"),true)
        field("Пароль",password,"Пароль подключения. Пробелы сохраняются.",panel)
        readers.add {node.put("password",password.text.toString())}
    }
    private fun calls(node:JSONObject):VkCallSlots {
        val old=node.optJSONArray("hashes")?:org.json.JSONArray()
        val parent=fields;val start=parent.childCount
        return VkCallSlots(activity,(0 until old.length()).map {old.getString(it)},Int.MAX_VALUE,::changed).also {control->
            field("VK-звонки",control,"По одной ссылке или хешу в поле. Несколько звонков можно вставить сразу в первое поле.")
            readers.add {node.put("hashes",org.json.JSONArray(control.values))}
            fields.addView(VkManualCallsUi.generator(activity,VkRelayAccount(AndroidDeployStore(activity)),{form.isAttachedToWindow}){control.append(it)},activity.space(0,8))
            vkOnlyViews.addAll((start until parent.childCount).map(parent::getChildAt));updateTeamsViews()
            fields=ServerEditorLayout.section(activity,form,"Параметры подключения",true)
        }
    }
    private fun switch(parent: LinearLayout, title: String, explanation: String, checked: Boolean) = Switch(activity).apply {
        text = title; activity.tune(this); isChecked = checked;minimumHeight=activity.dp(48)
        parent.addView(this,LinearLayout.LayoutParams(-1,-2)); parent.addView(activity.text(explanation, 11, Loft.MUTED), activity.space(0, 8))
    }
    init {
        field("Название", name, if (creating) "Название подключения в списке серверов." else "Название только в MCRF. Локальные правки не меняют исходную подписку.")
        if (!creating) {
            val modes=ServerRoutingMode.choices(entry)
            val keys=modes.keys.toList()
            var choice=ServerRoutingMode.initial(activity,entry)
            val control=activity.button(modes.getValue(choice),false).apply {
                tag="server-routing-rules";isAllCaps=false;textSize=13f
                gravity=android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
                setSingleLine(false);maxLines=3;ellipsize=null;minimumHeight=activity.dp(48)
                setCompoundDrawablesRelative(null,null,activity.icon("down",Loft.MUTED).apply {setBounds(0,0,activity.dp(14),activity.dp(14))},null)
                compoundDrawablePadding=activity.dp(8)
            }
            control.setOnClickListener {
                routingPopup?.dismiss()
                routingPopup=DropdownPopup.show(activity,control,null,modes.values.map {DropdownPopup.Item(it)},keys.indexOf(choice),attachedToField=true){index->
                    choice=keys[index];control.text=modes.getValue(choice);control.contentDescription="Правила маршрутизации: ${control.text}"
                    changed()
                }
            }
            control.contentDescription="Правила маршрутизации: ${control.text}"
            field("Правила маршрутизации",control,"Применится при следующем подключении.")
            readers.add {options.put(ServerRoutingMode.KEY,choice)}
        }
        if (!creating && entry.outbound != null && ClientPrimarySelection.selected(activity) == "singbox") {
            val familyKey = ConnectionAddressFamily.key(entry.id)
            switch(ServerEditorLayout.section(activity,form,"Совместимость",true), "Совместимость IPv4 для этого сервера",
                "Если IPv6 этого подключения не работает: разрешать имена только в IPv4. IPv6-защита TUN остаётся; остальные серверы, ссылка и подписка не меняются. Применится при следующем подключении.",
                activity.prefs.getBoolean(familyKey, false)).apply {
                setOnCheckedChangeListener { _, enabled -> activity.prefs.edit().putBoolean(familyKey, enabled).apply() }
            }
        }
        when {
            entry.outbound != null -> ordinary(JSONObject(entry.outbound.toString()))
            entry.endpoint != null -> endpoint(JSONObject(entry.endpoint.toString()))
            entry.carrier != null -> carrier(JSONObject(entry.carrier.toString()))
            entry.configuration != null -> json("Конфигурация sing-box", JSONObject(entry.configuration.toString()), "configuration")
            else -> form.addView(activity.text("Этот движок ещё переносится. Исходную ссылку можно скопировать из меню сервера.", 13, Loft.MUTED))
        }
        if (creating) status.visibility = View.GONE
        form.addView(status, activity.space(0, 12))
    }
    private fun ordinary(node: JSONObject) {
        fields=ServerEditorLayout.section(activity,form,"Подключение")
        val host = input(entry.host); val port = activity.number(entry.port).apply { if (creating) setText("") }
        field("Адрес сервера", host, "Домен или IP без https://, пути и номера порта.")
        field("Порт", port, "Порт подключения, указанный провайдером. От 1 до 65535.")
        readers.add { node.put("server", host.text.toString().trim()).put("server_port", readPort(port)); options.put("outbound", node) }
        val type = node.optString("type")
        if (type == "naive") {
            val settings = node.optJSONObject("udp_over_tcp")
            val enabled = settings?.optBoolean("enabled") ?: node.optBoolean("udp_over_tcp")
            val udpOverTcp = switch(fields, "UDP over TCP", "Передаёт UDP через Naive. Сервер должен поддерживать UDP over TCP. Это нужно, например, для Mosh.", enabled)
            readers.add {
                if (settings != null) settings.put("enabled", udpOverTcp.isChecked)
                else if (udpOverTcp.isChecked || node.has("udp_over_tcp")) node.put("udp_over_tcp", udpOverTcp.isChecked)
            }
        }
        val credentials = when (type) {
            "vless", "vmess" -> listOf("uuid" to "UUID")
            "tuic" -> if (creating) listOf("uuid" to "UUID", "password" to "Пароль") else listOf("password" to "Пароль подключения")
            "socks", "http", "ssh", "naive" -> listOf((if (type == "ssh") "user" else "username") to "Логин", "password" to "Пароль")
            else -> if (node.has("password")) listOf("password" to "Пароль подключения") else emptyList()
        }
        if(credentials.isNotEmpty())fields=ServerEditorLayout.section(activity,form,"Доступ")
        credentials.forEach { (key, label) ->
            val control = input(node.optString(key), key == "password")
            field(label, control, if (key == "uuid") "Идентификатор доступа из конфигурации сервера. Не меняй на случайный UUID." else "Данные доступа сервера. Сохраняются в зашифрованном каталоге.")
            readers.add { node.put(key, control.text.toString()) }
        }
        if (node.has("method")) scalar(node, "method", "Шифр Shadowsocks", "Точный шифр из конфигурации сервера. Произвольная замена нарушит соединение.")
        if (node.has("flow")) scalar(node, "flow", "Режим VLESS", "Например xtls-rprx-vision. Vision нельзя сочетать с MUX; пусто — без специального режима.")
        node.optJSONObject("tls")?.let { tls ->
            fields=ServerEditorLayout.section(activity,form,"Защита TLS",!creating)
            if (creating && ManualConnection.optionalTls(type)) {
                val enabled = switch(fields, "Использовать TLS", "Включи, если сервер принимает TLS.", tls.optBoolean("enabled"))
                readers.add { tls.put("enabled", enabled.isChecked) }
            }
            val sni = input(tls.optString("server_name", entry.host))
            field("Домен TLS / SNI", sni, "Имя для TLS-соединения и проверки сертификата. Должно подходить серверу.")
            readers.add { tls.put("server_name", sni.text.toString().trim()) }
            if (type != "naive") tls.optJSONObject("utls")?.let { scalar(it, "fingerprint", "Отпечаток uTLS", "Имитирует TLS-рукопожатие выбранного клиента, например chrome или firefox. Поддержку проверяет установленное ядро.") }
            tls.optJSONObject("reality")?.let { reality ->
                val publicKey = input(reality.optString("public_key")); val shortId = input(reality.optString("short_id"))
                field("Публичный ключ REALITY", publicKey, "Публичный ключ сервера из ссылки. Это не приватный ключ.")
                field("Short ID", shortId, "Короткий идентификатор REALITY; должен совпадать с разрешённым на сервере.")
                readers.add { reality.put("public_key", publicKey.text.toString().trim()).put("short_id", shortId.text.toString().trim()) }
            }
        }
        node.optJSONObject("transport")?.let { transport ->
            fields=ServerEditorLayout.section(activity,form,"Транспорт",true)
            val key = if (transport.optString("type") == "grpc") "service_name" else "path"
            val value = input(transport.optString(key))
            field(if (key == "service_name") "Имя gRPC" else "Путь транспорта", value, "Значение должно совпадать с сервером. Меняет транспорт, а не список маршрутов.")
            readers.add { transport.put(key, value.text.toString()) }
        }
        advanced(node)
    }
    private fun advanced(node: JSONObject) {
        val panel=ServerEditorLayout.section(activity,form,"Расширенные настройки",true)
        val supported = node.optString("type") in setOf("vless", "vmess", "trojan", "shadowsocks") && node.optString("flow").isEmpty()
        if (supported) {
            val old = node.optJSONObject("multiplex") ?: JSONObject()
            val mux = switch(panel, "MUX · объединять соединения", "Несколько потоков идут по общему соединению. Сервер тоже должен поддерживать MUX; это не всегда быстрее.", old.optBoolean("enabled"))
            val muxFields = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; visibility = if (mux.isChecked) View.VISIBLE else View.GONE }; panel.addView(muxFields)
            mux.setOnCheckedChangeListener { _, enabled -> muxFields.visibility = if (enabled) View.VISIBLE else View.GONE }
            val protocols = arrayOf("h2mux", "smux", "yamux"); val protocol = activity.picker(protocols, protocols.indexOf(old.optString("protocol", "h2mux")))
            muxFields.addView(activity.field("Протокол MUX", protocol)); muxFields.addView(activity.text("Выбери вариант, поддерживаемый сервером. h2mux — стандартный вариант ядра.", 11, Loft.MUTED), activity.space(0, 12))
            val policy = activity.picker(arrayOf("Ограничивать соединения", "Ограничивать потоки"), if (old.optInt("max_streams") > 0) 1 else 0)
            muxFields.addView(activity.field("Режим ограничения", policy))
            val count = activity.number(old.optInt("max_connections", 4).coerceAtLeast(1)); val minimum = activity.number(old.optInt("min_streams", 4).coerceAtLeast(1)); val maximum = activity.number(old.optInt("max_streams", 8).coerceAtLeast(1))
            val connections = activity.field("Соединений · 1–64", count); val streams = activity.field("Минимум потоков · 1–256", minimum); val limit = activity.field("Потоков на соединение · 1–256", maximum)
            muxFields.addView(connections); muxFields.addView(streams); muxFields.addView(limit)
            fun showPolicy() { connections.visibility = if (policy.selectedItemPosition == 0) View.VISIBLE else View.GONE; streams.visibility = connections.visibility; limit.visibility = if (connections.visibility == View.GONE) View.VISIBLE else View.GONE }
            policy.onItemSelectedListener = activity.selectedListener { showPolicy() }; showPolicy()
            muxFields.addView(activity.text("Первый режим задаёт число соединений и порог открытия нового. Второй ограничивает потоки на одно соединение. Эти ограничения не смешиваются.", 11, Loft.MUTED), activity.space(0, 12))
            val padding = switch(muxFields, "Дополнять MUX-пакеты", "Добавляет служебные данные к пакетам. Нужно совместимое ядро сервера; расход трафика увеличится.", old.optBoolean("padding"))
            readers.add {
                node.put("multiplex", JSONObject(old.toString()).put("enabled", mux.isChecked).apply {
                    if (mux.isChecked) { put("protocol", protocols[protocol.selectedItemPosition]).put("padding", padding.isChecked)
                        listOf("max_connections", "min_streams", "max_streams").forEach(::remove)
                        if (policy.selectedItemPosition == 0) put("max_connections", count.text.toString().toInt()).put("min_streams", minimum.text.toString().toInt()) else put("max_streams", maximum.text.toString().toInt()) }
                })
            }
        } else panel.addView(activity.text("MUX недоступен для этого протокола или режима Vision.", 11, Loft.MUTED), activity.space(0, 12))
        val tls = node.optJSONObject("tls")
        if (tls != null && node.optString("type") !in setOf("hysteria", "hysteria2", "tuic")) {
            val fragment = activity.picker(arrayOf("Как в исходной ссылке", "Выключена", "Разбивать TLS-записи", "Разбивать TCP-пакеты"), 0)
            panel.addView(activity.field("Фрагментация TLS", fragment)); panel.addView(activity.text("Меняет разбиение начального TLS-рукопожатия. Для TCP/TLS, не QUIC. Разбиение записей обычно менее затратное; TCP-вариант может повысить задержку.", 11, Loft.MUTED), activity.space(0, 12))
            val delay = activity.number(500); val delayField = activity.field("Пауза TCP-фрагментов, мс", delay); delayField.visibility = View.GONE; panel.addView(delayField)
            panel.addView(activity.text("Пауза используется, когда ядро не определило её автоматически. На Android при TCP-фрагментации действует заданное значение. От 10 до 5000 мс.", 11, Loft.MUTED), activity.space(0, 12))
            fragment.onItemSelectedListener = activity.selectedListener { i -> delayField.visibility = if (i == 3) View.VISIBLE else View.GONE }
            val insecure = switch(panel, "Не проверять TLS-сертификат", "Разрешает неподтверждённый сертификат сервера. Оставь выключенным, если провайдер не требует этого.", tls.optBoolean("insecure"))
            readers.add { tls.put("insecure", insecure.isChecked); when (fragment.selectedItemPosition) {
                1 -> { tls.put("fragment", false).put("record_fragment", false); tls.remove("fragment_fallback_delay") }
                2 -> { tls.put("fragment", false).put("record_fragment", true); tls.remove("fragment_fallback_delay") }
                3 -> { val ms = delay.text.toString().toInt(); require(ms in 10..5000) { "Пауза фрагментов должна быть 10–5000 мс." }; tls.put("fragment", true).put("record_fragment", false).put("fragment_fallback_delay", "${ms}ms") }
            } }
        }
        val timeout = input(node.optString("connect_timeout"))
        panel.addView(activity.field("Таймаут соединения", timeout)); panel.addView(activity.text("Сколько ждать подключения: например 10s или 1m. Пусто — настройка ядра; не влияет на интервал замеров.", 11, Loft.MUTED), activity.space(0, 12))
        val fastOpen = switch(panel, "TCP Fast Open", "Позволяет начать передачу раньше при повторном TCP-подключении. Нужна поддержка сети и сервера.", node.optBoolean("tcp_fast_open"))
        readers.add { val value = timeout.text.toString().trim(); require(value.isEmpty() || value.matches(Regex("(?:[1-9]|[1-9][0-9]|[12][0-9]{2}|300)s|[1-5]m"))) { "Таймаут: 1–300s или 1–5m." }; if (value.isEmpty()) node.remove("connect_timeout") else node.put("connect_timeout", value); node.put("tcp_fast_open", fastOpen.isChecked) }
    }
    private fun endpoint(node: JSONObject) {
        fields=ServerEditorLayout.section(activity,form,"WireGuard · доступ")
        val privateKey = input(node.optString("private_key"), true); val address = input((node.optJSONArray("address") ?: org.json.JSONArray()).let { (0 until it.length()).joinToString(", ") { i -> it.getString(i) } })
        field("Приватный ключ WireGuard", privateKey, "Ключ клиента. Не публикуй его отдельно от подключения.")
        field("Адреса внутри туннеля", address, "IP/префикс клиента через запятую, как в конфигурации провайдера.")
        readers.add { node.put("private_key", privateKey.text.toString()).put("address", org.json.JSONArray(address.text.toString().split(',').map(String::trim))); options.put("endpoint", node) }
        val dns = input(entry.profileDns.joinToString(", "))
        field("DNS профиля", dns, "IP-адреса DNS через запятую. Подключение использует первый адрес по UDP; остальные сохраняются для экспорта, автоматического fallback нет. Пусто — общие настройки MCRF.")
        readers.add { options.put("profileDns", org.json.JSONArray(dns.text.toString().split(',').map(String::trim).filter(String::isNotEmpty))) }
        val peers = node.getJSONArray("peers")
        repeat(peers.length()) { i -> val peer = peers.getJSONObject(i); val host = input(peer.optString("address")); val port = activity.number(peer.getInt("port")).apply { if (creating) setText("") }; val key = input(peer.getString("public_key"))
            fields=ServerEditorLayout.section(activity,form,"Пир ${i+1}")
            field("Адрес пира ${i+1}", host, "Домен или IP сервера WireGuard."); field("Порт пира ${i+1}", port, "UDP-порт сервера."); field("Публичный ключ пира ${i+1}", key, "Публичный ключ сервера, не приватный ключ клиента.")
            readers.add { peer.put("address", host.text.toString().trim()).put("port", readPort(port)).put("public_key", key.text.toString().trim()) }
            scalar(peer, "pre_shared_key", "Общий ключ пира", "Необязательный дополнительный ключ, 32 байта в Base64. Пусто — без общего ключа.", true)
            val allowed = input(peer.getJSONArray("allowed_ips").let { array -> (0 until array.length()).joinToString(", ") { array.getString(it) } })
            field("Маршруты пира", allowed, "IP/префиксы через запятую: например 0.0.0.0/0 и ::/0. Должны соответствовать серверу.")
            readers.add { peer.put("allowed_ips", org.json.JSONArray(allowed.text.toString().split(',').map(String::trim))) }
            scalar(peer, "persistent_keepalive_interval", "Keepalive, с", "0 выключает пакеты поддержания соединения; допустимо 0–65535.",parent=ServerEditorLayout.section(activity,form,"Пир ${i+1} · дополнительно",true))
        }
        fields=ServerEditorLayout.section(activity,form,"Параметры туннеля",true)
        scalar(node, "mtu", "MTU профиля", "Размер пакета 576–9000. Пусто — значение ядра.")
        val awg = listOf("jc", "jmin", "jmax", "s1", "s2", "s3", "s4", "h1", "h2", "h3", "h4", "i1", "i2", "i3", "i4", "i5", "header_protection_key", "content_padding_addition", "rekey_after_time", "rekey_timeout", "reject_after_time", "keepalive_timeout", "max_handshake_attempts", "random_trailers", "disable_cookies")
        awg.filter(node::has).forEach { key -> scalar(node, key, "AWG · $key", "Параметр обфускации из конфигурации сервера. Версия должна поддерживаться установленным ядром; произвольная замена нарушит соединение.", key == "header_protection_key") }
    }
    private fun readPort(control: EditText): Int = requireNotNull(control.text.toString().toIntOrNull()?.takeIf { it in 1..65535 }) {
        "Укажите порт от 1 до 65535."
    }
    private fun scalar(node: JSONObject, key: String, label: String, explanation: String, secret: Boolean = false, parent: LinearLayout = fields, wrapLabel: Boolean = false) {
        val old = node.opt(key)
        if(key=="fingerprint"&&old !is Boolean){
            val values=(listOf("chrome","firefox","safari","ios","android","random","randomized")+node.optString(key)).distinct()
            val control=picker(values.map {it.ifEmpty {"Выбор движка"}}.toTypedArray(),values.indexOf(node.optString(key)),explanation)
            field("Отпечаток TLS",control,explanation,parent)
            readers.add {node.put(key,values[control.selectedItemPosition])};return
        }
        if (old is Boolean) {
            if(entry.carrier!=null){
                val labels=if(key=="turn_tcp")arrayOf("TURN · UDP","TURN · TCP")else arrayOf("Выкл","Вкл")
                val control=picker(labels,if(old)1 else 0,explanation)
                field(label,control,explanation,parent,wrapLabel=wrapLabel);readers.add {node.put(key,control.selectedItemPosition==1)};return
            }
            val control = switch(parent, label, explanation, old)
            readers.add { node.put(key, control.isChecked) }
        } else {
            val control = input(if (old == null || old === JSONObject.NULL) "" else old.toString(), secret)
            field(label, control, explanation, parent)
            readers.add { val value = control.text.toString().trim(); if (value.isEmpty()) node.remove(key) else node.put(key, if (old is Number || key in setOf("mtu", "persistent_keepalive_interval")) value.toLong() else value) }
        }
    }
    private fun carrier(node: JSONObject) {
        var qwdttRawPort:android.widget.EditText?=null
        var rawMode=node.optString("mode")=="raw"
        fun updateRawPort() {qwdttRawPort?.isEnabled=rawMode}
        fields=ServerEditorLayout.section(activity,form,"${entry.label()} · подключение")
        if(node.optString("type")=="openflux"){
            val editor=OpenFluxProfileEditor(activity,fields,node,::changed,::watch)
            readers.add {options.put("carrier",editor.read())};return
        }
        if(node.optString("type") in SwgProfile.TYPES) {
            teamsSelected=VkTeamsProfile.uses(node)
            val source=picker(arrayOf("VK Calls", "VK Teams · без входа"),if(teamsSelected)1 else 0,
                "VK использует выбранный ниже вход. VK Teams создаёт гостя без аккаунта и ссылки на звонок.")
            source.tag="connection-turn-source"
            source.describeStacked("Способ подключения БС")
            fields.addView(source,activity.space(0,8))
            source.onSelectionChanged={position->
                teamsSelected=position==1
                if(teamsSelected)node.put(VkTeamsProfile.KEY,"teams")else node.remove(VkTeamsProfile.KEY)
                updateTeamsViews()
            }
            readers.add {if(teamsSelected)node.put(VkTeamsProfile.KEY,"teams")else node.remove(VkTeamsProfile.KEY)}
        }
        val accountParent=fields;val accountStart=fields.childCount
        if(!creating && VkCallTurnWire.capability(node.optString("type"))!=null && SwgProfile.callFields(node).isNotEmpty()) {
            val stored = entry.carrier ?: node
            val account = VkRelayAccount(AndroidDeployStore(activity))
            val accountChoice=activity.button("Вход VK", false).apply { tag="edit-existing-call-vk-account" }
            fun applyChoice(result: Result<Boolean>) {
                result.onSuccess { enabled ->
                    accountChoice.text=if(enabled)"Вход VK · Через VK" else "Вход VK · Анонимно"
                }.onFailure { if(accountChoice.isAttachedToWindow)showError("Не удалось прочитать или сохранить режим VK.") }
            }
            AndroidDeployIo.submit({ account.serverExistingCallMode(stored)==true },::applyChoice)
            fun saveChoice(useAccount: Boolean) {
                AndroidDeployIo.submit({
                    account.setExistingCallConsent(stored,useAccount)
                    useAccount
                }) { result ->
                    if(result.getOrNull()==true&&node.opt(VkRelayRuntime.EXPLICIT_GUEST)==true){
                        node.remove(VkRelayRuntime.EXPLICIT_GUEST)
                        changed()
                    }
                    applyChoice(result)
                }
            }
            accountChoice.setOnClickListener {
                ThemedDialogBuilder(activity).setTitle("Вход в исходный звонок")
                    .setMessage("«Через VK» использует привязанный аккаунт и требует обновлённый модуль.")
                    .setNegativeButton("Отмена",null)
                    .setNeutralButton("Анонимно") { _, _ -> saveChoice(false) }
                    .setPositiveButton("Через VK") { _, _ -> saveChoice(true) }.show()
            }
            fields.addView(accountChoice,activity.space(0,8))
        }else if(!creating && node.opt(VkRelayRuntime.EXPLICIT_GUEST)==true) {
            fields.addView(activity.text("Вход VK · Анонимно",13,Loft.MUTED),activity.space(0,8))
        }else if(!creating && ConnectionEdits.supportsAnonymousVk(entry)) {
            fields.addView(activity.button("Использовать анонимный вход VK",false).apply {
                tag="edit-vk-use-anonymous"
                setOnClickListener {
                    ThemedDialogBuilder(activity).setTitle("Переключить этот сервер на анонимный вход?")
                        .setMessage("Будут использованы указанные в профиле звонки. Если VK требует вход для звонка, подключиться анонимно не получится.")
                        .setNegativeButton("Отмена",null).setPositiveButton("Переключить") { _, _ ->
                            switchToAnonymousVk=true
                            closeAfterSave=true
                            changed()
                            handler.removeCallbacks(saveLater)
                            save()
                        }.show()
                }
            },activity.space(0,8))
        }
        vkOnlyViews.addAll((accountStart until accountParent.childCount).map(accountParent::getChildAt));updateTeamsViews()
        if(node.optString("type")=="csqtt")generation(node)
        if(Csqtt25Profile.isProfile(node)){csqtt25(node);return}
        if(node.optString("type") in setOf("csqtt","qwdtt")&&!node.has("fingerprint"))node.put("fingerprint","chrome")
        val swg=node.optString("type") in SwgProfile.TYPES
        if(swg)carrierAddress(node)
        if (node.optString("type") == "olcrtc") {
            if (!node.has("token")) scalar(node, "token", "Токен сервиса", "Необязательный токен WBStream; для datachannel обязателен.", true)
            if (!node.has("channel")) scalar(node, "channel", "Канал комнаты", "Необязательный ID канала сервиса. Пусто — значение движка.")
            val extra = node.optJSONObject("options") ?: JSONObject().also { node.put("options", it) }
            val panel=ServerEditorLayout.section(activity,form,"Параметры транспорта OLC",true)
            listOf("vp8-fps", "vp8-batch", "fps", "batch", "frag", "ack-ms", "video-w", "video-h", "video-fps", "video-qr-size", "video-tile-module", "video-tile-rs", "video-codec", "video-qr-recovery").forEach { key ->
                val spec = CompatibilityImportFields.describe(key)
                scalar(extra, key, spec.first, spec.second + " Пусто — значение движка.", parent = panel)
            }
        }
        if(node.optString("type")==MasterDnsProfile.KIND) {
            for(key in listOf("domains","resolvers")) {
                val array=node.optJSONArray(key)?:org.json.JSONArray()
                val value=(0 until array.length()).joinToString("\n"){array.getString(it)}
                val control=input(value).apply {setSingleLine(false);minLines=2;maxLines=5;gravity=android.view.Gravity.TOP}
                field(if(key=="domains")"Домены туннеля"else"DNS-резолверы",control,if(key=="domains")"Делегированные домены MasterDnsVPN, по одному в строке. Должны обслуживаться вашим сервером."else"По одному IP:порту в строке. IPv6 — [IP]:порт. Все выбранные резолверы будут участвовать в проверке MTU; большой список увеличивает время запуска и служебный трафик.")
                readers.add {node.put(key,org.json.JSONArray(control.text.toString().split(Regex("[\\s,;]+")).filter(String::isNotEmpty).distinct()))}
            }
            val keyControl=input(node.optString("encryption_key"),true)
            field("Ключ сервера",keyControl,"Ключ MasterDnsVPN должен точно совпадать с сервером; пробелы сохраняются. Не попадает в журналы.")
            readers.add {node.put("encryption_key",keyControl.text.toString())}
            val methods=arrayOf("Без шифрования","XOR · слабый","ChaCha20","AES-128-GCM","AES-192-GCM","AES-256-GCM")
            val cipher=picker(methods,node.optInt("encryption_method",5),"Метод должен совпадать с сервером. Без шифрования и XOR не защищают содержимое; ChaCha20 здесь не означает AEAD. Для нового сервера предпочтительны AES-GCM. Метод из импортированного профиля не меняется автоматически.")
            field("Шифрование",cipher,"Выберите ровно тот метод, который настроен на сервере. Без шифрования и XOR небезопасны для незашифрованного трафика.")
            readers.add {node.put("encryption_method",cipher.selectedItemPosition)}
            val encoding=picker(arrayOf("Выключено","Включено"),if(node.optBoolean("base_encode_data"))1 else 0,"Дополнительное кодирование данных MasterDnsVPN; значение должно соответствовать серверу.")
            field("Кодирование",encoding,"Не меняйте без соответствующей настройки сервера.");readers.add {node.put("base_encode_data",encoding.selectedItemPosition==1)}
            for(key in listOf("upload_compression","download_compression")) {
                val compression=picker(arrayOf("Без сжатия","ZSTD","LZ4","ZLIB"),node.optInt(key),"Сжатие MasterDnsVPN. Может уменьшать трафик, но увеличивает вычисления и расход батареи. Должно поддерживаться сервером.")
                field(if(key=="upload_compression")"Сжатие отправки"else"Сжатие приёма",compression,"Согласуйте алгоритм с сервером; дополнительное сжатие не ускоряет уже сжатые видео и архивы.")
                readers.add {node.put(key,compression.selectedItemPosition)}
            }
            val workers=picker((1..8).map {it.toString()}.toTypedArray(),node.optInt("workers",2)-1,"Рабочие потоки самого MasterDnsVPN, не VK TURN. По умолчанию 2. Больше потоков может повысить нагрузку на процессор и расход батареи; сервер не сможет поднять этот локальный предел.")
            field("Рабочие потоки",workers,"Локальный предел нагрузки MasterDnsVPN, 1–8.");readers.add {node.put("workers",workers.selectedItemPosition+1)}
        }
        if(node.optString("type")==SstpProfile.KIND) {
            scalar(node,"server","Адрес сервера","Домен или IP SSTP без схемы, порта и пути; порт задаётся отдельно.")
            scalar(node,"server_port","Порт","По умолчанию 443; должен совпадать с настройками SSTP-сервера.")
            for(key in listOf("username","password")) {
                val control=input(node.optString(key),key=="password")
                field(if(key=="username")"Логин"else"Пароль",control,if(key=="username")"Имя пользователя SSTP, при необходимости с доменом учётной записи. Пробелы сохраняются."else"Пароль SSTP сохраняется точно, включая пробелы, в защищённых настройках приложения.")
                readers.add {node.put(key,control.text.toString())}
            }
            scalar(node,"sni","SNI","Имя из TLS-сертификата. Пусто — адрес сервера. Проверка цепочки и имени обязательна.")
            val ca=input(node.optString("ca_certificate")).apply {setSingleLine(false);minLines=3;maxLines=6;gravity=android.view.Gravity.TOP}
            field("Доверенный CA",ca,"Необязательные PEM-сертификаты для собственного сервера. Пусто — системные центры сертификации. Проверка имени сервера остаётся включённой.")
            readers.add {val value=ca.text.toString().trim();if(value.isEmpty())node.remove("ca_certificate")else node.put("ca_certificate",value)}
        }
        if(node.optString("type")==SlipstreamProfile.KIND) {
            scalar(node,"domain","Домен туннеля","Делегированный домен Slipstream; не адрес сайта или самого резолвера.")
            scalar(node,"resolver","DNS-резолвер","Числовой IP:порт. Для IPv6: [IP]:порт. Другой DNS-туннель автоматически не подставляется.")
            val certificate=input(node.optString("certificate")).apply {setSingleLine(false);minLines=3;maxLines=6;gravity=android.view.Gravity.TOP}
            field("Сертификат сервера",certificate,"Один PEM-сертификат самого сервера. Сверьте его с владельцем: при несовпадении подключение остановится. Проверку отключить нельзя.")
            readers.add {node.put("certificate",certificate.text.toString().trim())}
            val current=node.optInt("keep_alive_ms",1000)
            val intervals=(listOf(0,400,1000,5000,10000,30000,60000)+current).distinct().sorted()
            val keepAlive=picker(intervals.map {if(it==0)"Выключено" else if(it%1000!=0)"$it мс" else "${it/1000} с"}.toTypedArray(),intervals.indexOf(current),"Пакеты поддержания Slipstream. Частые пакеты расходуют батарею и трафик; слишком большой интервал может мешать получению данных через некоторые резолверы. Выключено — без периодических keep-alive, не без служебного трафика QUIC/DNS.")
            field("Поддержание связи",keepAlive,"По умолчанию 1 с. Меньше — чаще служебные запросы и выше расход батареи. Выключение не отменяет служебный трафик активного DNS-туннеля.")
            readers.add {node.put("keep_alive_ms",intervals[keepAlive.selectedItemPosition])}
            scalar(node,"username","Логин прокси","Необязательная авторизация удалённого SOCKS5 за туннелем; задаётся вместе с паролем.")
            scalar(node,"password","Пароль прокси","Пароль удалённого SOCKS5; локальная авторизация создаётся приложением отдельно.",true)
        }
        if (node.optString("type") in setOf("dnstt",VayDnsProfile.KIND)) {
            val keys = arrayOf("doh", "dot", "udp")
            val selected = keys.indexOfFirst { node.has(it) && node.optString(it).isNotEmpty() }.coerceAtLeast(0)
            val kind = activity.picker(arrayOf("HTTPS / DoH", "TLS / DoT", "UDP"), selected)
            val resolver = input(node.optString(keys[selected]))
            field("Транспорт DNS", kind, "Выбери один способ доставки зашифрованного DNS-туннеля к резолверу.")
            field("Адрес резолвера", resolver, "DoH: https://домен/dns-query. DoT: домен:853. UDP: IP:53. При смене транспорта укажи соответствующий адрес.")
            readers.add { keys.forEach(node::remove); node.put(keys[kind.selectedItemPosition], resolver.text.toString().trim()) }
            scalar(node, "username", "Логин прокси", "Необязательный логин SOCKS за туннелем; задаётся вместе с паролем.")
            scalar(node, "password", "Пароль прокси", "Необязательный пароль SOCKS за туннелем; сохраняется зашифрованно.", true)
        }
        val extraFields=ServerEditorLayout.section(activity,form,"Другие параметры",true)
        fun visit(obj: JSONObject, prefix: String = "") {
            obj.keys().asSequence().toList().forEach { key ->
                val value = obj.get(key); val path = if (prefix.isEmpty()) key else "$prefix.$key"
                when {
                    key in setOf("type", "name", "outbound_tag", "hash_source", "vk_call_count", "vk_hash_mode", "vk_runtime_token", "extra_streams", VkTeamsProfile.KEY, "csqtt_generation",CsqttGenerations.SELECTION,CsqttGenerations.EPOCH,CarrierStreamDefaults.OVERRIDE) -> Unit
                    prefix.isEmpty()&&swg&&key in setOf("server","server_port","password","workers")->Unit
                    prefix.isEmpty()&&key=="turn_tcp"&&node.optString("type")=="csqtt"&&CsqttGenerations.family(node).engine=="csqtt20"->{
                        field("Транспорт TURN",activity.text("UDP",14,Loft.INK),"В CSQTT 2.0 доступен только UDP до TURN. TCP требует другого поколения сервера.")
                    }
                    prefix.isEmpty()&&node.optString("type")=="qwdtt"&&key=="raw_port" -> {
                        val control=input(value.toString()).apply {inputType=InputType.TYPE_CLASS_NUMBER;tag="qwdtt-raw-port"}
                        qwdttRawPort=control
                        updateRawPort()
                        field("Порт RAW",control,"Активен только в режиме RAW. В режиме WG используется отдельный порт WG / DTLS.",extraFields)
                        readers.add {node.put(key,control.text.toString().trim().toInt())}
                    }
                    prefix.isEmpty()&&node.optString("type") in SwgProfile.TYPES&&key in setOf("obfs","vk_anon_path","mode","go_dns","fingerprint")->{
                        val choices=when(key){
                            "obfs"->listOf("audio" to "Аудио","video" to "Видео")
                            "vk_anon_path"->listOf("vkcalls" to "Авто · гостевые VK Calls","legacy" to "Капча · legacy") + if(node.optString("type")=="csqtt"&&CsqttGenerations.family(node).engine=="csqtt")listOf("auto_js" to "Авто VK")else emptyList()
                            "mode"->listOf("wg" to "WG","raw" to "RAW")
                            "go_dns"->listOf("yandex" to "Яндекс · обычный DNS","google" to "Google · обычный DNS","cloudflare" to "Cloudflare · обычный DNS","doh-yandex" to "Яндекс · DoH","doh-google" to "Google · DoH","doh-cloudflare" to "Cloudflare · DoH")
                            else->if(node.optString("type") in setOf("csqtt","qwdtt"))listOf("firefox" to "Firefox","chrome" to "Chrome","safari" to "Safari")else listOf("android" to "Android","chrome" to "Chrome","firefox" to "Firefox","safari" to "Safari","ios" to "iOS")
                        }
                        val current=obj.getString(key)
                        val index=choices.indexOfFirst {it.first==current}
                        if(index<0)throw IllegalArgumentException("Неизвестный параметр транспорта: $key")
                        val spec=CompatibilityImportFields.describe(key)
                        val control=picker(choices.map {it.second}.toTypedArray(),index,spec.second)
                        field(spec.first,control,spec.second)
                        if(key=="mode"&&node.optString("type")=="qwdtt")control.onSelectionChanged={ position ->
                            rawMode=choices[position].first=="raw"
                            updateRawPort()
                        }
                        readers.add {obj.put(key,choices[control.selectedItemPosition].first)}
                    }
                    key == "captcha_mode" && prefix.isEmpty() && node.optString("type") in SwgProfile.TYPES -> {
                        val wire=obj.optString(key,"auto")
                        val control=picker(arrayOf("Авто","Вручную"),if(CarrierCaptchaMode.automatic(wire))0 else 1,"Авто сначала использует автоматические способы, затем ручную проверку при необходимости. Вручную — проверка по уведомлению.")
                        control.tag="connection-captcha-mode";captchaControl=control
                        field("Капча VK",control,"Авто — автоматические способы движка; если они не помогут, появится запрос на ручную проверку. Вручную — окно VK по уведомлению. Изменение применяется при следующем подключении.")
                        readers.add {obj.put(key,CarrierCaptchaMode.select(wire,control.selectedItemPosition==0))}
                    }
                    node.optString("type") == "olcrtc" && key == "options" -> Unit
                    node.optString("type") in setOf("dnstt",VayDnsProfile.KIND) && prefix.isEmpty() && key in setOf("doh", "dot", "udp", "username", "password") -> Unit
                    node.optString("type")==SlipstreamProfile.KIND&&prefix.isEmpty()&&key in setOf("domain","resolver","certificate","keep_alive_ms","username","password")->Unit
                    node.optString("type")==SstpProfile.KIND&&prefix.isEmpty()&&key in setOf("server","server_port","username","password","sni","ca_certificate")->Unit
                    node.optString("type")==MasterDnsProfile.KIND&&prefix.isEmpty()&&key in setOf("domains","resolvers","encryption_key","encryption_method","base_encode_data","upload_compression","download_compression","workers")->Unit
                    value is JSONObject -> visit(value, path)
                    value is org.json.JSONArray && key == "transports" -> repeat(value.length()) { i -> visit(value.getJSONObject(i), "Транспорт ${i + 1}") }
                    value is org.json.JSONArray && key == "hashes" -> {
                        calls(obj)
                    }
                    value !is org.json.JSONArray -> {
                        val spec = if (key == "mode" && node.optString("type") == "openflux") "Режим OpenFlux" to "Пусто — согласование профиля; stream — один потоковый транспорт без секрета и согласования. Должен соответствовать серверу." else CompatibilityImportFields.describe(key)
                        scalar(obj, key, if (prefix.isEmpty()) spec.first else "$prefix · ${spec.first}", spec.second, key in setOf("password", "secret", "key", "token", "custom_vk_client_secret"),parent=extraFields)
                    }
                }
            }
        }
        visit(node)
        if(node.optString("type")=="qwdtt")readers.add {node.put("hash_source","manual");node.remove("vk_call_count")}
        if(node.optString("type")=="csqtt")readers.add {node.put("vk_hash_mode",if(node.optString("vk_anon_path")=="auto_js")"auto_js"else"manual")}
        readers.add { options.put("carrier", if(swg)CarrierStreamDefaults.apply(node,JSONObject()).apply {if(node.has(CarrierStreamDefaults.OVERRIDE))put(CarrierStreamDefaults.OVERRIDE,node.getInt(CarrierStreamDefaults.OVERRIDE))}else node) }
    }
    private fun generation(node:JSONObject) {
        val keys=listOf(CsqttGenerations.AUTO,"2.5","legacy","2.1.5","2.0")
        val control=picker(arrayOf("Auto","2.5","2.1.9","2.1.5","2.0"),keys.indexOf(CsqttGenerations.choice(node)),CsqttGenerations.CHOICE_HELP)
        csqttGeneration=control
        field("Поколение CSQTT",control,"${CsqttGenerations.AUTO_HELP}\nAuto запоминает успешное поколение. Ручной выбор скачивает только нужный движок и имеет приоритет. ${CsqttGenerations.CHOICE_HELP}")
        fields.addView(activity.button("Определить заново",false).apply {
            minimumHeight=activity.dp(48);tag="csqtt-detect-again"
            background=Loft.gradientButtonBackground(activity)
            setSingleLine(false);setHorizontallyScrolling(false);maxLines=Int.MAX_VALUE;ellipsize=null
            setOnClickListener {csqttReset=true;csqttRedetectPending=true;control.setSelection(0);changed();status.text="Auto: определяем в фоне после сохранения; если проверка недоступна — при подключении."}
        },activity.space(0,8))
    }
    private fun csqtt25(node:JSONObject) {
        val implementations=CsqttGenerations.modernImplementations
        val keys=implementations.keys.toList()
        val implementation=picker(implementations.map {(key,label)->if(key=="compatible-2.5")"Авто"else label.removePrefix("CSQTT ").replace(" · "," ")}.toTypedArray(),keys.indexOf(CsqttGenerations.implementation(node)),"Авто проверяет версии 2.5.3, 2.5.2 и 2.5.1 по порядку.")
        field("Сервер CSQTT",implementation,"Авто пробует следующую версию при явной несовместимости. При таймауте или отказе авторизации проверка останавливается.")
        readers.add {node.put("csqtt_implementation",keys[implementation.selectedItemPosition])}
        form.addView(activity.text("CSQTT 2.5 · отдельный движок. Старые подключения CSQTT остаются без изменений.",12,Loft.MUTED),activity.space(0,14))
        carrierAddress(node)
        val wire=node.optString("captcha_mode","auto")
        val captcha=picker(arrayOf("Авто","Вручную"),if(CarrierCaptchaMode.automatic(wire))0 else 1,"Авто — автоматические способы с ручной проверкой при необходимости. Вручную — проверка VK по уведомлению.")
        captcha.tag="connection-captcha-mode";captchaControl=captcha
        field("Капча VK",captcha,"Авто — цепочка способов CSQTT 2.5 с ручной проверкой по уведомлению, если потребуется. Вручную — сразу ручной WebView. При активном подключении ничего не перезапускается.")
        readers.add {node.put("captcha_mode",CarrierCaptchaMode.select(wire,captcha.selectedItemPosition==0))}
        val sourceParent=fields;val sourceStart=fields.childCount
        val modes=arrayOf("manual","auto_js")
        val source=picker(arrayOf("Ручные звонки","Auto JS"),modes.indexOf(node.getString("vk_hash_mode")).coerceAtLeast(0),"Auto JS создаёт звонки с токеном из настроек этого профиля.")
        field("Источник звонков CSQTT 2.5",source,"Режим определяет, какие поля используются. Auto JS создаёт новые звонки VK.",wrapLabel=true)
        vkOnlyViews.addAll((sourceStart until sourceParent.childCount).map(sourceParent::getChildAt))
        val manualFields=fields
        val manualStart=manualFields.childCount
        calls(node)
        val manualControls=(manualStart until manualFields.childCount).map(manualFields::getChildAt)
        val token=input(node.optString("vk_token"),true)
        val tokenBox=LinearLayout(activity).apply {orientation=LinearLayout.VERTICAL}
        fields.addView(tokenBox)
        field("Токен Auto JS",token,"Токен хранится в зашифрованном профиле. Укажите его для создания звонков.",tokenBox)
        scalar(node,"allow_hash_redistribution","Повторное использование хешей","Разрешает выбрать больше 10 потоков на один ручной хеш; распределением управляет сам движок swg-panel. Не отменяет ограничения VK.",wrapLabel=true)
        val masks=listOf("unified","audio","video")
        val masking=picker(arrayOf("Unified","Аудио","Видео"),masks.indexOf(node.getString("obfs")).coerceAtLeast(0),"Маскировка оригинального CSQTT 2.5. Unified — по умолчанию. Должна поддерживаться сервером.")
        field("Маскировка",masking,"Unified — штатный режим swg-panel. Audio и video — соответствующие виды медиапотока.")
        readers.add {node.put("obfs",masks[masking.selectedItemPosition])}
        val fingerprints=(listOf("","chrome","firefox","safari")+node.getString("fingerprint")).distinct()
        val fingerprint=picker(fingerprints.map {it.ifEmpty {"Выбор движка"}}.toTypedArray(),fingerprints.indexOf(node.getString("fingerprint")),"Отпечаток TLS-клиента. Пусто — штатный выбор движка.")
        field("Отпечаток TLS",fingerprint,"По умолчанию Chrome. Выбор не меняет приложение браузера на телефоне.")
        readers.add {node.put("fingerprint",fingerprints[fingerprint.selectedItemPosition])}
        val authModes=arrayOf("vkcalls","legacy")
        val auth=picker(arrayOf("VK Calls","Совместимый · legacy"),authModes.indexOf(node.getString("vk_auth_mode")).coerceAtLeast(0),"Способ входа в звонки, заданные вручную.")
        field("Авторизация VK в CSQTT 2.5",auth,"Способ используется для ручных звонков.")
        fun updateSource() {
            val manual=source.selectedItemPosition==0&&!teamsSelected
            manualControls.forEach {it.visibility=if(manual)View.VISIBLE else View.GONE}
            auth.visibility=if(manual)View.VISIBLE else View.GONE
            tokenBox.visibility=if(manual||teamsSelected)View.GONE else View.VISIBLE
        }
        teamsModeUpdates.add(::updateSource)
        updateTeamsViews()
        source.onSelectionChanged={updateSource()}
        updateSource()
        readers.add {
            if(!teamsSelected)Csqtt25Profile.applyEditorCallSource(node,source.selectedItemPosition==1,token.text.toString(),authModes[auth.selectedItemPosition])
        }
        val transports=arrayOf("udp","tcp")
        val turn=picker(arrayOf("TURN · UDP","TURN · TCP"),transports.indexOf(node.getString("turn_transport")).coerceAtLeast(0),"Меняет транспорт от устройства до TURN. От TURN до сервера используется UDP.")
        field("Транспорт TURN",turn,"Отдельная настройка CSQTT 2.5; TCP не включается автоматически.")
        readers.add {node.put("turn_transport",transports[turn.selectedItemPosition])}
        val goobyModes=listOf("off")+CsqttGooby.strategies
        val gooby=picker(arrayOf("Выкл","Текущая","Мягкая","Расшир."),if(CsqttGooby.enabled(node))CsqttGooby.strategies.indexOf(CsqttGooby.strategy(node))+1 else 0,
            "Обрабатывает начало TURN TCP/TLS-соединения. После установки соединения данные передаются без добавленных задержек.").apply {tag="csqtt-gooby-option"}
        field("Gooby · beta",gooby,"Встроенные режимы обработки первых запросов TURN и TLS ClientHello. Только TURN TCP; требуется движок БС с поддержкой Gooby.")
        fun updateGooby(){gooby.visibility=if(turn.selectedItemPosition==1&&!CsqttGenerations.automatic(node))View.VISIBLE else View.GONE}
        turn.onSelectionChanged={updateGooby()};updateGooby()
        readers.add {
            if(gooby.selectedItemPosition==0){node.remove("gooby_enabled");node.remove("gooby_strategy")}
            else node.put("gooby_enabled",true).put("gooby_strategy",goobyModes[gooby.selectedItemPosition])
        }

        val ips=activity.editor("").apply {minLines=2;setText(node.getJSONArray("custom_turn_ips").let {a->(0 until a.length()).joinToString("\n"){a.getString(it)}})}
        field("Собственные IP TURN",ips,"Необязательно: до 256 IP-адресов через пробел, запятую или новую строку. Не домены и не правила «Напрямую». Пусто — выбор движка.")
        readers.add {node.put("custom_turn_ips",org.json.JSONArray(ips.text.toString().split(Regex("[,;\\s]+")).filter(String::isNotEmpty)))}
        for((key,label) in listOf("client_ids" to "Client IDs","generation" to "Поколение серверного пароля"))
            scalar(node,key,label,"Необязательное значение оригинального сервера CSQTT 2.5; не придумывается и не меняется автоматически.")
        val salt=input(node.optString("salt"),true)
        field("Соль серверного пароля",salt,"Необязательное точное значение из оригинального профиля. Пробелы не удаляются автоматически.")
        readers.add {if(salt.text.isEmpty())node.remove("salt")else node.put("salt",salt.text.toString())}
        if(node.has("device_id"))form.addView(activity.text("Локальный идентификатор профиля сохранён. В реализации swg-panel 2.5.1 адрес клиента определяется сервером по паролю, а не отдельной привязкой устройства.",12,Loft.MUTED),activity.space(0,14))
        readers.add {options.put("carrier",CarrierStreamDefaults.apply(node,JSONObject()).apply {if(node.has(CarrierStreamDefaults.OVERRIDE))put(CarrierStreamDefaults.OVERRIDE,node.getInt(CarrierStreamDefaults.OVERRIDE))})}
    }
    private fun json(label: String, value: JSONObject, key: String) {
        fields=ServerEditorLayout.section(activity,form,label,true)
        val editor = activity.editor(label).apply { isSaveEnabled=false;minLines = 8; maxLines = 14; setText(value.toString(2)); typeface = android.graphics.Typeface.MONOSPACE; textSize = 12f }
        field(label, editor, "Полная конфигурация этого подключения. Перед сохранением проверяется формат; слушающие порты основного ядра задаёт MCRF.")
        readers.add { options.put(key, JSONObject(editor.text.toString())) }
    }
    private fun changed() { if (watching) { dirty = true; revision.incrementAndGet(); handler.removeCallbacks(saveLater); handler.postDelayed(saveLater, 700) } }
    private fun watch(view: View) {
        if(view is VkCallSlots||view is CarrierOption)return // These controls own dynamic listeners.
        when (view) {
            is EditText -> view.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { changed() }
                override fun afterTextChanged(s: Editable?) = Unit
            })
            is Switch -> { var previous = view.isChecked; view.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> if (view.isChecked != previous) { previous = view.isChecked; changed() } }; view.setOnClickListener { changed() } }
            is Spinner -> { val prior = view.onItemSelectedListener; var previous = view.selectedItemPosition; view.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: AdapterView<*>?) { prior?.onNothingSelected(parent) }
                override fun onItemSelected(parent: AdapterView<*>?, item: View?, position: Int, id: Long) { prior?.onItemSelected(parent, item, position, id); if (previous != position) { previous = position; changed() } }
            } }
        }
        if (view is android.view.ViewGroup) repeat(view.childCount) { watch(view.getChildAt(it)) }
    }
    private fun save() {
        if (worker.isShutdown || !dirty) return
        val candidate: ServerImport.Server; val captured: JSONObject
        try {
            options.put("name", name.text.toString()); readers.forEach { it() }; captured = JSONObject(options.toString())
            if(switchToAnonymousVk) captured.put("carrier",ConnectionEdits.anonymousVkCarrier(captured.getJSONObject("carrier")))
            else captured.optJSONObject("carrier")?.let { carrier ->
                if(carrier.opt(VkRelayRuntime.EXPLICIT_GUEST)==true &&
                    (carrier.optString("vk_anon_path","vkcalls")!="vkcalls" || carrier.optString("vk_auth_mode","vkcalls")!="vkcalls" ||
                        carrier.optString("hash_source","manual")=="auto" || carrier.optString("vk_hash_mode","manual")=="auto_js")) {
                    carrier.remove(VkRelayRuntime.EXPLICIT_GUEST)
                }
            }
            csqttGeneration?.let {control->
                val keys=listOf(CsqttGenerations.AUTO,"2.5","legacy","2.1.5","2.0")
                var profile=CsqttGenerations.select(captured.getJSONObject("carrier"),keys[control.selectedItemPosition])
                if(csqttReset){profile=CsqttAutoDetection.reset(profile);csqttEpoch=profile.getString(CsqttGenerations.EPOCH);csqttReset=false}
                if(csqttEpoch.isNotEmpty())profile.put(CsqttGenerations.EPOCH,csqttEpoch)
                captured.put("carrier",profile)
            }
            candidate = ConnectionEdits.apply(entry, captured)
        }
        catch (error: Exception) { switchToAnonymousVk=false;closeAfterSave=false;showError(if (error is IllegalArgumentException && !error.message.isNullOrBlank() && error.message!="Failed requirement.") error.message.orEmpty() else "Проверьте поля. Последние корректные настройки сохранены."); return }
        val current = revision.get(); val serialized = captured.toString()
        val redetect=csqttRedetectPending
        if (serialized == lastSaved && pendingWrites.get() == 0) { dirty = false;if(closeAfterSave)editorDialog?.dismiss();return }
        status.text = "Проверка настроек…"; status.setTextColor(Loft.MUTED)
        pendingWrites.incrementAndGet()
        worker.execute {
            var phase=EditorSaveFailure.Phase.VALIDATE
            try {
                CompatibilityImportValidation.editor.validateAndCommit(candidate, CompatibilityImportValidation.Validator { checked ->
                    if (!checked.needsEngine()) {
                        val profile = ServerImport.build(listOf(checked), checked.id, false, 60, 50, "Cloudflare")
                        val context=activity.applicationContext
                        if(ClientPrimarySelection.selected(context)==ClientXrayPrimaryIdentity.KIND){
                            val routing=RoutingStore(context).apply {load()}.snapshot()
                            val prefs=context.getSharedPreferences("MainActivity",android.content.Context.MODE_PRIVATE)
                            val prepared=ClientXrayPrimaryRuntime.prepare(context,profile,routing,true,
                                prefs.getBoolean(VpnOwnerIsolation.KEY,VpnOwnerIsolation.DEFAULT_ENABLED))
                            ClientXrayPrimaryRuntime.preflight(context,prepared)
                        }else ClientPrimarySelection.validateNative(context, ProfileConfig.build(profile.toString(), true, 10808).toString(), true)
                    }
                }) { if (current == revision.get()) {
                    phase=EditorSaveFailure.Phase.SAVE
                    ServerEditorCommit.save(activity,entry.id,JSONObject(lastCommitted),captured)
                    lastCommitted=ConnectionEdits.snapshot(candidate).toString()
                    lastSaved = serialized
                    if(redetect) {
                        CsqttAutoRuntime.schedule(activity.applicationContext,listOfNotNull(candidate.carrier),!activity.active()&&ProbeCoordinator.measurements==null) {activity.active()||ProbeCoordinator.measurements!=null}
                        csqttRedetectPending=false
                    }
                    handler.post {
                        if(current==revision.get()) {
                            dirty=false;status.text="Сохранено. Применится при следующем подключении.";status.setTextColor(Loft.SUCCESS)
                            if(closeAfterSave)editorDialog?.dismiss()
                        }
                        if(!activity.isDestroyed&&!activity.isFinishing)onCommitted?.run()
                    }
                } }
            } catch (error: Exception) {
                val failure=EditorSaveFailure.describe(error,phase)
                ClientEvents.record(activity.applicationContext,"Редактор сервера",failure)
                handler.post { if (current == revision.get()) { switchToAnonymousVk=false;closeAfterSave=false;showError(failure) } }
            }
            finally { pendingWrites.decrementAndGet() }
        }
    }
    private fun showCreateDialog(): AlertDialog {
        val body = editorBody()
        val dialog = ThemedDialogBuilder(activity)
            .setTitle("Новое подключение · ${entry.label()}")
            .setView(body)
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Добавить", null)
            .create()
        dialog.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        dialog.setOnDismissListener { handler.removeCallbacks(hideError);worker.shutdown() }
        dialog.setOnShowListener {
            val add = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            val cancel = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)
            fun showStatus(message: String, color: Int) {
                if(color==Loft.ERROR){showError(message);return}
                status.visibility = View.VISIBLE
                status.setTextColor(color)
                status.text = message
            }
            add.setOnClickListener {
                if (activity.working()) {
                    showStatus("Дождитесь окончания текущей операции и повторите.", Loft.ERROR)
                    return@setOnClickListener
                }
                val candidate: ServerImport.Server
                val source: String
                try {
                    options.put("name", name.text.toString())
                    readers.forEach { it() }
                    candidate = ConnectionEdits.apply(entry, options)
                    source = ManualConnection.source(candidate)
                } catch (error: Exception) {
                    val message = (error as? IllegalArgumentException)?.message
                        ?.takeIf { it.isNotBlank() && it != "Failed requirement." }
                        ?: "Проверьте адрес и обязательные поля подключения."
                    showStatus(message, Loft.ERROR)
                    return@setOnClickListener
                }
                add.isEnabled = false
                cancel.isEnabled = false
                dialog.setCancelable(false)
                showStatus("Проверка подключения…", Loft.MUTED)
                worker.execute {
                    var saving = false
                    try {
                        val plan = ManualConnection.prepare(candidate, source)
                        val checked = plan.entries.single()
                        val context = activity.applicationContext
                        var added = 0
                        CompatibilityImportValidation.editor.validateAndCommit(checked, CompatibilityImportValidation.Validator { model ->
                            val profile = ServerImport.build(listOf(model), model.id, false, 60, 50, "Cloudflare")
                            val config = ProfileConfig.build(profile.toString(), true, 10808).toString()
                            if (ClientPrimarySelection.selected(context) == "singbox") ClientPrimarySelection.validateNative(context, config, true)
                        }) {
                            saving = true
                            added = plan.commit(activity.catalogue)
                        }
                        handler.post {
                            if (dialog.isShowing) dialog.dismiss()
                            if (!activity.isDestroyed && !activity.isFinishing) {
                                activity.showImportedConnections(listOf(checked))
                                activity.toast(if (added == 0) "Подключение уже добавлено" else "Подключение добавлено")
                            }
                        }
                    } catch (error: Exception) {
                        val message = if (saving && error.message == "Каталог подключений больше 4 МБ.") error.message.orEmpty()
                        else if (saving) ImportFailure.describe(error, "accepting")
                        else "Проверка не приняла параметры подключения. Проверьте поля и совместимость выбранного ядра."
                        handler.post {
                            if (dialog.isShowing) {
                                showStatus(message, Loft.ERROR)
                                dialog.setCancelable(true)
                                add.isEnabled = true
                                cancel.isEnabled = true
                            }
                        }
                    }
                }
            }
        }
        dialog.show()
        return dialog
    }
    @JvmOverloads fun show(onCommitted: Runnable? = null, focusCaptcha: Boolean = false): AlertDialog {
        if (creating) return showCreateDialog()
        this.onCommitted = onCommitted
        val scroll=ScrollView(activity).apply {addView(form)}
        val body = editorBody(scroll)
        val dialog = ThemedDialogBuilder(activity).setTitle("Настройки подключения").setView(body).setNeutralButton("Исходные", null).setPositiveButton("Готово", null).create()
        editorDialog=dialog
        if(!BuildConfig.ISOLATED_UI_FIXTURE)dialog.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        dialog.setOnShowListener {
            watch(form); watching = true
            if(entry.protocol=="csqtt"&&entry.routingRules==null)changed()
            if(focusCaptcha)captchaControl?.let {control->scroll.post {
                ServerEditorLayout.reveal(control,form)
                val rect=android.graphics.Rect();control.getDrawingRect(rect);scroll.offsetDescendantRectToMyCoords(control,rect)
                scroll.smoothScrollTo(0,(rect.top-activity.dp(48)).coerceAtLeast(0));control.requestFocus()
            }}
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                closeAfterSave=true
                if(!dirty&&pendingWrites.get()==0)dialog.dismiss()else save()
            }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                watching = false; revision.incrementAndGet(); handler.removeCallbacks(saveLater)
                worker.execute { try { ServerEditorCommit.save(activity,entry.id,JSONObject(lastCommitted),null); handler.post { if (!activity.isDestroyed && !activity.isFinishing) onCommitted?.run(); dialog.dismiss() } } catch (_: Exception) { handler.post { showError("Не удалось восстановить исходные настройки. Сервер мог быть изменён в другом окне."); watching = true } } }
            }
        }
        dialog.setOnDismissListener { routingPopup?.dismiss();routingPopup=null;editorDialog=null;handler.removeCallbacks(hideError);handler.removeCallbacks(saveLater); if (watching) save(); watching = false; worker.shutdown() }
        dialog.show(); return dialog
    }
}
