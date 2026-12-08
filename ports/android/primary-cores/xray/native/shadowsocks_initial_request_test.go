//go:build android

package xrayprimary

import (
	"context"
	"io"
	stdnet "net"
	"testing"
	"time"

	apppolicy "github.com/xtls/xray-core/app/policy"
	"github.com/xtls/xray-core/common/buf"
	"github.com/xtls/xray-core/common/net"
	"github.com/xtls/xray-core/common/protocol"
	"github.com/xtls/xray-core/common/serial"
	"github.com/xtls/xray-core/common/session"
	"github.com/xtls/xray-core/core"
	"github.com/xtls/xray-core/proxy/shadowsocks"
	"github.com/xtls/xray-core/transport"
	"github.com/xtls/xray-core/transport/internet/stat"
	"github.com/xtls/xray-core/transport/pipe"
)

type initialSSConnection struct {
	stdnet.Conn
	first chan int
}

func (c *initialSSConnection) Write(p []byte) (int, error) {
	select {
	case c.first <- len(p):
	default:
	}
	return c.Conn.Write(p)
}

type initialSSDialer struct{ connection stat.Connection }

func (d initialSSDialer) Dial(context.Context, net.Destination) (stat.Connection, error) {
	return d.connection, nil
}
func (initialSSDialer) DestIpAddress() net.IP                                 { return stdnet.IPv4(127, 0, 0, 1) }
func (initialSSDialer) SetOutboundGateway(context.Context, *session.Outbound) {}

// Exercise the real SS outbound with application data already queued. Its first
// socket write must contain the authenticated destination header on its own.
func TestShadowsocksInitialHeaderPrecedesQueuedApplicationData(t *testing.T) {
	instance, err := core.New(&core.Config{App: []*serial.TypedMessage{serial.ToTypedMessage(&apppolicy.Config{})}})
	if err != nil {
		t.Fatal(err)
	}
	defer instance.Close()
	object, err := core.CreateObject(instance, &shadowsocks.ClientConfig{Server: &protocol.ServerEndpoint{
		Address: net.NewIPOrDomain(net.ParseAddress("127.0.0.1")), Port: 443,
		User: &protocol.User{Account: serial.ToTypedMessage(&shadowsocks.Account{CipherType: shadowsocks.CipherType_CHACHA20_POLY1305, Password: "owned-header-regression"})},
	}})
	if err != nil {
		t.Fatal(err)
	}
	client := object.(*shadowsocks.Client)
	local, remote := stdnet.Pipe()
	defer remote.Close()
	defer local.Close()
	go io.Copy(io.Discard, remote)
	first := make(chan int, 1)
	reader, writer := pipe.New(pipe.WithSizeLimit(4096))
	if err := writer.WriteMultiBuffer(buf.MultiBuffer{buf.FromBytes(make([]byte, 1024))}); err != nil {
		t.Fatal(err)
	}
	writer.Close()
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	ctx = session.ContextWithOutbounds(ctx, []*session.Outbound{{Target: net.TCPDestination(net.ParseAddress("192.0.2.1"), 443)}})
	done := make(chan error, 1)
	go func() {
		done <- client.Process(ctx, &transport.Link{Reader: reader, Writer: buf.NewWriter(io.Discard)}, initialSSDialer{&initialSSConnection{local, first}})
	}()
	select {
	case size := <-first:
		// chacha20-poly1305: 32-byte salt + 18-byte encrypted length +
		// 7-byte IPv4 destination header + 16-byte authentication tag.
		if size != 73 {
			t.Errorf("first SS socket write coalesced queued application data: bytes=%d, want 73", size)
		}
	case <-time.After(3 * time.Second):
		t.Error("SS destination header was not sent")
	}
	cancel()
	local.Close()
	select {
	case <-done:
	case <-time.After(3 * time.Second):
		t.Error("SS outbound did not retire")
	}
}
