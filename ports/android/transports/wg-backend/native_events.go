package wgbackend

import "github.com/sagernet/wireguard-go/device"

// NativeEvents separates fixed log codes from private, in-memory TCP metadata.
// Formatted log arguments and configuration/UAPI output are never forwarded.
type NativeEvents interface {
	Record(code string)
	TcpEstablished(source string, sourcePort int32, destination string, destinationPort int32)
}

func nativeLogger(events NativeEvents) *device.Logger {
	if events == nil {
		return device.NewLogger(device.LogLevelSilent, "")
	}
	record := func(format string, _ ...any) {
		var code string
		switch format {
		case "UDP bind has been updated":
			code = "UDP_BIND_UPDATED"
		case "Unable to update bind: %v":
			code = "UDP_BIND_FAILED"
		case "%v - Sending handshake initiation":
			code = "HANDSHAKE_INIT_SENT"
		case "%v - Received handshake initiation":
			code = "HANDSHAKE_INIT_RECEIVED"
		case "%v - Received handshake response":
			code = "HANDSHAKE_RESPONSE_RECEIVED"
		case "%s - Handshake did not complete after %d seconds, retrying (try %d)":
			code = "HANDSHAKE_TIMEOUT_RETRY"
		case "%s - Handshake did not complete after %d attempts, giving up":
			code = "HANDSHAKE_TIMEOUT_GIVE_UP"
		case "%v - Failed to send handshake initiation: %v", "%v - Failed to send handshake response: %v":
			code = "HANDSHAKE_SEND_FAILED"
		case "Failed to write packets to TUN device: %v":
			code = "TUN_WRITE_FAILED"
		case "Failed to read packet from TUN device: %v":
			code = "TUN_READ_FAILED"
		default:
			return
		}
		events.Record(code)
	}
	return &device.Logger{Verbosef: record, Errorf: record}
}
