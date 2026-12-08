package netstack

import (
	"errors"
	"net/netip"
	"os"
	"testing"
	"time"

	"gvisor.dev/gvisor/pkg/buffer"
	"gvisor.dev/gvisor/pkg/tcpip/stack"
)

func TestMcrfCloseUnblocksUndeliveredPacket(t *testing.T) {
	device, _, err := CreateNetTUN([]netip.Addr{netip.MustParseAddr("192.0.2.1")}, nil, 1280)
	if err != nil {
		t.Fatal(err)
	}
	tunnel := device.(*netTun)

	// Populate the queue before starting the notification, so the test
	// can observe that the notification has read the packet.
	tunnel.ep.RemoveNotify(tunnel.notifyHandle)
	packet := stack.NewPacketBuffer(stack.PacketBufferOptions{Payload: buffer.MakeWithData([]byte("pending packet"))})
	defer packet.DecRef()
	var packets stack.PacketBufferList
	packets.PushBack(packet)
	if count, err := tunnel.ep.WritePackets(packets); count != 1 || err != nil {
		t.Fatalf("enqueue: %d, %v", count, err)
	}
	tunnel.notifyHandle = tunnel.ep.AddNotify(tunnel)
	notification := make(chan struct{})
	go func() {
		tunnel.WriteNotify()
		close(notification)
	}()
	deadline := time.Now().Add(2 * time.Second)
	for tunnel.ep.NumQueued() != 0 {
		if time.Now().After(deadline) {
			t.Fatal("notification did not read pending packet")
		}
		time.Sleep(time.Millisecond)
	}

	closed := make(chan error, 1)
	go func() { closed <- tunnel.Close() }()
	select {
	case err := <-closed:
		if err != nil {
			t.Fatal(err)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("close blocked while outgoing packet had no reader")
	}
	select {
	case <-notification:
	case <-time.After(2 * time.Second):
		t.Fatal("packet notification survived close")
	}
	if _, err := tunnel.Read(nil, nil, 0); !errors.Is(err, os.ErrClosed) {
		t.Fatalf("read after close returned %v", err)
	}
}
