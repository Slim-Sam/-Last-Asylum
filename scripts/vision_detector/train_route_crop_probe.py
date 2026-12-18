#!/usr/bin/env python3
"""Train an offline, closed-set crop classifier on sparse positive labels.

RESEARCH ONLY: requires a human-provided box, cannot locate objects, has no
unknown/background class, and MUST NOT control the game or change profiles.
All frames are correlated; all scores are training diagnostics, not validation.
No player frames or crops are written to the model/report. The model weights are
still derived from player data and should be treated as private.
"""
import argparse
from collections import Counter, defaultdict
import hashlib
import json
from pathlib import Path
import random
import zipfile

import numpy as np
import PIL
import sklearn
from PIL import Image, ImageEnhance
from sklearn.neural_network import MLPClassifier

from audit_route_annotations import audit, verify_sources

SIZE = 32
SEED = 2701
AUGMENTATIONS = 12


def features(im, xyxy, rng=None):
    x1, y1, x2, y2 = xyxy
    w, h = im.size
    if rng is not None:
        # Small perturbations only; no invented labels, no arbitrary negatives.
        dx = (x2 - x1) * rng.uniform(-0.035, 0.035)
        dy = (y2 - y1) * rng.uniform(-0.035, 0.035)
        s = rng.uniform(0.97, 1.035)
        cx, cy = (x1+x2)/2+dx, (y1+y2)/2+dy
        hw, hh = (x2-x1)*s/2, (y2-y1)*s/2
        x1, y1, x2, y2 = max(0, cx-hw), max(0, cy-hh), min(1, cx+hw), min(1, cy+hh)
    box = (int(x1*w), int(y1*h), max(int(x1*w)+1, int(x2*w)), max(int(y1*h)+1, int(y2*h)))
    crop = im.crop(box).resize((SIZE, SIZE), Image.Resampling.BILINEAR)
    if rng is not None:
        crop = ImageEnhance.Brightness(crop).enhance(rng.uniform(0.9, 1.1))
        crop = ImageEnhance.Contrast(crop).enhance(rng.uniform(0.9, 1.1))
    return np.asarray(crop, dtype=np.float32).reshape(-1) / 255.0


def gather(data, phone_dir, archive, augmentations=AUGMENTATIONS):
    # Verifies every byte before using any data, no archive extraction to disk.
    audit(data)
    verify_sources(data, phone_dir, archive)
    rng = random.Random(SEED)
    train, labels, clean, clean_labels = [], [], [], []
    with zipfile.ZipFile(archive) as z:
        for row in data['samples']:
            if row['source'] == 'phone':
                blob = (phone_dir / row['image']).read_bytes()
            else:
                blob = z.read(row['image'])
            # Recheck on use, not only before opening sources.
            if hashlib.sha256(blob).hexdigest() != row['sha256']:
                raise ValueError('source changed during loading')
            from io import BytesIO
            with Image.open(BytesIO(blob)) as img:
                im = img.convert('RGB')
                for box in row['boxes']:
                    cls = box['class']
                    original = features(im, box['xyxy'])
                    clean.append(original)
                    clean_labels.append(cls)
                    train.append(original)
                    labels.append(cls)
                    for _ in range(augmentations):
                        train.append(features(im, box['xyxy'], rng))
                        labels.append(cls)
    return (np.asarray(train, dtype=np.float32), np.asarray(labels),
            np.asarray(clean, dtype=np.float32), np.asarray(clean_labels))


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--annotations', type=Path, default=Path(__file__).with_name('route_sparse_annotations.json'))
    p.add_argument('--phone-dir', type=Path, required=True)
    p.add_argument('--previous-archive', type=Path, required=True)
    p.add_argument('--weights', type=Path, required=True)
    p.add_argument('--report', type=Path, required=True)
    args = p.parse_args()
    if args.weights.suffix != '.npz' or args.report.suffix != '.json':
        p.error('weights must end in .npz and report in .json')
    if args.weights.exists() or args.report.exists() or args.weights.resolve() == args.report.resolve():
        p.error('output files must be new')
    data = json.loads(args.annotations.read_text(encoding='utf-8'))
    x, y, clean, clean_y = gather(data, args.phone_dir, args.previous_archive)
    if len(set(y)) < 2:
        raise ValueError('need more than one labelled class')
    model = MLPClassifier(hidden_layer_sizes=(64,), activation='relu', solver='adam',
                          batch_size=128, learning_rate_init=0.001, max_iter=180,
                          random_state=SEED, tol=0.0001, n_iter_no_change=15,
                          early_stopping=False)
    model.fit(x, y)
    # Training performance only, since originals AND their augmentations were in fit.
    pred = model.predict(clean)
    per_class = defaultdict(lambda: [0, 0])
    for actual, got in zip(clean_y, pred):
        per_class[str(actual)][1] += 1
        per_class[str(actual)][0] += int(actual == got)
    # No unknown class exists. Solid-color crops explicitly demonstrate the
    # unavoidable forced-label behavior, not a real-world false-positive rate.
    solids = []
    for value in (0, 64, 128, 192, 255):
        probs = model.predict_proba(np.full((1, SIZE*SIZE*3), value/255.0, dtype=np.float32))[0]
        i = int(np.argmax(probs))
        solids.append({'gray_value': value, 'forced_class': str(model.classes_[i]), 'score': round(float(probs[i]), 6)})
    arrays = {'format_version': np.asarray([1], dtype=np.int32),
              'classes': np.asarray(model.classes_), 'input_size': np.asarray([SIZE], dtype=np.int32)}
    for i, (weight, bias) in enumerate(zip(model.coefs_, model.intercepts_)):
        arrays['w'+str(i)] = weight.astype(np.float32)
        arrays['b'+str(i)] = bias.astype(np.float32)
    # Validate numeric weights using the same float32 arrays saved to disk.
    hidden = np.maximum(clean @ arrays['w0'] + arrays['b0'], 0)
    logits = hidden @ arrays['w1'] + arrays['b1']
    logits -= logits.max(axis=1, keepdims=True)
    softmax = np.exp(logits); softmax /= softmax.sum(axis=1, keepdims=True)
    parity_error = float(np.max(np.abs(softmax - model.predict_proba(clean))))
    if parity_error > 1e-5:
        raise ValueError('exported weights do not reproduce classifier probabilities')
    args.weights.parent.mkdir(parents=True, exist_ok=True)
    args.report.parent.mkdir(parents=True, exist_ok=True)
    # Exclusive create avoids overwriting existing research artifacts.
    with args.weights.open('xb') as f:
        np.savez_compressed(f, **arrays)
    with np.load(args.weights, allow_pickle=False) as saved:
        if set(saved.files) != set(arrays) or any(not np.array_equal(saved[key], value) for key, value in arrays.items()):
            raise ValueError('saved weights did not round-trip')
    report = {
        'warning': 'CLOSED SET, training data only. No localization, background or unknown class, no independent validation, never use for game actions.',
        'manifest_sha256': hashlib.sha256(args.annotations.read_bytes()).hexdigest(),
        'weight_sha256': hashlib.sha256(args.weights.read_bytes()).hexdigest(),
        'images': len(data['samples']), 'groups': sorted(set(row['group'] for row in data['samples'])),
        'classes': len(model.classes_), 'positive_boxes': len(clean_y), 'training_crops': len(y),
        'augmentations_per_box': AUGMENTATIONS, 'iterations': int(model.n_iter_), 'iteration_limit': model.max_iter,
        'iteration_limit_reached': bool(model.n_iter_ >= model.max_iter),
        'final_loss': float(model.loss_), 'export_max_probability_error': parity_error,
        'versions': {'numpy': np.__version__, 'pillow': PIL.__version__, 'sklearn': sklearn.__version__},
        'training_originals_correct': int(np.sum(pred == clean_y)), 'training_originals_total': len(clean_y),
        'training_per_class': dict(sorted(per_class.items())), 'forced_solid_color_labels': solids,
        'class_counts_original': dict(sorted(Counter(map(str, clean_y)).items())),
    }
    with args.report.open('x', encoding='utf-8') as f:
        json.dump(report, f, ensure_ascii=False, indent=2)
        f.write('\n')
    print(json.dumps({k: v for k, v in report.items() if k not in ('training_per_class', 'class_counts_original')}, ensure_ascii=False, indent=2))


if __name__ == '__main__':
    main()
