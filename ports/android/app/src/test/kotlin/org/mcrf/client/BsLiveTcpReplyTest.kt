package org.mcrf.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BsLiveTcpReplyTest {
    @Test fun journalConnectionRowsKeepOpaqueCountersAndTruncation() {
        val reply = BsLiveTcpReply.Available(listOf("192.0.2.10:443", "[2001:db8::2]:80"), true)
        assertEquals(LiveConnectionSnapshot.Available(listOf(
            LiveConnectionSnapshot.Row("tcp", "192.0.2.10:443", null, null),
            LiveConnectionSnapshot.Row("tcp", "[2001:db8::2]:80", null, null)
        ), true, protectedTcp=true), LiveConnectionSnapshot.fromBsTcp(reply))
        assertEquals(LiveConnectionSnapshot.Unavailable, LiveConnectionSnapshot.fromBsTcp(null))
        assertEquals(LiveConnectionSnapshot.Unavailable,
            LiveConnectionSnapshot.fromBsTcp(BsLiveTcpReply.Available(List(65) { "192.0.2.10:443" }, false)))
    }

    @Test fun checksVersionAndTheExactPositiveOwnerAndRequest() {
        val line = "$HEADER complete 192.0.2.24:443"
        assertNull(BsLiveTcpReply.parse(line, 0, 42, 13))
        assertNull(BsLiveTcpReply.parse(line, 2, 42, 13))
        assertNull(BsLiveTcpReply.parse(line, 1, 43, 13))
        assertNull(BsLiveTcpReply.parse(line, 1, 42, 12))
        assertNull(BsLiveTcpReply.parse("MCRF_BS_LIVE_TCP_RESULT 042 13 complete", 1, 42, 13))
        assertNull(BsLiveTcpReply.parse("MCRF_BS_LIVE_TCP_RESULT 42 013 complete", 1, 42, 13))
        assertNull(BsLiveTcpReply.parse("MCRF_BS_LIVE_TCP_RESULT 0 0 complete", 1, 0, 0))
        assertEquals(BsLiveTcpReply.Available(listOf("192.0.2.24:443"), false), parse(line))
    }

    @Test fun distinguishesUnavailableCompleteAndTruncatedEmpty() {
        assertEquals(BsLiveTcpReply.Unavailable, parse("$HEADER unavailable"))
        assertEquals(BsLiveTcpReply.Available(emptyList(), false), parse("$HEADER complete"))
        assertEquals(BsLiveTcpReply.Available(emptyList(), true), parse("$HEADER truncated"))
        assertNull(parse("$HEADER unavailable 192.0.2.1:443"))
        assertNull(parse("$HEADER unsupported"))
        assertNull(parse("$HEADER complete "))
        assertNull(parse("$HEADER complete\t192.0.2.1:443"))
        assertNull(parse("$HEADER complete\n"))
    }

    @Test fun acceptsOnlyNumericCanonicalRustSocketAddresses() {
        val endpoints = listOf("192.0.2.1:1", "[2001:db8::1]:65535", "[::1]:443",
            "[2001:0:1:2:3:4:5:6]:8444", "[1:2::3:0:0:4]:443",
            "[::ffff:192.0.2.1]:443", "[::c000:201]:443", "[fe80::1]:443")
        assertEquals(BsLiveTcpReply.Available(endpoints, false), parse("$HEADER complete ${endpoints.joinToString(" ")}"))
        for (bad in listOf("example.test:443", "https://192.0.2.1:443", "user@192.0.2.1:443", "192.0.2.1:443/info",
            "192.0.002.1:443", "192.0.2.1:0443", "256.0.0.1:443", "0.0.0.0:443", "192.0.2.1:+443",
            "192.0.2.1:0", "192.0.2.1:65536", "2001:db8::1:443", "[::]:443", "[::1%3]:443", "[::FFFF:192.0.2.1]:443",
            "[2001:0db8::1]:443", "[2001:db8:0:0:0:0:0:1]:443", "[1:2:0:0:3::4]:443",
            "[1:2::3:4:5:6:7]:443", "[::ffff:c000:201]:443", "[::192.0.2.1]:443", "[2001:::1]:443")) {
            assertNull(bad, parse("$HEADER complete $bad"))
        }
    }

    @Test fun capsRowsAndPreservesDistinctSocketsToTheSameEndpoint() {
        val row = "[aaaa:bbbb:cccc:dddd:eeee:ffff:1111:2222]:65535"
        val allowed=List(64){row}
        assertEquals(BsLiveTcpReply.Available(allowed,true),parse("$HEADER truncated ${allowed.joinToString(" ")}"))
        assertNull(parse("$HEADER complete ${List(65){row}.joinToString(" ")}"))
        assertNull(parse("$HEADER complete ${"0".repeat(4096)}"))
    }

    private fun parse(line: String) = BsLiveTcpReply.parse(line, BsLiveTcpReply.CONTRACT, 42, 13)

    private companion object {
        const val HEADER = "MCRF_BS_LIVE_TCP_RESULT 42 13"
    }
}
