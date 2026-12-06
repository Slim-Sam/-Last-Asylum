#!/usr/bin/env python3
"""Extract the archived screenshots and phone photos for a READ-ONLY icon probe."""
import argparse
import hashlib
import json
from pathlib import Path
import shutil
import zipfile

ARCHIVE_SHA = '3bcc62665851a9c90ab066e7fb845823a258d17479e96c73169fa267a329fb96'
PHONE = {
    'Screenshot_2026-12-05-17-46-23-541_com.phs.global.jpg': 'f96510939315baf54ebb392083b44ddd037e8b6d2d47702799010d75227c8b75',
    'Screenshot_2026-12-05-17-46-32-567_com.phs.global.jpg': 'a4a40edb0910d831cdb827f0b422e3c38e038fe5b87eb1fd5f6252d00bb001be',
    'Screenshot_2026-12-05-17-46-40-062_com.phs.global.jpg': '3df5015335820653c4a8332cbadf1806310f3fcf1d14bd1dd2a21b31ccea9133',
}


def sha(path):
    with path.open('rb') as f:
        return hashlib.file_digest(f, 'sha256').hexdigest()


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--archive', type=Path, required=True)
    p.add_argument('--phone-dir', type=Path, required=True)
    p.add_argument('--output', type=Path, required=True)
    a = p.parse_args()
    if sha(a.archive) != ARCHIVE_SHA:
        raise ValueError('Unexpected archive SHA-256')
    for name, expected in PHONE.items():
        if sha(a.phone_dir / name) != expected:
            raise ValueError('Unexpected phone screenshot SHA-256: ' + name)
    with zipfile.ZipFile(a.archive) as z:
        infos = [i for i in z.infolist() if i.filename.startswith('screens/') and i.filename.endswith('.jpg')]
        if len(infos) != 9 or any(i.file_size > 2_000_000 for i in infos):
            raise ValueError('Unexpected archived screenshot set')
        a.output.mkdir(parents=True, exist_ok=False)
        entries = []
        for info in sorted(infos, key=lambda x: x.filename):
            name = 'archive-' + Path(info.filename).name
            output = a.output / name
            output.write_bytes(z.read(info))
            # The other eight images are equipment, other tabs or city; all
            # were visually reviewed. A blurred icon behind a modal is inactive.
            is_card = info.filename == 'screens/step_1796464468367_2.jpg'
            boxes = [{'class': 'stats_button', 'xyxy': [.897, .062, .977, .101]}] if is_card else []
            entries.append({'image': name, 'sha256': sha(output), 'group': 'archive-1654', 'boxes': boxes})
    for index, (name, _) in enumerate(PHONE.items()):
        dest = a.output / f'phone-{index+1:02}.jpg'
        shutil.copyfile(a.phone_dir / name, dest)
        boxes = [{'class': 'stats_button', 'xyxy': [.897, .062, .977, .101]}] if index == 0 else []
        entries.append({'image': dest.name, 'sha256': sha(dest), 'group': 'phone-1746', 'boxes': boxes})
    (a.output / 'manifest.json').write_text(json.dumps({'classes': ['stats_button'], 'samples': entries}, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print(f'Prepared {len(entries)} holdout images in {a.output}')


if __name__ == '__main__':
    main()
