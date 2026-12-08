//go:build android

package xrayprimary

import (
	"encoding/json"
	"strings"
	"testing"

	"github.com/xtls/xray-core/app/proxyman"
	"github.com/xtls/xray-core/app/router"
	"github.com/xtls/xray-core/transport/internet"
)

const fixturePeer = `{"address":"192.0.2.1","port":443,"id":"00112233-4455-6677-8899-aabbccddeeff","serverName":"owned.example.test"}`
const fixtureSettings = `{"schema":1,"mode":"vpn","mtu":1500,"dns":["192.0.2.53"]}`

func TestExitHealthRejectsInputsBeforeOpeningAnySocket(t *testing.T) {
	active := Session{exitHealthEnabled: true}
	for _, sample := range []struct {
		site, timeout int
		address       string
	}{
		{0, 1000, "192.0.2.53"}, {3, 1000, "192.0.2.53"},
		{1, 1000, "fixture.example.test"}, {1, 1000, "127.0.0.1"},
		{2, 1000, "192.168.1.1"}, {1, 1000, "fd00::1"},
		{1, 0, "192.0.2.53"}, {1, 10001, "192.0.2.53"},
	} {
		if active.ExitHealth(sample.site, sample.address, sample.timeout) != -1 {
			t.Fatal("invalid health request was admitted")
		}
	}
	disabled := Session{}
	if disabled.ExitHealth(1, "192.0.2.53", 1000) != -1 {
		t.Fatal("an unrelated session admitted the exit probe")
	}
}

func TestNumericAddressRulesKeepCallerOrderAndRejectNames(t *testing.T) {
	rules, outputs, err := compileAddressRules([]addressRule{
		{Target: "block", CIDRs: []string{"192.0.2.18/32"}},
		{Target: "direct", CIDRs: []string{"192.0.2.2/24", "2001:db8::/32"}},
		{Target: "proxy", CIDRs: []string{"192.0.2.0/25"}},
	})
	if err != nil || len(rules) != 3 || len(outputs) != 2 {
		t.Fatal("address rule plan rejected")
	}
	for i, want := range []string{"mcrf-ip-block", "mcrf-ip-direct", "proxy"} {
		rule := rules[i].(map[string]any)
		if rule["outboundTag"] != want || rule["inboundTag"].([]string)[0] != "vpn" {
			t.Fatal("address rule order or scope changed")
		}
	}
	if got := rules[1].(map[string]any)["ip"].([]string)[0]; got != "192.0.2.0/24" {
		t.Fatal("address prefix was not normalized")
	}
	if _, _, err := compileAddressRules([]addressRule{{Target: "proxy", CIDRs: []string{"fixture.example.test"}}}); err == nil {
		t.Fatal("hostname admitted as an IP rule")
	}
	valid := strings.TrimSuffix(fixtureSettings, "}") + `,"addressRules":[{"target":"direct","cidrs":["192.0.2.0/24"]}]}`
	if _, err := Plan(fixturePeer, valid); err != nil {
		t.Fatal(err)
	}
	withFake := strings.TrimSuffix(valid, "}") + `,"fakeIp":true}`
	if _, err := Plan(fixturePeer, withFake); err != nil {
		t.Fatal(err)
	}
}

func TestDomainRuleSharesPriorityWithAddressCondition(t *testing.T) {
	rules, _, err := compileAddressRules([]addressRule{
		{Target: "block", CIDRs: []string{"192.0.2.18/32"}, Domains: []string{"full:EXACT.example.test", "domain:fixture.example.test"}},
		{Target: "proxy", CIDRs: []string{"192.0.2.0/24"}},
	})
	if err != nil || len(rules) != 3 {
		t.Fatal("address and domain alternatives were not retained")
	}
	domain := rules[1].(map[string]any)
	if domain["outboundTag"] != "mcrf-ip-block" || domain["domain"].([]string)[0] != "full:exact.example.test" ||
		rules[2].(map[string]any)["outboundTag"] != "proxy" {
		t.Fatal("expanded rule changed the first-match order")
	}
	valid := strings.TrimSuffix(fixtureSettings, "}") + `,"addressRules":[{"target":"block","domains":["domain:fixture.example.test"]}]}`
	if _, err := Plan(fixturePeer, valid); err != nil {
		t.Fatal(err)
	}
	if _, err := Plan(fixturePeer, strings.ReplaceAll(valid, "domain:fixture.example.test", "regexp:.*")); err == nil {
		t.Fatal("unsupported selector was admitted")
	}
}

func TestFakeDNSRoutesProtectDNSAndUseRealDNSForDirect(t *testing.T) {
	const extra = `,"fakeIp":true,"fakeIpv6":true,"addressRules":[{"domains":["full:fixture.example.test"],"target":"direct"},{"cidrs":["0.0.0.0/0","::/0"],"target":"block"}]}`
	config, _, err := prepare(fixturePeer, strings.TrimSuffix(fixtureSettings, "}")+extra)
	if err != nil {
		t.Fatal(err)
	}
	foundRouter := false
	for _, app := range config.App {
		instance, err := app.GetInstance()
		if err != nil {
			t.Fatal(err)
		}
		if routing, ok := instance.(*router.Config); ok {
			foundRouter = true
			expected := []string{"vpn-fakedns", "proxy", "mcrf-fakedns-unmapped", "mcrf-ip-direct", "mcrf-ip-block"}
			if routing.DomainStrategy != router.Config_AsIs || len(routing.Rule) != len(expected) {
				t.Fatal("FakeIP changed literal CIDR semantics or route count")
			}
			for index, tag := range expected {
				if routing.Rule[index].GetTag() != tag {
					t.Fatalf("route %d: want %q, got %q", index, tag, routing.Rule[index].GetTag())
				}
			}
		}
	}
	if !foundRouter {
		t.Fatal("missing route configuration")
	}
	for _, outbound := range config.Outbound {
		if outbound.Tag == "mcrf-ip-direct" {
			instance, err := outbound.SenderSettings.GetInstance()
			if err != nil {
				t.Fatal(err)
			}
			if instance.(*proxyman.SenderConfig).GetStreamSettings().GetSocketSettings().GetDomainStrategy() != internet.DomainStrategy_FORCE_IP {
				t.Fatal("direct must use the configured resolver and fail closed")
			}
			return
		}
	}
	t.Fatal("missing direct outbound")
}

func TestTrojanTLSExitUsesOnlyEntryAndRedactsThePassword(t *testing.T) {
	const trojan = `{"protocol":"trojan","address":"192.0.2.18","port":8443,"password":"owned-only-password","serverName":"trojan.example.test"}`
	profile := strings.TrimSuffix(fixturePeer, "}") + `,"exit":` + trojan + "}"
	if _, err := Plan(profile, fixtureSettings); err != nil {
		t.Fatal(err)
	}
	var peer endpoint
	if err := json.Unmarshal([]byte(trojan), &peer); err != nil || !validEndpoint(peer) {
		t.Fatal("test peer was rejected")
	}
	outbound := endpointOutbound(peer, "proxy", "entry")
	stream := outbound["streamSettings"].(map[string]any)
	if outbound["protocol"] != "trojan" || stream["security"] != "tls" ||
		stream["sockopt"].(map[string]any)["dialerProxy"] != "entry" {
		t.Fatal("unexpected Trojan protocol, TLS or detour")
	}
	_, plan, err := prepare(profile, fixtureSettings)
	if err != nil || plan.redact == nil || plan.redact.Replace(peer.Password) != "[redacted]" {
		t.Fatal("Trojan password was not redacted")
	}
}

func TestVMessAEADPreservesCipherAndDetour(t *testing.T) {
	const profile = `{"protocol":"vmess","address":"192.0.2.19","port":443,"id":"00112233-4455-6677-8899-aabbccddeeff","cipher":"chacha20-poly1305","serverName":"vmess.example.test"}`
	if _, err := Plan(profile, fixtureSettings); err != nil {
		t.Fatal(err)
	}
	var peer endpoint
	if err := json.Unmarshal([]byte(profile), &peer); err != nil || !validEndpoint(peer) {
		t.Fatal("test peer was rejected")
	}
	outbound := endpointOutbound(peer, "proxy", "entry")
	target := outbound["settings"].(map[string]any)["vnext"].([]any)[0].(map[string]any)
	account := target["users"].([]any)[0].(map[string]any)
	stream := outbound["streamSettings"].(map[string]any)
	if outbound["protocol"] != "vmess" || account["security"] != "chacha20-poly1305" ||
		stream["sockopt"].(map[string]any)["dialerProxy"] != "entry" {
		t.Fatal("unexpected VMess cipher or detour")
	}
	if _, err := Plan(strings.Replace(profile, "chacha20-poly1305", "none", 1), fixtureSettings); err != errProfile {
		t.Fatal("unchecked VMess cipher")
	}
}

func TestPlanIncludesBothCapturedAddressFamiliesAndSelectedDNS(t *testing.T) {
	value, err := Plan(fixturePeer, fixtureSettings)
	if err != nil {
		t.Fatal(err)
	}
	var plan struct {
		Routes []string
		DNS    []string
	}
	if err := json.Unmarshal([]byte(value), &plan); err != nil {
		t.Fatal(err)
	}
	if strings.Join(plan.Routes, ",") != "0.0.0.0/0,::/0" || strings.Join(plan.DNS, ",") != "192.0.2.53" {
		t.Fatalf("unexpected plan: %s", value)
	}
}

func TestPlanRejectsUnprojectedSettings(t *testing.T) {
	for _, test := range []struct {
		name     string
		peer     string
		settings string
	}{
		{"bootstrap domain", strings.Replace(fixturePeer, "192.0.2.1", "owned.example.test", 1), fixtureSettings},
		{"arbitrary native config", strings.TrimSuffix(fixturePeer, "}") + `,"allowInsecure":true}`, fixtureSettings},
		{"routing support", fixturePeer, strings.TrimSuffix(fixtureSettings, "}") + `,"routes":[]}`},
		{"unsupported proxy mode", fixturePeer, strings.Replace(fixtureSettings, "vpn", "proxy", 1)},
		{"missing DNS", fixturePeer, strings.Replace(fixtureSettings, `"192.0.2.53"`, "", 1)},
	} {
		t.Run(test.name, func(t *testing.T) {
			if value, err := Plan(test.peer, test.settings); value != "" || err != errProfile {
				t.Fatalf("unexpected validation result: value=%q, error=%v", value, err)
			}
		})
	}
}

func TestPlanFakeDNSAcceptsBothModesAndRejectsPoolCollision(t *testing.T) {
	for _, config := range []string{
		`,"fakeIp":true,"fakeIpv6":false}`,
		`,"fakeIp":true,"fakeIpv6":true}`,
	} {
		snapshot := strings.TrimSuffix(fixtureSettings, "}") + config
		plan, err := Plan(fixturePeer, snapshot)
		if err != nil || !strings.Contains(plan, "192.0.2.53") {
			t.Fatalf("FakeDNS plan result: %v, %v", plan, err)
		}
		if _, err := Plan(strings.Replace(fixturePeer, "192.0.2.1", "198.18.0.1", 1), snapshot); err != errProfile {
			t.Fatalf("colliding peer result: %v", err)
		}
	}
}

func TestFakeDNSReversesAddressesFromVPNAndLocalProxy(t *testing.T) {
	vpn := map[string]any{"tag": "vpn"}
	mixed := map[string]any{"tag": "local-proxy"}
	native := map[string]any{"inbounds": []any{vpn, mixed}, "outbounds": []any{}}
	if err := addFakeDNS(native, settings{DNS: []string{"192.0.2.53"}}, []string{"192.0.2.1"}); err != nil {
		t.Fatal(err)
	}
	for _, ingress := range []map[string]any{vpn, mixed} {
		sniffing, ok := ingress["sniffing"].(map[string]any)
		if !ok || sniffing["metadataOnly"] != true ||
			strings.Join(sniffing["destOverride"].([]string), ",") != "fakedns" {
			t.Fatal("FakeDNS address recovery missing on ingress", ingress["tag"])
		}
	}
}

func TestPlanVlessExitUsesAnExplicitSecondPeer(t *testing.T) {
	withExit := func(exit string) string {
		return strings.TrimSuffix(fixturePeer, "}") + `,"exit":` + exit + "}"
	}
	distinct := strings.Replace(fixturePeer, "192.0.2.1", "192.0.2.2", 1)
	if _, err := Plan(withExit(distinct), fixtureSettings); err != nil {
		t.Fatal(err)
	}
	if _, err := Plan(withExit(fixturePeer), fixtureSettings); err != errProfile {
		t.Fatalf("duplicate peer result: %v", err)
	}
	fake := strings.TrimSuffix(fixtureSettings, "}") + `,"fakeIp":true}`
	if _, err := Plan(withExit(strings.Replace(distinct, "192.0.2.2", "198.18.0.5", 1)), fake); err != errProfile {
		t.Fatalf("overlapping exit and FakeDNS pool: %v", err)
	}
	peer := endpoint{Address: "192.0.2.2", Port: 443, ID: "00112233-4455-6677-8899-aabbccddeeff", ServerName: "owned.example.test"}
	stream := vlessOutbound(peer, "proxy", "entry")["streamSettings"].(map[string]any)
	if stream["sockopt"].(map[string]any)["dialerProxy"] != "entry" {
		t.Fatal("exit must use the entry as its dialer")
	}
}

func TestPlanKeepsTLSAndRealityTransportOptions(t *testing.T) {
	testKey := strings.Repeat("A", 42) + "E"
	for _, row := range []struct {
		fields string
		ok     bool
	}{
		{`,"alpn":["http/1.1"],"transport":{"type":"ws","path":"/socket","host":"front.example.test"}`, true},
		{`,"alpn":["h2"],"transport":{"type":"grpc","serviceName":"mcrf.service"}`, true},
		{`,"alpn":["h2"],"transport":{"type":"xhttp","path":"/split","host":"front.example.test","mode":"stream-up"}`, true},
		{`,"fingerprint":"hellofirefox_120","reality":{"publicKey":"` + testKey + `","shortId":"cafe"},"transport":{"type":"xhttp","path":"/split","mode":"stream-one"}`, true},
		{`,"fingerprint":"chrome","flow":"xtls-rprx-vision-udp443","reality":{"publicKey":"` + testKey + `","shortId":"cafe"}`, true},
		{`,"alpn":["h2"],"transport":{"type":"ws","path":"/socket"}`, false},
		{`,"transport":{"type":"ws","path":"/socket?ed=2048"}`, false},
		{`,"transport":{"type":"xhttp","path":"/split","mode":"bad"}`, false},
		{`,"transport":{"type":"xhttp","path":"/split","mode":"packet-up","xPaddingBytes":"100-1000"}`, true},
		{`,"transport":{"type":"xhttp","path":"/split","xPaddingBytes":"1000-100"}`, false},
		{`,"transport":{"type":"xhttp","path":"/split","xPaddingBytes":"4097"}`, false},
		{`,"transport":{"type":"ws","path":"/socket","xPaddingBytes":"100"}`, false},
		{`,"transport":{"type":"xhttp","path":"/split","downloadSettings":{}}`, false},
		{`,"transport":{"type":"xhttp","path":"/split","host":"user@front.example.test"}`, false},
		{`,"flow":"xtls-rprx-vision","transport":{"type":"grpc","serviceName":"mcrf.service"}`, false},
		{`,"fingerprint":"chrome","reality":{"publicKey":"` + testKey + `","shortId":"abc"}`, false},
	} {
		_, err := Plan(strings.TrimSuffix(fixturePeer, "}")+row.fields+"}", fixtureSettings)
		if (err == nil) != row.ok {
			t.Fatalf("unexpected native transport plan result: %v", err)
		}
	}
}

func TestFingerprintLookupUsesTheBundledRegistry(t *testing.T) {
	for _, name := range []string{"hellofirefox_120", "hellochrome_131", "hellosafari_26_3", "randomized"} {
		profile := strings.TrimSuffix(fixturePeer, "}") + `,"fingerprint":"` + name + `"}`
		if _, err := Plan(profile, fixtureSettings); err != nil {
			t.Fatalf("known fingerprint %q rejected: %v", name, err)
		}
	}
	profile := strings.TrimSuffix(fixturePeer, "}") + `,"fingerprint":"hellofirefox_99999"}`
	if _, err := Plan(profile, fixtureSettings); err != errFingerprint {
		t.Fatal("unknown fingerprint must be reported without falling back to another TLS client")
	}
}

func TestXHTTPNativeSettingsKeepExplicitModeAndEntryDetour(t *testing.T) {
	for _, mode := range []string{"auto", "packet-up", "stream-up", "stream-one"} {
		transport := peerTransport{Kind: "xhttp", Path: "/split", Host: "front.example.test", Mode: mode, PaddingBytes: "100-1000"}
		peer := endpoint{Address: "192.0.2.2", Port: 443, ID: "00112233-4455-6677-8899-aabbccddeeff",
			ServerName: "owned.example.test", ALPN: []string{"h2"}, Transport: &transport}
		stream := vlessOutbound(peer, "proxy", "entry")["streamSettings"].(map[string]any)
		settings := stream["xhttpSettings"].(map[string]any)
		if !validEndpoint(peer) || stream["network"] != "xhttp" || settings["mode"] != mode ||
			settings["path"] != transport.Path || settings["host"] != transport.Host || settings["xPaddingBytes"] != transport.PaddingBytes ||
			stream["sockopt"].(map[string]any)["dialerProxy"] != "entry" {
			t.Fatalf("XHTTP mode %s did not preserve the route and transport", mode)
		}
	}
}

func TestLocalMixedProxyUsesOnlyLoopbackAndNeverReportsCredentialsInPlan(t *testing.T) {
	config := strings.TrimSuffix(fixtureSettings, "}") +
		`,"localProxy":{"port":19090,"username":"owned-user","password":"owned-password"}}`
	plan, err := Plan(fixturePeer, config)
	if err != nil || !strings.Contains(plan, `"localProxyPort":19090`) ||
		strings.Contains(plan, "owned-user") || strings.Contains(plan, "owned-password") {
		t.Fatal("invalid mixed proxy plan")
	}
	username, password := "owned-user", "owned-password"
	mixed, err := (localProxy{Port: 19090, Username: &username, Password: &password}).inbound()
	if err != nil || mixed["listen"] != "127.0.0.1" || mixed["protocol"] != "mixed" ||
		mixed["settings"].(map[string]any)["auth"] != "password" {
		t.Fatal("invalid mixed proxy input")
	}
	for _, invalid := range []string{
		`{"port":80}`, `{"port":19090,"username":"owned-user"}`, `{"port":19090,"listen":"0.0.0.0"}`,
	} {
		snapshot := strings.TrimSuffix(fixtureSettings, "}") + `,"localProxy":` + invalid + "}"
		if _, err := Plan(fixturePeer, snapshot); err != errProfile {
			t.Fatalf("incorrect mixed-listener rejection: %v", err)
		}
	}
}
