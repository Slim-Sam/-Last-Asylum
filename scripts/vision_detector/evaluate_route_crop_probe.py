#!/usr/bin/env python3
"""Re-train excluding whole frames for a CORRELATED development diagnostic.

The split still shares account/session/layout and is NOT independent validation.
This is a crop classifier diagnostic, not object detection or action safety.
"""
import argparse
from collections import defaultdict
import json
from pathlib import Path

import numpy as np
from sklearn.neural_network import MLPClassifier
from audit_route_annotations import audit, verify_sources
from train_route_crop_probe import AUGMENTATIONS, SEED, gather


def split(data, names):
    audit(data)
    if len(names) != len(set(names)) or not names:
        raise ValueError('distinct holdout images required')
    available = {row['image'] for row in data['samples']}
    if not set(names) < available:
        raise ValueError('holdout images must exist and leave training images')
    def subset(rows):
        return {'format': data['format'],
                'classes': sorted({box['class'] for row in rows for box in row['boxes']}),
                'samples': rows}
    return (subset([r for r in data['samples'] if r['image'] not in names]),
            subset([r for r in data['samples'] if r['image'] in names]))


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--annotations', type=Path, default=Path(__file__).with_name('route_sparse_annotations.json'))
    p.add_argument('--phone-dir', type=Path, required=True)
    p.add_argument('--previous-archive', type=Path, required=True)
    p.add_argument('--holdout', action='append', required=True, help='exact image name in manifest; repeat')
    p.add_argument('--report', type=Path, required=True)
    a = p.parse_args()
    if a.report.suffix != '.json' or a.report.exists():
        p.error('report must be a new .json file')
    data = json.loads(a.annotations.read_text(encoding='utf-8'))
    train, held = split(data, a.holdout)
    # Verify full manifest, including withheld images, first.
    verify_sources(data, a.phone_dir, a.previous_archive)
    x, y, _, _ = gather(train, a.phone_dir, a.previous_archive)
    _, _, test_x, test_y = gather(held, a.phone_dir, a.previous_archive, augmentations=0)
    model = MLPClassifier(hidden_layer_sizes=(64,), activation='relu', solver='adam',
                          batch_size=128, learning_rate_init=0.001, max_iter=180,
                          random_state=SEED, tol=0.0001, n_iter_no_change=15,
                          early_stopping=False)
    model.fit(x, y)
    pred = model.predict(test_x)
    known = set(model.classes_)
    summary = defaultdict(lambda: {'correct': 0, 'total': 0, 'in_training': False, 'wrong_predictions': {}})
    for actual, got in zip(test_y, pred):
        actual, got = str(actual), str(got)
        entry = summary[actual]
        entry['total'] += 1
        entry['correct'] += int(actual == got)
        entry['in_training'] = actual in known
        if actual != got:
            entry['wrong_predictions'][got] = entry['wrong_predictions'].get(got, 0) + 1
    eligible = [i for i, label in enumerate(test_y) if label in known]
    common_groups = sorted(set(r['group'] for r in train['samples']) & set(r['group'] for r in held['samples']))
    result = {
        'warning': 'CORRELATED development holdout; NOT independent validation. Ground-truth crops supplied; no localization or background/unknown handling.',
        'train_images': len(train['samples']), 'holdout_images': len(held['samples']),
        'overlapping_groups': common_groups, 'holdout_names': a.holdout,
        'train_classes': len(known), 'augmented_crops_per_original': AUGMENTATIONS,
        'holdout_boxes': len(test_y), 'holdout_known_class_boxes': len(eligible),
        'holdout_known_class_correct': sum(int(pred[i] == test_y[i]) for i in eligible),
        'holdout_classes_missing_from_train': sorted(set(map(str, test_y)) - set(map(str, model.classes_))),
        'per_class': dict(sorted(summary.items())), 'iterations': int(model.n_iter_),
        'final_loss': float(model.loss_),
    }
    a.report.parent.mkdir(parents=True, exist_ok=True)
    with a.report.open('x', encoding='utf-8') as f:
        json.dump(result, f, ensure_ascii=False, indent=2)
        f.write('\n')
    print(json.dumps(result, ensure_ascii=False, indent=2))


if __name__ == '__main__':
    main()
