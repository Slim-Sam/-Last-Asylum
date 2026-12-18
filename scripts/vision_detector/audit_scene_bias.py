#!/usr/bin/env python3
"""Offline hypothetical scene-bias audit. Never trains, exports or modifies a model.

Input: review JSON with scene_names and bias_probe.rows (probabilities, label,
group, path). Recovery rows are calibration examples, not an independent holdout.
Uses the real .55/.75 acceptance gates; no runtime threshold or scene rewrite.
Reproduce: python3 scripts/vision_detector/audit_scene_bias.py <review.json>
"""
import argparse
import json
from pathlib import Path
import numpy as np
from scene_acceptance import acceptance_regressions


def audit(document):
    names = document['scene_names']
    spec = document['bias_probe']
    rows = spec['rows']
    before = np.asarray([row['probabilities'] for row in rows], dtype=np.float64)
    assert before.shape == (len(rows), len(names))
    assert np.isfinite(before).all() and (before >= 0).all()
    assert np.allclose(before.sum(1), 1, atol=1e-5)
    labels = np.asarray([names.index(row['label']) for row in rows])
    recovery = np.asarray([row['group'] == spec['recovery_group'] for row in rows])
    assert recovery.any() and (~recovery).any()
    guard_ids = np.flatnonzero(~recovery)
    skill = names.index('HERO_CARD_SKILL')
    candidates = []
    for i in range(61):
        delta = i / 10.
        after = before.copy()
        after[:, skill] *= np.exp(delta)
        after /= after.sum(1, keepdims=True)
        failures = acceptance_regressions(before[~recovery], after[~recovery], labels[~recovery])
        details = []
        for threshold, categories in failures.items():
            for category, indices in categories.items():
                for guard_index in indices:
                    index = guard_ids[guard_index]
                    details.append(dict(threshold=float(threshold), kind=category,
                        path=rows[index]['path'], expected=rows[index]['label'],
                        before_scene=names[int(before[index].argmax())],
                        after_scene=names[int(after[index].argmax())],
                        before_expected_p=float(before[index, labels[index]]),
                        after_expected_p=float(after[index, labels[index]])))
        candidates.append(dict(bias=delta, recovery_min=float(after[recovery, skill].min()),
                               guard_failures=details))
    safe = [c for c in candidates if c['recovery_min'] >= .75 and not c['guard_failures']]
    return dict(kind='hypothetical float64 output bias only; no FP16 export or trained model',
                rows=len(rows), recovery_rows=int(recovery.sum()), guard_rows=len(guard_ids),
                bias_range=[0, 6], step=.1, thresholds=[.55, .75], safe_candidate_exists=bool(safe),
                first_guard_failure=next((c for c in candidates if c['guard_failures']), None),
                first_recovery=next((c for c in candidates if c['recovery_min'] >= .75), None))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('review', type=Path)
    args = parser.parse_args()
    print(json.dumps(audit(json.loads(args.review.read_text())), ensure_ascii=False, indent=2))


if __name__ == '__main__':
    main()
