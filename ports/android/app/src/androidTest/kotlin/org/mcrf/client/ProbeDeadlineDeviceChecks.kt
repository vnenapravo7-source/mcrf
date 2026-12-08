package org.mcrf.client

import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal object ProbeDeadlineDeviceChecks {
    fun run(test: Instrumentation, report: Bundle, deadline: PingDeadline) {
        val context = test.targetContext
        check(context.packageName == "org.mcrf.client.onboardingfixture")
        val limit = checkNotNull(deadline.millis).toLong()
        val activity = test.startActivitySync(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("test_no_prompts", true))
        try {
            val address = ProbeRoundDeviceChecks.physicalAddress(context)
            ServerSocket(0, 1, address).use { quick ->
                ServerSocket(0, 1, address).use { slow ->
                    val slowConnected = CountDownLatch(1)
                    val slowClosed = CountDownLatch(1)
                    fun accept(endpoint: ServerSocket, reject: Boolean) = Thread {
                        runCatching {
                            endpoint.accept().use { socket ->
                                socket.soTimeout = 18_000
                                if (reject) {
                                    val input = socket.getInputStream()
                                    check(input.read() == 5)
                                    val methods = input.read()
                                    repeat(methods) { check(input.read() >= 0) }
                                    socket.getOutputStream().write(byteArrayOf(5, -1))
                                } else {
                                    slowConnected.countDown()
                                    try { while (socket.getInputStream().read() >= 0) Unit }
                                    catch (_: java.net.SocketException) { /* The peer may reset the retired socket. */ }
                                    slowClosed.countDown()
                                }
                            }
                        }
                    }.apply { isDaemon = true; start() }
                    val quickThread = accept(quick, true)
                    val slowThread = accept(slow, false)
                    val host = checkNotNull(address.hostAddress)
                    val nodes = listOf(quick, slow).map { ServerImport.read("socks5://$host:${it.localPort}").single() }
                    val start = SystemClock.elapsedRealtime()
                    val result = ProbeCoordinator.measureCatalogue(context, nodes, ProbeCoordinator.cancellationToken(), deadline).delays
                    val elapsed = SystemClock.elapsedRealtime() - start
                    check(slowConnected.count == 0L) { "Slow server was not exercised" }
                    val endedBeforeLimit = elapsed < limit-50
                    check(elapsed <= limit+1_100 && (!endedBeforeLimit || deadline==PingDeadline.TWELVE)) {
                        "Group deadline elapsed ${elapsed}ms"
                    }
                    val expectedSlow = if (endedBeforeLimit) -1L else PingStatus.SLOW_RESPONSE
                    check(result.toMap() == mapOf(nodes[0].id to -1L, nodes[1].id to expectedSlow)) { "Unexpected deadline result" }
                    ProbeCoordinator.awaitQuiescent(context)
                    check(slowClosed.await(6, TimeUnit.SECONDS)) { "Timed-out socket remained open" }
                    quickThread.join(1000)
                    slowThread.join(1000)
                    report.putLong("elapsedMs", elapsed)
                    report.putString("probeDeadline", if (endedBeforeLimit)
                        "PASS: both checks completed before the group deadline" else
                        "PASS: one group deadline preserves the early failure, marks the pending server, and closes its socket")
                }
            }
        } finally {
            test.runOnMainSync { activity.finish() }
        }
    }
}
