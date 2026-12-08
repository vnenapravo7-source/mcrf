//go:build android

package xrayprimary

import (
	"context"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"github.com/xtls/xray-core/common/net"
	"github.com/xtls/xray-core/common/session"
	"github.com/xtls/xray-core/core"
	"github.com/xtls/xray-core/features/extension"
)

func TestFullProfileMcrfUsesDefaultBalancerAndKeepsLocalRules(t *testing.T) {
	for _, prefix := range []string{"probe-", ""} {
		t.Run("prefix="+prefix, func(t *testing.T) { testFullProfileMcrfBalanceAndLocalRules(t, prefix) })
	}
}

func testFullProfileMcrfBalanceAndLocalRules(t *testing.T, prefix string) {
	installFullProfileTestProtection(t)
	origin := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/health" {
			w.WriteHeader(http.StatusNoContent)
			return
		}
		io.WriteString(w, "owned-local-balanced-response")
	}))
	defer origin.Close()
	graph := map[string]any{
		"inbounds":  []any{map[string]any{"protocol": "socks", "tag": "input"}},
		"outbounds": []any{map[string]any{"protocol": "blackhole", "tag": "probe-bad"}, map[string]any{"protocol": "freedom", "tag": "probe-good"}},
		"dns":       map[string]any{"servers": []any{"192.0.2.53"}},
		"routing": map[string]any{"rules": []any{
			map[string]any{"type": "field", "ip": []any{"127.0.0.1/32"}, "outboundTag": "probe-bad"},
			map[string]any{"type": "field", "network": "tcp,udp", "balancerTag": "owned-balance"},
		}, "balancers": []any{map[string]any{"tag": "owned-balance", "selector": []any{prefix}, "strategy": map[string]any{"type": "leastLoad", "settings": map[string]any{"expected": 1}}}}},
		"burstObservatory": map[string]any{"subjectSelector": []any{prefix}, "pingConfig": map[string]any{"destination": origin.URL + "/health", "interval": "10s", "sampling": 1, "timeout": "1s"}},
	}
	raw, _ := json.Marshal(graph)
	config, prepared, err := prepareFullProfile(raw, "mcrf", settings{Schema: 1, Mode: "vpn", MTU: 1400,
		DNS: []string{"1.1.1.1"}, AddressRules: []addressRule{{Target: "block", CIDRs: []string{"127.0.0.1/32"}}}})
	if err != nil {
		t.Fatal(err)
	}
	config.Inbound = nil // Exercise real dispatch without borrowing a device TUN.
	instance, err := core.New(config)
	if err != nil {
		t.Fatal(err)
	}
	defer instance.Close()
	if err := instance.Start(); err != nil {
		t.Fatal(err)
	}
	observer, ok := instance.GetFeature(extension.ObservatoryType()).(extension.BurstObservatory)
	if !ok {
		t.Fatal("MCRF dropped the default balancer's health observer")
	}
	observer.Check([]string{"probe-good", "probe-bad"})
	if prepared.proxyTag == "probe-bad" {
		t.Fatal("MCRF selected the first failed member instead of the default group")
	}
	destination, err := net.ParseDestination("tcp:" + strings.TrimPrefix(origin.URL, "http://"))
	if err != nil {
		t.Fatal(err)
	}
	request := func(inbound string, forced bool) bool {
		ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
		defer cancel()
		ctx = session.ContextWithInbound(ctx, &session.Inbound{Tag: inbound})
		if forced {
			ctx = session.SetForcedOutboundTagToContext(ctx, prepared.proxyTag)
		}
		conn, err := core.Dial(ctx, instance, destination)
		if err != nil {
			return false
		}
		defer conn.Close()
		conn.SetDeadline(time.Now().Add(3 * time.Second))
		if _, err := io.WriteString(conn, "GET / HTTP/1.0\r\nHost: owned.invalid\r\n\r\n"); err != nil {
			return false
		}
		response, err := io.ReadAll(conn)
		return err == nil && strings.Contains(string(response), "owned-local-balanced-response")
	}
	if !request("local-proxy", false) {
		t.Fatal("default group failed, or provider IP policy leaked into local rules")
	}
	if !request("", true) {
		t.Fatal("host resolver/health detour did not dispatch through the default group")
	}
	if request("vpn", false) {
		t.Fatal("provider balancer overrode a local block rule")
	}
}
