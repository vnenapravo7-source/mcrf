//go:build android

package xrayprimary

import (
	"bytes"
	"context"
	"io"
	"net/http"
	"strings"
	"testing"
)

func TestDoHPlanKeepsNumericCaptureAndRejectsFallbackConfiguration(t *testing.T) {
	const secure = `"dohUrl":"https://cloudflare-dns.com/dns-query"`
	snapshot := strings.TrimSuffix(fixtureSettings, "}") + "," + secure + "}"
	if plan, err := Plan(fixturePeer, snapshot); err != nil || !strings.Contains(plan, "192.0.2.53") {
		t.Fatalf("secure plan rejected: %v", err)
	}
	for _, invalid := range []string{
		strings.Replace(snapshot, secure, `"dohUrl":null`, 1),
		strings.Replace(snapshot, secure, `"dohUrl":""`, 1),
		strings.Replace(snapshot, "https://", "http://", 1),
		strings.Replace(snapshot, "https://", "https+local://", 1),
		strings.Replace(snapshot, "cloudflare-dns.com", "user@cloudflare-dns.com", 1),
		strings.Replace(snapshot, "192.0.2.53", "2001:db8::53", 1),
		strings.TrimSuffix(snapshot, "}") + `,"fakeIp":true}`,
	} {
		if _, err := Plan(fixturePeer, invalid); err != errProfile {
			t.Fatalf("unsupported encrypted DNS configuration accepted: %v", err)
		}
	}
}

type dohRoundTripFunc func(*http.Request) (*http.Response, error)

func (f dohRoundTripFunc) RoundTrip(req *http.Request) (*http.Response, error) { return f(req) }

func TestDoHGoClientVerifiesIdentityRestoresIDAndNeverFollowsRedirect(t *testing.T) {
	const endpoint = "https://dns.example.test/dns-query"
	target, err := dohTarget(endpoint)
	if err != nil {
		t.Fatal(err)
	}
	handler := newDoHHandler(target, nil)
	defer handler.Close()
	if handler.transport.TLSClientConfig.InsecureSkipVerify ||
		handler.transport.TLSClientConfig.ServerName != "dns.example.test" ||
		handler.transport.Proxy != nil {
		t.Fatal("encrypted resolver must use verified TLS and its configured dialer")
	}
	calls := 0
	status := http.StatusOK
	query := []byte{0xab, 0xcd, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0}
	handler.client.Transport = dohRoundTripFunc(func(req *http.Request) (*http.Response, error) {
		calls++
		wire, err := io.ReadAll(req.Body)
		if err != nil || req.Method != http.MethodPost || req.URL.String() != endpoint ||
			req.Header.Get("Content-Type") != dnsMediaType || wire[0] != 0 || wire[1] != 0 {
			t.Fatal("invalid encrypted DNS request")
		}
		wire[2] |= 0x80
		return &http.Response{StatusCode: status,
			Header: http.Header{"Content-Type": {dnsMediaType}, "Location": {"http://other.example.test/dns-query"}},
			Body:   io.NopCloser(bytes.NewReader(wire)), Request: req}, nil
	})
	response, err := handler.exchange(context.Background(), query)
	if err != nil || !bytes.Equal(response[:2], query[:2]) || calls != 1 {
		t.Fatalf("unexpected DNS response: %v", err)
	}
	status = http.StatusFound
	if _, err := handler.exchange(context.Background(), query); err == nil || calls != 2 {
		t.Fatal("resolver redirect was followed or accepted")
	}
}
