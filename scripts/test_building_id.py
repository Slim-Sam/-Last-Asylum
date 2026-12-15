#!/usr/bin/env python3
"""Модель «какое здание» (15.12): BuildingId.java против эталона numpy на двух кадрах обхода 46704620, которого сеть
не видела при обучении. Картинка, надпись, координаты, их сочетание и самопривязка камеры. Без телефона и игры."""
import hashlib, json, re, subprocess, sys, tempfile
from pathlib import Path
import numpy as np
from PIL import Image
from test_cnn_vision_and_route import write_raw_rgb
from test_power_details_reader import BITMAP, ASSET_MANAGER, CONTEXT

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / 'asylum_helper_apk/src/ru/doublejoy/asylumhelper'
JAR = Path(sys.argv[1] if len(sys.argv) > 1 else '/tmp/helper-env/json.jar')
FIX = ROOT / 'scripts/fixtures/building_id'
BID = ROOT / 'scripts/vision_detector/building_id'
sys.path.insert(0, str(BID)); sys.path.insert(0, str(BID.parent))
from instances import TYPES, I
from reference import load, forward, image_input, plate_input
CODES = [t[0] for t in TYPES]

def hud(x, y):
    return (y < 190 or y > 1030 or x < 50 or x > 670 or (x < 105 and 640 < y < 1160) or (x > 600 and 850 < y < 1210))

def identify(pi, pp, mx, my, sig):
    best = np.log(pi[0] + 1e-6) - 0.5 * (100 / sig) ** 2 + (np.log(pp[0] + 1e-3) if pp is not None else 0); bi = -1
    for k, (c, x, y) in enumerate(I):
        d = np.hypot(x - mx, y - my)
        if d >= 4 * sig: continue
        t = CODES.index(c); s = np.log(pi[t] + 1e-6) - 0.5 * (d / sig) ** 2 + (np.log(pp[t] + 1e-3) if pp is not None else 0)
        if s > best: best, bi = s, k
    return bi

def main():
    asset = ROOT / 'asylum_helper_apk/assets/building_id_cnn.bin'
    java = (SRC / 'BuildingId.java').read_text(encoding='utf-8')
    sha = re.search(r'ASSET_SHA256 = "([0-9a-f]{64})"', java).group(1)
    assert hashlib.sha256(asset.read_bytes()).hexdigest() == sha, 'SHA-256 в BuildingId.java не совпадает с assets/building_id_cnn.bin'
    # карта и типы в Java = instances.py
    for name, vals in [('MAP_X', [x for _, x, _ in I]), ('MAP_Y', [y for _, _, y in I]), ('MAP_T', [CODES.index(c) for c, _, _ in I])]:
        got = [int(v) for v in re.search(name + r' = \{([^}]*)\}', java).group(1).split(',')]
        assert got == vals, name + ' в BuildingId.java ≠ instances.py'
    assert re.findall(r'"([^"]*)"', re.search(r'CODES = \{([^}]*)\}', java).group(1)) == CODES
    IMGW, PLW = load(asset.read_bytes())
    pos = json.loads((BID / 'data/frames_pos.json').read_text(encoding='utf-8'))
    plates = json.loads((BID / 'data/plates.json').read_text(encoding='utf-8'))
    def cam_of(key):
        return np.mean([v['pos'] for v in pos.values() if v['key'][0] != 2 and tuple(v['key'][1:]) == key], 0)
    def true_pos(key):
        return [v['pos'] for v in pos.values() if tuple(v['key']) == (2,) + key][0]
    def plates_of(cell):
        return [b for f, bs in plates.items() if '46704620' in f and f'city_r{cell[0]:02d}_c{cell[1]:02d}_' in f for b in bs]
    man = {'frames': []}; hits = tot = 0
    with tempfile.TemporaryDirectory(prefix='building-id-') as temp:
        work = Path(temp)
        for fn, cell in [('r3_city_r01_c01.jpg', (1, 1)), ('r3_city_r02_c03.jpg', (2, 3))]:
            im = Image.open(FIX / fn).convert('RGB'); rgb = np.asarray(im); write_raw_rgb(im, work / (fn + '.raw'))
            cam = cam_of(cell); tp = np.array(true_pos(cell))
            pts = []
            for k, (c, x, y) in enumerate(I):
                sx, sy = x - tp[0], y - tp[1]
                if not hud(sx, sy): pts.append((float(sx), float(sy), k))
            for sx, sy in [(150.0, 980.0), (560.0, 260.0)]:
                mx, my = sx + tp[0], sy + tp[1]
                if min(np.hypot(x - mx, y - my) for _, x, y in I) > 110: pts.append((sx, sy, -1))
            rows = []
            for sx, sy, k in pts:
                pi = forward(IMGW, image_input(rgb, sx, sy), False)
                box = None; pp = None
                for x0, y0, x1, y1, _ in plates_of(cell):
                    if abs((x0 + x1) / 2 - sx) < 60 and -30 < y0 - 45 - sy < 70: box = [x0, y0, x1, y1]; break
                if box: pp = forward(PLW, plate_input(rgb, *box), True)
                fused = identify(pi, pp, sx + cam[0], sy + cam[1], 45)
                hits += fused == k; tot += 1
                rows.append(dict(x=sx, y=sy, truth=k, img=pi.tolist(), plate_box=box, plate=None if pp is None else pp.tolist(), fused=fused))
            man['frames'].append(dict(raw=fn + '.raw', cam=cam.tolist(), true_cam=tp.tolist(), points=rows))
        print(f'эталон numpy: сочетание узнало {hits} из {tot} точек')
        assert tot >= 15 and hits >= tot - 1, (hits, tot)
        # 15.12, телефон 720x1560: город масштабирован по высоте (worldScale), разведка не нажимает сбор/ворота.
        ph = ROOT / 'scripts/fixtures/city_phone66'
        phone = []
        for fn, expect in [('probe_base_antidote.jpg', {(433, 732): True, (427, 845): True, (261, 412): True, (78, 831): False}),
                           ('probe_base_statue.jpg', {(439, 810): True, (302, 862): True, (294, 976): True, (183, 1268): False})]:
            im = Image.open(ph / fn).convert('RGB'); rgb = np.asarray(im); write_raw_rgb(im, work / (fn + '.raw'))
            ref = []
            for (x0, y0) in expect:
                pi = forward(IMGW, image_input(rgb, x0 + 75.0, y0 - 45.0), False)
                ref.append(dict(x=x0 + 75.0, y=y0 - 45.0, img=pi.tolist()))
            phone.append(dict(raw=fn + '.raw', expect=[dict(x0=k[0], y0=k[1], no_tap=v) for k, v in expect.items()], ref=ref))
        man['phone'] = phone
        (work / 'manifest.json').write_text(json.dumps(man), encoding='utf-8')
        classes = work / 'classes'; classes.mkdir()
        stubs = work / 'stubs'
        for rel, text in {'android/graphics/Bitmap.java': BITMAP, 'android/content/res/AssetManager.java': ASSET_MANAGER, 'android/content/Context.java': CONTEXT}.items():
            (stubs / rel).parent.mkdir(parents=True, exist_ok=True); (stubs / rel).write_text(text, encoding='utf-8')
        files = [str(p) for p in stubs.rglob('*.java')] + [str(SRC / 'BuildingId.java'), str(SRC / 'CnnOps.java'), str(SRC / 'BuildingPlates.java'), str(ROOT / 'scripts/tests/BuildingIdTest.java')]
        cp = str(JAR)
        subprocess.run(['javac', '-encoding', 'UTF-8', '-source', '8', '-target', '8', '-nowarn', '-cp', cp, '-d', str(classes), *files], check=True)
        subprocess.run(['java', '-Dfile.encoding=UTF-8', '-cp', f'{classes}:{cp}', 'ru.doublejoy.asylumhelper.BuildingIdTest',
                        str(work / 'manifest.json'), str(work), str(asset)], check=True)

if __name__ == '__main__': main()
