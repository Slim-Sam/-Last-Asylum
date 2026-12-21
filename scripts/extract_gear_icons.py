#!/usr/bin/env python3
"""Вырезает иконки слотов доспехов (tl/bl/tr/br × rarity) из реальных снимков игры.

Источники (все — реальные кадры, ничего не рисуем):
  UR  x4 : native карточка idx96_25 (1080x2340, helper_data/scans, sha256 из slot_badges.json);
  SSR x4 : карточка Кафы card_27 (360 mini-JPEG, hero_card_fields);
  MR tl/bl : кадр Марлены из урока-видео (720x1552, fps=1 кадр 015, slot_badges.json).

Геометрия квадратов — порт EquipmentTable.refineFourSlotSquares (та же формула
meanSaturation/meanLuma и тот же ±0.014h поиск по насыщенности рамки).

Чистка каждого кропа:
  1) бейдж «Lv.N»: белый текст детектируется в верхней полосе, bbox + 3px
     заливается горизонтальной интерполяцией по строкам (рамка не трогается);
  2) нижняя звёздная лента заменяется плоской медианой (звёзды уровня — не
     данные иконки, их рисует helper.html поверх).
Кадр рамки не трогаем. Результат: assets/gear_icons/{tl,bl,tr,br}_{ur,ssr,mr}.png.
"""
import io
import json
import subprocess
import zipfile
from pathlib import Path

import imageio_ffmpeg
import numpy as np
from PIL import Image

ROOT = Path(__file__).resolve().parents[1]
FIX = ROOT / 'scripts/fixtures'
OUT = ROOT / 'asylum_helper_apk/assets/gear_icons'
BADGES = json.loads((FIX / 'hero_card_fields/slot_badges.json').read_text(encoding='utf-8'))


def r5(x):
    """Java Math.round для положительных чисел (floor(x+0.5))."""
    return int(x + 0.5)


def refine_boxes(im):
    """Порт EquipmentTable.refineFourSlotSquares: порядок [tl, bl, tr, br]."""
    w, h = im.size
    a = np.asarray(im.convert('RGB')).astype(np.int32)
    sat = a.max(axis=2) - a.min(axis=2)
    luma = (299 * a[:, :, 0] + 587 * a[:, :, 1] + 114 * a[:, :, 2]) // 1000
    is169 = (w / h) > 0.51
    side = max(12, r5(0.143 * w))
    xs = [r5(0.0495 * w), r5(0.0495 * w), r5(0.8075 * w), r5(0.8075 * w)]
    base_y = ([r5(0.207 * h), r5(0.370 * h)] if is169
              else [r5(0.2425 * h), r5(0.3760 * h)])
    base_ys = [base_y[0], base_y[1], base_y[0], base_y[1]]
    pad = max(2, r5(0.014 * h))
    boxes = []
    for i in range(4):
        x0 = max(0, min(w - side, xs[i]))
        x1 = min(w, x0 + side)
        best_y, best_s = base_ys[i], -1e9
        sx0 = x0 + r5(0.16 * side)
        sx1 = max(sx0 + 2, x1 - r5(0.16 * side))
        sh = max(2, r5(0.025 * side))
        for dy in range(-pad, pad + 1):
            y0 = base_ys[i] + dy
            y1 = y0 + side
            if y0 < 2 or y1 >= h - 2:
                continue
            sc = (sat[y0 + 1:y0 + 1 + sh, sx0:sx1].mean()
                  + sat[y1 - 1 - sh:y1 - 1, sx0:sx1].mean()
                  - 0.25 * (luma[y0 - 2:y0, sx0:sx1].mean()
                            + luma[y1:y1 + 2, sx0:sx1].mean()))
            if sc > best_s:
                best_s, best_y = sc, y0
        boxes.append((x0, best_y, x1, best_y + side))
    return boxes


def clean(crop, strip_top=0.84):
    """Убирает бейдж «Lv.N» (горизонтальная интерполяция по строкам под белым
    текстом) и звёздную ленту (плоская медиана). Рамка квадрата не трогается.
    strip_top — верхняя граница ленты в долях стороны (у кадра урока-видео
    звёзды сидят выше типичной 0.84)."""
    n = crop.width
    a = np.asarray(crop.convert('RGB')).astype(np.float64)
    # 1) бейдж: ищем белый текст в верхней полосе, bbox + 3px, заливаем
    #    горизонтальным переходом от пикселя слева к пикселя справа.
    y0b, y1b = r5(0.05 * n), r5(0.28 * n)
    x0b, x1b = r5(0.15 * n), r5(0.85 * n)
    band = a[y0b:y1b, x0b:x1b]
    white = (band[:, :, 0] >= 185) & (band[:, :, 1] >= 185) & (band[:, :, 2] >= 185)
    if int(white.sum()) >= 8:
        ys, xs = np.where(white)
        bx0 = max(x0b, x0b + int(xs.min()) - 3)
        bx1 = min(x1b, x0b + int(xs.max()) + 4)
        by0 = max(y0b, y0b + int(ys.min()) - 3)
        by1 = min(y1b, y0b + int(ys.max()) + 4)
    else:  # белого текста не нашли — фиксированные доли (тот же layout UI)
        bx0, bx1, by0, by1 = r5(0.26 * n), r5(0.76 * n), y0b, r5(0.27 * n)
    if bx1 - bx0 >= 6 and by1 - by0 >= 4:
        for y in range(by0, by1):
            c0 = a[y, bx0 - 1]
            c1 = a[y, bx1]
            t = np.linspace(0.0, 1.0, bx1 - bx0, endpoint=False)[:, None]
            a[y, bx0:bx1] = c0 + (c1 - c0) * t
    # 2) звёздная лента: y >= 0.84n, внутри рамки (3% поля) -> плоская медиана
    fm = max(2, int(np.ceil(0.03 * n)))
    y2 = r5(strip_top * n)
    region = a[y2:n - fm, fm:n - fm]
    if region.size:
        med = np.median(region.reshape(-1, 3), axis=0)
        a[y2:n - fm, fm:n - fm] = med
    return Image.fromarray(a.clip(0, 255).astype(np.uint8))


def source_daskal():
    e = BADGES['native']['idx96_25']
    with zipfile.ZipFile(ROOT / e['archive']) as z:
        data = z.read(e['file'])
    import hashlib
    assert hashlib.sha256(data).hexdigest() == e['sha256'], 'idx96_25 sha256'
    return Image.open(io.BytesIO(data)).convert('RGB')


def source_marlena_video():
    e = BADGES['video']['marlena_v1_015']
    with zipfile.ZipFile(ROOT / e['archive']) as z:
        z.extract(e['file'], ROOT / '.cache/preview/vid')
    mp4 = ROOT / '.cache/preview/vid' / e['file']
    out_dir = ROOT / '.cache/preview/vid/frame'
    out_dir.mkdir(parents=True, exist_ok=True)
    subprocess.run([imageio_ffmpeg.get_ffmpeg_exe(), '-loglevel', 'error',
                    '-i', str(mp4), '-vf', 'fps=1', str(out_dir / '%03d.jpg')],
                   check=True)
    return Image.open(out_dir / '015.jpg').convert('RGB')


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    jobs = [
        (source_daskal(), ['tl_ur', 'bl_ur', 'tr_ur', 'br_ur'], 0.84),
        (Image.open(FIX / 'hero_card_fields/card_27.jpg').convert('RGB'),
         ['tl_ssr', 'bl_ssr', 'tr_ssr', 'br_ssr'], 0.84),
        (source_marlena_video(), ['tl_mr', 'bl_mr'], 0.74),
    ]
    qc = []
    keys_all = []
    for im, keys, strip_top in jobs:
        keys_all.extend(keys)
        boxes = refine_boxes(im)
        assert len(boxes) == 4
        for box, key in zip(boxes, keys):
            crop = im.crop(box)
            assert crop.width == crop.height >= 40, (key, crop.size)
            icon = clean(crop, strip_top=strip_top)
            icon.save(OUT / f'{key}.png')
            qc.append(icon)
            print(f'{key}: {crop.size[0]}px from {im.size}')
    # контактный лист для визуальной проверки (в /tmp, в репозиторий не идёт)
    w = max(i.width for i in qc)
    sheet = Image.new('RGB', (w * 5, w * 2), (24, 26, 32))
    for idx, icon in enumerate(qc):
        sheet.paste(icon, ((idx % 5) * w, (idx // 5) * w))
    sheet.save('/tmp/gear_icons_qc.png')
    print('QC sheet: /tmp/gear_icons_qc.png')
    inject_data_uris(keys_all)


def inject_data_uris(keys):
    """Вшивает иконки data-URI в helper.html (маркер-блок).

    CSP страницы: img-src data: только — файловые картинки браузер не покажет
    (так же Preview вшивает портреты героев). Без этого блока чипы падают на
    эмодзи-фолбэк."""
    import base64
    import re
    data = {k: 'data:image/png;base64,' + base64.b64encode((OUT / f'{k}.png').read_bytes()).decode('ascii')
            for k in keys}
    block = ('<!-- gear-icons-data:start -->\n<script>window.GEAR_ICON_DATA=' +
             json.dumps(data, ensure_ascii=True, separators=(',', ':')) +
             ';</script>\n<!-- gear-icons-data:end -->')
    html_path = ROOT / 'asylum_helper_apk/assets/helper.html'
    html = html_path.read_text(encoding='utf-8')
    if '<!-- gear-icons-data:start -->' in html:
        html = re.sub(r'<!-- gear-icons-data:start -->[\s\S]*?<!-- gear-icons-data:end -->',
                      lambda _m: block, html, count=1)
    elif '</head>' in html:
        html = html.replace('</head>', block + '\n</head>', 1)
    else:
        html += '\n' + block
    html_path.write_text(html, encoding='utf-8')
    print(f'injected GEAR_ICON_DATA: {len(keys)} icons, html {len(html)} chars')


if __name__ == '__main__':
    main()
