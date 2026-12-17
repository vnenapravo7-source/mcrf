"""Verify the vendored subset without requiring a second git checkout."""
from hashlib import sha256
import json
from pathlib import Path

root = Path(__file__).resolve().parent.parent
pin = json.loads((root / "UPSTREAM_BASE.json").read_text(encoding="utf-8"))
if (pin["tag"], pin["revision"], pin["tree"], pin["integrationMode"]) != (
    "v2.5.1", "753856f966fe71325fc85a1d2f9c852dbb02b249",
    "e5e1b49cd61629171beb07cb8aac7d29db20dfaf", "unmodified"
):
    raise SystemExit("Unexpected Steer upstream revision")

# SHA-256 over sorted relative paths and file hashes from git archive v2.5.1.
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
if digest.hexdigest() != "4b68207e02d75bcdabedd4cc3120101f675934da1ef7136f5d0d7080fffb7b39":
    raise SystemExit(f"Steer source mismatch ({count} files, {digest.hexdigest()})")
print(f"Verified Steer {pin['tag']} ({count} upstream files)")
