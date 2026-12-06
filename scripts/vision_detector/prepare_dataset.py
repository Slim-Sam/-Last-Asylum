#!/usr/bin/env python3
"""Validate reviewed boxes and export local images/labels in YOLO format.

This is training-data preparation only: it never interacts with the app or game.
Input JSON schema and limitations: see README.md. No network access is used.
"""
import argparse
import hashlib
import json
import math
import shutil
from collections import Counter
from pathlib import Path

CLASSES = ('stats_button', 'hero_stats_dialog', 'city_heroes_button', 'heroes_all_tab_active', 'heroes_all_tab_inactive')


def digest(path):
    with path.open('rb') as f:
        return hashlib.file_digest(f, 'sha256').hexdigest()


def prepare(manifest, images, splits, output):
    data = json.loads(manifest.read_text(encoding='utf-8'))
    groups = json.loads(splits.read_text(encoding='utf-8'))
    if data.get('classes') != list(CLASSES) or not isinstance(data.get('samples'), list):
        raise ValueError('Invalid classes or samples')
    if not isinstance(groups, dict) or set(groups.values()) != {'train', 'val'}:
        raise ValueError('Need separate train and val groups')
    used_names, used_hashes, used_groups = set(), set(), set()
    checked = []
    counts = {'train': Counter(), 'val': Counter()}
    for sample in data['samples']:
        name, group = sample['image'], sample['group']
        if not isinstance(name, str) or Path(name).name != name or not name.lower().endswith('.jpg'):
            raise ValueError('Invalid image name')
        if name in used_names or group not in groups:
            raise ValueError('Duplicate image or missing group')
        file = images / name
        h = digest(file)
        if h != sample['sha256'] or h in used_hashes:
            raise ValueError('Image hash mismatch or duplicate image')
        used_names.add(name); used_hashes.add(h); used_groups.add(group)
        split = groups[group]
        labels = []
        for box in sample['boxes']:
            category = box['class']
            coords = box['xyxy']
            if category not in CLASSES or not isinstance(coords, list) or len(coords) != 4:
                raise ValueError('Invalid box class or coordinates')
            if not all(isinstance(v, (float, int)) and not isinstance(v, bool) and math.isfinite(v) for v in coords):
                raise ValueError('Coordinates must be finite numbers')
            x0, y0, x1, y1 = coords
            if not (0 <= x0 < x1 <= 1 and 0 <= y0 < y1 <= 1):
                raise ValueError('Coordinates outside image')
            labels.append(f'{CLASSES.index(category)} {(x0+x1)/2:.6f} {(y0+y1)/2:.6f} {x1-x0:.6f} {y1-y0:.6f}')
            counts[split][category] += 1
        counts[split]['images'] += 1
        checked.append((file, split, labels))
    if set(groups) != used_groups:
        raise ValueError('Unused group in split mapping')
    if any(not counts[s]['images'] for s in ('train', 'val')):
        raise ValueError('Each split must have images')
    # A class absent from validation cannot be evaluated. Do not silently export it.
    if any(not counts[s][c] for s in ('train', 'val') for c in CLASSES):
        raise ValueError('Every class must occur in both splits')
    output.mkdir(parents=True, exist_ok=False)
    for split in ('train', 'val'):
        (output / 'images' / split).mkdir(parents=True)
        (output / 'labels' / split).mkdir(parents=True)
    for file, split, labels in checked:
        shutil.copyfile(file, output / 'images' / split / file.name)
        (output / 'labels' / split / (file.stem + '.txt')).write_text('\n'.join(labels) + ('\n' if labels else ''), encoding='utf-8')
    # YOLOX uses COCO annotations; this export is the common YOLO text format,
    # and requires a conversion before YOLOX training.
    (output / 'dataset.yaml').write_text('path: ' + json.dumps(str(output.resolve())) + '\ntrain: images/train\nval: images/val\nnames:\n' + ''.join(f'  {i}: {name}\n' for i, name in enumerate(CLASSES)), encoding='utf-8')
    return counts


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--manifest', type=Path, required=True)
    p.add_argument('--images', type=Path, required=True)
    p.add_argument('--splits', type=Path, required=True)
    p.add_argument('--output', type=Path, required=True)
    a = p.parse_args()
    counts = prepare(a.manifest, a.images, a.splits, a.output)
    print(json.dumps(counts, ensure_ascii=False, indent=2))


if __name__ == '__main__':
    main()
