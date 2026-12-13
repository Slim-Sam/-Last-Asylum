#!/usr/bin/env python3
"""Verify SR correction against the historical model; never performs training."""
import hashlib
import io
import json
from pathlib import Path
import subprocess
import unittest
import zipfile
import numpy as np
from PIL import Image
from finetune_scene_sr import features, probabilities, prepare_input, unpack_fp16_model

ROOT = Path(__file__).resolve().parents[2]

class SrCorrectionTest(unittest.TestCase):
    def test_frozen_outputs_and_verified_archive_frames(self):
        old = subprocess.check_output(['git','show','5db4cb5:asylum_helper_apk/assets/scene_ui_cnn.bin'],cwd=ROOT)
        # Keep historical scene-only tensor checks on their recorded release.
        raw = subprocess.check_output(['git','show','0b3b5a2:asylum_helper_apk/assets/scene_ui_cnn.bin'],cwd=ROOT)
        # System-overlay model as published before finding 39 (which re-trained tensors 8-11, see test_live63_kafa.py).
        live = unpack_fp16_model(subprocess.check_output(['git','show','e711057:asylum_helper_apk/assets/scene_ui_cnn.bin'],cwd=ROOT),b'LASCEN01')
        shipped = unpack_fp16_model((ROOT/'asylum_helper_apk/assets/scene_ui_cnn.bin').read_bytes(),b'LASCEN01')
        from finetune_system_overlay import frozen_except_system
        frozen_except_system(unpack_fp16_model(raw,b'LASCEN01'),live)
        t = unpack_fp16_model(old,b'LASCEN01');q=unpack_fp16_model(raw,b'LASCEN01')
        report=json.loads((Path(__file__).parent/'research/scene_ui_cnn_awaken_report.json').read_text())
        self.assertEqual(hashlib.sha256(raw).hexdigest(),report['sha256'])
        for i in list(range(10))+[12,13]:np.testing.assert_array_equal(t[i],q[i])
        columns=[i for i in range(19) if i not in (6,7)]
        np.testing.assert_array_equal(t[10].reshape(80,19)[:,columns],q[10].reshape(80,19)[:,columns])
        np.testing.assert_array_equal(t[11][[i for i in columns if i != 8]],q[11][[i for i in columns if i != 8]])
        # New calibration changes only AWAKEN bias relative to the published 35 model.
        previous = subprocess.check_output(['git','show','03d6ba9:asylum_helper_apk/assets/scene_ui_cnn.bin'],cwd=ROOT)
        prev = unpack_fp16_model(previous,b'LASCEN01')
        for i in range(len(prev)):
            if i != 11: np.testing.assert_array_equal(prev[i],q[i])
        frozen = [i for i in range(19) if i != 8]
        np.testing.assert_array_equal(prev[11][frozen],q[11][frozen])
        self.assertAlmostEqual(float(q[11][8]-prev[11][8]),report['actual_fp16_delta'],places=6)
        manifest=json.loads((Path(__file__).parent/'research/scene_sr_manifest.json').read_text())
        for r in manifest:
            archive=ROOT/r['archive']
            if not archive.exists():
                # Latest reports are stored as a remote Git blob, not duplicated in branch.
                self.assertIn('archive_git_blob',r)
                continue
            with zipfile.ZipFile(archive) as z:data=z.read(r['member'])
            self.assertEqual(hashlib.sha256(data).hexdigest(),r['sha256'])
            expected=5 if r['scene'].endswith('LOCKED') else 6
            for m in (q,shipped):  # the shipped model keeps these verified frames too
                f=features(prepare_input(np.asarray(Image.open(io.BytesIO(data)).convert('RGB'))),m)[None]
                p=probabilities(f,m)[0]
                self.assertEqual(p.argmax(),expected,r['group']);self.assertGreaterEqual(p[expected],.75,r['group'])
        # Historical regression checks, reused across releases (not a fresh final test).
        with zipfile.ZipFile(ROOT/'helper_data/scans/screens_20261204_171016_ac3d53a4.zip') as z:
            for member in ['screens/heroes_sweep_stars_unknown_1796378895539_78194b09.jpg','screens/heroes_sweep_stars_unknown_1796378881718_5ce9deee.jpg']:
                for m in (q,shipped):
                    f=features(prepare_input(np.asarray(Image.open(io.BytesIO(z.read(member))).convert('RGB'))),m)[None]
                    p=probabilities(f,m)[0];self.assertEqual(p.argmax(),6);self.assertGreaterEqual(p[6],.75)

if __name__=='__main__':unittest.main()
