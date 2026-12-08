"""Compose a source-bound Steer live-TCP AAR stage from an isolated owner build."""

import argparse
import os
from pathlib import Path
import struct
import subprocess
import tempfile

import provider_happ_asis_producer as asis

owner = asis.owner
BASE = owner.BUILD_ROOT / "steer-provider-happ-asis-v21-20261127/primary-stage"
BASE_RECEIPT = "d10d3d7b5313b84165f11b40fb68cf98b2a8e27c9e1d75e5ded63251b37866b1"
OWNER_PRODUCER = "6ac9fcc314f019874859fe9717351a7520bbb1b624bfce1d941934a7047fdaea"
ASIS_PRODUCER = "7c389e0eeacf8819f4c975e5b3e7387bd9572748204e3c038a6231d3fad0d939"
NATIVE = ("src/tunnel/stack.c", "src/tunnel/stack.h", "android-vpn/core/src/main/cpp/bridge.c")
JAVA = {"runtime": (owner.CORE_JAVA, "org/steer/core/SteerCore"),
        "adapter": (owner.ADAPTER_JAVA, "org/mcrf/engines/steer/SteerEngine")}
CHANGED = set(NATIVE) | {path for path, _ in JAVA.values()}
PROOF = "live-tcp-proof.json"
NDK = owner.SDK / "ndk/27.2.12479018"
CLANG = NDK / "toolchains/llvm/prebuilt/windows-x86_64/bin/clang.exe"


def hash_file(path):
    return owner.digest(path.read_bytes())


def files(stage):
    rows = owner.read_json(stage / "steer/source-manifest.json")
    result = {row["path"]: row for row in rows}
    owner.require(len(rows) == len(result), "Duplicate source path")
    return result


def baseline(javac, android):
    owner.require(hash_file(Path(owner.__file__)) == OWNER_PRODUCER
                  and hash_file(Path(asis.__file__)) == ASIS_PRODUCER
                  and hash_file(BASE / "receipt.json") == BASE_RECEIPT, "Pinned Steer producer or base changed")
    asis.verify(BASE, javac, android)
    descriptor = owner.read_json(BASE / "receipt.json")["modules"]["steer"]
    return descriptor, owner.archives_for_stage(BASE, descriptor)


def verify_load_alignment(data):
    phoff = struct.unpack_from("<Q", data, 32)[0]
    size, count = struct.unpack_from("<HH", data, 54)
    owner.require(size >= 56 and phoff + size * count <= len(data), "Malformed ELF program headers")
    loads = []
    for index in range(count):
        offset = phoff + index * size
        if struct.unpack_from("<I", data, offset)[0] == 1:
            file_offset, address = struct.unpack_from("<QQ", data, offset + 8)
            alignment = struct.unpack_from("<Q", data, offset + 48)[0]
            loads.append(alignment >= 16384 and file_offset % alignment == address % alignment)
    owner.require(loads and all(loads), "Steer ELF must support 16 KiB pages")


def checked_donor(stage, prior, prior_archives):
    stage = stage.resolve()
    owner.require(stage.name == "primary-stage" and stage.parent.parent == owner.BUILD_ROOT.resolve()
                  and stage.parent.name.startswith("steer-owner-live-tcp-donor-"), "Unexpected native donor")
    owner.verify(stage)
    old_sources = files(BASE)
    new_sources = files(stage)
    native_changes = {"source/" + name for name in NATIVE} | {"tls.json"}
    old_code = {name: row for name, row in old_sources.items() if name not in native_changes
                and not name.endswith(".java")}
    new_code = {name: row for name, row in new_sources.items() if name not in native_changes
                and not name.endswith(".java")}
    owner.require(old_code == new_code, "Unrelated native input changed from Steer21")
    descriptor = owner.read_json(stage / "receipt.json")["modules"]["steer"]
    owner.require(descriptor["tls49"] == prior["tls49"], "Wrong native TLS input")
    donor_runtime = owner.archives_for_stage(stage, descriptor)["runtime"]
    fresh = {}
    for abi in owner.ABIS:
        name = f"jni/{abi}/libsteer_vpn.so"
        data = donor_runtime[name]
        owner.require(data != prior_archives["runtime"][name]
                      and b"Java_org_steer_core_SteerCore_nativeLiveTcpSchema" in data
                      and b"Java_org_steer_core_SteerCore_liveTcpRowsNative" in data,
                      f"Missing newly built Steer live TCP symbols for {abi}")
        verify_load_alignment(data)
        fresh[name] = data
    return fresh, new_sources


def compiled_entries(source, archives, javac, android):
    with tempfile.TemporaryDirectory(prefix="steer-live-java-", dir=owner.BUILD_ROOT) as temp:
        scratch = Path(temp)
        classes = scratch / "classes"
        classes.mkdir()
        cp = [android]
        for kind, archive in archives.items():
            path = scratch / (kind + ".jar")
            path.write_bytes(archive["classes.jar"])
            cp.append(path)
        spi_dir = owner.STEER / owner.SPI_DIR
        # The Steer21 source manifest pins the host interface used for these classes.
        spi_rows = files(BASE)
        spi = sorted(spi_dir.glob("*.java"))
        owner.require(spi, "Missing SPI files")
        for path in spi:
            owner.checked_bytes(path, spi_rows["source/" + path.relative_to(owner.STEER).as_posix()])
        subprocess.run([str(javac), "--release", "17", "-encoding", "UTF-8", "-classpath",
                        os.pathsep.join(map(str, cp)), "-d", str(classes), *map(str, spi),
                        *map(str, (source / name for name, _ in JAVA.values()))], check=True)
        result = {}
        for kind, (_, prefix) in JAVA.items():
            names = [path for path in (classes / prefix).parent.glob(Path(prefix).name + "*.class")
                     if owner.owned_class(path.relative_to(classes).as_posix(), (prefix,))]
            result[kind] = {path.relative_to(classes).as_posix(): path.read_bytes() for path in names}
            owner.require(prefix + ".class" in result[kind], f"Missing {kind} live TCP class")
        return result


def payload(archives, entries, elf):
    result = {kind: dict(files) for kind, files in archives.items()}
    for kind, (_, prefix) in JAVA.items():
        classes = owner.zip_entries(result[kind]["classes.jar"])
        classes = {k: v for k, v in classes.items() if not owner.owned_class(k, (prefix,))}
        classes.update(entries[kind])
        result[kind]["classes.jar"] = owner.zip_bytes(classes)
    result["runtime"].update(elf)
    return result


def proof_value(donor, source_sha, entries, elf, javac, android):
    logs = {}
    for abi in owner.ABIS:
        configure = donor.parent / f"configure-{abi}.log"
        owner.require(CLANG.as_posix().casefold() in configure.read_text(encoding="utf-8").casefold(),
                      f"Missing pinned donor NDK in {abi} configure log")
        for name in (configure, donor.parent / f"build-{abi}.log"):
            logs[name.name] = hash_file(name)
    return {
        "state": "UNSIGNED_SOURCE_BOUND_AARS",
        "baselineReceiptSha256": BASE_RECEIPT,
        "nativeDonorReceiptSha256": hash_file(donor / "receipt.json"),
        "nativeDonorProofSha256": hash_file(donor / "steer/owner-proof.json"),
        "sourceSha256": source_sha,
        "producerSha256": hash_file(Path(__file__)),
        "javacSha256": hash_file(javac),
        "androidJarSha256": hash_file(android),
        "ndkSourcePropertiesSha256": hash_file(NDK / "source.properties"),
        "ndkClangSha256": hash_file(CLANG),
        "nativeBuildLogs": logs,
        "native": {name: owner.digest(data) for name, data in sorted(elf.items())},
        "classes": {name: owner.digest(data) for pack in entries.values() for name, data in sorted(pack.items())},
    }


def descriptor_for(prior, source_sha, proof, artifacts, version):
    result = dict(prior)
    # The exact parent verification is bound above. Its proof does not describe the new ELF/classes.
    result.pop(asis.PROOF_FIELD)
    result.update(versionCode=version, moduleVersion=f"0.3.3-mcrf.{version}",
                  sourceVersion=f"0.3.3-mcrf-live-tcp.{version}", sourceSha256=source_sha,
                  liveTcpContract=1, liveTcpProofSha256=proof, artifacts=artifacts)
    return result


def verify(stage, donor, javac, android, version):
    prior, archives = baseline(javac, android)
    elf, donor_sources = checked_donor(donor, prior, archives)
    directory = stage / "steer"
    source_sha = hash_file(directory / "source-manifest.json")
    actual = files(stage)
    expected = files(BASE)
    for name in CHANGED:
        key = "source/" + name
        row = donor_sources[key]
        owner.checked_bytes(directory / "sources" / name, row)
        expected[key] = row
    owner.require(actual == expected, "Unexpected source closure changes")
    for name in asis.INHERITED | set(asis.SOURCES):
        owner.checked_bytes(directory / "sources" / name, expected["source/" + name])
    for item in prior["bundledDependencies"]:
        owner.checked_bytes(directory / item["file"], item)
    for item in prior["licenses"]:
        owner.checked_bytes(directory / "licenses" / item["file"], item)
    entries = compiled_entries(directory / "sources", archives, javac, android)
    expected_proof = proof_value(donor, source_sha, entries, elf, javac, android)
    owner.require(owner.read_json(directory / PROOF) == expected_proof, "Wrong Steer live TCP proof")
    descriptor = owner.read_json(stage / "receipt.json")["modules"]["steer"]
    wanted = descriptor_for(prior, source_sha, hash_file(directory / PROOF), descriptor["artifacts"], version)
    owner.require(descriptor == wanted, "Wrong Steer live TCP descriptor")
    existing = owner.archives_for_stage(stage, descriptor)
    rebuilt = payload(archives, entries, elf)
    # Class inventory is compared by exact decompressed bytes.
    for bundle in (existing, rebuilt):
        for kind in JAVA:
            bundle[kind]["classes.jar"] = owner.zip_entries(bundle[kind]["classes.jar"])
    owner.require(existing == rebuilt, "AAR payload differs from source-bound overlay")


def build(stage, donor, javac, android, version):
    stage = stage.resolve()
    owner.require(stage.parent == owner.BUILD_ROOT.resolve() and stage.name.startswith("steer-live-tcp-"),
                  "Use a new isolated Steer stage")
    prior, archives = baseline(javac, android)
    elf, donor_sources = checked_donor(donor, prior, archives)
    old_sources = files(BASE)
    retained = {}
    for name in asis.INHERITED | set(asis.SOURCES):
        if name not in CHANGED:
            retained[name] = owner.checked_bytes(BASE / "steer/sources" / name, old_sources["source/" + name])
    changes = {name: owner.checked_bytes(owner.STEER / name, donor_sources["source/" + name]) for name in CHANGED}
    stage.mkdir()
    package = stage / "primary-stage"
    directory = package / "steer"
    directory.mkdir(parents=True)
    for name, data in (retained | changes).items():
        owner.write_bytes(directory / "sources" / name, data)
    for name in changes:
        old_sources["source/" + name] = donor_sources["source/" + name]
    owner.write_json(directory / "source-manifest.json", sorted(old_sources.values(), key=lambda row: row["path"]))
    source_sha = hash_file(directory / "source-manifest.json")
    entries = compiled_entries(directory / "sources", archives, javac, android)
    owner.write_json(directory / PROOF, proof_value(donor, source_sha, entries, elf, javac, android))
    artifacts = [{"file": kind + ".aar", **owner.write_bytes(directory / (kind + ".aar"), owner.zip_bytes(content))}
                 for kind, content in payload(archives, entries, elf).items()]
    for key in ("licenses", "bundledDependencies"):
        for row in prior[key]:
            target = ("licenses/" if key == "licenses" else "") + row["file"]
            owner.write_bytes(directory / target, owner.checked_bytes(BASE / "steer" / target, row))
    descriptor = descriptor_for(prior, source_sha, hash_file(directory / PROOF), artifacts, version)
    owner.write_json(package / "receipt.json", {"version": 1, "modules": {"steer": descriptor}})
    verify(package, donor, javac, android, version)
    print(f"STEER_LIVE_TCP_PRIMARY_STAGE={package}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--build", type=Path)
    mode.add_argument("--verify", type=Path)
    parser.add_argument("--native-donor", type=Path, required=True)
    parser.add_argument("--candidate-code", type=int, required=True)
    parser.add_argument("--javac", type=Path, default=Path("C:/Program Files/Java/jdk-17/bin/javac.exe"))
    parser.add_argument("--android-jar", type=Path, default=owner.SDK / "platforms/android-34/android.jar")
    args = parser.parse_args()
    owner.require(21 < args.candidate_code <= 2100000000, "Choose an unpublished candidate code")
    if args.build:
        build(args.build, args.native_donor, args.javac, args.android_jar, args.candidate_code)
    else:
        verify(args.verify, args.native_donor, args.javac, args.android_jar, args.candidate_code)
        print("PASS source-bound Steer live TCP AAR stage")


if __name__ == "__main__":
    main()
