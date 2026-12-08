"""Source-bound Java-only Geo selector update over the verified Steer owner-18 payload.

This does not rebuild or re-attest native code. Both ELF files, the adapter,
dependencies, assets and keep rules remain byte-identical to the pinned owner
stage. Only the two named worker Java classes (including nested classes) change.
"""
import argparse
import copy
import os
from pathlib import Path
import subprocess
import tempfile

import owner_isolation_producer as owner


ROOT = owner.REPOSITORY
BASE = owner.BUILD_ROOT / "steer-owner-v18-20261120-r2/primary-stage"
BASE_RECEIPT = "a9405f049ca7a5c92169e865e9f67b3b0096e71495bb2470f51400a988e3cd26"
PREFIXES = ("org/steer/core/PinnedGeoRuleSets", "org/steer/core/SrsAddressSet")
SOURCES = tuple("android-vpn/core/src/main/java/" + prefix + ".java" for prefix in PREFIXES)
VERSION = 19


def base_payload():
    owner.require(owner.digest((BASE / "receipt.json").read_bytes()) == BASE_RECEIPT, "Changed pinned owner-18 receipt")
    owner.verify(BASE)
    descriptor = owner.read_json(BASE / "receipt.json")["modules"]["steer"]
    return descriptor, owner.archives_for_stage(BASE, descriptor)


def compile_overlay(source, scratch, archives, javac, android):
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
    owner.require(result and all(owner.owned_class(name, PREFIXES) for name in result), "Unexpected overlay Java class")
    owner.require(all(prefix + ".class" in result for prefix in PREFIXES), "Missing overlay Java class")
    return result


def verify(stage, javac, android):
    baseline, prior = base_payload()
    descriptor = owner.read_json(stage / "receipt.json")["modules"]["steer"]
    directory = stage / "steer"
    proof_path = directory / "provider-geo-proof.json"
    proof = owner.read_json(proof_path)
    owner.require(descriptor.get("versionCode") == VERSION and descriptor.get("geoSelectorAttributes") == 1,
                  "Provider Geo module version/contract required")
    owner.require(owner.digest(proof_path.read_bytes()) == descriptor.get("providerGeoProofSha256"), "Changed Geo proof")
    owner.require(proof.get("state") == "JAVA_OVERLAY_VERIFIED_NATIVE_RETAINED"
                  and proof.get("baseReceiptSha256") == BASE_RECEIPT
                  and proof.get("producerSha256") == owner.digest(Path(__file__).read_bytes()), "Invalid Geo proof authority")
    expected = copy.deepcopy(baseline)
    expected.pop("ownerProofSha256", None)
    expected.update(versionCode=VERSION, moduleVersion="0.3.3-mcrf.19", sourceVersion="0.3.3-mcrf-provider-geo.19", geoSelectorAttributes=1)
    for key in ("sourceSha256", "artifacts", "providerGeoProofSha256"):
        expected[key] = descriptor.get(key)
    owner.require(expected == descriptor, "Unrelated module contract changed")
    manifest_path = directory / "source-manifest.json"
    owner.require(owner.digest(manifest_path.read_bytes()) == descriptor["sourceSha256"], "Changed source closure")
    manifest = owner.read_json(manifest_path)
    source_rows = {row["path"]: row for row in manifest}
    old_rows = {row["path"]: row for row in owner.read_json(BASE / "steer/source-manifest.json")}
    overlay_paths = {"source/" + name for name in SOURCES}
    owner.require(len(source_rows) == len(manifest) and source_rows.keys() == old_rows.keys() | overlay_paths, "Changed source inventory")
    for name, row in old_rows.items():
        if name not in overlay_paths:
            owner.require(source_rows[name] == row, "Unrelated source closure changed")
    for name in SOURCES:
        owner.checked_bytes(directory / "sources" / name, source_rows["source/" + name])
    owner.require(proof["javacSha256"] == owner.digest(javac.read_bytes())
                  and proof["androidJarSha256"] == owner.digest(android.read_bytes()), "Changed Java compiler/platform")
    with tempfile.TemporaryDirectory(prefix="sg19v-", dir=owner.BUILD_ROOT) as temp:
        compiled = compile_overlay(directory / "sources", Path(temp), prior, javac, android)
    actual = owner.archives_for_stage(stage, descriptor)
    adapter_row = next(row for row in baseline["artifacts"] if row["file"] == "adapter.aar")
    owner.require((directory / "adapter.aar").read_bytes() == owner.checked_bytes(BASE / "steer/adapter.aar", adapter_row), "Changed adapter AAR bytes")
    for kind, old in prior.items():
        new = actual[kind]
        owner.require(old.keys() == new.keys(), "Changed AAR inventory")
        for name, data in old.items():
            if kind != "runtime" or name != "classes.jar":
                owner.require(new[name] == data, "Changed retained native/assets/adapter/keep rules")
    old_classes = owner.zip_entries(prior["runtime"]["classes.jar"])
    new_classes = owner.zip_entries(actual["runtime"]["classes.jar"])
    owner.require({k: v for k, v in old_classes.items() if not owner.owned_class(k, PREFIXES)}
                  == {k: v for k, v in new_classes.items() if not owner.owned_class(k, PREFIXES)}, "Changed unrelated worker classes")
    owner.require({k: v for k, v in new_classes.items() if owner.owned_class(k, PREFIXES)} == compiled,
                  "Packaged Java differs from compiled source")
    owner.require(proof["classes"] == {name: owner.digest(data) for name, data in sorted(compiled.items())}, "Changed class proof")
    for row in baseline["bundledDependencies"]:
        owner.checked_bytes(directory / row["file"], row)
    for row in baseline["licenses"]:
        owner.checked_bytes(directory / "licenses" / row["file"], row)
    return descriptor


def build(stage, javac, android):
    stage = stage.resolve()
    owner.require(stage.parent == owner.BUILD_ROOT.resolve() and stage.name.startswith("steer-provider-geo-"),
                  "Use a new steer-provider-geo-* stage under the Android build root")
    baseline, archives = base_payload()
    stage.mkdir()
    package = stage / "primary-stage"
    directory = package / "steer"
    directory.mkdir(parents=True)
    manifest = owner.read_json(BASE / "steer/source-manifest.json")
    rows = {row["path"]: row for row in manifest}
    for name in SOURCES:
        data = (owner.STEER / name).read_bytes()
        rows["source/" + name] = {"path": "source/" + name, **owner.write_bytes(directory / "sources" / name, data)}
    owner.write_json(directory / "source-manifest.json", sorted(rows.values(), key=lambda row: row["path"]))
    with tempfile.TemporaryDirectory(prefix="sg19-", dir=owner.BUILD_ROOT) as temp:
        compiled = compile_overlay(directory / "sources", Path(temp), archives, javac, android)
    classes = owner.zip_entries(archives["runtime"]["classes.jar"])
    classes = {k: v for k, v in classes.items() if not owner.owned_class(k, PREFIXES)}
    classes.update(compiled)
    archives["runtime"]["classes.jar"] = owner.zip_bytes(classes)
    descriptor = copy.deepcopy(baseline)
    descriptor.pop("ownerProofSha256", None)
    descriptor.update(versionCode=VERSION, moduleVersion="0.3.3-mcrf.19", sourceVersion="0.3.3-mcrf-provider-geo.19",
                      sourceSha256=owner.digest((directory / "source-manifest.json").read_bytes()), geoSelectorAttributes=1)
    descriptor["artifacts"] = [{"file": kind + ".aar", **owner.write_bytes(directory / (kind + ".aar"),
                               owner.zip_bytes(data) if kind == "runtime" else (BASE / "steer" / (kind + ".aar")).read_bytes())}
                               for kind, data in archives.items()]
    for row in baseline["bundledDependencies"]:
        owner.write_bytes(directory / row["file"], owner.checked_bytes(BASE / "steer" / row["file"], row))
    for row in baseline["licenses"]:
        owner.write_bytes(directory / "licenses" / row["file"], owner.checked_bytes(BASE / "steer/licenses" / row["file"], row))
    proof = dict(state="JAVA_OVERLAY_VERIFIED_NATIVE_RETAINED", baseReceiptSha256=BASE_RECEIPT,
                 producerSha256=owner.digest(Path(__file__).read_bytes()), javacSha256=owner.digest(javac.read_bytes()),
                 androidJarSha256=owner.digest(android.read_bytes()), classes={name: owner.digest(data) for name, data in sorted(compiled.items())})
    owner.write_json(directory / "provider-geo-proof.json", proof)
    descriptor["providerGeoProofSha256"] = owner.digest((directory / "provider-geo-proof.json").read_bytes())
    owner.write_json(package / "receipt.json", {"version": 1, "modules": {"steer": descriptor}})
    verify(package, javac, android)
    print("STEER_PROVIDER_GEO_PRIMARY_STAGE=" + str(package))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--build", type=Path)
    mode.add_argument("--verify", type=Path)
    parser.add_argument("--javac", type=Path, default=Path("C:/Program Files/Java/jdk-17/bin/javac.exe"))
    parser.add_argument("--android-jar", type=Path, default=owner.SDK / "platforms/android-34/android.jar")
    args = parser.parse_args()
    if args.verify:
        verify(args.verify, args.javac, args.android_jar)
        print("PASS source-bound provider Geo Java; retained dual-ABI native/adapter payload")
    else:
        build(args.build, args.javac, args.android_jar)


if __name__ == "__main__":
    main()
