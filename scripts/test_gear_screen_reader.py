#!/usr/bin/env python3
"""Запрос 19.12 — GearScreenReader на настоящих кадрах 07.12 (scripts/fixtures/gear_frames.json):
диалог «Удалить/Заменить» с подтверждённой вещью и список замены с четырьмя строками.
Заглушки android — read-only из test_cnn_vision_and_route (AST); PNG→raw как в
test_equipment_dialog_verify. Запуск: python3 scripts/test_gear_screen_reader.py [json.jar]
"""
import ast
import hashlib
import io
import json
import subprocess
import sys
import tempfile
import zipfile  # noqa: F401  (совместимость с другими раннерами
from pathlib import Path

from PIL import Image

from test_cnn_vision_and_route import write_raw_rgb

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / 'asylum_helper_apk/src/ru/doublejoy/asylumhelper'
JAR = Path(sys.argv[1] if len(sys.argv) > 1 else '/tmp/helper-env/json.jar')
FIX = ROOT / 'scripts/fixtures/gear_frames.json'
WANTED = {'android/graphics/Bitmap.java', 'android/content/res/AssetManager.java',
          'android/content/Context.java', 'android/util/AtomicFile.java'}


def stub_sources():
    stubs = {}
    for n in ast.walk(ast.parse((ROOT / 'scripts/test_cnn_vision_and_route.py').read_text())):
        if isinstance(n, ast.Call) and isinstance(n.func, ast.Attribute) and n.func.attr == 'write_text' and n.args:
            d = n.func.value
            if isinstance(d, ast.BinOp) and isinstance(d.right, ast.Constant) and d.right.value in WANTED:
                stubs[d.right.value] = ast.literal_eval(n.args[0])
    assert set(stubs) == WANTED, 'не найдены android-заглушки'
    return stubs


def main():
    if not JAR.is_file():
        raise SystemExit(f'нет {JAR} — см. ПУТЕВОДИТЕЛЬ §6')
    frames = json.loads(FIX.read_text(encoding='utf-8'))['frames']
    with tempfile.TemporaryDirectory(prefix='gear-reader-test-') as temp:
        work = Path(temp)
        for name, text in stub_sources().items():
            p = work / name
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_text(text, encoding='utf-8')
        raw = work / 'raw'
        raw.mkdir()
        for stem, e in frames.items():
            png = ROOT / 'scripts/fixtures' / e['file']
            assert hashlib.sha256(png.read_bytes()).hexdigest() == e['sha256'], stem
            im = Image.open(io.BytesIO(png.read_bytes())).convert('RGB')
            assert im.width == 720 and im.height == 1280, (stem, im.size)
            write_raw_rgb(im, raw / f'{stem}.raw')
        classes = work / 'classes'
        classes.mkdir()
        files = [str(p) for p in work.rglob('*.java')]
        files += [str(SRC / (n + '.java')) for n in (
            'ErrorPlate', 'HeroScreen', 'DigitOcr', 'CnnOps', 'HeroIdCnn', 'SceneUiCnn',
            'RuTextOcrCnn', 'EquipmentTable', 'HeroGearRotationPlan', 'GearScreenReader',
            'GearRotationExecutor')]
        files.append(str(ROOT / 'scripts/tests/GearScreenReaderTest.java'))
        subprocess.run(
            ['javac', '-nowarn', '-encoding', 'UTF-8', '-source', '8', '-target', '8',
             '-cp', str(JAR), '-d', str(classes), *files], check=True)
        subprocess.run(
            ['java', '-cp', f'{classes}:{JAR}', 'ru.doublejoy.asylumhelper.GearScreenReaderTest',
             str(FIX), str(raw)], check=True)


if __name__ == '__main__':
    main()
