package wgbackend

import (
	"encoding/binary"
	"slices"
	"strings"
	"testing"
	"time"
)

type capturedEvents struct {
	codes []string
	flows []string
}

func (c *capturedEvents) Record(code string) { c.codes = append(c.codes, code) }

func (c *capturedEvents) TcpEstablished(source string, _ int32, destination string, _ int32) {
	c.flows = append(c.flows, source+">"+destination)
}

func liveTestPacket(flags byte, incoming bool, sourcePort uint16) []byte {
	packet := ownerTestPacket(6, flags)
	binary.BigEndian.PutUint16(packet[20:22], sourcePort)
	if incoming {
		a := [4]byte(packet[12:16])
		copy(packet[12:16], packet[16:20])
		copy(packet[16:20], a[:])
		binary.BigEndian.PutUint16(packet[20:22], 443)
		binary.BigEndian.PutUint16(packet[22:24], sourcePort)
	}
	return packet
}

func TestLiveTcpRequiresObservedHandshakeAndRemovesClosedFlow(t *testing.T) {
	now := time.Now()
	events := &capturedEvents{}
	tracker := &liveTCP{flows: make(map[ownerFlow]liveTCPFlow), events: events}
	const port = 45000
	tracker.observe(liveTestPacket(0x02, false, port), false, now)
	tracker.observe(liveTestPacket(0x12, true, port+1), true, now)
	tracker.observe(liveTestPacket(0x10, false, port), false, now)
	if tracker.snapshot(now) != "complete" || len(events.flows) != 0 {
		t.Fatal("unmatched or half-open connection was reported")
	}
	tracker.observe(liveTestPacket(0x12, true, port), true, now)
	tracker.observe(liveTestPacket(0x10, false, port), false, now)
	tracker.observe(liveTestPacket(0x10, false, port), false, now)
	if tracker.snapshot(now) != "complete\ntcp\t192.0.2.1:443\t-\t-" ||
		!slices.Equal(events.flows, []string{"10.0.0.1>192.0.2.1"}) {
		t.Fatal("missing or duplicate confirmed flow")
	}
	tracker.observe(liveTestPacket(0x11, true, port), true, now)
	if tracker.snapshot(now) != "complete" {
		t.Fatal("closed connection remains present")
	}
}

func TestLiveTcpReportsBoundAndExpiresIdleFlows(t *testing.T) {
	now := time.Now()
	tracker := &liveTCP{flows: make(map[ownerFlow]liveTCPFlow)}
	for port := uint16(45000); port <= 45000+liveTCPMax; port++ {
		tracker.observe(liveTestPacket(0x02, false, port), false, now)
		tracker.observe(liveTestPacket(0x12, true, port), true, now)
		tracker.observe(liveTestPacket(0x10, false, port), false, now)
	}
	rows := strings.Split(tracker.snapshot(now), "\n")
	if rows[0] != "truncated" || len(rows) != liveTCPRows+1 || len(tracker.flows) != liveTCPMax {
		t.Fatal("snapshot or state is unbounded")
	}
	if tracker.snapshot(now.Add(liveTCPIdle)) != "complete" || len(tracker.flows) != 0 {
		t.Fatal("stale traffic remains present")
	}
}

func TestNativeLoggerEmitsOnlyClosedCodes(t *testing.T) {
	events := &capturedEvents{}
	logger := nativeLogger(events)
	logger.Verbosef("UAPI: Updating private key", "secret")
	logger.Errorf("%v", "secret")
	logger.Verbosef("%v - Received handshake response", "private-peer")
	logger.Verbosef("%s - Handshake did not complete after %d attempts, giving up", "private-peer", 5)
	if !slices.Equal(events.codes, []string{"HANDSHAKE_RESPONSE_RECEIVED", "HANDSHAKE_TIMEOUT_GIVE_UP"}) {
		t.Fatal("accepted log output must contain only known native event codes")
	}
}
