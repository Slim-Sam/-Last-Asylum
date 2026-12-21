#!/usr/bin/env python3
"""EquipmentScreenReader on real device hero cards (helper_data/scans, 720 px): the hero is
recognized by icon (HeroIdCnn, pinned model asset), all four slots come back occupied with
stable unique refs, and the verified Snapshot builds. Recognition only — no taps, no writes,
not a device run. Uses the route suite's read-only Android doubles.
"""
import ast, hashlib, io, re, subprocess, sys, tempfile, zipfile
from pathlib import Path
from PIL import Image
from test_cnn_vision_and_route import write_raw_rgb

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / 'asylum_helper_apk/src/ru/doublejoy/asylumhelper'
JAR = Path(sys.argv[1] if len(sys.argv) > 1 else '/tmp/helper-env/json.jar')
MODEL = ROOT / 'asylum_helper_apk/assets/hero_id_cnn.bin'
CARDS = {
    'artur_720': ('helper_data/scans/screens_20261202_205321_e5ce9c9c.zip', 'screens/heroes_artur_stats_1796219373470_80383e3a.jpg',
                  'fd1da6bf7bfcd0511e96046cd1f617f46750e872e843bb7f754190552d56a8d7'),
    'daskal_720': ('helper_data/scans/screens_20261204_000423_c51712bd.zip', 'screens/heroes_daskal_stats_1796317353437_a52852a0.jpg',
                   'a2946c12e4c2422f868d23995c93bbb4a69dadd568cd90e54ea6a8fb7c95fd79'),
}
assert MODEL.is_file(), MODEL
pinned = re.search(r'ASSET_SHA256 = "([0-9a-f]{64})"', (SRC / 'HeroIdCnn.java').read_text(encoding='utf-8')).group(1)
assert hashlib.sha256(MODEL.read_bytes()).hexdigest() == pinned, 'hero_id_cnn.bin does not match the pinned SHA-256'
wanted = {'android/graphics/Bitmap.java', 'android/content/res/AssetManager.java', 'android/content/Context.java', 'android/util/AtomicFile.java'}
stubs = {}
for n in ast.walk(ast.parse((ROOT / 'scripts/test_cnn_vision_and_route.py').read_text())):
    if isinstance(n, ast.Call) and isinstance(n.func, ast.Attribute) and n.func.attr == 'write_text' and n.args:
        d = n.func.value
        if isinstance(d, ast.BinOp) and isinstance(d.right, ast.Constant) and d.right.value in wanted:
            stubs[d.right.value] = ast.literal_eval(n.args[0])
assert set(stubs) == wanted
with tempfile.TemporaryDirectory(prefix='screen-reader-') as temp:
    work = Path(temp)
    for name, text in stubs.items():
        p = work / name; p.parent.mkdir(parents=True, exist_ok=True); p.write_text(text)
    raw = work / 'raw'; raw.mkdir()
    for stem, (arch, name, sha) in CARDS.items():
        with zipfile.ZipFile(ROOT / arch) as z: data = z.read(name)
        assert hashlib.sha256(data).hexdigest() == sha, stem
        im = Image.open(io.BytesIO(data)).convert('RGB')
        assert im.width == 720, (stem, im.size)
        write_raw_rgb(im, raw / f'{stem}.raw')
    classes = work / 'classes'; classes.mkdir()
    files = [str(p) for p in work.rglob('*.java')]
    files += [str(SRC / (n + '.java')) for n in ('ErrorPlate', 'HeroScreen', 'DigitOcr', 'CnnOps', 'HeroIdCnn', 'SceneUiCnn', 'RuTextOcrCnn',
                                                 'EquipmentObservationStore', 'VerifiedEquipmentCache', 'EquipmentTable', 'HeroInspectorEngine', 'ProfileDb',
                                                 'EquipmentTransferPlan', 'EquipmentScreenAdapter', 'EquipmentScreenReader')]
    files.append(str(ROOT / 'scripts/tests/EquipmentScreenReaderTest.java'))
    subprocess.run(['javac', '-nowarn', '-encoding', 'UTF-8', '-source', '8', '-target', '8', '-cp', str(JAR), '-d', str(classes), *files], check=True)
    subprocess.run(['java', '-cp', f'{classes}:{JAR}', 'ru.doublejoy.asylumhelper.EquipmentScreenReaderTest', str(raw), str(MODEL)], check=True)
