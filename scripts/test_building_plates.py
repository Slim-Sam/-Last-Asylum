#!/usr/bin/env python3
"""Подписи зданий в городе (14.12, «заходить в здания»): BuildingPlates.java на настоящих снимках обхода
против эталона numpy/scipy из manifest.json. Без телефона и игры."""
import hashlib, json, subprocess, sys, tempfile
from pathlib import Path
from PIL import Image
from test_cnn_vision_and_route import write_raw_rgb

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / 'asylum_helper_apk/src/ru/doublejoy/asylumhelper'
JAR = Path(sys.argv[1] if len(sys.argv) > 1 else '/tmp/helper-env/json.jar')
FIX = ROOT / 'scripts/fixtures/building_plates'

def main():
    man = json.loads((FIX / 'manifest.json').read_text())
    with tempfile.TemporaryDirectory(prefix='building-plates-') as temp:
        work = Path(temp)
        for row in man['samples']:
            p = ROOT / row['image']
            assert hashlib.sha256(p.read_bytes()).hexdigest() == row['sha256'], p
            im = Image.open(p).convert('RGB'); assert im.size == (720, 1280), im.size
            write_raw_rgb(im, work / (p.stem + '.raw'))
        classes = work / 'classes'; classes.mkdir()
        files = [str(SRC / 'BuildingPlates.java'), str(ROOT / 'scripts/tests/BuildingPlatesTest.java')]
        subprocess.run(['javac', '-encoding', 'UTF-8', '-source', '8', '-target', '8', '-nowarn', '-cp', str(JAR), '-d', str(classes), *files], check=True)
        subprocess.run(['java', '-Dfile.encoding=UTF-8', '-cp', f'{classes}:{JAR}', 'ru.doublejoy.asylumhelper.BuildingPlatesTest',
                        str(FIX / 'manifest.json'), str(work)], check=True)

if __name__ == '__main__': main()
