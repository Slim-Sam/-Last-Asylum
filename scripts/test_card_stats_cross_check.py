#!/usr/bin/env python3
"""Real RuTextOcrCnn summary-card reads must never accept an unverified number.
Uses the same read-only Android doubles as the route suite (via AST). 720/1080 are
synthetic enlargements of real 360 report JPEGs. Additionally every frame of
helper_data/scans/Индекс_96_снимков.json (native 1080x2340 captures) is read; five of
them have visually checked expected values. Still not a device run.
"""
import ast, hashlib, io, json, subprocess, sys, tempfile, zipfile
from pathlib import Path
from PIL import Image
from test_cnn_vision_and_route import write_raw_rgb

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / 'asylum_helper_apk/src/ru/doublejoy/asylumhelper'
JAR = Path(sys.argv[1] if len(sys.argv) > 1 else '/tmp/helper-env/json.jar')
wanted = {'android/graphics/Bitmap.java', 'android/content/res/AssetManager.java', 'android/content/Context.java', 'android/util/AtomicFile.java'}
stubs = {}
for n in ast.walk(ast.parse((ROOT / 'scripts/test_cnn_vision_and_route.py').read_text())):
    if isinstance(n, ast.Call) and isinstance(n.func, ast.Attribute) and n.func.attr == 'write_text' and n.args:
        d = n.func.value
        if isinstance(d, ast.BinOp) and isinstance(d.right, ast.Constant) and d.right.value in wanted:
            stubs[d.right.value] = ast.literal_eval(n.args[0])
assert set(stubs) == wanted
with tempfile.TemporaryDirectory(prefix='card-stats-') as temp:
    work = Path(temp)
    for name, text in stubs.items():
        p = work / name; p.parent.mkdir(parents=True, exist_ok=True); p.write_text(text)
    frames = work / 'frames'; frames.mkdir()
    sources = sorted((ROOT / 'scripts/fixtures/hero_card_fields').glob('card_*.jpg')) + sorted((ROOT / 'scripts/fixtures/locked_boundary').glob('kafa_*.jpg'))
    for f in sources:
        im = Image.open(f).convert('RGB')
        for w in (360, 720, 1080):
            v = im if w == im.width else im.resize((w, round(im.height * w / im.width)), Image.Resampling.BILINEAR)
            write_raw_rgb(v, frames / f'{f.stem}_{w}.raw')
    native = work / 'native'; native.mkdir()
    for e in json.loads((ROOT / 'helper_data/scans/Индекс_96_снимков.json').read_text(encoding='utf-8')):
        with zipfile.ZipFile(ROOT / e['archive']) as z: data = z.read(e['file'])
        assert hashlib.sha256(data).hexdigest() == e['sha'], e
        write_raw_rgb(Image.open(io.BytesIO(data)).convert('RGB'), native / f"idx96_{e['n']:02d}.raw")
    classes = work / 'classes'; classes.mkdir()
    files = [str(p) for p in work.rglob('*.java')] + [str(SRC / (n + '.java')) for n in ('DigitOcr', 'CnnOps', 'RuTextOcrCnn', 'HeroIdCnn', 'HeroScreen')]
    files.append(str(ROOT / 'scripts/tests/CardStatsCrossCheckTest.java'))
    subprocess.run(['javac', '-nowarn', '-encoding', 'UTF-8', '-source', '8', '-target', '8', '-cp', str(JAR), '-d', str(classes), *files], check=True)
    subprocess.run(['java', '-cp', f'{classes}:{JAR}', 'ru.doublejoy.asylumhelper.CardStatsCrossCheckTest',
                    str(ROOT / 'asylum_helper_apk/assets'), str(frames), str(ROOT / 'scripts/fixtures/hero_card_fields/summary_stats.json'),
                    str(native), str(ROOT / 'scripts/fixtures/hero_card_fields/native_summary_stats.json')], check=True)
