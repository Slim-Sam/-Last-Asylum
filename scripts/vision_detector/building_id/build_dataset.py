# Набор для модели «какое здание»: вырезки зданий (картинка), подписи (надпись), сдвиги кадров (координаты).
# Обучение — обходы c664db28 и 8a4a8d3e, проверка — 46704620 (другой заход в игру, не видела при обучении).
import json, sys, glob, random, re
from pathlib import Path
import numpy as np
from PIL import Image, ImageDraw, ImageFont, ImageFilter
sys.path.insert(0, str(Path(__file__).resolve().parent)); sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from common import WORK, SPRITES, load
from instances import TYPES, I, NO_NEG, SQUAD
from cnn_ops import resize_crop_rgb

CODES = [t[0] for t in TYPES]; CI = {c: i for i, c in enumerate(CODES)}
IMG = 40; WIN = 150           # окно 150 px кадра шириной 720 → 40x40
PH, PW = 24, 96               # подпись → 24x96
rng = np.random.default_rng(7); random.seed(7)

F = load('frames_pos.json')
frames = [(f, v['key'], np.array(v['pos'])) for f, v in F.items()]
INST = np.array([[x, y] for _, x, y in I], float)

def hud(x, y):
    return (y < 190 or y > 1030 or x < 50 or x > 670 or (x < 105 and 640 < y < 1160) or (x > 600 and 850 < y < 1210))

def crop(rgb, cx, cy, side, h=IMG, w=IMG):
    H, W, _ = rgb.shape
    return resize_crop_rgb(rgb, h, w, (cx - side / 2) / W, (cy - side * h / w / 2) / H, (cx + side / 2) / W, (cy + side * h / w / 2) / H)

def jitter_color(x):
    a = rng.uniform(0.82, 1.18); b = rng.uniform(-0.06, 0.06); c = rng.uniform(0.9, 1.1, 3)
    return np.clip((x - 0.5) * a + 0.5 + b, 0, 1) * c

img_X, img_y, img_inst, img_run, img_meta = [], [], [], [], []
plate_X, plate_y, plate_run = [], [], []
for f, key, pos in frames:
    run = key[0]
    rgb = np.asarray(Image.open(f).convert('RGB'))
    train = run != 2
    for k, (code, ix, iy) in enumerate(I):
        x, y = ix - pos[0], iy - pos[1]
        if hud(x, y): continue
        reps = 10 if train else 1
        for r in range(reps):
            if train:
                dx, dy = rng.normal(0, 10, 2).clip(-24, 24); s = WIN * rng.uniform(0.85, 1.2)
                v = jitter_color(crop(rgb, x + dx, y + dy, s))
            else:
                v = crop(rgb, x, y, WIN)
            img_X.append(v.astype(np.float16)); img_y.append(CI[code]); img_inst.append(k); img_run.append(run); img_meta.append([run, key[1], key[2], x, y])
    # «нет здания»
    n = 0; tries = 0
    while n < (14 if train else 6) and tries < 400:
        tries += 1
        x, y = rng.uniform(80, 640), rng.uniform(200, 1020)
        if hud(x, y): continue
        mx, my = x + pos[0], y + pos[1]
        if np.min(np.hypot(INST[:, 0] - mx, INST[:, 1] - my)) < 105: continue
        if min(np.hypot(a - mx, b - my) for a, b in NO_NEG) < 130: continue
        v = crop(rgb, x, y, WIN * (rng.uniform(0.85, 1.2) if train else 1))
        img_X.append((jitter_color(v) if train else v).astype(np.float16)); img_y.append(0); img_inst.append(-1); img_run.append(run); img_meta.append([run, key[1], key[2], x, y]); n += 1

# --- настоящие подписи (детектор BuildingPlates.java) ---
P = load('plates.json')
SQ = np.array([[a, b] for a, b, _ in SQUAD], float)
real_plates = []
for f, boxes in P.items():
    if f not in F: continue
    run = F[f]['key'][0]; pos = np.array(F[f]['pos']); rgb = np.asarray(Image.open(f).convert('RGB'))
    for x0, y0, x1, y1, sk in boxes:
        mx, my = pos[0] + (x0 + x1) / 2, pos[1] + y0
        d = [(abs(mx - ix) + abs(my - iy - 60) * 0.7, k) for k, (c, ix, iy) in enumerate(I) if 5 < my - iy < 140 and abs(mx - ix) < 75]
        dq = [(abs(mx - a) + abs(my - b - 60) * 0.7, -1) for a, b in SQ if 5 < my - b < 140 and abs(mx - a) < 75]
        cand = sorted(d + dq)
        if not cand and abs(mx - 598) < 130 and 0 < my - 674 < 170: cand = [(0, 7)]  # «…ной склад» — Травяной склад (#7)
        if not cand and min(np.hypot(a - mx, b - my) for a, b in NO_NEG) < 170: continue  # подпись здания без разметки
        if not cand: lab = 0
        else: lab = CI['squad'] if cand[0][1] == -1 else CI[I[cand[0][1]][0]]
        real_plates.append((f, run, [x0, y0, x1, y1], lab))
        reps = 25 if run != 2 else 1
        for r in range(reps):
            if run != 2:
                j = rng.normal(0, 2.5, 4); bx = [x0 - 4 + j[0], y0 - 3 + j[1], x1 + 4 + j[2], y1 + 3 + j[3]]
            else:
                bx = [x0 - 4, y0 - 3, x1 + 4, y1 + 3]
            H, W, _ = rgb.shape
            v = resize_crop_rgb(rgb, PH, PW, bx[0] / W, bx[1] / H, bx[2] / W, bx[3] / H)
            if run != 2: v = jitter_color(v)
            plate_X.append(v.astype(np.float16)); plate_y.append(lab); plate_run.append(run)

# --- синтетические подписи: тот же вид полосы, текст названий (2–3 строки как в игре) ---
LINES = {
 'sanctuary': ['Святилище'], 'walls': ['Стены'], 'infirmary': ['Лазарет'], 'falcon': ['Соколиная', 'башня'],
 'lab': ['Исследовательс', 'кая', 'лаборатория'], 'gear_ws': ['Мастерская', 'снаряжения'], 'alliance_hall': ['Зал альянса'],
 'farm': ['Ферма'], 'sawmill': ['Лесопилка'], 'antidote_ws': ['Мастерская', 'противоядий'], 'herb_garden': ['Цветник'],
 'iron_ws': ['Мастерская', 'железного', 'рудника № {n}'], 'residence': ['Резиденция'], 'tavern': ['Таверна'],
 'builder': ['Хижина', 'строителя'], 'grain_store': ['Зерновой склад'], 'wood_store': ['Древесный', 'склад'],
 'herb_store': ['Травяной склад'], 'monument': ['Монумент'], 'lord_statue': ['Статуя лорда'], 'merchant': ['Кочевой', 'торговец'],
 'scout': ['Отряд разведки'], 'furnace': ['Пылающая', 'печь'], 'stable': ['Личная', 'конюшня'], 'watchtower': ['Сторожевая', 'башня'],
 'relic_hall': ['Зал реликвий'], 'alliance_stable': ['Конюшня', 'альянса'], 'explorer_camp': ['Лагерь', 'исследователя'],
 'raven_ws': ['Мастерская', 'ворона'], 'epigraph_ws': ['Мастерская', 'эпиграфов'], 'raven_nest': ['Гнездо ворона'],
 'secret_ops': ['Центр тайных', 'операций'], 'smelter': ['Плавильный', 'цех'], 'weaving_ws': ['Ткацкая', 'мастерская'],
 'training': ['Полигон'], 'arena': ['Арена'], 'barracks': ['Казарма'], 'soldier_shelter': ['Солдатский', 'приют'],
 'squad': ['Отряд {n}'],
}
import os
FONTS = [f for f in ['/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf', '/tmp/fonts/fonts/Open_Sans/OpenSans-Bold.ttf'] if os.path.isfile(f)]
bg_frames = [np.asarray(Image.open(f).convert('RGB')) for f, k, _ in frames if k[0] != 2][::3]

def synth(code):
    lines = [l.replace('{n}', str(rng.integers(1, 5))) for l in LINES[code]]
    fs = int(rng.integers(13, 19)); font = ImageFont.truetype(FONTS[rng.integers(0, len(FONTS))], fs)
    lh = int(fs * rng.uniform(1.05, 1.3)); tw = max(font.getbbox(l)[2] for l in lines)
    bw = int(max(tw + rng.integers(10, 40), rng.integers(90, 170))); bh = lh * len(lines) + int(rng.integers(4, 10))
    bgi = bg_frames[rng.integers(0, len(bg_frames))]
    x0, y0 = int(rng.integers(100, 600 - bw)), int(rng.integers(200, 1000 - bh))
    im = Image.fromarray(bgi[y0 - 10:y0 + bh + 10, x0 - 10:x0 + bw + 10].copy())
    band = Image.new('RGBA', im.size, (0, 0, 0, 0)); d = ImageDraw.Draw(band)
    g = int(rng.integers(70, 120)); a = int(rng.integers(150, 225))
    for xx in range(bw):  # плавный горизонтальный градиент, края прозрачнее
        e = min(xx, bw - xx) / (bw * 0.15); al = int(a * min(1, e))
        d.line([(10 + xx, 10), (10 + xx, 10 + bh)], fill=(g, g + 3, g + 12, al))
    im = Image.alpha_composite(im.convert('RGBA'), band); d = ImageDraw.Draw(im)
    for i, l in enumerate(lines):
        w = font.getbbox(l)[2]; tx = 10 + (bw - w) / 2 + rng.normal(0, 2); ty = 10 + 3 + i * lh
        d.text((tx, ty), l, font=font, fill=(250, 250, 250), stroke_width=int(rng.integers(0, 2)), stroke_fill=(40, 40, 50))
    im = im.convert('RGB')
    if rng.random() < 0.5: im = im.filter(ImageFilter.GaussianBlur(rng.uniform(0.2, 0.8)))
    arr = np.asarray(im)
    # рамка как у детектора, иногда обрезанная (подпись наполовину за краем/значком)
    bx = [10 - 4, 10 - 3, 10 + bw + 4, 10 + bh + 3]
    if rng.random() < 0.3:
        cut = rng.uniform(0.1, 0.35) * bw
        if rng.random() < 0.5: bx[0] += cut
        else: bx[2] -= cut
    if rng.random() < 0.15 and len(lines) > 1:
        if rng.random() < 0.5: bx[3] = 10 + lh + 3
        else: bx[1] = 10 + bh - lh - 3
    j = rng.normal(0, 2, 4); bx = [bx[0] + j[0], bx[1] + j[1], bx[2] + j[2], bx[3] + j[3]]
    H, W, _ = arr.shape
    return resize_crop_rgb(arr, PH, PW, bx[0] / W, bx[1] / H, bx[2] / W, bx[3] / H)

syn_X, syn_y = [], []
for code in LINES:
    for r in range(260):
        syn_X.append(jitter_color(synth(code)).astype(np.float16)); syn_y.append(CI[code])
# «не подпись»: ложные полосы — случайные куски кадров того же размера
for r in range(1500):
    bgi = bg_frames[rng.integers(0, len(bg_frames))]; w = rng.integers(70, 200); h = rng.integers(16, 44)
    x0, y0 = rng.integers(60, 660 - w), rng.integers(180, 1040 - h)
    H, W, _ = bgi.shape
    syn_X.append(jitter_color(resize_crop_rgb(bgi, PH, PW, x0 / W, y0 / H, (x0 + w) / W, (y0 + h) / H)).astype(np.float16)); syn_y.append(0)

# --- спрайты из игровых вырезок на снегу (только для обучения картинки) ---
SPR = {'sanctuary': '1001', 'walls': '1002', 'infirmary': '1004', 'falcon': '1006', 'lab': '1007', 'gear_ws': '1008', 'alliance_hall': '1010',
       'farm': '1016', 'sawmill': '1017', 'herb_garden': '1019', 'training': '1020', 'antidote_ws': '1027', 'explorer_camp': '5002',
       'barracks': '5006', 'tavern': '5008', 'arena': '5010', 'residence': '5021', 'grain_store': '5023', 'wood_store': '5024',
       'herb_store': '5025', 'secret_ops': '5029', 'builder': '5031', 'scout': '5033', 'raven_ws': '5034', 'epigraph_ws': '5035',
       'raven_nest': '5036', 'monument': '5038', 'relic_hall': '5039', 'merchant': '5040', 'smelter': '5042', 'weaving_ws': '5043',
       'watchtower': '5049', 'stable': '5051', 'alliance_stable': '5052', 'soldier_shelter': '5055', 'lord_statue': '5056'}
snow = []
for f, k, pos in frames:
    if k[0] == 2: continue
    rgb = np.asarray(Image.open(f).convert('RGB'))
    for t in range(6):
        x, y = rng.uniform(150, 570), rng.uniform(280, 940)
        if np.min(np.hypot(INST[:, 0] - x - pos[0], INST[:, 1] - y - pos[1])) > 130: snow.append(rgb[int(y) - 100:int(y) + 100, int(x) - 100:int(x) + 100])
spr_X, spr_y = [], []
for code, sid in SPR.items():
    files = [p for p in glob.glob(SPRITES + '/*/game_assets/city/city_sprites/*--%s*.png' % sid)
             if re.search(r'--%s(_\d)?\.png$' % sid, p)]
    for p in files:
        sp = Image.open(p).convert('RGBA'); bb = sp.getbbox(); sp = sp.crop(bb)
        for r in range(max(4, 60 // len(files))):
            sc = 0.17 * rng.uniform(0.85, 1.15)
            s2 = sp.resize((max(8, int(sp.width * sc)), max(8, int(sp.height * sc))), Image.LANCZOS)
            # лёгкий «снег»: осветлить верхние грани
            arr = np.asarray(s2).astype(np.float32); lum = arr[..., :3].mean(-1, keepdims=True)
            arr[..., :3] = np.clip(arr[..., :3] * 0.75 + rng.uniform(40, 80) * (lum > 90) + 15, 0, 255)
            s2 = Image.fromarray(arr.astype(np.uint8))
            bg = Image.fromarray(snow[rng.integers(0, len(snow))].copy())
            bg.paste(s2, (100 - s2.width // 2, 100 - s2.height // 2), s2)
            v = crop(np.asarray(bg), 100 + rng.normal(0, 8), 100 + rng.normal(0, 8), WIN * rng.uniform(0.9, 1.1))
            spr_X.append(jitter_color(v).astype(np.float16)); spr_y.append(CI[code])

np.savez_compressed(WORK / 'ds.npz', img_X=np.array(img_X), img_y=np.array(img_y), img_inst=np.array(img_inst), img_run=np.array(img_run),
                    img_meta=np.array(img_meta, float), plate_X=np.array(plate_X), plate_y=np.array(plate_y), plate_run=np.array(plate_run),
                    syn_X=np.array(syn_X), syn_y=np.array(syn_y), spr_X=np.array(spr_X), spr_y=np.array(spr_y))
json.dump([dict(f=f, run=r, box=b, label=CODES[l]) for f, r, b, l in real_plates], open(WORK / 'real_plates.json', 'w'), ensure_ascii=False, indent=0)
print('img', len(img_X), 'test', sum(1 for r in img_run if r == 2), '| plates real', len(real_plates), 'syn', len(syn_X), '| sprites', len(spr_X))
from collections import Counter
print('real plate labels', Counter(CODES[l] for *_, l in real_plates))
