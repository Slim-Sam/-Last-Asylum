#!/usr/bin/env python3
"""Skill walk (1.0.59) on Хастар (two real 1.0.55 report JPEGs) and SR Дюран (two real
1.0.56 report JPEGs). Real frames show skill 1 selected; frames with other skills selected
are synthetic (gold corners moved, description unchanged). Not native RGB, no device claim.
Replaces the former Khastar55/Duran badge-fallback replays."""
import ast, hashlib, subprocess, sys, tempfile
from pathlib import Path
from PIL import Image, ImageDraw
from test_cnn_vision_and_route import write_raw_rgb
ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / 'asylum_helper_apk/src/ru/doublejoy/asylumhelper'
JAR = Path(sys.argv[1] if len(sys.argv) > 1 and sys.argv[1].endswith('.jar') else '/tmp/helper-env/json.jar')
FIX = ROOT / 'scripts/fixtures'
EXPECTED = {'khastar55/11a9.jpg': '3afe8258ab4e74db78c6b4bc6484982a05d10ea792777517fe18640b3a5e23d9',
            'khastar55/7c81.jpg': 'e0222805e3523f5cae2ce483918d8443dc8b6436cefecf3e4cc163e5ed6651d6'}
# refineFiveSkillSquares: 640x1138 report frames and Дюран resized to 720x1560
SQ640 = [(27, 136, 123, 232), (516, 136, 612, 232), (27, 282, 123, 378), (516, 282, 612, 378), (516, 428, 612, 524)]
SQ720 = [(30, 264, 138, 372), (580, 264, 688, 372), (30, 428, 138, 536), (580, 428, 688, 536), (580, 592, 688, 700)]


def move(img, squares, src, dst):
    out = img.copy()
    cs = lambda s: [(s[0], s[1]), (s[2], s[1]), (s[0], s[3]), (s[2], s[3])]
    for (sx, sy), (dx, dy) in zip(cs(squares[src]), cs(squares[dst])):
        a = (sx - 14, sy - 14, sx + 14, sy + 14); b = (dx - 14, dy - 14, dx + 14, dy + 14)
        sel, normal = img.crop(a), img.crop(b)
        out.paste(sel, b[:2]); out.paste(normal, a[:2])
    return out


def main():
    wanted = {'android/graphics/Bitmap.java', 'android/content/res/AssetManager.java', 'android/content/Context.java', 'android/util/AtomicFile.java'}
    stubs = {}
    for n in ast.walk(ast.parse((ROOT / 'scripts/test_cnn_vision_and_route.py').read_text())):
        if isinstance(n, ast.Call) and isinstance(n.func, ast.Attribute) and n.func.attr == 'write_text' and n.args:
            d = n.func.value
            if isinstance(d, ast.BinOp) and isinstance(d.right, ast.Constant) and d.right.value in wanted:
                stubs[d.right.value] = ast.literal_eval(n.args[0])
    assert set(stubs) == wanted
    for rel, digest in EXPECTED.items():
        assert hashlib.sha256((FIX / rel).read_bytes()).hexdigest() == digest, rel
    with tempfile.TemporaryDirectory(prefix='skill-walk-heroes59-') as tmp:
        work = Path(tmp)
        for name, text in stubs.items():
            p = work / name; p.parent.mkdir(parents=True, exist_ok=True); p.write_text(text)
        for name in ('11a9', '7c81'):
            im = Image.open(FIX / f'khastar55/{name}.jpg').convert('RGB')
            for k in range(4):
                f = im if k == 0 else move(im, SQ640, 0, k)
                write_raw_rgb(f.resize((720, 1280), Image.Resampling.BILINEAR), work / f'k{name}_s{k}.raw')
        for name, rel in (('d1', 'duran_sr/start.jpg'), ('d2', 'duran_sr/start_158c6b20_273.jpg')):
            im = Image.open(FIX / rel).convert('RGB').resize((720, 1560), Image.Resampling.BILINEAR)
            for k in range(3):
                write_raw_rgb(im if k == 0 else move(im, SQ720, 0, k), work / f'{name}_s{k}.raw')
            write_raw_rgb(move(im, SQ720, 0, 3), work / f'{name}_support.raw')
        classes = work / 'classes'; classes.mkdir()
        files = [str(p) for p in work.rglob('*.java')]
        files += [str(SRC / (n + '.java')) for n in ('ErrorPlate', 'HeroScreen', 'DigitOcr', 'CnnOps', 'HeroIdCnn', 'SceneUiCnn', 'RuTextOcrCnn', 'EquipmentObservationStore', 'VerifiedEquipmentCache', 'EquipmentTable', 'HeroInspectorEngine', 'ProfileDb')]
        files.append(str(ROOT / 'scripts/tests/SkillWalkHeroes59Test.java'))
        subprocess.run(['javac', '-nowarn', '-encoding', 'UTF-8', '-source', '8', '-target', '8', '-cp', str(JAR), '-d', str(classes), *files], check=True)
        subprocess.run(['java', '-cp', f'{classes}:{JAR}', 'ru.doublejoy.asylumhelper.SkillWalkHeroes59Test', str(ROOT / 'asylum_helper_apk/assets'), str(work)], check=True)


if __name__ == '__main__':
    main()
