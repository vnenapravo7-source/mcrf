//go:build linux || android

package wgflow

import (
	"bytes"
	"context"
	"net"
	"net/netip"
	"sync"
	"time"

	M "github.com/sagernet/sing/common/metadata"
	"github.com/sagernet/sing/protocol/socks/socks5"
	"gvisor.dev/gvisor/pkg/tcpip/adapters/gonet"
)

const udpIdle = 45 * time.Second

type udpFlow struct {
	conn *gonet.UDPConn
	done chan struct{}
}

func (a *Adapter) associateUDP(ctx context.Context, control *net.TCPConn, source netip.AddrPort) {
	peer := control.RemoteAddr().(*net.TCPAddr).AddrPort().Addr().Unmap()
	if !peer.IsLoopback() || source.Addr().Unmap() != peer || source.Port() == 0 {
		_ = reply(control, socks5.ReplyCodeNotAllowed)
		return
	}
	source = netip.AddrPortFrom(peer, source.Port())
	relay, err := net.ListenUDP("udp4", net.UDPAddrFromAddrPort(netip.AddrPortFrom(peer, 0)))
	if err != nil {
		_ = reply(control, socks5.ReplyCodeFailure)
		return
	}
	defer relay.Close()
	if socks5.WriteResponse(control, socks5.Response{ReplyCode: socks5.ReplyCodeSuccess, Bind: M.SocksaddrFromNet(relay.LocalAddr())}) != nil ||
		control.SetDeadline(time.Time{}) != nil {
		return
	}
	ctx, cancel := context.WithCancel(ctx)
	defer cancel()
	stop := context.AfterFunc(ctx, func() { _ = relay.Close(); _ = control.Close() })
	defer stop()
	controlDone := make(chan struct{})
	go func() {
		defer close(controlDone)
		var data [1]byte
		_, _ = control.Read(data[:])
		cancel()
	}()
	flows := make(map[netip.AddrPort]*udpFlow)
	var workers sync.WaitGroup
	defer func() {
		cancel()
		for _, flow := range flows {
			_ = flow.conn.Close()
		}
		_ = control.Close()
		workers.Wait()
		<-controlDone
	}()
	frame := make([]byte, 65536)
	_ = relay.SetReadDeadline(time.Now().Add(udpIdle))
	for {
		n, origin, err := relay.ReadFromUDPAddrPort(frame)
		if err != nil || ctx.Err() != nil {
			return
		}
		if netip.AddrPortFrom(origin.Addr().Unmap(), origin.Port()) != source || n < 4 || frame[0] != 0 || frame[1] != 0 || frame[2] != 0 {
			continue
		}
		reader := bytes.NewReader(frame[3:n])
		target, err := M.SocksaddrSerializer.ReadAddrPort(reader)
		if err != nil || !target.IsIP() {
			continue
		}
		address := target.AddrPort()
		for key, flow := range flows {
			select {
			case <-flow.done:
				delete(flows, key)
			default:
			}
		}
		flow := flows[address]
		if flow == nil {
			if len(flows) >= 16 {
				continue
			}
			conn, err := a.DialUDP(address)
			if err != nil {
				continue
			}
			flow = &udpFlow{conn: conn, done: make(chan struct{})}
			flows[address] = flow
			workers.Add(1)
			go func() { defer workers.Done(); flow.deliver(ctx, relay, source, target) }()
		}
		_ = flow.conn.SetReadDeadline(time.Now().Add(udpIdle))
		if _, err := flow.conn.Write(frame[n-reader.Len() : n]); err != nil {
			_ = flow.conn.Close()
		} else {
			_ = relay.SetReadDeadline(time.Now().Add(udpIdle))
		}
	}
}

func (f *udpFlow) deliver(ctx context.Context, relay *net.UDPConn, source netip.AddrPort, target M.Socksaddr) {
	defer close(f.done)
	defer f.conn.Close()
	data := make([]byte, 65536)
	var frame bytes.Buffer
	for {
		n, err := f.conn.Read(data)
		if err != nil || ctx.Err() != nil {
			return
		}
		if n > 65507-22 {
			continue
		}
		frame.Reset()
		_, _ = frame.Write([]byte{0, 0, 0})
		if M.SocksaddrSerializer.WriteAddrPort(&frame, target) != nil {
			return
		}
		_, _ = frame.Write(data[:n])
		if _, err := relay.WriteToUDPAddrPort(frame.Bytes(), source); err != nil {
			return
		}
	}
}
