package org.mcrf.client

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SettingsLogSnapshotTest {
    @Test fun vpnProxyFlagsAndDnsAppearButCredentialsNeverDo() {
        val root=JSONObject().put("clientTun",ClientTunSettings(ipv6=false,ipv4Compatibility=true,mixedEnabled=false,shareLan=true).json()
            .put("customInbounds","""[{"type":"socks","users":[{"username":"private-user","password":"private-pass"}]}]"""))
            .put("localProxy",JSONObject().put("enabled",true).put("username","private-user").put("password","private-pass"))
            .put("coreTuning",CoreTuningSettings(insecure=true,apiSecret="private-api").json())
        val routing=JSONObject().put("globalDns",JSONObject().put("provider","Свой").put("protocol","DoH")
            .put("custom","https://private-user:private-pass@dns.example:8443/private-path?token=private-query"))
        val prefs=mapOf("hideVpnFromApps" to false,"automatic" to true,"selected" to "private-profile","authToken" to "private-token")
        val before=root.toString();val text=SettingsLogSnapshot.project(root,routing,prefs).joinToString("\n")
        for(value in listOf("private-user","private-pass","private-api","private-path","private-query","private-profile","private-token"))assertFalse(value,text.contains(value))
        assertTrue(text.contains("dns.example:8443"))
        assertTrue(text.contains("\"ipv6\":false"));assertTrue(text.contains("\"ipv4Compatibility\":true"))
        assertTrue(text.contains("\"mixedEnabled\":false"));assertTrue(text.contains("\"hideVpnFromApps\":false"))
        assertTrue(text.contains("\"proxyAuthentication\":true"));assertTrue(text.contains("\"insecure\":true"))
        assertEquals(before,root.toString())
    }
    @Test fun defaultsAndInvalidTypesAreDistinguished() {
        val text=SettingsLogSnapshot.project(JSONObject(),JSONObject(),emptyMap<String,Any>()).joinToString("\n")
        assertTrue(text.contains("\"ipv6\":true"));assertTrue(text.contains("Cloudflare"));assertTrue(text.contains("\"hideVpnFromApps\":false"))
        val explicitlyEnabled=SettingsLogSnapshot.project(JSONObject(),JSONObject(),mapOf(VpnOwnerIsolation.KEY to true)).joinToString("\n")
        assertTrue(explicitlyEnabled.contains("\"hideVpnFromApps\":true"))
        assertTrue(text.contains("DNS прямых маршрутов"));assertTrue(text.contains("\"fakeIp\":false"));assertTrue(text.contains("\"cache\":true"))
        val invalid=SettingsLogSnapshot.project(JSONObject().put("clientTun",JSONObject().put("ipv6","private-bad-value")),JSONObject(),emptyMap<String,Any>()).joinToString("\n")
        assertTrue(invalid.contains("неверный тип"));assertFalse(invalid.contains("private-bad-value"))
    }
    @Test fun dnsEndpointsNeverRetainUserInfoPathsOrQueries() {
        assertEquals("https://dns.example:8443",SettingsLogSnapshot.dnsEndpoint("https://user:password@dns.example:8443/private/key?token=secret#private"))
        assertEquals("1.1.1.1",SettingsLogSnapshot.dnsEndpoint("1.1.1.1"))
        assertEquals("local",SettingsLogSnapshot.dnsEndpoint("local"))
        assertEquals("[адрес не распознан]",SettingsLogSnapshot.dnsEndpoint("invalid endpoint password=secret"))
    }
}
