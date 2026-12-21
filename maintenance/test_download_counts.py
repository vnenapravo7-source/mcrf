"""Regression checks for mixed Android releases and historical engine packages."""
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from PIL import Image, ImageChops
import download_counts as dc


class CounterTests(unittest.TestCase):
    def test_android_application_names(self):
        for name in ('arm64-v8a-release.apk', 'armeabi-v7a-release.apk',
                     'androidApp-x86_64-release.apk', 'mcrf-android-universal-release.apk',
                     'mcrf-android-beta-universal-release.apk'):
            self.assertEqual(dc.classify('android-v2', name), ('android', None))
        self.assertEqual(dc.classify('android-v2', 'other-release.apk'), ('other', None))

    def test_generations_and_mixed_releases(self):
        assets = [
            'arm64-v8a-release.apk', 'mcrf-anubis-release.apk',
            'mcrf-engine-bs-v36-arm64-v8a-release.apk', 'mcrf-engine-bs-x86_64-release.apk',
            'mcrf-engine-xray-primary-universal-release.apk', 'mcrf-engine-xray-arm64-v8a-release.apk',
            'mcrf-engine-csqtt-arm64-v8a-release.apk', 'mcrf-engine-csqtt215-armeabi-v7a-release.apk',
            'mcrf-csqtt25-windows-amd64.zip', 'mcrf-csqtt-bridge-windows-amd64-capacity-1.zip',
            'mcrf-csqtt25-windows-source.zip', 'engine-catalog.json', 'SHA256SUMS.txt',
            'mcrf.exe', 'runtime-' + 'e' * 64 + '.bin', 'mcrf-app-update.zip',
        ]
        rows = [dict(id=i, name=n, download_count=1) for i, n in enumerate(assets)]
        counts = dc.summarize([
            dict(tag='android-v2', assets=rows + [rows[0]]),
            dict(tag='android-v3', draft=True, assets=[dict(id=100, name=assets[0], download_count=8)])])
        self.assertEqual(counts['android'], 1)
        self.assertEqual(counts['windows'], 1)
        self.assertEqual(counts['by_type']['anubis'], 1)
        self.assertEqual(counts['engines'], 8)
        self.assertEqual(counts['by_engine']['android_engines'], dict(bs=2, xray=2, csqtt=2))
        self.assertEqual(counts['by_engine']['windows_engines'], dict(csqtt=2))
        self.assertEqual(counts['total'], len(assets))
        self.assertEqual(sum(counts['by_type'].values()), counts['total'])

    def test_dont_publish_empty_data(self):
        with self.assertRaises(ValueError):
            dc.summarize([])

    def test_layout(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(dc, 'OUTPUT', Path(tmp) / 'out.png'):
            dc.render(dict(total=123456789, android=9876543))
            with Image.open(dc.STRIP) as before, Image.open(dc.OUTPUT) as after:
                self.assertEqual(before.size, after.size)
                x, y, right, bottom = ImageChops.difference(before, after).getbbox()
                self.assertGreaterEqual(x, 935)
                self.assertLessEqual(right, 1870)
                self.assertGreater(y, 30)
                self.assertLess(bottom, 205)
