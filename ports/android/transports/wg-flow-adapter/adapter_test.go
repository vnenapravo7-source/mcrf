//go:build linux || android

package wgflow

import (
	"bytes"
	"context"
	"io"
	"net"
	"net/netip"
	"os"
	"testing"
	"time"

	M "github.com/sagernet/sing/common/metadata"
	"github.com/sagernet/sing/common/varbin"
	"github.com/sagernet/sing/protocol/socks"
	"github.com/sagernet/sing/protocol/socks/socks5"
	"golang.org/x/sys/unix"
	"gvisor.dev/gvisor/pkg/tcpip/adapters/gonet"
)

func testPair(t *testing.T) (*net.UnixConn, *net.UnixConn) {
	t.Helper()
	fds, err := unix.Socketpair(unix.AF_UNIX, unix.SOCK_DGRAM|unix.SOCK_CLOEXEC|unix.SOCK_NONBLOCK, 0)
	if err != nil {
		t.Fatal(err)
	}
	open := func(fd int) *net.UnixConn {
		file := os.NewFile(uintptr(fd), "wgflow-fixture")
		defer file.Close()
		conn, err := net.FileConn(file)
		if err != nil {
			t.Fatal(err)
		}
		return conn.(*net.UnixConn)
	}
	left, right := open(fds[0]), open(fds[1])
	t.Cleanup(func() { _ = right.Close(); _ = left.Close() })
	return left, right
}

func testAdapter(t *testing.T, pipe *net.UnixConn, address, peer string) *Adapter {
	t.Helper()
	a, err := Open(context.Background(), pipe, os.Getpid(), []netip.Addr{netip.MustParseAddr(address)}, []netip.Prefix{netip.MustParsePrefix(peer)}, 1280)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = a.Close() })
	return a
}

func TestOwnedPacketAdapterSOCKSTCP(t *testing.T) {
	leftPipe, rightPipe := testPair(t)
	left := testAdapter(t, leftPipe, "10.77.0.1", "10.77.0.2/32")
	right := testAdapter(t, rightPipe, "10.77.0.2", "10.77.0.1/32")
	target := netip.MustParseAddrPort("10.77.0.2:8123")
	addr, proto, _ := left.endpoint(target)
	service, err := gonet.ListenTCP(right.stack, addr, proto)
	if err != nil {
		t.Fatal(err)
	}
	defer service.Close()
	serviceErr := make(chan error, 1)
	go func() {
		conn, err := service.Accept()
		if err != nil {
			serviceErr <- err
			return
		}
		defer conn.Close()
		_ = conn.SetDeadline(time.Now().Add(5 * time.Second))
		data := make([]byte, 4)
		if _, err := io.ReadFull(conn, data); err != nil {
			serviceErr <- err
			return
		}
		_, err = conn.Write(data)
		serviceErr <- err
	}()
	const user, password = "owned-fixture-user", "owned-fixture-password"
	listener, err := left.ListenSOCKSTCP(user, password)
	if err != nil {
		t.Fatal(err)
	}
	dial := func() net.Conn {
		conn, err := net.DialTimeout("tcp4", listener.Addr().String(), time.Second)
		if err != nil {
			t.Fatal(err)
		}
		if err := conn.SetDeadline(time.Now().Add(5 * time.Second)); err != nil {
			t.Fatal(err)
		}
		return conn
	}
	unauthenticated := dial()
	if err := socks5.WriteAuthRequest(unauthenticated, socks5.AuthRequest{Methods: []byte{socks5.AuthTypeNotRequired}}); err != nil {
		t.Fatal(err)
	}
	method, err := socks5.ReadAuthResponse(varbin.StubReader(unauthenticated))
	_ = unauthenticated.Close()
	if err != nil || method.Method != socks5.AuthTypeNoAcceptedMethods {
		t.Fatal("adapter accepted an unauthenticated connection")
	}
	for _, unavailable := range []M.Socksaddr{{Fqdn: "external.example.test", Port: 80}, {Addr: netip.MustParseAddr("192.0.2.12"), Port: 443}} {
		conn := dial()
		_, err := socks.ClientHandshake5(conn, socks5.CommandConnect, unavailable, user, password)
		_ = conn.Close()
		if err == nil {
			t.Fatal("adapter accepted a DNS name or a destination outside AllowedIPs")
		}
	}
	client := dial()
	defer client.Close()
	if _, err := socks.ClientHandshake5(client, socks5.CommandConnect, M.Socksaddr{Addr: target.Addr(), Port: target.Port()}, user, password); err != nil {
		t.Fatal(err)
	}
	if _, err := io.WriteString(client, "mcrf"); err != nil {
		t.Fatal(err)
	}
	reply := make([]byte, 4)
	if _, err := io.ReadFull(client, reply); err != nil || string(reply) != "mcrf" {
		t.Fatalf("owned packet TCP round trip: %q, %v", reply, err)
	}
	if err := <-serviceErr; err != nil {
		t.Fatal(err)
	}
}

func TestOwnedPacketAdapterIPv6UDPAndStop(t *testing.T) {
	leftPipe, rightPipe := testPair(t)
	left := testAdapter(t, leftPipe, "fd77::1", "fd77::2/128")
	right := testAdapter(t, rightPipe, "fd77::2", "fd77::1/128")
	target := netip.MustParseAddrPort("[fd77::2]:8124")
	addr, proto, _ := left.endpoint(target)
	peer, err := gonet.DialUDP(right.stack, &addr, nil, proto)
	if err != nil {
		t.Fatal(err)
	}
	defer peer.Close()
	client, err := left.DialUDP(target)
	if err != nil {
		t.Fatal(err)
	}
	defer client.Close()
	deadline := time.Now().Add(3 * time.Second)
	_ = client.SetDeadline(deadline)
	_ = peer.SetDeadline(deadline)
	if _, err := client.Write([]byte("packet")); err != nil {
		t.Fatal(err)
	}
	frame := make([]byte, 64)
	n, source, err := peer.ReadFrom(frame)
	if err != nil || string(frame[:n]) != "packet" {
		t.Fatalf("IPv6 UDP failed: %v", err)
	}
	if _, err := peer.WriteTo(frame[:n], source); err != nil {
		t.Fatal(err)
	}
	n, err = client.Read(frame)
	if err != nil || string(frame[:n]) != "packet" {
		t.Fatalf("IPv6 UDP reply failed: %v", err)
	}
	closed := make(chan struct{})
	go func() { _ = left.Close(); close(closed) }()
	select {
	case <-closed:
	case <-time.After(2 * time.Second):
		t.Fatal("adapter teardown did not retire both packet pumps")
	}
	if _, err := left.DialUDP(target); err == nil {
		t.Fatal("retired adapter admitted a new flow")
	}
}

func TestPacketAdapterRejectsForeignPipeOwner(t *testing.T) {
	left, _ := testPair(t)
	if _, err := Open(context.Background(), left, os.Getpid()+1,
		[]netip.Addr{netip.MustParseAddr("10.77.0.1")}, []netip.Prefix{netip.MustParsePrefix("0.0.0.0/0")}, 1280); err == nil {
		t.Fatal("foreign packet pipe owner was admitted")
	}
}

func TestOwnedPacketAdapterSOCKSUDPRequiresTheExactControlOwnerPort(t *testing.T) {
	leftPipe, rightPipe := testPair(t)
	left := testAdapter(t, leftPipe, "10.77.0.1", "10.77.0.2/32")
	right := testAdapter(t, rightPipe, "10.77.0.2", "10.77.0.1/32")
	target := netip.MustParseAddrPort("10.77.0.2:8125")
	addr, proto, _ := left.endpoint(target)
	peer, err := gonet.DialUDP(right.stack, &addr, nil, proto)
	if err != nil {
		t.Fatal(err)
	}
	defer peer.Close()
	const user, password = "owned-fixture-user", "owned-fixture-password"
	listener, err := left.ListenSOCKS(user, password)
	if err != nil {
		t.Fatal(err)
	}
	control, err := net.DialTimeout("tcp4", listener.Addr().String(), time.Second)
	if err != nil {
		t.Fatal(err)
	}
	defer control.Close()
	local, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if err != nil {
		t.Fatal(err)
	}
	defer local.Close()
	stranger, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if err != nil {
		t.Fatal(err)
	}
	defer stranger.Close()
	deadline := time.Now().Add(4 * time.Second)
	_ = control.SetDeadline(deadline)
	_ = local.SetDeadline(deadline)
	_ = peer.SetDeadline(deadline)
	reader := varbin.StubReader(control)
	if err := socks5.WriteAuthRequest(control, socks5.AuthRequest{Methods: []byte{socks5.AuthTypeUsernamePassword}}); err != nil {
		t.Fatal(err)
	}
	if method, err := socks5.ReadAuthResponse(reader); err != nil || method.Method != socks5.AuthTypeUsernamePassword {
		t.Fatal("no password handshake")
	}
	if err := socks5.WriteUsernamePasswordAuthRequest(control, socks5.UsernamePasswordAuthRequest{Username: user, Password: password}); err != nil {
		t.Fatal(err)
	}
	if ok, err := socks5.ReadUsernamePasswordAuthResponse(reader); err != nil || ok.Status != socks5.UsernamePasswordStatusSuccess {
		t.Fatal("private authentication failed")
	}
	if err := socks5.WriteRequest(control, socks5.Request{Command: socks5.CommandUDPAssociate, Destination: M.SocksaddrFromNet(local.LocalAddr())}); err != nil {
		t.Fatal(err)
	}
	reply, err := socks5.ReadResponse(reader)
	if err != nil || reply.ReplyCode != socks5.ReplyCodeSuccess || !reply.Bind.Addr.IsLoopback() {
		t.Fatal("private association failed")
	}
	var frame bytes.Buffer
	frame.Write([]byte{0, 0, 0})
	if err := M.SocksaddrSerializer.WriteAddrPort(&frame, M.Socksaddr{Addr: target.Addr(), Port: target.Port()}); err != nil {
		t.Fatal(err)
	}
	header := append([]byte(nil), frame.Bytes()...)
	if _, err := stranger.WriteToUDP(append(append([]byte(nil), header...), []byte("unowned")...), reply.Bind.UDPAddr()); err != nil {
		t.Fatal(err)
	}
	frame.WriteString("owned")
	if _, err := local.WriteToUDP(frame.Bytes(), reply.Bind.UDPAddr()); err != nil {
		t.Fatal(err)
	}
	data := make([]byte, 128)
	n, source, err := peer.ReadFrom(data)
	if err != nil || string(data[:n]) != "owned" {
		t.Fatalf("UDP relay accepted wrong socket or failed to pass owned packet: %v", err)
	}
	if _, err := peer.WriteTo([]byte("reply"), source); err != nil {
		t.Fatal(err)
	}
	n, origin, err := local.ReadFromUDPAddrPort(data)
	if err != nil || origin != reply.Bind.AddrPort() || !bytes.Equal(data[:n], append(header, []byte("reply")...)) {
		t.Fatalf("UDP reply did not come from the owned relay: %v", err)
	}
}
