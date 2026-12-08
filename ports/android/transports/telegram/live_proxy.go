package proxy

import (
	"net"
	"net/netip"
	"sort"
	"sync"
)

const mcrfLiveLimit = 64

type mcrfLiveRegistry struct {
	mu      sync.Mutex
	active  map[uint64]string
	next    uint64
	omitted int
}

func (s *Server) trackMcrfLive(remote net.Addr) func() {
	if remote == nil {
		return func() {}
	}
	address, err := netip.ParseAddrPort(remote.String())
	if err != nil || address.Port() == 0 || address.Addr().Zone() != "" {
		return func() {}
	}
	mcrfLive := &s.mcrfLive
	mcrfLive.mu.Lock()
	if len(mcrfLive.active) >= mcrfLiveLimit {
		mcrfLive.omitted++
		mcrfLive.mu.Unlock()
		return func() { mcrfLive.mu.Lock(); mcrfLive.omitted--; mcrfLive.mu.Unlock() }
	}
	if mcrfLive.active == nil {
		mcrfLive.active = make(map[uint64]string)
	}
	mcrfLive.next++
	id := mcrfLive.next
	mcrfLive.active[id] = address.String()
	mcrfLive.mu.Unlock()
	return func() { mcrfLive.mu.Lock(); delete(mcrfLive.active, id); mcrfLive.mu.Unlock() }
}

func (s *Server) McrfLiveConnections() ([]string, bool) {
	mcrfLive := &s.mcrfLive
	mcrfLive.mu.Lock()
	rows := make([]string, 0, len(mcrfLive.active))
	for _, endpoint := range mcrfLive.active {
		rows = append(rows, endpoint)
	}
	truncated := mcrfLive.omitted > 0
	mcrfLive.mu.Unlock()
	sort.Strings(rows)
	return rows, truncated
}
