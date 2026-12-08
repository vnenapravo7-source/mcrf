import json
import pathlib
import tempfile
import unittest
from unittest.mock import patch

import bs_engine_inputs as bs
import bs_live_tcp_contract as contract


class LiveTcpContractTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = pathlib.Path(self.tmp.name)
        self.patch = patch.object(bs, "ROOT", self.root)
        self.patch.start()
        self.sources = {}
        for name in contract.SOURCE_NAMES:
            data = name.encode()
            canonical = self.root / "transports/swg/routing/native" / name
            canonical.parent.mkdir(parents=True, exist_ok=True)
            canonical.write_bytes(data)
            self.sources[name] = bs.sha(canonical)
            for generation in ("g251", "g253"):
                frozen = self.root / "native/adapters" / generation / "rust-client" / name
                frozen.parent.mkdir(parents=True, exist_ok=True)
                frozen.write_bytes(data)
        artifacts = []
        for abi in bs.ABIS:
            path = self.root / (abi + ".so")
            path.write_bytes(b"BS_NATIVE_LIVE_TCP MCRF_BS_LIVE_TCP_RESULT")
            artifacts.append(self.row(path) | {"abi": abi})
        self.rust = {"artifacts": artifacts}
        receipt = self.root / "native/receipt.json"
        receipt.write_text(json.dumps(self.rust))
        log = self.root / "host.log"
        log.write_text("\n".join("test " + name + " ... ok" for name in contract.TEST_NAMES)
                       + "\n8 passed; 0 failed")
        self.proof = dict(schema=1, state="BS_LIVE_TCP_HOST_PROOF_PASS",
                          scope="owned-protected-tcp-no-counters-v1", deviceVerified=False,
                          nativeReceiptSha256=bs.sha(receipt), sources=self.sources,
                          nativeArtifacts={row["abi"]: row["sha256"] for row in artifacts},
                          hostTest=dict(exitCode=0, tests=list(contract.TEST_NAMES), log=self.row(log)))
        self.gate = dict(versionCode=41, liveTcpContract=1, nativeRoutingContract=1,
                         inputs={"rust": self.row(receipt)})
        self.refresh_proof()

    @staticmethod
    def row(path):
        return {"path": str(path), "sha256": bs.sha(path)}

    def refresh_proof(self):
        path = self.root / "proof.json"
        path.write_text(json.dumps(self.proof))
        self.gate["liveTcpProof"] = self.row(path)

    def tearDown(self):
        self.patch.stop()
        self.tmp.cleanup()

    def test_default_is_disabled_and_no_unused_proof(self):
        self.assertEqual(contract.verify({}, {}), 0)
        with self.assertRaises(ValueError):
            contract.verify({"liveTcpProof": {}}, {})

    def test_exact_bound_sources_all_abis_and_host_tests_enable_candidate_only(self):
        self.assertEqual(contract.verify(self.gate, self.rust), 1)

    def test_v40_is_never_relabelled(self):
        self.gate["versionCode"] = 40
        with self.assertRaises(ValueError):
            contract.verify(self.gate, self.rust)

    def test_missing_abi_or_changed_frozen_source_refused(self):
        self.proof["nativeArtifacts"].pop("x86_64")
        self.refresh_proof()
        with self.assertRaises(ValueError):
            contract.verify(self.gate, self.rust)
        self.proof["nativeArtifacts"]["x86_64"] = self.rust["artifacts"][-1]["sha256"]
        self.refresh_proof()
        (self.root / "native/adapters/g251/rust-client/mcrf_bs_live_tcp.rs").write_text("changed")
        with self.assertRaises(ValueError):
            contract.verify(self.gate, self.rust)

    def test_claimed_device_acceptance_and_partial_host_tests_refused(self):
        self.proof["deviceVerified"] = True
        self.refresh_proof()
        with self.assertRaises(ValueError):
            contract.verify(self.gate, self.rust)

    def test_hash_mutation_and_missing_binary_marker_refused(self):
        path = pathlib.Path(self.rust["artifacts"][0]["path"])
        path.write_bytes(b"not-the-frozen-executable")
        with self.assertRaises(ValueError):
            contract.verify(self.gate, self.rust)
        self.rust["artifacts"][0]["sha256"] = bs.sha(path)
        self.proof["nativeArtifacts"]["arm64-v8a"] = bs.sha(path)
        self.refresh_proof()
        with self.assertRaises(ValueError):
            contract.verify(self.gate, self.rust)

    def test_failed_or_changed_test_log_refused(self):
        pathlib.Path(self.proof["hostTest"]["log"]["path"]).write_text("failed")
        with self.assertRaises(ValueError):
            contract.verify(self.gate, self.rust)

    def test_packaged_metadata_requires_exact_integer_and_one_node(self):
        xml = ('  E: meta-data\n'
               '    A: android:name="org.mcrf.engines.bs_live_tcp"\n'
               '    A: android:value=(type 0x10)0x1\n')
        bs.verify_direct_tun_metadata(xml, 1, "bs_live_tcp")
        for invalid in (xml + xml, xml.replace('0x1\n', '0x0\n'),
                        xml.replace('(type 0x10)0x1', '"1"'), ""):
            with self.assertRaises(ValueError):
                bs.verify_direct_tun_metadata(invalid, 1, "bs_live_tcp")
        self.proof["deviceVerified"] = False
        self.proof["hostTest"]["tests"].pop()
        self.refresh_proof()
        with self.assertRaises(ValueError):
            contract.verify(self.gate, self.rust)


if __name__ == "__main__":
    unittest.main()
