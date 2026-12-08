"""Produce the Steer 21 AsIs worker on the exact retained Steer 20 scale stage."""

import argparse
import json
import os
from pathlib import Path
import subprocess
import tempfile

import provider_geo_scale_producer as scale


batch = scale.batch
owner = scale.owner
BASE = owner.BUILD_ROOT / "steer-provider-geo-batch-v20-scale/primary-stage"
BASE_RECEIPT_SHA = "ce569dee3438d8a8a82e33a17d7e4876e41caa6dc4110f19cb7ab7f204b14276"
SCALE_PRODUCER_SHA = "711e34cb26e3b3adc64ce01fe2607a72da14d33d8e71a9f606f18250f6bcb05b"
CAPABILITY = "literal_ip_asis_v1"
PROOF = "provider-happ-asis-proof.json"
PROOF_FIELD = "providerHappAsIsProofSha256"
PREFIXES = ("org/steer/core/DomainPolicy", "org/steer/core/McrfPreparation")
SOURCES = tuple("android-vpn/core/src/main/java/" + name + ".java" for name in PREFIXES)
INHERITED = set(batch.SOURCES) | set(batch.previous.SOURCES)


def baseline(javac, android):
    owner.require(owner.digest(Path(scale.__file__).read_bytes()) == SCALE_PRODUCER_SHA
                  and owner.digest((BASE / "receipt.json").read_bytes()) == BASE_RECEIPT_SHA,
                  "Changed retained Steer 20 scale stage")
    scale.verify(BASE, javac, android)
    descriptor = owner.read_json(BASE / "receipt.json")["modules"]["steer"]
    return descriptor, owner.archives_for_stage(BASE, descriptor)


def manifest(directory, write=False):
    former = {row["path"]: row for row in owner.read_json(BASE / "steer/source-manifest.json")}
    name = directory / "source-manifest.json"
    if write:
        rows = dict(former)
        for path in INHERITED - set(SOURCES):
            data = owner.checked_bytes(BASE / "steer/sources" / path, rows["source/" + path])
            owner.write_bytes(directory / "sources" / path, data)
        for path in SOURCES:
            data = (owner.STEER / path).read_bytes()
            rows["source/" + path] = {"path": "source/" + path, **owner.write_bytes(directory / "sources" / path, data)}
        owner.write_json(name, sorted(rows.values(), key=lambda row: row["path"]))
    items = owner.read_json(name)
    actual = {row["path"]: row for row in items}
    changed = {"source/" + name for name in SOURCES}
    owner.require(len(items) == len(actual) and actual.keys() == former.keys() | changed, "Changed source inventory")
    owner.require(all(actual[name] == row for name, row in former.items() if name not in changed),
                  "Changed unrelated source closure")
    for path in INHERITED | set(SOURCES):
        owner.checked_bytes(directory / "sources" / path, actual["source/" + path])
    return owner.digest(name.read_bytes())


def compiled_overlay(directory, archives, javac, android):
    with tempfile.TemporaryDirectory(prefix="steer-happ-asis-", dir=owner.BUILD_ROOT) as temp:
        scratch = Path(temp)
        classes = scratch / "classes"
        classes.mkdir()
        classpath = [android]
        for kind, archive in archives.items():
            path = scratch / (kind + ".jar")
            path.write_bytes(archive["classes.jar"])
            classpath.append(path)
        subprocess.run([str(javac), "--release", "17", "-encoding", "UTF-8", "-classpath",
                        os.pathsep.join(map(str, classpath)), "-d", str(classes),
                        *map(str, (directory / "sources" / name for name in SOURCES))], check=True)
        compiled = {path.relative_to(classes).as_posix(): path.read_bytes() for path in classes.rglob("*.class")}
    owner.require(all(owner.owned_class(name, PREFIXES) for name in compiled)
                  and all(prefix + ".class" in compiled for prefix in PREFIXES), "Unexpected AsIs overlay class inventory")
    return compiled


def overlay(archives, compiled):
    runtime = dict(archives["runtime"])
    classes = owner.zip_entries(runtime["classes.jar"])
    classes = {name: data for name, data in classes.items() if not owner.owned_class(name, PREFIXES)}
    classes.update(compiled)
    runtime["classes.jar"] = owner.zip_bytes(classes)
    capabilities = json.loads(runtime[batch.CAPABILITIES])
    owner.require(capabilities.get("geo_selector_limit") == 2048 and "happ_domain_strategy" not in capabilities,
                  "Invalid baseline capability")
    capabilities["happ_domain_strategy"] = CAPABILITY
    runtime[batch.CAPABILITIES] = json.dumps(capabilities, ensure_ascii=False, separators=(",", ":")).encode("utf-8") + b"\n"
    return {**archives, "runtime": runtime}


def descriptor_for(prior, source_sha):
    result = dict(prior)
    result.pop(scale.PROOF_FIELD)
    result.update(versionCode=21, moduleVersion="0.3.3-mcrf.21", sourceVersion="0.3.3-mcrf-provider-happ-asis.21",
                  sourceSha256=source_sha, happAsIsContract=1)
    return result


def proof(compiled, javac, android):
    return dict(state="JAVA_HAPP_ASIS_OVERLAY_VERIFIED_NATIVE_RETAINED", baseReceiptSha256=BASE_RECEIPT_SHA,
                scaleProducerSha256=SCALE_PRODUCER_SHA, producerSha256=owner.digest(Path(__file__).read_bytes()),
                javacSha256=owner.digest(javac.read_bytes()), androidJarSha256=owner.digest(android.read_bytes()),
                classes={name: owner.digest(data) for name, data in sorted(compiled.items())})


def verify(stage, javac, android):
    prior, archives = baseline(javac, android)
    directory = stage / "steer"
    descriptor = owner.read_json(stage / "receipt.json")["modules"]["steer"]
    expected = descriptor_for(prior, manifest(directory))
    expected[PROOF_FIELD] = owner.digest((directory / PROOF).read_bytes())
    expected["artifacts"] = descriptor["artifacts"]
    owner.require(descriptor == expected, "Changed module contract")
    compiled = compiled_overlay(directory, archives, javac, android)
    owner.require(owner.read_json(directory / PROOF) == proof(compiled, javac, android), "Changed Java AsIs proof")
    actual = owner.archives_for_stage(stage, descriptor)
    wanted = overlay(archives, compiled)
    for pack in (actual, wanted):
        runtime = pack["runtime"]
        runtime["classes.jar"] = owner.zip_entries(runtime["classes.jar"])
    owner.require(actual == wanted, "Changed retained payload or AsIs classes")
    adapter_row = next(row for row in prior["artifacts"] if row["file"] == "adapter.aar")
    owner.require((directory / "adapter.aar").read_bytes() ==
                  owner.checked_bytes(BASE / "steer/adapter.aar", adapter_row), "Changed retained adapter bytes")
    for row in prior["bundledDependencies"]:
        owner.checked_bytes(directory / row["file"], row)
    for row in prior["licenses"]:
        owner.checked_bytes(directory / "licenses" / row["file"], row)


def build(stage, javac, android):
    stage = stage.resolve()
    owner.require(stage.parent == owner.BUILD_ROOT.resolve() and stage.name.startswith("steer-provider-happ-asis-v21-"),
                  "Use a fresh steer-provider-happ-asis-v21-* stage under the Android build root")
    prior, archives = baseline(javac, android)
    stage.mkdir()
    package = stage / "primary-stage"
    directory = package / "steer"
    directory.mkdir(parents=True)
    descriptor = descriptor_for(prior, manifest(directory, write=True))
    compiled = compiled_overlay(directory, archives, javac, android)
    owner.write_json(directory / PROOF, proof(compiled, javac, android))
    descriptor[PROOF_FIELD] = owner.digest((directory / PROOF).read_bytes())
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
    print("STEER_PROVIDER_HAPP_ASIS_PRIMARY_STAGE=" + str(package))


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
        print("PASS source-bound AsIs overlay and retained scale payload")
    else:
        build(args.build, args.javac, args.android_jar)


if __name__ == "__main__":
    main()
