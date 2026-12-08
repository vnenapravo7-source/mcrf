package xrayprimary

import (
	"bytes"
	"crypto/ecdsa"
	"crypto/x509"
	"encoding/base64"
	"encoding/pem"
	"errors"
	"strings"
	"time"
)

var errOwnedCA = errors.New("XRAY_OWNED_FIXTURE_CA_REJECTED")

// Scoped directly to this fixture connection. Presence replaces the system
// roots with one private root while leaving ordinary Go TLS validation enabled.
func ownedFixtureTLS(serverName, caDer string) (map[string]any, error) {
	settings := map[string]any{"serverName": serverName}
	if caDer == "" {
		return settings, nil
	}
	if len(caDer) > 3072 {
		return nil, errOwnedCA
	}
	der, err := base64.StdEncoding.Strict().DecodeString(caDer)
	if err != nil || base64.StdEncoding.EncodeToString(der) != caDer {
		return nil, errOwnedCA
	}
	cert, err := x509.ParseCertificate(der)
	if err != nil || !bytes.Equal(cert.Raw, der) || !cert.BasicConstraintsValid || !cert.IsCA ||
		cert.KeyUsage&x509.KeyUsageCertSign == 0 || cert.CheckSignatureFrom(cert) != nil ||
		time.Now().Before(cert.NotBefore) || time.Now().After(cert.NotAfter) {
		return nil, errOwnedCA
	}
	key, ok := cert.PublicKey.(*ecdsa.PublicKey)
	if !ok || key.Curve.Params().BitSize < 256 {
		return nil, errOwnedCA
	}
	certificate := pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der})
	if !x509.NewCertPool().AppendCertsFromPEM(certificate) {
		return nil, errOwnedCA
	}
	settings["disableSystemRoot"] = true
	settings["certificates"] = []any{map[string]any{
		"usage":       "verify",
		"certificate": strings.Split(strings.TrimSpace(string(certificate)), "\n"),
	}}
	return settings, nil
}
