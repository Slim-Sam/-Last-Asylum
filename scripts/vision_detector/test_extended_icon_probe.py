#!/usr/bin/env python3
import hashlib
import json
from pathlib import Path
import sys
import tempfile
import unittest
import zipfile
from unittest.mock import patch
import prepare_extended_icon_probe as prep


class PrepareTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.seed = self.root / 'seed'; self.seed.mkdir()
        self.phone = self.root / 'phone'; self.phone.mkdir()
        self.seed_file = self.seed / 'seed.jpg'; self.seed_file.write_bytes(b'seed')
        self.phone_file = self.phone / 'phone.jpg'; self.phone_file.write_bytes(b'phone')
        self.manifest = self.root / 'manifest.json'
        self.manifest.write_text(json.dumps({'samples':[{'image':'seed.jpg','sha256':prep.sha(self.seed_file),'group':'seed','boxes':[]}]}))
        self.archive = self.root / 'old.zip'
        with zipfile.ZipFile(self.archive, 'w') as z:
            z.writestr('screens/city.jpg', b'city')
            z.writestr('screens/card.jpg', b'card')
        self.train = self.root / 'train'; self.eval = self.root / 'eval'
        self.patches = [patch.object(prep,'PREVIOUS_SHA',prep.sha(self.archive)),
                        patch.object(prep,'TRAIN_ITEMS',['screens/city.jpg','screens/card.jpg']),
                        patch.object(prep,'EVAL_ITEMS',{'phone.jpg':prep.sha(self.phone_file)})]
        for p in self.patches: p.start(); self.addCleanup(p.stop)

    def run_main(self):
        args = ['prepare', '--previous', str(self.archive), '--seed-manifest', str(self.manifest),
                '--seed-images', str(self.seed), '--phone-dir', str(self.phone),
                '--train-output', str(self.train), '--eval-output', str(self.eval)]
        with patch.object(sys, 'argv', args): prep.main()

    def test_prepare_groups_and_labels(self):
        self.run_main()
        train = json.loads((self.train/'manifest.json').read_text())['samples']
        val = json.loads((self.eval/'manifest.json').read_text())['samples']
        self.assertEqual(len(train), 3)
        self.assertEqual(train[1]['boxes'], [])
        self.assertEqual(train[2]['boxes'][0]['class'], 'stats_button')
        self.assertNotEqual(train[2]['group'], val[0]['group'])
        self.assertEqual(prep.sha(self.eval/val[0]['image']), prep.sha(self.phone_file))

    def test_existing_outputs_are_not_overwritten(self):
        self.train.mkdir(); (self.train/'important').write_text('keep')
        with self.assertRaises(FileExistsError): self.run_main()
        self.assertEqual((self.train/'important').read_text(), 'keep')
        self.assertFalse(self.eval.exists())

    def test_modified_phone_aborts_before_creating_output(self):
        self.phone_file.write_bytes(b'modified')
        with self.assertRaises(ValueError): self.run_main()
        self.assertFalse(self.train.exists()); self.assertFalse(self.eval.exists())

    def test_nested_outputs_rejected(self):
        self.eval = self.train/'nested'
        with self.assertRaises(ValueError): self.run_main()
        self.assertFalse(self.train.exists())

    def test_seed_path_traversal_rejected(self):
        data = json.loads(self.manifest.read_text())
        data['samples'][0]['image'] = '../seed.jpg'
        self.manifest.write_text(json.dumps(data))
        with self.assertRaises(ValueError): self.run_main()
        self.assertFalse(self.train.exists())


if __name__ == '__main__':
    unittest.main()
