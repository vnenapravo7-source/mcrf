package org.mcrf.engines.singbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SingBoxLiveConnectionsTest {
    @Test fun activeNumericAndDomainEndpointsCarryOnlyCounters() {
        assertEquals("tcp\t[2001:db8::1]:443\t2\t3",
            SingBoxConnectionRow.encode(0,"tcp","[2001:db8::1]:443",2,3))
        assertEquals("udp\texample.test:53\t0\t1",
            SingBoxConnectionRow.encode(0,"udp","example.test:53",0,1))
    }

    @Test fun closedEntriesAndMalformedOrSensitiveEndpointTextDoNotCrossTheAdapter() {
        assertNull(SingBoxConnectionRow.encode(1,"tcp","example.test:80",2,3))
        assertNull(SingBoxConnectionRow.encode(0,"unknown","example.test:443",2,3))
        assertNull(SingBoxConnectionRow.encode(0,"tcp","example.test:443",-1,3))
        for(value in listOf("https://user:pass@example.test:443","example.test:443/password",
            "user@example.test:443","example.test:443\tpassword","example.test:65536","example.test:0")) {
            assertNull(value,SingBoxConnectionRow.encode(0,"tcp",value,2,3))
        }
    }
}
