package main

import (
	"context"
	"fmt"
	"net"
	"testing"
	"time"

	"github.com/pion/turn/v5"
)

func TestMcrfQwdttConfigPendingReleasesWorkerForRetry(t *testing.T) {
	for _, reply := range []string{"NOCONF", "unexpected response"} {
		t.Run(reply, func(t *testing.T) {
			const user, realm, turnPass = "fixture", "fixture.test", "fixture-turn-pass"
			const deviceID, password = "fixture-device", "fixture-password"
			const config = "RAWCONF:10.200.0.1|10.200.0.2|1280"
			openUDP := func() *net.UDPConn {
				t.Helper()
				socket, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
				if err != nil {
					t.Fatal(err)
				}
				t.Cleanup(func() { _ = socket.Close() })
				return socket
			}
			turnSocket, peer := openUDP(), openUDP()
			tServer, err := turn.NewServer(turn.ServerConfig{
				Realm: realm,
				AuthHandler: func(r *turn.RequestAttributes) (string, []byte, bool) {
					if r.Username != user || r.Realm != realm {
						return "", nil, false
					}
					return user, turn.GenerateAuthKey(user, realm, turnPass), true
				},
				PacketConnConfigs: []turn.PacketConnConfig{{
					PacketConn:        turnSocket,
					PermissionHandler: func(_ net.Addr, ip net.IP) bool { return ip.IsLoopback() },
					RelayAddressGenerator: &turn.RelayAddressGeneratorStatic{
						RelayAddress: net.IPv4(127, 0, 0, 1), Address: "127.0.0.1",
					},
				}},
			})
			if err != nil {
				t.Fatal(err)
			}
			defer tServer.Close()

			key, err := deriveWrapKey(password)
			if err != nil {
				t.Fatal(err)
			}
			obfs, err := NewObfsConfig("")
			if err != nil {
				t.Fatal(err)
			}
			if err := peer.SetDeadline(time.Now().Add(3 * time.Second)); err != nil {
				t.Fatal(err)
			}
			ctx, cancel := context.WithTimeout(context.Background(), 4*time.Second)
			defer cancel()

			peerDone := make(chan error, 1)
			go func() {
				wire, payload := make([]byte, 2048), make([]byte, 2048)
				for _, response := range []string{reply, config} {
					n, relay, err := peer.ReadFromUDP(wire)
					if err != nil {
						peerDone <- err
						return
					}
					count, err := obfsUnwrapPacket(key, wire[:n], payload)
					if err != nil || string(payload[:count]) != "GETCONF_RAW:"+deviceID+"|"+password {
						peerDone <- fmt.Errorf("fixture expected an authenticated config request")
						return
					}
					state, err := NewObfsState()
					if err != nil {
						peerDone <- err
						return
					}
					socket := &obfsDirectConn{relay: peer, peer: relay, wrapKey: key, cfg: obfs, writeState: state}
					if _, err := socket.Write([]byte(response)); err != nil {
						peerDone <- err
						return
					}
				}
				peerDone <- nil
			}()

			stats := &Stats{}
			dispatcher := NewDispatcherPendingTUN(ctx, stats)
			defer dispatcher.Shutdown()
			configs := make(chan string, 1)
			type attempt struct {
				delivered bool
				err       error
			}
			start := func(id int) <-chan attempt {
				done := make(chan attempt, 1)
				go func() {
					delivered, err := RunSession(ctx, &TurnParams{RawMode: true, WrapKey: key},
						peer.LocalAddr().(*net.UDPAddr), dispatcher, "", true, configs, id,
						&Credentials{User: user, Pass: turnPass, TurnURLs: []string{turnSocket.LocalAddr().String()}},
						deviceID, password, stats, nil)
					done <- attempt{delivered, err}
				}()
				return done
			}

			first := start(0)
			select {
			case result := <-first:
				if result.delivered || result.err == nil {
					t.Fatalf("first attempt must return a retryable failure: %+v", result)
				}
			case <-time.After(1600 * time.Millisecond):
				cancel()
				t.Fatal("first config attempt retained the worker instead of allowing retry")
			}

			second := start(1)
			defer func() {
				cancel()
				select {
				case <-second:
				case <-time.After(2 * time.Second):
					t.Error("stopping RAW left the relay reader blocked")
				}
			}()
			select {
			case received := <-configs:
				if received != config {
					t.Fatalf("unexpected negotiated config: %q", received)
				}
			case <-ctx.Done():
				t.Fatal("the next attempt did not deliver the config")
			}
			if err := <-peerDone; err != nil {
				t.Fatal(err)
			}
		})
	}
}
