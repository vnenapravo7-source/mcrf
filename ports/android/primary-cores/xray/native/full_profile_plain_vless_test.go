//go:build android

package xrayprimary

import (
	"encoding/json"
	"testing"
)

func plainVlessCompatibilityFixture(explicit bool, trojan bool) json.RawMessage {
	stream := map[string]any{"network": "raw"}
	if explicit {
		stream["security"] = "none"
	}
	outbound := map[string]any{"tag": "proxy", "protocol": "vless", "streamSettings": stream,
		"settings": map[string]any{"vnext": []any{map[string]any{"address": "179.254.154.28", "port": 46187,
			"users": []any{map[string]any{"id": "00000000-0000-4000-8000-000000000001", "encryption": "none"}}}}}}
	if trojan {
		outbound["protocol"] = "trojan"
		outbound["settings"] = map[string]any{"servers": []any{map[string]any{"address": "179.254.154.28", "port": 46187, "password": "owned-plain-regression"}}}
	}
	profile := map[string]any{"inbounds": []any{map[string]any{"tag": "socks", "protocol": "socks"}},
		"outbounds": []any{outbound}, "dns": map[string]any{"servers": []any{"1.1.1.1"}},
		"routing": map[string]any{"rules": []any{map[string]any{"type": "field", "network": "tcp,udp", "outboundTag": "proxy"}}}}
	encoded, err := json.Marshal(profile)
	if err != nil {
		panic(err)
	}
	return encoded
}

func TestFullProfileExplicitPlainVlessToPublicIP(t *testing.T) {
	for _, mode := range []string{"server", "mcrf"} {
		t.Run(mode, func(t *testing.T) {
			dns := "198.18.0.53"
			if mode == "mcrf" {
				dns = "1.1.1.1"
			}
			config, _, err := prepareFullProfile(plainVlessCompatibilityFixture(true, false), mode,
				settings{Schema: 1, Mode: "vpn", MTU: 1500, DNS: []string{dns}})
			if err != nil || config == nil {
				t.Fatal("explicit VLESS security=none was rejected", err)
			}
		})
	}
}

func TestFullProfilePlainCompatibilityDoesNotEnableImplicitOrTrojan(t *testing.T) {
	for _, variant := range []struct {
		name             string
		explicit, trojan bool
	}{
		{"implicit-vless", false, false}, {"plain-trojan", true, true},
	} {
		t.Run(variant.name, func(t *testing.T) {
			if _, _, err := prepareFullProfile(plainVlessCompatibilityFixture(variant.explicit, variant.trojan), "server",
				settings{Schema: 1, Mode: "vpn", MTU: 1500, DNS: []string{"198.18.0.53"}}); err == nil {
				t.Fatal("explicit VLESS compatibility weakened another transport policy")
			}
		})
	}
}
