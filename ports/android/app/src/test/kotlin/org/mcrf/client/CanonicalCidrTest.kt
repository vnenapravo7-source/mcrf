package org.mcrf.client

import org.junit.Assert.*
import org.junit.Test

class CanonicalCidrTest {
    @Test fun canonicalCidrKeepsMasksAndSpecialNetworksWithoutBareIpFiltering(){
        for(ip in listOf("0.0.0.0","127.0.0.1","255.255.255.255","192.168.1.1")){
            for(mask in 0..32){
                val value="$ip/$mask"
                assertTrue(value,CanonicalIpv4.cidr(value))
                assertEquals(listOf(value),RouteRules.parse("$value # retained network").getValue("ip_cidr"))
            }
        }
        assertEquals(listOf("1.2.3.4/+1","1.2.3.4/01"),RouteRules.parse("1.2.3.4/+1\n1.2.3.4/01").getValue("ip_cidr"))
    }
    @Test fun noncanonicalOrOtherSyntaxStillUsesValidatedOriginalPath(){
        for(value in listOf("01.2.3.4/24","::1/128","IP-CIDR,1.2.3.4/24,no-resolve","1.2.3.4/33","1.2.3.4/-1","1.2.3.4/24/0","256.2.3.4/24","1.2.3.4/24 extra"))assertFalse(value,CanonicalIpv4.cidr(value))
        val parsed=RouteRules.parse("IP-CIDR,1.2.3.4/24,no-resolve\n::1/128\nDOMAIN,fixture.invalid\napp:org.example.client\ngeoip:ru")
        assertEquals(listOf("1.2.3.4/24","::1/128"),parsed.getValue("ip_cidr"))
        assertEquals(listOf("fixture.invalid"),parsed.getValue("domain"))
        assertEquals(listOf("org.example.client"),parsed.getValue("package_name"))
        assertEquals(listOf("ru"),parsed.getValue("geoip"))
        for(value in listOf("1.2.3.4/33","1.2.3.4/-1","256.2.3.4/24","1.2.3.4/24/0"))assertThrows(IllegalArgumentException::class.java){RouteRules.parse(value)}
    }
}
