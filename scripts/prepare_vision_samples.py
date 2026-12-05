#!/usr/bin/env python3
"""Подготовить 12 размеченных кадров из трёх конкретных архивов игрока.
Никакой сети и APK. Снимки сохраняются только в указанной новой папке.
Нужен проверенный локальный ffmpeg.
"""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import tempfile
import zipfile

EXPECTED_SHA = {
    'screens': '792ec92b83a7f003915a49621e1fce57d726d23bde55154c30b283466121c0f8',
    'video1': 'bdeaf001211597972660e6cc207620d6bf5c7944eca8d11c5c6812d32dd3c83b',
    'video2': '2b1545bbc2bf9dc632c61edb93f70606a187922828907b16281417ac9a301499',
}

def sha(path):
    with path.open('rb') as f:
        return hashlib.file_digest(f, 'sha256').hexdigest()

def main():
    p = argparse.ArgumentParser(description=__doc__)
    for name in ('screens', 'video1', 'video2', 'ffmpeg', 'output'):
        p.add_argument('--'+name, type=Path, required=True)
    a = p.parse_args()
    for name, expected in EXPECTED_SHA.items():
        if sha(getattr(a, name)) != expected:
            raise ValueError('Несовпадение SHA-256: ' + name)
    out = a.output.resolve()
    out.mkdir(parents=True, exist_ok=False)
    samples = []
    with tempfile.TemporaryDirectory(prefix='vision-video-') as temp:
        with zipfile.ZipFile(a.screens) as z:
            names = sorted(n for n in z.namelist() if n.startswith('screens/lesson_heroes_') and n.endswith('.jpg'))
            if len(names) != 4:
                raise ValueError('Ожидалось четыре снимка')
            for index, n in enumerate(names):
                filename = f'shot-{index+1:02}.jpg'
                (out/filename).write_bytes(z.read(n))
                samples.append({'image': filename, 'expected': 'HERO_CARD' if index == 0 else 'STATS_DIALOG'})
        # Времена размечены по фактическим кадрам; не читать как подтверждение переходов.
        videos = [
            (a.video1, 'videos/lesson_heroes_1796467326887_cb7cce24.mp4',
             [(1, 'CITY'), (3, 'HERO_LIST'), (5, 'HERO_CARD'), (9, 'STATS_DIALOG')]),
            (a.video2, 'videos/lesson_heroes_1796467354920_7e419cfc.mp4',
             [(1, 'GEAR_DIALOG'), (3, 'GEAR_STATS_DIALOG'), (13, 'HERO_CARD'), (15, 'STATS_DIALOG')]),
        ]
        for number, (archive, name, frames) in enumerate(videos, 1):
            with zipfile.ZipFile(archive) as z:
                video = Path(temp)/f'video-{number}.mp4'
                with z.open(name) as src, video.open('wb') as dest:
                    while chunk := src.read(1024*1024):
                        dest.write(chunk)
            for second, label in frames:
                filename = f'video-{number}-{second:02}.jpg'
                subprocess.run([str(a.ffmpeg.resolve()), '-v', 'error', '-ss', str(second), '-i', str(video),
                                '-frames:v', '1', str(out/filename)], check=True, stdin=subprocess.DEVNULL)
                samples.append({'image': filename, 'expected': label})
    (out/'manifest.json').write_text(json.dumps(samples, ensure_ascii=False, indent=2), encoding='utf-8')
    print('Подготовлено кадров:', len(samples), '; manifest:', out/'manifest.json')

if __name__ == '__main__':
    main()
