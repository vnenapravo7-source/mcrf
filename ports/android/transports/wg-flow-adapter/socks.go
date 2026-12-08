//go:build linux || android

package wgflow

import (
	"context"
	"crypto/hmac"
	"crypto/sha256"
	"crypto/subtle"
	"errors"
	"io"
	"net"
	"net/netip"
	"sync"
	"time"

	M "github.com/sagernet/sing/common/metadata"
	"github.com/sagernet/sing/common/varbin"
	"github.com/sagernet/sing/protocol/socks/socks5"
)

// ListenSOCKSTCP exposes this private packet leg to a stream exit. UDP and
// destination DNS remain the dispatcher's responsibility. It never dials the OS.
func (a *Adapter) ListenSOCKSTCP(username, password string) (*net.TCPListener, error) {
	return a.listenSOCKS(username, password, false, false)
}

func (a *Adapter) ListenSOCKS(username, password string) (*net.TCPListener, error) {
	return a.listenSOCKS(username, password, true, false)
}

func (a *Adapter) ListenProvenSOCKS(username, password string) (*net.TCPListener, error) {
	return a.listenSOCKS(username, password, true, true)
}

func (a *Adapter) listenSOCKS(username, password string, udp, prove bool) (*net.TCPListener, error) {
	if !credential(username) || !credential(password) {
		return nil, errors.New("WG_FLOW_SOCKS_AUTH")
	}
	a.mu.Lock()
	defer a.mu.Unlock()
	if a.closed || a.ctx.Err() != nil {
		return nil, net.ErrClosed
	}
	listener, err := net.ListenTCP("tcp4", &net.TCPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if err != nil {
		return nil, errors.New("WG_FLOW_SOCKS_LISTEN")
	}
	a.servers.Add(1)
	go func() {
		defer a.servers.Done()
		a.serve(listener, username, password, udp, prove)
	}()
	return listener, nil
}

func credential(value string) bool {
	if len(value) < 16 || len(value) > 255 {
		return false
	}
	for _, char := range value {
		if char < '!' || char > '~' {
			return false
		}
	}
	return true
}

func (a *Adapter) serve(listener *net.TCPListener, username, password string, udp, prove bool) {
	ctx, cancel := context.WithCancel(a.ctx)
	stop := context.AfterFunc(ctx, func() { _ = listener.Close() })
	var sessions sync.WaitGroup
	defer func() {
		cancel()
		_ = listener.Close()
		sessions.Wait()
		stop()
	}()
	active := make(chan struct{}, 64)
	for {
		client, err := listener.AcceptTCP()
		if err != nil {
			return
		}
		select {
		case active <- struct{}{}:
			sessions.Add(1)
			go func() {
				defer sessions.Done()
				defer func() { <-active }()
				a.handleSOCKS(ctx, client, username, password, udp, prove)
			}()
		default:
			_ = client.Close()
		}
	}
}

func (a *Adapter) handleSOCKS(ctx context.Context, client *net.TCPConn, username, password string, udp, prove bool) {
	defer client.Close()
	stopClient := context.AfterFunc(ctx, func() { _ = client.Close() })
	defer stopClient()
	if client.SetDeadline(time.Now().Add(4*time.Second)) != nil {
		return
	}
	if prove && !proveFlowIdentity(client, password) {
		return
	}
	reader := varbin.StubReader(client)
	methods, err := socks5.ReadAuthRequest(reader)
	if err != nil {
		return
	}
	var supported bool
	for _, method := range methods.Methods {
		supported = supported || method == socks5.AuthTypeUsernamePassword
	}
	if !supported {
		_ = socks5.WriteAuthResponse(client, socks5.AuthResponse{Method: socks5.AuthTypeNoAcceptedMethods})
		return
	}
	if socks5.WriteAuthResponse(client, socks5.AuthResponse{Method: socks5.AuthTypeUsernamePassword}) != nil {
		return
	}
	auth, err := socks5.ReadUsernamePasswordAuthRequest(reader)
	if err != nil {
		return
	}
	matched := subtle.ConstantTimeCompare([]byte(username), []byte(auth.Username)) &
		subtle.ConstantTimeCompare([]byte(password), []byte(auth.Password))
	if matched != 1 {
		_ = socks5.WriteUsernamePasswordAuthResponse(client, socks5.UsernamePasswordAuthResponse{Status: socks5.UsernamePasswordStatusFailure})
		return
	}
	if socks5.WriteUsernamePasswordAuthResponse(client, socks5.UsernamePasswordAuthResponse{Status: socks5.UsernamePasswordStatusSuccess}) != nil {
		return
	}
	request, err := socks5.ReadRequest(reader)
	if err != nil {
		return
	}
	if request.Command == socks5.CommandUDPAssociate && udp && request.Destination.IsIP() {
		a.associateUDP(ctx, client, request.Destination.AddrPort())
		return
	}
	if request.Command != socks5.CommandConnect || !request.Destination.IsIP() {
		_ = reply(client, socks5.ReplyCodeNotAllowed)
		return
	}
	dialContext, cancel := context.WithTimeout(ctx, 10*time.Second)
	peer, err := a.DialTCP(dialContext, request.Destination.AddrPort())
	cancel()
	if err != nil {
		_ = reply(client, socks5.ReplyCodeHostUnreachable)
		return
	}
	defer peer.Close()
	if client.SetDeadline(time.Now().Add(2*time.Second)) != nil || reply(client, socks5.ReplyCodeSuccess) != nil || client.SetDeadline(time.Time{}) != nil {
		return
	}
	stopPeer := context.AfterFunc(ctx, func() { _ = peer.Close() })
	defer stopPeer()
	done := make(chan struct{})
	go func() {
		defer close(done)
		if _, err := io.Copy(peer, client); err != nil {
			_ = peer.Close()
			return
		}
		_ = peer.CloseWrite()
	}()
	if _, err := io.Copy(client, peer); err != nil {
		_ = client.Close()
	} else {
		_ = client.CloseWrite()
	}
	<-done
}

func proveFlowIdentity(conn net.Conn, key string) bool {
	var challenge [sha256.Size]byte
	if _, err := io.ReadFull(conn, challenge[:]); err != nil {
		return false
	}
	mac := hmac.New(sha256.New, []byte(key))
	_, _ = mac.Write([]byte("mcrf owned socks proof v1"))
	_, _ = mac.Write(challenge[:])
	n, err := conn.Write(mac.Sum(nil))
	return err == nil && n == sha256.Size
}

func reply(client io.Writer, status byte) error {
	return socks5.WriteResponse(client, socks5.Response{ReplyCode: status, Bind: M.Socksaddr{Addr: netip.IPv4Unspecified()}})
}
