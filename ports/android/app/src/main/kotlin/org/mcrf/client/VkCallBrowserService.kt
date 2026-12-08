package org.mcrf.client

import android.app.Application
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.os.SystemClock
import android.webkit.WebView
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

private const val OPEN = 1
private const val CANCEL = 2
private const val RESULT = 3

/** Both the visible login and the TURN WebView use the main application's cookie store. */
internal class VkCallBrowserService : Service() {
    private class Call(val browser: VkCallTurnWeb, val peer: IBinder, val death: IBinder.DeathRecipient)

    private val calls = mutableMapOf<String, Call>()
    private val main = Handler(Looper.getMainLooper())
    private val messages = Messenger(Handler(Looper.getMainLooper(), ::receive))
    override fun onBind(intent: Intent?): IBinder = messages.binder

    private fun receive(message: Message): Boolean {
        if (message.sendingUid != Process.myUid()) return true
        val id = message.data.getString("id") ?: return true
        val sender = message.replyTo ?: return true
        if (message.what == CANCEL) {
            if (calls[id]?.peer == sender.binder) retire(id)?.browser?.cancel()
            return true
        }
        if (message.what != OPEN || id.length != 36 || id in calls) return true
        val owner = message.data.getString("owner").orEmpty()
        val hash = message.data.getString("hash").orEmpty()
        val line = message.data.getString("request").orEmpty()
        val request = VkCallTurnWire.Request.parse(line, setOf(hash))
        val account = VkRelayAccount(AndroidDeployStore(this))
        fun current() = runCatching { account.callSessionOwner() }.getOrNull() == owner
        if (request == null || calls.size >= 24 || !current()) {
            reply(sender, id, null, false)
            return true
        }
        fun loginNeeded() {
            if(!current())return
            val now=SystemClock.elapsedRealtime()
            pending.updateAndGet { previous ->
                previous?.takeIf {it.owner==owner&&now<it.expiresAt}?:PendingLogin(owner,hash,now+10*60_000L)
            }
            try {account.requireBrowserLogin(owner)}catch(_:Exception) {
                android.util.Log.e("MCRF","VK session status could not be saved; browser request denied")
            }
        }
        if(!account.browserSessionAllowed()||account.browserSessionProof()?.let { !VkBrowserSessionBinding.matches(it) }==true) {
            loginNeeded()
            reply(sender,id,null,true)
            return true
        }

        val peer = sender.binder
        val death = IBinder.DeathRecipient { main.post { retire(id)?.browser?.cancel() } }
        if (runCatching { peer.linkToDeath(death, 0) }.isFailure) return true
        val browser = VkCallTurnWeb(applicationContext, request, ::current) { bytes, loginRequired ->
            if (retire(id) != null) {
                if (loginRequired && current()) {
                    loginNeeded()
                }
                reply(sender, id, bytes, loginRequired)
            }
        }
        calls[id] = Call(browser, peer, death)
        browserInitialized = true
        browser.start()
        return true
    }

    private fun retire(id: String): Call? = calls.remove(id)?.also { call ->
        runCatching { call.peer.unlinkToDeath(call.death, 0) }
    }

    private fun reply(sender: Messenger, id: String, bytes: ByteArray?, loginRequired: Boolean) {
        val copy = bytes?.clone()
        try {
            sender.send(Message.obtain(null, RESULT).apply {
                data = Bundle().apply {
                    putString("id", id)
                    putByteArray("reply", copy)
                    putBoolean("loginRequired", loginRequired)
                }
            })
        } catch (_: android.os.RemoteException) {
            copy?.fill(0)
        }
    }

    override fun onDestroy() {
        calls.keys.toList().forEach { retire(it)?.browser?.cancel() }
        super.onDestroy()
    }

    internal class PendingLogin(val owner: String, val hash: String, val expiresAt: Long) {
        override fun toString() = "VkCallBrowserService.PendingLogin(redacted)"
    }

    companion object {
        private val pending = AtomicReference<PendingLogin?>()
        private var browserInitialized = false // Main thread, for the application's cookie process.

        fun prepareBrowser(context: Context, current: () -> Boolean) {
            val app = context.applicationContext
            if (Application.getProcessName() != app.packageName) return
            Handler(Looper.getMainLooper()).post {
                if (!browserInitialized && current()) {
                    // Initialize the local runtime only. OPEN still owns the URL, cookies and request.
                    browserInitialized = runCatching {
                        WebView(app).destroy()
                        BsStartupTimeline.BROWSER_WARMED.mark()
                    }.isSuccess
                }
            }
        }

        fun pendingLogin(owner: String?): PendingLogin? = pending.get()
            ?.takeIf { it.owner == owner && SystemClock.elapsedRealtime() < it.expiresAt }

        fun finishLogin(owner: String?, login: PendingLogin): Boolean =
            pendingLogin(owner) === login && pending.compareAndSet(login, null)
    }
}

internal class VkCallBrowserClient(
    context: Context,
    private val request: String,
    private val hash: String,
    private val owner: String,
    private val deliver: (ByteArray?, Boolean) -> Unit,
) : ServiceConnection {
    private val app = context.applicationContext
    private val id = UUID.randomUUID().toString()
    private val main = Handler(Looper.getMainLooper())
    private var service: Messenger? = null
    private var bound = false
    private var finished = false
    private val timeout = Runnable { complete(null, false, abort = true) }
    private val replies = Messenger(Handler(Looper.getMainLooper()) { message ->
        val correct = message.sendingUid == Process.myUid() && message.what == RESULT && message.data.getString("id") == id
        if (correct) {
            val bytes = message.data.getByteArray("reply")
            try {
                complete(bytes, message.data.getBoolean("loginRequired"), abort = false)
            } finally {
                bytes?.fill(0)
            }
        }
        true
    })

    fun start() = main.post {
        if (finished) return@post
        BsStartupTimeline.BROWSER_BIND.mark()
        bound = runCatching {
            app.bindService(Intent(app, VkCallBrowserService::class.java), this, Context.BIND_AUTO_CREATE)
        }.getOrDefault(false)
        if (bound) main.postDelayed(timeout, 33_000) else complete(null, false, abort = false)
    }

    fun cancel() = main.post { detach(abort = true) }

    override fun onServiceConnected(name: ComponentName, binder: IBinder) {
        if (finished) return
        BsStartupTimeline.BROWSER_BOUND.mark()
        service = Messenger(binder)
        if (!send(OPEN)) complete(null, false, abort = false)
    }

    override fun onServiceDisconnected(name: ComponentName) = complete(null, false, abort = false)
    override fun onBindingDied(name: ComponentName) = complete(null, false, abort = false)
    override fun onNullBinding(name: ComponentName) = complete(null, false, abort = false)

    private fun send(op: Int): Boolean = runCatching {
        checkNotNull(service).send(Message.obtain(null, op).apply {
            replyTo = replies
            data = Bundle().apply {
                putString("id", id)
                if (op == OPEN) {
                    putString("owner", owner)
                    putString("hash", hash)
                    putString("request", request)
                }
            }
        })
    }.isSuccess

    private fun complete(bytes: ByteArray?, loginRequired: Boolean, abort: Boolean) {
        if (finished) return
        detach(abort)
        deliver(bytes, loginRequired)
    }

    private fun detach(abort: Boolean) {
        if (finished) return
        finished = true
        main.removeCallbacks(timeout)
        if (abort && service != null) send(CANCEL)
        service = null
        if (bound) {
            bound = false
            app.unbindService(this)
        }
    }
}
