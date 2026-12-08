package org.mcrf.client

import org.junit.Assert.assertEquals
import org.junit.Test

class LiveConnectionSnapshotTest {
    @Test fun bsSnapshotKeepsTcpOnlyScopeEvenWhenEmpty() {
        assertEquals(LiveConnectionSnapshot.Available(emptyList(),false,protectedTcp=true),
            LiveConnectionSnapshot.fromBsTcp(BsLiveTcpReply.Available(emptyList(),false)))
        assertEquals(LiveConnectionSnapshot.Available(listOf(
            LiveConnectionSnapshot.Row("tcp","192.0.2.10:443",null,null)),true,protectedTcp=true),
            LiveConnectionSnapshot.fromBsTcp(BsLiveTcpReply.Available(listOf("192.0.2.10:443"),true)))
    }
    @Test fun compactPacketSnapshotIsExplicitlyObservedTcpWithNoCounters() {
        val row="tcp\t[2001:db8::1]:443\t-\t-"
        assertEquals(LiveConnectionSnapshot.Available(listOf(
            LiveConnectionSnapshot.Row("tcp","[2001:db8::1]:443",null,null)),false,true),
            LiveConnectionSnapshot.fromPacketTcp(arrayOf("complete",row)))
        for(invalid in listOf("udp\t192.0.2.1:443\t-\t-","tcp\texample.test:443\t-\t-",
            "tcp\t192.0.2.1:443\t0\t0")) {
            assertEquals(LiveConnectionSnapshot.Unavailable,
                LiveConnectionSnapshot.fromPacketTcp(arrayOf("complete",invalid)))
        }
    }
    @Test fun steersMissingCountersStayUnavailableAndDoNotBecomeZeroBytes() {
        val rows=arrayOf("complete","tcp\t[2001:db8::1]:443\t-\t-")
        assertEquals(LiveConnectionSnapshot.Unavailable,LiveConnectionSnapshot.fromAdapter(rows))
        assertEquals(LiveConnectionSnapshot.Available(listOf(LiveConnectionSnapshot.Row("tcp","[2001:db8::1]:443",null,null)),false),
            LiveConnectionSnapshot.fromAdapter(rows,allowUnknownCounters=true))
        assertEquals(LiveConnectionSnapshot.Unavailable,
            LiveConnectionSnapshot.fromAdapter(arrayOf("complete","tcp\t127.0.0.1:443\t-\t7"),allowUnknownCounters=true))
    }
    @Test fun acceptsOnlyBoundedTypedDestinationCounters() {
        val row="tcp\texample.test:443\t7\t19"
        val expected=LiveConnectionSnapshot.Row("tcp","example.test:443",7,19)
        assertEquals(LiveConnectionSnapshot.Available(listOf(expected),false),
            LiveConnectionSnapshot.fromAdapter(arrayOf("complete",row)))
        assertEquals(LiveConnectionSnapshot.Available(List(64){expected},true),
            LiveConnectionSnapshot.fromAdapter(arrayOf("truncated",*Array(64){row})))
        assertEquals(LiveConnectionSnapshot.Unavailable,
            LiveConnectionSnapshot.fromAdapter(arrayOf("truncated",*Array(65){row})))
    }

    @Test fun distinguishesEmptySampleFromUnavailableAndRejectsUnstructuredFields() {
        assertEquals(LiveConnectionSnapshot.Available(emptyList(),false),
            LiveConnectionSnapshot.fromAdapter(arrayOf("complete")))
        for(value in listOf(null,"complete",arrayOf("not-a-status"),arrayOf("complete",null),
            arrayOf("complete","tcp\thttps://user:password@example.test:443\t0\t0"),
            arrayOf("complete","udp\t[2001:db8::1]:65536\t0\t0"),
            arrayOf("complete","tcp\texample.test:443\t0\t-1"),
            arrayOf("complete","tcp\texample.test:443\t0\t1\textra"))) {
            assertEquals(LiveConnectionSnapshot.Unavailable,LiveConnectionSnapshot.fromAdapter(value))
        }
    }
}
