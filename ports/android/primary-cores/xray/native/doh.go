//go:build android

package xrayprimary

import (
	"bytes"
	"context"
	"crypto/tls"
	"encoding/binary"
	"encoding/json"
	"errors"
	"io"
	"mime"
	"net"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"

	"github.com/xtls/xray-core/common"
	"github.com/xtls/xray-core/common/buf"
	xerrors "github.com/xtls/xray-core/common/errors"
	xnet "github.com/xtls/xray-core/common/net"
	"github.com/xtls/xray-core/common/serial"
	"github.com/xtls/xray-core/common/session"
	"github.com/xtls/xray-core/core"
	"github.com/xtls/xray-core/features/outbound"
	"github.com/xtls/xray-core/transport"
)

const (
	dohTag        = "vpn-doh"
	dnsMediaType  = "application/dns-message"
	maxDNSMessage = 65535
)

// DohContract identifies the native implementation supporting encrypted wire-format DNS.
func DohContract() string { return "MCRF_XRAY_PRIMARY_DOH_WIRE_V1" }

type dohURL string

func (u *dohURL) UnmarshalJSON(input []byte) error {
	var raw string
	if json.Unmarshal(input, &raw) != nil || raw == "" {
		return errProfile
	}
	*u = dohURL(raw)
	return nil
}

func dohTarget(raw string) (*url.URL, error) {
	target, err := url.Parse(raw)
	if err != nil || len(raw) > 2048 || target.Scheme != "https" || target.User != nil ||
		target.RawQuery != "" || target.ForceQuery || strings.Contains(raw, "#") ||
		!validServerName(target.Hostname()) || target.Path == "" || target.Opaque != "" {
		return nil, errProfile
	}
	port := target.Port()
	if port != "" {
		number, err := strconv.ParseUint(port, 10, 16)
		if err != nil || number == 0 || strconv.FormatUint(number, 10) != port {
			return nil, errProfile
		}
	}
	if (target.Host != target.Hostname() && target.Host != net.JoinHostPort(target.Hostname(), port)) || strings.HasSuffix(target.Host, ":") {
		return nil, errProfile
	}
	return target, nil
}

type dohHandler struct {
	tag       string
	target    *url.URL
	client    *http.Client
	transport *http.Transport
	lifetime  context.Context
	cancel    context.CancelFunc
}

var _ outbound.Handler = (*dohHandler)(nil)

func installDoH(instance *core.Instance, raw, address string) error {
	return installDoHOnOutbound(instance, raw, address, "proxy")
}
func installDoHOnOutbound(instance *core.Instance, raw, address, proxyTag string) error {
	return installDoHOnOutboundTag(instance, raw, address, proxyTag, dohTag)
}
func installDoHOnOutboundTag(instance *core.Instance, raw, address, proxyTag, handlerTag string) error {
	target, err := dohTarget(raw)
	if err != nil {
		return err
	}
	port := target.Port()
	if port == "" {
		port = "443"
	}
	destination, err := xnet.ParseDestination("tcp:" + net.JoinHostPort(address, port))
	if err != nil {
		return err
	}
	manager, ok := instance.GetFeature(outbound.ManagerType()).(outbound.Manager)
	if !ok || manager.GetHandler(proxyTag) == nil || handlerTag == "" || manager.GetHandler(handlerTag) != nil {
		return errProfile
	}
	dial := func(ctx context.Context, network, requested string) (net.Conn, error) {
		if network != "tcp" || requested != net.JoinHostPort(target.Hostname(), port) {
			return nil, errProfile
		}
		// Dispatch mutates the last outbound and may sniff based on Content. Never pass it
		// the inbound DNS flow's shared session state or depend on the DNS interception rule.
		ctx = session.ContextWithOutbounds(ctx, nil)
		ctx = session.ContextWithInbound(ctx, nil)
		ctx = session.ContextWithContent(ctx, &session.Content{SkipDNSResolve: true})
		return core.Dial(session.SetForcedOutboundTagToContext(ctx, proxyTag), instance, destination)
	}
	handler := newDoHHandler(target, dial)
	handler.tag = handlerTag
	if err := manager.AddHandler(context.Background(), handler); err != nil {
		_ = handler.Close()
		return err
	}
	return nil
}

func newDoHHandler(target *url.URL, dial func(context.Context, string, string) (net.Conn, error)) *dohHandler {
	if dial == nil {
		dial = func(context.Context, string, string) (net.Conn, error) { return nil, errProfile }
	}
	transport := &http.Transport{
		DialContext:            dial,
		TLSClientConfig:        &tls.Config{ServerName: target.Hostname(), MinVersion: tls.VersionTLS12},
		ForceAttemptHTTP2:      true,
		TLSHandshakeTimeout:    5 * time.Second,
		IdleConnTimeout:        30 * time.Second,
		MaxConnsPerHost:        8,
		MaxIdleConnsPerHost:    2,
		MaxResponseHeaderBytes: 8192,
		DisableCompression:     true,
	}
	lifetime, cancel := context.WithCancel(context.Background())
	return &dohHandler{target: target, transport: transport, lifetime: lifetime, cancel: cancel, client: &http.Client{
		Transport: transport, Timeout: 5 * time.Second,
		CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse },
	}}
}

func (h *dohHandler) Tag() string {
	if h.tag != "" {
		return h.tag
	}
	return dohTag
}
func (*dohHandler) Start() error                         { return nil }
func (h *dohHandler) Close() error                       { h.cancel(); h.transport.CloseIdleConnections(); return nil }
func (*dohHandler) SenderSettings() *serial.TypedMessage { return nil }
func (*dohHandler) ProxySettings() *serial.TypedMessage  { return nil }

func (h *dohHandler) exchange(ctx context.Context, query []byte) ([]byte, error) {
	if len(query) < 12 || len(query) > maxDNSMessage || query[2]&0x80 != 0 {
		return nil, errProfile
	}
	ctx, cancel := context.WithCancel(ctx)
	defer cancel()
	stop := context.AfterFunc(h.lifetime, cancel)
	defer stop()
	// DNS transactions use ID zero over HTTPS. Restore the original ID at the TUN boundary.
	wire := bytes.Clone(query)
	wire[0], wire[1] = 0, 0
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, h.target.String(), bytes.NewReader(wire))
	if err != nil {
		return nil, err
	}
	req.Header.Set("Accept", dnsMediaType)
	req.Header.Set("Content-Type", dnsMediaType)
	res, err := h.client.Do(req)
	if err != nil {
		var rejected *tls.CertificateVerificationError
		if errors.As(err, &rejected) {
			xerrors.LogWarning(ctx, "XRAY_DOH_TLS_REJECTED")
		}
		return nil, err
	}
	defer res.Body.Close()
	mediaType, _, err := mime.ParseMediaType(res.Header.Get("Content-Type"))
	if res.StatusCode != http.StatusOK || err != nil || mediaType != dnsMediaType {
		return nil, errors.New("XRAY_DOH_RESPONSE_REJECTED")
	}
	response, err := io.ReadAll(io.LimitReader(res.Body, maxDNSMessage+1))
	if err != nil || len(response) < 12 || len(response) > maxDNSMessage || response[0] != 0 || response[1] != 0 || response[2]&0x80 == 0 {
		return nil, errors.New("XRAY_DOH_RESPONSE_REJECTED")
	}
	copy(response[:2], query[:2])
	return response, nil
}

func (h *dohHandler) Dispatch(ctx context.Context, link *transport.Link) {
	defer common.Close(link.Writer)
	outbounds := session.OutboundsFromContext(ctx)
	if len(outbounds) == 0 {
		common.Interrupt(link.Reader)
		return
	}
	switch outbounds[len(outbounds)-1].Target.Network {
	case xnet.Network_TCP:
		reader := &buf.BufferedReader{Reader: link.Reader}
		defer reader.Interrupt()
		var length [2]byte
		for {
			if _, err := io.ReadFull(reader, length[:]); err != nil {
				return
			}
			query := make([]byte, binary.BigEndian.Uint16(length[:]))
			if _, err := io.ReadFull(reader, query); err != nil {
				return
			}
			res, err := h.exchange(ctx, query)
			if err != nil {
				return
			}
			binary.BigEndian.PutUint16(length[:], uint16(len(res)))
			if err := link.Writer.WriteMultiBuffer(buf.MergeBytes(buf.MergeBytes(nil, length[:]), res)); err != nil {
				return
			}
		}
	case xnet.Network_UDP:
		defer common.Interrupt(link.Reader)
		for {
			packets, err := link.Reader.ReadMultiBuffer()
			writerFailed := false
			for _, packet := range packets {
				if writerFailed {
					packet.Release()
					continue
				}
				response, exchangeErr := h.exchange(ctx, packet.Bytes())
				packet.Release()
				if exchangeErr == nil && link.Writer.WriteMultiBuffer(buf.MultiBuffer{buf.FromBytes(response)}) != nil {
					writerFailed = true
				}
			}
			if err != nil || writerFailed {
				return
			}
		}
	default:
		common.Interrupt(link.Reader)
	}
}
