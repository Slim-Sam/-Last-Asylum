#!/usr/bin/env python3
"""Skill levels only from each selected skill's description (1.0.59).

Replays the real 1.0.58 Бестар report JPEGs (resized to the phone's 720x1280) with
the real Java models and dispatcher. Frames with skill 3/4 selected are synthetic
(gold corners moved); recorded scene results are injected only at the dispatcher
boundary. No APK/device claim.
"""
import ast, hashlib, json, subprocess, sys, tempfile
from pathlib import Path
from PIL import Image, ImageDraw
from test_cnn_vision_and_route import write_raw_rgb
ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / 'asylum_helper_apk/src/ru/doublejoy/asylumhelper'
JAR = Path(sys.argv[1] if len(sys.argv) > 1 and sys.argv[1].endswith('.jar') else '/tmp/helper-env/json.jar')
FIX = ROOT / 'scripts/fixtures'
# refineFiveSkillSquares on the 640x1138 report frames (x0,y0,x1,y1)
SQUARES = [(27, 136, 123, 232), (516, 136, 612, 232), (27, 282, 123, 378), (516, 282, 612, 378), (516, 428, 612, 524)]


def corners(sq):
    x0, y0, x1, y1 = sq
    return [(x0, y0), (x1, y0), (x0, y1), (x1, y1)]


def move_selection(img, src, dst, keep_src=False):
    out = img.copy()
    for (sx, sy), (dx, dy) in zip(corners(SQUARES[src]), corners(SQUARES[dst])):
        a = (sx - 14, sy - 14, sx + 14, sy + 14)
        b = (dx - 14, dy - 14, dx + 14, dy + 14)
        selected, normal = img.crop(a), img.crop(b)
        out.paste(selected, b[:2])
        if not keep_src:
            out.paste(normal, a[:2])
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
    with tempfile.TemporaryDirectory(prefix='skill-walk59-') as tmp:
        work = Path(tmp)
        for name, text in stubs.items():
            p = work / name; p.parent.mkdir(parents=True, exist_ok=True); p.write_text(text)
        for row in json.loads((FIX / 'bestar59/manifest.json').read_text()):
            p = FIX / 'bestar59' / row['file']
            assert hashlib.sha256(p.read_bytes()).hexdigest() == row['sha256'], p
        phone = lambda im: im.convert('RGB').resize((720, 1280), Image.Resampling.BILINEAR)
        stars = Image.open(FIX / 'bestar59/063_stars.jpg').convert('RGB')
        s1 = Image.open(FIX / 'bestar59/064_skill_slot1.jpg').convert('RGB')
        s2 = Image.open(FIX / 'bestar59/065_skill_slot2.jpg').convert('RGB')
        frames = {
            'stars': stars, 'slot1': s1, 'slot2': s2,
            'slot3': move_selection(s2, 1, 2), 'slot4': move_selection(s2, 1, 3),
            'two_selected': move_selection(s2, 1, 2, keep_src=True),
        }
        blank = s2.copy(); ImageDraw.Draw(blank).rectangle((60, 640, 600, 720), fill=(20, 30, 45)); frames['blank_description'] = blank
        for name, im in frames.items():
            write_raw_rgb(phone(im), work / f'{name}.raw')
        # Description reader regressions on other heroes (compressed emulator/report frames).
        for name, rel in {'cynthia12': 'emulator48/cynthia_skill.jpg', 'zoya24': 'hero_skills/zoya_skill_360.jpg',
                          'daskal23': 'hero_skills/daskal.png', 'lucius11': 'emulator48/lucius_skill_1.jpg',
                          'ulfrid1': 'emulator48/ulfrid_skill.jpg', 'griffith_slot4': 'griffith54/041e_after.jpg',
                          'duran_sr': 'duran_sr/start.jpg', 'overlay': 'emulator49/selected2_overlay.jpg'}.items():
            write_raw_rgb(Image.open(FIX / rel).convert('RGB'), work / f'{name}.raw')
        # 1.0.60 Марлена report frames (640x1138) -> phone 720x1280.
        for row in json.loads((FIX / 'marlena60/manifest.json').read_text()):
            assert hashlib.sha256((FIX / 'marlena60' / row['file']).read_bytes()).hexdigest() == row['sha256'], row['file']
        for name, rel in {'marlena_a': '024_after_skill_slot1.jpg', 'marlena_b': '025_skill_slot1.jpg', 'marlena_stars': '024_stars.jpg'}.items():
            write_raw_rgb(phone(Image.open(FIX / 'marlena60' / rel)), work / f'{name}.raw')
        classes = work / 'classes'; classes.mkdir()
        files = [str(p) for p in work.rglob('*.java')]
        files += [str(SRC / (n + '.java')) for n in ('ErrorPlate', 'HeroScreen', 'DigitOcr', 'CnnOps', 'HeroIdCnn', 'SceneUiCnn', 'RuTextOcrCnn', 'EquipmentObservationStore', 'VerifiedEquipmentCache', 'EquipmentTable', 'HeroInspectorEngine', 'ProfileDb')]
        files.append(str(ROOT / 'scripts/tests/SkillWalk59Test.java'))
        subprocess.run(['javac', '-nowarn', '-encoding', 'UTF-8', '-source', '8', '-target', '8', '-cp', str(JAR), '-d', str(classes), *files], check=True)
        subprocess.run(['java', '-cp', f'{classes}:{JAR}', 'ru.doublejoy.asylumhelper.SkillWalk59Test', str(ROOT / 'asylum_helper_apk/assets'), str(work)], check=True)


if __name__ == '__main__':
    main()
