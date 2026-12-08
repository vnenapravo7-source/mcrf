package proxy

import (
	"net"
	"slices"
	"testing"
)

func TestMcrfLiveRegistryOwnsOnlyActiveRemoteSockets(t *testing.T) {
	server, other := &Server{}, &Server{}
	remote := &net.TCPAddr{IP: net.ParseIP("2001:db8::9"), Port: 443}
	release := server.trackMcrfLive(remote)
	if rows, truncated := server.McrfLiveConnections(); truncated || !slices.Equal(rows, []string{"[2001:db8::9]:443"}) {
		t.Fatal("snapshot differs from active remote socket")
	}
	if rows, _ := other.McrfLiveConnections(); len(rows) != 0 {
		t.Fatal("another server inherited a remote socket")
	}
	release()
	if rows, _ := server.McrfLiveConnections(); len(rows) != 0 {
		t.Fatal("retired bridge remains in the snapshot")
	}
}

func TestMcrfLiveRegistryBoundsActiveSnapshot(t *testing.T) {
	server := &Server{}
	remote := &net.TCPAddr{IP: net.ParseIP("192.0.2.9"), Port: 443}
	for i := 0; i < mcrfLiveLimit; i++ {
		defer server.trackMcrfLive(remote)()
	}
	release := server.trackMcrfLive(remote)
	if rows, truncated := server.McrfLiveConnections(); !truncated || len(rows) != mcrfLiveLimit {
		t.Fatal("snapshot exceeded its bound or omitted the truncation marker")
	}
	release()
	if _, truncated := server.McrfLiveConnections(); truncated {
		t.Fatal("truncation persisted after extra socket closed")
	}
}
