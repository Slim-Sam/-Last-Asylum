#!/usr/bin/env python3
"""Prepare extra small-scale hero frames and later screenshots for an offline probe.

The source archives/images are player data and are never put in the repository.
Outputs must be new directories. Labels are approximate; no game interaction.
"""
import argparse
import hashlib
import json
from pathlib import Path
import shutil
import zipfile

PREVIOUS_SHA = '35d1b1138d9eba7e6f96e44d93cf1b926354e98dc12135b94209d7ef5dd2e53c'
TRAIN_ITEMS = [
    'screens/step_1796378689327_1.jpg',
    'screens/step_1796378694777_2.jpg',
    'screens/step_1796378715472_3.jpg',
    'screens/step_1796378735506_4.jpg',
    'screens/step_1796378747296_5.jpg',
    'screens/step_1796378751467_6.jpg',
    'screens/step_1796378755792_7.jpg',
]
EVAL_ITEMS = {
    'Screenshot_2026-12-05-19-33-05-942_com.phs.global.jpg': '5dcf8da37bd486a31572362f06aed4e52d8d6ade79a3a57e3967dcdd9f215e90',
    'Screenshot_2026-12-05-19-33-21-101_com.phs.global.jpg': '3096d0a3b93a4077d1589aafdbd780fb509b82c714015dcfa6599bd2ec3f1d62',
    'Screenshot_2026-12-05-19-33-24-703_com.phs.global.jpg': '634945d492b930861c206c742d55455fb481cbf723e2a274a1656a16ee293f0e',
    'Screenshot_2026-12-05-19-33-28-256_com.phs.global.jpg': '3bb3c93bddb436ade095a65ec2e26a18c5ff29b09ff3f443800f3b2ee1ad272b',
    'Screenshot_2026-12-05-19-10-41-706_com.phs.global.jpg': '7e3af15d40381158d4cf70fbe8abde4a928248dfef9a4ef6c966ba4969695d8a',
}
# These four frames contain a visible chart icon, but tooltips are open; finding
# the icon is NOT evidence that tapping it is allowed or that the card is clear.


def sha(path):
    with path.open('rb') as f:
        return hashlib.file_digest(f, 'sha256').hexdigest()


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--previous', type=Path, required=True)
    p.add_argument('--seed-manifest', type=Path, required=True)
    p.add_argument('--seed-images', type=Path, required=True)
    p.add_argument('--phone-dir', type=Path, required=True)
    p.add_argument('--train-output', type=Path, required=True)
    p.add_argument('--eval-output', type=Path, required=True)
    a = p.parse_args()
    train_out, eval_out = a.train_output.resolve(), a.eval_output.resolve()
    if train_out == eval_out or train_out in eval_out.parents or eval_out in train_out.parents:
        raise ValueError('Training and evaluation output must be separate directories')
    if a.train_output.exists() or a.eval_output.exists():
        raise FileExistsError('Outputs must not already exist')
    if sha(a.previous) != PREVIOUS_SHA:
        raise ValueError('Incorrect previous archive')
    seed = json.loads(a.seed_manifest.read_text(encoding='utf-8'))
    for row in seed['samples']:
        name = row['image']
        if Path(name).name != name or name.startswith('previous-step-') or sha(a.seed_images / name) != row['sha256']:
            raise ValueError('Unexpected seed image')
    for name, expected in EVAL_ITEMS.items():
        if sha(a.phone_dir / name) != expected:
            raise ValueError('Unexpected phone screenshot')
    with zipfile.ZipFile(a.previous) as archive:
        for name in TRAIN_ITEMS:
            if archive.getinfo(name).file_size > 2_000_000:
                raise ValueError('Frame too large')
        a.train_output.mkdir(parents=True)
        a.eval_output.mkdir(parents=True)
        train = []
        for row in seed['samples']:
            shutil.copyfile(a.seed_images / row['image'], a.train_output / row['image'])
            train.append(row)
        for i, name in enumerate(TRAIN_ITEMS):
            dest = a.train_output / f'previous-step-{i+1:02}.jpg'
            dest.write_bytes(archive.read(name))
            boxes = [] if i == 0 else [{'class':'stats_button', 'xyxy':[.897,.010,.978,.055]}]
            train.append({'image':dest.name,'sha256':sha(dest),'group':'previous-session','boxes':boxes})
    evaluate = []
    for i, name in enumerate(EVAL_ITEMS):
        dest = a.eval_output / f'phone-later-{i+1:02}.jpg'
        shutil.copyfile(a.phone_dir / name, dest)
        boxes = [{'class':'stats_button','xyxy':[.897,.062,.977,.101]}] if i < 4 else []
        evaluate.append({'image':dest.name,'sha256':sha(dest),'group':'later-phone','boxes':boxes})
    for directory, rows in ((a.train_output, train), (a.eval_output, evaluate)):
        (directory/'manifest.json').write_text(json.dumps({'samples':rows}, ensure_ascii=False, indent=2)+'\n', encoding='utf-8')
    print(f'Prepared {len(train)} training and {len(evaluate)} evaluation frames')


if __name__ == '__main__':
    main()
