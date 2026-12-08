# MCRF olcRTC engine

MCRF now stages the DION-capable fork `ghostlane-project/olcrtc` at commit
`353c5eb0ea1f6f09e778c2a303ff13a3ad0998e3` (Apache-2.0). The complete
upstream `LICENSE` and `NOTICE` are copied into the module and packaged with
it. The MCRF transport adapter remains based on
`ttrroyy/qThroneMobile@8463d3397b0a8522f92811f5c0698679ab8efc77` and retains
its GPL-3.0 notice.

The provider allowlist retains Jitsi, Telemost and WB Stream and adds DION.
Provider and transport options, credentials, DNS, device identity, SOCKS
ownership, readiness signaling and the existing 10s/15s/four-failure
liveness behavior remain in the MCRF adapter. DION is restricted to
`vp8channel`; unsupported combinations are rejected before startup. DION room
slugs, `dion://` links and canonical HTTPS meeting links are accepted. The
optional DION `showWeb=true` query is removed when MCRF canonicalizes a link.

The Android deployment recipe builds the pinned olcRTC server on Debian or
Ubuntu VPS hosts and runs it as a restricted systemd service for a meeting
that already exists with guest access enabled. It checks the Go toolchain archive against pinned
SHA-256 values for amd64 and arm64, verifies the source commit, keeps the DION
key in a root-owned group-readable config, and creates an importable MCRF
profile. It does not create DION meetings, configure a firewall or open an
incoming port. A successful systemd start confirms the process is active; it
does not prove that the relay joined the meeting or carried traffic.

The source changes and focused regression tests are present. Host/native
engine checks, Android module packaging, and device/network acceptance remain
pending the coordinated P3/P4 verification batch. Do not describe the DION
path as runtime-accepted until those gates pass.
