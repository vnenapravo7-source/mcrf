"""Build and verify the Steer 20 Java worker overlay on the exact Steer 19 stage."""

import argparse
import copy
import json
import os
from pathlib import Path
import subprocess
import tempfile

import owner_isolation_producer as owner
import provider_geo_producer as previous


BASE = owner.BUILD_ROOT / "steer-provider-geo-v19-20261125-r2/primary-stage"
BASE_RECEIPT_SHA = "a13ae5c2124ab5efeb2c6271f65356a633baa1dcaf13a5581faea775405f229e"
CAPABILITIES = "assets/steer-capabilities.json"
PREFIXES = tuple(
    "org/steer/core/" + name
    for name in ("McrfPreparation", "NativeAddressMatch", "PinnedGeoRuleSets", "WorkerRuleSets")
)
SOURCES = tuple("android-vpn/core/src/main/java/" + prefix + ".java" for prefix in PREFIXES)
PROOF = "provider-geo-batch-proof.json"
VERSION = 20
SELECTOR_LIMIT = 256


def baseline(javac, android):
    owner.require(owner.digest((BASE / "receipt.json").read_bytes()) == BASE_RECEIPT_SHA,
                  "Changed pinned Steer 19 receipt")
    descriptor = previous.verify(BASE, javac, android)
    return descriptor, owner.archives_for_stage(BASE, descriptor)


def updated_descriptor(prior):
    result = copy.deepcopy(prior)
    result.pop("providerGeoProofSha256")
    result.update(versionCode=VERSION, moduleVersion="0.3.3-mcrf.20",
                  sourceVersion="0.3.3-mcrf-provider-geo-batch.20", geoSelectorLimit=SELECTOR_LIMIT)
    return result


def compile_overlay(source, archives, javac, android):
    with tempfile.TemporaryDirectory(prefix="steer-geo-batch-", dir=owner.BUILD_ROOT) as temp:
        scratch = Path(temp)
        classes = scratch / "classes"
        classes.mkdir()
        jars = []
        for kind, archive in archives.items():
            path = scratch / (kind + ".jar")
            path.write_bytes(archive["classes.jar"])
            jars.append(path)
        subprocess.run([str(javac), "--release", "17", "-encoding", "UTF-8", "-classpath",
                        os.pathsep.join(map(str, [android, *jars])), "-d", str(classes),
                        *map(str, (source / name for name in SOURCES))], check=True)
        result = {path.relative_to(classes).as_posix(): path.read_bytes() for path in classes.rglob("*.class")}
    owner.require(all(owner.owned_class(name, PREFIXES) for name in result)
                  and all(prefix + ".class" in result for prefix in PREFIXES), "Unexpected Geo overlay class inventory")
    return result


def overlay(archives, compiled):
    result = copy.deepcopy(archives)
    runtime = result["runtime"]
    classes = owner.zip_entries(runtime["classes.jar"])
    classes = {name: data for name, data in classes.items() if not owner.owned_class(name, PREFIXES)}
    classes.update(compiled)
    runtime["classes.jar"] = owner.zip_bytes(classes)
    capabilities = json.loads(runtime[CAPABILITIES])
    owner.require(capabilities.get("geo_rules") == "owned_pinned_geo" and "geo_selector_limit" not in capabilities,
                  "Unexpected baseline Geo capability")
    capabilities["geo_selector_limit"] = SELECTOR_LIMIT
    runtime[CAPABILITIES] = json.dumps(capabilities, ensure_ascii=False, separators=(",", ":")).encode("utf-8") + b"\n"
    return result


def source_manifest(directory, write=False):
    rows = {row["path"]: row for row in owner.read_json(BASE / "steer/source-manifest.json")}
    # The earlier stage records one of these class paths already. Override only
    # the explicitly compiled paths, retaining the full previous source closure.
    manifest = directory / "source-manifest.json"
    if write:
        for name in set(previous.SOURCES) - set(SOURCES):
            data = owner.checked_bytes(BASE / "steer/sources" / name, rows["source/" + name])
            owner.write_bytes(directory / "sources" / name, data)
        for name in SOURCES:
            data = (owner.STEER / name).read_bytes()
            rows["source/" + name] = {"path": "source/" + name, **owner.write_bytes(directory / "sources" / name, data)}
        owner.write_json(manifest, sorted(rows.values(), key=lambda row: row["path"]))
    actual = owner.read_json(manifest)
    indexed = {row["path"]: row for row in actual}
    changed = {"source/" + name for name in SOURCES}
    owner.require(len(indexed) == len(actual) and indexed.keys() == rows.keys() | changed, "Changed source inventory")
    owner.require(all(indexed[name] == row for name, row in rows.items() if name not in changed),
                  "Changed unrelated source closure")
    for name in set(SOURCES) | set(previous.SOURCES):
        owner.checked_bytes(directory / "sources" / name, indexed["source/" + name])
    return owner.digest(manifest.read_bytes())


def proof(compiled, javac, android):
    return dict(state="JAVA_GEO_BATCH_OVERLAY_VERIFIED_NATIVE_RETAINED", baseReceiptSha256=BASE_RECEIPT_SHA,
                producerSha256=owner.digest(Path(__file__).read_bytes()),
                javacSha256=owner.digest(javac.read_bytes()), androidJarSha256=owner.digest(android.read_bytes()),
                classes={name: owner.digest(data) for name, data in sorted(compiled.items())})


def verify(stage, javac, android):
    prior, archives = baseline(javac, android)
    directory = stage / "steer"
    descriptor = owner.read_json(stage / "receipt.json")["modules"]["steer"]
    expected = updated_descriptor(prior)
    expected["sourceSha256"] = source_manifest(directory)
    proof_file = directory / PROOF
    expected["providerGeoBatchProofSha256"] = owner.digest(proof_file.read_bytes())
    expected["artifacts"] = descriptor["artifacts"]
    owner.require(descriptor == expected, "Changed module contract")
    compiled = compile_overlay(directory / "sources", archives, javac, android)
    owner.require(owner.read_json(proof_file) == proof(compiled, javac, android), "Changed Java Geo batch proof")
    actual = owner.archives_for_stage(stage, descriptor)
    expected_archives = overlay(archives, compiled)
    for group in (actual, expected_archives):
        runtime = group["runtime"]
        runtime["classes.jar"] = owner.zip_entries(runtime["classes.jar"])
    owner.require(actual == expected_archives, "Changed retained payload or Geo overlay classes")
    adapter_row = next(row for row in prior["artifacts"] if row["file"] == "adapter.aar")
    owner.require((directory / "adapter.aar").read_bytes() == owner.checked_bytes(BASE / "steer/adapter.aar", adapter_row),
                  "Changed retained adapter bytes")
    for row in prior["bundledDependencies"]:
        owner.checked_bytes(directory / row["file"], row)
    for row in prior["licenses"]:
        owner.checked_bytes(directory / "licenses" / row["file"], row)


def build(stage, javac, android):
    stage = stage.resolve()
    owner.require(stage.parent == owner.BUILD_ROOT.resolve() and stage.name.startswith("steer-provider-geo-batch-"),
                  "Use a fresh steer-provider-geo-batch-* stage under the Android build root")
    prior, archives = baseline(javac, android)
    stage.mkdir()
    package = stage / "primary-stage"
    directory = package / "steer"
    directory.mkdir(parents=True)
    descriptor = updated_descriptor(prior)
    descriptor["sourceSha256"] = source_manifest(directory, write=True)
    compiled = compile_overlay(directory / "sources", archives, javac, android)
    owner.write_json(directory / PROOF, proof(compiled, javac, android))
    descriptor["providerGeoBatchProofSha256"] = owner.digest((directory / PROOF).read_bytes())
    descriptor["artifacts"] = [
        {"file": kind + ".aar", **owner.write_bytes(directory / (kind + ".aar"),
            owner.zip_bytes(archive) if kind == "runtime" else (BASE / "steer/adapter.aar").read_bytes())}
        for kind, archive in overlay(archives, compiled).items()
    ]
    for row in prior["bundledDependencies"]:
        owner.write_bytes(directory / row["file"], owner.checked_bytes(BASE / "steer" / row["file"], row))
    for row in prior["licenses"]:
        owner.write_bytes(directory / "licenses" / row["file"], owner.checked_bytes(BASE / "steer/licenses" / row["file"], row))
    owner.write_json(package / "receipt.json", {"version": 1, "modules": {"steer": descriptor}})
    verify(package, javac, android)
    print("STEER_PROVIDER_GEO_BATCH_PRIMARY_STAGE=" + str(package))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    group = parser.add_mutually_exclusive_group(required=True)
    group.add_argument("--build", type=Path)
    group.add_argument("--verify", type=Path)
    parser.add_argument("--javac", type=Path, default=Path("C:/Program Files/Java/jdk-17/bin/javac.exe"))
    parser.add_argument("--android-jar", type=Path, default=owner.SDK / "platforms/android-34/android.jar")
    args = parser.parse_args()
    if args.verify:
        verify(args.verify, args.javac, args.android_jar)
        print("PASS source-bound provider Geo batch overlay and retained native payload")
    else:
        build(args.build, args.javac, args.android_jar)


if __name__ == "__main__":
    main()
