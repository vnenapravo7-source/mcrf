"""Run the isolated Android native-Xray test against a private, deny-by-default peer.

Install the matching debug fixture and AndroidTest APKs, grant normal Android VPN
consent, and provision a verified receipt for the signed native Xray module.
Run --primary xray-primary --standalone with sing-box absent, then install the
matching signed sing-box module and run once for each --primary choice.
The host Xray CLI and Android fixture need no public DNS or HTTPS for this test.
"""

import argparse
import contextlib
import http.server
import ipaddress
import json
import pathlib
import secrets
import socketserver
import ssl
import struct
import subprocess
import sys
import tempfile
import threading
import uuid


ENDPOINTS = {
    "www.google.com": "10.77.0.10",
    "www.cloudflare.com": "10.77.0.11",
    "www.gstatic.com": "10.77.0.12",
}
RESOLVER = "10.77.0.53"
PEER_NAME = "peer.owned-vpn.test"
APP = "org.mcrf.client.onboardingfixture"
INSTRUMENTATION = APP + ".test/org.mcrf.client.SubscriptionNetworkInstrumentation"
CA_FILE = "cache/primary-backup-lab-ca.pem"


class LabDns(socketserver.BaseRequestHandler):
    def handle(self):
        request, socket = self.request
        if len(request) < 17 or request[4:6] != b"\x00\x01":
            return
        offset = 12
        labels = []
        while offset < len(request):
            length = request[offset]
            offset += 1
            if length == 0:
                break
            if length > 63 or offset + length > len(request):
                return
            labels.append(request[offset:offset + length].lower())
            offset += length
        if offset + 4 > len(request):
            return
        query_type, query_class = struct.unpack_from("!HH", request, offset)
        if query_class != 1:
            return
        name = b".".join(labels).decode("ascii", errors="replace")
        address = ENDPOINTS.get(name)
        if address:
            print(f"Owned DNS: {name} type={query_type}", flush=True)
        answer = b""
        if address and query_type == 1:
            answer = b"\xc0\x0c" + struct.pack("!HHIH", 1, 1, 0, 4) + ipaddress.IPv4Address(address).packed
        flags = 0x8180 if address else 0x8183
        header = request[:2] + struct.pack("!5H", flags, 1, int(bool(answer)), 0, 0)
        socket.sendto(header + request[12:offset + 4] + answer, self.client_address)


class LabHttps(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        self.respond()

    def do_HEAD(self):
        self.respond()

    def respond(self):
        host = self.headers.get("Host")
        if host not in ENDPOINTS or getattr(self.connection, "lab_sni", None) != host:
            status = 400
        elif host == "www.gstatic.com" and self.path == "/generate_204":
            status = 204
        elif host != "www.gstatic.com" and self.path == "/":
            status = 200
        else:
            status = 404
        print(f"Owned HTTPS: {host if host in ENDPOINTS else 'invalid-host'} {status}", flush=True)
        self.send_response(status)
        self.send_header("Content-Length", "0")
        self.end_headers()

    def log_message(self, *_):
        pass


class TlsLabServer(http.server.ThreadingHTTPServer):
    def __init__(self, address, tls, *, report_tls_errors=True):
        super().__init__(address, LabHttps)
        self.tls = tls
        self.report_tls_errors = report_tls_errors

    def process_request_thread(self, request, client_address):
        try:
            request.settimeout(8)
            with self.tls.wrap_socket(request, server_side=True) as secure:
                super().process_request_thread(secure, client_address)
        except ssl.SSLError as error:
            if self.report_tls_errors:
                print(f"Owned HTTPS TLS error: {error.reason}", flush=True)
            request.close()
        except OSError:
            request.close()


def serve(stack, server):
    stack.enter_context(server)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    stack.callback(server.shutdown)
    return server.server_address[1]


def reality_keys(xray):
    output = subprocess.check_output([xray, "x25519"], text=True)
    fields = dict(line.split(":", 1) for line in output.splitlines() if ":" in line)
    private = next((value.strip() for key, value in fields.items() if key.lower() == "privatekey"), "")
    public = next((value.strip() for key, value in fields.items()
                   if key.lower() in {"publickey", "password", "password (publickey)"}), "")
    if len(private) != 43 or len(public) != 43:
        raise RuntimeError("The supplied Xray CLI did not provide an X25519 key pair")
    return private, public


def peer_config(bind_host, peer_port, decoy_port, socks_port, dns_port, client, private, short_id):
    def route(network, port, tag, *, ip=None, domains=None):
        value = {"type": "field", "network": network, "port": port, "outboundTag": tag}
        value.update({"ip": ip} if ip else {"domain": domains})
        return value

    return {
        "log": {"loglevel": "warning"},
        "inbounds": [{"listen": bind_host, "port": peer_port, "protocol": "vless",
                      "settings": {"decryption": "none", "clients": [{"id": client}]},
                      "streamSettings": {"network": "raw", "security": "reality",
                                         "realitySettings": {
                                             "target": f"127.0.0.1:{decoy_port}", "serverNames": [PEER_NAME],
                                             "privateKey": private, "shortIds": [short_id],
                                         }}}],
        "outbounds": [
            {"tag": "drop", "protocol": "blackhole"},
            {"tag": "gate", "protocol": "socks", "settings": {"servers": [{"address": "127.0.0.1", "port": socks_port}]}},
            {"tag": "dns", "protocol": "freedom", "settings": {"redirect": f"127.0.0.1:{dns_port}", "finalRules": [
                {"action": "allow", "network": "udp", "port": str(dns_port), "ip": ["127.0.0.1/32"]},
                {"action": "block"},
            ]}},
        ],
        "routing": {"domainStrategy": "AsIs", "rules": [
            route("udp", 53, "dns", ip=[RESOLVER]),
            route("tcp", 443, "gate", ip=list(ENDPOINTS.values())),
            route("tcp", 443, "gate", domains=["full:" + host for host in ENDPOINTS]),
        ]},
    }


def main():
    sys.stdout.reconfigure(errors="backslashreplace")
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--xray", required=True)
    parser.add_argument("--openssl", required=True)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--device-host", default="10.0.2.2", help="private address the device uses to reach this host")
    parser.add_argument("--bind-host", default="127.0.0.1")
    parser.add_argument("--peer-port", type=int, default=45443)
    parser.add_argument("--gate-port", type=int, default=45444, help="loopback SOCKS port on the emulator")
    parser.add_argument("--primary", choices=["singbox", "xray-primary"], default="singbox")
    parser.add_argument("--standalone", action="store_true", help="require sing-box absent and test native Xray only")
    args = parser.parse_args()
    if not args.serial.startswith("emulator-"):
        parser.error("The lab requires a disposable emulator")
    device_host = ipaddress.IPv4Address(args.device_host)
    if device_host not in ipaddress.IPv4Network("10.0.0.0/8"):
        parser.error("Use a private emulator host address in 10/8")
    if args.bind_host != "127.0.0.1":
        parser.error("The lab peer and HTTPS responder must stay on the host loopback interface")
    if args.standalone and args.primary != "xray-primary":
        parser.error("Standalone mode requires --primary xray-primary")
    adb = [args.adb, "-s", args.serial]
    with contextlib.ExitStack() as stack:
        directory = pathlib.Path(stack.enter_context(tempfile.TemporaryDirectory(prefix="mcrf-xray-failover-")))
        ca = directory / "ca.pem"
        ca_key = directory / "ca-key.pem"
        subprocess.run([args.openssl, "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "1",
                        "-keyout", str(ca_key), "-out", str(ca), "-subj", "/CN=MCRF isolated fixture CA",
                        "-addext", "basicConstraints=critical,CA:TRUE",
                        "-addext", "keyUsage=critical,keyCertSign,cRLSign"],
                       check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        certificate = directory / "lab.pem"
        key = directory / "lab-key.pem"
        request = directory / "lab.csr"
        extensions = directory / "leaf.ext"
        extensions.write_text("basicConstraints=critical,CA:FALSE\nkeyUsage=digitalSignature,keyEncipherment\n"
                              "extendedKeyUsage=serverAuth\nsubjectAltName=" +
                              ",".join("DNS:" + host for host in [*ENDPOINTS, PEER_NAME]) + "\n", encoding="ascii")
        subprocess.run([args.openssl, "req", "-new", "-newkey", "rsa:2048", "-nodes", "-keyout", str(key),
                        "-out", str(request), "-subj", "/CN=MCRF isolated fixture"],
                       check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        subprocess.run([args.openssl, "x509", "-req", "-in", str(request), "-CA", str(ca), "-CAkey", str(ca_key),
                        "-CAcreateserial", "-days", "1", "-extfile", str(extensions), "-out", str(certificate)],
                       check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        tls.load_cert_chain(certificate, key)
        tls.set_alpn_protocols(["http/1.1"])
        tls.set_servername_callback(lambda connection, host, _: setattr(connection, "lab_sni", host))
        origin_port = serve(stack, TlsLabServer((args.bind_host, 0), tls))
        decoy = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        decoy.minimum_version = ssl.TLSVersion.TLSv1_3
        decoy.load_cert_chain(certificate, key)
        decoy.set_alpn_protocols(["h2", "http/1.1"])
        decoy_port = serve(stack, TlsLabServer(("127.0.0.1", 0), decoy, report_tls_errors=False))
        dns_port = serve(stack, socketserver.ThreadingUDPServer(("127.0.0.1", 0), LabDns))
        forward = subprocess.check_output(adb + ["forward", "tcp:0", f"tcp:{args.gate_port}"], text=True).strip()
        stack.callback(subprocess.run, adb + ["forward", "--remove", f"tcp:{forward}"], check=False)
        subprocess.run(adb + ["shell", "-T", f"run-as {APP} sh -c 'umask 077; cat > {CA_FILE}'"],
                       input=ca.read_bytes(), check=True)
        stack.callback(subprocess.run, adb + ["shell", "run-as", APP, "rm", "-f", CA_FILE], check=False)
        private, public = reality_keys(args.xray)
        client = str(uuid.uuid4())
        short_id = secrets.token_hex(8)
        config = directory / "peer.json"
        config.write_text(json.dumps(peer_config(args.bind_host, args.peer_port, decoy_port,
                                                int(forward), dns_port, client, private, short_id)), encoding="utf-8")
        subprocess.run([args.xray, "run", "-test", "-config", str(config)], check=True)
        peer = stack.enter_context(subprocess.Popen([args.xray, "run", "-config", str(config)]))
        stack.callback(peer.terminate)
        options = {
            "mode": "primary-backup-traffic", "lab_vless": "true", "lab_primary": args.primary,
            "lab_standalone": str(args.standalone).lower(), "relay_host": args.device_host,
            "relay_port": args.peer_port, "gate_port": args.gate_port, "lab_origin_ip": args.device_host,
            "lab_origin_port": origin_port, "lab_dns_ip": RESOLVER, "lab_google_ip": ENDPOINTS["www.google.com"],
            "lab_cloudflare_ip": ENDPOINTS["www.cloudflare.com"], "lab_startup_ip": ENDPOINTS["www.gstatic.com"],
            "lab_client_id": client, "lab_reality_key": public, "lab_reality_short_id": short_id,
        }
        command = adb + ["shell", "am", "instrument", "-w"]
        for name, value in options.items():
            command.extend(["-e", name, str(value)])
        result = subprocess.run(command + [INSTRUMENTATION], capture_output=True, encoding="utf-8", timeout=240, check=True)
        print(result.stdout, end="")
        if "INSTRUMENTATION_CODE: -1" not in result.stdout or "INSTRUMENTATION_RESULT: result=PASS:" not in result.stdout:
            raise SystemExit("The Android runtime assertion failed")


if __name__ == "__main__":
    main()
