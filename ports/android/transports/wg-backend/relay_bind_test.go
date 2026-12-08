package wgbackend

import (
	"bytes"
	"errors"
	"fmt"
	"io"
	"net"
	"net/netip"
	"testing"
	"time"

	M "github.com/sagernet/sing/common/metadata"
	"github.com/sagernet/sing/common/varbin"
	"github.com/sagernet/sing/protocol/socks/socks5"
	"github.com/sagernet/wireguard-go/conn"
)

const testRelayUser = "owned-fixture-user"
const testRelayPassword = "owned-fixture-password"

func TestOwnedRelayBindVerifiesXrayBeforeSendingCredentials(t *testing.T) {
	client, impersonator := net.Pipe()
	defer client.Close()
	defer impersonator.Close()
	if err := impersonator.SetDeadline(time.Now().Add(time.Second)); err != nil {
		t.Fatal(err)
	}
	exchanged := make(chan error, 1)
	go func() {
		var challenge [32]byte
		if _, err := io.ReadFull(impersonator, challenge[:]); err != nil {
			exchanged <- err
			return
		}
		_, err := impersonator.Write(make([]byte, len(challenge)))
		exchanged <- err
	}()
	bind := &ownedRelayBind{username: "mcrf-xray-awg-v1:" + testRelayUser, password: testRelayPassword}
	relay, err := bind.associate(client, netip.MustParseAddrPort("127.0.0.1:28488"), time.Now().Add(time.Second))
	if exchangeErr := <-exchanged; exchangeErr != nil {
		t.Fatal(exchangeErr)
	}
	if err == nil || err.Error() != "WG_RELAY_IDENTITY" || relay.IsValid() {
		t.Fatalf("unproven relay was admitted: %v", err)
	}
}

func openTestRelay(t *testing.T) (*net.TCPListener, *net.UDPConn) {
	t.Helper()
	control, err := net.ListenTCP("tcp4", &net.TCPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = control.Close() })
	udp, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = udp.Close() })
	deadline := time.Now().Add(6 * time.Second)
	_ = control.SetDeadline(deadline)
	_ = udp.SetDeadline(deadline)
	return control, udp
}

func testRelayAssociate(control net.Conn, bind M.Socksaddr) (netip.AddrPort, error) {
	reader := varbin.StubReader(control)
	methods, err := socks5.ReadAuthRequest(reader)
	if err != nil || !bytes.Equal(methods.Methods, []byte{socks5.AuthTypeUsernamePassword}) {
		return netip.AddrPort{}, errors.New("expected password-only handshake")
	}
	if err := socks5.WriteAuthResponse(control, socks5.AuthResponse{Method: socks5.AuthTypeUsernamePassword}); err != nil {
		return netip.AddrPort{}, err
	}
	credentials, err := socks5.ReadUsernamePasswordAuthRequest(reader)
	if err != nil || credentials.Username != testRelayUser || credentials.Password != testRelayPassword {
		return netip.AddrPort{}, errors.New("fixture authentication failed")
	}
	if err := socks5.WriteUsernamePasswordAuthResponse(control, socks5.UsernamePasswordAuthResponse{Status: socks5.UsernamePasswordStatusSuccess}); err != nil {
		return netip.AddrPort{}, err
	}
	request, err := socks5.ReadRequest(reader)
	if err != nil || request.Command != socks5.CommandUDPAssociate || request.Destination.Addr != loopback4 || request.Destination.Port == 0 {
		return netip.AddrPort{}, errors.New("association did not pin the source socket")
	}
	return request.Destination.AddrPort(), socks5.WriteResponse(control, socks5.Response{ReplyCode: socks5.ReplyCodeSuccess, Bind: bind})
}

func testRelayDatagram(endpoint netip.AddrPort, payload []byte) []byte {
	var frame bytes.Buffer
	_, _ = frame.Write([]byte{0, 0, 0})
	if err := M.SocksaddrSerializer.WriteAddrPort(&frame, M.Socksaddr{Addr: endpoint.Addr(), Port: endpoint.Port()}); err != nil {
		panic(err)
	}
	_, _ = frame.Write(payload)
	return frame.Bytes()
}

func TestOwnedRelayBindPinsTheControlSourceAndRemotePeer(t *testing.T) {
	listener, udp := openTestRelay(t)
	peer := netip.MustParseAddrPort("[2001:db8::44]:51820")
	unexpected := netip.MustParseAddrPort("198.51.100.45:51820")
	bind, err := newOwnedRelayBind(peer, listener.Addr().(*net.TCPAddr).AddrPort(), testRelayUser, testRelayPassword)
	if err != nil {
		t.Fatal(err)
	}
	defer bind.Close()
	server := make(chan error, 1)
	releaseControl := make(chan struct{})
	defer close(releaseControl)
	go func() {
		control, err := listener.AcceptTCP()
		if err != nil {
			server <- err
			return
		}
		defer control.Close()
		_ = control.SetDeadline(time.Now().Add(5 * time.Second))
		source, err := testRelayAssociate(control, M.SocksaddrFromNet(udp.LocalAddr()))
		if err != nil {
			server <- err
			return
		}
		frame := make([]byte, 1500)
		n, actualSource, err := udp.ReadFromUDPAddrPort(frame)
		want := testRelayDatagram(peer, []byte{0x31, 0x52, 0x73, 0x94, 0x12})
		if err != nil || actualSource != source || !bytes.Equal(frame[:n], want) {
			server <- fmt.Errorf("relay datagram or full AWG header changed: %v", err)
			return
		}
		rogue, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
		if err != nil {
			server <- err
			return
		}
		defer rogue.Close()
		_, _ = rogue.WriteToUDPAddrPort(testRelayDatagram(peer, []byte("wrong source")), source)
		_, _ = udp.WriteToUDPAddrPort(testRelayDatagram(unexpected, []byte("wrong peer")), source)
		fragment := testRelayDatagram(peer, []byte("fragment"))
		fragment[2] = 1
		_, _ = udp.WriteToUDPAddrPort(fragment, source)
		_, err = udp.WriteToUDPAddrPort(testRelayDatagram(peer, []byte("owned reply")), source)
		server <- err
		<-releaseControl
	}()
	readers, port, err := bind.Open(0)
	if err != nil || port == 0 || len(readers) != 1 {
		t.Fatalf("bind not open: %v", err)
	}
	_ = bind.udp.SetReadDeadline(time.Now().Add(5 * time.Second))
	endpoint, err := bind.ParseEndpoint(peer.String())
	if err != nil {
		t.Fatal(err)
	}
	if err := bind.Send([][]byte{{0xff, 0x31, 0x52, 0x73, 0x94, 0x12}}, endpoint, 1); err != nil {
		t.Fatal(err)
	}
	if err := bind.Send([][]byte{{1}}, &conn.StdNetEndpoint{AddrPort: unexpected}, 0); !errors.Is(err, conn.ErrWrongEndpointType) {
		t.Fatal("an unselected target escaped the relay bind")
	}
	if err := <-server; err != nil {
		t.Fatal(err)
	}
	packets := [][]byte{make([]byte, 1500)}
	sizes := make([]int, 1)
	endpoints := make([]conn.Endpoint, 1)
	n, err := readers[0](packets, sizes, endpoints)
	if err != nil || n != 1 || string(packets[0][:sizes[0]]) != "owned reply" || endpoints[0].DstToString() != peer.String() {
		t.Fatalf("receive did not enforce the relay and peer: %v", err)
	}
	_ = bind.Close()
	if _, err := readers[0](packets, sizes, endpoints); !errors.Is(err, net.ErrClosed) {
		t.Fatalf("closed epoch still receives: %v", err)
	}
}

func TestOwnedRelayBindRejectsAuthenticationDowngradeAndForeignRelay(t *testing.T) {
	for _, downgrade := range []bool{true, false} {
		listener, _ := openTestRelay(t)
		go func() {
			control, err := listener.AcceptTCP()
			if err != nil {
				return
			}
			defer control.Close()
			_ = control.SetDeadline(time.Now().Add(5 * time.Second))
			if downgrade {
				_, _ = socks5.ReadAuthRequest(varbin.StubReader(control))
				_ = socks5.WriteAuthResponse(control, socks5.AuthResponse{Method: socks5.AuthTypeNotRequired})
				return
			}
			_, _ = testRelayAssociate(control, M.Socksaddr{Addr: netip.MustParseAddr("192.0.2.12"), Port: 55555})
		}()
		peer := netip.MustParseAddrPort("198.51.100.44:51820")
		bind, err := newOwnedRelayBind(peer, listener.Addr().(*net.TCPAddr).AddrPort(), testRelayUser, testRelayPassword)
		if err != nil {
			t.Fatal(err)
		}
		if _, _, err := bind.Open(0); err == nil {
			_ = bind.Close()
			t.Fatal("relay accepted a downgraded or redirected association")
		}
		endpoint, _ := bind.ParseEndpoint(peer.String())
		if err := bind.Send([][]byte{{1}}, endpoint, 0); !errors.Is(err, net.ErrClosed) {
			t.Fatalf("relay fell back after a failed association: %v", err)
		}
	}
}
