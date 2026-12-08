# Owned LAN Xray traffic fixture

The separately staged version 2 candidate accepts one private CA for its own numeric RFC1918 VLESS endpoint. The existing version 1 candidate retains system trust. The fixture CA is used only for that Xray connection and in the Android runner’s private TLS context. Host and phone trust stores stay untouched.

The PC and isolated Android fixture must share a controlled IPv4 subnet. The fixture application needs existing Android VPN consent and the phone must have no active VPN. Start the peer on the owned PC address in a dedicated terminal. It listens on one LAN TCP port and forwards only the synthetic TCP and UDP DNS destinations to its internal loopback responders.

```powershell
$material = 'D:/MCRF/Work/xray-owned-ca-material'
$pcLanAddress = '<owned PC RFC1918 IPv4 address>'
$peer = 'D:/MCRF/Work/xray-primary-owned-peer-check-0182/xray-owned-peer.exe'
python -B primary-cores/xray/owned-ca/fixture_material.py generate $material --openssl 'C:/Program Files/Git/usr/bin/openssl.exe'
& $peer -listen $pcLanAddress -port 45443 -server-name xray-owned.fixture.test -cert "$material/leaf.pem" -key "$material/leaf.key" -fixture-output "$material/peer.json"
```

In a second terminal, produce the pinned provisioning file after the peer prints `XRAY_OWNED_LAN_PEER_READY`. The two one-day certificate keys and the per-run test credential stay in the private material directory.

```powershell
$material = 'D:/MCRF/Work/xray-owned-ca-material'
$serial = '<approved test device>'
$fixtureHash = (python -B primary-cores/xray/owned-ca/fixture_material.py add-trust $material).Split('=')[1]
$signedHash = (Get-FileHash -LiteralPath '<signed version 2 candidate APK>').Hash.ToLowerInvariant()
@'
import subprocess, sys
with open(sys.argv[1], "rb") as data:
    subprocess.run(["adb", "-s", sys.argv[2], "exec-in",
                    "run-as org.mcrf.client.onboardingfixture sh -c 'umask 077; cat > cache/xray-owned-traffic.json'"],
                   stdin=data, check=True)
'@ | python -B - "$material/xray-owned-traffic.json" $serial
adb -s $serial shell run-as org.mcrf.client.onboardingfixture sha256sum cache/xray-owned-traffic.json
adb -s $serial shell am instrument -w -e apksha256 $signedHash -e abi arm64-v8a -e scenario loader-owned-ca-traffic -e fixturesha256 $fixtureHash org.mcrf.client.onboardingfixture.test/org.mcrf.client.XrayPrimaryModuleInstrumentation
```

Check that the staged file hash equals `$fixtureHash` before running the instrumentation. The isolated host, its instrumentation APK and the candidate must share the same current signer. The run verifies TLS hostname, chain and expected leaf before establishing TUN, then checks an exact TCP challenge and a nonce-bound wire DNS response through the tunnel. Success is `XRAY_PRIMARY_HOST_LOADER_OWNED_CA_TCP_DNS_PASS`.

For the FakeDNS round trip, build the current owned peer and use `loader-owned-ca-fakedns` as the scenario. Also pass `-e fixturesourcesha256` with the staged source digest from `stage/receipt.json` and `-e fixturereceiptsha256` with the SHA-256 of that receipt. The runner requests both A and AAAA over the test TUN and connects to each returned address. The peer admits the TCP test for the exact recovered hostname and returns a nonce-bound response. Success is `XRAY_PRIMARY_OWNED_FAKEDNS_IPV4_IPV6_TCP_PASS`.

To reproduce the native package, run `stage_provider.py <new-lab>/producer`, call that copy of `package_primary.py build` with the pinned upstream and toolchain and the stage path `<new-lab>/stage`, then run `stage_apk.py <new-lab>`. Invoke the staged Gradle root with its own project cache and output directory, setting `-PxrayPrimaryCandidate=true`, `-PxrayCanonicalWorkspace=<canonical MCRF root>`, `-PxrayPrimaryStage=<new-lab>/stage` and `-PxrayPrimaryOutput=<new-lab>/output`. Any newly generated stage requires its own reviewed test-only module pins. No changes to the normal import or engine selection are needed.
