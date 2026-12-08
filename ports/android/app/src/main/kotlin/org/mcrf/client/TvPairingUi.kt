package org.mcrf.client

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.graphics.Typeface
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.SystemClock
import android.os.ext.SdkExtensions
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicBoolean

internal object TvPairingUi {
    private const val TV_TYPE = "_mcrf-tv._tcp."
    private const val CONFIG_TYPE = "_mcrf-share._tcp."
    private const val RECEIVE_TIMEOUT_MS = 120_000L
    private const val DISCOVERY_TIMEOUT_MS = 18_000L
    private const val MAX_RECEIVE_ATTEMPTS = 5
    private const val MAX_DISCOVERED_SERVICES = 8

    private fun isLocal(peer: InetAddress, source: InetAddress? = null): Boolean {
        if (peer !is Inet4Address || !peer.isSiteLocalAddress) return false
        return LanSharingAddresses.discover().any { local ->
            val address = InetAddress.getByName(local)
            if (source != null && address != source) return@any false
            NetworkInterface.getByInetAddress(address)?.interfaceAddresses.orEmpty().any localLink@ { link ->
                if (link.address != address || link.networkPrefixLength !in 1..32) return@localLink false
                val bits = link.networkPrefixLength.toInt()
                val mask = -1 shl (32 - bits)
                fun number(ip: InetAddress) = java.nio.ByteBuffer.wrap(ip.address).int
                (number(address) and mask) == (number(peer) and mask)
            }
        }
    }

    fun receive(activity: MainActivity) = receive(activity, TvPairingWire.Transfer.TV)

    fun receiveConfig(activity: MainActivity) = receive(activity, TvPairingWire.Transfer.CONFIG)

    private fun receive(activity: MainActivity, transfer: TvPairingWire.Transfer) = with(activity) {
        if (isFinishing || isDestroyed) return@with
        val config = transfer == TvPairingWire.Transfer.CONFIG
        val title = if (config) "Принять по локальной сети" else "Принять с Android"
        val notice = if (config) "Передача по локальной сети" else "Передача с Android"
        if (config && working()) {
            alert(notice, "MCRF занят. Завершите текущую операцию и откройте приём снова.")
            return@with
        }
        val connectivity = getSystemService(ConnectivityManager::class.java) ?: run {
            alert(notice, "Служба сети недоступна.")
            return@with
        }
        val lanLink = if (config) ConfigShareLan.listenOn(connectivity) else null
        val address = if (config) lanLink?.address else LanSharingAddresses.discover().firstOrNull()?.let(InetAddress::getByName)
        if (address == null) {
            alert(notice, if (config) "Подключите устройство к локальной сети по Wi‑Fi или Ethernet."
                else "Подключите телевизор к локальной сети.")
            return@with
        }
        val server = runCatching {
            ServerSocket().apply {
                try {
                    bind(InetSocketAddress(address, 0))
                    soTimeout = 1000
                } catch (error: Exception) {
                    close()
                    throw error
                }
            }
        }.getOrElse {
            alert(notice, if (config) "Не удалось открыть приём в локальной сети."
                else "Не удалось открыть приём на телевизоре.")
            return@with
        }
        val manager = getSystemService(NsdManager::class.java)
        if (manager == null) {
            server.close()
            alert(notice, "Обнаружение устройств недоступно.")
            return@with
        }
        val multicast = try { if (config) ConfigShareLan.discoveryLock(this, connectivity) else null }
        catch (_: Exception) {
            server.close()
            alert(notice, "Не удалось включить обнаружение устройств в локальной сети.")
            return@with
        }
        val code = TvPairingWire.newCode()
        val status = ConfigShareUi.progressLabel(this, "Готовим приём…")
        val body = EditorLayout.body(this).apply {
            addView(text(if (config) "На другом устройстве нажмите «По локальной сети» и введите этот код."
                else "На телефоне выберите подключение и нажмите «Отправить на ТВ». Введите код с этого экрана.", 14, Loft.INK), space(0, 12))
            addView(text(code, 32, Loft.INK).apply {
                gravity = Gravity.CENTER
                typeface = Typeface.MONOSPACE
                letterSpacing = .12f
            }, space(0, 12))
            addView(status, space(0, 6))
            addView(ConfigShareUi.progressBar(this@with), space(0, 10))
            addView(text("Код действует 2 минуты. После передачи подтвердите импорт.", 13, Loft.MUTED))
        }
        val stopped = AtomicBoolean()
        val unregisterRetried = AtomicBoolean()
        val dialog = ThemedDialogBuilder(this)
            .setTitle(title).setView(CompactUi.scroll(this, body)).setNegativeButton("Закрыть", null).create()
        lateinit var registered: NsdManager.RegistrationListener
        var client: Socket? = null
        val lock = Any()
        fun close() {
            if (!stopped.compareAndSet(false, true)) return
            runCatching { manager.unregisterService(registered) }
            runCatching { server.close() }
            synchronized(lock) { runCatching { client?.close() } }
            runCatching { multicast?.release() }
        }
        fun finish(message: String?, profile: String? = null) = runOnUiThread {
            if (!dialog.isShowing || isFinishing || isDestroyed) return@runOnUiThread
            close()
            dialog.dismiss()
            if (profile != null && config) {
                if (working()) alert(notice, "MCRF занят. Завершите текущую операцию и повторите передачу.")
                else importDialog(profile)
            } else if (profile != null) {
                runCatching { TvTransferredProfile.decode(profile) }
                    .onSuccess { importTvProfile(it) }
                    .onFailure { alert(notice, "Профиль не распознан. Проверьте версию MCRF на телефоне.") }
            } else if (message != null) alert(notice, message)
        }
        registered = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(service: NsdServiceInfo) {
                if (stopped.get()) runCatching { manager.unregisterService(this) }
                else status.post { if (!stopped.get()) status.text = "Ожидаем отправителя…" }
            }
            override fun onRegistrationFailed(service: NsdServiceInfo, code: Int) =
                finish(if (config) "Не удалось объявить устройство в локальной сети."
                    else "Не удалось объявить телевизор в локальной сети.")
            override fun onServiceUnregistered(service: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(service: NsdServiceInfo, code: Int) {
                if (stopped.get() && unregisterRetried.compareAndSet(false, true)) {
                    runCatching { manager.unregisterService(this) }
                }
            }
        }
        val expiryHandler = Handler(mainLooper)
        val expires = SystemClock.elapsedRealtime() + RECEIVE_TIMEOUT_MS
        val expiry = Runnable { close(); finish("Время действия кода истекло. Откройте приём снова.") }
        val showing = showSessionDialog(this, dialog, secure = config) {
            expiryHandler.removeCallbacks(expiry)
            close()
        }
        if (!showing) return@with
        expiryHandler.postDelayed(expiry, RECEIVE_TIMEOUT_MS)
        val info = NsdServiceInfo().apply {
            serviceName = if (config) "MCRF Share" else "MCRF TV"
            serviceType = if (config) CONFIG_TYPE else TV_TYPE
            port = server.localPort
            if (lanLink != null && Build.VERSION.SDK_INT >= 33) network = lanLink.network
        }
        try {
            manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, registered)
        } catch (_: Exception) {
            finish("Не удалось запустить обнаружение в локальной сети.")
            return@with
        }
        Thread({
            var attempts = 0
            try {
                while (!stopped.get() && SystemClock.elapsedRealtime() < expires && attempts < MAX_RECEIVE_ATTEMPTS) {
                    val incoming = try { server.accept() } catch (_: SocketTimeoutException) { continue }
                    val profile = incoming.use { socket ->
                        val allowed = if (lanLink != null) {
                            socket.localAddress == lanLink.address && ConfigShareLan.accepts(connectivity, lanLink, socket.inetAddress)
                        } else isLocal(socket.inetAddress)
                        if (!allowed || SystemClock.elapsedRealtime() >= expires) return@use null
                        synchronized(lock) {
                            if (stopped.get()) return@use null
                            client = socket
                        }
                        attempts++
                        status.post { if (!stopped.get()) status.text = "Проверяем код и принимаем данные…" }
                        try {
                            runCatching { TvPairingWire.exchange(socket, code, null, transfer) }.getOrNull().also { value ->
                                if (value == null) status.post { if (!stopped.get()) status.text = "Ожидаем отправителя…" }
                            }
                        } finally { synchronized(lock) { client = null } }
                    }
                    if (profile != null && SystemClock.elapsedRealtime() < expires && !stopped.get()) {
                        finish(null, profile)
                        return@Thread
                    }
                }
                finish("Время действия кода истекло или исчерпаны попытки. Откройте приём снова.")
            } catch (_: Exception) {
                if (!stopped.get()) finish("Локальная передача прервалась. Попробуйте снова.")
            } finally { close() }
        }, if (config) "mcrf-config-receive" else "mcrf-tv-receive").start()
    }

    fun send(activity: MainActivity, profile: String) = send(activity, profile, TvPairingWire.Transfer.TV)

    fun sendConfig(activity: MainActivity, link: String) = send(activity, link, TvPairingWire.Transfer.CONFIG)

    private fun send(activity: MainActivity, profile: String, transfer: TvPairingWire.Transfer): Unit = with(activity) {
        if (isFinishing || isDestroyed) return@with
        val config = transfer == TvPairingWire.Transfer.CONFIG
        if (config && !transfer.accepts(profile)) {
            alert("Передача по локальной сети", "Не удалось подготовить ссылку MCRF для передачи.")
            return@with
        }
        val input = editor(if (config) "Код с принимающего устройства" else "Код с экрана ТВ").apply {
            tag = if (config) "config-share-lan-code" else "tv-pairing-code"
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(InputFilter.LengthFilter(6))
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            isSaveEnabled = false
            if (config) {
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
                if (android.os.Build.VERSION.SDK_INT >= 30) importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO
                imeOptions = imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            }
        }
        val body = EditorLayout.body(this).apply {
            if (config) addView(text("Откройте приём по локальной сети на втором устройстве.", 14, Loft.INK), space(0, 12))
            addView(input, space(0, 0))
        }
        val entry = ThemedDialogBuilder(this).setTitle(if (config) "Отправить по локальной сети" else "Отправить на ТВ")
            .setView(CompactUi.scroll(this, body))
            .setNegativeButton("Отмена", null).setPositiveButton("Отправить", null).create()
        entry.setOnShowListener {
            entry.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val code = input.text.toString()
                if (code.length != 6 || code.any { it !in '0'..'9' }) {
                    input.error = "Введите шесть цифр"
                    return@setOnClickListener
                }
                entry.dismiss()
                discover(activity, code, profile, transfer)
            }
        }
        showSessionDialog(this, entry, secure = config) { input.text.clear() }
    }

    @Suppress("DEPRECATION")
    private fun discover(activity: MainActivity, code: String, profile: String, transfer: TvPairingWire.Transfer) = with(activity) {
        if (isDestroyed || isFinishing) return@with
        val config = transfer == TvPairingWire.Transfer.CONFIG
        val notice = if (config) "Передача по локальной сети" else "Передача на ТВ"
        val serviceType = if (config) CONFIG_TYPE else TV_TYPE
        val discoveryError = "Не удалось начать поиск в локальной сети."
        val connectivity = getSystemService(ConnectivityManager::class.java) ?: run {
            alert(notice, "Служба сети недоступна.")
            return@with
        }
        if (config && ConfigShareLan.listenOn(connectivity) == null) {
            alert(notice, "Подключите устройство к локальной сети по Wi‑Fi или Ethernet.")
            return@with
        }
        val manager = getSystemService(NsdManager::class.java)
        if (manager == null) {
            alert(notice, "Обнаружение устройств недоступно.")
            return@with
        }
        val multicast = try { if (config) ConfigShareLan.discoveryLock(this, connectivity) else null }
        catch (_: Exception) {
            alert(notice, discoveryError)
            return@with
        }
        val handler = Handler(mainLooper)
        val pending = ArrayDeque<NsdServiceInfo>()
        val seen = HashSet<Pair<String, Network?>>()
        val canceled = AtomicBoolean()
        val discoveryStopRetried = AtomicBoolean()
        val expires = SystemClock.elapsedRealtime() + DISCOVERY_TIMEOUT_MS
        val status = ConfigShareUi.progressLabel(this, if (config) "Ищем принимающее устройство…" else "Ищем телевизор…")
        val body = EditorLayout.body(this).apply {
            addView(status, space(0, 6))
            addView(ConfigShareUi.progressBar(this@with), space(0, 10))
            addView(text("Оба устройства должны быть в одной сети. Держите экран с кодом открытым.", 13, Loft.MUTED))
        }
        val dialog = ThemedDialogBuilder(this).setTitle(if (config) "Поиск принимающего устройства" else "Поиск телевизора")
            .setView(CompactUi.scroll(this, body))
            .setNegativeButton("Отмена", null).create()
        var busy = false
        var socket: Socket? = null
        var resolving: NsdManager.ResolveListener? = null
        lateinit var listener: NsdManager.DiscoveryListener
        fun finish(message: String) {
            if (!dialog.isShowing || isDestroyed || isFinishing) return
            dialog.dismiss()
            alert(notice, message)
        }
        fun next() {
            if (busy || canceled.get() || pending.isEmpty() || SystemClock.elapsedRealtime() >= expires) return
            busy = true
            val discovered = pending.removeFirst()
            val discoveredOn = if (config && Build.VERSION.SDK_INT >= 33) discovered.network else null
            try {
                val resolver = object : NsdManager.ResolveListener {
                    override fun onResolveFailed(service: NsdServiceInfo, error: Int) = handler.post {
                        if (resolving !== this) return@post
                        resolving = null
                        busy = false
                        next()
                    }.let { Unit }
                    override fun onServiceResolved(service: NsdServiceInfo) {
                        handler.post {
                            if (canceled.get() || resolving !== this) return@post
                            resolving = null
                            val candidate = Socket()
                            socket = candidate
                            status.text = "Проверяем код и отправляем данные…"
                            Thread({
                                val sent = candidate.use {
                                    runCatching {
                                        require(!canceled.get() && SystemClock.elapsedRealtime() < expires && service.port in 1..65535)
                                        if (config) {
                                            if (Build.VERSION.SDK_INT >= 33) require(service.network == discoveredOn)
                                            val hosts = if (Build.VERSION.SDK_INT >= 34) service.hostAddresses else listOfNotNull(service.host)
                                            val route = hosts.asSequence().filterIsInstance<Inet4Address>().take(8)
                                                .firstNotNullOfOrNull { host ->
                                                    ConfigShareLan.connectOn(connectivity, host, discoveredOn)?.let { host to it }
                                                } ?: error("No directly connected LAN peer")
                                            val (host, link) = route
                                            link.network.bindSocket(candidate)
                                            candidate.bind(InetSocketAddress(link.address, 0))
                                            candidate.connect(InetSocketAddress(host, service.port), 2500)
                                            require(ConfigShareLan.accepts(connectivity, link, host))
                                        } else {
                                            val host = service.host ?: error("No LAN address")
                                            require(isLocal(host))
                                            val network = connectivity.allNetworks.firstOrNull { candidateNetwork ->
                                                val capabilities = connectivity.getNetworkCapabilities(candidateNetwork)
                                                capabilities != null && !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                                                    connectivity.getLinkProperties(candidateNetwork)?.linkAddresses.orEmpty().any { isLocal(host, it.address) }
                                            } ?: error("No physical LAN route")
                                            network.bindSocket(candidate)
                                            candidate.connect(InetSocketAddress(host, service.port), 2500)
                                        }
                                        require(!canceled.get() && SystemClock.elapsedRealtime() < expires)
                                        TvPairingWire.exchange(candidate, code, profile, transfer)
                                    }.isSuccess
                                }
                                handler.post {
                                    if (canceled.get()) return@post
                                    socket = null
                                    busy = false
                                    if (sent) finish(if (config) "Данные переданы. Подтвердите импорт на принимающем устройстве."
                                        else "Подключение передано. Подтвердите импорт на телевизоре.")
                                    else {
                                        status.text = if (config) "Ищем принимающее устройство…" else "Ищем телевизор…"
                                        next()
                                    }
                                }
                            }, if (config) "mcrf-config-send" else "mcrf-tv-send").start()
                        }
                    }
                }
                resolving = resolver
                manager.resolveService(discovered, resolver)
            } catch (_: Exception) {
                resolving = null
                busy = false
                handler.post { next() }
            }
        }
        listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) {
                if (canceled.get()) runCatching { manager.stopServiceDiscovery(this) }
            }
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStopDiscoveryFailed(type: String, error: Int) {
                if (canceled.get() && discoveryStopRetried.compareAndSet(false, true)) {
                    runCatching { manager.stopServiceDiscovery(this) }
                }
            }
            override fun onStartDiscoveryFailed(type: String, error: Int) {
                handler.post { finish(discoveryError) }
            }
            override fun onServiceLost(service: NsdServiceInfo) = Unit
            override fun onServiceFound(service: NsdServiceInfo) {
                handler.post {
                    val network = if (config && Build.VERSION.SDK_INT >= 33) service.network ?: return@post else null
                    if (!canceled.get() && service.serviceType.trimEnd('.').equals(serviceType.trimEnd('.'), true) &&
                        seen.size < MAX_DISCOVERED_SERVICES && seen.add(service.serviceName to network)) {
                        pending.addLast(service)
                        next()
                    }
                }
            }
        }
        val timeout = Runnable {
            finish(if (config) "Данные не переданы. Проверьте код, сеть и открытый экран приёма."
                else "Подключение не передано. Проверьте код, сеть и открытый экран приёма на ТВ.")
        }
        fun close() {
            canceled.set(true)
            handler.removeCallbacks(timeout)
            runCatching { manager.stopServiceDiscovery(listener) }
            if (Build.VERSION.SDK_INT >= 34 ||
                (Build.VERSION.SDK_INT == 33 && SdkExtensions.getExtensionVersion(Build.VERSION_CODES.TIRAMISU) >= 7)
            ) runCatching { resolving?.let(manager::stopServiceResolution) }
            resolving = null
            pending.clear()
            runCatching { socket?.close() }
            socket = null
            runCatching { multicast?.release() }
        }
        if (!showSessionDialog(this, dialog, secure = config, close = ::close)) return@with
        handler.postDelayed(timeout, DISCOVERY_TIMEOUT_MS)
        try {
            if (config && Build.VERSION.SDK_INT >= 33) {
                manager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, ConfigShareLan.discoveryRequest(), mainExecutor, listener)
            } else manager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (_: Exception) { finish(discoveryError) }
    }

    private fun showSessionDialog(activity: MainActivity, dialog: AlertDialog, secure: Boolean, close: () -> Unit): Boolean {
        if (secure) dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        var closed = false
        val lifecycle = object : Application.ActivityLifecycleCallbacks {
            fun release() {
                if (closed) return
                closed = true
                activity.unregisterActivityLifecycleCallbacks(this)
                close()
            }

            override fun onActivityStopped(owner: Activity) {
                if (owner !== activity) return
                release()
                dialog.dismiss()
            }

            override fun onActivityDestroyed(owner: Activity) = onActivityStopped(owner)
            override fun onActivityCreated(owner: Activity, saved: Bundle?) = Unit
            override fun onActivityStarted(owner: Activity) = Unit
            override fun onActivityResumed(owner: Activity) = Unit
            override fun onActivityPaused(owner: Activity) = Unit
            override fun onActivitySaveInstanceState(owner: Activity, state: Bundle) = Unit
        }
        activity.registerActivityLifecycleCallbacks(lifecycle)
        dialog.setOnDismissListener { lifecycle.release() }
        return try {
            dialog.show()
            true
        } catch (_: WindowManager.BadTokenException) {
            lifecycle.release()
            false
        }
    }
}
