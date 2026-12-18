"""Эталон города для «где я?» по одному кадру (16.12, CityLocator.java).

Склейка кадров трёх обходов 14.12 (BlueStacks 720x1280, отдаление до упора) в координатах карты
`helper_scripts/city_map/buildings_bluestacks.json` (пиксель вида «в угол»): серый, шаг 4 px, медиана по обходам,
только середина кадра без интерфейса. Пишет `asylum_helper_apk/assets/city_ref_bs.bin`:
  'CREF' | int32 версия | int32 шаг | int32 x0 | int32 y0 | int32 w | int32 h | w*h байт (0 — нет данных), всё gzip.
"""
import gzip, struct, sys
import numpy as np
from PIL import Image
from common import load, ROOT

STEP = 4
X0, X1, Y0, Y1 = 100, 610, 165, 1045   # середина кадра без интерфейса (как mosaic.py)
OUT = ROOT / 'asylum_helper_apk/assets/city_ref_bs.bin'


def gray(im):
    a = np.asarray(im.convert('RGB'), np.float32)
    return a[..., 0] * 0.299 + a[..., 1] * 0.587 + a[..., 2] * 0.114


def build():
    d = load('frames_pos.json')
    items = [(v['key'], f, np.array(v['pos'])) for f, v in d.items()]
    x0 = int(np.floor(min(p[0] for *_, p in items) / STEP) * STEP)
    y0 = int(np.floor(min(p[1] for *_, p in items) / STEP) * STEP)
    W = int((max(p[0] for *_, p in items) + 720 - x0) // STEP) + 1
    H = int((max(p[1] for *_, p in items) + 1280 - y0) // STEP) + 1
    layers = {}
    for key, f, p in items:
        g = gray(Image.open(f))
        run = key[0]
        acc, cnt = layers.setdefault(run, (np.zeros((H, W), np.float32), np.zeros((H, W), np.float32)))
        # клетки эталона, центр которых попадает в середину кадра
        gx = np.arange(W) * STEP + x0 - p[0]
        gy = np.arange(H) * STEP + y0 - p[1]
        cx = np.where((gx >= X0) & (gx < X1))[0]
        cy = np.where((gy >= Y0) & (gy < Y1))[0]
        if not len(cx) or not len(cy):
            continue
        # среднее 4x4 вокруг точки
        sx = np.clip(np.round(gx[cx]).astype(int), 2, 717)
        sy = np.clip(np.round(gy[cy]).astype(int), 2, 1277)
        blk = np.zeros((len(cy), len(cx)), np.float32)
        for dy in range(-2, 2):
            for dx in range(-2, 2):
                blk += g[np.ix_(sy + dy, sx + dx)]
        blk /= 16
        acc[np.ix_(cy, cx)] += blk
        cnt[np.ix_(cy, cx)] += 1
    stack = []
    for run, (acc, cnt) in sorted(layers.items()):
        m = np.where(cnt > 0, acc / np.maximum(cnt, 1), np.nan)
        stack.append(m)
    ref = np.nanmedian(np.stack(stack), axis=0)
    out = np.where(np.isnan(ref), 0, np.clip(np.round(ref), 1, 255)).astype(np.uint8)
    return out, x0, y0


def save(ref, x0, y0, path=OUT):
    h, w = ref.shape
    raw = b'CREF' + struct.pack('>6i', 1, STEP, x0, y0, w, h) + ref.tobytes()
    path.write_bytes(gzip.compress(raw, 9, mtime=0))
    return path


if __name__ == '__main__':
    import warnings; warnings.simplefilter('ignore')
    ref, x0, y0 = build()
    p = save(ref, x0, y0)
    print(p, ref.shape, 'x0', x0, 'y0', y0, 'filled', round(float((ref > 0).mean()), 3), p.stat().st_size, 'bytes')
    if len(sys.argv) > 1:
        Image.fromarray(ref).save(sys.argv[1])
