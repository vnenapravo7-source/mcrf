"""Execute the current DION shell recipe locally with isolated paths and controlled tools."""
import base64
import hashlib
import json
import os
from pathlib import Path
import re
import shlex
import subprocess
import sys
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / "src/main/kotlin/org/mcrf/client/AndroidDeployOlcDion.kt"
BASH = Path("C:/Program Files/Git/bin/bash.exe")
OPERATION = "cb9b7928-24b3-4f34-978a-45b7e6863980"
SERVICE = "mcrf-olcrtc-dion-" + OPERATION.replace("-", "")
COMMIT = "353c5eb0ea1f6f09e778c2a303ff13a3ad0998e3"


def posix(path):
    value = str(path.resolve()).replace("\\", "/")
    return "/" + value[0].lower() + value[2:] if re.match(r"^[A-Za-z]:/", value) else value


def recipe():
    source = SOURCE.read_text(encoding="utf-8-sig")
    literal = source.split("return listOf(", 1)[1].split(').joinToString("\\n")', 1)[0]
    strings = re.findall(r'"(?:\\.|[^"\\])*"', literal)
    lines = [json.loads(value.replace(r"\$", "$")) for value in strings]
    assert len(lines) >= 35 and any("MCRF_RESULT" in line for line in lines)
    data = {"recipe_id": "olcrtc-dion", "operation_id": OPERATION, "service": SERVICE,
            "core_commit": COMMIT, "ready": True, "link_state": "up", "dion_room_joined": True}
    def quoted(value):
        return "'" + value.replace("'", "'\"'\"'") + "'"
    substitutions = {
        "@SERVICE@": SERVICE, "@COMMIT@": COMMIT, "@OPERATION@": OPERATION.replace("-", ""),
        "@ROOM@": quoted("https://dion.vc/event/fixture-room"), "@KEY@": quoted("ab" * 32),
        "@DNS@": quoted("1.1.1.1:53"), "@STATSPORT@": "22777",
        "@RESULT@": quoted(base64.b64encode(json.dumps(data).encode()).decode()),
    }
    script = "\n".join(lines) + "\n"
    for before, after in substitutions.items():
        script = script.replace(before, after)
    if re.search(r"@[A-Z]+@", script):
        raise ValueError("Unresolved Kotlin recipe substitution")
    return source, script


class DionRecipe(unittest.TestCase):
    def execute(self, scenario):
        source, script = recipe()
        with tempfile.TemporaryDirectory(prefix="dion-recipe-", dir="D:/MCRF/Temp/Android-build") as directory:
            root = Path(directory)
            for name in ("opt", "etc/systemd/system", "tmp"):
                (root / name).mkdir(parents=True, exist_ok=True)
            service = root / "opt" / SERVICE
            unit = root / "etc/systemd/system" / (SERVICE + ".service")
            unrelated = root / "opt/x-ui/preexisting.conf"
            unrelated.parent.mkdir()
            unrelated.write_text("preexisting-user-configuration")
            if scenario == "existing-root":
                service.mkdir()
                (service / "preexisting").write_text("preserve")
            if scenario == "existing-unit":
                unit.write_text("preexisting-unit")
            script = script.replace("/tmp/mcrf-olcrtc-", posix(root / "tmp") + "/mcrf-olcrtc-")
            script = script.replace("/opt/" + SERVICE, posix(service))
            script = script.replace("/etc/systemd/system/" + SERVICE + ".service", posix(unit))
            script = script.replace("root='" + posix(service) + "'", "root='" + service.as_posix() + "'")
            go = """#!/usr/bin/env bash
set -eu
if [ "$1" = mod ]; then exit 0; fi
while [ "$#" -gt 0 ]; do
 if [ "$1" = -o ]; then shift; printf 'owned-compiled-fixture' > "$1"; exit 0; fi
 shift
done
exit 1
"""
            go_body = base64.b64encode(go.encode()).decode()
            python = shlex.quote(posix(Path(sys.executable)))
            tools = f"""
apt-get() {{ printf 'apt %s\n' "$*" >> "$ACTIONS"; }}
dpkg-query() {{
 case "$SCENARIO:$*" in
 clean-deps:*) return 1;;
 partial-deps:*tar) return 1;;
 *) printf 'install ok installed';;
 esac
}}
id() {{ if [ "$1" = -u ]; then printf '0\n'; elif [ "$1" = -Gn ]; then
 if [ "$SCENARIO" = wrong-group ]; then printf 'unrelated\n'; else printf 'mcrf-olcrtc\n'; fi
 fi; }}
getent() {{ return 0; }}
groupadd() {{ printf 'GROUPADD\n' >> "$ACTIONS"; return 1; }}
useradd() {{ printf 'USERADD\n' >> "$ACTIONS"; return 1; }}
usermod() {{ printf 'USERMOD\n' >> "$ACTIONS"; return 1; }}
uname() {{ printf 'x86_64\n'; }}
ss() {{ return 0; }}
sha256sum() {{ cat >/dev/null; return 0; }}
awk() {{ return 0; }}
chown() {{ return 0; }}
chmod() {{ return 0; }}
mkdir() {{
 if [ "$1" = -m ]; then shift 2; fi
 command mkdir "$@"
}}
install() {{
 if [ "$1" = -d ]; then shift; if [ "$1" = -m ]; then shift 2; fi; command mkdir -p "$@"
 else if [ "$1" = -m ]; then shift 2; fi; command cp "$@"; fi
}}
nice() {{ shift 2; "$@"; }}
git() {{
 case "$*" in *rev-parse*) printf '{COMMIT}\n';;
 *checkout*) printf 'fixture license' > source/LICENSE; printf 'fixture notice' > source/NOTICE;;
 esac
}}
tar() {{
 mkdir -p toolchain/go/bin
 printf '%s' '{go_body}' | base64 -d > toolchain/go/bin/go
 chmod 700 toolchain/go/bin/go
}}
curl() {{
 case "$*" in
 *127.0.0.1:22777/stats*) if [ "$SCENARIO" = offline ]; then printf '{{"link":"pending"}}'; else printf '{{"link":"up"}}'; fi;;
 *) while [ "$#" -gt 0 ]; do if [ "$1" = -o ]; then shift; printf 'fixture archive' > "$1"; break; fi; shift; done;;
 esac
}}
systemctl() {{
 printf 'systemctl %s\n' "$*" >> "$ACTIONS"
 if [ "$SCENARIO" = start-failure ] && [ "$1" = enable ]; then return 1; fi
 return 0
}}
sleep() {{ :; }}
python3() {{ {python} "$@"; }}
"""
            launch = root / "invoke.sh"
            launch.write_text(tools + "\n" + script, encoding="utf-8", newline="\n")
            result = subprocess.run([BASH, str(launch)], capture_output=True, text=True, encoding="utf-8", timeout=30,
                                    env=os.environ | {"SCENARIO": scenario, "ACTIONS": posix(root / "actions")})
            actions = (root / "actions").read_text() if (root / "actions").exists() else ""
            self.assertEqual(unrelated.read_text(), "preexisting-user-configuration")
            self.assertNotIn("USERMOD", actions)
            self.assertFalse(any((root / "tmp").iterdir()), result.stderr)
            if scenario not in ("clean-deps", "partial-deps"):
                self.assertNotIn("apt ", actions)
            elif scenario == "clean-deps":
                self.assertIn("apt update -qq", actions)
                self.assertIn("apt install -y -qq --no-upgrade --no-install-recommends ca-certificates curl git python3 tar", actions)
            else:
                self.assertIn("apt install -y -qq --no-upgrade --no-install-recommends tar", actions)
                self.assertNotIn("--no-install-recommends ca-certificates", actions)
            if scenario in ("success", "clean-deps", "partial-deps"):
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertIn("MCRF_RESULT|", result.stdout)
                encoded = result.stdout.split("MCRF_RESULT|", 1)[1].splitlines()[0]
                ready = json.loads(base64.b64decode(encoded, validate=True))
                self.assertEqual(ready["operation_id"], OPERATION)
                self.assertTrue(ready["ready"])
                self.assertEqual(ready["link_state"], "up")
                config = json.loads((service / "server.yaml").read_text())
                self.assertEqual(config["room"]["id"], "https://dion.vc/event/fixture-room")
                self.assertEqual(config["net"]["transport"], "vp8channel")
                self.assertTrue(unit.read_text().startswith("[Unit]\n"))
                self.assertIn("systemctl enable --now " + SERVICE + ".service", actions)
                self.assertNotIn("disable --now", actions)
            else:
                self.assertNotEqual(result.returncode, 0, scenario)
                self.assertNotIn("MCRF_RESULT|", result.stdout)
                if scenario == "existing-root":
                    self.assertEqual((service / "preexisting").read_text(), "preserve")
                    self.assertNotIn("disable --now", actions)
                else:
                    self.assertFalse(service.exists())
                if scenario == "existing-unit":
                    self.assertEqual(unit.read_text(), "preexisting-unit")
                    self.assertNotIn("disable --now", actions)
                else:
                    self.assertFalse(unit.exists())
                if scenario in ("start-failure", "wrong-group", "offline"):
                    self.assertIn("systemctl disable --now " + SERVICE + ".service", actions)
            return hashlib.sha256(source.encode()).hexdigest()

    def test_success_only_after_link_up(self):
        self.execute("success")

    def test_clean_and_partial_dependency_install(self):
        for scenario in ("clean-deps", "partial-deps"):
            with self.subTest(scenario=scenario):
                self.execute(scenario)

    def test_existing_paths_are_preserved(self):
        for scenario in ("existing-root", "existing-unit"):
            with self.subTest(scenario=scenario):
                self.execute(scenario)

    def test_failed_service_wrong_group_and_room_timeout_retire_only_owned_files(self):
        for scenario in ("start-failure", "wrong-group", "offline"):
            with self.subTest(scenario=scenario):
                self.execute(scenario)


if __name__ == "__main__":
    unittest.main()
