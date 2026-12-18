#!/usr/bin/env python3
"""Read-only, sample-specific OCR experiment for four supplied stat popups.

No model-based popup detection, app integration, taps, or profile updates.
Requires Pillow, Node, local Tesseract.js/core 5.1.1 and local tessdata_fast rus.
"""
import hashlib
import json
from pathlib import Path
import subprocess
import sys
import tempfile
from PIL import Image, ImageOps

SAMPLES = [
    ('attack', '05-942', '5dcf8da37bd486a31572362f06aed4e52d8d6ade79a3a57e3967dcdd9f215e90', (0.01, .46, .54, .71),
     [98693, 33504, 9567, 22148, 4585, 24104, 30, 4753, 0, 0], False),
    ('health', '21-101', '3096d0a3b93a4077d1589aafdbd780fb509b82c714015dcfa6599bd2ec3f1d62', (.12, .46, .65, .71),
     [8488243, 1644439, 469760, 1280259, 695929, 3748728, 1500, 171040, 476586, 0], False),
    ('defense', '24-703', '634945d492b930861c206c742d55455fb481cbf723e2a274a1656a16ee293f0e', (.35, .48, .88, .71),
     [], True),  # The volume overlay obscures the total: never accept this sample.
    ('leadership', '28-256', '3bb3c93bddb436ade095a65ec2e26a18c5ff29b09ff3f443800f3b2ee1ad272b', (.46, .56, .99, .71),
     [454, 350, 102, 0, 2], False),
]
RUS_SHA = 'e16e5e036cce1d9ec2b00063cf8b54472625b9e14d893a169e2b0dedeb4df225'


def sha(path):
    with path.open('rb') as f:
        return hashlib.file_digest(f, 'sha256').hexdigest()


def main():
    if len(sys.argv) != 3:
        raise SystemExit('Usage: benchmark_stat_popups.py <screenshot-dir> <traineddata-dir>')
    root, lang = map(Path, sys.argv[1:])
    if sha(lang / 'rus.traineddata') != RUS_SHA:
        raise ValueError('Unexpected Russian traineddata')
    # Validate all sources before running OCR or writing anything.
    for _, suffix, expected_hash, _, _, _ in SAMPLES:
        path = root / f'Screenshot_2026-12-05-19-33-{suffix}_com.phs.global.jpg'
        if sha(path) != expected_hash:
            raise ValueError('Unexpected screenshot SHA: ' + path.name)
    with tempfile.TemporaryDirectory(prefix='stat-popup-ocr-') as tmp:
        tests = []
        for name, suffix, _, box, expected, blocked in SAMPLES:
            path = root / f'Screenshot_2026-12-05-19-33-{suffix}_com.phs.global.jpg'
            with Image.open(path) as im:
                if im.size != (1080, 2340):
                    raise ValueError('Unexpected screenshot dimensions')
                x0, y0, x1, y1 = box
                crop = im.crop((int(im.width*x0), int(im.height*y0), int(im.width*x1), int(im.height*y1)))
                crop = ImageOps.grayscale(crop)
                # Remove any colour ICC profile after converting to greyscale.
                crop.info.pop('icc_profile', None)
                crop = crop.resize((crop.width*2, crop.height*2))
                out = Path(tmp) / (name + '.png')
                crop.save(out)
            tests.append({'name': name, 'path': str(out), 'expectedNumbers': expected, 'blocked': blocked})
        manifest = Path(tmp) / 'manifest.json'
        manifest.write_text(json.dumps(tests, ensure_ascii=False), encoding='utf-8')
        subprocess.run(['node', str(Path(__file__).with_suffix('.js')), str(manifest), str(lang.resolve())], check=True)


if __name__ == '__main__':
    main()
