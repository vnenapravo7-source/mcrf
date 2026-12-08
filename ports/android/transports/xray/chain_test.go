// SPDX-License-Identifier: GPL-3.0-or-later
package main

import (
	"bytes"
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"encoding/hex"
	"encoding/json"
	"encoding/pem"
	"fmt"
	"io"
	"math/big"
	"net"
	"strconv"
	"strings"
	"testing"
	"time"

	"github.com/xtls/xray-core/core"
	"github.com/xtls/xray-core/infra/conf/serial"
	bridge "mcrf.local/optionalbridge"
)

func TestAuthenticatedChainOnlyAcceptsOwnedLoopbackEntry(t *testing.T) {
	entry := json.RawMessage(`{"port":12345,"username":"owned-fixture-user","password":"owned-fixture-pass"}`)
	source := func(host string) map[string]json.RawMessage {
		return map[string]json.RawMessage{
			"protocol":       json.RawMessage(`"vless"`),
			"settings":       json.RawMessage(`{"vnext":[{"address":"` + host + `","port":443,"users":[{"id":"` + fixtureID + `","encryption":"none"}]}]}`),
			"streamSettings": json.RawMessage(`{"network":"raw","security":"tls","tlsSettings":{"serverName":"exit.example.test","allowInsecure":false}}`),
		}
	}
	c := bridge.Config{SOCKS: "127.0.0.1:23456", User: "private-owned-user", Password: "private-owned-password"}
	output := source("198.51.100.40")
	proxy, err := chainedOutbound(output, entry, c)
	if err != nil {
		t.Fatal(err)
	}
	settings := proxy["settings"].(map[string]any)
	if settings["address"] != "127.0.0.1" || settings["port"] != uint16(12345) ||
		settings["user"] != "owned-fixture-user" || proxy["tag"] != "mcrf-authenticated-entry" {
		t.Fatal("entry changed")
	}
	stream, err := bridge.Object(output["streamSettings"])
	if err != nil || string(stream["sockopt"]) != `{"dialerProxy":"mcrf-authenticated-entry"}` {
		t.Fatal("exit does not require the entry")
	}
	output = source("198.51.100.40")
	output["mcrf_chain_entry"] = entry
	c.Outbound, _ = json.Marshal(output)
	instance, err := create(context.Background(), c)
	if err != nil {
		t.Fatal(err)
	}
	instance.Close()

	for _, host := range []string{"exit.example.test", "127.0.0.1", "::ffff:127.0.0.1"} {
		if _, err := chainedOutbound(source(host), entry, c); err == nil {
			t.Fatal("accepted non-routable or DNS exit")
		}
	}
	if _, err := chainedOutbound(source("198.51.100.40"), json.RawMessage(`{"port":12345,"username":"owned-fixture-user","password":"owned-fixture-pass","address":"198.51.100.41"}`), c); err == nil {
		t.Fatal("accepted an external first-hop address")
	}
}

func TestVLESSWebSocketExitKeepsTheOwnedEntry(t *testing.T) {
	c := bridge.Config{SOCKS: "127.0.0.1:23456", User: "private-owned-user", Password: "private-owned-password"}
	source := func(options, alpn string) map[string]json.RawMessage {
		return map[string]json.RawMessage{
			"protocol":         json.RawMessage(`"vless"`),
			"settings":         json.RawMessage(`{"vnext":[{"address":"198.51.100.40","port":443,"users":[{"id":"` + fixtureID + `","encryption":"none"}]}]}`),
			"streamSettings":   json.RawMessage(`{"network":"ws","security":"tls","tlsSettings":{"serverName":"exit.example.test","alpn":["` + alpn + `"]},"wsSettings":` + options + `}`),
			"mcrf_chain_entry": json.RawMessage(`{"port":12345,"username":"owned-fixture-user","password":"owned-fixture-pass"}`),
		}
	}
	const valid = `{"path":"/relay","headers":{"Host":"cdn.example.test"}}`
	c.Outbound, _ = json.Marshal(source(valid, "http/1.1"))
	config, chained, err := workerConfig(c)
	if err != nil || !chained {
		t.Fatalf("WebSocket chain rejected: %v", err)
	}
	out := config["outbounds"].([]any)[0].(map[string]json.RawMessage)
	stream, err := bridge.Object(out["streamSettings"])
	if err != nil || string(stream["sockopt"]) != `{"dialerProxy":"mcrf-authenticated-entry"}` || string(stream["wsSettings"]) != valid {
		t.Fatal("WebSocket options or private dialer changed")
	}
	instance, err := create(context.Background(), c)
	if err != nil {
		t.Fatal(err)
	}
	instance.Close()
	for _, profile := range []map[string]json.RawMessage{
		source(valid, "h2"),
		source(`{"path":"//external.example.test"}`, "http/1.1"),
		source(`{"path":"/relay","headers":{"Host":"user@cdn.example.test"}}`, "http/1.1"),
		source(`{"path":"/relay","headers":{"Authorization":"fixture"}}`, "http/1.1"),
		source(`{"path":"/relay","maxEarlyData":2048}`, "http/1.1"),
	} {
		c.Outbound, _ = json.Marshal(profile)
		if _, _, err := workerConfig(c); err == nil {
			t.Fatal("accepted unsupported chained WebSocket options")
		}
	}
}

func TestVLESSGRPCExitKeepsTheOwnedEntry(t *testing.T) {
	c := bridge.Config{SOCKS: "127.0.0.1:23456", User: "private-owned-user", Password: "private-owned-password"}
	source := func(options, alpn string) map[string]json.RawMessage {
		return map[string]json.RawMessage{
			"protocol":         json.RawMessage(`"vless"`),
			"settings":         json.RawMessage(`{"vnext":[{"address":"198.51.100.40","port":443,"users":[{"id":"` + fixtureID + `","encryption":"none"}]}]}`),
			"streamSettings":   json.RawMessage(`{"network":"grpc","security":"tls","tlsSettings":{"serverName":"exit.example.test","alpn":["` + alpn + `"]},"grpcSettings":` + options + `}`),
			"mcrf_chain_entry": json.RawMessage(`{"port":12345,"username":"owned-fixture-user","password":"owned-fixture-pass"}`),
		}
	}
	const valid = `{"serviceName":"edge-relay"}`
	c.Outbound, _ = json.Marshal(source(valid, "h2"))
	config, chained, err := workerConfig(c)
	if err != nil || !chained {
		t.Fatalf("gRPC chain rejected: %v", err)
	}
	out := config["outbounds"].([]any)[0].(map[string]json.RawMessage)
	stream, err := bridge.Object(out["streamSettings"])
	if err != nil || string(stream["sockopt"]) != `{"dialerProxy":"mcrf-authenticated-entry"}` || string(stream["grpcSettings"]) != valid {
		t.Fatal("gRPC options or private dialer changed")
	}
	for _, profile := range []map[string]json.RawMessage{
		source(valid, "http/1.1"),
		source(`{"serviceName":"/other"}`, "h2"),
		source(`{"serviceName":"edge-relay","authority":"other.example"}`, "h2"),
	} {
		c.Outbound, _ = json.Marshal(profile)
		if _, _, err := workerConfig(c); err == nil {
			t.Fatal("accepted unsupported chained gRPC options")
		}
	}
}

func TestVLESSXHTTPExitRejectsAlternativeDialPaths(t *testing.T) {
	c := bridge.Config{SOCKS: "127.0.0.1:23456", User: "private-owned-user", Password: "private-owned-password"}
	source := func(options, alpn string) map[string]json.RawMessage {
		return map[string]json.RawMessage{
			"protocol":         json.RawMessage(`"vless"`),
			"settings":         json.RawMessage(`{"vnext":[{"address":"198.51.100.40","port":443,"users":[{"id":"` + fixtureID + `","encryption":"none"}]}]}`),
			"streamSettings":   json.RawMessage(`{"network":"xhttp","security":"tls","tlsSettings":{"serverName":"exit.example.test","alpn":["` + alpn + `"]},"xhttpSettings":` + options + `}`),
			"mcrf_chain_entry": json.RawMessage(`{"port":12345,"username":"owned-fixture-user","password":"owned-fixture-pass"}`),
		}
	}
	const valid = `{"path":"/relay","mode":"stream-one"}`
	c.Outbound, _ = json.Marshal(source(valid, "h2"))
	config, chained, err := workerConfig(c)
	if err != nil || !chained {
		t.Fatalf("XHTTP chain rejected: %v", err)
	}
	out := config["outbounds"].([]any)[0].(map[string]json.RawMessage)
	stream, err := bridge.Object(out["streamSettings"])
	if err != nil || string(stream["sockopt"]) != `{"dialerProxy":"mcrf-authenticated-entry"}` || string(stream["xhttpSettings"]) != valid {
		t.Fatal("XHTTP options or private dialer changed")
	}
	for _, profile := range []map[string]json.RawMessage{
		source(valid, "h3"),
		source(`{"path":"/relay","extra":{"downloadSettings":{"address":"other.example"}}}`, "h2"),
		source(`{"path":"/relay","mode":"stream-down"}`, "h2"),
		source(`{"path":"/relay","host":"https://other.example/path"}`, "h2"),
	} {
		c.Outbound, _ = json.Marshal(profile)
		if _, _, err := workerConfig(c); err == nil {
			t.Fatal("accepted an alternate XHTTP path")
		}
	}
}

func TestTrojanRequiresAuthenticatedEntryChain(t *testing.T) {
	out := map[string]json.RawMessage{
		"protocol":       json.RawMessage(`"trojan"`),
		"settings":       json.RawMessage(`{"servers":[{"address":"198.51.100.40","port":443,"password":"owned-trojan-fixture"}]}`),
		"streamSettings": json.RawMessage(`{"network":"raw","security":"tls","tlsSettings":{"serverName":"exit.example.test","allowInsecure":false}}`),
	}
	c := bridge.Config{SOCKS: "127.0.0.1:23456", User: "private-owned-user", Password: "private-owned-password"}
	c.Outbound, _ = json.Marshal(out)
	if instance, err := create(context.Background(), c); err == nil {
		instance.Close()
		t.Fatal("standalone Trojan accepted")
	}
	entry := json.RawMessage(`{"port":12345,"username":"owned-fixture-user","password":"owned-fixture-pass"}`)
	clone := func(source map[string]json.RawMessage) map[string]json.RawMessage {
		result := make(map[string]json.RawMessage, len(source))
		for key, value := range source {
			result[key] = value
		}
		return result
	}
	configured := clone(out)
	configured["mcrf_chain_entry"] = entry
	c.Outbound, _ = json.Marshal(configured)
	instance, err := create(context.Background(), c)
	if err != nil {
		t.Fatal("chained Trojan rejected:", err)
	}
	instance.Close()

	for _, stream := range []string{
		`{"network":"raw","security":"tls","tlsSettings":{"serverName":"exit.example.test","allowInsecure":true}}`,
		`{"network":"raw","security":"tls","tlsSettings":{"serverName":"exit.example.test","masterKeyLog":"unexpected"}}`,
		`{"network":"grpc","security":"tls","tlsSettings":{"serverName":"exit.example.test"}}`,
	} {
		configured["streamSettings"] = json.RawMessage(stream)
		c.Outbound, _ = json.Marshal(configured)
		if instance, err := create(context.Background(), c); err == nil {
			instance.Close()
			t.Fatal("accepted unsupported chained Trojan TLS or transport")
		}
	}
}

func TestTrojanDialsExitThroughAuthenticatedEntry(t *testing.T) {
	t.Run("trusted certificate and application payload", func(t *testing.T) {
		runChainedTLSFixture(t, "trojan", "exit.example.test", true)
	})
	t.Run("mismatched certificate name", func(t *testing.T) {
		runChainedTLSFixture(t, "trojan", "different.example.test", false)
	})
}

func TestVMessChainRejectsLegacyOrUnapprovedOptions(t *testing.T) {
	out := map[string]json.RawMessage{
		"protocol":       json.RawMessage(`"vmess"`),
		"settings":       json.RawMessage(`{"vnext":[{"address":"198.51.100.40","port":443,"users":[{"id":"` + fixtureID + `","security":"aes-128-gcm"}]}]}`),
		"streamSettings": json.RawMessage(`{"network":"raw","security":"tls","tlsSettings":{"serverName":"exit.example.test"}}`),
	}
	c := bridge.Config{SOCKS: "127.0.0.1:23456", User: "private-owned-user", Password: "private-owned-password"}
	c.Outbound, _ = json.Marshal(out)
	if _, _, err := workerConfig(c); err == nil {
		t.Fatal("standalone VMess accepted")
	}
	out["mcrf_chain_entry"] = json.RawMessage(`{"port":12345,"username":"owned-fixture-user","password":"owned-fixture-pass"}`)
	for _, user := range []string{
		`{"id":"` + fixtureID + `","security":"none"}`,
		`{"id":"` + fixtureID + `","security":"aes-128-gcm","alterId":1}`,
		`{"id":"short","security":"aes-128-gcm"}`,
	} {
		out["settings"] = json.RawMessage(`{"vnext":[{"address":"198.51.100.40","port":443,"users":[` + user + `]}]}`)
		c.Outbound, _ = json.Marshal(out)
		if _, _, err := workerConfig(c); err == nil {
			t.Fatal("accepted invalid VMess chain options")
		}
	}
}

func TestVMessDialsExitThroughAuthenticatedEntry(t *testing.T) {
	runChainedTLSFixture(t, "vmess", "exit.example.test", true)
}

func TestVLESSGRPCDialsExitThroughAuthenticatedEntry(t *testing.T) {
	runChainedTLSFixture(t, "vless-grpc", "exit.example.test", false)
}

func runChainedTLSFixture(t *testing.T, protocol, serverName string, expectPayload bool) {
	t.Helper()
	entry, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer entry.Close()
	port := entry.Addr().(*net.TCPAddr).Port
	exit, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer exit.Close()
	const name = "exit.example.test"
	const password = "owned-trojan-fixture"
	const request = "fixture request"
	const response = "fixture response"
	certificate, certificatePEM := ownedChainCertificate(t, name)
	exitResult := make(chan error, 1)
	exitAddress := exit.Addr().String()
	if protocol == "vmess" {
		exit.Close()
		startOwnedVMess(t, exitAddress, certificate, certificatePEM, request, response, exitResult)
	} else if protocol == "vless-grpc" {
		go func() {
			conn, err := exit.Accept()
			if err != nil {
				exitResult <- err
				return
			}
			defer conn.Close()
			conn.SetDeadline(time.Now().Add(4 * time.Second))
			server := tls.Server(conn, &tls.Config{Certificates: []tls.Certificate{certificate}, NextProtos: []string{"h2"}})
			if err = server.Handshake(); err == nil && server.ConnectionState().NegotiatedProtocol != "h2" {
				err = fmt.Errorf("gRPC did not negotiate HTTP/2")
			}
			exitResult <- err
		}()
	} else {
		go func() {
			exitResult <- serveOwnedTrojan(exit, certificate, name, password, request, response)
		}()
	}
	observed := make(chan [10]byte, 1)
	go func() {
		socket, err := entry.Accept()
		if err != nil {
			return
		}
		defer socket.Close()
		socket.SetDeadline(time.Now().Add(4 * time.Second))
		var greeting [2]byte
		if _, err := io.ReadFull(socket, greeting[:]); err != nil || greeting[0] != 5 {
			return
		}
		if _, err := io.CopyN(io.Discard, socket, int64(greeting[1])); err != nil {
			return
		}
		socket.Write([]byte{5, 2})
		if _, err := io.ReadFull(socket, greeting[:]); err != nil || greeting[0] != 1 {
			return
		}
		username := make([]byte, int(greeting[1]))
		if _, err := io.ReadFull(socket, username); err != nil || string(username) != "owned-fixture-user" {
			return
		}
		var length [1]byte
		if _, err := io.ReadFull(socket, length[:]); err != nil {
			return
		}
		password := make([]byte, int(length[0]))
		if _, err := io.ReadFull(socket, password); err != nil || string(password) != "owned-fixture-pass" {
			return
		}
		socket.Write([]byte{1, 0})
		var connect [10]byte
		if _, err := io.ReadFull(socket, connect[:]); err != nil {
			return
		}
		observed <- connect
		if connect != [10]byte{5, 1, 0, 1, 198, 51, 100, 40, 1, 187} {
			return
		}
		// Map this TEST-NET address exclusively to the fixture on loopback.
		peer, err := net.DialTimeout("tcp", exitAddress, time.Second)
		if err != nil {
			return
		}
		defer peer.Close()
		peer.SetDeadline(time.Now().Add(4 * time.Second))
		socket.Write([]byte{5, 0, 0, 1, 127, 0, 0, 1, 0, 0})
		up := make(chan struct{})
		go func() {
			io.Copy(peer, socket)
			peer.(*net.TCPConn).CloseWrite()
			close(up)
		}()
		io.Copy(socket, peer)
		socket.(*net.TCPConn).CloseWrite()
		<-up
	}()

	out := map[string]any{
		"protocol": "trojan",
		"settings": map[string]any{"servers": []any{map[string]any{
			"address": "198.51.100.40", "port": 443, "password": password,
		}}},
		"streamSettings": map[string]any{
			"network": "raw", "security": "tls", "tlsSettings": map[string]any{"serverName": serverName},
		},
		"mcrf_chain_entry": map[string]any{"port": port, "username": "owned-fixture-user", "password": "owned-fixture-pass"},
	}
	if protocol == "vmess" {
		out["protocol"] = "vmess"
		out["settings"] = map[string]any{"vnext": []any{map[string]any{
			"address": "198.51.100.40", "port": 443,
			"users": []any{map[string]any{"id": fixtureID, "security": "aes-128-gcm"}},
		}}}
	}
	if protocol == "vless-grpc" {
		out["protocol"] = "vless"
		out["settings"] = map[string]any{"vnext": []any{map[string]any{
			"address": "198.51.100.40", "port": 443,
			"users": []any{map[string]any{"id": fixtureID, "encryption": "none"}},
		}}}
		out["streamSettings"] = map[string]any{
			"network": "grpc", "security": "tls",
			"tlsSettings":  map[string]any{"serverName": serverName, "alpn": []string{"h2"}},
			"grpcSettings": map[string]any{"serviceName": "edge-relay"},
		}
	}
	config, _ := json.Marshal(out)
	local := net.JoinHostPort("127.0.0.1", strconv.Itoa(freePort(t)))
	c := bridge.Config{SOCKS: local, User: "private-owned-user", Password: "private-owned-password", Outbound: config}
	wiring, chained, err := workerConfig(c)
	if err != nil || !chained {
		t.Fatalf("owned chain config: %v", err)
	}
	// Inject trust only inside the fixture, after production admission has
	// checked all profile fields. Host and Android CA stores stay untouched.
	outbound := wiring["outbounds"].([]any)[0].(map[string]json.RawMessage)
	stream, err := bridge.Object(outbound["streamSettings"])
	if err != nil {
		t.Fatal(err)
	}
	tlsOptions, err := bridge.Object(stream["tlsSettings"])
	if err != nil {
		t.Fatal(err)
	}
	tlsOptions["certificates"], _ = json.Marshal([]any{map[string]any{
		"usage": "verify", "certificate": []string{certificatePEM},
	}})
	tlsOptions["disableSystemRoot"] = json.RawMessage("true")
	stream["tlsSettings"], _ = json.Marshal(tlsOptions)
	outbound["streamSettings"], _ = json.Marshal(stream)
	nativeJSON, _ := json.Marshal(wiring)
	nativeConfig, err := serial.LoadJSONConfig(bytes.NewReader(nativeJSON))
	if err != nil {
		t.Fatal(err)
	}
	worker, err := core.New(nativeConfig)
	if err != nil {
		t.Fatal(err)
	}
	defer worker.Close()
	if err := worker.Start(); err != nil {
		t.Fatal(err)
	}
	client, err := net.DialTimeout("tcp", c.SOCKS, time.Second)
	if err != nil {
		t.Fatal(err)
	}
	defer client.Close()
	client.SetDeadline(time.Now().Add(4 * time.Second))
	client.Write([]byte{5, 1, 2})
	var reply [2]byte
	if _, err := io.ReadFull(client, reply[:]); err != nil || reply != [2]byte{5, 2} {
		t.Fatal("local proxy did not request authentication")
	}
	auth := append([]byte{1, byte(len(c.User))}, []byte(c.User)...)
	auth = append(auth, byte(len(c.Password)))
	auth = append(auth, []byte(c.Password)...)
	client.Write(auth)
	if _, err := io.ReadFull(client, reply[:]); err != nil || reply != [2]byte{1, 0} {
		t.Fatal("local proxy rejected fixture credentials")
	}
	client.Write([]byte{5, 1, 0, 1, 192, 0, 2, 1, 0, 80})
	if _, err := io.WriteString(client, request); err != nil {
		t.Fatal(err)
	}
	select {
	case request := <-observed:
		if request != [10]byte{5, 1, 0, 1, 198, 51, 100, 40, 1, 187} {
			t.Fatalf("entry received wrong SOCKS destination: %v", request)
		}
	case <-time.After(4 * time.Second):
		t.Fatal("the selected entry received no authenticated exit dial")
	}
	if protocol == "vless-grpc" {
		select {
		case err := <-exitResult:
			if err != nil {
				t.Fatalf("gRPC TLS through the owned entry: %v", err)
			}
		case <-time.After(4 * time.Second):
			t.Fatal("gRPC exit received no routed TLS handshake")
		}
		return
	}
	if !expectPayload {
		select {
		case err := <-exitResult:
			if err == nil || !strings.Contains(err.Error(), "certificate") {
				t.Fatalf("expected TLS certificate rejection before Trojan payload, got %v", err)
			}
		case <-time.After(4 * time.Second):
			t.Fatal("TLS fixture did not observe certificate rejection")
		}
		return
	}
	var connectReply [10]byte
	if _, err := io.ReadFull(client, connectReply[:]); err != nil || connectReply[0] != 5 || connectReply[1] != 0 {
		t.Fatalf("local SOCKS CONNECT failed: %v", err)
	}
	answer := make([]byte, len(response))
	if _, err := io.ReadFull(client, answer); err != nil || string(answer) != response {
		t.Fatalf("wrong chained TLS tunnel response: %q, %v", answer, err)
	}
	if err := <-exitResult; err != nil {
		t.Fatal(err)
	}
}

func ownedChainCertificate(t *testing.T, name string) (tls.Certificate, string) {
	t.Helper()
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	template := &x509.Certificate{
		SerialNumber: big.NewInt(1), DNSNames: []string{name},
		NotBefore: time.Now().Add(-time.Minute), NotAfter: time.Now().Add(time.Hour),
		KeyUsage:              x509.KeyUsageDigitalSignature | x509.KeyUsageCertSign,
		ExtKeyUsage:           []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},
		BasicConstraintsValid: true, IsCA: true,
	}
	der, err := x509.CreateCertificate(rand.Reader, template, template, &key.PublicKey, key)
	if err != nil {
		t.Fatal(err)
	}
	return tls.Certificate{Certificate: [][]byte{der}, PrivateKey: key}, string(pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der}))
}

func serveOwnedTrojan(listener net.Listener, certificate tls.Certificate, name, password, request, response string) error {
	socket, err := listener.Accept()
	if err != nil {
		return err
	}
	defer socket.Close()
	socket.SetDeadline(time.Now().Add(4 * time.Second))
	conn := tls.Server(socket, &tls.Config{Certificates: []tls.Certificate{certificate}, MinVersion: tls.VersionTLS12})
	if err := conn.Handshake(); err != nil {
		return err
	}
	state := conn.ConnectionState()
	if state.ServerName != name || state.Version < tls.VersionTLS12 {
		return fmt.Errorf("wrong Trojan TLS identity or version")
	}
	sum := sha256.Sum224([]byte(password))
	expected := []byte(hex.EncodeToString(sum[:]) + "\r\n")
	expected = append(expected, 1, 1, 192, 0, 2, 1, 0, 80, 13, 10)
	expected = append(expected, request...)
	got := make([]byte, len(expected))
	if _, err := io.ReadFull(conn, got); err != nil {
		return err
	}
	if !bytes.Equal(got, expected) {
		return fmt.Errorf("unexpected Trojan authentication header, destination, or payload")
	}
	_, err = io.WriteString(conn, response)
	return err
}

func startOwnedVMess(t *testing.T, listen string, certificate tls.Certificate, certPEM, request, response string, result chan<- error) {
	t.Helper()
	app, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { app.Close() })
	go func() {
		socket, err := app.Accept()
		if err != nil {
			result <- err
			return
		}
		defer socket.Close()
		socket.SetDeadline(time.Now().Add(4 * time.Second))
		requestBytes := make([]byte, len(request))
		if _, err := io.ReadFull(socket, requestBytes); err != nil {
			result <- err
			return
		}
		if string(requestBytes) != request {
			result <- fmt.Errorf("wrong VMess application payload")
			return
		}
		_, err = io.WriteString(socket, response)
		result <- err
	}()
	key, err := x509.MarshalPKCS8PrivateKey(certificate.PrivateKey)
	if err != nil {
		t.Fatal(err)
	}
	keyPEM := string(pem.EncodeToMemory(&pem.Block{Type: "PRIVATE KEY", Bytes: key}))
	_, portText, _ := net.SplitHostPort(listen)
	port, _ := strconv.Atoi(portText)
	config := map[string]any{
		"inbounds": []any{map[string]any{
			"listen": "127.0.0.1", "port": port, "protocol": "vmess",
			"settings": map[string]any{"clients": []any{map[string]any{"id": fixtureID}}},
			"streamSettings": map[string]any{
				"network": "raw", "security": "tls",
				"tlsSettings": map[string]any{"certificates": []any{map[string]any{
					"certificate": []string{certPEM}, "key": []string{keyPEM},
				}}},
			},
		}},
		"outbounds": []any{map[string]any{
			"protocol": "freedom", "settings": map[string]any{
				"redirect": app.Addr().String(),
				"finalRules": []any{map[string]any{"action": "allow", "network": "tcp",
					"ip": []string{"127.0.0.1/32"}, "port": app.Addr().(*net.TCPAddr).Port}},
			},
		}},
	}
	raw, _ := json.Marshal(config)
	parsed, err := serial.LoadJSONConfig(bytes.NewReader(raw))
	if err != nil {
		t.Fatal(err)
	}
	server, err := core.New(parsed)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { server.Close() })
	if err := server.Start(); err != nil {
		t.Fatal(err)
	}
}
