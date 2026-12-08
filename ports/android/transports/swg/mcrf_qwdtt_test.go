// SPDX-License-Identifier: GPL-3.0-or-later
package main
import("encoding/json";"os";"path/filepath";"testing";"fmt")

func TestMcrfQwdttBridgeVkAuth(t *testing.T) {
	config := bridgeConfig{
		Peer: "127.0.0.1:56003", Password: "fixture", Hashes: []string{"fixture-call-0123456789abcdef"},
		Listen: "127.0.0.1:22001", SOCKS: "127.0.0.1:22002", SOCKSUser: "fixture", SOCKSPass: "fixture", DeviceID: "fixture-device",
	}
	for _, tc := range []struct {
		name, mode, want, wantError, foreground string
		probe bool
	}{
		{name: "old config", want: "anonymous"},
		{name: "explicit anonymous", mode: "anonymous", want: "anonymous"},
		{name: "explicit account", mode: "account", want: "account"},
		{name: "account probe", mode: "account", probe: true, wantError: "MCRF_QWDTT_VK_ACCOUNT_BRIDGE_1: VK account authorization is unavailable for native probes"},
		{name: "foreground account probe", mode: "account", probe: true, foreground: "1", want: "account"},
		{name: "invalid foreground value", mode: "account", probe: true, foreground: "true", wantError: "MCRF_QWDTT_VK_ACCOUNT_BRIDGE_1: VK account authorization is unavailable for native probes"},
		{name: "unknown mode", mode: "auto", wantError: "invalid VK authentication mode"},
	} {
		t.Run(tc.name, func(t *testing.T) {
			t.Setenv(mcrfForegroundProbeEnv,tc.foreground)
			config.VKAuth, config.ProbeOnly = tc.mode, tc.probe
			data, err := json.Marshal(config)
			if err != nil {
				t.Fatal(err)
			}
			path := filepath.Join(t.TempDir(), "config.json")
			if err := os.WriteFile(path, data, 0600); err != nil {
				t.Fatal(err)
			}
			got, err := readBridgeConfig(path)
			if tc.wantError != "" {
				if err == nil || err.Error() != tc.wantError {
					t.Errorf("error = %v, want %q", err, tc.wantError)
				}
				return
			}
			if err != nil {
				t.Fatal(err)
			}
			if got.VKAuth != tc.want {
				t.Errorf("VK auth mode = %q, want %q", got.VKAuth, tc.want)
			}
		})
	}
}

func TestMcrfAccountTurnResponsesStayWithThePendingCall(t *testing.T) {
	left, leader, err := acquireAccountTurnWaiter("fixture-left")
	if err != nil { t.Fatal(err) }
	defer releaseAccountTurnWaiter("fixture-left", left)
	shared, otherLeader, err := acquireAccountTurnWaiter("fixture-left")
	if err != nil { t.Fatal(err) }
	defer releaseAccountTurnWaiter("fixture-left", shared)
	right, _, err := acquireAccountTurnWaiter("fixture-right")
	if err != nil { t.Fatal(err) }
	defer releaseAccountTurnWaiter("fixture-right", right)
	defer invalidateInjectedTurnCreds("fixture-left")
	if !leader || otherLeader || shared != left || deliverAccountTurnResult("", left.nonce, turnCredsPayload{}) {
		t.Fatal("same call must share its waiter and cancellation needs an owner")
	}
	val := turnCredsPayload{User: "fixture", Pass: "fixture", URLs: []string{"192.0.2.1:3478"}}
	if deliverAccountTurnResult("unsolicited", left.nonce, val) || deliverAccountTurnResult("fixture-left", right.nonce, val) ||
		!deliverAccountTurnResult("fixture-left", left.nonce, val) {
		t.Fatal("unexpected account result admitted or expected result rejected")
	}
	select {
	case <-left.done:
	default:
		t.Fatal("matching waiter did not complete")
	}
	select {
	case <-right.done:
		t.Fatal("a result for another call was delivered")
	default:
	}
	if _, _, _, ok := getInjectedTurnCreds("unsolicited"); ok {
		t.Fatal("unrequested credentials were cached")
	}
	invalidateInjectedTurnCreds("fixture-left")
	retry, newLeader, err := acquireAccountTurnWaiter("fixture-left")
	if err != nil { t.Fatal(err) }
	defer releaseAccountTurnWaiter("fixture-left", retry)
	if !newLeader || retry.nonce == left.nonce || deliverAccountTurnResult("fixture-left", left.nonce, val) {
		t.Fatal("a response from an earlier request satisfied a new request for the same call")
	}
}

func TestMcrfQwdttGuestRefusalIsTerminalForThatCall(t *testing.T) {
	response := map[string]interface{}{"error": map[string]interface{}{
		"error_code": float64(980),
		"error_msg": "fixture-private-provider-text",
	}}
	denial := fatalCallError(response)
	if denial == nil || denial.Code != 980 || denial.Message != "Call requires auth: anonymous calls are disabled" {
		t.Fatal("explicit VK guest refusal must terminate the call with a fixed reason")
	}
}

func TestMcrfSixCallBridge(t *testing.T){
 hashes:=[]string{"fixture-call-1-0123456789abcdef","fixture-call-2-0123456789abcdef","fixture-call-3-0123456789abcdef","fixture-call-4-0123456789abcdef","fixture-call-5-0123456789abcdef","fixture-call-6-0123456789abcdef"}
 c:=bridgeConfig{Peer:"127.0.0.1:56003",Password:"fixture password",Hashes:hashes,Mode:"raw",Workers:162,DeviceID:"fixture-device",Listen:"127.0.0.1:22001",SOCKS:"127.0.0.1:22002",SOCKSUser:"user",SOCKSPass:"pass"}
 path:=filepath.Join(t.TempDir(),"config.json");b,_:=json.Marshal(c);if e:=os.WriteFile(path,b,0600);e!=nil{t.Fatal(e)}
 parsed,e:=readBridgeConfig(path);if e!=nil||len(parsed.Hashes)!=6||parsed.Workers!=162{t.Fatalf("six-call profile: %v",e)}
 c.Workers=18;c.Hashes=nil;for i:=0;i<64;i++{c.Hashes=append(c.Hashes,fmt.Sprintf("fixture-call-%d-0123456789abcdef",i))};b,_=json.Marshal(c);os.WriteFile(path,b,0600)
 parsed,e=readBridgeConfig(path);if e!=nil||len(parsed.Hashes)!=64||parsed.Workers!=18{t.Fatalf("full reserve pool lost: %v",e)}
 c.Hashes=append(c.Hashes,"fixture-call-65-0123456789abcdef");b,_=json.Marshal(c);os.WriteFile(path,b,0600)
 if parsed,e=readBridgeConfig(path);e!=nil||len(parsed.Hashes)!=65{t.Fatal("reserve pool truncated")}
}
func TestMcrfQwdttExtendedHashPool(t *testing.T){
 c:=bridgeConfig{Peer:"127.0.0.1:56003",Password:"fixture",Mode:"raw",Workers:18,DeviceID:"fixture-device",Listen:"127.0.0.1:22001",SOCKS:"127.0.0.1:22002",SOCKSUser:"user",SOCKSPass:"pass"}
 for i:=0;i<80;i++{c.Hashes=append(c.Hashes,fmt.Sprintf("fixture-call-%d-0123456789abcdef",i))}
 path:=filepath.Join(t.TempDir(),"config.json");data,_:=json.Marshal(c)
 if e:=os.WriteFile(path,data,0600);e!=nil{t.Fatal(e)}
 got,e:=readBridgeConfig(path);if e!=nil||len(got.Hashes)!=80||got.Hashes[79]!=c.Hashes[79]{t.Fatalf("extended pool lost: %v",e)}
}
