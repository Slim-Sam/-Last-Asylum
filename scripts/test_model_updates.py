#!/usr/bin/env python3
"""Обученные сети из GitHub без нового APK (14.12).

JVM: встроенные сети сдают обязательный экзамен ModelChecks на эталонных кадрах из APK (assets/model_checks —
настоящие кадры игры 20:9 и 16:9; PNG пересжаты в JPEG), испорченные веса (обнулённые, с перевёрнутым знаком,
обрезанные — синтетика) и чужие сети отклоняются; CnnOps берёт установленную копию только при верной контрольной
сумме и откатывается на встроенную, если копия не разбирается. Статически: ModelUpdates — только приватный репо,
известные сети, sha256 → экзамен → установка. Без телефона и без сборки APK.
"""
import ast
import re
import struct
import subprocess
import sys
import tempfile
from pathlib import Path

from PIL import Image

from test_cnn_vision_and_route import write_raw_rgb

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / 'asylum_helper_apk/src/ru/doublejoy/asylumhelper'
ASSETS = ROOT / 'asylum_helper_apk/assets'
JAR = Path(sys.argv[1] if len(sys.argv) > 1 else '/tmp/helper-env/json.jar')
MODELS = ('scene_ui_cnn.bin', 'hero_id_cnn.bin', 'ru_ocr_cnn.bin')


def variant(raw: bytes, kind: str) -> bytes:
    n = struct.unpack_from('<i', raw, 12)[0]
    start = 16 + 4 * n
    if kind == 'trunc':
        return raw[:len(raw) - 64]
    body = bytearray(raw)
    if kind == 'zero':
        body[start:] = bytes(len(raw) - start)
    else:  # flip the sign bit of every fp16 weight
        for i in range(start + 1, len(body), 2):
            body[i] ^= 0x80
    return bytes(body)


def static_checks():
    up = (SRC / 'ModelUpdates.java').read_text(encoding='utf-8')
    fetch = up[up.index('private static String fetchBlocking'):up.index('private static String api(')]
    assert 'ProfileUploader.checkPrivate(token)' in fetch
    assert fetch.index('sha256Hex(raw).equals(k.sha256)') < fetch.index('ModelChecks.check(model, raw, frames)') < fetch.index('save(c, model, raw, k.sha256)')
    assert 'ModelChecks.known(k.file)' in fetch
    assert 'download_url' not in up and 'raw.githubusercontent' not in up
    assert 'setInstanceFollowRedirects(false)' in up
    checks = (SRC / 'ModelChecks.java').read_text(encoding='utf-8')
    assert 'catch (Throwable e)' in checks, 'a crashing model is a rejection'
    for cls in ('SceneUiCnn', 'HeroIdCnn', 'RuTextOcrCnn'):
        s = (SRC / f'{cls}.java').read_text(encoding='utf-8')
        g = s[s.index(f'static {cls} get(Context ctx)'):s.index('static void dropCache()')]
        assert 'CnnOps.overrideModel(ASSET_NAME)' in g and 'CnnOps.rejectOverride(ASSET_NAME)' in g
        assert 'readPinnedModel(ctx.getAssets().open(ASSET_NAME), ASSET_SHA256)' in g, cls + ': built-in fallback stays pinned'
    assert 'ModelUpdates.init(this)' in (SRC / 'App.java').read_text(encoding='utf-8')
    print('OK  static checks')


def main():
    static_checks()
    wanted = {'android/graphics/Bitmap.java', 'android/content/res/AssetManager.java', 'android/content/Context.java', 'android/util/AtomicFile.java'}
    stubs = {}
    for n in ast.walk(ast.parse((ROOT / 'scripts/test_cnn_vision_and_route.py').read_text())):
        if isinstance(n, ast.Call) and isinstance(n.func, ast.Attribute) and n.func.attr == 'write_text' and n.args:
            dest = n.func.value
            if isinstance(dest, ast.BinOp) and isinstance(dest.right, ast.Constant) and dest.right.value in wanted:
                stubs[dest.right.value] = ast.literal_eval(n.args[0])
    assert set(stubs) == wanted
    cases = re.findall(r'\{"([a-z0-9_]+\.jpg)"', (SRC / 'ModelChecks.java').read_text(encoding='utf-8'))
    assert len(cases) == 9, cases
    with tempfile.TemporaryDirectory(prefix='model-updates-') as temp:
        work = Path(temp)
        for name, text in stubs.items():
            p = work / name; p.parent.mkdir(parents=True, exist_ok=True); p.write_text(text)
        frames = work / 'frames'; frames.mkdir()
        for c in cases:
            write_raw_rgb(Image.open(ASSETS / 'model_checks' / c).convert('RGB'), frames / f'{c}.raw')
        variants = work / 'variants'; variants.mkdir()
        for m in MODELS:
            raw = (ASSETS / m).read_bytes()
            for kind in ('zero', 'flip', 'trunc'):
                (variants / f'{m}.{kind}').write_bytes(variant(raw, kind))
        classes = work / 'classes'; classes.mkdir()
        files = [str(p) for p in (work / 'android').rglob('*.java')]
        files += [str(SRC / (n + '.java')) for n in ('ErrorPlate', 'HeroScreen', 'DigitOcr', 'CnnOps', 'HeroIdCnn', 'SceneUiCnn', 'RuTextOcrCnn', 'ModelChecks')]
        files += [str(ROOT / 'scripts/tests/ModelChecksTest.java')]
        subprocess.run(['javac', '-encoding', 'UTF-8', '-source', '8', '-target', '8', '-nowarn', '-cp', str(JAR), '-d', str(classes), *files], check=True)
        tmp = work / 'tmp'; tmp.mkdir()
        subprocess.run(['java', '-cp', f'{classes}:{JAR}', 'ru.doublejoy.asylumhelper.ModelChecksTest', str(ASSETS), str(frames), str(variants), str(tmp)], check=True)


if __name__ == '__main__':
    main()
