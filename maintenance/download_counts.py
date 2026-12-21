"""Count published GitHub release assets and typeset the existing Android strip."""
from collections import Counter
from datetime import datetime, timezone
from pathlib import Path
import json
import re
import sys

ROOT = Path(__file__).resolve().parents[1]
FONT = ROOT / 'ports/android/app/src/main/assets/fonts/MatrixSansPrint.ttf'
STRIP = ROOT / 'docs/wiki/night1.png'
OUTPUT = ROOT / 'docs/wiki/night1-counts.png'
STATS = ROOT / '.github/download-counts.json'
ABI = r'(?:arm64-v8a|armeabi-v7a|x86_64|x86|universal)'
APP = re.compile(rf'(?:(?:androidapp|mcrf-android(?:-beta)?)-)?{ABI}-release\.apk')
MODULE = re.compile(rf'mcrf-engine-(.+)-{ABI}-release\.apk')
WIN_PACKAGE = re.compile(r'mcrf-(.+)-windows-amd64(?:-.+)?\.zip')


def family(name):
    if re.fullmatch(r'csqtt(?:\d+|-bridge)?', name):
        return 'csqtt'
    if re.fullmatch(r'bs(?:-v\d+)?', name):
        return 'bs'
    if name == 'xray-primary':
        return 'xray'
    return name


def classify(tag, name):
    """Return mutually exclusive bucket and, for modules, the engine family."""
    name = name.lower()
    if name == 'mcrf.exe':
        return 'windows', None
    if name == 'mcrf-app-update.zip':
        return 'windows_updates', None
    if 'source' in name and name.endswith('.zip'):
        return 'sources', None
    if name == 'mcrf-anubis-release.apk':
        return 'anubis', None
    if name in ('engine-catalog.json', 'packages.json'):
        return 'catalogues', None
    if name == 'sha256sums.txt':
        return 'checksums', None
    if re.fullmatch(r'runtime-[a-f0-9]{64}\.bin', name):
        return 'windows_runtime', None
    if tag.startswith('android-') and APP.fullmatch(name):
        return 'android', None
    for pattern, bucket in ((MODULE, 'android_engines'), (WIN_PACKAGE, 'windows_engines')):
        match = pattern.fullmatch(name)
        if match:
            return bucket, family(match[1])
    return 'other', None


def summarize(releases):
    counts = Counter()
    platforms = {'android_engines': Counter(), 'windows_engines': Counter()}
    seen = set()
    for release in releases:
        if release.get('draft'):
            continue
        for asset in release['assets']:
            if asset['id'] in seen:
                continue
            seen.add(asset['id'])
            bucket, engine = classify(release['tag'], asset['name'])
            n = asset['download_count']
            counts[bucket] += n
            if engine:
                platforms[bucket][engine] += n
    if not seen:
        raise ValueError('No published assets returned')
    return {
        'total': sum(counts.values()),
        'android': counts['android'],
        'windows': counts['windows'],
        'engines': sum(sum(p.values()) for p in platforms.values()),
        'by_type': dict(sorted(counts.items())),
        'by_engine': {key: dict(sorted(values.items())) for key, values in platforms.items()},
    }


def render(stats):
    from PIL import Image, ImageDraw, ImageFont
    with Image.open(STRIP) as base:
        strip = base.copy()
    if strip.size != (2000, 232):
        raise ValueError('Review the counter placement for the new banner size')
    draw = ImageDraw.Draw(strip)

    def label(cx, cy, text, size, color, limit):
        while size >= 24:
            font = ImageFont.truetype(str(FONT), size)
            l, t, r, b = font.getbbox(text)
            if r - l <= limit:
                draw.text((cx - (r + l) // 2, cy - (t + b) // 2), text, color, font)
                return
            size -= 2
        raise ValueError('Counter exceeds its column')

    for x in (943, 1426):
        draw.line((x, 57, x, 175), fill='#483e64', width=2)
    for cx, value, caption in ((1185, stats['total'], 'Всего скачиваний'),
                               (1654, stats['android'], 'APK приложения')):
        label(cx, 83, f'{value:,}'.replace(',', ' '), 68, '#f4efff', 390)
        label(cx, 166, caption, 39, '#cbb7ff', 416)
    strip.save(OUTPUT, optimize=True)


def main():
    stats = summarize(json.loads(line) for line in sys.stdin if line.strip())
    previous = json.loads(STATS.read_text(encoding='utf8')) if STATS.exists() else {}
    previous.pop('updated_at', None)
    if stats == previous and OUTPUT.exists():
        return
    if not OUTPUT.exists() or any(previous.get(k) != stats[k] for k in ('android', 'total')):
        render(stats)
    stats['updated_at'] = datetime.now(timezone.utc).isoformat(timespec='seconds').replace('+00:00', 'Z')
    STATS.write_text(json.dumps(stats, indent=2) + '\n', encoding='utf8', newline='\n')


if __name__ == '__main__':
    main()
