#!/usr/bin/env python3
"""Export known, experimental icon MLP as fixed-format numeric Android asset.

No pickle, model execution, screenshots, or credentials are included. The asset
is NOT suitable for automatic game actions.
"""
import argparse
import hashlib
from pathlib import Path
import struct
import numpy as np

EXPECTED_INPUT_SHA = '4f735b7d5d6918d2bb9d871f9ee222baf173b5a3ecf7483702ccfea858a7f324'
MAGIC = b'LAICON01'
SHAPES = {'w0': (768,32), 'b0': (32,), 'w1': (32,1), 'b1': (1,)}


def export(source, output):
    if hashlib.sha256(source.read_bytes()).hexdigest() != EXPECTED_INPUT_SHA:
        raise ValueError('Unexpected research model SHA-256')
    with np.load(source, allow_pickle=False) as data:
        if sorted(data.files) != sorted([*SHAPES,'classes','image_size']): raise ValueError('Unexpected arrays')
        if data['classes'].tolist() != [0,1] or data['image_size'].tolist() != [16]: raise ValueError('Unexpected classes or image size')
        payload = bytearray(MAGIC)
        for name, shape in SHAPES.items():
            array = data[name]
            if array.shape != shape or array.dtype != np.float32 or not np.isfinite(array).all():
                raise ValueError('Invalid '+name)
            payload.extend(array.astype('<f4', copy=False).tobytes(order='C'))
    if output.exists(): raise FileExistsError(output)
    output.parent.mkdir(parents=True, exist_ok=True)
    with output.open('xb') as f: f.write(payload)
    return hashlib.sha256(payload).hexdigest()


def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('--weights',type=Path,required=True); p.add_argument('--output',type=Path,required=True)
    a=p.parse_args(); print('Exported asset SHA-256:',export(a.weights,a.output))

if __name__ == '__main__': main()
