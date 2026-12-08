//go:build android

package xrayprimary

import (
	"encoding/base64"
	"encoding/hex"
	"net"
	"net/netip"
	"strconv"
	"strings"

	_ "github.com/xtls/xray-core/proxy/wireguard"
)

// WGExitContract identifies the native implementation supporting plain WG via VLESS.
func WGExitContract() string { return "MCRF_XRAY_PRIMARY_WG_EXIT_V1" }

type wgExit struct {
	SecretKey    string   `json:"secretKey"`
	Addresses    []string `json:"addresses"`
	PeerAddress  string   `json:"peerAddress"`
	PeerPort     uint16   `json:"peerPort"`
	PublicKey    string   `json:"publicKey"`
	PreSharedKey string   `json:"preSharedKey,omitempty"`
	AllowedIPs   []string `json:"allowedIPs"`
	KeepAlive    uint16   `json:"keepAlive,omitempty"`
	Reserved     []int    `json:"reserved,omitempty"`
	MTU          uint16   `json:"mtu,omitempty"`
}

func validWGKey(text string) bool {
	raw, err := base64.StdEncoding.Strict().DecodeString(text)
	return err == nil && len(raw) == 32 && base64.StdEncoding.EncodeToString(raw) == text
}

func (w wgExit) diagnosticRedactor(entryID string) *strings.Replacer {
	pairs := []string{}
	for _, key := range []string{w.SecretKey, w.PublicKey, w.PreSharedKey} {
		if key == "" {
			continue
		}
		raw, _ := base64.StdEncoding.DecodeString(key)
		hexKey := hex.EncodeToString(raw)
		for _, form := range []string{key, hexKey, strings.ToUpper(hexKey)} {
			pairs = append(pairs, form, "[redacted]")
		}
	}
	if entryID != "" {
		pairs = append(pairs, entryID, "[redacted]")
	}
	return strings.NewReplacer(pairs...)
}

func validWGPrefixes(items []string, limit int, host bool) bool {
	if len(items) == 0 || len(items) > limit {
		return false
	}
	for _, raw := range items {
		value, err := netip.ParsePrefix(raw)
		if err != nil || value.Addr().Is4In6() || (host && !value.Addr().IsGlobalUnicast()) {
			return false
		}
	}
	return true
}

func (w wgExit) outbound(entry endpoint) (map[string]any, error) {
	if !validWGKey(w.SecretKey) || !validWGKey(w.PublicKey) ||
		(w.PreSharedKey != "" && !validWGKey(w.PreSharedKey)) ||
		!validWGPrefixes(w.Addresses, 16, true) || !validWGPrefixes(w.AllowedIPs, 256, false) ||
		!numericUnicast(w.PeerAddress) || w.PeerPort == 0 ||
		(w.PeerPort == 443 && entry.Flow == "xtls-rprx-vision") ||
		(w.MTU != 0 && (w.MTU < 576 || w.MTU > 9000)) ||
		(len(w.Reserved) != 0 && len(w.Reserved) != 3) {
		return nil, errProfile
	}
	reserved := make([]byte, len(w.Reserved))
	for i, value := range w.Reserved {
		if value < 0 || value > 255 {
			return nil, errProfile
		}
		reserved[i] = byte(value)
	}
	peer := map[string]any{
		"publicKey": w.PublicKey, "endpoint": net.JoinHostPort(w.PeerAddress, strconv.Itoa(int(w.PeerPort))),
		"allowedIPs": w.AllowedIPs, "keepAlive": w.KeepAlive,
	}
	if w.PreSharedKey != "" {
		peer["preSharedKey"] = w.PreSharedKey
	}
	return map[string]any{
		"tag": "proxy", "protocol": "wireguard",
		"settings": map[string]any{
			"secretKey": w.SecretKey, "address": w.Addresses, "peers": []any{peer},
			"mtu": w.MTU, "reserved": reserved, "noKernelTun": true,
		},
		"streamSettings": map[string]any{"sockopt": map[string]any{"dialerProxy": "entry"}},
	}, nil
}
