#!/usr/bin/env python3
import hashlib
import io
from pathlib import Path
import tempfile
import unittest
import zipfile

import numpy as np
from PIL import Image
from evaluate_route_crop_probe import split
from train_route_crop_probe import features, gather


def png(color):
    stream = io.BytesIO()
    Image.new('RGB', (40, 60), color).save(stream, format='PNG')
    return stream.getvalue()


class CropProbeTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name)
        self.phone = png((50, 130, 200))
        self.archived = png((210, 40, 80))
        (self.root / 'one.png').write_bytes(self.phone)
        self.archive = self.root / 'frames.zip'
        with zipfile.ZipFile(self.archive, 'w') as z:
            z.writestr('screens/two.png', self.archived)
        self.data = {'format': 'route-sparse-positives-v1', 'classes': ['armor', 'weapon'], 'samples': [
            {'source': 'phone', 'image': 'one.png', 'sha256': hashlib.sha256(self.phone).hexdigest(),
             'group': 'same-session', 'label_scope': 'sparse_positive_only',
             'boxes': [{'class': 'armor', 'xyxy': [0.1, 0.1, 0.7, 0.8]}]},
            {'source': 'previous_archive', 'image': 'screens/two.png', 'sha256': hashlib.sha256(self.archived).hexdigest(),
             'group': 'same-session', 'label_scope': 'sparse_positive_only',
             'boxes': [{'class': 'weapon', 'xyxy': [0.2, 0.2, 0.9, 0.9]}]},
        ]}

    def tearDown(self):
        self.tmp.cleanup()

    def test_crop_size_color_and_deterministic_augmentation(self):
        v = features(Image.new('RGB', (40, 60), (255, 0, 0)), [0, 0, 1, 1])
        self.assertEqual(v.shape, (32*32*3,))
        self.assertEqual(list(v[:3]), [1.0, 0.0, 0.0])
        a = gather(self.data, self.root, self.archive, augmentations=2)
        b = gather(self.data, self.root, self.archive, augmentations=2)
        self.assertEqual(a[0].shape, (6, 32*32*3))
        self.assertEqual(a[2].shape, (2, 32*32*3))
        np.testing.assert_array_equal(a[0], b[0])
        np.testing.assert_array_equal(a[1], b[1])

    def test_verify_hash_before_training(self):
        (self.root / 'one.png').write_bytes(png((1, 2, 3)))
        with self.assertRaises(ValueError):
            gather(self.data, self.root, self.archive)

    def test_whole_frame_split_and_coverage(self):
        train, holdout = split(self.data, ['screens/two.png'])
        self.assertEqual([x['image'] for x in train['samples']], ['one.png'])
        self.assertEqual([x['image'] for x in holdout['samples']], ['screens/two.png'])
        self.assertEqual(train['classes'], ['armor'])
        self.assertEqual(holdout['classes'], ['weapon'])
        # Shared group means this is NOT an independent evaluation.
        self.assertEqual(train['samples'][0]['group'], holdout['samples'][0]['group'])
        for bad in ([], ['missing.png'], ['one.png', 'one.png'], ['one.png', 'screens/two.png']):
            with self.assertRaises(ValueError):
                split(self.data, bad)


if __name__ == '__main__':
    unittest.main()
