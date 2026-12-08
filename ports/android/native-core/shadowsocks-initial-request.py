"""Stage a pinned Android Shadowsocks initial-header compatibility change."""
import argparse
import hashlib
import json
from pathlib import Path

BASELINE = "aadb0fbd579f28578077625ce3c65df65074e93004fc6230f9d0b68ded579d16"
OUTBOUND = "protocol/shadowsocks/outbound.go"
TEST = "protocol/shadowsocks/mcrf_initial_request_test.go"


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("source", type=Path)
    parser.add_argument("stage", type=Path)
    parser.add_argument("--verify", action="store_true")
    args = parser.parse_args()
    root = args.source.resolve(strict=True)
    stage = args.stage.resolve(strict=True) / "ss-initial-request-sources"
    if args.verify:
        proof = json.loads((stage / "proof.json").read_text())
        for name, digest in proof.items():
            path = root / name
            if path.is_symlink() or sha(path) != digest:
                raise ValueError("Shadowsocks initial request source changed")
        print(json.dumps(proof))
        return
    original = root / OUTBOUND
    if sha(original) != BASELINE:
        raise ValueError("Pinned Shadowsocks outbound changed")
    before = "\t\treturn h.method.DialEarlyConn(outConn, destination), nil"
    after = """\t\t// Send the protocol header before forwarding sniffed application data.
\t\t// This keeps the initial record independent of TLS session resumption.
\t\tconn, err := h.method.DialConn(outConn, destination)
\t\tif err != nil {
\t\t\toutConn.Close()
\t\t\treturn nil, err
\t\t}
\t\treturn conn, nil"""
    text = original.read_text()
    if text.count(before) != 1:
        raise ValueError("Shadowsocks initial request anchor changed")
    sources = {OUTBOUND: text.replace(before, after), TEST: Path(__file__).with_name("mcrf_shadowsocks_initial_request_test.go.in").read_text()}
    proof = {}
    for name, content in sources.items():
        path = stage / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content, encoding="utf-8", newline="\n")
        proof[name] = sha(path)
    (stage / "proof.json").write_text(json.dumps(proof, indent=2)+"\n")
    print(json.dumps(proof))


if __name__ == "__main__":
    main()
