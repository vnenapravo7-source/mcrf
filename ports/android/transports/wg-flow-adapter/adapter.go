//go:build linux || android

// Package wgflow adapts an owned packet pipe to IP flows for a dispatcher.
// The WG/AWG module retains encryption and creates no separate Android TUN.
package wgflow

import (
	"context"
	"encoding/binary"
	"errors"
	"io"
	"net"
	"net/netip"
	"os"
	"sync"

	"golang.org/x/sys/unix"
	"gvisor.dev/gvisor/pkg/buffer"
	"gvisor.dev/gvisor/pkg/tcpip"
	"gvisor.dev/gvisor/pkg/tcpip/adapters/gonet"
	"gvisor.dev/gvisor/pkg/tcpip/header"
	"gvisor.dev/gvisor/pkg/tcpip/link/channel"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv4"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv6"
	"gvisor.dev/gvisor/pkg/tcpip/stack"
	"gvisor.dev/gvisor/pkg/tcpip/transport/tcp"
	"gvisor.dev/gvisor/pkg/tcpip/transport/udp"
)

const nicID = 1

type Adapter struct {
	ctx       context.Context
	cancel    context.CancelFunc
	pipe      *net.UnixConn
	link      *channel.Endpoint
	stack     *stack.Stack
	mtu       int
	addresses map[netip.Addr]struct{}
	allowed   []netip.Prefix
	families  map[bool]bool
	pumps     sync.WaitGroup
	dials     sync.WaitGroup
	servers   sync.WaitGroup
	mu        sync.Mutex
	closed    bool
	once      sync.Once
}

// Open takes ownership of a connected unixgram socket, including on failure.
// Linux SO_PEERCRED on a socketpair records the pair creator's PID and UID.
func Open(ctx context.Context, pipe *net.UnixConn, ownerPID int, addresses []netip.Addr, allowed []netip.Prefix, mtu int) (*Adapter, error) {
	if pipe == nil {
		return nil, errors.New("WG_FLOW_PIPE_REQUIRED")
	}
	var accepted bool
	defer func() {
		if !accepted {
			_ = pipe.Close()
		}
	}()
	if ctx.Err() != nil || mtu < 1280 || mtu > 9000 || len(addresses) == 0 || len(addresses) > 16 ||
		len(allowed) == 0 || len(allowed) > 8192 || !validPipe(pipe, ownerPID) {
		return nil, errors.New("WG_FLOW_INPUT")
	}
	ctx, cancel := context.WithCancel(ctx)
	a := &Adapter{ctx: ctx, cancel: cancel, pipe: pipe, mtu: mtu, addresses: make(map[netip.Addr]struct{}),
		allowed: append([]netip.Prefix(nil), allowed...), families: make(map[bool]bool)}
	for _, addr := range addresses {
		if !addr.IsGlobalUnicast() || addr.Is4In6() || addr.Zone() != "" {
			cancel()
			return nil, errors.New("WG_FLOW_ADDRESS")
		}
		a.addresses[addr] = struct{}{}
		a.families[addr.Is4()] = true
	}
	for _, prefix := range a.allowed {
		if !prefix.IsValid() || prefix.Addr().Is4In6() || prefix != prefix.Masked() {
			cancel()
			return nil, errors.New("WG_FLOW_PREFIX")
		}
	}
	a.link = channel.New(128, uint32(mtu), "")
	a.stack = stack.New(stack.Options{
		NetworkProtocols:   []stack.NetworkProtocolFactory{ipv4.NewProtocol, ipv6.NewProtocol},
		TransportProtocols: []stack.TransportProtocolFactory{tcp.NewProtocol, udp.NewProtocol},
	})
	if err := a.configure(); err != nil {
		_ = a.Close()
		return nil, err
	}
	a.pumps.Add(2)
	go a.readPipe()
	go a.writePipe()
	go func() { <-ctx.Done(); _ = a.Close() }()
	accepted = true
	return a, nil
}

func validPipe(pipe *net.UnixConn, ownerPID int) bool {
	if ownerPID <= 0 {
		return false
	}
	raw, err := pipe.SyscallConn()
	if err != nil {
		return false
	}
	valid := false
	err = raw.Control(func(fd uintptr) {
		kind, err := unix.GetsockoptInt(int(fd), unix.SOL_SOCKET, unix.SO_TYPE)
		if err != nil || kind != unix.SOCK_DGRAM {
			return
		}
		peer, err := unix.Getpeername(int(fd))
		if _, ok := peer.(*unix.SockaddrUnix); err != nil || !ok {
			return
		}
		cred, err := unix.GetsockoptUcred(int(fd), unix.SOL_SOCKET, unix.SO_PEERCRED)
		valid = err == nil && int(cred.Pid) == ownerPID && int(cred.Uid) == os.Geteuid()
	})
	return err == nil && valid
}

func (a *Adapter) configure() error {
	if a.stack.CreateNIC(nicID, a.link) != nil {
		return errors.New("WG_FLOW_INTERFACE")
	}
	for addr := range a.addresses {
		proto := ipv6.ProtocolNumber
		if addr.Is4() {
			proto = ipv4.ProtocolNumber
		}
		address := tcpip.ProtocolAddress{Protocol: proto, AddressWithPrefix: tcpip.AddrFromSlice(addr.AsSlice()).WithPrefix()}
		if a.stack.AddProtocolAddress(nicID, address, stack.AddressProperties{}) != nil {
			return errors.New("WG_FLOW_ADDRESS")
		}
	}
	if a.families[true] {
		a.stack.AddRoute(tcpip.Route{Destination: header.IPv4EmptySubnet, NIC: nicID})
	}
	if a.families[false] {
		a.stack.AddRoute(tcpip.Route{Destination: header.IPv6EmptySubnet, NIC: nicID})
	}
	return nil
}

func packetAddresses(packet []byte) (src netip.Addr, dst netip.Addr, network tcpip.NetworkProtocolNumber) {
	if len(packet) >= 20 && packet[0]>>4 == 4 && int(packet[0]&15)*4 >= 20 && int(packet[0]&15)*4 <= len(packet) &&
		int(binary.BigEndian.Uint16(packet[2:4])) == len(packet) {
		src, _ = netip.AddrFromSlice(packet[12:16])
		dst, _ = netip.AddrFromSlice(packet[16:20])
		return src, dst, ipv4.ProtocolNumber
	}
	if len(packet) >= 40 && packet[0]>>4 == 6 && 40+int(binary.BigEndian.Uint16(packet[4:6])) == len(packet) {
		src, _ = netip.AddrFromSlice(packet[8:24])
		dst, _ = netip.AddrFromSlice(packet[24:40])
		return src, dst, ipv6.ProtocolNumber
	}
	return src, dst, 0
}

func (a *Adapter) admits(addr netip.Addr) bool {
	if !addr.IsGlobalUnicast() || addr.Is4In6() || addr.Zone() != "" || !a.families[addr.Is4()] {
		return false
	}
	for _, p := range a.allowed {
		if p.Contains(addr) {
			return true
		}
	}
	return false
}

func (a *Adapter) readPipe() {
	defer a.pumps.Done()
	defer a.cancel()
	data := make([]byte, a.mtu+1)
	for {
		n, err := a.pipe.Read(data)
		if err != nil || a.ctx.Err() != nil {
			return
		}
		if n > a.mtu {
			continue
		}
		src, dst, network := packetAddresses(data[:n])
		if _, local := a.addresses[dst]; !local || !a.admits(src) {
			continue
		}
		packet := stack.NewPacketBuffer(stack.PacketBufferOptions{Payload: buffer.MakeWithData(data[:n])})
		a.link.InjectInbound(network, packet)
		packet.DecRef()
	}
}

func (a *Adapter) writePipe() {
	defer a.pumps.Done()
	defer a.cancel()
	for pkt := a.link.ReadContext(a.ctx); pkt != nil; pkt = a.link.ReadContext(a.ctx) {
		view := pkt.ToView()
		pkt.DecRef()
		data := view.AsSlice()
		src, dst, _ := packetAddresses(data)
		_, local := a.addresses[src]
		var err error
		if local && a.admits(dst) && len(data) <= a.mtu {
			var written int
			written, err = a.pipe.Write(data)
			if err == nil && written != len(data) {
				err = io.ErrShortWrite
			}
		}
		view.Release()
		if err != nil {
			return
		}
	}
}

func (a *Adapter) endpoint(peer netip.AddrPort) (tcpip.FullAddress, tcpip.NetworkProtocolNumber, error) {
	if _, local := a.addresses[peer.Addr()]; local || peer.Port() == 0 || !a.admits(peer.Addr()) {
		return tcpip.FullAddress{}, 0, errors.New("WG_FLOW_DESTINATION")
	}
	proto := ipv6.ProtocolNumber
	if peer.Addr().Is4() {
		proto = ipv4.ProtocolNumber
	}
	return tcpip.FullAddress{NIC: nicID, Addr: tcpip.AddrFromSlice(peer.Addr().AsSlice()), Port: peer.Port()}, proto, nil
}

func (a *Adapter) beginDial() bool {
	a.mu.Lock()
	defer a.mu.Unlock()
	if a.closed || a.ctx.Err() != nil {
		return false
	}
	a.dials.Add(1)
	return true
}

func (a *Adapter) DialTCP(ctx context.Context, peer netip.AddrPort) (*gonet.TCPConn, error) {
	address, protocol, err := a.endpoint(peer)
	if err != nil {
		return nil, err
	}
	if !a.beginDial() {
		return nil, net.ErrClosed
	}
	defer a.dials.Done()
	ctx, cancel := context.WithCancel(ctx)
	stop := context.AfterFunc(a.ctx, cancel)
	defer stop()
	defer cancel()
	return gonet.DialContextTCP(ctx, a.stack, address, protocol)
}

func (a *Adapter) DialUDP(peer netip.AddrPort) (*gonet.UDPConn, error) {
	address, protocol, err := a.endpoint(peer)
	if err != nil {
		return nil, err
	}
	if !a.beginDial() {
		return nil, net.ErrClosed
	}
	defer a.dials.Done()
	return gonet.DialUDP(a.stack, nil, &address, protocol)
}

func (a *Adapter) Close() error {
	a.once.Do(func() {
		a.mu.Lock()
		a.closed = true
		a.cancel()
		a.mu.Unlock()
		_ = a.pipe.Close()
		a.pumps.Wait()
		a.dials.Wait()
		a.servers.Wait()
		a.link.Close()
		a.stack.Close()
		a.stack.Wait()
	})
	return nil
}

func (a *Adapter) Done() <-chan struct{} { return a.ctx.Done() }
