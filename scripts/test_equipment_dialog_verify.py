#!/usr/bin/env python3
"""Real EquipmentTable.verifyOpenDialog on real device item dialogs (helper_data/scans,
720 px captures) plus exhaustive single-digit misreads of the dialog BM. A verified dialog
is closed at once and cached as dialog_table_verified, so it must never be a wrong row.
Uses the route suite's read-only Android doubles (via AST). Not a device run.
"""
import ast, hashlib, io, json, subprocess, sys, tempfile, zipfile
from pathlib import Path
from PIL import Image
from test_cnn_vision_and_route import write_raw_rgb

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / 'asylum_helper_apk/src/ru/doublejoy/asylumhelper'
JAR = Path(sys.argv[1] if len(sys.argv) > 1 else '/tmp/helper-env/json.jar')
FIX = ROOT / 'scripts/fixtures/equipment_dialogs.json'
wanted = {'android/graphics/Bitmap.java', 'android/content/res/AssetManager.java', 'android/content/Context.java', 'android/util/AtomicFile.java'}
stubs = {}
for n in ast.walk(ast.parse((ROOT / 'scripts/test_cnn_vision_and_route.py').read_text())):
    if isinstance(n, ast.Call) and isinstance(n.func, ast.Attribute) and n.func.attr == 'write_text' and n.args:
        d = n.func.value
        if isinstance(d, ast.BinOp) and isinstance(d.right, ast.Constant) and d.right.value in wanted:
            stubs[d.right.value] = ast.literal_eval(n.args[0])
assert set(stubs) == wanted
frames = json.loads(FIX.read_text(encoding='utf-8'))['frames']
with tempfile.TemporaryDirectory(prefix='dialog-verify-') as temp:
    work = Path(temp)
    for name, text in stubs.items():
        p = work / name; p.parent.mkdir(parents=True, exist_ok=True); p.write_text(text)
    raw = work / 'raw'; raw.mkdir()
    for stem, e in frames.items():
        with zipfile.ZipFile(ROOT / e['archive']) as z: data = z.read(e['file'])
        assert hashlib.sha256(data).hexdigest() == e['sha256'], stem
        im = Image.open(io.BytesIO(data)).convert('RGB')
        assert im.width == 720, (stem, im.size)
        write_raw_rgb(im, raw / f'{stem}.raw')
    classes = work / 'classes'; classes.mkdir()
    files = [str(p) for p in work.rglob('*.java')]
    files += [str(SRC / (n + '.java')) for n in ('ErrorPlate', 'HeroScreen', 'DigitOcr', 'CnnOps', 'HeroIdCnn', 'SceneUiCnn', 'RuTextOcrCnn',
                                                 'EquipmentObservationStore', 'VerifiedEquipmentCache', 'EquipmentTable', 'HeroInspectorEngine', 'ProfileDb')]
    files.append(str(ROOT / 'scripts/tests/EquipmentDialogVerifyTest.java'))
    subprocess.run(['javac', '-nowarn', '-encoding', 'UTF-8', '-source', '8', '-target', '8', '-cp', str(JAR), '-d', str(classes), *files], check=True)
    subprocess.run(['java', '-cp', f'{classes}:{JAR}', 'ru.doublejoy.asylumhelper.EquipmentDialogVerifyTest', str(FIX), str(raw)], check=True)
