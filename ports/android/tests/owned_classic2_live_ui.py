"""Run the Classic 2.0 UI fixture with two private Trojan peers and a traced origin."""

import argparse
from collections import Counter
from contextlib import ExitStack
import hashlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import ipaddress
from pathlib import Path
import re
import secrets
import socket
import socketserver
import ssl
import struct
import subprocess
import tempfile

from owned_trojan_route_chain import TIMEOUT, Trace, TrojanPeer, create_tls, listen_port, read_exact, relay, serving


THEMES = ("terminal", "brutalist", "swiss")
RUNNER = "org.mcrf.client.onboardingfixture.test/org.mcrf.client.DecemberVisualStandInstrumentation"


class OriginHandler(BaseHTTPRequestHandler):
    def handle_origin(self, send_body):
        path = self.path
        if path not in self.server.allowed:
            self.send_error(404)
            return
        self.server.trace.observe("origin", path, self.client_address)
        is_probe = path.endswith("/ping")
        body = b"" if is_probe else path.encode("ascii")
        self.send_response(204 if is_probe else 200)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        if send_body:
            self.wfile.write(body)

    def do_GET(self):
        self.handle_origin(True)

    def do_HEAD(self):
        self.handle_origin(False)

    def log_message(self, *_args):
        pass


class ObservedTrojanHandler(socketserver.BaseRequestHandler):
    def handle(self):
        peer = self.server
        self.request.settimeout(TIMEOUT)
        step = "tls"
        try:
            with peer.tls.wrap_socket(self.request, server_side=True) as connection:
                peer.trace.observe(peer.name, "tls", self.client_address)
                step = "auth"
                password = hashlib.sha224(peer.password.encode()).hexdigest().encode()
                if not secrets.compare_digest(read_exact(connection, 56), password):
                    peer.trace.observe(peer.name, "bad-auth", self.client_address)
                    return
                step = "request"
                header = read_exact(connection, 4)
                if header[:3] != b"\r\n\x01":
                    peer.trace.observe(peer.name, "unsupported-command", self.client_address)
                    return
                if header[3] == 1:
                    host = socket.inet_ntoa(read_exact(connection, 4))
                elif header[3] == 3:
                    host = read_exact(connection, read_exact(connection, 1)[0]).decode("ascii")
                else:
                    peer.trace.observe(peer.name, "unsupported-address", self.client_address)
                    return
                port = struct.unpack("!H", read_exact(connection, 2))[0]
                delimiter = read_exact(connection, 2) == b"\r\n"
                if not delimiter or (host, port) not in peer.allowed:
                    known_host = any(host == owned_host for owned_host, _ in peer.allowed)
                    known_port = any(port == owned_port for _, owned_port in peer.allowed)
                    target = "public-control" if host == "www.gstatic.com" else "owned-host" if known_host else "different-host"
                    ports = sorted(owned_port for _, owned_port in peer.allowed)
                    reason = f"destination-blocked/{target}/port={port}/allowed-ports={ports}/expected-port={known_port}/delimiter={delimiter}"
                    peer.trace.observe(peer.name, reason, self.client_address)
                    if known_host:
                        print(f"{peer.name}: {reason}", flush=True)
                    return
                peer.trace.observe(peer.name, "accepted", self.client_address, port)
                step = "relay"
                with socket.create_connection((host, port), timeout=TIMEOUT) as upstream:
                    peer.trace.observe(peer.name, "dialed", upstream.getsockname(), port)
                    relay(connection, upstream)
        except ssl.SSLError as error:
            peer.trace.observe(peer.name, f"{step}-{error.reason}", self.client_address)
        except (OSError, EOFError, UnicodeError) as error:
            peer.trace.observe(peer.name, f"{step}-{type(error).__name__}", self.client_address)


class ObservedTrojanPeer(TrojanPeer):
    def __init__(self, *args):
        super().__init__(*args)
        self.RequestHandlerClass = ObservedTrojanHandler

    def get_request(self):
        connection, address = super().get_request()
        self.trace.observe(self.name, "tcp", address)
        return connection, address


def receipts(trace, prefix, require_all):
    tracked = trace.snapshot()
    proxy_by_peer_address = {event[2]: event[0] for event in tracked if event[1] == "dialed"}
    origins = [(event[1], proxy_by_peer_address.get(event[2])) for event in tracked if event[0] == "origin"]
    report = []
    for theme in THEMES:
        used_beta = (f"{prefix}/traffic-{theme}", "beta") in origins
        if require_all and not used_beta:
            raise RuntimeError(f"{theme} traffic did not use Beta")
        report.append(f"{theme}: nonce-bearing VPN traffic through Beta: {used_beta}")
    for peer in ("alpha", "beta"):
        tcp = sum(event[:2] == (peer, "tcp") for event in tracked)
        auth = sum(event[:2] == (peer, "accepted") for event in tracked)
        count = origins.count((f"{prefix}/ping", peer))
        if require_all and count < len(THEMES):
            raise RuntimeError(f"Only {count} origin-backed probes reached the owned origin via {peer}")
        report.append(f"{peer}: {tcp} TCP, {auth} authenticated, {count} origin-backed requests to the measure endpoint")
        steps = Counter(event[1] for event in tracked if event[0] == peer)
        report.append(f"{peer} observed stages: " + ", ".join(f"{step} ({n})" for step, n in sorted(steps.items())))
    return "\n".join(report) + "\n"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", required=True, type=Path)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--host", required=True, type=ipaddress.IPv4Address)
    parser.add_argument("--openssl", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--default-deadline", action="store_true", help="Use the app's default seven-second limit")
    args = parser.parse_args()
    if not re.fullmatch(r"emulator-\d+", args.serial):
        parser.error("The Classic 2.0 live fixture requires an isolated Android emulator")
    private_networks = ("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16")
    if not any(args.host in ipaddress.ip_network(block) for block in private_networks):
        parser.error("Use the host's private IPv4 interface")
    host = str(args.host)
    args.output.mkdir(parents=True, exist_ok=True)
    adb = [str(args.adb), "-s", args.serial]
    subprocess.run(adb + ["get-state"], check=True, timeout=10)
    prefix = "/" + secrets.token_hex(16)
    trace = Trace()
    with tempfile.TemporaryDirectory(prefix="tls-", dir=args.output) as directory, ExitStack() as stack:
        tls, _ = create_tls(args.openssl, Path(directory), host)
        origin = ThreadingHTTPServer((host, 0), OriginHandler)
        origin.trace = trace
        origin.allowed = {f"{prefix}/ping", *(f"{prefix}/traffic-{theme}" for theme in THEMES)}
        stack.enter_context(serving(origin))
        origin_port = listen_port(origin)
        peers = [stack.enter_context(serving(ObservedTrojanPeer(name, tls, [origin_port], trace,
                 host, f"classic2-owned-{index}"))) for index, name in enumerate(("alpha", "beta"))]
        print(f"Owned probe origin on port {origin_port}", flush=True)
        command = adb + ["shell", "am", "instrument", "-w", "-r", "-e", "mode", "live-classic2",
                         "-e", "origin", f"http://{host}:{origin_port}{prefix}/ping",
                         "-e", "aPort", str(listen_port(peers[0])), "-e", "bPort", str(listen_port(peers[1]))]
        if args.default_deadline:
            command.extend(["-e", "defaultDeadline", "true"])
        command.append(RUNNER)
        run = subprocess.run(command, capture_output=True, encoding="utf-8", errors="replace", timeout=280)
        output = run.stdout + run.stderr
        (args.output / "android.txt").write_text(output, encoding="utf-8")
        print(output, end="")
        passed = run.returncode == 0 and "INSTRUMENTATION_CODE: -1" in output
        observed = receipts(trace, prefix, require_all=False)
        (args.output / "host.txt").write_text(observed, encoding="utf-8")
        print(observed, end="")
        if not passed:
            raise RuntimeError("Android fixture failed")
        receipts(trace, prefix, require_all=True)


if __name__ == "__main__":
    main()
