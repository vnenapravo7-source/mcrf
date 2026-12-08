#!/usr/bin/env python3
"""Loopback-only native sing-box check for A → B routing and closed failure.

The Android JVM test verifies that the app emits this outbound topology. This
fixture runs the actual native dialer with owned HTTPS and Trojan peers. It
does not claim Android TUN, physical-network, or APK/module acceptance.
"""

import argparse
import base64
from contextlib import ExitStack, contextmanager
import hashlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import ipaddress
import json
from pathlib import Path
import secrets
import select
import socket
import socketserver
import ssl
import struct
import subprocess
import tempfile
import threading
import time

HOST = "127.0.0.1"
TIMEOUT = 4


def read_exact(connection, size):
    data = bytearray()
    while len(data) < size:
        chunk = connection.recv(size - len(data))
        if not chunk:
            raise EOFError("peer closed the connection")
        data.extend(chunk)
    return bytes(data)


def listen_port(server):
    return server.server_address[1]


def expect(condition, message):
    if not condition:
        raise AssertionError(message)


@contextmanager
def serving(server):
    thread = threading.Thread(target=server.serve_forever, kwargs={"poll_interval": 0.05}, daemon=True)
    thread.start()
    try:
        yield server
    finally:
        server.shutdown()
        server.server_close()
        thread.join(TIMEOUT)


class Trace:
    def __init__(self):
        self._events = []
        self._lock = threading.Lock()

    def observe(self, *event):
        with self._lock:
            self._events.append(event)

    def snapshot(self):
        with self._lock:
            return list(self._events)


def relay(tls_connection, upstream):
    connections = [tls_connection, upstream]
    deadline = time.monotonic() + TIMEOUT
    while time.monotonic() < deadline:
        if tls_connection.pending():
            readable = [tls_connection]
        else:
            readable, _, _ = select.select(connections, [], [], 0.1)
        for source in readable:
            message = source.recv(16384)
            if not message:
                return
            target = upstream if source is tls_connection else tls_connection
            target.sendall(message)


class TrojanHandler(socketserver.BaseRequestHandler):
    def handle(self):
        self.request.settimeout(TIMEOUT)
        try:
            with self.server.tls.wrap_socket(self.request, server_side=True) as connection:
                expected = hashlib.sha224(self.server.password.encode()).hexdigest().encode()
                if not secrets.compare_digest(read_exact(connection, 56), expected):
                    return
                if read_exact(connection, 4) != b"\r\n\x01\x01":
                    return
                host = socket.inet_ntoa(read_exact(connection, 4))
                port = struct.unpack("!H", read_exact(connection, 2))[0]
                if read_exact(connection, 2) != b"\r\n" or (host, port) not in self.server.allowed:
                    return
                self.server.trace.observe(self.server.name, "accepted", self.client_address, port)
                with socket.create_connection((host, port), timeout=TIMEOUT) as upstream:
                    self.server.trace.observe(self.server.name, "dialed", upstream.getsockname(), port)
                    self.server.trace.observe(
                        self.server.name, "relay", self.client_address, port, upstream.getsockname()
                    )
                    relay(connection, upstream)
        except (OSError, EOFError):
            # Connection refusal and TLS shutdown are exercised deliberately.
            return


class TrojanPeer(socketserver.ThreadingTCPServer):
    daemon_threads = True

    def __init__(self, name, tls, allowed, trace, host=HOST, password=None):
        self.name = name
        self.tls = tls
        self.allowed = {(host, port) for port in allowed}
        self.trace = trace
        self.password = password or secrets.token_hex(16)
        super().__init__((host, 0), TrojanHandler)

    def outbound(self, certificate, detour=None):
        node = {
            "type": "trojan", "tag": self.name, "password": self.password,
            "server": HOST, "server_port": listen_port(self),
            "tls": {"enabled": True, "server_name": HOST, "certificate_path": str(certificate)},
        }
        if detour is not None:
            node["detour"] = detour
        return node


class OriginHandler(BaseHTTPRequestHandler):
    def do_GET(self):
        self.server.trace.observe("https", self.path, self.client_address, listen_port(self.server))
        marker = self.path.encode()
        self.send_response(200)
        self.send_header("Content-Length", str(len(marker)))
        self.end_headers()
        self.wfile.write(marker)

    def log_message(self, *_args):
        pass


class Origin(ThreadingHTTPServer):
    daemon_threads = True

    def __init__(self, tls, trace, host=HOST):
        self.tls = tls
        self.trace = trace
        super().__init__((host, 0), OriginHandler)

    def process_request_thread(self, request, client_address):
        # Bound TLS I/O before a peer can occupy a request thread on the QA interface.
        try:
            request.settimeout(TIMEOUT)
            with self.tls.wrap_socket(request, server_side=True) as secure:
                self.finish_request(secure, client_address)
        except (OSError, EOFError):
            pass
        finally:
            request.close()


def unused_port():
    with socket.socket() as listener:
        listener.bind((HOST, 0))
        return listener.getsockname()[1]


@contextmanager
def dispatcher(binary, directory, certificate, a, b, chain_port, direct_port):
    proxy_port = unused_port()
    config = {
        "outbounds": [{"type": "direct", "tag": "direct"}, a.outbound(certificate), b.outbound(certificate, a.name)],
        "inbounds": [{"type": "socks", "tag": "fixture", "listen": HOST, "listen_port": proxy_port}],
        "route": {
            "final": a.name,
            "rules": [
                {"port": [chain_port], "action": "route", "outbound": b.name},
                {"port": [direct_port], "action": "route", "outbound": "direct"},
            ],
        },
    }
    config_path = directory / "dispatcher.json"
    config_path.write_text(json.dumps(config), encoding="utf-8")
    with (directory / "dispatcher.log").open("w+b") as log:
        child = subprocess.Popen([str(binary), "run", "-c", str(config_path)], stdout=log, stderr=subprocess.STDOUT)
        try:
            deadline = time.monotonic() + TIMEOUT
            while True:
                if child.poll() is not None:
                    log.seek(0)
                    lines = log.read().decode(errors="replace").splitlines()
                    raise RuntimeError(lines[-1] if lines else f"native dispatcher exited with code {child.returncode}")
                try:
                    with socket.create_connection((HOST, proxy_port), timeout=0.2):
                        break
                except OSError:
                    if time.monotonic() >= deadline:
                        raise TimeoutError("native fixture dispatcher was not ready")
                    time.sleep(0.03)
            yield proxy_port
        finally:
            child.terminate()
            try:
                child.wait(timeout=TIMEOUT)
            except subprocess.TimeoutExpired:
                child.kill()
                child.wait(timeout=TIMEOUT)


def request(proxy_port, origin_port, path, tls):
    with socket.create_connection((HOST, proxy_port), timeout=TIMEOUT) as proxy:
        proxy.sendall(b"\x05\x01\x00")
        expect(read_exact(proxy, 2) == b"\x05\x00", "fixture SOCKS greeting failed")
        proxy.sendall(b"\x05\x01\x00\x01" + socket.inet_aton(HOST) + struct.pack("!H", origin_port))
        version, status, reserved, address_type = read_exact(proxy, 4)
        expect(version == 5 and reserved == 0, "invalid fixture SOCKS response")
        if status:
            raise ConnectionError("fixture SOCKS connection was refused")
        length = {1: 4, 4: 16}.get(address_type)
        if address_type == 3:
            length = read_exact(proxy, 1)[0]
        expect(length is not None, "unknown fixture SOCKS address type")
        read_exact(proxy, length + 2)
        with tls.wrap_socket(proxy, server_hostname=HOST) as connection:
            connection.sendall(f"GET {path} HTTP/1.1\r\nHost: {HOST}\r\nConnection: close\r\n\r\n".encode())
            reply = bytearray()
            while chunk := connection.recv(4096):
                reply.extend(chunk)
        expect(reply.startswith(b"HTTP/1.0 200") and reply.endswith(path.encode()), "incorrect HTTPS origin response")


def must_fail(proxy, destination, path, tls):
    try:
        request(proxy, destination, path, tls)
    except (OSError, EOFError):
        return
    raise AssertionError("HTTPS unexpectedly succeeded with an unavailable chain leg")


def prove_flow(trace, a, b, chained, direct, default, prefix=""):
    events = trace.snapshot()
    a_to_b = [event[2] for event in events if event[:2] == (a.name, "dialed") and event[3] == listen_port(b)]
    b_inbound = [event[2] for event in events if event[:2] == (b.name, "accepted")]
    b_to_origin = [event[2] for event in events if event[:2] == (b.name, "dialed")]
    chained_origin = [event[2] for event in events if event[:2] == ("https", f"{prefix}/chain")]
    default_a = [event[2] for event in events if event[:2] == (a.name, "dialed") and event[3] == listen_port(default)]
    default_origin = [event[2] for event in events if event[:2] == ("https", f"{prefix}/default")]
    direct_origin = [event[2] for event in events if event[:2] == ("https", f"{prefix}/direct")]
    expect(len(a_to_b) == 1 and a_to_b == b_inbound, "B did not receive the connection dialed by A")
    expect(len(b_to_origin) == 1 and b_to_origin == chained_origin, "HTTPS did not exit from B")
    expect(len(default_a) == 1 and default_a == default_origin, "unmatched HTTPS did not exit from A")
    expect(len(direct_origin) == 1 and all(event[0] == "https" or event[3] != listen_port(direct) for event in events),
           "Direct HTTPS unexpectedly used A or B")
    expect(any(event[:2] == ("https", f"{prefix}/chain") and event[3] == listen_port(chained) for event in events),
           "wrong HTTPS origin for the chained route")


def create_tls(openssl, directory, host):
    certificate, key = directory / "certificate.pem", directory / "key.pem"
    subprocess.run(
        [str(openssl), "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "1",
         "-subj", f"/CN={host}", "-addext", f"subjectAltName=IP:{host}",
         "-keyout", str(key), "-out", str(certificate)],
        check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
    )
    server_tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    server_tls.load_cert_chain(certificate, key)
    return server_tls, certificate


def run(binary, openssl):
    with tempfile.TemporaryDirectory(prefix="mcrf-owned-chain-") as temporary:
        directory = Path(temporary)
        server_tls, certificate = create_tls(openssl, directory, HOST)
        client_tls = ssl.create_default_context(cafile=str(certificate))
        for unavailable in ("B", "A"):
            trace = Trace()
            with ExitStack() as stack:
                chained, direct, default = (stack.enter_context(serving(Origin(server_tls, trace))) for _ in range(3))
                b = TrojanPeer("B", server_tls, [listen_port(chained)], trace)
                a = TrojanPeer("A", server_tls, [listen_port(b), listen_port(default)], trace)
                a_port, b_port = listen_port(a), listen_port(b)
                with ExitStack() as running_a, ExitStack() as running_b:
                    running_a.enter_context(serving(a))
                    running_b.enter_context(serving(b))
                    with dispatcher(binary, directory, certificate, a, b, listen_port(chained), listen_port(direct)) as proxy:
                        if unavailable == "B":
                            for server, path in ((chained, "/chain"), (direct, "/direct"), (default, "/default")):
                                request(proxy, listen_port(server), path, client_tls)
                            prove_flow(trace, a, b, chained, direct, default)
                            print("PASS A -> B -> HTTPS, unmatched -> A, and Direct")
                            running_b.close()
                        else:
                            running_a.close()
                        before = len(trace.snapshot())
                        must_fail(proxy, listen_port(chained), "/failed-chain", client_tls)
                        request(proxy, listen_port(direct), "/still-direct", client_tls)
                        events = trace.snapshot()[before:]
                        expect(not any(event[:2] == ("https", "/failed-chain") for event in events),
                               "unavailable chain leg fell through to the HTTPS origin")
                        if unavailable == "A":
                            expect(not any(event[0] == b.name for event in events), f"B received traffic with A port {a_port} closed")
                        else:
                            expect(any(event[:2] == (a.name, "accepted") and event[3] == b_port for event in events),
                                   "missing B was not dialed through A")
                        print(f"PASS {unavailable} unavailable, chain failed and Direct remained reachable")


def serve_android(openssl, host, scenario):
    host_ip = ipaddress.IPv4Address(host)
    private_lan = ("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16")
    expect(any(host_ip in ipaddress.IPv4Network(network) for network in private_lan),
           "Android fixture requires a private IPv4 address assigned to this host")
    run_id = secrets.token_hex(16)
    with tempfile.TemporaryDirectory(prefix="mcrf-android-chain-") as temporary, ExitStack() as stack:
        tls, certificate = create_tls(openssl, Path(temporary), host)
        trace = Trace()
        chained, direct, default = (stack.enter_context(serving(Origin(tls, trace, host))) for _ in range(3))
        b = TrojanPeer("B", tls, [listen_port(default if scenario == "default-exit" else chained)], trace, host, "mcrf-owned-chain-b")
        a = TrojanPeer("A", tls, [listen_port(b), listen_port(default)], trace, host, "mcrf-owned-chain-a")
        arguments = {
            "labHost": host, "runId": run_id, "scenario": scenario,
            "aPort": listen_port(a), "bPort": listen_port(b), "chainPort": listen_port(chained),
            "directPort": listen_port(direct), "defaultPort": listen_port(default),
            "originCertificate": base64.b64encode(ssl.PEM_cert_to_DER_cert(certificate.read_text())).decode(),
        }
        for peer, failure in ((a, "a-down"), (b, "b-down")):
            if scenario == failure:
                peer.server_close()
            else:
                stack.enter_context(serving(peer))
        print(json.dumps(arguments), flush=True)
        expect(input().strip() == "verify", "Host proof requires an explicit post-instrumentation verify command")
        prefix = f"/{run_id}"
        if scenario == "both":
            prove_flow(trace, a, b, chained, direct, default, prefix)
        elif scenario in ("dns-owner", "dns-selected"):
            expect(any(event[:2] == ("https", f"{prefix}/direct") for event in trace.snapshot()),
                   "The direct origin did not receive the DNS test control request")
        elif scenario == "default-exit":
            events = trace.snapshot()
            def sockets(name, action, port):
                return [event[2] for event in events if event[:2] == (name, action) and event[3] == port]

            a_to_b = sockets("A", "dialed", listen_port(b))
            default_connections = sockets("B", "accepted", listen_port(default))
            expect(len(default_connections) == 1 and default_connections[0] in a_to_b,
                   f"B did not receive the default route connection dialed by A: A->B={len(a_to_b)}, B->default={len(default_connections)}")
            b_to_origin = sockets("B", "dialed", listen_port(default))
            expect(len(b_to_origin) == 1 and b_to_origin == sockets("https", f"{prefix}/default", listen_port(default)),
                   "Default HTTPS did not exit from B")
            expect(not sockets("A", "dialed", listen_port(default)), "Default HTTPS bypassed B")
            expect(len(sockets("https", f"{prefix}/direct", listen_port(direct))) == 1
                   and not any(event[0] != "https" and event[3] == listen_port(direct) for event in events),
                   "Direct HTTPS unexpectedly used A or B")
        else:
            events = trace.snapshot()
            expect(not any(event[:2] == ("https", f"{prefix}/chain") for event in events),
                   "The unavailable chain reached the HTTPS origin")
            expect(any(event[:2] == ("https", f"{prefix}/direct") for event in events),
                   "The direct origin did not receive the test nonce")
            if scenario == "a-down":
                expect(not any(event[0] == "B" for event in events), "B received traffic while A was unavailable")
            else:
                expect(any(event[:2] == ("A", "accepted") and event[3] == listen_port(b) for event in events),
                       "A did not attempt the unavailable B endpoint")
        print(f"PASS Android host receipts {scenario} {run_id}", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--sing-box", type=Path)
    mode.add_argument("--android-serve", metavar="PRIVATE_HOST_IP")
    parser.add_argument("--openssl", type=Path, required=True)
    parser.add_argument("--scenario", choices=("both", "a-down", "b-down", "default-exit", "dns-owner", "dns-selected"), default="both")
    args = parser.parse_args()
    openssl = args.openssl.resolve(strict=True)
    if args.android_serve:
        serve_android(openssl, args.android_serve, args.scenario)
    else:
        run(args.sing_box.resolve(strict=True), openssl)
