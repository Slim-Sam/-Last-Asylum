"""Runtime-threshold regression checks, including unchanged-argmax confidence drops."""
import numpy as np


def acceptance_regressions(before, after, labels, thresholds=(.55, .75)):
    labels = np.asarray(labels)
    result = {}
    for threshold in thresholds:
        was_ok = (before.argmax(1) == labels) & (before.max(1) >= threshold)
        now_ok = (after.argmax(1) == labels) & (after.max(1) >= threshold)
        was_wrong = (before.argmax(1) != labels) & (before.max(1) >= threshold)
        now_wrong = (after.argmax(1) != labels) & (after.max(1) >= threshold)
        result[str(threshold)] = {
            'lost_correct': np.flatnonzero(was_ok & ~now_ok).tolist(),
            'new_wrong': np.flatnonzero(now_wrong & ~was_wrong).tolist(),
        }
    return result


def has_regression(result):
    return any(rows['lost_correct'] or rows['new_wrong'] for rows in result.values())
