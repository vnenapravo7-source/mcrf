//go:build android

package xrayprimary

import (
	"bytes"
	"context"
	"encoding/base64"
	"encoding/json"
	"errors"
	"io"
	"net/netip"
	"net/url"
	"os"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"unicode"

	_ "github.com/xtls/xray-core/app/dispatcher"
	_ "github.com/xtls/xray-core/app/dns"
	xraylog "github.com/xtls/xray-core/app/log"
	_ "github.com/xtls/xray-core/app/proxyman/inbound"
	_ "github.com/xtls/xray-core/app/proxyman/outbound"
	_ "github.com/xtls/xray-core/app/router"
	clog "github.com/xtls/xray-core/common/log"
	"github.com/xtls/xray-core/common/platform"
	"github.com/xtls/xray-core/core"
	xraydns "github.com/xtls/xray-core/features/dns"
	"github.com/xtls/xray-core/infra/conf/serial"
	_ "github.com/xtls/xray-core/proxy/blackhole"
	_ "github.com/xtls/xray-core/proxy/freedom"
	"github.com/xtls/xray-core/proxy/socks"
	_ "github.com/xtls/xray-core/proxy/trojan"
	"github.com/xtls/xray-core/proxy/tun"
	_ "github.com/xtls/xray-core/proxy/vless/outbound"
	_ "github.com/xtls/xray-core/proxy/vmess/outbound"
	"github.com/xtls/xray-core/transport/internet"
	_ "github.com/xtls/xray-core/transport/internet/grpc"
	_ "github.com/xtls/xray-core/transport/internet/splithttp"
	_ "github.com/xtls/xray-core/transport/internet/tcp"
	xraytls "github.com/xtls/xray-core/transport/internet/tls"
	_ "github.com/xtls/xray-core/transport/internet/websocket"
)

const contract = 1

type endpoint struct {
	Protocol    string         `json:"protocol,omitempty"`
	Address     string         `json:"address"`
	Port        uint16         `json:"port"`
	ID          string         `json:"id"`
	Password    string         `json:"password,omitempty"`
	Cipher      string         `json:"cipher,omitempty"`
	ServerName  string         `json:"serverName"`
	ALPN        []string       `json:"alpn,omitempty"`
	Fingerprint string         `json:"fingerprint,omitempty"`
	Flow        string         `json:"flow,omitempty"`
	Reality     *realityPeer   `json:"reality,omitempty"`
	Transport   *peerTransport `json:"transport,omitempty"`
}

type realityPeer struct {
	PublicKey string `json:"publicKey"`
	ShortID   string `json:"shortId"`
}

type peerTransport struct {
	Kind         string `json:"type"`
	Path         string `json:"path,omitempty"`
	Host         string `json:"host,omitempty"`
	ServiceName  string `json:"serviceName,omitempty"`
	Mode         string `json:"mode,omitempty"`
	PaddingBytes string `json:"xPaddingBytes,omitempty"`
}

type profileEndpoints struct {
	endpoint
	FullProfile json.RawMessage `json:"fullProfile,omitempty"`
	RoutingMode string          `json:"routingMode,omitempty"`
	Exit        *endpoint       `json:"exit,omitempty"`
	WGExit      json.RawMessage `json:"wgExit,omitempty"`
}

// TrojanContract identifies the native implementation supporting TCP/TLS Trojan.
func TrojanContract() string { return "MCRF_XRAY_PRIMARY_TROJAN_TCP_TLS_V1" }

// VmessContract identifies the native implementation supporting AEAD VMess over TCP/TLS.
func VmessContract() string { return "MCRF_XRAY_PRIMARY_VMESS_AEAD_TCP_TLS_V1" }

// FakeDNSContract identifies FakeDNS recovery on both VPN and local proxy ingress.
func FakeDNSContract() string { return "MCRF_XRAY_PRIMARY_FAKEDNS_INGRESS_V1" }

// AWGExitContract identifies support for both halves of the private UDP relay.
func AWGExitContract() string { return "MCRF_XRAY_PRIMARY_AWG_EXIT_V1" }

// AddressRulesContract binds ordered rules, FakeIP direct resolution and independent HTTPS checks.
func AddressRulesContract() string { return "MCRF_XRAY_PRIMARY_ADDRESS_RULES_V5" }

type settings struct {
	Schema        int           `json:"schema"`
	Mode          string        `json:"mode"`
	MTU           uint16        `json:"mtu"`
	DNS           []string      `json:"dns"`
	DoHURL        dohURL        `json:"dohUrl,omitempty"`
	FakeIP        bool          `json:"fakeIp"`
	FakeIPv6      bool          `json:"fakeIpv6"`
	LocalProxy    *localProxy   `json:"localProxy,omitempty"`
	AWGRelay      *awgRelayPlan `json:"awgRelay,omitempty"`
	AddressRules  []addressRule `json:"addressRules,omitempty"`
	redact        *strings.Replacer
	proxyTag      string
	dohHandlerTag string
}

type addressRule struct {
	Target  string   `json:"target"`
	CIDRs   []string `json:"cidrs,omitempty"`
	Domains []string `json:"domains,omitempty"`
}

func compileAddressRules(input []addressRule) ([]any, []any, error) {
	if len(input) > 256 {
		return nil, nil, errProfile
	}
	rules := make([]any, 0, len(input))
	outbounds := make([]any, 0, 2)
	targets := map[string]string{"proxy": "proxy", "direct": "mcrf-ip-direct", "block": "mcrf-ip-block"}
	seen := map[string]bool{}
	total := 0
	for _, rule := range input {
		tag := targets[rule.Target]
		count := len(rule.CIDRs) + len(rule.Domains)
		total += count
		if tag == "" || count == 0 || total > 16384 {
			return nil, nil, errProfile
		}
		prefixes := make([]string, 0, len(rule.CIDRs))
		for _, raw := range rule.CIDRs {
			prefix, err := netip.ParsePrefix(raw)
			if err != nil || prefix.Addr().Is4In6() {
				return nil, nil, errProfile
			}
			prefixes = append(prefixes, prefix.Masked().String())
		}
		domains := make([]string, 0, len(rule.Domains))
		for _, raw := range rule.Domains {
			kind, host, ok := strings.Cut(raw, ":")
			if !ok || (kind != "full" && kind != "domain") ||
				!validServerName(host) && !(kind == "domain" && dnsLabel.MatchString(host)) {
				return nil, nil, errProfile
			}
			domains = append(domains, kind+":"+strings.ToLower(host))
		}
		if !seen[tag] && rule.Target != "proxy" {
			protocol := "blackhole"
			if rule.Target == "direct" {
				protocol = "freedom"
			}
			outbounds = append(outbounds, map[string]any{"tag": tag, "protocol": protocol})
			seen[tag] = true
		}
		if len(prefixes) != 0 {
			rules = append(rules, map[string]any{
				"type": "field", "inboundTag": []string{"vpn"}, "ip": prefixes, "outboundTag": tag,
			})
		}
		if len(domains) != 0 {
			rules = append(rules, map[string]any{
				"type": "field", "inboundTag": []string{"vpn"}, "domain": domains, "outboundTag": tag,
			})
		}
	}
	return rules, outbounds, nil
}

type localProxy struct {
	Port     uint16  `json:"port"`
	Username *string `json:"username,omitempty"`
	Password *string `json:"password,omitempty"`
}

func (p localProxy) inbound() (map[string]any, error) {
	if p.Port < 1024 || (p.Username == nil) != (p.Password == nil) {
		return nil, errProfile
	}
	options := map[string]any{"auth": "noauth", "udp": true, "ip": "127.0.0.1"}
	if p.Username != nil {
		for _, value := range []string{*p.Username, *p.Password} {
			if len(value) == 0 || len(value) > 255 || strings.ContainsFunc(value, unicode.IsControl) {
				return nil, errProfile
			}
		}
		options["auth"] = "password"
		options["accounts"] = []map[string]string{{"user": *p.Username, "pass": *p.Password}}
	}
	return map[string]any{
		"tag": "local-proxy", "protocol": "mixed", "listen": "127.0.0.1", "port": p.Port,
		"settings": options,
	}, nil
}

var (
	used             atomic.Bool
	uuid             = regexp.MustCompile(`^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$`)
	dnsLabel         = regexp.MustCompile(`^[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?$`)
	shortID          = regexp.MustCompile(`^([A-Fa-f0-9]{2}){0,8}$`)
	service          = regexp.MustCompile(`^[A-Za-z0-9_.-]{1,128}$`)
	errProfile       = errors.New("XRAY_PROFILE_UNSUPPORTED")
	errFingerprint   = errors.New("XRAY_FINGERPRINT_UNSUPPORTED")
	fingerprintToken = regexp.MustCompile(`^[a-z0-9][a-z0-9_-]{0,95}$`)
)

func Contract() int { return contract }

// SocketOwner is called in the worker synchronously before the socket is used.
type SocketOwner interface {
	ProtectAndBind(fd int) bool
}

type Session struct {
	instance           *core.Instance
	diagnostics        *diagnosticQueue
	lifetime           context.Context
	cancel             context.CancelFunc
	exitHealthEnabled  bool
	exitHealthFakeDNS  xraydns.FakeDNSEngine
	exitHealthProxyTag string
	close              sync.Once
	closeErr           error
}

// Native warning/error output stays process-local until the worker drains it.
type diagnosticQueue struct {
	mu     sync.Mutex
	lines  []string
	redact *strings.Replacer
}

func (q *diagnosticQueue) Handle(msg clog.Message) {
	message, ok := msg.(*clog.GeneralMessage)
	if !ok || message.Severity > clog.Severity_Warning {
		return
	}
	q.mu.Lock()
	defer q.mu.Unlock()
	if len(q.lines) >= 16 {
		return
	}
	line := message.String()
	if q.redact != nil {
		line = q.redact.Replace(line)
	}
	if len(line) <= 4096 {
		q.lines = append(q.lines, line)
	}
}

// DrainDiagnostics moves one bounded batch to the Android worker for sanitization.
func (s *Session) DrainDiagnostics() string {
	q := s.diagnostics
	q.mu.Lock()
	lines := q.lines
	q.lines = nil
	q.mu.Unlock()
	encoded, err := json.Marshal(lines)
	if err != nil || len(lines) == 0 {
		return "[]"
	}
	return string(encoded)
}

// ActiveConnections returns only bounded socket metadata for this worker.
func (s *Session) ActiveConnections() string {
	encoded, err := json.Marshal(tun.PrimaryConnectionRows())
	if err != nil {
		return "null"
	}
	return string(encoded)
}

func (s *Session) Close() error {
	s.close.Do(func() {
		s.cancel()
		if s.instance.Close() != nil {
			s.closeErr = errors.New("XRAY_CLOSE_FAILED")
		}
	})
	return s.closeErr
}

func strict(input string, object any) error {
	return strictBounded(input, object, 4096)
}

func strictBounded(input string, object any, maximum int) error {
	if len(input) == 0 || len(input) > maximum {
		return errProfile
	}
	reader := json.NewDecoder(strings.NewReader(input))
	reader.DisallowUnknownFields()
	if reader.Decode(object) != nil || reader.Decode(new(any)) != io.EOF {
		return errProfile
	}
	return nil
}

func numericUnicast(value string) bool {
	ip, err := netip.ParseAddr(value)
	return err == nil && ip.Zone() == "" && !ip.Is4In6() && ip.IsGlobalUnicast()
}

func validServerName(name string) bool {
	if len(name) > 253 || !strings.Contains(name, ".") {
		return false
	}
	if _, err := netip.ParseAddr(name); err == nil {
		return false
	}
	for _, label := range strings.Split(name, ".") {
		if !dnsLabel.MatchString(label) {
			return false
		}
	}
	return true
}

// prepare accepts only the internal projection of an explicitly selected,
// numeric VLESS/TLS endpoint, full capture and DNS sent through the same proxy.
// The host must reject every active profile feature it cannot project.
func prepare(profile, snapshot string) (*core.Config, settings, error) {
	var profileInput profileEndpoints
	var plan settings
	if strictBounded(profile, &profileInput, 132*1024) != nil || strict(snapshot, &plan) != nil {
		return nil, settings{}, errProfile
	}
	if len(profileInput.FullProfile) != 0 {
		var fields map[string]json.RawMessage
		if json.Unmarshal([]byte(profile), &fields) != nil || len(fields) != 2 || fields["fullProfile"] == nil || fields["routingMode"] == nil {
			return nil, settings{}, errProfile
		}
		return prepareFullProfile(profileInput.FullProfile, profileInput.RoutingMode, plan)
	}
	if profileInput.RoutingMode != "" {
		return nil, settings{}, errProfile
	}
	if !supportedFingerprint(profileInput.Fingerprint) ||
		profileInput.Exit != nil && !supportedFingerprint(profileInput.Exit.Fingerprint) {
		return nil, settings{}, errFingerprint
	}
	if !validEndpoint(profileInput.endpoint) ||
		(len(profileInput.WGExit) != 0 && (profileInput.Exit != nil || plan.FakeIP)) ||
		plan.Schema != contract || plan.Mode != "vpn" || plan.MTU < 1280 || plan.MTU > 9000 ||
		(plan.FakeIPv6 && !plan.FakeIP) ||
		len(plan.DNS) == 0 || len(plan.DNS) > 4 {
		return nil, settings{}, errProfile
	}
	for _, address := range plan.DNS {
		if !numericUnicast(address) {
			return nil, settings{}, errProfile
		}
	}
	if plan.DoHURL != "" {
		if plan.FakeIP || len(plan.DNS) != 1 || !netip.MustParseAddr(plan.DNS[0]).Is4() {
			return nil, settings{}, errProfile
		}
		if _, err := dohTarget(string(plan.DoHURL)); err != nil {
			return nil, settings{}, errProfile
		}
	}
	ipRules, ipOutbounds, err := compileAddressRules(plan.AddressRules)
	if err != nil {
		return nil, settings{}, errProfile
	}
	if plan.FakeIP {
		for _, raw := range ipOutbounds {
			outbound := raw.(map[string]any)
			if outbound["protocol"] == "freedom" {
				// Resolve restored names through this instance's real DNS. ForceIP
				// fails closed instead of retrying through Android's resolver.
				outbound["streamSettings"] = map[string]any{
					"sockopt": map[string]any{"domainStrategy": "ForceIP"},
				}
			}
		}
	}
	inbound := map[string]any{
		"tag": "vpn", "protocol": "tun", "settings": map[string]any{"name": "mcrf-primary", "mtu": plan.MTU},
	}
	for _, rule := range plan.AddressRules {
		if plan.FakeIP {
			break
		}
		if len(rule.Domains) != 0 {
			inbound["sniffing"] = map[string]any{
				"enabled": true, "destOverride": []string{"http", "tls", "quic"}, "routeOnly": true,
			}
			break
		}
	}
	entry := profileInput.endpoint
	peers := []string{entry.Address}
	outbounds := []any{endpointOutbound(entry, "proxy", "")}
	secrets := []string{}
	if entry.Password != "" {
		secrets = append(secrets, entry.Password, "[redacted]")
	}
	if entry.ID != "" {
		secrets = append(secrets, entry.ID, "[redacted]")
	}
	if awg := plan.AWGRelay; awg != nil {
		if profileInput.Exit != nil || len(profileInput.WGExit) != 0 || plan.FakeIP || !awg.valid(entry, plan.LocalProxy) {
			return nil, settings{}, errProfile
		}
		outbounds = []any{awg.flowOutbound(), vlessOutbound(entry, "entry", ""),
			map[string]any{"tag": awgDenyTag, "protocol": "blackhole"}}
		for _, secret := range []string{awg.Flow.Username, awg.Flow.Password, awg.Relay.Username, awg.Relay.Password} {
			secrets = append(secrets, secret, "[redacted]")
		}
	}
	if exit := profileInput.Exit; exit != nil {
		if !validEndpoint(*exit) || (entry.Port == exit.Port &&
			netip.MustParseAddr(entry.Address) == netip.MustParseAddr(exit.Address)) {
			return nil, settings{}, errProfile
		}
		peers = append(peers, exit.Address)
		// Xray's default outbound is first. Only the entry opens a physical connection.
		outbounds = []any{endpointOutbound(*exit, "proxy", "entry"), endpointOutbound(entry, "entry", "")}
		if exit.Password != "" {
			if len(exit.Password) > len(entry.Password) || entry.ID != "" {
				secrets = append([]string{exit.Password, "[redacted]"}, secrets...)
			} else {
				secrets = append(secrets, exit.Password, "[redacted]")
			}
		}
		if exit.ID != "" {
			secrets = append(secrets, exit.ID, "[redacted]")
		}
	}
	if len(secrets) != 0 {
		plan.redact = strings.NewReplacer(secrets...)
	}
	if len(profileInput.WGExit) != 0 {
		if entry.Protocol != "" {
			return nil, settings{}, errProfile
		}
		var exit wgExit
		if strict(string(profileInput.WGExit), &exit) != nil {
			return nil, settings{}, errProfile
		}
		wireGuard, err := exit.outbound(entry)
		if err != nil {
			return nil, settings{}, err
		}
		outbounds = []any{wireGuard, vlessOutbound(entry, "entry", "")}
		plan.redact = exit.diagnosticRedactor(entry.ID)
	}
	native := map[string]any{
		"log":       map[string]any{"loglevel": "warning", "access": "none"},
		"inbounds":  []any{inbound},
		"outbounds": outbounds,
	}
	if plan.LocalProxy != nil {
		mixed, err := plan.LocalProxy.inbound()
		if err != nil {
			return nil, settings{}, err
		}
		native["inbounds"] = append(native["inbounds"].([]any), mixed)
	}
	if plan.FakeIP {
		if err := addFakeDNS(native, plan, peers); err != nil {
			return nil, settings{}, err
		}
	}
	routes := []any{}
	if plan.FakeIP {
		routes = append(routes, map[string]any{
			"type": "field", "inboundTag": []string{"vpn"}, "port": "53", "ip": plan.DNS, "outboundTag": "vpn-fakedns",
		}, map[string]any{
			"type": "field", "inboundTag": []string{fakeDNSResolverTag}, "outboundTag": "proxy",
		}, map[string]any{
			// Restored names are already domains at this point. Only an
			// unmapped synthetic destination can match this AsIs IP rule.
			"type": "field", "inboundTag": []string{"vpn", "local-proxy"}, "ip": fakeDNSRanges(plan.FakeIPv6),
			"outboundTag": "mcrf-fakedns-unmapped",
		})
		native["outbounds"] = append(native["outbounds"].([]any), map[string]any{
			"tag": "mcrf-fakedns-unmapped", "protocol": "blackhole",
		})
	}
	if awg := plan.AWGRelay; awg != nil {
		native["inbounds"] = append(native["inbounds"].([]any), awg.relayInbound())
		routes = append(routes, awg.routes()...)
	}
	if plan.DoHURL != "" {
		routes = append(routes, map[string]any{
			"type": "field", "inboundTag": []string{"vpn"}, "port": "53", "ip": plan.DNS, "outboundTag": dohTag,
		})
	} else if len(ipRules) != 0 && !plan.FakeIP {
		// The platform resolver retains its declared proxy path, even if a
		// user's broader IP rule directs or blocks this address for other ports.
		routes = append(routes, map[string]any{
			"type": "field", "inboundTag": []string{"vpn"}, "port": "53", "ip": plan.DNS, "outboundTag": "proxy",
		})
	}
	routes = append(routes, ipRules...)
	native["outbounds"] = append(native["outbounds"].([]any), ipOutbounds...)
	if (len(profileInput.WGExit) != 0 || plan.AWGRelay != nil) && plan.LocalProxy != nil {
		// The WG netstack's domain resolver uses its own plaintext DNS. A domain
		// must be resolved by the configured VPN DNS before using this local listener.
		routes = append(routes, map[string]any{"type": "field", "inboundTag": []string{"local-proxy"},
			"domain": []string{"regexp:.+"}, "outboundTag": "reject-unresolved"})
		native["outbounds"] = append(native["outbounds"].([]any), map[string]any{
			"tag": "reject-unresolved", "protocol": "blackhole",
		})
	}
	if len(routes) != 0 {
		native["routing"] = map[string]any{"domainStrategy": "AsIs", "rules": routes}
	}
	data, err := json.Marshal(native)
	if err != nil {
		return nil, settings{}, errProfile
	}
	config, err := serial.LoadJSONConfig(bytes.NewReader(data))
	if err != nil {
		return nil, settings{}, errProfile
	}
	return config, plan, nil
}

func supportedFingerprint(value string) bool {
	return value == "" || fingerprintToken.MatchString(value) && xraytls.GetFingerprint(value) != nil
}

func validEndpoint(peer endpoint) bool {
	if !numericUnicast(peer.Address) || peer.Port == 0 || !validServerName(peer.ServerName) {
		return false
	}
	switch peer.Protocol {
	case "":
		if !uuid.MatchString(peer.ID) || peer.Password != "" || peer.Cipher != "" {
			return false
		}
	case "trojan":
		if peer.ID != "" || peer.Cipher != "" || len(peer.Password) == 0 || len(peer.Password) > 1024 ||
			strings.ContainsFunc(peer.Password, unicode.IsControl) ||
			peer.Flow != "" || peer.Reality != nil || peer.Transport != nil {
			return false
		}
	case "vmess":
		if !uuid.MatchString(peer.ID) || peer.Password != "" || peer.Flow != "" ||
			peer.Reality != nil || peer.Transport != nil {
			return false
		}
		switch peer.Cipher {
		case "auto", "aes-128-gcm", "chacha20-poly1305":
		default:
			return false
		}
	default:
		return false
	}
	switch peer.Flow {
	case "", "xtls-rprx-vision", "xtls-rprx-vision-udp443":
	default:
		return false
	}
	switch len(peer.ALPN) {
	case 0:
		if peer.ALPN != nil {
			return false
		}
	case 1, 2:
		for i, protocol := range peer.ALPN {
			if (protocol != "h2" && protocol != "http/1.1") || i > 0 && peer.ALPN[i-1] == protocol {
				return false
			}
		}
	default:
		return false
	}
	if peer.Reality != nil {
		key, err := base64.RawURLEncoding.Strict().DecodeString(peer.Reality.PublicKey)
		if err != nil || len(key) != 32 || !shortID.MatchString(peer.Reality.ShortID) ||
			peer.Fingerprint == "" || peer.ALPN != nil || peer.Transport != nil && peer.Transport.Kind != "xhttp" {
			return false
		}
	}
	return peer.Transport == nil || peer.Flow == "" && peer.Transport.valid(peer.ALPN)
}

func (t peerTransport) valid(alpn []string) bool {
	switch t.Kind {
	case "ws", "xhttp":
		if t.Kind == "ws" {
			if t.Mode != "" || t.PaddingBytes != "" || !compatibleALPN(alpn, "http/1.1") {
				return false
			}
		} else {
			switch t.Mode {
			case "", "auto", "packet-up", "stream-up", "stream-one":
			default:
				return false
			}
			if !validXHTTPPadding(t.PaddingBytes) || !compatibleALPN(alpn, "h2") && !compatibleALPN(alpn, "http/1.1") {
				return false
			}
		}
		path, err := url.ParseRequestURI(t.Path)
		if err != nil || len(t.Path) > 512 || !strings.HasPrefix(t.Path, "/") ||
			strings.HasPrefix(t.Path, "//") || strings.ContainsAny(t.Path, "?#") ||
			strings.ContainsFunc(t.Path, func(r rune) bool { return r < 0x21 || r > 0x7e }) ||
			path.IsAbs() || t.ServiceName != "" {
			return false
		}
		if t.Host == "" {
			return true
		}
		host, err := url.Parse("http://" + t.Host)
		if err != nil || len(t.Host) > 253 || host.Hostname() == "" || host.User != nil ||
			host.Path != "" || host.RawQuery != "" || host.Fragment != "" || host.ForceQuery {
			return false
		}
		if host.Port() == "" {
			return !strings.HasSuffix(host.Host, ":")
		}
		port, err := strconv.ParseUint(host.Port(), 10, 16)
		return err == nil && port > 0
	case "grpc":
		return t.Path == "" && t.Host == "" && t.Mode == "" && t.PaddingBytes == "" && service.MatchString(t.ServiceName) && compatibleALPN(alpn, "h2")
	default:
		return false
	}
}

func validXHTTPPadding(value string) bool {
	if value == "" {
		return true
	}
	if !xhttpPadding.MatchString(value) {
		return false
	}
	first, last, hasRange := strings.Cut(value, "-")
	if !hasRange {
		last = first
	}
	minBytes, _ := strconv.Atoi(first)
	maxBytes, _ := strconv.Atoi(last)
	return minBytes <= maxBytes && maxBytes <= 4096
}

var xhttpPadding = regexp.MustCompile(`^[1-9][0-9]{0,3}(-[1-9][0-9]{0,3})?$`)

func compatibleALPN(alpn []string, protocol string) bool {
	return len(alpn) == 0 || len(alpn) == 1 && alpn[0] == protocol
}

func endpointOutbound(peer endpoint, tag, detour string) map[string]any {
	if peer.Protocol == "" {
		return vlessOutbound(peer, tag, detour)
	}
	tls := map[string]any{"serverName": peer.ServerName}
	if peer.Fingerprint != "" {
		tls["fingerprint"] = peer.Fingerprint
	}
	if peer.ALPN != nil {
		tls["alpn"] = peer.ALPN
	}
	stream := map[string]any{"network": "raw", "security": "tls", "tlsSettings": tls}
	if detour != "" {
		stream["sockopt"] = map[string]any{"dialerProxy": detour}
	}
	target := map[string]any{"address": peer.Address, "port": peer.Port}
	if peer.Protocol == "trojan" {
		target["password"] = peer.Password
		return map[string]any{"tag": tag, "protocol": "trojan", "streamSettings": stream,
			"settings": map[string]any{"servers": []any{target}}}
	}
	target["users"] = []any{map[string]any{"id": peer.ID, "security": peer.Cipher}}
	return map[string]any{"tag": tag, "protocol": "vmess", "streamSettings": stream,
		"settings": map[string]any{"vnext": []any{target}}}
}

func vlessOutbound(peer endpoint, tag, detour string) map[string]any {
	stream := map[string]any{"network": "raw", "security": "tls"}
	security := map[string]any{"serverName": peer.ServerName}
	if peer.Fingerprint != "" {
		security["fingerprint"] = peer.Fingerprint
	}
	if peer.Reality != nil {
		stream["security"] = "reality"
		security["password"], security["shortId"] = peer.Reality.PublicKey, peer.Reality.ShortID
		stream["realitySettings"] = security
	} else {
		if peer.ALPN != nil {
			security["alpn"] = peer.ALPN
		}
		stream["tlsSettings"] = security
	}
	if transport := peer.Transport; transport != nil {
		stream["network"] = transport.Kind
		switch transport.Kind {
		case "ws":
			stream["wsSettings"] = map[string]any{"path": transport.Path, "host": transport.Host}
		case "grpc":
			stream["grpcSettings"] = map[string]any{"serviceName": transport.ServiceName}
		case "xhttp":
			settings := map[string]any{"path": transport.Path, "host": transport.Host, "mode": transport.Mode}
			if transport.PaddingBytes != "" {
				settings["xPaddingBytes"] = transport.PaddingBytes
			}
			stream["xhttpSettings"] = settings
		}
	}
	if detour != "" {
		stream["sockopt"] = map[string]any{"dialerProxy": detour}
	}
	account := map[string]any{"id": peer.ID, "encryption": "none"}
	if peer.Flow != "" {
		account["flow"] = peer.Flow
	}
	return map[string]any{
		"tag": tag, "protocol": "vless",
		"settings": map[string]any{"vnext": []any{map[string]any{
			"address": peer.Address, "port": peer.Port, "users": []any{account},
		}}},
		"streamSettings": stream,
	}
}

const fakeDNSResolverTag = "mcrf-fakedns-resolver"

func fakeDNSRanges(ipv6 bool) []string {
	ranges := []string{"198.18.0.0/15"}
	if ipv6 {
		ranges = append(ranges, "2001:2::/48")
	}
	return ranges
}

func addFakeDNS(native map[string]any, plan settings, peers []string) error {
	queryTypes := "1"
	if plan.FakeIPv6 {
		queryTypes = "1,28"
	}
	ranges := fakeDNSRanges(plan.FakeIPv6)
	pools := make([]map[string]any, 0, len(ranges))
	for _, raw := range ranges {
		prefix := netip.MustParsePrefix(raw)
		for _, address := range append(peers, plan.DNS...) {
			if prefix.Contains(netip.MustParseAddr(address)) {
				return errProfile
			}
		}
		pools = append(pools, map[string]any{"ipPool": prefix.String(), "poolSize": 32768})
	}
	servers := []any{"fakedns"}
	for _, server := range plan.DNS {
		servers = append(servers, map[string]any{"address": server, "tag": fakeDNSResolverTag, "unexpectedIPs": ranges})
	}
	for _, ingress := range native["inbounds"].([]any) {
		ingress.(map[string]any)["sniffing"] = map[string]any{
			"enabled": true, "destOverride": []string{"fakedns"}, "metadataOnly": true,
		}
	}
	native["fakedns"] = pools
	native["dns"] = map[string]any{"servers": servers}
	native["outbounds"] = append(native["outbounds"].([]any), map[string]any{
		"tag": "vpn-fakedns", "protocol": "dns",
		"streamSettings": map[string]any{"sockopt": map[string]any{"dialerProxy": "proxy"}},
		"settings": map[string]any{"rules": []any{
			map[string]any{"qType": queryTypes, "action": "hijack"},
			map[string]any{"action": "direct"},
		}},
	})
	return nil
}

// Plan validates the same native configuration Start will run, then returns
// only the settings needed to build the host TUN. It opens no resources.
func Plan(profile, snapshot string) (string, error) {
	_, plan, err := prepare(profile, snapshot)
	if err != nil {
		return "", err
	}
	result := map[string]any{
		"schema": 1, "mtu": plan.MTU,
		"addresses": []string{"10.89.0.2/32", "fd00:89::2/128"},
		"routes":    []string{"0.0.0.0/0", "::/0"},
		"dns":       plan.DNS, "excludedApps": []string{},
	}
	if plan.LocalProxy != nil {
		result["localProxyPort"] = plan.LocalProxy.Port
	}
	encoded, err := json.Marshal(result)
	if err != nil {
		return "", errors.New("XRAY_TUN_PLAN_INVALID")
	}
	return string(encoded), nil
}

// Start claims a fresh worker. AndroidTun duplicates the borrowed fd during
// startup. After duplication the Go TUN owns only its private descriptor.
func Start(profile, snapshot string, borrowedTunFD int, owner SocketOwner) (*Session, error) {
	if borrowedTunFD < 3 || owner == nil {
		return nil, errors.New("XRAY_PLATFORM_REQUIRED")
	}
	config, plan, err := prepare(profile, snapshot)
	if err != nil {
		return nil, err
	}
	if !used.CompareAndSwap(false, true) {
		return nil, errors.New("XRAY_FRESH_WORKER_REQUIRED")
	}
	if awg := plan.AWGRelay; awg != nil {
		if socks.InstallMcrfAWGFlow(awg.Flow.Port, awg.Flow.Password, awg.Relay.Password) != nil {
			return nil, errors.New("XRAY_AWG_LOOPBACK_SETUP_FAILED")
		}
	}
	if internet.InstallMcrfPrimarySocketGuard(owner.ProtectAndBind) != nil ||
		os.Setenv(platform.TunFdKey, strconv.Itoa(borrowedTunFD)) != nil {
		return nil, errors.New("XRAY_PLATFORM_SETUP_FAILED")
	}
	defer os.Unsetenv(platform.TunFdKey)
	diagnostics := &diagnosticQueue{redact: plan.redact}
	err = xraylog.RegisterHandlerCreator(xraylog.LogType_Console, func(_ xraylog.LogType, _ xraylog.HandlerCreatorOptions) (clog.Handler, error) {
		return diagnostics, nil
	})
	if err != nil {
		return nil, errors.New("XRAY_DIAGNOSTICS_SETUP_FAILED")
	}
	instance, err := core.New(config)
	if err != nil {
		return nil, errors.New("XRAY_INIT_FAILED")
	}
	proxyTag := plan.proxyTag
	if proxyTag == "" {
		proxyTag = "proxy"
	}
	dohHandlerTag := plan.dohHandlerTag
	if dohHandlerTag == "" {
		dohHandlerTag = dohTag
	}
	if plan.DoHURL != "" && installDoHOnOutboundTag(instance, string(plan.DoHURL), plan.DNS[0], proxyTag, dohHandlerTag) != nil {
		_ = instance.Close()
		return nil, errors.New("XRAY_DOH_INIT_FAILED")
	}
	if instance.Start() != nil {
		_ = instance.Close()
		return nil, errors.New("XRAY_START_FAILED")
	}
	var fakeDNS xraydns.FakeDNSEngine
	if plan.FakeIP && len(plan.AddressRules) != 0 {
		var ok bool
		fakeDNS, ok = instance.GetFeature((*xraydns.FakeDNSEngine)(nil)).(xraydns.FakeDNSEngine)
		if !ok {
			_ = instance.Close()
			return nil, errors.New("XRAY_FAKEDNS_HEALTH_UNAVAILABLE")
		}
	}
	lifetime, cancel := context.WithCancel(context.Background())
	return &Session{instance: instance, diagnostics: diagnostics, lifetime: lifetime, cancel: cancel,
		exitHealthEnabled: len(plan.AddressRules) != 0, exitHealthFakeDNS: fakeDNS, exitHealthProxyTag: proxyTag}, nil
}
