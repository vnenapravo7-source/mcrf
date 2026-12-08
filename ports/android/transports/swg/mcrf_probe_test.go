// SPDX-License-Identifier: GPL-3.0-or-later
package main

import (
	"bytes"
	"context"
	"errors"
	"net"
	"reflect"
	"testing"
	"time"
)

func TestMcrfCaptchaProbeCancelsOnlyNoninteractiveProbe(t *testing.T) {
	for _, probe := range []bool{false, true} {
		for _, interactive := range []bool{false, true} {
			ctx, cancel := context.WithCancel(context.Background())
			var output bytes.Buffer
			rejected := mcrfRejectCaptchaProbe(probe, interactive, cancel, &output)
			want := probe && !interactive
			if rejected != want || (ctx.Err() != nil) != want {
				t.Fatal("probe cancellation did not respect interactive ownership")
			}
			expected := ""
			if want {
				expected = "MCRF_CAPTCHA_REQUIRED\n"
			}
			if output.String() != expected {
				t.Fatal("probe emitted data beyond its fixed signal")
			}
			cancel()
		}
	}
}

func TestMcrfCaptchaLegacyCapabilityHasSingleOwnedValue(t *testing.T) {
	input := []string{"OTHER=value", "MCRF_CAPTCHA_IDS=0", "mcrf_captcha_ids=unexpected"}
	before := append([]string(nil), input...)
	got := mcrfLegacyCaptchaEnv(input)
	if !reflect.DeepEqual(got, []string{"OTHER=value", "MCRF_CAPTCHA_IDS=1"}) || !reflect.DeepEqual(input, before) {
		t.Fatal("legacy capability was ambiguous or mutated caller environment")
	}
}

func TestMcrfTurnPingCancellationInterruptsAllocate(t *testing.T) {
	for _, transport := range []string{"udp4", "tcp4"} {
		t.Run(transport, func(t *testing.T) {
			seen := make(chan error, 1)
			var address string
			if transport == "udp4" {
				server, err := net.ListenPacket(transport, "127.0.0.1:0")
				if err != nil {
					t.Fatal(err)
				}
				defer server.Close()
				address = server.LocalAddr().String()
				go func() {
					_, _, err := server.ReadFrom(make([]byte, 2048))
					seen <- err
				}()
			} else {
				server, err := net.Listen(transport, "127.0.0.1:0")
				if err != nil {
					t.Fatal(err)
				}
				defer server.Close()
				address = server.Addr().String()
				go func() {
					conn, err := server.Accept()
					if err != nil {
						seen <- err
						return
					}
					defer conn.Close()
					conn.SetReadDeadline(time.Now().Add(3 * time.Second))
					_, err = conn.Read(make([]byte, 2048))
					seen <- err
					// Keep the path open, but never answer Allocate.
					conn.Read(make([]byte, 2048))
				}()
			}
			ctx, cancel := context.WithCancel(context.Background())
			defer cancel()
			done := make(chan error, 1)
			go func() {
				peer := &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: 9}
				_, err := RunPing(ctx, &TurnParams{TCPTransport: transport == "tcp4"}, peer,
					&Credentials{User: "owned", Pass: "owned", TurnURLs: []string{address}})
				done <- err
			}()
			select {
			case err := <-seen:
				if err != nil {
					t.Fatal(err)
				}
			case err := <-done:
				t.Fatalf("probe ended before sending Allocate: %v", err)
			case <-time.After(3 * time.Second):
				t.Fatal("TURN did not receive Allocate")
			}
			cancel()
			select {
			case err := <-done:
				if !errors.Is(err, context.Canceled) {
					t.Fatalf("probe cancellation: %v", err)
				}
			case <-time.After(time.Second):
				t.Fatal("Allocate did not stop after probe cancellation")
			}
		})
	}
}
