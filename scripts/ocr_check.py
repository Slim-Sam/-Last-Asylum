#!/usr/bin/env python3
"""Автономная проверка DigitOcr (портирован 1:1 из Java) на снимках из /tmp.

Использование: python3 scripts/ocr_check.py IMG [IMG...]
Читает: строку статов (4 числа), окно БМ (фикс. и адаптивное), бейджи «Lv.N» слотов.
Нужно для калибровки новых областей чтения до правки Java.
"""
import re, sys, json, subprocess
from PIL import Image

GW, GH = 8, 12
COL_RUN_MIN, GLYPH_MIN, ASPECT_W = 2, 6, 1.55
GOLD_REJECT, WHITE_REJECT = 45.0, 25.0

def _templates():
    src = open('asylum_helper_apk/src/ru/doublejoy/asylumhelper/DigitOcr.java', encoding='utf-8').read()
    def grab(name):
        m = re.search(r'static final float\[\]\[\] ' + name + r' = \{(.*?)\n        \};', src, re.S)
        rows = re.findall(r'new float\[\]\{(.*?)\}', m.group(1), re.S)
        out = []
        for r in rows:
            vals = [float(x) for x in re.findall(r'-?\d+\.\d+f', r.replace(', ', ',').replace('f', '') ) ] if False else [float(x[:-1]) for x in re.findall(r'-?\d+(?:\.\d+)?f', r)]
            out.append(vals)
        return out
    return grab('GOLD'), grab('WHITE')

TGOLD, TWHITE = _templates()

def ink(mode, r, g, b):
    if mode == 0: return r >= 200 and g >= 145 and b <= g - 55 and r >= g
    return r >= 185 and g >= 185 and b >= 185 and max(r, g, b) - min(r, g, b) <= 45

class Mask:
    def __init__(s, w, h): s.w, s.h, s.p = w, h, [False]*(w*h)
    def get(s, x, y): return s.p[x*s.h+y]

def band(px, W, H, x0, y0, x1, y1, mode):
    X0, X1 = max(0, round(x0*W)), min(W, round(x1*W))
    Y0, Y1 = max(0, round(y0*H)), min(H, round(y1*H))
    m = Mask(X1-X0, Y1-Y0)
    for x in range(m.w):
        for y in range(m.h):
            c = px[X0+x, Y0+y]
            m.p[x*m.h+y] = ink(mode, c[0], c[1], c[2])
    return m

def col_ink(m, x, t=None, b=None):
    t = 0 if t is None else t; b = m.h if b is None else b
    return sum(1 for y in range(t, b) if m.get(x, y))

def add_glyph(out, m, s, e):
    t, b, inkn = m.h, 0, 0
    for x in range(s, e):
        for y in range(m.h):
            if m.get(x, y):
                inkn += 1
                if y < t: t = y
                if y+1 > b: b = y+1
    if inkn >= GLYPH_MIN and b > t: out.append((s, e, t, b))

def digit_glyphs(m):
    gs, s = [], -1
    for x in range(m.w+1):
        on = x < m.w and col_ink(m, x) >= COL_RUN_MIN
        if on and s < 0: s = x
        if not on and s >= 0: add_glyph(gs, m, s, x); s = -1
    if not gs: return []
    hs = sorted(g[3]-g[2] for g in gs)
    hmed = hs[len(hs)//2]
    ds = [g for g in gs if hmed*0.75 <= g[3]-g[2] <= hmed*1.2]
    if not ds: return []
    ws = sorted(g[1]-g[0] for g in ds)
    wmed = ws[len(ws)//2]
    out = []
    for g in ds:
        x0, x1, y0, y1 = g
        if x1-x0 > wmed*ASPECT_W:
            parts = max(2, min(8, round((x1-x0)/wmed)))
            half = max(1, wmed//3)
            cuts = [x0]+[0]*(parts-1)+[x1]
            for k in range(1, parts):
                c = x0 + k*(x1-x0)//parts
                best, bin_ = -1, 1 << 30
                for x in range(max(x0+1, c-half), min(x1-1, c+half)+1):
                    v = col_ink(m, x, y0, y1)
                    if v < bin_: bin_, best = v, x
                cuts[k] = best if best > 0 else c
            for k in range(parts):
                a, b2 = cuts[k], cuts[k+1]
                if b2-a < 2: continue
                if sum(col_ink(m, x, y0, y1) for x in range(a, b2)) >= GLYPH_MIN:
                    out.append((a, b2, y0, y1))
        else: out.append(g)
    return [g for g in out if g[3]-g[2] >= hmed*0.75]

def feat(m, g):
    x0, x1, y0, y1 = g
    w, h = x1-x0, y1-y0
    f = []
    for j in range(GH):
        for i in range(GW):
            ya, yb = j*h//GH, max(j*h//GH+1, (j+1)*h//GH)
            xa, xb = i*w//GW, max(i*w//GW+1, (i+1)*w//GW)
            ink = tot = 0
            for y in range(ya, yb):
                for x in range(xa, xb):
                    tot += 1
                    if m.get(x0+x, y0+y): ink += 1
            f.append(0.0 if tot == 0 else ink/tot)
    f.append(0.0 if h == 0 else w/h)
    return f

def dist(a, b): return int(sum(abs(x-y) for x, y in zip(a, b)))

def read(px, W, H, x0, y0, x1, y1, mode):
    m = band(px, W, H, x0, y0, x1, y1, mode)
    T = TGOLD if mode == 0 else TWHITE
    sb, worst = [], 0
    for g in digit_glyphs(m):
        f = feat(m, g)
        best, bd = 1 << 30, 0
        for d in range(10):
            v = dist(f, T[d])
            if v < best: best, bd = v, d
        sb.append(str(bd))
        worst = max(worst, best)
    return ''.join(sb), worst

def slots_boxes(px, W, H):
    """Рамки слотов: длинные горизонтальные прогоны цветов рамок в колонках."""
    cols = {'L': (0.02, 0.26), 'C': (0.36, 0.66), 'R': (0.75, 0.99)}
    res = {}
    for tag, (cx0, cx1) in cols.items():
        bands = []
        for y in range(round(0.15*H), round(0.80*H)):
            run = best = 0; bx = 0
            for x in range(round(cx0*W), round(cx1*W)):
                r, g, b = px[x, y][:3]
                ur = r > 170 and 95 < g < 175 and b < 110
                ssr = 110 < r < 205 and b > 145 and g < 125
                ex = r > 195 and g > 135 and b < 120
                if ur or ssr or ex:
                    run += 1
                    if run > best: best, bx = run, x-run+1
                else: run = 0
            if best > round(0.10*W): bands.append((y, bx, best))
        # пары верх/низ
        pairs = []
        used = set()
        for i, (y, bx, bw) in enumerate(bands):
            if i in used: continue
            for j in range(i+1, len(bands)):
                if j in used: continue
                y2 = bands[j][0]
                if 0.11*W <= y2-y <= 0.155*W and abs(bands[j][1]-bx) < 0.06*W:
                    pairs.append({'x': bx, 'top': y, 'bot': y2, 'w': bw})
                    used.add(i); used.add(j); break
        res[tag] = pairs
    return res

def badge_level(px, W, H, slot):
    """Уровень с бейджа: «Lv.N» в верхней части слота, цифры правее префикса."""
    size = slot['bot'] - slot['top']
    x0 = (slot['x'] + 0.24*size) / W
    x1 = (slot['x'] + 0.62*size) / W
    y0 = (slot['top'] + 0.13*size) / H
    y1 = (slot['top'] + 0.46*size) / H
    return read(px, W, H, x0, y0, x1, y1, 1)

def bands_of(px, W, H, y_from, y_to, test, min_run):
    """Строки [y_from,y_to), где в строке ≥ min_run чернильных пикселей → полосы (start,end)."""
    rows = []
    for y in range(y_from, y_to):
        n = sum(1 for x in range(0, W, 2) if test(*px[x, y]))
        rows.append(n >= min_run)
    out, s = [], -1
    for i, on in enumerate(rows):
        if on and s < 0: s = i
        if not on and s >= 0:
            if i - s >= 4: out.append((y_from + s, y_from + i))
            s = -1
    if s >= 0: out.append((y_from + s, y_to))
    return out

def clusters(px, W, y0, y1, test, min_n=2):
    cols = []
    for x in range(W):
        n = sum(1 for y in range(y0, y1) if test(*px[x, y]))
        cols.append(n >= min_n)
    out, s = [], -1
    for x, on in enumerate(cols):
        if on and s < 0: s = x
        if not on and s >= 0:
            if x - s > 3: out.append((s, x))
            s = -1
    if s >= 0: out.append((s, W))
    return out

def analyze(path):
    im = Image.open(path).convert('RGB')
    W, H = im.size
    px = im.load()
    gold = lambda r, g, b: r >= 200 and g >= 145 and b <= g - 55 and r >= g
    white = lambda r, g, b: r >= 185 and g >= 185 and b >= 185 and max(r, g, b) - min(r, g, b) <= 45
    print(path, f'{W}x{H}')
    # 1) БМ: первая широкая золотая полоса в [0.50H, 0.72H]
    gb = [b for b in bands_of(px, W, H, round(0.50*H), round(0.72*H), gold, 10) if b[1]-b[0] >= 8]
    print('  gold bands:', [(a, b, round(a/H, 3)) for a, b in gb[:4]])
    if gb:
        by0, by1 = gb[0]
        cs = clusters(px, W, by0-4, by1+4, gold)
        ws = sorted(b-a for a, b in cs)
        wmed = ws[len(ws)//2] if ws else 0
        digits = [(a, b) for a, b in cs if b-a <= wmed*2]      # медаль шире цифр — долой
        if digits:
            a0, a1 = digits[0][0], digits[-1][1]
            s, r = read(px, W, H, (a0-6)/W, (by0-6)/H, (a1+6)/W, (by1+6)/H, 0)
            print(f'  BM read = {s!r} (reject {r})')
        # 2) статы: последняя белая полоса высотой ≥1,5%H с ≥4 кластерами в [BM+0.02H, BM+0.30H]
        wb = bands_of(px, W, H, by1 + round(0.02*H), min(H, by1 + round(0.30*H)), white, 8)
        picked = None
        for a, b in reversed(wb):
            if b-a >= round(0.015*H) and len(clusters(px, W, a, b, white)) >= 4: picked = (a, b); break
        print('  white bands:', [(a, b, round(a/H, 3), len(clusters(px, W, a, b, white))) for a, b in wb[:5]])
        if picked:
            sy0, sy1 = picked
            cs = clusters(px, W, sy0, sy1, white)
            groups, cur = [], [cs[0]]
            for a, b in cs[1:]:
                if a - cur[-1][1] > round(0.035*W): groups.append(cur); cur = [(a, b)]
                else: cur.append((a, b))
            groups.append(cur)
            print('  stats band', picked, 'groups:', len(groups), [(g[0][0], g[-1][1]) for g in groups])
            names = ['atk', 'hp', 'def', 'lead']
            if len(groups) == 4:
                for i, g in enumerate(groups):
                    s, r = read(px, W, H, (g[0][0]-4)/W, (sy0-4)/H, (g[-1][1]+4)/W, (sy1+4)/H, 1)
                    print(f'  {names[i]} = {s!r} (reject {r})')
            else:
                print('  !! групп не 4 — окно не годится')
    # 3) слоты и бейджи Lv
    sb = slots_boxes(px, W, H)
    for tag, ps in sb.items():
        seen = []
        for p in ps:
            if any(abs(p['top'] - t) < 10 for t in seen): continue
            seen.append(p['top'])
            size = p['bot'] - p['top']
            # отпечаток бейджа (зона «Lv.N», без красной точки) + попытка OCR
            bx0, bx1 = p['x'] + round(0.18*size), p['x'] + round(0.72*size)
            by0, by1 = p['top'] + round(0.03*size), p['top'] + round(0.28*size)
            fp = []
            for yy in range(by0, by1, max(1, (by1-by0)//7)):
                for xx in range(bx0, bx1, max(1, (bx1-bx0)//11)):
                    c = px[xx, yy]; fp += [c[0]//32, c[1]//32, c[2]//32]
            s, r = read(px, W, H, (p['x']+round(0.50*size))/W, (p['top']+round(0.05*size))/H,
                        (p['x']+round(0.80*size))/W, (p['top']+round(0.25*size))/H, 1)
            ok = '✓' if r <= 20 and 1 <= len(s) <= 2 else '✗'
            print(f'  slot {tag} x={p["x"]} y={p["top"]}..{p["bot"]}: lvl_fp={len(fp)} OCR={s!r} (reject {r}) {ok}')

def main():
    for path in sys.argv[1:]:
        analyze(path)

if __name__ == '__main__':
    main()
