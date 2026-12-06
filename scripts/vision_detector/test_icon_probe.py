#!/usr/bin/env python3
import hashlib
import json
import tempfile
import unittest
from pathlib import Path

from PIL import Image
import train_icon_probe as probe


class ProbeTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.image = self.root / 'frame.jpg'
        Image.new('RGB', (120, 260), 'navy').save(self.image)
        self.manifest = self.root / 'manifest.json'
        self.data = {'samples': [{'image': 'frame.jpg', 'sha256': hashlib.sha256(self.image.read_bytes()).hexdigest(),
                     'group': 'example', 'boxes': [{'class':'stats_button', 'xyxy':[.8,.05,.9,.1]}]}]}
        self.save()

    def save(self):
        self.manifest.write_text(json.dumps(self.data), encoding='utf-8')

    def test_load_coordinates(self):
        rows = probe.load(self.manifest, self.root)
        self.assertEqual(rows[0][-1][0], (96.0, 13.0, 108.0, 26.0))

    def test_reject_changed_image(self):
        self.image.write_bytes(b'changed')
        with self.assertRaisesRegex(ValueError, 'SHA'): probe.load(self.manifest, self.root)

    def test_reject_out_of_bounds(self):
        self.data['samples'][0]['boxes'][0]['xyxy'] = [.8, .05, 1.1, .1]
        self.save()
        with self.assertRaisesRegex(ValueError, 'Invalid box'): probe.load(self.manifest, self.root)

    def test_reject_image_path(self):
        self.data['samples'][0]['image'] = '../frame.jpg'
        self.save()
        with self.assertRaisesRegex(ValueError, 'Invalid image name'): probe.load(self.manifest, self.root)

    def test_iou_and_non_overlap(self):
        self.assertEqual(probe.iou((0, 0, 2, 2), (0, 0, 2, 2)), 1)
        self.assertEqual(probe.intersection((0, 0, 2, 2), (2, 0, 3, 2)), 0)
        self.assertAlmostEqual(probe.iou((0, 0, 2, 2), (1, 0, 3, 2)), 1/3)

    def test_training_requires_positive_and_negative(self):
        rows = probe.load(self.manifest, self.root)
        without_boxes = [row[:-1] + ([],) for row in rows]
        with self.assertRaisesRegex(ValueError, 'both positive and negative'): probe.training_data(without_boxes)


if __name__ == '__main__':
    unittest.main()
