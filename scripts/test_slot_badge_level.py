#!/usr/bin/env python3
"""Real HeroInspectorEngine.readSlotBadgeLevel on real cards: an unverified badge level
must never be returned. Uses the route suite's read-only Android doubles (via AST).
360 mini-JPEG cards (+ synthetic 720/1080 enlargements) and native 1080x2340 captures
downscaled to the device capture width 720, plus one 720x1552 lesson-video card.
Not a device run.
"""
import ast, hashlib, io, json, subprocess, sys, tempfile, zipfile
from pathlib import Path
from PIL import Image
from test_cnn_vision_and_route import write_raw_rgb

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / 'asylum_helper_apk/src/ru/doublejoy/asylumhelper'
JAR = Path(sys.argv[1] if len(sys.argv) > 1 else '/tmp/helper-env/json.jar')
FIX = ROOT / 'scripts/fixtures/hero_card_fields/slot_badges.json'
wanted = {'android/graphics/Bitmap.java', 'android/content/res/AssetManager.java', 'android/content/Context.java', 'android/util/AtomicFile.java'}
stubs = {}
for n in ast.walk(ast.parse((ROOT / 'scripts/test_cnn_vision_and_route.py').read_text())):
    if isinstance(n, ast.Call) and isinstance(n.func, ast.Attribute) and n.func.attr == 'write_text' and n.args:
        d = n.func.value
        if isinstance(d, ast.BinOp) and isinstance(d.right, ast.Constant) and d.right.value in wanted:
            stubs[d.right.value] = ast.literal_eval(n.args[0])
assert set(stubs) == wanted
truth = json.loads(FIX.read_text(encoding='utf-8'))
with tempfile.TemporaryDirectory(prefix='slot-badge-') as temp:
    work = Path(temp)
    for name, text in stubs.items():
        p = work / name; p.parent.mkdir(parents=True, exist_ok=True); p.write_text(text)
    frames = work / 'frames'; frames.mkdir()
    for stem in truth['cards']:
        im = Image.open(ROOT / 'scripts/fixtures/hero_card_fields' / f'{stem}.jpg').convert('RGB')
        for w in (360, 720, 1080):
            v = im if w == im.width else im.resize((w, round(im.height * w / im.width)), Image.Resampling.BILINEAR)
            write_raw_rgb(v, frames / f'{stem}_{w}.raw')
    native = work / 'native'; native.mkdir()
    for stem, e in truth['native'].items():
        with zipfile.ZipFile(ROOT / e['archive']) as z: data = z.read(e['file'])
        assert hashlib.sha256(data).hexdigest() == e['sha256'], stem
        im = Image.open(io.BytesIO(data)).convert('RGB')
        write_raw_rgb(im.resize((720, round(im.height * 720 / im.width)), Image.Resampling.BILINEAR), native / f'{stem}_720.raw')
    import imageio_ffmpeg
    for stem, e in truth['video'].items():
        with zipfile.ZipFile(ROOT / e['archive']) as z: z.extract(e['file'], work / 'vid')
        out = work / 'vid' / stem; out.mkdir()
        subprocess.run([imageio_ffmpeg.get_ffmpeg_exe(), '-loglevel', 'error', '-i', str(work / 'vid' / e['file']), '-vf', 'fps=1', str(out / '%03d.jpg')], check=True)
        write_raw_rgb(Image.open(out / '015.jpg').convert('RGB'), native / f'{stem}.raw')
    classes = work / 'classes'; classes.mkdir()
    files = [str(p) for p in work.rglob('*.java')]
    files += [str(SRC / (n + '.java')) for n in ('ErrorPlate', 'HeroScreen', 'DigitOcr', 'CnnOps', 'HeroIdCnn', 'SceneUiCnn', 'RuTextOcrCnn',
                                                 'EquipmentObservationStore', 'VerifiedEquipmentCache', 'EquipmentTable', 'HeroInspectorEngine', 'ProfileDb')]
    files.append(str(ROOT / 'scripts/tests/SlotBadgeLevelTest.java'))
    subprocess.run(['javac', '-nowarn', '-encoding', 'UTF-8', '-source', '8', '-target', '8', '-cp', str(JAR), '-d', str(classes), *files], check=True)
    subprocess.run(['java', '-cp', f'{classes}:{JAR}', 'ru.doublejoy.asylumhelper.SlotBadgeLevelTest',
                    str(ROOT / 'asylum_helper_apk/assets'), str(frames), str(FIX), str(native)], check=True)
