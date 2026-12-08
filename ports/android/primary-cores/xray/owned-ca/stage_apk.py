"""Create a private standalone APK project for this owned-CA fixture receipt."""

import argparse
import hashlib
import re
import shutil
import subprocess
import sys
from pathlib import Path

from stage_provider import BASE, replace_once


def stage(lab, workspace):
    producer = lab / "producer/package_primary.py"
    artifacts = lab / "stage"
    receipt = hashlib.sha256((artifacts / "receipt.json").read_bytes()).hexdigest()
    subprocess.run([sys.executable, "-B", producer, "verify", artifacts, "--workspace", workspace,
                    "--receipt-sha256", receipt], check=True)
    target = lab / "apk"
    target.mkdir()
    for name in ("build.gradle.kts", "settings.gradle.kts", "r8-xray-primary.pro"):
        shutil.copyfile(BASE / "apk" / name, target / name)
    for name in ("src", "spi"):
        shutil.copytree(BASE / "apk" / name, target / name)

    gradle = target / "build.gradle.kts"
    text = gradle.read_text(encoding="utf-8")
    text, pin_count = re.subn(r'^val pinnedReceipt = "[0-9a-f]{64}"$', f'val pinnedReceipt = "{receipt}"', text,
                             flags=re.MULTILINE)
    if pin_count != 1:
        raise ValueError("Expected exactly one pinned receipt in the base APK project")
    text = replace_once(text, '../package_primary.py', '../producer/package_primary.py')
    text = replace_once(text, '"--receipt-sha256", activeReceiptPin)',
                        '"--receipt-sha256", activeReceiptPin, "--workspace", canonicalWorkspace.absolutePath)')
    text = replace_once(text, 'val outputRoot =', '''val canonicalWorkspace = file(
    providers.gradleProperty("xrayCanonicalWorkspace").orNull ?: error("Canonical workspace required.")
).canonicalFile
val outputRoot =''')
    text = replace_once(text, 'rootProject.file("../../../../..").canonicalFile', 'canonicalWorkspace')
    text = replace_once(text, "versionCode = 1", "versionCode = 2")
    text = replace_once(text, 'versionName = "0.1.0-candidate.1"', 'versionName = "0.1.0-owned-ca-fixture.2"')
    gradle.write_text(text, encoding="utf-8")
    spi = target / "spi/build.gradle.kts"
    text = spi.read_text(encoding="utf-8")
    text = replace_once(text, '''val sourceRoot = rootProject.file(
    "../../../../../work/steer-android-port/android-vpn/module-contract/src/main/java"
)''', '''val sourceRoot = file(
    providers.gradleProperty("xrayCanonicalWorkspace").get()
).resolve("work/steer-android-port/android-vpn/module-contract/src/main/java")''')
    spi.write_text(text, encoding="utf-8")
    manifest = target / "src/main/AndroidManifest.xml"
    manifest.write_text(replace_once(manifest.read_text(encoding="utf-8"),
                                     "MCRF Xray primary candidate", "MCRF Xray owned CA fixture"), encoding="utf-8")
    print(f"Owned CA APK source staged with receipt {receipt}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("lab", type=Path)
    parser.add_argument("--workspace", type=Path, default=BASE.parents[3])
    args = parser.parse_args()
    lab = args.lab.resolve(strict=True)
    workspace = args.workspace.resolve(strict=True)
    if lab.is_relative_to(workspace):
        raise SystemExit("Use a private fixture directory outside the canonical workspace")
    stage(lab, workspace)
