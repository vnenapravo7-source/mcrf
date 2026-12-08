package org.mcrf.client

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import android.os.SystemClock
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

internal object ConfigShareImportRuntime {
    private const val STOPPING = "Остановка движка…"
    private const val STOP_TIMEOUT_MS = 30_000L
    private const val CONNECTION_FAILURE = "Соединение ещё не остановилось. Дождитесь остановки и повторите проверку ключа."
    private const val PROBE_FAILURE = "Замер серверов ещё останавливается. Повторите проверку ключа."

    private fun connectionActive(): Boolean {
        val status = McrfVpnService.status
        return McrfVpnService.hasActiveSession() || McrfVpnService.ownsSystemTunnel() ||
            McrfVpnService.directTunActive() || McrfVpnService.wifiPaused() ||
            ConnectionPresentation.pending(status) || status.startsWith("VPN подключён") || status.startsWith("Прокси ")
    }

    fun requireIdle() {
        require(!connectionActive() && !McrfVpnService.cleanupPending()) { CONNECTION_FAILURE }
        require(ProbeCoordinator.measurements == null) { PROBE_FAILURE }
    }

    /** Called on the client worker only after approval of a validated, current preview. */
    fun stopAndAwait(context: Context, probing: () -> Boolean) {
        check(Looper.myLooper() != Looper.getMainLooper())
        val deadline = SystemClock.elapsedRealtime() + STOP_TIMEOUT_MS
        val stopped = if (connectionActive() && McrfVpnService.status != STOPPING) {
            val result = ArrayBlockingQueue<Int>(1)
            val receiver = object : ResultReceiver(Handler(Looper.getMainLooper())) {
                override fun onReceiveResult(resultCode: Int, resultData: Bundle?) { result.offer(resultCode) }
            }
            context.startService(Intent(context, McrfVpnService::class.java).setAction(McrfVpnService.STOP)
                .putExtra(McrfVpnService.STOP_COMPLETION, receiver))
            result
        } else null
        val awaitProbe = ProbeCoordinator.requestImportQuiescence(context)
        if (stopped != null) {
            require(stopped.poll((deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L), TimeUnit.MILLISECONDS) == 0) {
                CONNECTION_FAILURE
            }
        }
        try {
            awaitProbe()
        } catch (_: IllegalStateException) {
            throw IllegalArgumentException(PROBE_FAILURE)
        }
        // An earlier STOP can already be in its asynchronous cleanup when the user approves.
        while (McrfVpnService.cleanupPending()) {
            require(SystemClock.elapsedRealtime() < deadline) { CONNECTION_FAILURE }
            Thread.sleep(50)
        }
        // Native retirement is acknowledged first, then the client clears its measurement owner.
        while (probing()) {
            require(SystemClock.elapsedRealtime() < deadline) { PROBE_FAILURE }
            Thread.sleep(50)
        }
        requireIdle()
    }
}
