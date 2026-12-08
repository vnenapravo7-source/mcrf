"""Run the source-bound WG tests in the existing diskless, network-isolated Linux VM."""
import hashlib
import pathlib
import re
import stat
import subprocess
import sys


VM = pathlib.Path("D:/MCRF/Builds/Linux/android-engine-owned-vm/boot")
QEMU = pathlib.Path(
    "D:/MCRF/Projects/MCRF/work/linux-tests/parity-20261128/native-vm/"
    "tools/ucrt64/bin/qemu-system-x86_64.exe"
)
INPUTS = {
    VM / "initramfs-virt": "f7e0d7a342388fa576621d40bc498760e771af6b907ff2f290d9cbd1037af2a4",
    VM / "vmlinuz-virt": "ec9073e710b26f5907024476c084188a01610a5a48a948bd1664ac42faaadbd4",
    QEMU: "d0343ee35fc78d25c1207780acfc15fe12d893134347ddc36082cd1aaa605f9d",
}


def digest(path):
    value = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            value.update(chunk)
    return value.hexdigest()


def entry(path, mode, data, inode):
    name = path.encode() + b"\0"
    fields = (inode, mode, 0, 0, 1, 0, len(data), 0, 0, 0, 0, len(name), 0)
    header = ("070701" + "".join(f"{value:08x}" for value in fields)).encode() + name
    return header + b"\0" * (-len(header) % 4) + data + b"\0" * (-len(data) % 4)


def main(binary):
    for path, expected in INPUTS.items():
        if digest(path) != expected:
            raise RuntimeError(f"Linux guest input changed: {path.name}")
    binary = binary.resolve(strict=True)
    if not re.fullmatch(r"wg-host-[0-9a-f]{32}", binary.parent.name) or binary.name != "packet-pipe-tests":
        raise RuntimeError("Expected the frozen WG host-test binary")
    image = binary.with_name("wg-test-initramfs")
    init = b"""#!/bin/sh
set -e
/bin/busybox mount -t devtmpfs devtmpfs /dev
/bin/busybox mount -t proc proc /proc
/bin/busybox mount -t sysfs sysfs /sys
/bin/busybox ifconfig lo 127.0.0.1 up
printf 'MCRF_WG_GUEST_BOOT\n'
code=0
/wg-tests -test.v -test.count=1 -test.timeout=120s || code=$?
printf 'MCRF_WG_GUEST_EXIT=%s\n' "$code"
/bin/busybox poweroff -f
"""
    base = (VM / "initramfs-virt").read_bytes()
    with image.open("xb") as stream:
        stream.write(base)
        stream.write(b"\0" * (-len(base) % 4))
        stream.write(entry("wg-init", stat.S_IFREG | 0o755, init, 1))
        stream.write(entry("wg-tests", stat.S_IFREG | 0o755, binary.read_bytes(), 2))
        stream.write(entry("TRAILER!!!", 0, b"", 3))
    try:
        result = subprocess.run(
            [QEMU, "-machine", "q35,accel=tcg", "-cpu", "max", "-smp", "2", "-m", "256",
             "-display", "none", "-monitor", "none", "-serial", "stdio", "-net", "none",
             "-nodefaults", "-no-reboot", "-kernel", VM / "vmlinuz-virt", "-initrd", image,
             "-append", "console=ttyS0 rdinit=/wg-init panic=1 quiet"],
            capture_output=True, timeout=180, check=False,
        )
        sys.stdout.buffer.write(result.stdout)
        sys.stderr.buffer.write(result.stderr)
        if result.returncode or b"MCRF_WG_GUEST_EXIT=0" not in result.stdout or b"Power down" not in result.stdout:
            raise RuntimeError("The WG suite did not pass and retire cleanly in Linux")
    finally:
        image.unlink()


if __name__ == "__main__":
    main(pathlib.Path(sys.argv[1]))
