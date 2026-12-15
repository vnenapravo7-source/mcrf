"""Verify the vendored subset without requiring a second git checkout."""
from hashlib import sha256
import json
from pathlib import Path

root = Path(__file__).resolve().parent.parent
pin = json.loads((root / "UPSTREAM_BASE.json").read_text(encoding="utf-8"))
if (pin["tag"], pin["revision"], pin["tree"], pin["integrationMode"]) != (
    "v2.5.0", "0f6b85d652f8573f3c3eacde0e709a0b8d12a154",
    "7efb67fd54ad04ac89b29d3d974f10fafe9b5063", "unmodified"
):
    raise SystemExit("Unexpected Steer upstream revision")

# SHA-256 over sorted relative paths and file hashes from git archive v2.5.0.
files = [root / "Android.bp", root / "LICENSE"]
for name in ("src", "tests", "build"):
    folder = root / name
    if folder.is_symlink():
        raise SystemExit(f"Linked directory: {name}")
    files.extend(folder.rglob("*"))
digest = sha256()
count = 0
for path in sorted(files, key=lambda p: p.relative_to(root).as_posix()):
    if path.is_symlink():
        raise SystemExit(f"Linked input: {path}")
    if path.is_dir():
        continue
    digest.update(path.relative_to(root).as_posix().encode() + b"\0")
    digest.update(sha256(path.read_bytes()).digest())
    count += 1
if digest.hexdigest() != "cb07ab89a7549a39040f962c85ae90b43d4f7891af903f8c9f371ed60c2a100a":
    raise SystemExit(f"Steer source mismatch ({count} files, {digest.hexdigest()})")
print(f"Verified Steer {pin['tag']} ({count} upstream files)")
