package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RoutingLogSnapshotTest {
    @Test fun exactOrderedRuntimeRulesAndAppOverridesWithoutProfileSecrets() {
        val config=JSONObject("""{
          "outbounds":[{"tag":"proxy","type":"vless","server":"secret-host","uuid":"private-uuid","tls":{"private_key":"private-key"}},
            {"tag":"direct","type":"direct"},{"tag":"select","type":"selector","outbounds":["proxy","direct"],"default":"proxy"}],
          "route":{"final":"select","rules":[{"package_name":["app.one","app.two","app.three","app.four"],"outbound":"proxy"},
            {"type":"logical","mode":"and","invert":true,"rules":[{"domain_suffix":["example.org"]},{"port":443}],"action":"reject"}],
            "rule_set":[{"tag":"provider","type":"remote","format":"binary","url":"https://private-source/path?token=hidden-token","download_detour":"proxy"}]},
          "dns":{"final":"remote","servers":[{"tag":"remote","type":"https","server":"dns.example","path":"/private-dns-path","detour":"proxy","tls":{"private_key":"private-key"}}],"rules":[{"domain":["example.org"],"server":"remote","query_type":["A","AAAA"]}]}}
        """)
        val before=config.toString();val lines=RoutingLogSnapshot.lines(config);val text=lines.joinToString("\n")
        for(secret in listOf("secret-host","private-uuid","private-key","private-source","hidden-token","private-dns-path"))assertFalse(secret,text.contains(secret))
        assertTrue(text.contains("app.four"));assertTrue(text.contains("example.org"));assertTrue(text.contains("\"mode\":\"and\""))
        assertTrue(text.contains("\"invert\":true"));assertTrue(text.contains("\"default\":\"proxy\""))
        assertTrue(text.contains("\"outbounds\":[\"proxy\",\"direct\"]"))
        assertTrue(lines.indexOfFirst {it.startsWith("Правило 1/")}<lines.indexOfFirst {it.startsWith("Правило 2/")})
        assertTrue(text.contains("DNS-правило 1/1"));assertTrue(text.contains("\"tag\":\"provider\""))
        assertTrue(text.contains("dns.example"));assertTrue(text.contains("DNS-сервер 1/1"))
        assertEquals(before,config.toString());assertTrue(lines.all {it.length<1800})
    }
    @Test fun inlineDnsEndpointsHideCredentialsAndPathsWhileTagsArePreserved() {
        val config = JSONObject("""{
            "defaultTarget":"vpn",
            "rules":[
                {"dnsServer":"https://user:private-pass@dns.example/opaque-account?query-secret=1#fragment-secret","target":"direct"},
                {"dnsServer":"https://second.example/second-secret","target":"vpn"},
                {"dnsServer":"remote-tag","target":"vpn"}
            ],
            "dns":{"rules":[
                {"server":"https://third.example/third-secret","domain":["example.org"]},
                {"server":"remote-tag","domain":["other.example"]}
            ]}
        }""")
        val before = config.toString()
        val text = RoutingLogSnapshot.lines(config).joinToString("\n")
        for (secret in listOf("private-pass", "opaque-account", "query-secret", "fragment-secret", "second-secret", "third-secret"))
            assertFalse(secret, text.contains(secret))
        for (visible in listOf("dns.example", "second.example", "third.example", "remote-tag", "example.org", "other.example"))
            assertTrue(visible, text.contains(visible))
        assertEquals(before, config.toString())
    }

    @Test fun hugeNestedRulesAreBoundedAndExplicitlyIncomplete() {
        val entries=JSONArray();repeat(20_000){entries.put("host$it.example")}
        val rules=JSONArray();repeat(10_000){rules.put(JSONObject().put("domain",entries).put("outbound","proxy"))}
        val lines=RoutingLogSnapshot.lines(JSONObject().put("route",JSONObject().put("rules",rules)))
        assertTrue(lines.last().contains("сокращён"))
        assertTrue(lines.joinToString("\n").length<256_000)
        assertTrue(lines.size<2048)
        assertTrue(lines.all {it.length<1800})
    }
    @Test fun nativePacketAndSteerSnapshotsNeverIncludeAuthentication() {
        val config=JSONObject("""{"defaultTarget":"vpn","vpnApps":["app.one"],"localProxyAuth":{"password":"private-password"},
          "rules":[{"target":"BLOCK","cidrs":["192.0.2.0/24"]}]}""")
        val text=RoutingLogSnapshot.lines(config,"Steer").joinToString("\n")
        assertTrue(text.contains("app.one"));assertTrue(text.contains("192.0.2.0/24"))
        assertFalse(text.contains("private-password"))
    }
    @Test fun filteredSharingIncludesOnlyLatestSnapshotAndDoesNotDuplicateAll() {
        val rows=LogEntries.read("""2026-11-25 20:00:00 [Правила маршрутизации] Сессия 1/1/11 · old-rule
2026-11-25 20:01:00 [Правила маршрутизации] Сессия 1/1/22 · Правило 1/2: example.org
2026-11-25 20:01:00 [Правила маршрутизации] Сессия 1/1/22 · Правило 2/2: app.one
2026-11-25 20:01:01 [Клиент] Ошибка подключения""")
        val filtered=LogEntries.exportSelection(rows,LogEntries.Group.PROBLEMS,"test")
        assertTrue(filtered.contains("example.org"));assertTrue(filtered.contains("app.one"))
        assertFalse(filtered.contains("old-rule"));assertTrue(filtered.contains("последний сохранённый снимок"))
        assertEquals(LogEntries.export(rows,"test"),LogEntries.exportSelection(rows,LogEntries.Group.ALL,"test"))
        assertEquals(LogEntries.Level.INFO,rows.first {it.source=="Правила маршрутизации"}.level)
    }
}
