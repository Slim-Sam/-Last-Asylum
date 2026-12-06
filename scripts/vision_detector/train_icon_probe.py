#!/usr/bin/env python3
"""Experimental neural icon detector, offline; no game/device interaction.

Trains a patch MLP on the given labelled screenshots and evaluates sliding-window
results on a separate labelled set. Never use for taps or profile changes.
"""
import argparse
import hashlib
import json
from pathlib import Path
import random

import numpy as np
from PIL import Image, ImageEnhance
from sklearn.neural_network import MLPClassifier
from sklearn.exceptions import ConvergenceWarning
import warnings

SIZE = 16
SEED = 7326
THRESHOLD = .99  # Chosen before observing holdout results; not a safety guarantee.


def sha(path):
    with path.open('rb') as f:
        return hashlib.file_digest(f, 'sha256').hexdigest()


def load(manifest, root):
    result = []
    for row in json.loads(manifest.read_text(encoding='utf-8'))['samples']:
        name = row['image']
        if Path(name).name != name:
            raise ValueError('Invalid image name')
        path = root / name
        if sha(path) != row['sha256']:
            raise ValueError('Image SHA mismatch: ' + name)
        with Image.open(path) as im:
            im = im.convert('RGB')
        boxes = []
        for b in row['boxes']:
            if b['class'] != 'stats_button':
                continue
            x0, y0, x1, y1 = b['xyxy']
            if not (0 <= x0 < x1 <= 1 and 0 <= y0 < y1 <= 1):
                raise ValueError('Invalid box')
            boxes.append((x0*im.width, y0*im.height, x1*im.width, y1*im.height))
        if len(boxes) > 1:
            raise ValueError('Expected at most one active icon per screenshot')
        result.append((name, row['sha256'], row['group'], im, boxes))
    return result


def crop(im, box):
    return np.asarray(im.crop(tuple(round(v) for v in box)).resize((SIZE, SIZE), Image.Resampling.BILINEAR), dtype=np.float32).reshape(-1) / 255.


def intersection(a, b):
    return max(0, min(a[2], b[2])-max(a[0], b[0])) * max(0, min(a[3], b[3])-max(a[1], b[1]))


def iou(a, b):
    inter = intersection(a, b)
    return inter / ((a[2]-a[0])*(a[3]-a[1]) + (b[2]-b[0])*(b[3]-b[1])-inter) if inter else 0


def training_data(samples):
    rng = random.Random(SEED)
    xs, ys = [], []
    for _, _, _, im, boxes in samples:
        for x0, y0, x1, y1 in boxes:
            for _ in range(180):
                w = x1-x0; h = y1-y0
                side = max(w, h) * rng.uniform(.90, 1.20)
                cx = (x0+x1)/2 + rng.uniform(-.10, .10)*w
                cy = (y0+y1)/2 + rng.uniform(-.10, .10)*h
                patch = im.crop((round(cx-side/2), round(cy-side/2), round(cx+side/2), round(cy+side/2)))
                patch = ImageEnhance.Brightness(patch).enhance(rng.uniform(.85, 1.15))
                xs.append(np.asarray(patch.resize((SIZE, SIZE), Image.Resampling.BILINEAR), dtype=np.float32).reshape(-1) / 255.)
                ys.append(1)
        for _ in range(250):
            side = im.width * rng.uniform(.055, .105)
            # Bias toward top because this exploratory scanner only searches top 25%.
            x = rng.uniform(0, im.width-side)
            y = rng.uniform(0, im.height*.25-side)
            box = (x, y, x+side, y+side)
            if any(intersection(box, b) > 0 for b in boxes):
                continue
            xs.append(crop(im, box)); ys.append(0)
    if len(set(ys)) != 2:
        raise ValueError('Need both positive and negative training crops')
    return np.asarray(xs), np.asarray(ys)


def scan(model, im, threshold=THRESHOLD):
    candidates, features = [], []
    for fraction in (.055, .07, .085, .10, .115):
        side = max(4, round(im.width*fraction)); stride = max(2, round(side*.28))
        ymax = min(im.height-side, round(im.height*.25)-side)
        for y in range(0, ymax+1, stride):
            for x in range(0, im.width-side+1, stride):
                box = (x, y, x+side, y+side)
                candidates.append(box); features.append(crop(im, box))
    probs = model.predict_proba(np.asarray(features))[:, 1]
    order = np.argsort(-probs)
    found = []
    for i in order:
        score = float(probs[i])
        if score < threshold:
            break
        box = candidates[i]
        if all(iou(box, other[0]) < .3 for other in found):
            found.append((box, score))
    return found


def mine_hard_negatives(model, samples, threshold):
    # Only the training group is used for mining. Held-out screenshots are never
    # added here. Do not treat an overlap with a true icon as a negative.
    patches = []
    for _, _, _, im, boxes in samples:
        for box, _ in scan(model, im, threshold=threshold):
            if all(intersection(box, expected) == 0 for expected in boxes):
                patches.append(crop(im, box))
    return patches


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--train-manifest', type=Path, required=True)
    p.add_argument('--train-images', type=Path, required=True)
    p.add_argument('--eval-manifest', type=Path, required=True)
    p.add_argument('--eval-images', type=Path, required=True)
    p.add_argument('--report', type=Path, required=True)
    p.add_argument('--mine-threshold', type=float, default=.99)
    p.add_argument('--weights', type=Path, help='Research-only NPZ; never enables app actions')
    a = p.parse_args()
    if a.report.exists():
        raise FileExistsError(a.report)
    if a.weights is not None and a.weights.exists():
        raise FileExistsError(a.weights)
    if not 0 < a.mine_threshold <= 1:
        raise ValueError('Invalid hard-negative threshold')
    train = load(a.train_manifest, a.train_images)
    test = load(a.eval_manifest, a.eval_images)
    if {s[1] for s in train} & {s[1] for s in test} or {s[2] for s in train} & {s[2] for s in test}:
        raise ValueError('Training and holdout images or groups overlap')
    X, y = training_data(train)
    model = MLPClassifier(hidden_layer_sizes=(32,), random_state=SEED, max_iter=180, batch_size=128,
                          learning_rate_init=.001, early_stopping=False)
    with warnings.catch_warnings(record=True) as ws:
        warnings.simplefilter('always', ConvergenceWarning)
        model.fit(X, y)
    mined = []
    for _ in range(2):
        hard = mine_hard_negatives(model, train, a.mine_threshold)
        mined.append(len(hard))
        if not hard:
            break
        X = np.concatenate((X, np.asarray(hard)), axis=0)
        y = np.concatenate((y, np.zeros(len(hard), dtype=y.dtype)))
        with warnings.catch_warnings(record=True) as extra_warnings:
            warnings.simplefilter('always', ConvergenceWarning)
            model.fit(X, y)
            ws.extend(extra_warnings)
    if a.weights is not None:
        # Numeric arrays only; no pickle or code-bearing serialized estimator.
        # The NPZ itself is not an Android asset or a model safe for actions.
        # A separate, fixed-hash exporter exists for observation-only research.
        with a.weights.open('xb') as out:
            np.savez_compressed(out, w0=model.coefs_[0], b0=model.intercepts_[0],
                                w1=model.coefs_[1], b1=model.intercepts_[1],
                                classes=model.classes_, image_size=np.asarray([SIZE]))
    result = {'warning': 'Experimental research only. No permission for taps. Small, related test data.',
              'threshold': THRESHOLD, 'mine_threshold': a.mine_threshold, 'train_images': len(train), 'train_crops': len(y),
              'train_positive_crops': int(sum(y)), 'hard_negatives_per_round': mined, 'convergence_warning': any(issubclass(w.category, ConvergenceWarning) for w in ws),
              'iterations': int(model.n_iter_), 'images': [], 'totals': {}}
    totals = {'tp_images': 0, 'fn_images': 0, 'false_detections': 0, 'negative_images': 0, 'negative_images_with_fp': 0}
    for name, _, group, im, boxes in test:
        found = scan(model, im)
        matches = [(b, score) for b, score in found if boxes and iou(b, boxes[0]) >= .3]
        tp = bool(matches)
        # At most one detection can match one ground truth object.
        false_count = len(found) - (1 if tp else 0)
        totals['false_detections'] += false_count
        if boxes:
            totals['tp_images' if tp else 'fn_images'] += 1
        else:
            totals['negative_images'] += 1
            totals['negative_images_with_fp'] += bool(found)
        result['images'].append({'image': name, 'group': group, 'expected_icon': bool(boxes),
                                 'matched': tp, 'detections': len(found), 'false_detections': false_count,
                                 'best_score': round(found[0][1], 5) if found else None,
                                 'boxes': [{'xyxy': [round(v, 2) for v in b], 'score': round(score, 5),
                                            'iou': round(iou(b, boxes[0]), 4) if boxes else None}
                                           for b, score in found]})
    result['totals'] = totals
    if a.report.exists():
        raise FileExistsError(a.report)
    with a.report.open('x', encoding='utf-8') as report:
        report.write(json.dumps(result, ensure_ascii=False, indent=2) + '\n')
    print(json.dumps(result, ensure_ascii=False, indent=2))


if __name__ == '__main__':
    main()
