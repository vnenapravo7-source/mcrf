//go:build linux || android

package main

import (
	"bufio"
	"context"
	"crypto/rand"
	"encoding/hex"
	"fmt"
	"net"
	"os"
	"testing"
	"time"

	"golang.org/x/sys/unix"
)

func TestPrivateBrokerAuthenticatesAndAdoptsOneDatagramFD(t *testing.T) {
	for _, count := range []int{1, 2} {
		t.Run(fmt.Sprint(count), func(t *testing.T) {
			var private [16]byte
			if _, err := rand.Read(private[:]); err != nil {
				t.Fatal(err)
			}
			nonce := hex.EncodeToString(private[:])
			name := "mcrf-wgflow-" + nonce
			listener, err := net.ListenUnix("unix", &net.UnixAddr{Name: "@" + name, Net: "unix"})
			if err != nil {
				t.Fatal(err)
			}
			defer listener.Close()
			_ = listener.SetDeadline(time.Now().Add(4 * time.Second))
			pair, err := unix.Socketpair(unix.AF_UNIX, unix.SOCK_DGRAM|unix.SOCK_NONBLOCK|unix.SOCK_CLOEXEC, 0)
			if err != nil {
				t.Fatal(err)
			}
			defer unix.Close(pair[0])
			defer unix.Close(pair[1])
			sendErr := make(chan error, 1)
			go func() {
				broker, err := listener.AcceptUnix()
				if err != nil {
					sendErr <- err
					return
				}
				defer broker.Close()
				_ = broker.SetDeadline(time.Now().Add(4 * time.Second))
				got, err := bufio.NewReader(broker).ReadString('\n')
				if err != nil || got != "WG_FLOW_FD_V1 "+nonce+"\n" {
					sendErr <- fmt.Errorf("invalid broker frame: %v", err)
					return
				}
				_, _, err = broker.WriteMsgUnix([]byte{1}, unix.UnixRights(pair[:count]...), nil)
				sendErr <- err
			}()
			ctx, cancel := context.WithTimeout(context.Background(), 4*time.Second)
			defer cancel()
			pipe, err := receivePipe(ctx, config{Control: name, Nonce: nonce, OwnerPID: os.Getpid()})
			if sendErr := <-sendErr; sendErr != nil {
				t.Fatal(sendErr)
			}
			if count == 2 {
				if err == nil {
					_ = pipe.Close()
					t.Fatal("broker accepted more than one descriptor")
				}
				return
			}
			if err != nil {
				t.Fatal(err)
			}
			defer pipe.Close()
			if err := unix.Sendto(pair[1], []byte("owned packet"), 0, nil); err != nil {
				t.Fatal(err)
			}
			_ = pipe.SetReadDeadline(time.Now().Add(time.Second))
			var packet [32]byte
			n, err := pipe.Read(packet[:])
			if err != nil || string(packet[:n]) != "owned packet" {
				t.Fatalf("wrong inherited descriptor: %v", err)
			}
		})
	}
}
