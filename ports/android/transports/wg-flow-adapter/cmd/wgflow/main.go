//go:build linux || android

package main

import (
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/netip"
	"os"
	"os/signal"
	"regexp"
	"syscall"
	"time"

	"golang.org/x/sys/unix"
	"mcrf.local/wgflow"
)

const descriptor = `{"schema":1,"capability":"owned_wg_flow_adapter_v1"}`

type config struct {
	Schema     int      `json:"schema"`
	Control    string   `json:"control"`
	Nonce      string   `json:"nonce"`
	OwnerPID   int      `json:"owner_pid"`
	MTU        int      `json:"mtu"`
	Addresses  []string `json:"addresses"`
	AllowedIPs []string `json:"allowed_ips"`
	Username   string   `json:"username"`
	Password   string   `json:"password"`
	VerifyPeer bool     `json:"verify_peer,omitempty"`
}

var noncePattern = regexp.MustCompile(`^[0-9a-f]{32}$`)

func parseConfig(frame []byte) (config, []netip.Addr, []netip.Prefix, error) {
	var c config
	decoder := json.NewDecoder(bytes.NewReader(frame))
	decoder.DisallowUnknownFields()
	if decoder.Decode(&c) != nil || decoder.Decode(new(json.RawMessage)) != io.EOF || c.Schema != 1 ||
		!noncePattern.MatchString(c.Nonce) || c.Control != "mcrf-wgflow-"+c.Nonce || c.OwnerPID != os.Getppid() ||
		c.MTU < 1280 || c.MTU > 9000 || len(c.Addresses) == 0 || len(c.Addresses) > 16 || len(c.AllowedIPs) == 0 || len(c.AllowedIPs) > 8192 {
		return config{}, nil, nil, errors.New("WG_FLOW_CONFIG")
	}
	addresses := make([]netip.Addr, 0, len(c.Addresses))
	for _, value := range c.Addresses {
		addr, err := netip.ParseAddr(value)
		if err != nil {
			return config{}, nil, nil, errors.New("WG_FLOW_CONFIG_ADDRESS")
		}
		addresses = append(addresses, addr)
	}
	allowed := make([]netip.Prefix, 0, len(c.AllowedIPs))
	for _, value := range c.AllowedIPs {
		prefix, err := netip.ParsePrefix(value)
		if err != nil {
			return config{}, nil, nil, errors.New("WG_FLOW_CONFIG_PREFIX")
		}
		allowed = append(allowed, prefix)
	}
	return c, addresses, allowed, nil
}

func brokerPeer(control *net.UnixConn, owner int) bool {
	raw, err := control.SyscallConn()
	if err != nil {
		return false
	}
	valid := false
	err = raw.Control(func(fd uintptr) {
		cred, err := unix.GetsockoptUcred(int(fd), unix.SOL_SOCKET, unix.SO_PEERCRED)
		valid = err == nil && int(cred.Pid) == owner && int(cred.Uid) == os.Geteuid()
	})
	return err == nil && valid
}

func receivePipe(ctx context.Context, c config) (*net.UnixConn, error) {
	dial := net.Dialer{Timeout: 4 * time.Second}
	conn, err := dial.DialContext(ctx, "unix", "@"+c.Control)
	if err != nil {
		return nil, errors.New("WG_FLOW_BROKER_CONNECT")
	}
	defer conn.Close()
	stop := context.AfterFunc(ctx, func() { _ = conn.Close() })
	defer stop()
	control, ok := conn.(*net.UnixConn)
	if !ok || !brokerPeer(control, c.OwnerPID) || control.SetDeadline(time.Now().Add(4*time.Second)) != nil {
		return nil, errors.New("WG_FLOW_BROKER_OWNER")
	}
	if _, err := io.WriteString(control, "WG_FLOW_FD_V1 "+c.Nonce+"\n"); err != nil {
		return nil, errors.New("WG_FLOW_BROKER_REQUEST")
	}
	var payload [1]byte
	oob := make([]byte, unix.CmsgSpace(8*4))
	n, oobSize, flags, _, readErr := control.ReadMsgUnix(payload[:], oob)
	messages, err := unix.ParseSocketControlMessage(oob[:oobSize])
	var descriptors []int
	defer func() {
		for _, fd := range descriptors {
			_ = unix.Close(fd)
		}
	}()
	valid := err == nil && len(messages) == 1
	for _, msg := range messages {
		fds, err := unix.ParseUnixRights(&msg)
		if err != nil {
			valid = false
		}
		descriptors = append(descriptors, fds...)
	}
	if !valid || readErr != nil || n != 1 || payload[0] != 1 || flags&(unix.MSG_CTRUNC|unix.MSG_TRUNC) != 0 || len(descriptors) != 1 {
		return nil, errors.New("WG_FLOW_BROKER_FD")
	}
	file := os.NewFile(uintptr(descriptors[0]), "wg-flow-pipe")
	if file == nil {
		return nil, errors.New("WG_FLOW_BROKER_FD")
	}
	descriptors = nil // File owns the received fd. FileConn creates its own duplicate.
	defer file.Close()
	pipe, err := net.FileConn(file)
	if err != nil {
		return nil, errors.New("WG_FLOW_BROKER_FD")
	}
	unixPipe, ok := pipe.(*net.UnixConn)
	if !ok {
		_ = pipe.Close()
		return nil, errors.New("WG_FLOW_BROKER_FD")
	}
	return unixPipe, nil
}

func run(ctx context.Context, input io.Reader, output io.Writer) error {
	ctx, cancel := context.WithCancel(ctx)
	defer cancel()
	stdin := bufio.NewScanner(input)
	stdin.Buffer(make([]byte, 4096), 512*1024)
	if !stdin.Scan() {
		return errors.New("WG_FLOW_CONFIG")
	}
	c, addresses, allowed, err := parseConfig(stdin.Bytes())
	if err != nil {
		return err
	}
	go func() {
		// STOP, NETWORK_CHANGED, EOF, or an unexpected frame all retire the
		// child. The private configuration cannot be overwritten in place.
		stdin.Scan()
		cancel()
	}()
	pipe, err := receivePipe(ctx, c)
	if err != nil {
		return err
	}
	adapter, err := wgflow.Open(ctx, pipe, c.OwnerPID, addresses, allowed, c.MTU)
	if err != nil {
		return err
	}
	defer adapter.Close()
	listen := adapter.ListenSOCKS
	if c.VerifyPeer {
		listen = adapter.ListenProvenSOCKS
	}
	listener, err := listen(c.Username, c.Password)
	if err != nil {
		return err
	}
	if _, err := fmt.Fprintf(output, "READY %s\n", listener.Addr()); err != nil {
		return errors.New("WG_FLOW_READY_WRITE")
	}
	select {
	case <-ctx.Done():
		return nil
	case <-adapter.Done():
		if ctx.Err() != nil {
			return nil
		}
		return errors.New("WG_FLOW_PACKET_CLOSED")
	}
}

func main() {
	if len(os.Args) == 2 && os.Args[1] == "--describe" {
		fmt.Println(descriptor)
		return
	}
	if len(os.Args) != 2 || os.Args[1] != "--run" {
		os.Exit(2)
	}
	ctx, cancel := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	err := run(ctx, os.Stdin, os.Stdout)
	cancel()
	if err != nil {
		fmt.Fprintln(os.Stderr, err.Error()) // All returned codes are fixed and credential-free.
		os.Exit(1)
	}
}
