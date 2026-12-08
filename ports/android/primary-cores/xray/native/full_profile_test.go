//go:build android

package xrayprimary

import (
	"encoding/json"
	"strconv"
	"strings"
	"testing"
)

const fullProfileFixture = `{"inbounds":[{"protocol":"socks","tag":"socks","sniffing":{"enabled":true,"destOverride":["http","tls","quic"]}},{"protocol":"http","tag":"http","sniffing":{"enabled":true,"destOverride":["http","tls"]}}],"outbounds":[{"protocol":"freedom","tag":"direct"},{"protocol":"blackhole","tag":"block"}],"dns":{"servers":["192.0.2.53"],"hosts":{"owned.invalid":"192.0.2.1"}},"routing":{"rules":[{"type":"field","inboundTag":["socks","http"],"domain":["owned.invalid"],"outboundTag":"block"}]}}`

func TestFullProfilePreservesProviderPolicyAndReplacesIngress(t *testing.T) {
	graph, sniffing, err := fullProfileGraph(json.RawMessage(fullProfileFixture), "server")
	if err != nil || sniffing == nil || graph["dns"] == nil || graph["inbounds"] != nil {
		t.Fatal("provider graph or owned ingress contract lost", err)
	}
	rule := graph["routing"].(map[string]any)["rules"].([]any)[0].(map[string]any)
	inputs := rule["inboundTag"].([]any)
	if rule["outboundTag"] != "block" || len(inputs) != 2 || inputs[0] != "vpn" || inputs[1] != "local-proxy" {
		t.Fatal("provider routing scope lost")
	}
	var plan settings
	if err := json.Unmarshal([]byte(`{"schema":1,"mode":"vpn","mtu":1500,"dns":["198.18.0.53"]}`), &plan); err != nil {
		t.Fatal(err)
	}
	config, prepared, err := prepareFullProfile(json.RawMessage(fullProfileFixture), "server", plan)
	if err != nil || config == nil || prepared.proxyTag != "direct" {
		t.Fatal("primary native graph rejected", err)
	}
}

func TestFullProfileMcrfChoiceRemovesProviderPolicy(t *testing.T) {
	graph, _, err := fullProfileGraph(json.RawMessage(fullProfileFixture), "mcrf")
	if err != nil || graph["dns"] != nil || graph["routing"] != nil {
		t.Fatal("MCRF choice retained provider policies", err)
	}
}

func TestFullProfileEnvelopeAcceptsBoundedLargeProviderGraph(t *testing.T) {
	var graph map[string]any
	if err := json.Unmarshal([]byte(fullProfileFixture), &graph); err != nil {
		t.Fatal(err)
	}
	hosts := map[string]any{}
	for i := 1; i <= 1000; i++ {
		hosts["fixture-"+strconv.Itoa(i)+"."+strings.Repeat("a", 40)+".owned.invalid"] = "192.0.2.1"
	}
	graph["dns"] = map[string]any{"servers": []any{"192.0.2.53"}, "hosts": hosts}
	envelope, _ := json.Marshal(map[string]any{"fullProfile": graph, "routingMode": "server"})
	if len(envelope) <= 64*1024 || len(envelope) >= 128*1024 {
		t.Fatal("fixture did not exceed old projection bound")
	}
	if _, _, err := prepare(string(envelope), `{"schema":1,"mode":"vpn","mtu":1500,"dns":["198.18.0.53"]}`); err != nil {
		t.Fatal("bounded provider graph rejected", err)
	}
	graph["dns"] = map[string]any{"hosts": map[string]any{"oversized.owned.invalid":strings.Repeat("a",129*1024)}}
	oversized,_:=json.Marshal(graph)
	if _,_,err:=fullProfileGraph(oversized,"server");err==nil{t.Fatal("oversized profile accepted")}
}

func TestFullProfileRejectsUnsafeAndLossyGraphs(t *testing.T) {
	for _, mutate := range []func(map[string]any){
		func(p map[string]any) {
			p["routing"].(map[string]any)["rules"].([]any)[0].(map[string]any)["inboundTag"] = []any{"socks"}
		},
		func(p map[string]any) {
			p["outbounds"].([]any)[0].(map[string]any)["streamSettings"] = map[string]any{"tlsSettings": map[string]any{"certificateFile": "/private/key"}}
		},
		func(p map[string]any) { p["outbounds"].([]any)[0].(map[string]any)["tag"] = "block" },
	} {
		var graph map[string]any
		if err := json.Unmarshal([]byte(fullProfileFixture), &graph); err != nil {
			t.Fatal(err)
		}
		mutate(graph)
		raw, _ := json.Marshal(graph)
		if _, _, err := fullProfileGraph(raw, "server"); err == nil {
			t.Fatal("unsafe or lossy graph accepted")
		}
	}
}
