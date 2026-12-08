//go:build android

package xrayprimary

import (
	"net/netip"
	"regexp"
	"strings"
)

const (
	awgRelayTag        = "awg-private-relay"
	awgDenyTag         = "awg-private-deny"
	awgRelayUserPrefix = "mcrf-xray-awg-v1:"
)

type awgLocalSocks struct {
	Port     uint16 `json:"port"`
	Username string `json:"username"`
	Password string `json:"password"`
}

type awgRelayPlan struct {
	Flow        awgLocalSocks `json:"flow"`
	Relay       awgLocalSocks `json:"relay"`
	PeerAddress string        `json:"peerAddress"`
	PeerPort    uint16        `json:"peerPort"`
}

var awgCredential = regexp.MustCompile(`^[a-f0-9]{32}$`)

func (s awgLocalSocks) valid() bool {
	return s.Port >= 1024 && awgCredential.MatchString(s.Username) &&
		awgCredential.MatchString(s.Password) && s.Username != s.Password
}

func (p awgRelayPlan) valid(entry endpoint, localProxy *localProxy) bool {
	relay := p.Relay
	var prefixed bool
	relay.Username, prefixed = strings.CutPrefix(relay.Username, awgRelayUserPrefix)
	return prefixed && entry.Protocol == "" && p.Flow.valid() && relay.valid() && p.Flow.Port != relay.Port &&
		p.Flow.Username != relay.Username && p.Flow.Username != relay.Password &&
		p.Flow.Password != relay.Username && p.Flow.Password != relay.Password &&
		(localProxy == nil || localProxy.Port != p.Flow.Port && localProxy.Port != p.Relay.Port) &&
		numericUnicast(p.PeerAddress) && p.PeerPort != 0 &&
		(p.PeerPort != 443 || entry.Flow != "xtls-rprx-vision")
}

// The flow adapter handles inner traffic. Its peer is always a reviewed local
// listener, never a server address taken from the imported profile.
func (p awgRelayPlan) flowOutbound() map[string]any {
	return map[string]any{
		"tag": "proxy", "protocol": "socks",
		"settings": map[string]any{"servers": []any{map[string]any{
			"address": "127.0.0.1", "port": p.Flow.Port,
			"users": []any{map[string]string{"user": p.Flow.Username, "pass": p.Flow.Password}},
		}}},
	}
}

func (p awgRelayPlan) relayInbound() map[string]any {
	return map[string]any{
		"tag": awgRelayTag, "protocol": "socks", "listen": "127.0.0.1", "port": p.Relay.Port,
		"settings": map[string]any{
			"auth": "password", "udp": true, "ip": "127.0.0.1",
			"accounts": []map[string]string{{"user": p.Relay.Username, "pass": p.Relay.Password}},
		},
	}
}

func (p awgRelayPlan) routes() []any {
	address := netip.MustParseAddr(p.PeerAddress)
	return []any{
		map[string]any{
			"type": "field", "inboundTag": []string{awgRelayTag},
			"network": "udp", "ip": []string{netip.PrefixFrom(address, address.BitLen()).String()},
			"port": p.PeerPort, "outboundTag": "entry",
		},
		map[string]any{"type": "field", "inboundTag": []string{awgRelayTag}, "outboundTag": awgDenyTag},
	}
}
