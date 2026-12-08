"""Build and verify the isolated unsigned Xray primary AAR candidate."""

import argparse
import base64
import hashlib
import io
import json
import os
import struct
import subprocess
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZIP_STORED, ZipFile, ZipInfo

from prepare_overlay import prepare, GEO_DATA, GEO_LOADER


ROOT = Path(__file__).resolve().parent
COMMIT = "e662c22ab1096883c4df200a0e8068a89da04df1"
MODULE = "github.com/throneproj/xray-core@v1.251015.1-0.20260926005000-e662c22ab109"
MODULE_SUM = "h1:EVyr93T4n9j60osNnUGYiYPEonBgRuPwqL8sCwkOrFA="
MOBILE = "github.com/sagernet/gomobile"
MOBILE_VERSION = "v0.1.13"
MOBILE_SUM = "h1:foTOGKJetah9VwaJl1XJx5TswIAVg8NfYmHOhrOc95I="
LICENSE_SHA = "1f256ecad192880510e84ad60474eab7589218784b9a50bc7ceee34c2b91f1d5"
LIBRARY = "libxray_primary.so"
DOH_CONTRACT = "MCRF_XRAY_PRIMARY_DOH_WIRE_V1"
WG_EXIT_CONTRACT = "MCRF_XRAY_PRIMARY_WG_EXIT_V1"
TROJAN_CONTRACT = "MCRF_XRAY_PRIMARY_TROJAN_TCP_TLS_V1"
VMESS_CONTRACT = "MCRF_XRAY_PRIMARY_VMESS_AEAD_TCP_TLS_V1"
FAKEDNS_CONTRACT = "MCRF_XRAY_PRIMARY_FAKEDNS_INGRESS_V1"
AWG_EXIT_CONTRACT = "MCRF_XRAY_PRIMARY_AWG_EXIT_V1"
ADDRESS_RULES_CONTRACT = "MCRF_XRAY_PRIMARY_ADDRESS_RULES_V5"
FULL_PROFILE_CONTRACT = "MCRF_XRAY_PRIMARY_FULL_PROFILE_V2"
ABIS = {"arm64-v8a": ("arm64", 183), "x86_64": ("amd64", 62)}
ENTRY_PACKAGE = "org.mcrf.engines.xrayprimary"
ENTRY = ENTRY_PACKAGE + ".XrayEngine"
ENTRY_FILE = ENTRY.replace(".", "/") + ".class"
GEO_LICENSE_SHA = "3972dc9744f6499f0f9b2dbf76696f2ae7ad8af9b23dde66d6af86c9dfb36986"
OUTPUTS = ("runtime.aar", "adapter.aar", "LICENSE.Xray-core", "LICENSE.Loyalsoldier")
COMMON = {"AndroidManifest.xml", "classes.jar", "proguard.txt", "R.txt"}
JNI_CLASSES = {ENTRY_PACKAGE.replace(".", "/") + f"/{name}.class"
               for name in ("Xrayprimary", "SocketOwner", "Session")}
SPI = "org/mcrf/engine/spi/v1/"
SPI_ROOT = Path("work/steer-android-port/android-vpn/module-contract/src/main/java") / SPI
SPI_FILES = ("Engine.java", "Platform.java")


def sha(data):
    return hashlib.sha256(data).hexdigest()


def file_receipt(path):
    return {"bytes": path.stat().st_size, "sha256": sha(path.read_bytes())}


def tree_digest(root, paths, prefix=""):
    lines = (f"{sha((root / name).read_bytes())}  {prefix}{name}\n" for name in sorted(paths))
    return hashlib.sha256("".join(lines).encode()).digest()


def source_files(root):
    return [p.relative_to(root).as_posix() for p in root.rglob("*") if p.is_file()]


def overlay_digest():
    files = ["package_primary.py", "prepare_overlay.py"]
    files.extend(p.name for p in ROOT.glob("*.go.txt"))
    files.extend("native/" + p for p in source_files(ROOT / "native"))
    files.extend("src/" + p for p in source_files(ROOT / "src"))
    return tree_digest(ROOT, files).hex()


def verify_elf(data, machine):
    if len(data) < 64 or data[:7] != b"\x7fELF\x02\x01\x01":
        raise ValueError("Expected little-endian ELF64")
    kind, actual_machine = struct.unpack_from("<HH", data, 16)
    ph_offset, = struct.unpack_from("<Q", data, 32)
    ph_size, ph_count = struct.unpack_from("<HH", data, 54)
    if (kind != 3 or actual_machine != machine or ph_size != 56 or not 1 <= ph_count <= 128
            or ph_offset < 64 or ph_offset + ph_count * ph_size > len(data)):
        raise ValueError("Unexpected Xray shared object ABI")
    loads = 0
    for index in range(ph_count):
        kind, _, offset, address, _, filesz, memsz, align = struct.unpack_from(
            "<IIQQQQQQ", data, ph_offset + index * ph_size,
        )
        if kind != 1:
            continue
        loads += 1
        if (align < 16384 or align & (align - 1) or (offset - address) % align
                or filesz > memsz or offset + filesz > len(data)):
            raise ValueError("Xray ELF PT_LOAD is malformed or not 16 KiB aligned")
    if not loads:
        raise ValueError("Xray ELF has no PT_LOAD segment")


def read_zip(source):
    with ZipFile(source) as archive:
        entries = [item for item in archive.infolist() if not item.is_dir()]
        names = [item.filename for item in entries]
        if len(names) != len(set(names)) or sum(item.file_size for item in entries) > 200_000_000:
            raise ValueError("Invalid Xray archive size or duplicate entries")
        return {item.filename: archive.read(item) for item in entries}


def verify_classes(contents, adapter):
    names = set(read_zip(io.BytesIO(contents)))
    if any(name.startswith(SPI) for name in names):
        raise ValueError("Xray packages must use parent-owned SPI")
    if adapter and names != {ENTRY_FILE}:
        raise ValueError("Unexpected Xray adapter classes")
    if not adapter and (not JNI_CLASSES <= names or ENTRY_FILE in names):
        raise ValueError("Invalid Xray gomobile classes")


def write_zip(path, entries):
    with ZipFile(path, "x", ZIP_DEFLATED, compresslevel=6) as archive:
        for name, data in sorted(entries.items()):
            archive.writestr(fixed_entry(name), data)


def fixed_entry(name):
    entry = ZipInfo(name)
    entry.compress_type = ZIP_STORED if name.startswith("jni/") else ZIP_DEFLATED
    return entry


def merge(inputs, output):
    common = None
    libraries = {}
    for abi, (_, machine) in ABIS.items():
        candidate = read_zip(inputs[abi])
        name = f"jni/{abi}/{LIBRARY}"
        if set(candidate) != COMMON | {name}:
            raise ValueError(f"Unexpected Xray AAR contents: {abi}")
        libraries[name] = candidate.pop(name)
        verify_elf(libraries[name], machine)
        if common is None:
            common = candidate
        elif candidate != common:
            raise ValueError("Xray ABI Java bindings or resources differ")
    verify_classes(common["classes.jar"], adapter=False)
    write_zip(output, common | libraries)


def artifact_set(stage):
    return {name: file_receipt(stage / name) for name in OUTPUTS}


def verify(stage, workspace, expected_receipt_sha=None):
    receipt_data = (stage / "receipt.json").read_bytes()
    if expected_receipt_sha is not None and sha(receipt_data) != expected_receipt_sha:
        raise ValueError("Xray candidate receipt does not match the supplied SHA-256")
    receipt = json.loads(receipt_data)
    expected = {"schema": 1, "candidate": True, "sourceCommit": COMMIT, "upstreamModuleSum": MODULE_SUM,
                "entry": ENTRY, "spi": 1, "coreApi": 1, "abis": list(ABIS), "overlaySha256": overlay_digest(),
                "dohContract": DOH_CONTRACT, "wgExitContract": WG_EXIT_CONTRACT, "trojanContract": TROJAN_CONTRACT,
                "vmessContract": VMESS_CONTRACT, "fakeDnsContract": FAKEDNS_CONTRACT,
                "awgExitContract": AWG_EXIT_CONTRACT, "addressRulesContract": ADDRESS_RULES_CONTRACT,
                "fullProfileContract": FULL_PROFILE_CONTRACT, "geoDataSha256": GEO_DATA}
    if any(receipt.get(key) != value for key, value in expected.items()):
        raise ValueError("Xray candidate source or identity differs")
    if receipt.get("spiSourceSha256") != tree_digest(workspace / SPI_ROOT, SPI_FILES).hex():
        raise ValueError("Xray host SPI source digest differs")
    artifacts = artifact_set(stage)
    if receipt.get("artifacts") != artifacts or artifacts["LICENSE.Xray-core"]["sha256"] != LICENSE_SHA:
        raise ValueError("Xray candidate artifact hashes differ")
    if artifacts["LICENSE.Loyalsoldier"]["sha256"] != GEO_LICENSE_SHA:
        raise ValueError("Primary geodata license differs")
    source = stage / "source"
    for name, digest in GEO_DATA.items():
        if sha((source / GEO_LOADER.parent / "mcrf-primary-geodata" / name).read_bytes()) != digest:
            raise ValueError("Staged primary geodata differs")
    stage_sha = tree_digest(source, source_files(source)).hex()
    if receipt.get("stagedSourceSha256") != stage_sha:
        raise ValueError("Xray staged source digest differs")
    inputs = {abi: stage / f"libxray-{abi}.aar" for abi in ABIS}
    if receipt.get("buildInputs") != {abi: file_receipt(path) for abi, path in inputs.items()}:
        raise ValueError("Xray single-ABI input hashes differ")
    runtime = read_zip(stage / "runtime.aar")
    names = {f"jni/{abi}/{LIBRARY}" for abi in ABIS}
    if set(runtime) != COMMON | names:
        raise ValueError("Xray runtime ABI closure differs")
    verify_classes(runtime["classes.jar"], adapter=False)
    for abi, (_, machine) in ABIS.items():
        name = f"jni/{abi}/{LIBRARY}"
        verify_elf(runtime[name], machine)
        if DOH_CONTRACT.encode("ascii") not in runtime[name]:
            raise ValueError(f"Xray build is missing the DoH contract for {abi}")
        if WG_EXIT_CONTRACT.encode("ascii") not in runtime[name]:
            raise ValueError(f"Xray build is missing the WireGuard exit contract for {abi}")
        if TROJAN_CONTRACT.encode("ascii") not in runtime[name]:
            raise ValueError(f"Xray build is missing the Trojan contract for {abi}")
        if VMESS_CONTRACT.encode("ascii") not in runtime[name]:
            raise ValueError(f"Xray build is missing the VMess contract for {abi}")
        if FAKEDNS_CONTRACT.encode("ascii") not in runtime[name]:
            raise ValueError(f"Xray build is missing the FakeDNS ingress contract for {abi}")
        if AWG_EXIT_CONTRACT.encode("ascii") not in runtime[name]:
            raise ValueError(f"Xray build is missing the AWG exit contract for {abi}")
        if ADDRESS_RULES_CONTRACT.encode("ascii") not in runtime[name]:
            raise ValueError(f"Xray build is missing the address rules contract for {abi}")
        if FULL_PROFILE_CONTRACT.encode("ascii") not in runtime[name]:
            raise ValueError(f"Xray build is missing the full profile contract for {abi}")
        original = read_zip(inputs[abi])
        if set(original) != COMMON | {name} or any(runtime[key] != value for key, value in original.items()):
            raise ValueError("Xray merged payload differs from its single-ABI input")
    adapter = read_zip(stage / "adapter.aar")
    if set(adapter) != {"AndroidManifest.xml", "classes.jar", "R.txt"}:
        raise ValueError("Unexpected Xray adapter AAR contents")
    verify_classes(adapter["classes.jar"], adapter=True)
    return receipt


def build(args):
    workspace = args.workspace.resolve(strict=True)
    tools = workspace / "work/toolchains"
    upstream = args.upstream.resolve(strict=True)
    spi = workspace / SPI_ROOT
    go = tools / "go1.26.8/go/bin/go.exe"
    mobile = tools / "gomobile-v0.1.13/gomobile.exe"
    gobind = mobile.with_name("gobind.exe")
    ndk = args.sdk / "ndk/28.2.13676358"
    android = args.sdk / "platforms/android-34/android.jar"
    javac = args.jdk / "bin/javac.exe"
    if "h1:" + base64.b64encode(tree_digest(upstream, source_files(upstream), MODULE + "/")).decode() != MODULE_SUM:
        raise ValueError("Complete pinned Xray Go module digest differs")
    if "go1.26.8" not in subprocess.check_output([go, "version"], text=True):
        raise ValueError("Unexpected Go compiler version")
    for tool in (mobile, gobind):
        details = subprocess.check_output([go, "version", "-m", tool], text=True)
        if f"\tmod\t{MOBILE}\t{MOBILE_VERSION}\t{MOBILE_SUM}" not in details:
            raise ValueError("Unexpected gomobile tool dependency receipt")

    overlay = overlay_digest()
    stage = args.output.resolve()
    if stage.is_relative_to(workspace) or stage.is_relative_to(upstream):
        raise ValueError("Stage the candidate outside the canonical workspace")
    stage.mkdir()
    source = stage / "source"
    prepare(upstream, source, args.geodata)
    scratch = stage / "tmp"
    scratch.mkdir()
    env = os.environ.copy()
    for key in ("GOOS", "GOARCH", "CGO_ENABLED", "CC", "GOARM", "GOEXPERIMENT"):
        env.pop(key, None)
    env.update(PATH=os.pathsep.join(map(str, (go.parent, mobile.parent, env["PATH"]))),
               GOPATH=str(stage / "gopath"), GOMODCACHE=str(args.module_cache.resolve()),
               GOCACHE=str(args.build_cache.resolve()), GOPROXY=args.proxy,
               GOENV="off", GOWORK="off", GOTOOLCHAIN="local", GOFLAGS="-p=4", GOMAXPROCS="4",
               JAVA_HOME=str(args.jdk), ANDROID_HOME=str(args.sdk), ANDROID_NDK_HOME=str(ndk),
               TEMP=str(scratch), TMP=str(scratch))

    def run(command, cwd=source):
        subprocess.run(command, cwd=cwd, env=env, check=True)

    for filename in ("go.mod", "go.sum"):
        (source / filename).chmod(0o600)
    run([go, "mod", "edit", f"-require={MOBILE}@{MOBILE_VERSION}"])
    run([go, "mod", "download", MOBILE])
    if f"{MOBILE} {MOBILE_VERSION} {MOBILE_SUM}" not in (source / "go.sum").read_text().splitlines():
        raise ValueError("Unexpected gomobile dependency digest")
    staged_hash = tree_digest(source, source_files(source)).hex()
    inputs = {}
    for abi, (arch, _) in ABIS.items():
        inputs[abi] = stage / f"libxray-{abi}.aar"
        run([mobile, "bind", f"-target=android/{arch}", "-androidapi=29", "-javapkg=org.mcrf.engines",
             "-libname=xray_primary", "-trimpath", "-buildvcs=false",
             "-ldflags=-w -checklinkname=0 -extldflags=-Wl,-z,max-page-size=16384",
             "-o", inputs[abi], "./mcrfprimary"])
    if tree_digest(source, source_files(source)).hex() != staged_hash:
        raise ValueError("Xray staged source changed during build")
    merge(inputs, stage / "runtime.aar")

    jni_jar = stage / "jni.jar"
    jni_jar.write_bytes(read_zip(stage / "runtime.aar")["classes.jar"])
    spi_hash = tree_digest(spi, SPI_FILES).hex()
    spi_classes = stage / "spi-classes"
    adapter_classes = stage / "adapter-classes"
    run([javac, "--release", "8", "-d", spi_classes, spi / "Engine.java", spi / "Platform.java"])
    adapter_source = ROOT / "src/main/java" / ENTRY_FILE.replace(".class", ".java")
    run([javac, "--release", "8", "-classpath", os.pathsep.join(map(str, (spi_classes, jni_jar, android))),
         "-d", adapter_classes, adapter_source])
    if source_files(adapter_classes) != [ENTRY_FILE]:
        raise ValueError("Unexpected compiled adapter closure")
    adapter_jar = stage / "adapter.jar"
    write_zip(adapter_jar, {ENTRY_FILE: (adapter_classes / ENTRY_FILE).read_bytes()})
    manifest = f'<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="{ENTRY_PACKAGE}.adapter"/>'
    write_zip(stage / "adapter.aar", {"AndroidManifest.xml": manifest.encode(),
                                    "classes.jar": adapter_jar.read_bytes(), "R.txt": b""})
    (stage / "LICENSE.Xray-core").write_bytes((upstream / "LICENSE").read_bytes())
    geo_license = (args.geodata / "LICENSE.Loyalsoldier").read_bytes()
    if sha(geo_license) != GEO_LICENSE_SHA:
        raise ValueError("Pinned geodata license differs")
    (stage / "LICENSE.Loyalsoldier").write_bytes(geo_license)
    if overlay != overlay_digest() or spi_hash != tree_digest(spi, SPI_FILES).hex():
        raise ValueError("Canonical source changed during build")
    receipt = {"schema": 1, "candidate": True, "sourceCommit": COMMIT, "upstreamModuleSum": MODULE_SUM,
               "entry": ENTRY, "spi": 1, "coreApi": 1, "abis": list(ABIS), "dohContract": DOH_CONTRACT,
               "wgExitContract": WG_EXIT_CONTRACT, "trojanContract": TROJAN_CONTRACT, "vmessContract": VMESS_CONTRACT,
               "fakeDnsContract": FAKEDNS_CONTRACT,
               "awgExitContract": AWG_EXIT_CONTRACT,
               "addressRulesContract": ADDRESS_RULES_CONTRACT,
               "fullProfileContract": FULL_PROFILE_CONTRACT,
               "geoDataSha256": GEO_DATA,
               "overlaySha256": overlay, "stagedSourceSha256": staged_hash, "spiSourceSha256": spi_hash,
               "buildInputs": {abi: file_receipt(path) for abi, path in inputs.items()},
               "artifacts": artifact_set(stage)}
    (stage / "receipt.json").write_text(json.dumps(receipt, indent=2) + "\n", encoding="utf-8")
    verify(stage, workspace)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    producer = commands.add_parser("build")
    for name in ("workspace", "upstream", "output", "sdk", "jdk", "module-cache", "build-cache", "geodata"):
        producer.add_argument("--" + name, type=Path, required=True)
    producer.add_argument("--proxy", required=True)
    verifier = commands.add_parser("verify")
    verifier.add_argument("stage", type=Path)
    verifier.add_argument("--workspace", type=Path, default=ROOT.parents[3])
    verifier.add_argument("--receipt-sha256")
    args = parser.parse_args()
    if args.command == "build":
        build(args)
    else:
        verify(args.stage, args.workspace, args.receipt_sha256)
    print("Xray primary dual-ABI candidate verified")
