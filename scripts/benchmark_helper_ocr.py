#!/usr/bin/env python3
"""Офлайн-эксперимент OCR на предоставленном архиве. Не меняет приложение и профиль.

Нужны Pillow, Node.js, tesseract.js 5.1.1 / tesseract.js-core 5.1.1 в NODE_PATH,
а также официальный tessdata_fast rus.traineddata. Никакие файлы не скачиваются.
Пример: python3 scripts/benchmark_helper_ocr.py <архив.zip> <каталог-traineddata>
"""
from pathlib import Path
import hashlib
import io
import json
import subprocess
import sys
import tempfile
import zipfile
from PIL import Image, ImageFilter

EXPECTED = ["Марлена", "Артур", "Зоя", "Харпер", "Синтия", "Шэдоу", "Джокер",
            "Белла", "Люциус", "Хастар", "Селия", "Эш", "Кессо", "Сивир",
            "Гренвальд", "Бестар", "Дюран", "Кафа", "Уильям", "Робин",
            "Луи", "Белл", "Билли", "Николь"]
ARCHIVE_SHA = 'f2bb8e47ed737f2c85154fad476614b35ffee830f8cce0346c997245db9539d2'
RUS_SHA = 'e16e5e036cce1d9ec2b00063cf8b54472625b9e14d893a169e2b0dedeb4df225'

def sha(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()

def mask_name(im):
    # Эксперимент на одной геометрии; это не детектор экрана и не разрешение на тап.
    im = im.convert('RGB')
    width, height = im.size
    if (width, height) not in ((720, 1280), (720, 1560)):
        raise ValueError('Неожиданное разрешение кадра')
    im = im.crop((round(width*.20), round(height*.01), round(width*.80), round(height*.15)))
    w, h = im.size
    pix = im.load()
    candidates = []
    for colour in ('gold', 'purple', 'blue'):
        mask = Image.new('L', (w, h), 255)
        target = mask.load()
        counts = [0] * h
        for y in range(h):
            for x in range(w):
                r, g, b = pix[x, y]
                if colour == 'gold':
                    ink = r >= 160 and g >= 90 and r > g and b < g*.9 and r > b+60
                elif colour == 'purple':
                    ink = r >= 135 and b >= 130 and r > g*1.4 and b > g*1.4
                else:
                    ink = b >= 165 and g >= 145 and b > r+40 and g > r+25
                if ink:
                    target[x, y] = 0
                    counts[y] += 1
        start = None
        for y, count in enumerate(counts + [0]):
            if count >= 22 and start is None:
                start = y
            elif count < 22 and start is not None:
                if y-start >= 4:
                    candidates.append((start, y, mask, colour))
                    break
                start = None
    if not candidates:
        raise ValueError('Полоса имени не найдена')
    candidates.sort(key=lambda c: c[0])
    if len(candidates) > 1 and candidates[1][0] <= candidates[0][0]+3:
        raise ValueError('Цвет имени неоднозначен')
    start, end, mask, colour = candidates[0]
    region = mask.crop((0, max(0, start-6), w, min(h, end+6)))
    bbox = region.point(lambda value: 255-value).getbbox()
    if not bbox:
        raise ValueError('Пустая маска имени')
    crop = region.crop(bbox)
    padded = Image.new('L', (crop.width+16, crop.height+16), 255)
    padded.paste(crop, (8, 8))
    return padded.resize((padded.width*3, padded.height*3), Image.Resampling.NEAREST).filter(ImageFilter.MaxFilter(3)), colour

def main():
    if len(sys.argv) != 3:
        raise SystemExit(__doc__)
    archive, langs = Path(sys.argv[1]).resolve(), Path(sys.argv[2]).resolve()
    if sha(archive) != ARCHIVE_SHA or sha(langs/'rus.traineddata') != RUS_SHA:
        raise SystemExit('Неверный архив или версия модели (SHA-256)')
    with tempfile.TemporaryDirectory(prefix='helper-ocr-benchmark-') as temp, zipfile.ZipFile(archive) as z:
        names = sorted(n for n in z.namelist() if n.startswith('heroes_sweep_stars_unknown_') and n.endswith('.jpg'))
        if len(names) != len(EXPECTED) or len(set(names)) != len(EXPECTED):
            raise ValueError('Неполный архив')
        tests = []
        for idx, name in enumerate(names):
            if z.getinfo(name).file_size > 2_000_000:
                raise ValueError('Слишком большой кадр')
            with Image.open(io.BytesIO(z.read(name))) as im:
                mask, colour = mask_name(im)
            path = Path(temp)/f'{idx:02d}.png'
            mask.save(path)
            tests.append({'path': str(path), 'colour': colour, 'expected': EXPECTED[idx]})
        manifest = Path(temp)/'tests.json'
        manifest.write_text(json.dumps(tests, ensure_ascii=False), encoding='utf-8')
        subprocess.run(['node', str(Path(__file__).with_suffix('.js')), str(manifest), str(langs)], check=True)

if __name__ == '__main__':
    main()
