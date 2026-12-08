//go:build android

package xrayprimary

import (
	"bytes"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"strings"
	"testing"
)

func TestWireGuardExitUsesOnlyUserspaceAndDetoursUDPThroughEntry(t *testing.T) {
	raw := bytes.Repeat([]byte{0xab}, 32)
	key := base64.StdEncoding.EncodeToString(raw)
	w := wgExit{SecretKey: key, PublicKey: key, PreSharedKey: key, Addresses: []string{"10.12.0.2/32"},
		PeerAddress: "192.0.2.9", PeerPort: 51820, AllowedIPs: []string{"0.0.0.0/0", "::/0"},
		KeepAlive: 25, Reserved: []int{1, 2, 3}, MTU: 1400}
	entry := endpoint{Address: "192.0.2.1", Port: 443}
	outbound, err := w.outbound(entry)
	if err != nil {
		t.Fatal(err)
	}
	socket := outbound["streamSettings"].(map[string]any)["sockopt"].(map[string]any)
	settings := outbound["settings"].(map[string]any)
	if outbound["protocol"] != "wireguard" || socket["dialerProxy"] != "entry" || settings["noKernelTun"] != true {
		t.Fatal("wireguard exit lacks strict userspace detour")
	}
	encoded, _ := json.Marshal(w)
	profile := strings.TrimSuffix(fixturePeer, "}") + `,"wgExit":` + string(encoded) + "}"
	snapshot := strings.TrimSuffix(fixtureSettings, "}") + `,"dohUrl":"https://dns.example.test/dns-query","localProxy":{"port":10808}}`
	if _, err := Plan(profile, snapshot); err != nil {
		t.Fatalf("valid WG+HTTPS DNS plan rejected: %v", err)
	}
	if _, err := Plan(strings.Replace(profile, "192.0.2.9", "wg.example.test", 1), snapshot); err != errProfile {
		t.Fatal("unresolved WireGuard peer accepted")
	}
	if _, err := Plan(strings.Replace(profile, `"peerPort":51820`, `"peerPort":51820,"jc":4`, 1), snapshot); err != errProfile {
		t.Fatal("AWG settings silently accepted")
	}
	if _, err := Plan(strings.TrimSuffix(fixturePeer, "}")+`,"wgExit":null}`, snapshot); err != errProfile {
		t.Fatal("explicit null WireGuard exit requires rejection")
	}
	w.PeerAddress, w.PeerPort = entry.Address, entry.Port
	if _, err := w.outbound(entry); err != nil {
		t.Fatal("VLESS TCP and WireGuard UDP can share an IP and port")
	}
	entryID := "00112233-4455-6677-8899-aabbccddeeff"
	if w.diagnosticRedactor(entryID).Replace(key+" "+hex.EncodeToString(raw)+" "+entryID) != "[redacted] [redacted] [redacted]" {
		t.Fatal("wireguard key or entry UUID in diagnostics")
	}
}
