#!/usr/bin/env python3
import hashlib
import json
from pathlib import Path
import tempfile
import unittest
from prepare_dataset import prepare, CLASSES


class ExportTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.images = self.root / 'images'
        self.images.mkdir()
        self.manifest = self.root / 'manifest.json'
        self.splits = self.root / 'splits.json'
        self.out = self.root / 'out'
        self.data = {'classes': list(CLASSES), 'samples': []}
        for i in range(2 * len(CLASSES)):
            name = f'{i}.jpg'
            content = f'test-image-{i}'.encode()
            (self.images / name).write_bytes(content)
            self.data['samples'].append({'image': name, 'sha256': hashlib.sha256(content).hexdigest(),
                'group': 'a' if i < len(CLASSES) else 'b', 'boxes': [{'class': CLASSES[i % len(CLASSES)], 'xyxy': [.1, .2, .3, .4]}]})
        self.save({'a': 'train', 'b': 'val'})

    def save(self, splits):
        self.manifest.write_text(json.dumps(self.data))
        self.splits.write_text(json.dumps(splits))

    def run_export(self):
        return prepare(self.manifest, self.images, self.splits, self.out)

    def test_export(self):
        counts = self.run_export()
        self.assertEqual(counts['train']['images'], len(CLASSES))
        self.assertEqual((self.out / 'labels/train/0.txt').read_text(), '0 0.200000 0.300000 0.200000 0.200000\n')
        self.assertTrue((self.out / 'images/val' / f'{len(CLASSES)}.jpg').exists())

    def test_single_group_rejected(self):
        self.save({'a': 'train', 'b': 'train'})
        with self.assertRaises(ValueError): self.run_export()
        self.assertFalse(self.out.exists())

    def test_corrupt_image_rejected(self):
        (self.images / '0.jpg').write_bytes(b'changed')
        with self.assertRaises(ValueError): self.run_export()
        self.assertFalse(self.out.exists())

    def test_invalid_box_rejected(self):
        self.data['samples'][0]['boxes'][0]['xyxy'] = [0, 0, 2, 1]
        self.save({'a': 'train', 'b': 'val'})
        with self.assertRaises(ValueError): self.run_export()
        self.assertFalse(self.out.exists())

    def test_missing_class_in_validation_rejected(self):
        self.data['samples'][-1]['boxes'] = []
        self.save({'a': 'train', 'b': 'val'})
        with self.assertRaises(ValueError): self.run_export()
        self.assertFalse(self.out.exists())

    def test_path_traversal_rejected(self):
        self.data['samples'][0]['image'] = '../0.jpg'
        self.save({'a': 'train', 'b': 'val'})
        with self.assertRaises(ValueError): self.run_export()
        self.assertFalse(self.out.exists())


if __name__ == '__main__':
    unittest.main()
