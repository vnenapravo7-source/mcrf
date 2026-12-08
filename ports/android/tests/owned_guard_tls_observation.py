#!/usr/bin/env python3
"""Verify Guard against the owned Trojan TLS observation fixture on an isolated emulator."""

import argparse
import base64
import ipaddress
import re
import secrets
import select
import socket
import socketserver
import ssl
import subprocess
import tempfile
from contextlib import ExitStack
from pathlib import Path

import owned_trojan_route_chain as qa


class WireTap(socketserver.BaseRequestHandler):
    def handle(self):
        try:
            with socket.create_connection(self.server.entry, timeout=5) as upstream:
                trace = self.server.trace
                source = upstream.getsockname()
                header = bytearray()
                remaining = 0
                kind = None
                record_start = False
                messages = []
                messages_count = 0
                sockets = [self.request, upstream]
                while sockets:
                    readable, _, _ = select.select(sockets, [], [], 12)
                    if not readable:
                        break
                    for connection in readable:
                        data = connection.recv(16384)
                        other = upstream if connection is self.request else self.request
                        if not data:
                            sockets.remove(connection)
                            try:
                                other.shutdown(socket.SHUT_WR)
                            except OSError:
                                pass
                            continue
                        if connection is self.request:
                            offset = 0
                            while offset < len(data):
                                if not remaining:
                                    take = min(5 - len(header), len(data) - offset)
                                    header.extend(data[offset:offset+take])
                                    offset += take
                                    if len(header) < 5:
                                        continue
                                    kind = header[0]
                                    remaining = int.from_bytes(header[3:5], "big")
                                    if header[1] != 3 or not 1 <= remaining <= 18432:
                                        return
                                    header.clear()
                                    record_start = True
                                if offset == len(data):
                                    continue
                                if record_start:
                                    if kind == 22:
                                        messages.append(data[offset])
                                    if kind == 23:
                                        messages_count += 1
                                    record_start = False
                                take = min(remaining, len(data) - offset)
                                remaining -= take
                                offset += take
                            trace.observe("wire", tuple(messages), source, messages_count)
                        other.sendall(data)
                trace.observe("wire", tuple(messages), source, messages_count)
        except OSError:
            return

class Observation(socketserver.ThreadingTCPServer):
    daemon_threads = True


class ObservationOrigin(qa.OriginHandler):
    def do_GET(self):
        summary = re.fullmatch(r"/([a-f0-9-]{36})/summary", self.path)
        if not summary:
            return super().do_GET()
        code = summary.group(1)
        rows = self.server.trace.snapshot()
        origins = {
            row[2] for row in rows
            if row[:2] == ("https", f"/{code}/observation")
        }
        exit_connections = {
            row[2] for row in rows
            if row[:2] == ("B", "relay") and row[3] == qa.listen_port(self.server) and row[4] in origins
        }
        entry_connections = {
            row[2] for row in rows
            if row[:2] == ("A", "relay") and row[3] == self.server.exit_port and row[4] in exit_connections
        }
        wire = {row[2]: row for row in rows if row[0] == "wire" and row[2] in entry_connections}
        if not (len(origins) == len(exit_connections) == len(entry_connections) == len(wire) == 1
                and all(row[1] == (1,) and row[3] > 0 for row in wire.values())):
            self.send_error(409, "No uniquely correlated outer TLS observation")
            return
        self.server.observed.add(code)
        result = f"MCRF-TLS1 {code} OUTER_ONLY 1".encode("ascii")
        self.send_response(200)
        self.send_header("Content-Length", str(len(result)))
        self.end_headers()
        self.wfile.write(result)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", type=Path, required=True)
    parser.add_argument("--openssl", type=Path, required=True)
    parser.add_argument("--serial", required=True, help="Idle isolated emulator with the test APK pair installed")
    parser.add_argument("--host", required=True, help="Owned Windows host's private IPv4 address")
    parser.add_argument("--scratch", type=Path, required=True, help="Test scratch directory on the project drive")
    args = parser.parse_args()
    if not re.fullmatch(r"emulator-[0-9]+", args.serial):
        parser.error("--serial must select one emulator")
    host = ipaddress.IPv4Address(args.host)
    if not any(host in ipaddress.IPv4Network(cidr) for cidr in ("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16")):
        parser.error("--host must be a private IPv4 address on the owned network")
    with tempfile.TemporaryDirectory(prefix="guard-observation-", dir=args.scratch) as temporary, ExitStack() as stack:
        tls, certificate = qa.create_tls(args.openssl, Path(temporary), args.host)
        trace = qa.Trace()
        chained, direct, default = (qa.Origin(tls, trace, args.host) for _ in range(3))
        default.RequestHandlerClass = ObservationOrigin
        default.observed = set()
        for origin in (chained, direct, default):
            stack.enter_context(qa.serving(origin))
        b = stack.enter_context(qa.serving(qa.TrojanPeer(
            "B", tls, [qa.listen_port(default)], trace, args.host, "mcrf-owned-chain-b")))
        default.exit_port = qa.listen_port(b)
        a = stack.enter_context(qa.serving(qa.TrojanPeer(
            "A", tls, [qa.listen_port(b)], trace, args.host, "mcrf-owned-chain-a")))
        tap = Observation((args.host, 0), WireTap)
        tap.entry, tap.trace = (args.host, qa.listen_port(a)), trace
        stack.enter_context(qa.serving(tap))
        arguments = {
            "labHost": args.host, "runId": secrets.token_hex(16), "scenario": "default-exit",
            "aPort": qa.listen_port(tap), "bPort": qa.listen_port(b),
            "chainPort": qa.listen_port(chained), "directPort": qa.listen_port(direct),
            "defaultPort": qa.listen_port(default), "guardObservation": "true",
            "originCertificate": base64.b64encode(ssl.PEM_cert_to_DER_cert(certificate.read_text())).decode(),
        }
        runner = "org.mcrf.client.onboardingfixture.test/org.mcrf.client.OwnedTrojanChainInstrumentation"
        command = [args.adb, "-s", args.serial, "shell", "am", "instrument", "-w", "-r"]
        for key, value in arguments.items():
            command += ["-e", key, str(value)]
        device = subprocess.run(command + [runner], capture_output=True, encoding="utf-8", timeout=120, check=True)
        qa.expect("INSTRUMENTATION_CODE: -1" in device.stdout and "MISSING_CURRENT_STALE_PASS" in device.stdout,
                  device.stdout)
        qa.expect(len(default.observed) == 1, "Guard did not import an independently measured summary")
        print("PASS: Guard displayed missing, then the correlated OUTER_ONLY result, then stale after disconnect.")
        print("Owned HTTPS origin matched the live Guard request. The entry tap counted one outer ClientHello on its flow.")


if __name__ == "__main__":
    main()
