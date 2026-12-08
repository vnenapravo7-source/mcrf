//go:build android

package xrayprimary

import (
	"context"
	"encoding/json"
	mdns "github.com/miekg/dns"
	"github.com/xtls/xray-core/app/observatory"
	"github.com/xtls/xray-core/core"
	"github.com/xtls/xray-core/features/extension"
	"github.com/xtls/xray-core/transport/internet"
	"github.com/xtls/xray-core/transport/internet/tagged"
	"golang.org/x/net/proxy"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

var fullProfileProtected atomic.Int32
var fullProfileProtectionOnce sync.Once
var fullProfileProtectionError error

func installFullProfileTestProtection(t *testing.T) {
	t.Helper()
	fullProfileProtectionOnce.Do(func() {
		fullProfileProtectionError = internet.InstallMcrfPrimarySocketGuard(func(fd int) bool {
			fullProfileProtected.Add(1)
			return fd >= 0
		})
	})
	if fullProfileProtectionError != nil {
		t.Fatal(fullProfileProtectionError)
	}
}

func TestFullProfileBurstObservatoryAndLeastLoad(t *testing.T) {
	if tagged.Dialer == nil {
		t.Fatal("burst observatory tagged dialer is not registered")
	}
	installFullProfileTestProtection(t)
	var probes atomic.Int32
	origin := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/health" {
			probes.Add(1)
			w.WriteHeader(http.StatusNoContent)
			return
		}
		io.WriteString(w, "least-load-owned-response")
	}))
	defer origin.Close()
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	port := listener.Addr().(*net.TCPAddr).Port
	listener.Close()
	user, pass := "fixture-user", "fixture-password"
	plan := settings{Schema: 1, Mode: "vpn", MTU: 1400, DNS: []string{"198.18.0.53"}, LocalProxy: &localProxy{Port: uint16(port), Username: &user, Password: &pass}}
	graph := map[string]any{
		"inbounds":         []any{map[string]any{"protocol": "socks", "tag": "socks"}},
		"outbounds":        []any{map[string]any{"protocol": "blackhole", "tag": "probe-bad"}, map[string]any{"protocol": "freedom", "tag": "probe-good"}},
		"dns":              map[string]any{"servers": []any{"192.0.2.53"}},
		"routing":          map[string]any{"rules": []any{map[string]any{"type": "field", "network": "tcp", "balancerTag": "owned-balance"}}, "balancers": []any{map[string]any{"tag": "owned-balance", "selector": []any{"probe-"}, "strategy": map[string]any{"type": "leastLoad", "settings": map[string]any{"expected": 1}}}}},
		"burstObservatory": map[string]any{"subjectSelector": []any{"probe-"}, "pingConfig": map[string]any{"destination": origin.URL + "/health", "interval": "10s", "sampling": 1, "timeout": "1s"}},
	}
	raw, _ := json.Marshal(graph)
	config, _, err := prepareFullProfile(raw, "server", plan)
	if err != nil {
		t.Fatal(err)
	}
	filtered := config.Inbound[:0]
	for _, in := range config.Inbound {
		if in.Tag != "vpn" {
			filtered = append(filtered, in)
		}
	}
	config.Inbound = filtered
	instance, err := core.New(config)
	if err != nil {
		t.Fatal(err)
	}
	defer instance.Close()
	if err = instance.Start(); err != nil {
		t.Fatal(err)
	}
	observer := instance.GetFeature(extension.ObservatoryType()).(extension.BurstObservatory)
	observer.Check([]string{"probe-good", "probe-bad"})
	result, err := observer.GetObservation(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	alive, rejected := false, false
	for _, status := range result.(*observatory.ObservationResult).Status {
		if status.OutboundTag == "probe-good" {
			alive = status.Alive
		}
		if status.OutboundTag == "probe-bad" {
			rejected = !status.Alive
		}
	}
	if !alive || !rejected || probes.Load() == 0 {
		t.Fatal("burst must measure the good path and reject the blackhole", alive, rejected)
	}
	dialer, err := proxy.SOCKS5("tcp", net.JoinHostPort("127.0.0.1", strconv.Itoa(port)), &proxy.Auth{User: user, Password: pass}, &net.Dialer{Timeout: 3 * time.Second})
	if err != nil {
		t.Fatal(err)
	}
	conn, err := dialer.Dial("tcp", strings.TrimPrefix(origin.URL, "http://"))
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	conn.SetDeadline(time.Now().Add(3 * time.Second))
	io.WriteString(conn, "GET / HTTP/1.0\r\nHost: owned.invalid\r\n\r\n")
	response, err := io.ReadAll(conn)
	if err != nil || !strings.Contains(string(response), "least-load-owned-response") {
		t.Fatal("leastLoad failed to select the measured healthy outbound", err)
	}
}

func TestFullProfileOwnedDNSAndDirectTraffic(t *testing.T) {
	installFullProfileTestProtection(t)
	beforeProtected := fullProfileProtected.Load()
	origin := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { io.WriteString(w, "full-profile-owned-response") }))
	defer origin.Close()
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	port := listener.Addr().(*net.TCPAddr).Port
	listener.Close()
	user, pass := "fixture-user", "fixture-password"
	plan := settings{Schema: 1, Mode: "vpn", MTU: 1400, DNS: []string{"198.18.0.53"}, LocalProxy: &localProxy{Port: uint16(port), Username: &user, Password: &pass}}
	var graph map[string]any
	json.Unmarshal([]byte(fullProfileFixture), &graph)
	graph["dns"] = map[string]any{"servers": []any{"192.0.2.53"}, "hosts": map[string]any{"owned.invalid": "127.0.0.1", "dns-owned.invalid": "192.0.2.17"}}
	graph["routing"] = map[string]any{"domainStrategy": "AsIs", "rules": []any{map[string]any{"type": "field", "network": "tcp,udp", "outboundTag": "direct"}}}
	raw, _ := json.Marshal(graph)
	config, _, err := prepareFullProfile(raw, "server", plan)
	if err != nil {
		t.Fatal(err)
	}
	filtered := config.Inbound[:0]
	for _, in := range config.Inbound {
		if in.Tag != "vpn" {
			filtered = append(filtered, in)
		}
	}
	config.Inbound = filtered
	instance, err := core.New(config)
	if err != nil {
		t.Fatal(err)
	}
	defer instance.Close()
	if err = instance.Start(); err != nil {
		t.Fatal(err)
	}
	dialer, err := proxy.SOCKS5("tcp", net.JoinHostPort("127.0.0.1", strconv.Itoa(port)), &proxy.Auth{User: user, Password: pass}, &net.Dialer{Timeout: 3 * time.Second})
	if err != nil {
		t.Fatal(err)
	}
	dnsConn, err := dialer.Dial("tcp", "198.18.0.53:53")
	if err != nil {
		t.Fatal("provider DNS connect", err)
	}
	dnsConn.SetDeadline(time.Now().Add(3 * time.Second))
	dns := &mdns.Conn{Conn: dnsConn}
	query := new(mdns.Msg).SetQuestion("dns-owned.invalid.", mdns.TypeA)
	if err = dns.WriteMsg(query); err != nil {
		t.Fatal(err)
	}
	answer, err := dns.ReadMsg()
	dnsConn.Close()
	if err != nil || len(answer.Answer) != 1 {
		t.Fatal("provider DNS response", err)
	}
	if a, ok := answer.Answer[0].(*mdns.A); !ok || !a.A.Equal(net.ParseIP("192.0.2.17")) {
		t.Fatal("provider DNS hosts lost")
	}
	target := strings.TrimPrefix(origin.URL, "http://")
	for _, endpoint := range []string{target, "owned.invalid:" + strings.Split(target, ":")[1]} {
		conn, err := dialer.Dial("tcp", endpoint)
		if err != nil {
			t.Fatal("direct TCP connect", err)
		}
		conn.SetDeadline(time.Now().Add(3 * time.Second))
		io.WriteString(conn, "GET / HTTP/1.0\r\nHost: "+endpoint+"\r\n\r\n")
		response, err := io.ReadAll(conn)
		conn.Close()
		if err != nil || !strings.Contains(string(response), "full-profile-owned-response") {
			t.Fatal("direct hostname must use provider DNS, not Android", endpoint, err)
		}
	}
	if fullProfileProtected.Load() <= beforeProtected {
		t.Fatal("socket ownership callback not exercised")
	}
}
