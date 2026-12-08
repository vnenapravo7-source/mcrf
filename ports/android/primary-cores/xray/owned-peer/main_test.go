package main

import (
	"bytes"
	"testing"
)

func TestDNSAnswerAcceptsOnlyOwnedSyntheticQuery(t *testing.T) {
	query := append([]byte{1, 2, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0, 37},
		[]byte("xray-0123456789abcdef0123456789abcdef\x07invalid\x00\x00\x01\x00\x01")...)
	answer := dnsAnswer(query)
	if len(answer) != len(query)+16 || !bytes.Equal(answer[:8], []byte{1, 2, 0x81, 0x80, 0, 1, 0, 1}) ||
		!bytes.Equal(answer[len(answer)-4:], []byte{192, 0, 2, 123}) {
		t.Fatal("owned synthetic reply incompatible with the Android wire fixture")
	}
	query[query[12]+13] = 6
	if dnsAnswer(query) != nil || dnsAnswer(query[:12]) != nil {
		t.Fatal("unrelated DNS query was accepted")
	}
}
