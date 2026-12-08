// Test-only VLESS/TLS peer. It can forward only to two in-process loopback responders.
package main

import (
	"bytes"
	"context"
	"crypto/sha256"
	"crypto/tls"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"io"
	"net"
	"net/netip"
	"os"
	"strconv"
	"os/signal"
	"regexp"
	"strings"
	"time"

	"github.com/google/uuid"
	_ "github.com/xtls/xray-core/app/dispatcher"
	_ "github.com/xtls/xray-core/app/log"
	_ "github.com/xtls/xray-core/app/proxyman/inbound"
	_ "github.com/xtls/xray-core/app/proxyman/outbound"
	_ "github.com/xtls/xray-core/app/router"
	"github.com/xtls/xray-core/core"
	"github.com/xtls/xray-core/infra/conf/serial"
	_ "github.com/xtls/xray-core/proxy/blackhole"
	_ "github.com/xtls/xray-core/proxy/freedom"
	_ "github.com/xtls/xray-core/proxy/vless/inbound"
	_ "github.com/xtls/xray-core/transport/internet/tcp"
	_ "github.com/xtls/xray-core/transport/internet/udp"
)

const (
	tcpDestination = "198.51.100.17"
	dnsDestination = "203.0.113.53"
	tcpPort        = 18080
)

var nonce = regexp.MustCompile(`^[0-9a-f]{32}$`)

func main() {
	address := flag.String("listen", "", "Owned RFC1918 IPv4 address on the fixture LAN")
	port := flag.Int("port", 0, "Fixed fixture VLESS TCP port")
	name := flag.String("server-name", "", "Name covered by the owned Android-trusted TLS certificate")
	cert := flag.String("cert", "", "Owned TLS certificate chain file")
	key := flag.String("key", "", "Owned TLS private key file")
	output := flag.String("fixture-output", "", "New local fixture JSON path")
	flag.Parse()
	ip, err := netip.ParseAddr(*address)
	if err != nil || !ip.Is4() || !ip.IsPrivate() || *port < 1024 || *port > 65535 ||
		!strings.Contains(*name, ".") || *cert == "" || *key == "" || *output == "" || flag.NArg() != 0 {
		fail("OWNED_PEER_INPUT_INVALID")
	}
	if err := run(ip.String(), *port, *name, *cert, *key, *output); err != nil {
		fail(err.Error())
	}
}

func fail(code string) {
	fmt.Fprintln(os.Stderr, code)
	os.Exit(1)
}

func run(address string, port int, name, cert, key, output string) error {
	pair, err := tls.LoadX509KeyPair(cert, key)
	if err != nil || pair.Leaf == nil || pair.Leaf.VerifyHostname(name) != nil ||
		time.Now().Before(pair.Leaf.NotBefore) || time.Now().After(pair.Leaf.NotAfter) {
		return errors.New("OWNED_PEER_TLS_CERTIFICATE_INVALID")
	}
	publicFingerprint := sha256.Sum256(pair.Certificate[0])
	id, err := uuid.NewRandom()
	if err != nil {
		return errors.New("OWNED_PEER_RANDOM_UNAVAILABLE")
	}
	tcp, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		return errors.New("OWNED_PEER_TCP_BIND_FAILED")
	}
	defer tcp.Close()
	udp, err := net.ListenPacket("udp4", "127.0.0.1:0")
	if err != nil {
		return errors.New("OWNED_PEER_DNS_BIND_FAILED")
	}
	defer udp.Close()
	go serveTCP(tcp)
	go serveDNS(udp)

	// The default outbound drops everything. Only the two exact synthetic IP,
	// protocol and port combinations below redirect into owned loopback listeners.
	config := map[string]any{
		"log": map[string]any{"access": "none", "error": "none", "loglevel": "none"},
		"inbounds": []any{map[string]any{
			"listen": address, "port": port, "protocol": "vless", "tag": "fixture",
			"settings": map[string]any{"decryption": "none", "clients": []any{
				map[string]any{"id": id.String()},
			}},
			"streamSettings": map[string]any{
				"network": "raw", "security": "tls",
				"tlsSettings": map[string]any{"certificates": []any{
					map[string]any{"certificateFile": cert, "keyFile": key},
				}},
			},
		}},
		"outbounds": []any{
			map[string]any{"protocol": "blackhole", "tag": "drop"},
			map[string]any{"protocol": "freedom", "tag": "owned-tcp", "settings": ownedRedirect(tcp.Addr().String(), "tcp", tcp.Addr().(*net.TCPAddr).Port)},
			map[string]any{"protocol": "freedom", "tag": "owned-dns", "settings": ownedRedirect(udp.LocalAddr().String(), "udp", udp.LocalAddr().(*net.UDPAddr).Port)},
		},
		"routing": map[string]any{"domainStrategy": "AsIs", "rules": []any{
			fixtureRoute(tcpDestination, tcpPort, "tcp", "owned-tcp"),
			map[string]any{"type": "field", "inboundTag": []string{"fixture"}, "network": "tcp", "port": tcpPort,
				"domain": []string{"full:owned-fakedns.fixture.test"}, "outboundTag": "owned-tcp"},
			fixtureRoute(dnsDestination, 53, "udp", "owned-dns"),
		}},
	}
	data, err := json.Marshal(config)
	if err != nil {
		return errors.New("OWNED_PEER_CONFIG_FAILED")
	}
	decoded, err := serial.LoadJSONConfig(bytes.NewReader(data))
	if err != nil {
		return errors.New("OWNED_PEER_CONFIG_REJECTED")
	}
	instance, err := core.New(decoded)
	if err != nil {
		return errors.New("OWNED_PEER_INIT_FAILED")
	}
	defer instance.Close()
	if err := instance.Start(); err != nil {
		return errors.New("OWNED_PEER_START_FAILED")
	}

	file, err := os.OpenFile(output, os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0600)
	if err != nil {
		return errors.New("OWNED_PEER_NEW_FIXTURE_PATH_REQUIRED")
	}
	err = json.NewEncoder(file).Encode(map[string]any{
		"schema": 1, "address": address, "port": port, "id": id.String(),
		"serverName": name, "leafSha256": hex.EncodeToString(publicFingerprint[:]),
	})
	closeErr := file.Close()
	if err != nil || closeErr != nil {
		return errors.New("OWNED_PEER_FIXTURE_WRITE_FAILED")
	}
	fmt.Println("XRAY_OWNED_LAN_PEER_READY")
	stop, cancel := signal.NotifyContext(context.Background(), os.Interrupt)
	defer cancel()
	<-stop.Done()
	return nil
}

func ownedRedirect(address, network string, port int) map[string]any {
	// VLESS applies a default private-IP deny after redirect. Allow exactly the
	// bound fixture responder and keep every other address or port blocked.
	return map[string]any{"redirect": address, "finalRules": []any{
		map[string]any{"action": "allow", "network": network, "port": strconv.Itoa(port), "ip": []string{"127.0.0.1/32"}},
		map[string]any{"action": "block"},
	}}
}

func fixtureRoute(ip string, port int, network, tag string) map[string]any {
	return map[string]any{"type": "field", "inboundTag": []string{"fixture"},
		"ip": []string{ip}, "port": port, "network": network, "outboundTag": tag}
}

func serveTCP(listener net.Listener) {
	for {
		conn, err := listener.Accept()
		if err != nil {
			return
		}
		func() {
			defer conn.Close()
			_ = conn.SetDeadline(time.Now().Add(5 * time.Second))
			prefix := "MCRF-XRAY-OWNED "
			request := make([]byte, len(prefix)+33)
			if _, err := io.ReadFull(conn, request); err != nil || !bytes.HasPrefix(request, []byte(prefix)) {
				return
			}
			value := string(request[len(prefix) : len(request)-1])
			if request[len(request)-1] == '\n' && nonce.MatchString(value) {
				_, _ = io.WriteString(conn, "MCRF-XRAY-OK "+value+"\n")
			}
		}()
	}
}

func serveDNS(listener net.PacketConn) {
	packet := make([]byte, 512)
	for {
		n, remote, err := listener.ReadFrom(packet)
		if err != nil {
			return
		}
		if answer := dnsAnswer(packet[:n]); answer != nil {
			_, _ = listener.WriteTo(answer, remote)
		}
	}
}

func dnsAnswer(query []byte) []byte {
	const labelLength = 5 + 32
	if len(query) != 12+1+labelLength+1+7+1+4 ||
		!bytes.Equal(query[2:12], []byte{1, 0, 0, 1, 0, 0, 0, 0, 0, 0}) ||
		query[12] != labelLength || string(query[13:18]) != "xray-" ||
		!nonce.Match(query[18:50]) || !bytes.Equal(query[50:], []byte("\x07invalid\x00\x00\x01\x00\x01")) {
		return nil
	}
	response := append(append([]byte(nil), query...), []byte{0xc0, 0x0c, 0, 1, 0, 1, 0, 0, 0, 0, 0, 4, 192, 0, 2, 123}...)
	binary.BigEndian.PutUint16(response[2:4], 0x8180)
	binary.BigEndian.PutUint16(response[6:8], 1)
	return response
}
