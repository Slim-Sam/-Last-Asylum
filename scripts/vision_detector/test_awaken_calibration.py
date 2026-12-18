#!/usr/bin/env python3
"""35->36 recovery and the gate that must reject confidence-only regressions."""
import hashlib
import json
from pathlib import Path
import subprocess
import unittest
import numpy as np
from PIL import Image, ImageEnhance
from finetune_scene_sr import features, probabilities, prepare_input, unpack_fp16_model, SCENE_NAMES
from scene_acceptance import acceptance_regressions, has_regression

ROOT = Path(__file__).resolve().parents[2]


class AwakenCalibrationTest(unittest.TestCase):
    def test_thresholds_not_just_argmax_or_accuracy(self):
        for threshold in [.55, .75]:
            before = np.array([[threshold+.01, 1-threshold-.01]])
            after = np.array([[threshold-.01, 1-threshold+.01]])
            # Both are still the SAME class. Old top-1 regression checks pass.
            self.assertEqual(before.argmax(), after.argmax())
            self.assertTrue(has_regression(acceptance_regressions(before,after,[0])))
            self.assertTrue(has_regression(acceptance_regressions(after,before,[1])))
        before = np.array([[.80, .20]])
        self.assertFalse(has_regression(acceptance_regressions(before,before,[0])))
        # Improvement correcting an incorrect scene is not a regression.
        self.assertFalse(has_regression(acceptance_regressions(before,before[:,::-1],[1])))

    def test_saved_frames_and_stress_preserve_all_tabs(self):
        raw=(ROOT/'asylum_helper_apk/assets/scene_ui_cnn.bin').read_bytes()
        q=unpack_fp16_model(raw,b'LASCEN01')
        prev=unpack_fp16_model(subprocess.check_output(['git','show',
            '03d6ba9:asylum_helper_apk/assets/scene_ui_cnn.bin'],cwd=ROOT),b'LASCEN01')
        manifest=json.loads((ROOT/'scripts/fixtures/hero_tabs_35/manifest.json').read_text())
        recovered=0
        for row in manifest['samples']:
            path=ROOT/row['image']
            self.assertEqual(hashlib.sha256(path.read_bytes()).hexdigest(),row['sha256'])
            image=Image.open(path).convert('RGB')
            idx=SCENE_NAMES.index(row['scene'])
            is_recovery=row['group']=='Arthur' and row['scene']=='HERO_CARD_AWAKEN'
            for width in [360,720]:
                im=image.resize((width,round(image.height*width/image.width)),Image.Resampling.BILINEAR)
                for brightness in [.9,1.,1.1]:
                    f=features(prepare_input(np.asarray(ImageEnhance.Brightness(im).enhance(brightness))),q)[None]
                    p=probabilities(f,q)[0]
                    self.assertEqual(int(p.argmax()),idx,row['image'])
                    self.assertGreaterEqual(float(p[idx]),.90 if is_recovery else .75,row['image'])
            if is_recovery:
                f=features(prepare_input(np.asarray(image)),q)[None]
                self.assertLess(float(probabilities(f,prev)[0,idx]),.75)
                recovered+=1
        self.assertEqual(recovered,3,'Must reproduce all three old failures')
        report=json.loads((ROOT/'scripts/vision_detector/research/scene_ui_cnn_awaken_report.json').read_text())
        # This historical report describes published53, before the system-only repair.
        baseline=subprocess.check_output(['git','show','0b3b5a2:asylum_helper_apk/assets/scene_ui_cnn.bin'],cwd=ROOT)
        self.assertEqual(hashlib.sha256(baseline).hexdigest(),report['sha256'])
        from finetune_system_overlay import frozen_except_system
        # Lineage of the system-overlay model as published before finding 39 (tensors 8-11 re-trained since;
        # see scripts/test_live63_kafa.py). The tab frames above are checked on the shipped model.
        frozen_except_system(unpack_fp16_model(baseline,b'LASCEN01'),unpack_fp16_model(subprocess.check_output(['git','show',
            'e711057:asylum_helper_apk/assets/scene_ui_cnn.bin'],cwd=ROOT),b'LASCEN01'))
        self.assertEqual(report['argmax_changes'],0)
        self.assertEqual(report['acceptance_failures'],[])
        self.assertEqual(report['counts'],{'original_replay':931,'original_evaluation':23})
        for row in report['regression_rows']:
            if row['baseline']==row['expected']:
                for threshold in [.55,.75]:
                    if row['baseline_p']>=threshold:
                        self.assertEqual(row['candidate'],row['expected'])
                        self.assertGreaterEqual(row['candidate_p'],threshold)


if __name__=='__main__':
    unittest.main()
