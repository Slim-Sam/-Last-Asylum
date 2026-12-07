#!/usr/bin/env python3
"""Reproduce the small, fail-closed CITY/WORLD destination-icon references.

No training and no game actions. Reads verified video fixtures; --check compares
embedded Java values, --write updates only that constant. See fixture README.
"""
import argparse
from pathlib import Path
import re
import numpy as np
from PIL import Image

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / 'asylum_helper_apk/src/ru/doublejoy/asylumhelper/SceneUiCnn.java'


def reference_values():
    arrays = []
    for name in ('world', 'territory'):
        im = np.asarray(Image.open(ROOT / f'scripts/fixtures/return_to_world/{name}.png').convert('RGB'))
        h, w = im.shape[:2]
        values = []
        for y in range(12):
            for x in range(12):
                xx = int((.82 + (x+.5)/12*.15)*w)
                yy = int(h + (-.215 + (y+.5)/12*.13)*w)
                values.extend(np.rint(im[yy-1:yy+2, xx-1:xx+2].mean((0, 1))).astype(int).tolist())
        arrays.append(values)
    return arrays


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument('--write', action='store_true')
    ap.add_argument('--check', action='store_true')
    args = ap.parse_args()
    text = JAVA.read_text()
    pattern = r'(private static final int\[\]\[\] DESTINATION_ICON_RGB = \{\n)(.*?)(\n    \};)'
    match = re.search(pattern, text, re.S)
    if not match:
        raise SystemExit('Missing Java reference constant')
    expected = reference_values()
    if args.write:
        body = ',\n'.join('        {' + ','.join(map(str, row)) + '}' for row in expected)
        JAVA.write_text(text[:match.start(2)] + body + text[match.end(2):])
    else:
        actual = [[int(v) for v in row.split(',')] for row in re.findall(r'\{([^{}]+)\}', match[2])]
        if actual != expected:
            raise SystemExit('Reference mismatch; regenerate explicitly with --write')
    print('PASS: two 12x12 RGB destination references reproduce exactly')


if __name__ == '__main__':
    main()
