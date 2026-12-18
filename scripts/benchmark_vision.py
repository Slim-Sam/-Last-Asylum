#!/usr/bin/env python3
"""Проверка визуальной модели на размеченных кадрах, без управления игрой.

Пример:
python3 scripts/benchmark_vision.py --cli /path/to/llama-mtmd-cli \
  --model /path/to/model.gguf --mmproj /path/to/mmproj.gguf \
  --manifest /path/to/manifest.json

Формат manifest: [{"image":"card.jpg", "expected":"HERO_CARD"}, ...].
Пути к изображениям относительны файлу manifest. Все веса должны быть
уже скачаны: этот скрипт сам сеть не использует. Доверяйте только проверенному
локальному исполняемому файлу и весам. Вывод — JSON на stdout. Ни снимки,
ни профиль, ни настройки игры не изменяются.
"""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import sys
import time

LABELS = ('CITY', 'HERO_LIST', 'HERO_CARD', 'STATS_DIALOG',
          'GEAR_DIALOG', 'GEAR_STATS_DIALOG', 'UNKNOWN')
PROMPT = (
    'Classify the visible game screen into exactly one category. '
    'CITY: city view; HERO_LIST: grid of hero portraits; HERO_CARD: one hero with equipment; '
    'STATS_DIALOG: hero statistics popup over a blurred hero; '
    'GEAR_DIALOG: equipment upgrade popup; '
    'GEAR_STATS_DIALOG: small equipment parameters popup over equipment screen. '
    'If uncertain choose UNKNOWN. Reply with only the category name.'
)

def digest(path):
    sha = hashlib.sha256()
    with path.open('rb') as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b''):
            sha.update(chunk)
    return sha.hexdigest()

def classify(text):
    # Отказ на пояснения, несколько ответов или другой формат; не угадать.
    text = text.strip().upper()
    return (text, True) if text in LABELS else ('UNKNOWN', False)

def benchmark(cli, model, mmproj, manifest, timeout, threads):
    data = json.loads(manifest.read_text(encoding='utf-8'))
    if not isinstance(data, list) or not data or len(data) > 500:
        raise ValueError('Ожидается непустой список до 500 кадров')
    samples = []
    for entry in data:
        if not isinstance(entry, dict) or entry.get('expected') not in LABELS or not isinstance(entry.get('image'), str):
            raise ValueError('Некорректная разметка')
        image = (manifest.parent / entry['image']).resolve()
        if not image.is_file():
            raise ValueError('Файл кадра не найден: ' + str(image))
        samples.append((image, entry['expected']))
    results = []
    for image, expected in samples:
        args = [str(cli), '-m', str(model), '--mmproj', str(mmproj), '--image', str(image),
                '-p', PROMPT, '-n', '24', '--temp', '0', '--seed', '1',
                '-t', str(threads), '-c', '2048', '-ngl', '0', '--no-mmproj-offload',
                '--log-verbosity', '0']
        started = time.monotonic()
        try:
            run = subprocess.run(args, stdin=subprocess.DEVNULL, capture_output=True, text=True,
                                 encoding='utf-8', errors='replace', timeout=timeout, check=False)
            if run.returncode == 0:
                result, valid = classify(run.stdout)
                error = None if valid else 'invalid_response'
            else:
                result, error = 'UNKNOWN', 'engine_exit_' + str(run.returncode)
        except subprocess.TimeoutExpired:
            result, error = 'UNKNOWN', 'timeout'
        elapsed = round(time.monotonic()-started, 2)
        results.append({'image': image.name, 'expected': expected, 'actual': result,
                        'match': expected == result and error is None,
                        'seconds': elapsed, 'error': error})
        print(f'{len(results)}/{len(samples)}: {image.name}: {result} ({elapsed} с)', file=sys.stderr)
    return {'engine': str(cli), 'model_sha256': digest(model), 'mmproj_sha256': digest(mmproj),
            'samples': len(results), 'correct': sum(r['match'] for r in results),
            'unknown': sum(r['actual'] == 'UNKNOWN' for r in results), 'results': results,
            'note': 'Тест без действий в игре; время включает загрузку модели для каждого кадра.'}

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('cli', 'model', 'mmproj', 'manifest'):
        parser.add_argument('--' + arg, type=Path, required=True)
    parser.add_argument('--timeout', type=int, default=120)
    parser.add_argument('--threads', type=int, default=4)
    a = parser.parse_args()
    if not 1 <= a.timeout <= 1800 or not 1 <= a.threads <= 64:
        parser.error('Недопустимый timeout или число потоков')
    paths = [a.cli.resolve(), a.model.resolve(), a.mmproj.resolve(), a.manifest.resolve()]
    if not all(p.is_file() for p in paths):
        parser.error('Исполняемый файл, модель, проектор и manifest должны существовать')
    try:
        report = benchmark(*paths, a.timeout, a.threads)
    except (OSError, ValueError, json.JSONDecodeError) as exc:
        print(f'Ошибка: {exc}', file=sys.stderr)
        return 2
    print(json.dumps(report, ensure_ascii=False, indent=2))
    return 0 if report['correct'] == report['samples'] else 1

if __name__ == '__main__':
    sys.exit(main())
