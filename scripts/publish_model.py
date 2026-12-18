#!/usr/bin/env python3
"""Выложить переобученную сеть для загрузки кнопкой «⬇ Сети» (без нового APK).

  publish_model.py scene_ui_cnn.bin путь/к/новой.bin "что исправлено"

1) тот же экзамен ModelChecks, что на телефоне (эталонные кадры из APK), — иначе отказ;
2) копия в helper_models/<имя>, запись в helper_models/manifest.json: version+1, sha256, note.
Дальше — обычный коммит и пуш в рабочую ветку; телефон берёт старшую версию из ветки или master.
"""
import ast, hashlib, json, re, shutil, subprocess, sys, tempfile
from pathlib import Path
from PIL import Image
sys.path.insert(0, str(Path(__file__).resolve().parent))
from test_cnn_vision_and_route import write_raw_rgb

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / 'asylum_helper_apk/src/ru/doublejoy/asylumhelper'
ASSETS = ROOT / 'asylum_helper_apk/assets'
JAR = '/tmp/helper-env/json.jar'
KNOWN = ('scene_ui_cnn.bin', 'hero_id_cnn.bin', 'ru_ocr_cnn.bin')


def exam(model: str, path: Path) -> None:
    wanted = {'android/graphics/Bitmap.java', 'android/content/res/AssetManager.java', 'android/content/Context.java', 'android/util/AtomicFile.java'}
    stubs = {}
    for n in ast.walk(ast.parse((ROOT / 'scripts/test_cnn_vision_and_route.py').read_text())):
        if isinstance(n, ast.Call) and isinstance(n.func, ast.Attribute) and n.func.attr == 'write_text' and n.args:
            d = n.func.value
            if isinstance(d, ast.BinOp) and isinstance(d.right, ast.Constant) and d.right.value in wanted:
                stubs[d.right.value] = ast.literal_eval(n.args[0])
    cases = re.findall(r'\{"([a-z0-9_]+\.jpg)"', (SRC / 'ModelChecks.java').read_text(encoding='utf-8'))
    with tempfile.TemporaryDirectory() as t:
        w = Path(t)
        for k, v in stubs.items():
            p = w / k; p.parent.mkdir(parents=True, exist_ok=True); p.write_text(v)
        fr = w / 'frames'; fr.mkdir()
        for c in cases:
            write_raw_rgb(Image.open(ASSETS / 'model_checks' / c).convert('RGB'), fr / f'{c}.raw')
        cl = w / 'classes'; cl.mkdir()
        files = [str(p) for p in (w / 'android').rglob('*.java')]
        files += [str(SRC / f'{n}.java') for n in ('ErrorPlate', 'HeroScreen', 'DigitOcr', 'CnnOps', 'HeroIdCnn', 'SceneUiCnn', 'RuTextOcrCnn', 'ModelChecks')]
        files += [str(ROOT / 'scripts/tests/ModelChecksTest.java'), str(ROOT / 'scripts/tests/ModelExamCli.java')]
        subprocess.run(['javac', '-encoding', 'UTF-8', '-source', '8', '-target', '8', '-nowarn', '-cp', JAR, '-d', str(cl), *files], check=True)
        subprocess.run(['java', '-cp', f'{cl}:{JAR}', 'ru.doublejoy.asylumhelper.ModelExamCli', model, str(path), str(fr)], check=True)


def main():
    model, path, note = sys.argv[1], Path(sys.argv[2]), (sys.argv[3] if len(sys.argv) > 3 else '')
    assert model in KNOWN, f'известные сети: {KNOWN}'
    exam(model, path)
    out = ROOT / 'helper_models'; out.mkdir(exist_ok=True)
    man_path = out / 'manifest.json'
    man = json.loads(man_path.read_text()) if man_path.exists() else {'schema': 1, 'models': []}
    old = [m for m in man['models'] if m['file'] == model]
    version = max([m['version'] for m in old], default=1) + 1  # встроенная в APK считается версией 1
    man['models'] = [m for m in man['models'] if m['file'] != model] + [
        {'file': model, 'version': version, 'sha256': hashlib.sha256(path.read_bytes()).hexdigest(), 'note': note}]
    shutil.copyfile(path, out / model)
    man_path.write_text(json.dumps(man, ensure_ascii=False, indent=2) + '\n')
    print(f'{model} v{version} выложена в helper_models/ — закоммить и запушь')


if __name__ == '__main__':
    main()
