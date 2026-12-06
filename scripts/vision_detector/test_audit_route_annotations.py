#!/usr/bin/env python3
import copy
import hashlib
import json
from pathlib import Path
import tempfile
import unittest
import zipfile

import audit_route_annotations as a


def fixture():
    return {
        'format': 'route-sparse-positives-v1', 'classes': ['icon'],
        'samples': [{'source': 'phone', 'image': 'test.jpg', 'sha256': hashlib.sha256(b'phone').hexdigest(),
                     'group': 'one', 'label_scope': 'sparse_positive_only',
                     'boxes': [{'class': 'icon', 'xyxy': [0.0, 0.1, 0.2, 0.3]}]}],
    }


class TestRouteAnnotations(unittest.TestCase):
    def test_actual_manifest(self):
        data = json.loads(Path(__file__).with_name('route_sparse_annotations.json').read_text())
        counts, groups = a.audit(data)
        self.assertGreaterEqual(len(counts), 40)
        self.assertTrue(all(len(g) == 1 for g in groups.values()))

    def test_invalid_boxes_and_classes(self):
        for bad in ([0, 0, 0, 1], [-0.1, 0, 1, 1], [0, 0, float('nan'), 1], [0, 0, True, 1]):
            data = fixture()
            data['samples'][0]['boxes'][0]['xyxy'] = bad
            with self.assertRaises(ValueError):
                a.audit(data)
        data = fixture()
        data['samples'][0]['boxes'][0]['class'] = 'other'
        with self.assertRaises(ValueError):
            a.audit(data)

    def test_sparse_does_not_mean_negative(self):
        data = fixture()
        data['samples'][0]['boxes'] = []
        with self.assertRaises(ValueError):
            a.audit(data)
        data = fixture()
        data['samples'][0]['label_scope'] = 'complete'
        with self.assertRaises(ValueError):
            a.audit(data)

    def test_duplicate_and_traversal(self):
        data = fixture()
        data['samples'].append(copy.deepcopy(data['samples'][0]))
        with self.assertRaises(ValueError):
            a.audit(data)
        for name in ['../test.jpg', '/test.jpg', 'a/../test.jpg', 'a\\test.jpg']:
            data = fixture()
            data['samples'][0]['image'] = name
            with self.assertRaises(ValueError):
                a.audit(data)

    def test_hash_and_duplicate_zip_entry(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / 'test.jpg').write_bytes(b'phone')
            zpath = root / 'source.zip'
            with zipfile.ZipFile(zpath, 'w') as z:
                z.writestr('screens/test.jpg', b'archive')
            data = fixture()
            row = copy.deepcopy(data['samples'][0])
            row.update(source='previous_archive', image='screens/test.jpg', sha256=hashlib.sha256(b'archive').hexdigest())
            data['samples'].append(row)
            a.audit(data)
            a.verify_sources(data, root, zpath)
            (root / 'test.jpg').write_bytes(b'changed')
            with self.assertRaises(ValueError):
                a.verify_sources(data, root, zpath)
            (root / 'test.jpg').write_bytes(b'phone')
            with zipfile.ZipFile(zpath, 'a') as z:
                z.writestr('screens/test.jpg', b'archive')
            with self.assertRaises(ValueError):
                a.verify_sources(data, root, zpath)


if __name__ == '__main__':
    unittest.main()
