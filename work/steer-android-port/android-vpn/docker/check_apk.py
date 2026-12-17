"""Check the standalone debug module, including the actual ABI of each ELF."""
import json
from pathlib import Path
import sys
import zipfile

with zipfile.ZipFile(sys.argv[1]) as apk:
    machines = {"arm64-v8a": 183, "x86_64": 62}
    libraries = [n for n in apk.namelist() if n.startswith("lib/") and n.endswith(".so")]
    if sorted(libraries) != sorted(f"lib/{abi}/libsteer_vpn.so" for abi in machines):
        raise SystemExit(f"Unexpected APK libraries: {libraries}")
    for abi, machine in machines.items():
        binary = apk.read(f"lib/{abi}/libsteer_vpn.so")
        if binary[:6] != b"\x7fELF\x02\x01" or int.from_bytes(binary[18:20], "little") != machine:
            raise SystemExit(f"Wrong ELF for {abi}")
        if b"Java_org_steer_core_SteerCore_runNative" not in binary:
            raise SystemExit(f"Missing JNI entry for {abi}")
    assets = Path(__file__).resolve().parents[1] / "core/src/main/assets"
    for path in assets.rglob("*"):
        if path.is_file() and apk.read("assets/" + path.relative_to(assets).as_posix()) != path.read_bytes():
            raise SystemExit(f"APK asset mismatch: {path.name}")
    print("Verified both ABIs and packaged assets for Steer",
          json.loads(apk.read("assets/steer-capabilities.json"))["upstream_version"])
