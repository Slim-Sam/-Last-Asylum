#!/usr/bin/env python3
"""Запрос 19.12 — JVM-тесты переодевания героев: HeroGearRotationPlanTest (настройки,
планы, возврат, блокировки) и GearRotationExecutorTest (полный цикл переноса/возврата
на синтетических кадрах + отказы со STOP). Без устройства; android-заглушки — read-only
из test_cnn_vision_and_route (AST), org.json — json.jar.
Запуск: python3 scripts/test_gear_rotation.py [/путь/к/json.jar]
"""
import ast
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / 'asylum_helper_apk/src/ru/doublejoy/asylumhelper'
JAR = Path(sys.argv[1] if len(sys.argv) > 1 else '/tmp/helper-env/json.jar')

WANTED = {'android/graphics/Bitmap.java', 'android/content/res/AssetManager.java',
          'android/content/Context.java', 'android/util/AtomicFile.java'}


def stub_sources():
    stubs = {}
    for n in ast.walk(ast.parse((ROOT / 'scripts/test_cnn_vision_and_route.py').read_text())):
        if isinstance(n, ast.Call) and isinstance(n.func, ast.Attribute) and n.func.attr == 'write_text' and n.args:
            d = n.func.value
            if isinstance(d, ast.BinOp) and isinstance(d.right, ast.Constant) and d.right.value in WANTED:
                stubs[d.right.value] = ast.literal_eval(n.args[0])
    assert set(stubs) == WANTED, 'не найдены android-заглушки в test_cnn_vision_and_route.py'
    return stubs


def main():
    if not JAR.is_file():
        raise SystemExit(f'нет {JAR} — см. ПУТЕВОДИТЕЛЬ §6 (JSON-java → json.jar)')
    with tempfile.TemporaryDirectory(prefix='gear-rot-test-') as temp:
        work = Path(temp)
        for name, text in stub_sources().items():
            p = work / name
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_text(text, encoding='utf-8')
        classes = work / 'classes'
        classes.mkdir()
        files = [str(p) for p in work.rglob('*.java')]
        files += [str(SRC / (n + '.java')) for n in (
            'ErrorPlate', 'HeroScreen', 'DigitOcr', 'CnnOps', 'HeroIdCnn', 'SceneUiCnn',
            'RuTextOcrCnn', 'EquipmentTable', 'HeroGearRotationPlan', 'GearScreenReader',
            'GearRotationExecutor')]
        files += [str(ROOT / 'scripts/tests/HeroGearRotationPlanTest.java'),
                  str(ROOT / 'scripts/tests/GearRotationExecutorTest.java')]
        subprocess.run(
            ['javac', '-nowarn', '-encoding', 'UTF-8', '-source', '8', '-target', '8',
             '-cp', str(JAR), '-d', str(classes), *files], check=True)
        for cls in ('ru.doublejoy.asylumhelper.HeroGearRotationPlanTest',
                    'ru.doublejoy.asylumhelper.GearRotationExecutorTest'):
            subprocess.run(['java', '-cp', f'{classes}:{JAR}', cls], check=True)


if __name__ == '__main__':
    main()
