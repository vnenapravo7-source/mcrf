package wgbackend

import (
	"bytes"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"errors"
	"io"
	"net"
	"net/netip"
	"strings"
	"sync"
	"time"

	M "github.com/sagernet/sing/common/metadata"
	"github.com/sagernet/sing/common/varbin"
	"github.com/sagernet/sing/protocol/socks/socks5"
	"github.com/sagernet/wireguard-go/conn"
)

var loopback4 = netip.MustParseAddr("127.0.0.1")

// ownedRelayBind has no direct network fallback. The only sockets it opens
// terminate on loopback. The upstream dispatcher owns the encrypted UDP hop.
type ownedRelayBind struct {
	mu                 sync.Mutex
	peer               netip.AddrPort
	entry              netip.AddrPort
	username, password string
	control            net.Conn
	udp                *net.UDPConn
	relay              netip.AddrPort
	reserved           [3]byte
}

var _ conn.Bind = (*ownedRelayBind)(nil)

func newOwnedRelayBind(peer, entry netip.AddrPort, username, password string) (*ownedRelayBind, error) {
	peer = canonicalEndpoint(peer)
	if !peer.Addr().IsGlobalUnicast() || peer.Addr().Zone() != "" || peer.Port() == 0 ||
		entry.Addr() != loopback4 || entry.Port() < 1024 || !relayCredential(username) || !relayCredential(password) {
		return nil, errors.New("WG_RELAY_CONFIG")
	}
	return &ownedRelayBind{peer: peer, entry: entry, username: username, password: password}, nil
}

func canonicalEndpoint(endpoint netip.AddrPort) netip.AddrPort {
	return netip.AddrPortFrom(endpoint.Addr().Unmap(), endpoint.Port())
}

func relayCredential(value string) bool {
	if len(value) < 16 || len(value) > 255 {
		return false
	}
	for _, char := range value {
		if char < '!' || char > '~' {
			return false
		}
	}
	return true
}

func (b *ownedRelayBind) Open(port uint16) ([]conn.ReceiveFunc, uint16, error) {
	b.mu.Lock()
	defer b.mu.Unlock()
	if b.udp != nil {
		return nil, 0, conn.ErrBindAlreadyOpen
	}
	const timeout = 4 * time.Second
	deadline := time.Now().Add(timeout)
	control, err := net.DialTimeout("tcp4", b.entry.String(), timeout)
	if err != nil {
		return nil, 0, errors.New("WG_RELAY_CONNECT")
	}
	udp, err := net.ListenUDP("udp4", net.UDPAddrFromAddrPort(netip.AddrPortFrom(loopback4, port)))
	if err != nil {
		_ = control.Close()
		return nil, 0, errors.New("WG_RELAY_LISTEN")
	}
	local := udp.LocalAddr().(*net.UDPAddr).AddrPort()
	relay, err := b.associate(control, local, deadline)
	if err != nil {
		_ = control.Close()
		_ = udp.Close()
		return nil, 0, err
	}
	b.control, b.udp, b.relay = control, udp, relay
	go func() {
		// Any later bytes or EOF invalidate the association. Only this Open's
		// sockets are closed, even if another Open has already replaced them.
		var discard [1]byte
		_, _ = control.Read(discard[:])
		_ = udp.Close()
		_ = control.Close()
	}()
	return []conn.ReceiveFunc{b.receiver(udp, relay)}, local.Port(), nil
}

func (b *ownedRelayBind) associate(control net.Conn, local netip.AddrPort, deadline time.Time) (netip.AddrPort, error) {
	var invalid netip.AddrPort
	if control.SetDeadline(deadline) != nil {
		return invalid, errors.New("WG_RELAY_DEADLINE")
	}
	if strings.HasPrefix(b.username, "mcrf-xray-awg-v1:") && !verifyRelayIdentity(control, b.password) {
		return invalid, errors.New("WG_RELAY_IDENTITY")
	}
	reader := varbin.StubReader(control)
	if socks5.WriteAuthRequest(control, socks5.AuthRequest{Methods: []byte{socks5.AuthTypeUsernamePassword}}) != nil {
		return invalid, errors.New("WG_RELAY_AUTH")
	}
	method, err := socks5.ReadAuthResponse(reader)
	if err != nil || method.Method != socks5.AuthTypeUsernamePassword ||
		socks5.WriteUsernamePasswordAuthRequest(control, socks5.UsernamePasswordAuthRequest{
			Username: b.username, Password: b.password,
		}) != nil {
		return invalid, errors.New("WG_RELAY_AUTH")
	}
	auth, err := socks5.ReadUsernamePasswordAuthResponse(reader)
	if err != nil || auth.Status != socks5.UsernamePasswordStatusSuccess {
		return invalid, errors.New("WG_RELAY_AUTH")
	}
	if socks5.WriteRequest(control, socks5.Request{
		Command: socks5.CommandUDPAssociate, Destination: M.Socksaddr{Addr: local.Addr(), Port: local.Port()},
	}) != nil {
		return invalid, errors.New("WG_RELAY_ASSOCIATE")
	}
	response, err := socks5.ReadResponse(reader)
	if err != nil || response.ReplyCode != socks5.ReplyCodeSuccess || !response.Bind.IsIP() || response.Bind.Port == 0 {
		return invalid, errors.New("WG_RELAY_ASSOCIATE")
	}
	address := response.Bind.Addr.Unmap()
	if address == netip.IPv4Unspecified() {
		address = loopback4
	}
	if address != loopback4 || control.SetDeadline(time.Time{}) != nil {
		return invalid, errors.New("WG_RELAY_ADDRESS")
	}
	return netip.AddrPortFrom(address, response.Bind.Port), nil
}

func verifyRelayIdentity(control net.Conn, key string) bool {
	var challenge, response [sha256.Size]byte
	if _, err := rand.Read(challenge[:]); err != nil {
		return false
	}
	if n, err := control.Write(challenge[:]); err != nil || n != len(challenge) {
		return false
	}
	if _, err := io.ReadFull(control, response[:]); err != nil {
		return false
	}
	mac := hmac.New(sha256.New, []byte(key))
	_, _ = mac.Write([]byte("mcrf owned socks proof v1"))
	_, _ = mac.Write(challenge[:])
	return hmac.Equal(response[:], mac.Sum(nil))
}

func (b *ownedRelayBind) receiver(udp *net.UDPConn, relay netip.AddrPort) conn.ReceiveFunc {
	frame := make([]byte, 65536)
	return func(packets [][]byte, sizes []int, endpoints []conn.Endpoint) (int, error) {
		for {
			n, source, err := udp.ReadFromUDPAddrPort(frame)
			if err != nil {
				return 0, err
			}
			if canonicalEndpoint(source) != relay || n < 4 || frame[0] != 0 || frame[1] != 0 || frame[2] != 0 {
				continue
			}
			reader := bytes.NewReader(frame[3:n])
			peer, err := M.SocksaddrSerializer.ReadAddrPort(reader)
			if err != nil || !peer.IsIP() || canonicalEndpoint(peer.AddrPort()) != b.peer ||
				reader.Len() == 0 || reader.Len() > len(packets[0]) {
				continue
			}
			sizes[0] = copy(packets[0], frame[n-reader.Len():n])
			endpoints[0] = &conn.StdNetEndpoint{AddrPort: b.peer}
			return 1, nil
		}
	}
}

func (b *ownedRelayBind) Close() error {
	b.mu.Lock()
	defer b.mu.Unlock()
	if b.udp != nil {
		_ = b.udp.Close()
		_ = b.control.Close()
		b.udp, b.control = nil, nil
	}
	return nil
}

func (b *ownedRelayBind) Send(bufs [][]byte, endpoint conn.Endpoint, offset int) error {
	remote, ok := endpoint.(*conn.StdNetEndpoint)
	if !ok || remote == nil || canonicalEndpoint(remote.AddrPort) != b.peer {
		return conn.ErrWrongEndpointType
	}
	b.mu.Lock()
	udp, relay, reserved := b.udp, b.relay, b.reserved
	b.mu.Unlock()
	if udp == nil {
		return net.ErrClosed
	}
	var frame bytes.Buffer
	for _, packet := range bufs {
		if offset < 0 || offset >= len(packet) || len(packet)-offset > 65507-22 {
			return errors.New("WG_RELAY_PACKET")
		}
		frame.Reset()
		_, _ = frame.Write([]byte{0, 0, 0})
		if err := M.SocksaddrSerializer.WriteAddrPort(&frame, M.Socksaddr{Addr: b.peer.Addr(), Port: b.peer.Port()}); err != nil {
			return errors.New("WG_RELAY_PACKET")
		}
		header := frame.Len()
		_, _ = frame.Write(packet[offset:])
		if reserved != [3]byte{} && frame.Len()-header >= 4 {
			copy(frame.Bytes()[header+1:header+4], reserved[:])
		}
		if _, err := udp.WriteToUDPAddrPort(frame.Bytes(), relay); err != nil {
			return err
		}
	}
	return nil
}

func (b *ownedRelayBind) ParseEndpoint(address string) (conn.Endpoint, error) {
	endpoint, err := netip.ParseAddrPort(address)
	if err != nil || canonicalEndpoint(endpoint) != b.peer {
		return nil, errors.New("WG_RELAY_PEER")
	}
	return &conn.StdNetEndpoint{AddrPort: b.peer}, nil
}

func (b *ownedRelayBind) SetMark(mark uint32) error {
	if mark != 0 {
		return errors.New("WG_RELAY_MARK")
	}
	return nil
}

func (*ownedRelayBind) BatchSize() int { return 1 }

func (b *ownedRelayBind) SetReservedForEndpoint(endpoint netip.AddrPort, reserved [3]byte) {
	if canonicalEndpoint(endpoint) == b.peer {
		b.mu.Lock()
		b.reserved = reserved
		b.mu.Unlock()
	}
}
