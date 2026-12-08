"""Produce a separate 2,048-selector Steer 20 stage without changing the R5 verifier."""

import argparse
import json
from pathlib import Path

import provider_geo_batch_producer as batch


owner = batch.owner
SELECTOR_LIMIT = 2048
BATCH_PRODUCER_SHA = "947570de758583d86df146c749702412ab640732bb3cb307ded08b32f8082064"
PROOF = "provider-geo-scale-proof.json"
PROOF_FIELD = "providerGeoScaleProofSha256"


def baseline(javac, android):
    owner.require(owner.digest(Path(batch.__file__).read_bytes()) == BATCH_PRODUCER_SHA,
                  "Changed retained R5 producer")
    return batch.baseline(javac, android)


def descriptor_for(prior, directory):
    descriptor = batch.updated_descriptor(prior)
    descriptor.update(sourceVersion="0.3.3-mcrf-provider-geo-scale.20", geoSelectorLimit=SELECTOR_LIMIT,
                      sourceSha256=owner.digest((directory / "source-manifest.json").read_bytes()))
    return descriptor


def overlay(archives, compiled):
    result = batch.overlay(archives, compiled)
    runtime = result["runtime"]
    capabilities = json.loads(runtime[batch.CAPABILITIES])
    capabilities["geo_selector_limit"] = SELECTOR_LIMIT
    runtime[batch.CAPABILITIES] = json.dumps(capabilities, ensure_ascii=False, separators=(",", ":")).encode("utf-8") + b"\n"
    return result


def proof(compiled, javac, android):
    result = batch.proof(compiled, javac, android)
    result.update(state="JAVA_GEO_SCALE_OVERLAY_VERIFIED_NATIVE_RETAINED",
                  batchProducerSha256=BATCH_PRODUCER_SHA,
                  producerSha256=owner.digest(Path(__file__).read_bytes()), selectorLimit=SELECTOR_LIMIT)
    return result


def verify(stage, javac, android):
    prior, archives = baseline(javac, android)
    directory = stage / "steer"
    descriptor = owner.read_json(stage / "receipt.json")["modules"]["steer"]
    batch.source_manifest(directory)
    expected = descriptor_for(prior, directory)
    expected[PROOF_FIELD] = owner.digest((directory / PROOF).read_bytes())
    expected["artifacts"] = descriptor["artifacts"]
    owner.require(descriptor == expected, "Changed module contract")
    compiled = batch.compile_overlay(directory / "sources", archives, javac, android)
    owner.require(owner.read_json(directory / PROOF) == proof(compiled, javac, android), "Changed Java Geo scale proof")
    actual = owner.archives_for_stage(stage, descriptor)
    wanted = overlay(archives, compiled)
    for group in (actual, wanted):
        runtime = group["runtime"]
        runtime["classes.jar"] = owner.zip_entries(runtime["classes.jar"])
    owner.require(actual == wanted, "Changed retained payload or Geo scale classes")
    adapter_row = next(row for row in prior["artifacts"] if row["file"] == "adapter.aar")
    owner.require((directory / "adapter.aar").read_bytes() ==
                  owner.checked_bytes(batch.BASE / "steer/adapter.aar", adapter_row),
                  "Changed retained adapter bytes")
    for row in prior["bundledDependencies"]:
        owner.checked_bytes(directory / row["file"], row)
    for row in prior["licenses"]:
        owner.checked_bytes(directory / "licenses" / row["file"], row)


def build(stage, javac, android):
    stage = stage.resolve()
    owner.require(stage.parent == owner.BUILD_ROOT.resolve() and stage.name.startswith("steer-provider-geo-batch-v20-scale"),
                  "Use a fresh steer-provider-geo-batch-v20-scale stage under the Android build root")
    prior, archives = baseline(javac, android)
    stage.mkdir()
    package = stage / "primary-stage"
    directory = package / "steer"
    directory.mkdir(parents=True)
    batch.source_manifest(directory, write=True)
    descriptor = descriptor_for(prior, directory)
    compiled = batch.compile_overlay(directory / "sources", archives, javac, android)
    owner.write_json(directory / PROOF, proof(compiled, javac, android))
    descriptor[PROOF_FIELD] = owner.digest((directory / PROOF).read_bytes())
    descriptor["artifacts"] = [
        {"file": kind + ".aar", **owner.write_bytes(directory / (kind + ".aar"),
            owner.zip_bytes(archive) if kind == "runtime" else (batch.BASE / "steer/adapter.aar").read_bytes())}
        for kind, archive in overlay(archives, compiled).items()
    ]
    for row in prior["bundledDependencies"]:
        owner.write_bytes(directory / row["file"], owner.checked_bytes(batch.BASE / "steer" / row["file"], row))
    for row in prior["licenses"]:
        owner.write_bytes(directory / "licenses" / row["file"], owner.checked_bytes(batch.BASE / "steer/licenses" / row["file"], row))
    owner.write_json(package / "receipt.json", {"version": 1, "modules": {"steer": descriptor}})
    verify(package, javac, android)
    print("STEER_PROVIDER_GEO_SCALE_PRIMARY_STAGE=" + str(package))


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
        print("PASS source-bound 2,048-selector overlay and retained native payload")
    else:
        build(args.build, args.javac, args.android_jar)


if __name__ == "__main__":
    main()
