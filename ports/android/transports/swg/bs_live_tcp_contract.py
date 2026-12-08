"""Opt-in candidate metadata for the BS-owned protected TCP inventory.

This verifies compiled capability, not device acceptance. Main's exact signed
APK allowlist must remain separate until the ordinary module worker is tested.
"""
import json
import pathlib
import bs_engine_inputs as bs

SOURCE_NAMES = ("mcrf_bs_live_tcp.rs", "mcrf_bs_live_tcp_ipc.rs",
                "mcrf_bs_tcp_inspect.rs", "mcrf_bs_bootstrap.rs")
TEST_NAMES = (
    "ipc::tests::exact_generation_and_canonical_signed_positive_numbers_required",
    "ipc::tests::formats_explicit_empty_truncated_and_unavailable_without_raw_data",
    "ipc::tests::replay_wrong_generation_and_throttled_ids_cannot_enqueue",
    "tests::connected_socket_is_dropped_before_its_ticket_on_scope_cancel",
    "tests::disposal_with_retained_tickets_never_restores_a_stale_snapshot",
    "tests::exact_ipv4_ipv6_and_duplicate_endpoints_follow_individual_leases",
    "tests::reports_incomplete_while_omitted_live_sockets_remain",
    "tests::retirement_is_ordered_against_the_bounded_enqueue",
)


def verify(gate, rust):
    advertised = gate.get("liveTcpContract", 0)
    bs.require(type(advertised) is int and advertised in (0, 1), "Invalid BS live TCP contract")
    if advertised == 0:
        bs.require("liveTcpProof" not in gate, "Unused BS live TCP proof")
        return 0
    bs.require(type(gate.get("versionCode")) is int and gate["versionCode"] > 40,
               "BS live TCP metadata requires a new candidate after v40")
    bs.require(gate.get("nativeRoutingContract") == 1, "BS live TCP requires routed worker")
    proof = bs.load(bs.bound(gate["liveTcpProof"]))
    bs.require(proof.get("schema") == 1 and proof.get("state") == "BS_LIVE_TCP_HOST_PROOF_PASS"
               and proof.get("scope") == "owned-protected-tcp-no-counters-v1"
               and proof.get("deviceVerified") is False, "Invalid BS live TCP candidate proof")
    bs.require(proof.get("nativeReceiptSha256") == gate["inputs"]["rust"]["sha256"],
               "BS live TCP proof belongs to another native receipt")
    native_root = bs.bound(gate["inputs"]["rust"]).parent
    bs.require(set(proof["sources"]) == set(SOURCE_NAMES), "Incomplete BS live TCP source proof")
    for name in SOURCE_NAMES:
        expected = proof["sources"][name]
        bs.require(expected == bs.sha(bs.ROOT / "transports/swg/routing/native" / name),
                   "BS live TCP canonical source changed")
        for generation in ("g251", "g253"):
            bs.require(expected == bs.sha(native_root / "adapters" / generation / "rust-client" / name),
                       "BS live TCP compiled source differs")
    bs.require(proof["nativeArtifacts"] == {row["abi"]: row["sha256"] for row in rust["artifacts"]}
               and set(proof["nativeArtifacts"]) == set(bs.ABIS), "BS live TCP ABI proof differs")
    for row in rust["artifacts"]:
        data = bs.bound(row).read_bytes()
        bs.require(all(marker in data for marker in (b"BS_NATIVE_LIVE_TCP", b"MCRF_BS_LIVE_TCP_RESULT")),
                   "BS live TCP command missing from executable")
    host = proof["hostTest"]
    bs.require(host.get("exitCode") == 0 and host.get("tests") == list(TEST_NAMES), "BS live TCP host tests incomplete")
    log = bs.bound(host["log"]).read_text(encoding="utf-8-sig")
    bs.require(all("test " + name + " ... ok" in log for name in TEST_NAMES)
               and "8 passed; 0 failed" in log, "BS live TCP host test log failed")
    return 1


def write_proof(native_receipt, host_log, output):
    native_receipt = bs.regular(native_receipt)
    host_log = bs.regular(host_log)
    output = pathlib.Path(output).absolute()
    pending = output.with_name(output.name + ".pending")
    bs.require(not output.exists() and not pending.exists(), "Fresh BS live TCP proof output required")
    rust = bs.load(native_receipt)
    proof = dict(schema=1, state="BS_LIVE_TCP_HOST_PROOF_PASS", deviceVerified=False,
                 scope="owned-protected-tcp-no-counters-v1", nativeReceiptSha256=bs.sha(native_receipt),
                 sources={name: bs.sha(bs.ROOT / "transports/swg/routing/native" / name) for name in SOURCE_NAMES},
                 nativeArtifacts={row["abi"]: row["sha256"] for row in rust["artifacts"]},
                 hostTest=dict(exitCode=0, tests=list(TEST_NAMES), log={"path":str(host_log),"sha256":bs.sha(host_log)}))
    pending.write_text(json.dumps(proof,indent=2)+"\n",encoding="utf-8")
    try:
        # Candidate-only validation view; never alters an existing package gate.
        verify(dict(versionCode=41,liveTcpContract=1,nativeRoutingContract=1,
                    inputs={"rust":{"path":str(native_receipt),"sha256":bs.sha(native_receipt)}},
                    liveTcpProof={"path":str(pending),"sha256":bs.sha(pending)}),rust)
        pending.rename(output)
    finally:
        if pending.exists():
            pending.unlink()
    return {"path":str(output),"sha256":bs.sha(output),"deviceVerified":False}


if __name__ == "__main__":
    import argparse
    parser = argparse.ArgumentParser()
    parser.add_argument("--gate")
    parser.add_argument("--sha256")
    parser.add_argument("--native-receipt")
    parser.add_argument("--host-log")
    parser.add_argument("--output")
    args = parser.parse_args()
    if args.native_receipt:
        bs.require(args.host_log and args.output and not args.gate and not args.sha256,"Exact native receipt, host log, proof output required")
        print(json.dumps(write_proof(args.native_receipt,args.host_log,args.output)))
        raise SystemExit(0)
    bs.require(args.gate and args.sha256 and not args.host_log and not args.output,"Explicit frozen BS gate required")
    gate_path = pathlib.Path(args.gate)
    bs.require(bs.sha(gate_path) == args.sha256, "Explicit frozen BS gate SHA required")
    gate = json.loads(gate_path.read_text(encoding="utf-8-sig"))
    print(verify(gate, bs.load(bs.bound(gate["inputs"]["rust"]))))
