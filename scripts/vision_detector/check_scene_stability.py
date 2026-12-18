#!/usr/bin/env python3
"""Unlabelled archive check: prediction/acceptance stability, NOT scene accuracy."""
import argparse
import hashlib
import io
import json
from pathlib import Path
import zipfile
import numpy as np
from PIL import Image
from finetune_scene_sr import features, probabilities, prepare_input, unpack_fp16_model, SCENE_NAMES


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    for name in ['base', 'candidate', 'archive', 'report']:
        ap.add_argument('--'+name, type=Path, required=True)
    args = ap.parse_args()
    base = unpack_fp16_model(args.base.read_bytes(), b'LASCEN01')
    candidate = unpack_fp16_model(args.candidate.read_bytes(), b'LASCEN01')
    # Feature reuse is valid only when the entire convolution/embedding trunk is frozen.
    for i in range(10):
        assert np.array_equal(base[i], candidate[i]), 'Feature trunk differs'
    rows = []
    with zipfile.ZipFile(args.archive) as z:
        for name in z.namelist():
            if not name.lower().endswith(('.jpg', '.png')):
                continue
            raw = z.read(name)
            x = prepare_input(np.asarray(Image.open(io.BytesIO(raw)).convert('RGB')))
            f = features(x, base)[None]
            before = probabilities(f, base)[0]
            after = probabilities(f, candidate)[0]
            idx = int(before.argmax())
            drops = [t for t in [.55, .75] if before[idx] >= t and
                     (after.argmax() != idx or after[idx] < t)]
            rows.append(dict(member=name, sha256=hashlib.sha256(raw).hexdigest(),
                baseline=SCENE_NAMES[idx], candidate=SCENE_NAMES[int(after.argmax())],
                baseline_p=float(before[idx]), candidate_p=float(after[idx]), threshold_drops=drops))
    report = dict(note=__doc__, count=len(rows),
        base_sha256=hashlib.sha256(args.base.read_bytes()).hexdigest(),
        candidate_sha256=hashlib.sha256(args.candidate.read_bytes()).hexdigest(),
        archive_sha256=hashlib.sha256(args.archive.read_bytes()).hexdigest(),
        argmax_changes=sum(r['baseline'] != r['candidate'] for r in rows),
        threshold_drops=[r for r in rows if r['threshold_drops']], rows=rows)
    args.report.write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n')
    assert rows and not report['argmax_changes'] and not report['threshold_drops'], 'Stability regression'
    print(f"PASS: {len(rows)} unlabelled frames, no changed predictions or lost threshold acceptance")

if __name__ == '__main__':
    main()
