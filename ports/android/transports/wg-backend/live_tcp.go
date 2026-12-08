package wgbackend

import (
	"sort"
	"strings"
	"sync"
	"time"

	"github.com/sagernet/wireguard-go/tun"
)

const (
	liveTCPMax  = 1024
	liveTCPRows = 64
	liveTCPIdle = 2 * time.Minute
)

type liveTCPFlow struct {
	last        time.Time
	synAck      bool
	established bool
}

// Only successful return traffic plus the client's ACK confirms the handshake.
// The passive observer cannot see a socket that closed without a FIN or RST.
type liveTCP struct {
	mu            sync.Mutex
	flows         map[ownerFlow]liveTCPFlow
	overflowUntil time.Time
	lastPrune     time.Time
	events        NativeEvents
}

func (l *liveTCP) observe(packet []byte, inbound bool, now time.Time) {
	tuple, flags, ok := ownerTuple(packet)
	if !ok || tuple.protocol != 6 {
		return
	}
	if inbound {
		tuple.source, tuple.destination = tuple.destination, tuple.source
	}
	l.mu.Lock()
	confirmed := false
	defer func() {
		l.mu.Unlock()
		if confirmed && l.events != nil {
			l.events.TcpEstablished(tuple.source.Addr().String(), int32(tuple.source.Port()),
				tuple.destination.Addr().String(), int32(tuple.destination.Port()))
		}
	}()
	flow, found := l.flows[tuple]
	if found && !now.Before(flow.last.Add(liveTCPIdle)) {
		delete(l.flows, tuple)
		found = false
	}
	const fin, syn, rst, ack = 1, 2, 4, 16
	switch {
	case flags&(fin|rst) != 0:
		delete(l.flows, tuple)
	case !inbound && flags&(syn|ack) == syn:
		if !found && len(l.flows) >= liveTCPMax {
			if now.Sub(l.lastPrune) >= time.Second {
				l.prune(now)
			}
			if len(l.flows) >= liveTCPMax {
				l.overflowUntil = now.Add(liveTCPIdle)
				return
			}
		}
		l.flows[tuple] = liveTCPFlow{last: now}
	case found && inbound && flags&(syn|ack) == syn|ack:
		flow.synAck = true
		flow.last = now
		l.flows[tuple] = flow
	case found && flow.synAck && flags&syn == 0 && flags&ack != 0:
		if !inbound {
			confirmed = !flow.established
			flow.established = true
		}
		flow.last = now
		l.flows[tuple] = flow
	}
}

func (l *liveTCP) prune(now time.Time) {
	l.lastPrune = now
	for tuple, flow := range l.flows {
		if !now.Before(flow.last.Add(liveTCPIdle)) {
			delete(l.flows, tuple)
		}
	}
}

func (l *liveTCP) snapshot(now time.Time) string {
	l.mu.Lock()
	l.prune(now)
	rows := make([]string, 0, len(l.flows))
	for tuple, flow := range l.flows {
		if flow.established {
			rows = append(rows, "tcp\t"+tuple.destination.String()+"\t-\t-")
		}
	}
	truncated := len(rows) > liveTCPRows || now.Before(l.overflowUntil)
	l.mu.Unlock()
	sort.Strings(rows)
	if len(rows) > liveTCPRows {
		rows = rows[:liveTCPRows]
	}
	state := "complete"
	if truncated {
		state = "truncated"
	}
	return strings.Join(append([]string{state}, rows...), "\n")
}

type liveTCPTun struct {
	tun.Device
	live *liveTCP
}

func (t *liveTCPTun) Read(bufs [][]byte, sizes []int, offset int) (int, error) {
	count, err := t.Device.Read(bufs, sizes, offset)
	for i := 0; i < count; i++ {
		t.live.observe(bufs[i][offset:offset+sizes[i]], false, time.Now())
	}
	return count, err
}

func (t *liveTCPTun) Write(bufs [][]byte, offset int) (int, error) {
	// This side receives already authenticated packets from the peer. Remember
	// SYN-ACK before exposing it to the kernel, which can return a client ACK
	// immediately on another goroutine.
	for _, packet := range bufs {
		if offset >= 0 && offset < len(packet) {
			t.live.observe(packet[offset:], true, time.Now())
		}
	}
	return t.Device.Write(bufs, offset)
}
