#!/usr/bin/env python3
"""Audit sparse route labels. This is NOT a detector or a YOLO exporter.

Unlabelled objects in these partially annotated images are unknown, not
negative examples. Group counts are a data sufficiency warning, not a score.
"""
import argparse
from collections import Counter, defaultdict
import hashlib
import json
import math
from pathlib import Path, PurePosixPath
import re
import zipfile


def safe_name(name, nested=False):
    if not isinstance(name, str) or not name or '\\' in name:
        raise ValueError('invalid image name')
    parts = PurePosixPath(name).parts
    if name.startswith('/') or any(x in ('.', '..') for x in name.split('/')):
        raise ValueError('unsafe image name')
    if not nested and len(parts) != 1:
        raise ValueError('phone image must be a basename')
    return name


def audit(data):
    if not isinstance(data, dict) or data.get('format') != 'route-sparse-positives-v1':
        raise ValueError('unsupported annotation format')
    classes = data.get('classes')
    if not isinstance(classes, list) or not classes or len(classes) != len(set(classes)) or any(not isinstance(c, str) or not re.fullmatch(r'[a-z][a-z0-9_]*', c) for c in classes):
        raise ValueError('invalid classes')
    samples = data.get('samples')
    if not isinstance(samples, list) or not samples:
        raise ValueError('samples required')
    counts = Counter()
    groups = defaultdict(set)
    seen = set()
    for row in samples:
        if not isinstance(row, dict) or row.get('source') not in ('phone', 'previous_archive'):
            raise ValueError('unknown source')
        name = safe_name(row.get('image'), row['source'] == 'previous_archive')
        if row.get('label_scope') != 'sparse_positive_only':
            raise ValueError('labels must remain sparse positives')
        if not isinstance(row.get('group'), str) or not row['group'].strip():
            raise ValueError('missing correlation group')
        digest = row.get('sha256')
        if not isinstance(digest, str) or not re.fullmatch(r'[0-9a-f]{64}', digest):
            raise ValueError('invalid digest')
        if digest in seen:
            raise ValueError('duplicate image digest')
        seen.add(digest)
        boxes = row.get('boxes')
        if not isinstance(boxes, list) or not boxes:
            raise ValueError('positive boxes required, empty is not a negative')
        unique = set()
        for box in boxes:
            if not isinstance(box, dict) or box.get('class') not in classes:
                raise ValueError('unknown class')
            xy = box.get('xyxy')
            if not isinstance(xy, list) or len(xy) != 4 or any(isinstance(x, bool) or not isinstance(x, (int, float)) or not math.isfinite(x) for x in xy):
                raise ValueError('invalid box numbers')
            x1, y1, x2, y2 = xy
            if not (0 <= x1 < x2 <= 1 and 0 <= y1 < y2 <= 1):
                raise ValueError('box outside image or empty')
            key = (box['class'], tuple(xy))
            if key in unique:
                raise ValueError('duplicate box')
            unique.add(key)
            counts[box['class']] += 1
            groups[box['class']].add(row['group'])
    if set(counts) != set(classes):
        raise ValueError('unused class')
    return counts, groups


def verify_sources(data, phone_dir, previous_archive):
    # Hash actual source bytes, without extracting the zip or writing player data.
    with zipfile.ZipFile(previous_archive) as z:
        for row in data['samples']:
            name = safe_name(row['image'], row['source'] == 'previous_archive')
            if row['source'] == 'phone':
                root = phone_dir.resolve()
                path = (root / name).resolve()
                if path.parent != root:
                    raise ValueError('phone path escapes source directory')
                blob = path.read_bytes()
            else:
                # Reject ambiguous duplicate archive entries.
                matches = [i for i in z.infolist() if i.filename == name]
                if len(matches) != 1 or matches[0].file_size > 30_000_000:
                    raise ValueError('missing, ambiguous or oversized archive image')
                blob = z.read(matches[0])
            if hashlib.sha256(blob).hexdigest() != row['sha256']:
                raise ValueError('source image digest mismatch: ' + name)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--annotations', type=Path, default=Path(__file__).with_name('route_sparse_annotations.json'))
    p.add_argument('--phone-dir', type=Path)
    p.add_argument('--previous-archive', type=Path)
    args = p.parse_args()
    if bool(args.phone_dir) != bool(args.previous_archive):
        p.error('both --phone-dir and --previous-archive are required for source verification')
    data = json.loads(args.annotations.read_text(encoding='utf-8'))
    counts, groups = audit(data)
    if args.phone_dir:
        verify_sources(data, args.phone_dir, args.previous_archive)
    print(f"{len(data['samples'])} images; {sum(counts.values())} positive boxes; {len(counts)} classes")
    print('Source hashes: ' + ('verified' if args.phone_dir else 'NOT verified'))
    print('All labels sparse; absent labels are UNKNOWN, not negatives.')
    for cls in sorted(counts):
        print(f'{cls}: {counts[cls]} boxes, {len(groups[cls])} correlation group(s)')
    print('Not a readiness or accuracy result; data alone cannot authorize actions.')


if __name__ == '__main__':
    main()
