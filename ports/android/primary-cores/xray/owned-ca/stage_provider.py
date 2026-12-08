"""Prepare a distinct Xray packaging producer with fixture-only private CA support."""

import argparse
import shutil
from pathlib import Path


FIXTURE = Path(__file__).resolve().parent
BASE = FIXTURE.parent


def replace_once(text, marker, replacement):
    if text.count(marker) != 1:
        raise ValueError("The previously verified base Xray source changed")
    return text.replace(marker, replacement, 1)


def stage(destination):
    destination.mkdir()
    for name in ("package_primary.py", "prepare_overlay.py"):
        shutil.copyfile(BASE / name, destination / name)
    for path in BASE.glob("*.go.txt"):
        shutil.copyfile(path, destination / path.name)
    for name in ("native", "src"):
        shutil.copytree(BASE / name, destination / name)
    for path in FIXTURE.glob("owned_fixture_tls*.go"):
        shutil.copyfile(path, destination / "native" / path.name)

    source = destination / "native/xrayprimary.go"
    text = source.read_text(encoding="utf-8")
    text = replace_once(text, 'ServerName string `json:"serverName"`',
                        'ServerName string `json:"serverName"`\n\tPrivateCaDer json.RawMessage `json:"privateCaDer,omitempty"`')
    text = replace_once(text, "\tnative := map[string]any{", """\tvar privateCaDer string
\tif peer.PrivateCaDer != nil {
\t\taddress, _ := netip.ParseAddr(peer.Address)
\t\tif !address.Is4() || !address.IsPrivate() ||
\t\t\tjson.Unmarshal(peer.PrivateCaDer, &privateCaDer) != nil || privateCaDer == "" {
\t\t\treturn nil, settings{}, errProfile
\t\t}
\t}
\ttlsSettings, err := ownedFixtureTLS(peer.ServerName, privateCaDer)
\tif err != nil {
\t\treturn nil, settings{}, errProfile
\t}
\tnative := map[string]any{""")
    text = replace_once(text, 'map[string]any{"serverName": peer.ServerName}', "tlsSettings")
    source.write_text(text, encoding="utf-8", newline="\n")
    adapter = destination / "src/main/java/org/mcrf/engines/xrayprimary/XrayEngine.java"
    text = adapter.read_text(encoding="utf-8")
    text = replace_once(text, "vless-raw-tls-v1", "vless-raw-tls-owned-ca-fixture-v1")
    adapter.write_text(text, encoding="utf-8", newline="\n")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("destination", type=Path)
    args = parser.parse_args()
    target = args.destination.resolve()
    if target.is_relative_to(BASE):
        raise SystemExit("Use a fresh fixture producer directory outside the canonical Xray source")
    stage(target)
