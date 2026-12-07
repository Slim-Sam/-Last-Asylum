#!/usr/bin/env python3
"""Bounded AWAKEN output-bias calibration, not a routing/threshold override.

Only one FP16 bias may change. Existing scene boundaries and acceptance at BOTH
runtime thresholds (.55 and .75) are checked on the full replay/evaluation set.
The supplied recovery frames participate in candidate selection: they are NOT
an independent test. Other-hero fixtures and previous STARS/SKILL recoveries are
regression guards, not a new estimate of unseen-device accuracy.
"""
import argparse
import hashlib
import io
import json
from pathlib import Path
import zipfile
import numpy as np
from PIL import Image, ImageEnhance
from finetune_scene_sr import features, probabilities, prepare_input, SCENE_NAMES
from cnn_ops import unpack_fp16_model, pack_fp16_model
from train_scene_ui_cnn import build_datasets
from scene_acceptance import acceptance_regressions, has_regression

ROOT = Path(__file__).resolve().parents[2]
INDEX = SCENE_NAMES.index('HERO_CARD_AWAKEN')
BASE_SHA = '16dab8dd865b4ae73ffb01e6e2e9f2049ec62e106901ccda2e70aed32026fce8'


def acceptance_failures(before, after, labels):
    failures = []
    if np.any(before.argmax(1) != after.argmax(1)):
        failures.append('scene argmax changed on regression guards')
    threshold_failures = acceptance_regressions(before, after, labels)
    if has_regression(threshold_failures):
        failures.append('runtime acceptance regression: ' + str(threshold_failures))
    return failures


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument('--base', type=Path, required=True)
    ap.add_argument('--model-zip', type=Path, required=True)
    ap.add_argument('--work-dir', type=Path, required=True)
    ap.add_argument('--output', type=Path, required=True)
    ap.add_argument('--report', type=Path, required=True)
    args = ap.parse_args()
    assert hashlib.sha256(args.base.read_bytes()).hexdigest() == BASE_SHA
    base = unpack_fp16_model(args.base.read_bytes(), b'LASCEN01')
    train, evaluation = build_datasets(ROOT, args.model_zip, args.work_dir)
    assert (len(train), len(evaluation)) == (931, 23), "Missing video replay; see reproduction notes"
    records = train + evaluation
    fs = [features(r[0], base) for r in records]
    ys = [r[1] for r in records]
    tags = [r[6] for r in records]
    counts = {'original_replay': len(train), 'original_evaluation': len(evaluation)}
    # Previous recoveries must remain correct above the actual .75 action gate.
    prev = json.loads((ROOT/'scripts/vision_detector/research/scene_ui_cnn_tabs_report.json').read_text())['manifest']
    sources = []
    for row in prev:
        archive = ROOT/row['archive']
        if not archive.exists():
            archive = args.work_dir/Path(row['archive']).name
        with zipfile.ZipFile(archive) as z:
            raw = z.read(row['member'])
        assert hashlib.sha256(raw).hexdigest() == row['sha256']
        sources.append((Image.open(io.BytesIO(raw)).convert('RGB'), row['scene'], row['group'], False))
    manifest = json.loads((ROOT/'scripts/fixtures/hero_tabs_35/manifest.json').read_text())
    for row in manifest['samples']:
        path = ROOT/row['image']
        assert hashlib.sha256(path.read_bytes()).hexdigest() == row['sha256']
        # Only Arthur awakening failures select calibration. Rest are guard frames.
        recovery = row['group'] == 'Arthur' and row['scene'] == 'HERO_CARD_AWAKEN'
        sources.append((Image.open(path).convert('RGB'), row['scene'], path.name, recovery))
    for path in sorted((ROOT/'scripts/fixtures/hero_skills').glob('awaken_*.png')):
        sources.append((Image.open(path).convert('RGB'), 'HERO_CARD_AWAKEN', path.name, False))
    guard_start = len(fs)
    recovery_indices = []
    for image, label, tag, recovery in sources:
        for width in [360, 720]:
            resized = image.resize((width, round(image.height*width/image.width)), Image.Resampling.BILINEAR)
            for brightness in [.9, 1., 1.1]:
                arr = np.asarray(ImageEnhance.Brightness(resized).enhance(brightness))
                fs.append(features(prepare_input(arr), base))
                ys.append(SCENE_NAMES.index(label))
                tags.append(f'{tag}:width{width}:brightness{brightness}')
                if recovery:
                    recovery_indices.append(len(fs)-1)
    fs = np.stack(fs); ys = np.array(ys)
    before = probabilities(fs, base)
    # Minimum bounded bias in a fixed .1 grid that restores .90 recovery margin.
    # Never keep searching after a guard failure, and never export on a failed gate.
    chosen = None
    for delta in np.arange(0., 2.01, .1):
        candidate = [t.copy() for t in base]
        candidate[11][INDEX] += float(delta)
        raw, sha = pack_fp16_model(b'LASCEN01', candidate)
        candidate = unpack_fp16_model(raw, b'LASCEN01')
        after = probabilities(fs, candidate)
        failures = acceptance_failures(before, after, ys)
        if failures:
            raise AssertionError(f'Guard failed at bias {delta}: {failures}')
        if after[recovery_indices, INDEX].min() >= .90:
            chosen = (float(delta), raw, sha, candidate, after)
            break
    assert chosen is not None, 'No safe bounded calibration; do not publish'
    delta, raw, sha, candidate, after = chosen
    assert np.all(after[guard_start:, :].argmax(1) == ys[guard_start:])
    assert np.all(after[np.arange(guard_start, len(ys)), ys[guard_start:]] >= .75)
    for i in range(len(base)):
        if i != 11:
            assert np.array_equal(base[i], candidate[i]), f'Tensor {i} changed'
    other = [i for i in range(len(base[11])) if i != INDEX]
    assert np.array_equal(base[11][other], candidate[11][other])
    report = dict(base_sha256=BASE_SHA, sha256=sha, delta=delta,
        actual_fp16_delta=float(candidate[11][INDEX]-base[11][INDEX]),
        changed='only scene output bias[8] AWAKEN; all other tensors/biases bitwise frozen',
        selection='smallest .1 grid delta within [0,2] with Arthur recovery p>=.90; guards never relaxed',
        thresholds_unchanged=[.55,.75], counts=counts, total_variants=len(ys),
        limitations='Arthur recovery selects calibration, not independent holdout; synthetic brightness/720 resizing not new phone evidence. Existing evaluation reused as regression guard. Full device sweep required.',
        argmax_changes=int((before.argmax(1)!=after.argmax(1)).sum()),
        acceptance_failures=acceptance_failures(before,after,ys),
        recovery_min=float(after[recovery_indices, INDEX].min()),
        regression_rows=[dict(tag=tags[i], expected=SCENE_NAMES[int(ys[i])],
            baseline=SCENE_NAMES[int(before[i].argmax())], candidate=SCENE_NAMES[int(after[i].argmax())],
            baseline_p=float(before[i,ys[i]]), candidate_p=float(after[i,ys[i]])) for i in range(len(ys))])
    args.report.write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n')
    args.output.write_bytes(raw)
    print(json.dumps({k:report[k] for k in report if k!='regression_rows'},ensure_ascii=False),flush=True)

if __name__ == '__main__':
    main()
