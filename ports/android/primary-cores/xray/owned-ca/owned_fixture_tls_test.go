package xrayprimary

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"encoding/base64"
	"encoding/json"
	"math/big"
	"net"
	"testing"
	"time"

	"github.com/xtls/xray-core/infra/conf"
	xraytls "github.com/xtls/xray-core/transport/internet/tls"
)

func TestOwnedFixturePrivateCAUsesNormalTLSVerification(t *testing.T) {
	const name = "xray-owned.fixture.test"
	now := time.Now()
	ca, caKey := issue(t, &x509.Certificate{
		SerialNumber: big.NewInt(1), IsCA: true, BasicConstraintsValid: true,
		KeyUsage: x509.KeyUsageCertSign, NotBefore: now.Add(-time.Hour), NotAfter: now.Add(time.Hour),
	}, nil, nil)
	otherCA, _ := issue(t, &x509.Certificate{
		SerialNumber: big.NewInt(2), IsCA: true, BasicConstraintsValid: true,
		KeyUsage: x509.KeyUsageCertSign, NotBefore: now.Add(-time.Hour), NotAfter: now.Add(time.Hour),
	}, nil, nil)
	leaf := func(host string, expiry time.Time) (*x509.Certificate, *ecdsa.PrivateKey) {
		return issue(t, &x509.Certificate{
			SerialNumber: big.NewInt(3), DNSNames: []string{host},
			KeyUsage: x509.KeyUsageDigitalSignature, ExtKeyUsage: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},
			NotBefore: now.Add(-time.Hour), NotAfter: expiry,
		}, ca, caKey)
	}
	valid, validKey := leaf(name, now.Add(time.Hour))
	expired, expiredKey := leaf(name, now.Add(-time.Minute))
	for _, test := range []struct {
		label, name string
		root, peer  *x509.Certificate
		key         *ecdsa.PrivateKey
		pass        bool
	}{
		{"owned chain and name", name, ca, valid, validKey, true},
		{"wrong name", "other.fixture.test", ca, valid, validKey, false},
		{"wrong CA", name, otherCA, valid, validKey, false},
		{"expired leaf", name, ca, expired, expiredKey, false},
	} {
		t.Run(test.label, func(t *testing.T) {
			spec, err := ownedFixtureTLS(test.name, base64.StdEncoding.EncodeToString(test.root.Raw))
			if err != nil {
				t.Fatal(err)
			}
			data, err := json.Marshal(spec)
			if err != nil {
				t.Fatal(err)
			}
			var xconf conf.TLSConfig
			if err := json.Unmarshal(data, &xconf); err != nil {
				t.Fatal(err)
			}
			built, err := xconf.Build()
			if err != nil {
				t.Fatal(err)
			}
			client := built.(*xraytls.Config).GetTLSConfig()
			if client.InsecureSkipVerify || client.RootCAs == nil || client.ServerName != test.name {
				t.Fatal("ordinary TLS verification and private trust must remain enabled")
			}
			server := &tls.Config{Certificates: []tls.Certificate{{
				Certificate: [][]byte{test.peer.Raw}, PrivateKey: test.key,
			}}}
			if err := handshake(client, server); (err == nil) != test.pass {
				t.Fatalf("unexpected TLS verification result: %v", err)
			}
		})
	}
	for _, invalid := range []string{"a", base64.StdEncoding.EncodeToString(valid.Raw), " " + base64.StdEncoding.EncodeToString(ca.Raw)} {
		if _, err := ownedFixtureTLS(name, invalid); err != errOwnedCA {
			t.Fatal("malformed or non-CA certificate accepted")
		}
	}
	if settings, err := ownedFixtureTLS(name, ""); err != nil || len(settings) != 1 || settings["serverName"] != name {
		t.Fatal("implicit default trust changed")
	}
}

func issue(t *testing.T, template, issuer *x509.Certificate, issuerKey *ecdsa.PrivateKey) (*x509.Certificate, *ecdsa.PrivateKey) {
	t.Helper()
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	if issuer == nil {
		issuer, issuerKey = template, key
	}
	der, err := x509.CreateCertificate(rand.Reader, template, issuer, &key.PublicKey, issuerKey)
	if err != nil {
		t.Fatal(err)
	}
	cert, err := x509.ParseCertificate(der)
	if err != nil {
		t.Fatal(err)
	}
	return cert, key
}

func handshake(client, server *tls.Config) error {
	a, b := net.Pipe()
	defer a.Close()
	defer b.Close()
	deadline := time.Now().Add(3 * time.Second)
	_ = a.SetDeadline(deadline)
	_ = b.SetDeadline(deadline)
	result := make(chan error, 1)
	go func() { result <- tls.Server(a, server).Handshake() }()
	err := tls.Client(b, client).Handshake()
	if err == nil {
		err = <-result
	}
	return err
}
