//go:build android

package xrayprimary

import (
	"encoding/json"
	"reflect"
	"strings"
	"testing"
)

func TestAWGRelayRequiresDistinctPrivateEndpointsAndPinsItsUDPRoute(t *testing.T) {
	plan := awgRelayPlan{
		Flow:        awgLocalSocks{28123, strings.Repeat("a", 32), strings.Repeat("b", 32)},
		Relay:       awgLocalSocks{28124, awgRelayUserPrefix + strings.Repeat("c", 32), strings.Repeat("d", 32)},
		PeerAddress: "192.0.2.44", PeerPort: 51820,
	}
	if !plan.valid(endpoint{}, nil) || plan.valid(endpoint{}, &localProxy{Port: plan.Relay.Port}) {
		t.Fatal("private endpoints must not collide with public proxy")
	}
	inbound := plan.relayInbound()
	if inbound["listen"] != "127.0.0.1" || inbound["settings"].(map[string]any)["auth"] != "password" {
		t.Fatal("relay must be authenticated and loopback-only")
	}
	rules := plan.routes()
	allowed := rules[0].(map[string]any)
	denied := rules[1].(map[string]any)
	if allowed["network"] != "udp" || !reflect.DeepEqual(allowed["ip"], []string{"192.0.2.44/32"}) ||
		allowed["port"] != uint16(51820) || allowed["outboundTag"] != "entry" ||
		!reflect.DeepEqual(denied["inboundTag"], []string{awgRelayTag}) || denied["outboundTag"] != awgDenyTag {
		t.Fatal("unexpected AWG relay route or default")
	}
	snapshot := appendAWGSettings(t, plan)
	_, prepared, err := prepare(fixturePeer, snapshot)
	if err != nil {
		t.Fatal(err)
	}
	if prepared.redact.Replace(plan.Relay.Password+" "+plan.Flow.Password) != "[redacted] [redacted]" {
		t.Fatal("private SOCKS credentials reached diagnostics")
	}
	plan.Relay.Password = plan.Flow.Password
	if _, err := Plan(fixturePeer, appendAWGSettings(t, plan)); err != errProfile {
		t.Fatal("reused relay credentials accepted")
	}
}

func appendAWGSettings(t *testing.T, plan awgRelayPlan) string {
	t.Helper()
	value, err := json.Marshal(plan)
	if err != nil {
		t.Fatal(err)
	}
	return strings.TrimSuffix(fixtureSettings, "}") + `,"awgRelay":` + string(value) + "}"
}
