package org.mcrf.client

import java.util.concurrent.FutureTask
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BsLiveTcpOwnerChannelTest {
    @Test fun unsupportedNeverQueuesOrAcceptsAChildSnapshot() {
        val fixture = Fixture(contract = 0)
        assertFalse(fixture.channel.supported)
        assertNull(fixture.channel.request())
        assertTrue(fixture.channel.offer(reply(1, "complete 192.0.2.10:443")))
        assertTrue(fixture.sent.isEmpty())
    }

    @Test fun oneRequestAtATimeRejectsStaleWrongOwnerAndMalformedReplies() {
        val fixture = Fixture()
        val result = fixture.sample()
        assertEquals("BS_NATIVE_LIVE_TCP|42|1\n", fixture.command())
        assertNull(fixture.channel.request())
        assertFalse(fixture.channel.offer("MCRF_BS_HEALTH_RESULT 42 1 20"))
        assertTrue(fixture.channel.offer("MCRF_BS_LIVE_TCP_RESULT 43 1 complete"))
        assertTrue(fixture.channel.offer(reply(2, "complete")))
        assertTrue(fixture.channel.offer(reply(1, "complete private.test:443")))
        assertFalse(result.isDone)
        assertTrue(fixture.channel.offer(reply(1, "complete 192.0.2.10:443")))
        assertEquals(BsLiveTcpReply.Available(listOf("192.0.2.10:443"), false), result.get(2, TimeUnit.SECONDS))
    }

    @Test fun closeWakesTheWaiterAndConsumesAnyLateReply() {
        val fixture = Fixture()
        val result = fixture.sample()
        assertEquals("BS_NATIVE_LIVE_TCP|42|1\n", fixture.command())
        fixture.channel.close()
        // This must finish well before the ordinary request timeout.
        assertNull(result.get(400, TimeUnit.MILLISECONDS))
        assertTrue(fixture.channel.offer(reply(1, "complete 192.0.2.10:443")))
        fixture.now.set(2_000)
        assertNull(fixture.channel.request())
        assertTrue(fixture.sent.isEmpty())
    }

    @Test fun timeoutReleasesTheSlotWithoutReusingItsIdOrBurdeningTheChild() {
        val fixture = Fixture(timeoutMs = 50)
        assertNull(fixture.channel.request())
        assertEquals("BS_NATIVE_LIVE_TCP|42|1\n", fixture.command())
        assertNull(fixture.channel.request())
        assertTrue(fixture.sent.isEmpty())
        fixture.now.set(1_200)
        assertTrue(fixture.channel.offer(reply(1, "complete")))
        assertNull(fixture.channel.request())
        assertEquals("BS_NATIVE_LIVE_TCP|42|2\n", fixture.command())
    }

    @Test fun queueRejectionLeavesTheChannelUsableAndDoesNotRecycleTheId() {
        val fixture = Fixture()
        fixture.acceptCommands.set(false)
        assertNull(fixture.channel.request())
        assertTrue(fixture.sent.isEmpty())
        fixture.acceptCommands.set(true)
        val result = fixture.sample()
        assertEquals("BS_NATIVE_LIVE_TCP|42|2\n", fixture.command())
        assertTrue(fixture.channel.offer(reply(2, "unavailable")))
        assertEquals(BsLiveTcpReply.Unavailable, result.get(2, TimeUnit.SECONDS))
    }

    @Test fun lossOfCurrentOwnerPreventsReplyAndFurtherRequests() {
        val fixture = Fixture(timeoutMs = 250)
        val result=fixture.sample()
        assertEquals("BS_NATIVE_LIVE_TCP|42|1\n",fixture.command())
        fixture.current.set(false)
        assertTrue(fixture.channel.offer(reply(1,"complete 192.0.2.10:443")))
        assertNull(result.get(2,TimeUnit.SECONDS))
        fixture.now.set(1_200)
        assertNull(fixture.channel.request())
        assertTrue(fixture.sent.isEmpty())
    }

    private class Fixture(contract: Int = BsLiveTcpReply.CONTRACT, timeoutMs: Long = 750) {
        val now = AtomicLong()
        val current = AtomicBoolean(true)
        val acceptCommands = AtomicBoolean(true)
        val sent = LinkedBlockingQueue<String>()
        val channel = BsLiveTcpOwnerChannel(42,contract,current::get,now::get,
            { acceptCommands.get() && sent.offer(it.toString(Charsets.US_ASCII)) },timeoutMs)
        fun sample(): FutureTask<BsLiveTcpReply?> =
            FutureTask<BsLiveTcpReply?> { channel.request() }.also { task -> thread(isDaemon=true) { task.run() } }
        fun command(): String? = sent.poll(2, TimeUnit.SECONDS)
    }

    private fun reply(id: Long, payload: String) = "MCRF_BS_LIVE_TCP_RESULT 42 $id $payload"
}
