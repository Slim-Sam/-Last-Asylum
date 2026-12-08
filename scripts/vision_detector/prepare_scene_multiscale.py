#!/usr/bin/env python3
"""Collect original-resolution labelled records; split BEFORE any resizing.

Original historical evaluation is a reused validation guard, never advertised as
new untouched accuracy. Additional manifest splits/group labels are explicit.
All generated RGB/cache arrays go under --output, NOT the tracked data folders.
"""
import argparse
import base64
import subprocess
import hashlib
import io
import json
from pathlib import Path
import zipfile
import numpy as np
from PIL import Image
from train_scene_ui_cnn import build_datasets, SCENE_NAMES, FLAG_NAMES, BOX_NAMES


def collect(repo, model_zip, media, extra_manifest, output):
    output.mkdir(parents=True, exist_ok=True)
    (output / 'rgb').mkdir(exist_ok=True)
    records = []

    def add(rgb, scene, flags, boxes, tag, split, group, provenance, supervised=None):
        rgb = np.asarray(rgb, dtype=np.uint8)
        digest = hashlib.sha256(str(rgb.shape).encode() + rgb.tobytes()).hexdigest()
        path = 'rgb/' + digest + '.npy'
        if not (output / path).exists():
            np.save(output / path, rgb)
        records.append(dict(rgb=path, rgb_sha256=digest, shape=list(rgb.shape),
                            scene=scene, flags=flags, boxes=boxes, tag=tag, split=split,
                            group=group, provenance=provenance,
                            supervised_boxes=supervised))

    def sink(training, rgb, scene, flags, boxes, tag):
        # The historical date/session split is retained; augmentations are generated
        # online by the new trainer, not counted as new independent photographs.
        split = 'train' if training else 'validation'
        group = ('historical_train:' if training else 'historical_validation:') + tag.split('_')[0]
        add(rgb, scene, flags, boxes, tag, split, group,
            'historical train_scene_ui_cnn.build_datasets explicit annotations')

    build_datasets(repo, model_zip, media, record_sink=sink)
    historical = len(records)
    manifest = json.loads(extra_manifest.read_text())
    for row in manifest['samples']:
        assert row['scene'] in SCENE_NAMES and row['split'] in ('train', 'validation', 'test')
        if 'archive' in row:
            archive = repo / row['archive']
            if not archive.exists():
                archive = output / 'archives' / Path(row['archive']).name
                if not archive.exists():
                    blob = row.get('archive_blob', row.get('archive_git_blob'))
                    assert blob and len(blob) == 40, 'Missing source archive/blob: ' + row['archive']
                    response = json.loads(subprocess.check_output(['gh', 'api',
                        'repos/Slim-Sam/-Last-Asylum/git/blobs/' + blob]))
                    archive.parent.mkdir(parents=True, exist_ok=True)
                    archive.write_bytes(base64.b64decode(response['content']))
            with zipfile.ZipFile(archive) as source:
                raw = source.read(row['member'])
            provenance = row['archive'] + '::' + row['member']
        else:
            raw = (repo / row['image']).read_bytes()
            provenance = row['image']
        assert hashlib.sha256(raw).hexdigest() == row['sha256'], provenance
        image = Image.open(io.BytesIO(raw)).convert('RGB')
        add(np.asarray(image), row['scene'], row.get('flags', {}), row.get('boxes', []),
            row['tag'], row['split'], row['group'], provenance, row.get('supervised_boxes', []))

    # Exact duplicates and contradictory labels must not leak across splits.
    seen = {}; unique = []
    for row in records:
        previous = seen.get(row['rgb_sha256'])
        if previous:
            assert previous['scene'] == row['scene'], 'Contradictory scene annotations: ' + row['tag']
            assert previous['split'] == row['split'], 'Pixel leakage across splits: ' + row['tag']
            assert previous['flags'] == row['flags'], 'Contradictory flag annotations: ' + row['tag']
            continue
        seen[row['rgb_sha256']] = row; unique.append(row)
    groups = {split: {r['group'] for r in unique if r['split'] == split}
              for split in ('train', 'validation', 'test')}
    assert not (groups['train'] & groups['validation'] or groups['train'] & groups['test']
                or groups['validation'] & groups['test'])
    document = dict(format=1, scene_names=SCENE_NAMES, flag_names=FLAG_NAMES,
                    box_names=BOX_NAMES, records=unique, historical_records=historical,
                    duplicate_records_removed=len(records)-len(unique),
                    counts={s: sum(r['split'] == s for r in unique) for s in groups},
                    limitations=['Historical validation has been reused in previous releases.',
                                 'Exact RGB and group split checks do not prove semantic independence.',
                                 'New test sessions remain separate; same-hero training coverage is reported, not hidden.',
                                 'JPEG resizes are not native-bitmap or live acceptance evidence.'])
    (output / 'dataset.json').write_text(json.dumps(document, ensure_ascii=False, indent=2) + '\n')
    print(json.dumps({k: v for k, v in document.items() if k != 'records'}, ensure_ascii=False), flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo', type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument('--model-zip', type=Path, required=True)
    parser.add_argument('--media', type=Path, required=True)
    parser.add_argument('--manifest', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    a = parser.parse_args()
    collect(a.repo, a.model_zip, a.media, a.manifest, a.output)


if __name__ == '__main__':
    main()
