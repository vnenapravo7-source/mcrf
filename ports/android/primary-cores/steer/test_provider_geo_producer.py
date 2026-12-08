"""Exercise the actual Java-overlay verifier, including forged fresh digests.

Set STEER_PROVIDER_GEO_STAGE to a freshly built primary-stage. Tests never alter
the candidate or retained owner baseline; mutations affect a disposable copy.
"""
import copy
import os
from pathlib import Path
import shutil
import tempfile
import unittest

import provider_geo_producer as geo


class ProviderGeoProofTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.source = Path(os.environ["STEER_PROVIDER_GEO_STAGE"]).resolve()
        cls.temp = tempfile.TemporaryDirectory(prefix="sg19-tests-", dir=geo.owner.BUILD_ROOT)
        cls.stage = Path(cls.temp.name).resolve() / "primary-stage"
        if cls.stage.parent.parent != geo.owner.BUILD_ROOT.resolve():
            raise ValueError("Unexpected disposable stage")
        shutil.copytree(cls.source, cls.stage)
        cls.javac = Path("C:/Program Files/Java/jdk-17/bin/javac.exe")
        cls.android = geo.owner.SDK / "platforms/android-34/android.jar"

    @classmethod
    def tearDownClass(cls):
        cls.temp.cleanup()

    def verify(self):
        return geo.verify(self.stage, self.javac, self.android)

    def test_valid_source_bound_candidate(self):
        self.assertEqual(19, self.verify()["versionCode"])

    def test_unbound_source_change_refused(self):
        path = self.stage / "steer/sources" / geo.SOURCES[0]
        previous = path.read_bytes()
        try:
            path.write_bytes(previous + b"\n// unbound change\n")
            with self.assertRaisesRegex(ValueError, "Changed input"):
                self.verify()
        finally:
            path.write_bytes(previous)

    def test_wrong_version_cannot_use_new_contract(self):
        path = self.stage / "receipt.json"
        previous = path.read_bytes()
        try:
            document = geo.owner.read_json(path)
            document["modules"]["steer"]["versionCode"] = 18
            geo.owner.write_json(path, document)
            with self.assertRaisesRegex(ValueError, "version/contract"):
                self.verify()
        finally:
            path.write_bytes(previous)

    def changed_runtime_refused(self, transform, expected):
        aar = self.stage / "steer/runtime.aar"
        receipt = self.stage / "receipt.json"
        before_aar, before_receipt = aar.read_bytes(), receipt.read_bytes()
        try:
            contents = geo.owner.zip_entries(before_aar)
            transform(contents)
            data = geo.owner.zip_bytes(contents)
            aar.write_bytes(data)
            document = geo.owner.read_json(receipt)
            row = next(row for row in document["modules"]["steer"]["artifacts"] if row["file"] == "runtime.aar")
            row.update(bytes=len(data), sha256=geo.owner.digest(data))
            geo.owner.write_json(receipt, document)
            with self.assertRaisesRegex(ValueError, expected):
                self.verify()
        finally:
            aar.write_bytes(before_aar)
            receipt.write_bytes(before_receipt)

    def test_fresh_native_digest_does_not_authorize_new_elf(self):
        def mutate(contents):
            name = "jni/arm64-v8a/libsteer_vpn.so"
            contents[name] = contents[name][:-1] + bytes([contents[name][-1] ^ 1])
        self.changed_runtime_refused(mutate, "retained native")

    def test_fresh_digest_does_not_authorize_unrelated_worker(self):
        def mutate(contents):
            classes = geo.owner.zip_entries(contents["classes.jar"])
            name = "org/steer/core/WorkerRuleSets.class"
            classes[name] = classes[name][:-1] + bytes([classes[name][-1] ^ 1])
            contents["classes.jar"] = geo.owner.zip_bytes(classes)
        self.changed_runtime_refused(mutate, "unrelated worker")

    def test_new_overlay_digest_still_requires_compiled_source(self):
        def mutate(contents):
            classes = geo.owner.zip_entries(contents["classes.jar"])
            name = "org/steer/core/SrsAddressSet.class"
            classes[name] = classes[name][:-1] + bytes([classes[name][-1] ^ 1])
            contents["classes.jar"] = geo.owner.zip_bytes(classes)
        self.changed_runtime_refused(mutate, "compiled source")


if __name__ == "__main__":
    unittest.main(verbosity=2)
