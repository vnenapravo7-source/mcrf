// SPDX-License-Identifier: GPL-3.0-or-later
package main

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	xlog "github.com/xtls/xray-core/app/log"
	clog "github.com/xtls/xray-core/common/log"
	"github.com/xtls/xray-core/common/uuid"
	"github.com/xtls/xray-core/core"
	conf "github.com/xtls/xray-core/infra/conf"
	"github.com/xtls/xray-core/infra/conf/serial"
	_ "github.com/xtls/xray-core/main/distro/all"
	"github.com/xtls/xray-core/transport/internet"
	"github.com/xtls/xray-core/transport/internet/browser_dialer"
	bridge "mcrf.local/optionalbridge"
	"net"
	"net/netip"
	"net/url"
	"regexp"
	"strconv"
	"strings"
)

const descriptor = `{"api":1,"kind":"xray","upstream":"e662c22ab1096883c4df200a0e8068a89da04df1","capabilities":["vless","xhttp","reality","mux","socks5-udp-associate","server-address-dns-v1","authenticated-entry-chain-v1","authenticated-entry-chain-trojan-v1","authenticated-entry-chain-vmess-v1","authenticated-entry-chain-vless-ws-v1","authenticated-entry-chain-vless-grpc-v1","authenticated-entry-chain-vless-xhttp-v1"],"ingress":"authenticated-loopback-socks5-tcp-udp","commands":["STOP","NETWORK_CHANGED"],"readiness":"listener-only"}`

var physicalDialerPatch string
var socksIngressPatch string

func strict(raw json.RawMessage, dest any) error {
	d := json.NewDecoder(bytes.NewReader(raw))
	d.DisallowUnknownFields()
	return d.Decode(dest)
}

func validate(out map[string]json.RawMessage) error {
	var s struct {
		Vnext []struct {
			Address string `json:"address"`
			Port    uint16 `json:"port"`
			Users   []struct {
				ID         string `json:"id"`
				Encryption string `json:"encryption"`
				Flow       string `json:"flow"`
				Level      uint32 `json:"level"`
				Email      string `json:"email"`
			} `json:"users"`
		} `json:"vnext"`
	}
	if strict(out["settings"], &s) != nil || len(s.Vnext) != 1 || s.Vnext[0].Address == "" || s.Vnext[0].Port == 0 || len(s.Vnext[0].Users) != 1 {
		return errors.New("one VLESS server and user required")
	}
	u := s.Vnext[0].Users[0]
	if u.Encryption != "none" || u.Flow != "" && u.Flow != "xtls-rprx-vision" {
		return errors.New("unsupported VLESS user options")
	}
	var stream conf.StreamConfig
	if raw, ok := out["streamSettings"]; ok {
		if strict(raw, &stream) != nil {
			return errors.New("invalid stream fields")
		}
		m, e := bridge.Object(raw)
		if e != nil {
			return e
		}
		allowed := map[string]bool{"network": true, "security": true, "tlsSettings": true, "realitySettings": true, "rawSettings": true, "tcpSettings": true, "xhttpSettings": true, "wsSettings": true, "grpcSettings": true, "httpupgradeSettings": true}
		for k := range m {
			if !allowed[k] {
				return errors.New("unsupported stream field")
			}
		}
		network := "raw"
		if stream.Network != nil {
			network = string(*stream.Network)
		}
		if network != "raw" && network != "tcp" && network != "xhttp" && network != "ws" && network != "grpc" && network != "httpupgrade" {
			return errors.New("unsupported transport")
		}
		if stream.Security != "" && stream.Security != "none" && stream.Security != "tls" && stream.Security != "reality" {
			return errors.New("unsupported security")
		}
		if t := stream.TLSSettings; t != nil {
			if t.MasterKeyLog != "" || len(t.Certs) > 0 || t.ECHSocketSettings != nil || t.ECHServerKeys != "" || strings.Contains(t.ECHConfigList, "+") {
				return errors.New("external file or resolver TLS options unsupported")
			}
		}
		if r := stream.REALITYSettings; r != nil {
			if r.MasterKeyLog != "" || r.Show || r.Target != nil || r.Dest != nil || r.PrivateKey != "" {
				return errors.New("client REALITY only")
			}
		}
		if x := stream.XHTTPSettings; x != nil {
			xm, e := bridge.Object(m["xhttpSettings"])
			if e != nil {
				return e
			}
			if e = bridge.RejectKeys(xm, "downloadSettings"); e != nil {
				return e
			}
			if extra, ok := xm["extra"]; ok {
				ex, e := bridge.Object(extra)
				if e != nil {
					return e
				}
				var config conf.SplitHTTPConfig
				if strict(extra, &config) != nil {
					return errors.New("unknown XHTTP extra")
				}
				if e = bridge.RejectKeys(ex, "downloadSettings", "extra"); e != nil {
					return e
				}
			}
		}
		if u.Flow != "" && (network != "raw" && network != "tcp" || stream.Security != "tls" && stream.Security != "reality") {
			return errors.New("Vision requires raw TLS or REALITY")
		}
	}
	if raw, ok := out["mux"]; ok {
		var mux conf.MuxConfig
		if strict(raw, &mux) != nil {
			return errors.New("invalid mux")
		}
		if mux.Enabled && (mux.Concurrency < 1 || mux.Concurrency > 1024 || u.Flow != "") {
			return errors.New("invalid mux concurrency or Vision conflict")
		}
	}
	return nil
}

func chainExitPeer(out map[string]json.RawMessage) (string, error) {
	var protocol string
	json.Unmarshal(out["protocol"], &protocol)
	switch protocol {
	case "vless":
		var settings struct {
			Vnext []struct {
				Address string
				Users   []struct{ Flow string }
			}
		}
		if json.Unmarshal(out["settings"], &settings) == nil && len(settings.Vnext) == 1 &&
			len(settings.Vnext[0].Users) == 1 && settings.Vnext[0].Users[0].Flow == "" {
			return settings.Vnext[0].Address, nil
		}
	case "vmess":
		var settings struct {
			Vnext []struct {
				Address string `json:"address"`
				Port    uint16 `json:"port"`
				Users   []struct {
					ID       string `json:"id"`
					Security string `json:"security"`
				} `json:"users"`
			} `json:"vnext"`
		}
		if strict(out["settings"], &settings) == nil && len(settings.Vnext) == 1 {
			peer := settings.Vnext[0]
			if peer.Port != 0 && len(peer.Users) == 1 {
				user := peer.Users[0]
				id, err := uuid.ParseString(user.ID)
				if err == nil && strings.EqualFold(id.String(), user.ID) {
					switch user.Security {
					case "auto", "aes-128-gcm", "chacha20-poly1305":
						return peer.Address, nil
					}
				}
			}
		}
	case "trojan":
		var settings struct {
			Servers []struct {
				Address  string `json:"address"`
				Port     uint16 `json:"port"`
				Password string `json:"password"`
			} `json:"servers"`
		}
		if strict(out["settings"], &settings) == nil && len(settings.Servers) == 1 {
			peer := settings.Servers[0]
			if peer.Port != 0 && strings.TrimSpace(peer.Password) != "" && len(peer.Password) <= 1024 {
				return peer.Address, nil
			}
		}
	}
	return "", errors.New("invalid entry chain exit peer")
}

func chainWebSocket(out, stream, tls map[string]json.RawMessage) bool {
	if string(out["protocol"]) != `"vless"` || len(stream) != 4 {
		return false
	}
	var ws struct {
		Path    string            `json:"path"`
		Headers map[string]string `json:"headers"`
	}
	if strict(stream["wsSettings"], &ws) != nil || !chainHTTPPath(ws.Path) {
		return false
	}
	for key, value := range ws.Headers {
		if key != "Host" || !chainHTTPHost(value) {
			return false
		}
	}
	return chainTLSALPN(tls["alpn"], "http/1.1")
}

func chainHTTPPath(path string) bool {
	if len(path) > 512 || !strings.HasPrefix(path, "/") || strings.HasPrefix(path, "//") || strings.ContainsAny(path, "?#") {
		return false
	}
	_, err := url.ParseRequestURI(path)
	return err == nil
}

func chainHTTPHost(value string) bool {
	host, err := url.Parse("https://" + value)
	return err == nil && host.Hostname() != "" && host.Host == value && host.User == nil
}

func chainXHTTP(out, stream, tls map[string]json.RawMessage) bool {
	if string(out["protocol"]) != `"vless"` || len(stream) != 4 {
		return false
	}
	var xhttp struct {
		Path string `json:"path"`
		Host string `json:"host"`
		Mode string `json:"mode"`
	}
	if strict(stream["xhttpSettings"], &xhttp) != nil || !chainHTTPPath(xhttp.Path) ||
		xhttp.Host != "" && !chainHTTPHost(xhttp.Host) {
		return false
	}
	switch xhttp.Mode {
	case "", "auto", "packet-up", "stream-up", "stream-one":
		return chainTLSALPN(tls["alpn"], "h2") || chainTLSALPN(tls["alpn"], "http/1.1")
	}
	return false
}

func chainTLSALPN(raw json.RawMessage, expected string) bool {
	if raw == nil {
		return true
	}
	var protocols []string
	return json.Unmarshal(raw, &protocols) == nil && len(protocols) == 1 && protocols[0] == expected
}

var chainGRPCService = regexp.MustCompile(`^[A-Za-z0-9_.-]{1,128}$`)

func chainGRPC(out, stream, tls map[string]json.RawMessage) bool {
	if string(out["protocol"]) != `"vless"` || len(stream) != 4 {
		return false
	}
	var grpc struct {
		ServiceName string `json:"serviceName"`
	}
	return strict(stream["grpcSettings"], &grpc) == nil && chainGRPCService.MatchString(grpc.ServiceName) &&
		chainTLSALPN(tls["alpn"], "h2")
}

// The host supplies only credentials for its owned entry. The worker constructs
// the loopback SOCKS hop and the fixed dialer tag itself.
func chainedOutbound(out map[string]json.RawMessage, raw json.RawMessage, c bridge.Config) (map[string]any, error) {
	if browser_dialer.HasBrowserDialer() {
		return nil, errors.New("authenticated entry chain cannot use the browser dialer")
	}
	var entry struct {
		Port     uint16 `json:"port"`
		Username string `json:"username"`
		Password string `json:"password"`
	}
	validCredential := func(value string) bool {
		if len(value) < 16 || len(value) > 255 {
			return false
		}
		for _, character := range value {
			if character < '!' || character > '~' {
				return false
			}
		}
		return true
	}
	_, localPort, _ := net.SplitHostPort(c.SOCKS)
	if strict(raw, &entry) != nil || entry.Port < 1024 || strconv.Itoa(int(entry.Port)) == localPort ||
		!validCredential(entry.Username) || !validCredential(entry.Password) || c.ServerDNS != nil {
		return nil, errors.New("invalid authenticated entry chain")
	}
	stream, err := bridge.Object(out["streamSettings"])
	if err != nil {
		return nil, err
	}
	var network, security string
	json.Unmarshal(stream["network"], &network)
	json.Unmarshal(stream["security"], &security)
	tls, err := bridge.Object(stream["tlsSettings"])
	if err != nil {
		return nil, err
	}
	for key := range tls {
		switch key {
		case "serverName", "allowInsecure", "alpn", "fingerprint":
		default:
			return nil, errors.New("unsupported entry chain TLS fields")
		}
	}
	var insecure bool
	var name string
	if value := tls["allowInsecure"]; value != nil && json.Unmarshal(value, &insecure) != nil {
		return nil, errors.New("invalid entry chain TLS validation")
	}
	json.Unmarshal(tls["serverName"], &name)
	address, err := chainExitPeer(out)
	if err != nil {
		return nil, err
	}
	peer, err := netip.ParseAddr(address)
	peer = peer.Unmap()
	transportOK := network == "raw" && len(stream) == 3 || network == "ws" && chainWebSocket(out, stream, tls) ||
		network == "grpc" && chainGRPC(out, stream, tls) || network == "xhttp" && chainXHTTP(out, stream, tls)
	if err != nil || peer.Zone() != "" || peer.IsUnspecified() || peer.IsLoopback() || peer.IsMulticast() ||
		!transportOK || security != "tls" || insecure || strings.TrimSpace(name) == "" ||
		out["mux"] != nil {
		return nil, errors.New("entry chain requires single TCP/TLS exit with a literal peer")
	}
	stream["sockopt"] = json.RawMessage(`{"dialerProxy":"mcrf-authenticated-entry"}`)
	out["streamSettings"], err = json.Marshal(stream)
	if err != nil {
		return nil, err
	}
	return map[string]any{
		"tag": "mcrf-authenticated-entry", "protocol": "socks",
		"settings": map[string]any{"address": "127.0.0.1", "port": entry.Port, "user": entry.Username, "pass": entry.Password},
	}, nil
}

func workerConfig(c bridge.Config) (map[string]any, bool, error) {
	store, err := bridge.CAStore(c.CertificateStore)
	if err != nil || store != "system" {
		return nil, false, errors.New("Xray requires system certificate store")
	}
	out, err := bridge.Object(c.Outbound)
	if err != nil {
		return nil, false, err
	}
	var protocol string
	json.Unmarshal(out["protocol"], &protocol)
	chain := out["mcrf_chain_entry"]
	delete(out, "mcrf_chain_entry")
	if protocol != "vless" && (chain == nil || protocol != "trojan" && protocol != "vmess") {
		return nil, false, errors.New("VLESS outbound or authenticated Trojan/VMess chain required")
	}
	if err = bridge.RejectKeys(out, "proxySettings", "sendThrough"); err != nil {
		return nil, false, err
	}
	// External inputs cannot inject outbounds or raw dialer controls.
	allowed := map[string]bool{"protocol": true, "settings": true, "streamSettings": true, "mux": true, "tag": true}
	for k := range out {
		if !allowed[k] {
			return nil, false, errors.New("unknown outbound field")
		}
	}
	if protocol == "vless" {
		if err = validate(out); err != nil {
			return nil, false, err
		}
	}
	if stream, ok := out["streamSettings"]; ok {
		m, e := bridge.Object(stream)
		if e != nil {
			return nil, false, e
		}
		if e = bridge.RejectKeys(m, "sockopt"); e != nil {
			return nil, false, e
		}
	}
	out["tag"] = json.RawMessage(`"proxy"`)
	_, port, _ := net.SplitHostPort(c.SOCKS)
	p, _ := strconv.Atoi(port)
	outbounds := []any{out}
	if chain != nil {
		entry, chainErr := chainedOutbound(out, chain, c)
		if chainErr != nil {
			return nil, false, chainErr
		}
		outbounds = append(outbounds, entry)
	}
	conf := map[string]any{"log": map[string]any{"loglevel": "warning", "access": "none"}, "inbounds": []any{map[string]any{"listen": "127.0.0.1", "port": p, "protocol": "socks", "settings": map[string]any{"auth": "password", "accounts": []any{map[string]string{"user": c.User, "pass": c.Password}}, "udp": true, "ip": "127.0.0.1"}}}, "outbounds": outbounds}
	return conf, chain != nil, nil
}

func create(ctx context.Context, c bridge.Config) (bridge.Core, error) {
	conf, chained, err := workerConfig(c)
	if err != nil {
		return nil, err
	}
	data, _ := json.Marshal(conf)
	config, err := serial.LoadJSONConfig(bytes.NewReader(data))
	if err != nil {
		return nil, err
	}
	network := bridge.PhysicalNetwork(c.PhysicalNetworkHandle)
	if network != 0 && !chained {
		if physicalDialerPatch != "fail-closed-v1" {
			return nil, errors.New("Xray physical network requires fail-closed dialer")
		}
		if err := network.BindProcess(); err != nil {
			return nil, err
		}
		if err := internet.RegisterDialerController(network.Control); err != nil {
			return nil, err
		}
	}
	instance, err := core.New(config)
	if err != nil {
		return nil, err
	}
	if c.ServerDNS == nil {
		return instance, nil
	}
	resolver, err := newServerResolverOnNetwork(ctx, c.ServerDNS, network)
	if err != nil {
		instance.Close()
		return nil, err
	}
	instance.SetOutboundDNS(resolver, resolver.strategy())
	return &dnsOwnedCore{Core: instance, resolver: resolver}, nil
}

// stdout belongs to the parent readiness protocol, including during core startup.
// Android merges stderr into the bounded diagnostics reader; host tools keep it separate.
func init() {
	clog.RegisterHandler(clog.NewLogger(clog.CreateStderrLogWriter()))
	if err := xlog.RegisterHandlerCreator(xlog.LogType_Console, func(_ xlog.LogType, _ xlog.HandlerCreatorOptions) (clog.Handler, error) {
		return clog.NewLogger(clog.CreateStderrLogWriter()), nil
	}); err != nil {
		panic(err)
	}
}

func main() {
	capabilities := descriptor
	if socksIngressPatch == "exact-udp-source-v1" {
		capabilities = strings.Replace(capabilities, `"capabilities":[`, `"capabilities":["udp-authenticated-source-port-v1",`, 1)
	}
	if physicalDialerPatch == "fail-closed-v1" {
		capabilities = strings.Replace(capabilities, `"capabilities":[`, `"capabilities":["`+bridge.PhysicalNetworkCapability+`",`, 1)
	}
	bridge.Main(capabilities, create)
}
