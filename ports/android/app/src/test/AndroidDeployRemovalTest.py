import builtins
import io
import json
import os
from pathlib import Path
import stat
import subprocess
import sys
import unittest
from unittest.mock import patch

SOURCE = Path(__file__).parent.parent / "main/kotlin/org/mcrf/client/AndroidDeployRemoval.kt"
SCRIPT = SOURCE.read_text(encoding="utf-8").split('private val python="""', 1)[1].split('""".trimIndent()', 1)[0]
BASE = "/var/lib/mcrf-autodeploy"
UNIT_DIR = "/etc/systemd/system/"


class OwnershipRemoval(unittest.TestCase):
    def simulate(self, root, unit, fault=None):
        receipt = BASE + "/fixture.json"
        files = {
            root: (10, stat.S_IFDIR),
            unit: (11, stat.S_IFREG),
            "/etc/independent": (12, stat.S_IFREG),
        }
        ledger = {}
        commands = []

        def attrs(inode, mode):
            return os.stat_result((mode, inode, 7, 1, 0, 0, 0, 0, 0, 0))

        def exists(path):
            return str(path) in files

        class Reader(io.StringIO):
            def fileno(self):
                return 3

        class Writer(io.StringIO):
            def close(self):
                if not self.closed:
                    ledger.update(json.loads(self.getvalue()))
                    files[receipt] = (1, stat.S_IFREG)
                super().close()

        def systemctl(args, **_):
            commands.append(args)
            if fault == "stop" and args[1] == "stop":
                raise subprocess.CalledProcessError(1, args)

        def run(mode):
            with patch.object(sys, "argv", ["fixture", mode, receipt, root, unit]):
                exec(compile(SCRIPT, str(SOURCE), "exec"), {})

        with patch.object(type(Path()), "mkdir"), patch.object(type(Path()), "resolve", lambda path: path), \
             patch.object(type(Path()), "stat", lambda path: attrs(1, stat.S_IFDIR | 0o700)), \
             patch.object(type(Path()), "lstat", lambda path: attrs(*files[path.as_posix()])), \
             patch("os.path.lexists", exists), patch("os.O_NOFOLLOW", 0x20000, create=True), \
             patch("os.open", return_value=3), patch("os.fstat", return_value=attrs(1, stat.S_IFREG | 0o600)), \
             patch("os.fdopen", side_effect=lambda fd, mode="r": Writer() if mode == "w" else Reader(json.dumps(ledger))), \
             patch.object(builtins, "open", side_effect=lambda _: io.StringIO(f"1 0 7:0 / {root}/mount rw\n" if fault == "mount" else "")), \
             patch("os.unlink", side_effect=lambda path: files.pop(path, None)), \
             patch("os.replace", side_effect=lambda before, after: files.__setitem__(after, files.pop(before))), \
             patch("shutil.rmtree", side_effect=lambda path: files.pop(path)), \
             patch.object(subprocess, "check_output", return_value=("/bad" if fault == "unit" else unit) + "\n"), \
             patch.object(subprocess, "run", side_effect=systemctl):
            with self.assertRaisesRegex(SystemExit, "0"):
                run("record")
            if fault == "replaced":
                files[root] = (15, stat.S_IFDIR)
            if fault == "forged":
                ledger["/etc/independent"] = [7, 12, stat.S_IFREG]
            if fault:
                expected = subprocess.CalledProcessError if fault == "stop" else SystemExit
                with self.assertRaises(expected):
                    run("remove")
                self.assertIn(root, files)
                self.assertIn(unit, files)
                self.assertEqual([x[1] for x in commands], ["stop"] if fault == "stop" else [])
            else:
                run("remove")
                self.assertNotIn(root, files)
                self.assertNotIn(unit, files)
                self.assertEqual([x[1] for x in commands], ["stop", "disable", "daemon-reload"])
                files[root] = (30, stat.S_IFDIR)
                with self.assertRaisesRegex(SystemExit, "0"):
                    run("remove")
                self.assertIn(root, files)
            self.assertIn("/etc/independent", files)

    def test_four_installations(self):
        for root, unit in [
            ("/usr/local/x-ui", "x-ui.service"),
            ("/opt/openflux-deploy", "openflux-panel.service"),
            ("/opt/swg-panel", "swg-panel-server.service"),
            ("/opt/mcrf-olcrtc-dion-test", "mcrf-olcrtc-dion-test.service"),
        ]:
            with self.subTest(unit=unit):
                self.simulate(root, UNIT_DIR + unit)

    def test_ownership_or_mount_mismatch_changes_nothing(self):
        for fault in ("replaced", "mount", "unit", "forged", "stop"):
            with self.subTest(fault=fault):
                self.simulate("/usr/local/x-ui", UNIT_DIR + "x-ui.service", fault)


if __name__ == "__main__":
    unittest.main()
