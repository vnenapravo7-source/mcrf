//go:build android

package xrayprimary

import (
	"context"
	"net"
	"net/http"
	"net/netip"
	"strings"
	"time"

	xnet "github.com/xtls/xray-core/common/net"
	"github.com/xtls/xray-core/common/session"
	"github.com/xtls/xray-core/core"
)

func controlExitSite(site int) (rawURL, host string, status int) {
	switch site {
	case 1:
		return "https://www.gstatic.com/generate_204", "www.gstatic.com", http.StatusNoContent
	case 2:
		return "https://cp.cloudflare.com/generate_204", "cp.cloudflare.com", http.StatusNoContent
	default:
		return "", "", 0
	}
}

// ExitHealth measures the selected outbound independently of TUN routing rules.
// The host supplies a numeric address from the owned VPN's resolver.
func (s *Session) ExitHealth(site int, address string, timeoutMs int) int64 {
	rawURL, host, status := controlExitSite(site)
	peer, err := netip.ParseAddr(address)
	if !s.exitHealthEnabled || rawURL == "" || err != nil || !numericUnicast(address) || peer.IsPrivate() || timeoutMs < 1 || timeoutMs > 10000 {
		return -1
	}
	destination, err := xnet.ParseDestination("tcp:" + net.JoinHostPort(address, "443"))
	if err != nil {
		return -1
	}
	if s.exitHealthFakeDNS != nil {
		original := s.exitHealthFakeDNS.GetDomainFromFakeDNS(destination.Address)
		if !strings.EqualFold(original, host) {
			return -1
		}
		destination.Address = xnet.DomainAddress(host)
	}
	ctx, cancel := context.WithTimeout(s.lifetime, time.Duration(timeoutMs)*time.Millisecond)
	defer cancel()
	transport := &http.Transport{
		DisableKeepAlives:      true,
		MaxResponseHeaderBytes: 16 * 1024,
		DialContext: func(ctx context.Context, network, requested string) (net.Conn, error) {
			if network != "tcp" || requested != net.JoinHostPort(host, "443") {
				return nil, errProfile
			}
			ctx = session.ContextWithContent(ctx, &session.Content{SkipDNSResolve: true})
			tag := s.exitHealthProxyTag
			if tag == "" {
				tag = "proxy"
			}
			return core.Dial(session.SetForcedOutboundTagToContext(ctx, tag), s.instance, destination)
		},
	}
	defer transport.CloseIdleConnections()
	client := &http.Client{Transport: transport, CheckRedirect: func(*http.Request, []*http.Request) error {
		return http.ErrUseLastResponse
	}}
	request, err := http.NewRequestWithContext(ctx, http.MethodGet, rawURL, nil)
	if err != nil {
		return -1
	}
	start := time.Now()
	reply, err := client.Do(request)
	if err != nil {
		return -1
	}
	defer reply.Body.Close()
	if reply.StatusCode != status || ctx.Err() != nil {
		return -1
	}
	return time.Since(start).Milliseconds()
}
