# Проверка на обходе 46704620 (не участвовал в обучении): картинка, надпись, координаты и их сочетание.
# Прямой проход — эталон numpy на весах float16 (так же считает CnnOps.java).
import json, sys
from pathlib import Path
from collections import Counter, defaultdict
import numpy as np
from PIL import Image
sys.path.insert(0, str(Path(__file__).resolve().parent)); sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from common import WORK, DATA, load
import os
from instances import TYPES, I
from cnn_ops import resize_crop_rgb
CODES = [t[0] for t in TYPES]; NAMES = [t[1] for t in TYPES]; NT = len(TYPES)

from reference import load as _load, forward
IMGW, PLW = _load(Path(os.environ.get('BLDID_BIN', WORK / 'building_id_cnn.bin')).read_bytes())

NOISE = float(sys.argv[1]) if len(sys.argv) > 1 else 0.0

def main():
    print('доп. сдвиг камеры', NOISE, 'px')
    F = load('frames_pos.json')
    byKey = {tuple(v['key']): (f, np.array(v['pos'])) for f, v in F.items()}
    # координаты: камера по номеру клетки змейки — среднее положений этой клетки в обходах обучения
    nominal = defaultdict(list)
    for (run, r, c), (f, pos) in byKey.items():
        if run != 2: nominal[(r, c)].append(pos)
    nominal = {k: np.mean(v, 0) for k, v in nominal.items()}
    cam_err = [np.linalg.norm(byKey[k][1] - nominal[k[1:]]) for k in byKey if k[0] == 2 and k[1:] in nominal]
    print('ошибка камеры «по счёту свайпов» на проверочном обходе: средняя %.0f px, макс %.0f px' % (np.mean(cam_err), np.max(cam_err)))
    d = np.load(WORK / 'ds.npz')
    te = np.where(d['img_run'] == 2)[0]
    plates = [p for p in load('real_plates.json') if p['run'] == 2]
    INST = np.array([[x, y] for _, x, y in I], float)
    res = Counter(); errs = []
    UNIQUE = {t for t, n in Counter(c for c, _, _ in I).items() if n == 1}
    rows = []
    for i in te:
        run, r, c, x, y = d['img_meta'][i]; key = (2, int(r), int(c)); truth = int(d['img_y'][i]); inst = int(d['img_inst'][i])
        if key[1:] not in nominal: continue
        f, pos = byKey[key]
        pi = forward(IMGW, d['img_X'][i].astype(np.float32), False)
        pp = None
        for p in plates:
            if p['f'] != f: continue
            x0, y0, x1, y1 = p['box']; tx, ty = (x0 + x1) / 2, y0 - 45
            if abs(tx - x) < 60 and -30 < ty - y < 70:
                rgb = np.asarray(Image.open(f).convert('RGB')); H, W, _ = rgb.shape
                pp = forward(PLW, resize_crop_rgb(rgb, 24, 96, (x0 - 4) / W, (y0 - 3) / H, (x1 + 4) / W, (y1 + 3) / H), True); break
        cam = nominal[key[1:]] + NOISE * np.array([np.cos(hash(key) % 628 / 100), np.sin(hash(key) % 628 / 100)])
        rows.append(dict(i=i, key=key, x=x, y=y, truth=truth, inst=inst, pi=pi, pp=pp, cam=cam))
    # самопривязка: здания, которые на карте в единственном числе и уверенно узнаны, уточняют положение камеры
    corr = defaultdict(list)
    for w in rows:
        q = w['pi'] * (w['pp'] if w['pp'] is not None else 1); q = q / q.sum(); t = int(q.argmax())
        if t and CODES[t] in UNIQUE and q[t] > 0.9:
            k = [j for j, (c, _, _) in enumerate(I) if c == CODES[t]][0]
            corr[w['key']].append(INST[k] - (np.array([w['x'], w['y']]) + w['cam']))
    def fuse(w, est, sig=45):
        pi, pp = w['pi'], w['pp']
        dist = np.hypot(INST[:, 0] - est[0], INST[:, 1] - est[1])
        sc = {-1: np.log(pi[0] + 1e-6) - 0.5 * (100 / sig) ** 2 + (np.log(pp[0] + 1e-3) if pp is not None else 0)}
        for k in np.where(dist < 4 * sig)[0]:
            t = CODES.index(I[k][0])
            sc[int(k)] = np.log(pi[t] + 1e-6) - 0.5 * (dist[k] / sig) ** 2 + (np.log(pp[t] + 1e-3) if pp is not None else 0)
        best = max(sc, key=sc.get); return best, (0 if best == -1 else CODES.index(I[best][0])), dist
    for w in rows:
        truth, inst = w['truth'], w['inst']
        est = np.array([w['x'], w['y']]) + w['cam']
        best, fus_t, dist = fuse(w, est)
        k = int(np.argmin(dist)); coord_t = CODES.index(I[k][0]) if dist[k] < 90 else 0; coord_i = k if dist[k] < 90 else -1
        img_t = int(w['pi'].argmax()); pl_t = int(w['pp'].argmax()) if w['pp'] is not None else None
        cs = corr.get(w['key'])
        est2 = est + (np.median(cs, 0) if cs else 0)
        best2, fus2_t, _ = fuse(w, est2, 30 if cs else 45)
        res['n'] += 1; res['coord_type'] += coord_t == truth; res['coord_inst'] += coord_i == inst
        res['img'] += img_t == truth; res['fus_type'] += fus_t == truth; res['fus_inst'] += best == inst
        res['self_type'] += fus2_t == truth; res['self_inst'] += best2 == inst; res['self_frames'] += bool(cs)
        if pl_t is not None: res['plate_n'] += 1; res['plate'] += pl_t == truth
        if fus2_t != truth or best2 != inst: errs.append((w['key'], int(w['x']), int(w['y']), NAMES[truth], 'карт:' + NAMES[img_t], 'надп:' + (NAMES[pl_t] if pl_t is not None else '—'), 'коорд:' + NAMES[coord_t], 'итог:' + NAMES[fus2_t], 'здание' if best2 == inst else 'не то здание'))
    n = res['n']
    print(f"проверка: {n} точек (здания и пустые места), из них с подписью {res['plate_n']}")
    print(f"  координаты:   тип {res['coord_type']/n:.1%}, конкретное здание {res['coord_inst']/n:.1%}")
    print(f"  картинка:     тип {res['img']/n:.1%}")
    print(f"  надпись:      тип {res['plate']/max(1,res['plate_n']):.1%} (где подпись найдена)")
    print(f"  все три:      тип {res['fus_type']/n:.1%}, конкретное здание {res['fus_inst']/n:.1%}")
    print(f"  все три + самопривязка камеры: тип {res['self_type']/n:.1%}, конкретное здание {res['self_inst']/n:.1%}")
    for e in errs: print('   ', *e)
    json.dump({k: int(v) for k, v in res.items()}, open(WORK / ('eval_%d.json' % NOISE), 'w'))

if __name__ == '__main__': main()
