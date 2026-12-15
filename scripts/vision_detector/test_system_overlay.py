#!/usr/bin/env python3
"""Frozen-model lineage, constrained export gates, and actual Java/Python parity.
No training, APK, game actions, or database writes.
"""
import hashlib
import io
import json
from pathlib import Path
import subprocess
import tempfile
import unittest
import zipfile
import numpy as np
from PIL import Image
from cnn_ops import unpack_fp16_model
from finetune_system_overlay import frozen_except_system, BASE_SHA

ROOT=Path(__file__).resolve().parents[2]
MODEL=ROOT/'asylum_helper_apk/assets/scene_ui_cnn.bin'
# The system-overlay repair as published (finding 39 later re-trained tensors 8-11 on top of it; that lineage is
# checked by scripts/test_live63_kafa.py).
SYSTEM_OVERLAY_COMMIT='e711057'
REPORT=ROOT/'scripts/vision_detector/research/scene_ui_cnn_system_overlay_report.json'


class SystemOverlayTest(unittest.TestCase):
    def test_frozen_model_and_all_fp16_constraints(self):
        baseline=subprocess.check_output(['git','show','0b3b5a2:asylum_helper_apk/assets/scene_ui_cnn.bin'],cwd=ROOT)
        self.assertEqual(hashlib.sha256(baseline).hexdigest(),BASE_SHA)
        raw=subprocess.check_output(['git','show',SYSTEM_OVERLAY_COMMIT+':asylum_helper_apk/assets/scene_ui_cnn.bin'],cwd=ROOT);report=json.loads(REPORT.read_text())
        # The live system head was re-fitted after report 1.0.70 («Стеллар») under the same rules (stricter data);
        # its lineage and gates: scripts/test_live70_stellar.py. Here: the original repair as published.
        live=unpack_fp16_model(MODEL.read_bytes(),b'LASCEN01')
        self.assertEqual(live[14].shape,(256,));self.assertEqual(live[15].shape,(1,))
        self.assertEqual(hashlib.sha256(raw).hexdigest(),report['sha256'])
        frozen_except_system(unpack_fp16_model(baseline,b'LASCEN01'),unpack_fp16_model(raw,b'LASCEN01'))
        self.assertTrue(report['thresholds_unchanged'])
        self.assertEqual(report['counts'],dict(historical=954,guard=186,recovery_clean=15,recovery_overlay=30,validation_clean=6,validation_overlay=12))
        self.assertGreater(report['minimum_fp16_constraint_margin'],0)
        self.assertEqual(len(report['rows']),sum(report['counts'].values()))
        for row in report['rows']:
            kind=row['kind'];before=row['before'];after=row['after']
            self.assertTrue(np.isfinite(before)and np.isfinite(after))
            if kind.endswith('_clean'):self.assertLessEqual(after,.15)
            elif kind.endswith('_overlay'):self.assertGreaterEqual(after,.85)
            elif row['label']==1:self.assertGreaterEqual(after,.60)
            elif before>=.55:self.assertGreaterEqual(after,.55)
            else:self.assertLess(after,.55)

    def test_manifest_sources_and_audit_not_in_training_rows(self):
        manifest=json.loads((ROOT/'scripts/fixtures/live53_overlay/manifest.json').read_text())
        report=json.loads(REPORT.read_text())
        self.assertEqual(len(manifest['samples']),3)
        self.assertEqual(len(manifest['audit_frames']),14)
        for row in manifest['samples']+manifest['audit_frames']:
            self.assertEqual(hashlib.sha256((ROOT/row['image']).read_bytes()).hexdigest(),row['sha256'])
        for row in manifest['audit_frames']:
            self.assertFalse(any(Path(row['image']).name in r['tag'] for r in report['rows']),'Miniatures are post-fit correlated audit, not optimizer constraints')

    def test_java_probability_parity_all_three_sizes(self):
        # Reuse the actual model export checker, supplying a tiny explicit dataset.
        # Labels below select parity cases, not a new accuracy measurement.
        with tempfile.TemporaryDirectory(prefix='system-overlay-parity-')as tmp:
            work=Path(tmp);rows=[]
            def add(image,tag,scene,split='test'):
                rgb=np.asarray(image.convert('RGB'));name=str(len(rows))+'.npy';np.save(work/name,rgb)
                rows.append(dict(rgb=name,tag=tag,scene=scene,split=split))
            for p in sorted((ROOT/'scripts/fixtures/live53_overlay').glob('lucius_stats_*.jpg')):
                add(Image.open(p),p.stem,'HERO_CARD_STATS')
            add(Image.open(ROOT/'scripts/fixtures/live53_overlay/lucius_stars.jpg'),'stars','HERO_CARD_STARS','validation')
            add(Image.open(ROOT/'scripts/fixtures/live52_tabs/marlena_awaken_banner.jpg'),'banner','HERO_CARD_AWAKEN','validation')
            add(Image.open(ROOT/'scripts/fixtures/live52_tabs/error_1019.jpg'),'1019','UNKNOWN','validation')
            add(Image.open(ROOT/'scripts/fixtures/model_input/griffith_skill_stop_360.jpg'),'Griffith50:parity','HERO_CARD_SKILL')
            with zipfile.ZipFile(ROOT/'helper_data/scans/screens_20261204_171016_ac3d53a4.zip')as z:
                add(Image.open(io.BytesIO(z.read('screens/step_1796378715472_3.jpg'))),'real_helper','HERO_CARD_STATS')
                add(Image.open(io.BytesIO(z.read('screens/step_1796378960398_32.jpg'))),'real_locked_overlay','HERO_CARD_LOCKED','validation')
            (work/'dataset.json').write_text(json.dumps(dict(records=rows)))
            subprocess.run(['python3',str(ROOT/'scripts/vision_detector/check_scene_multiscale_export.py'),'--data',str(work),'--model',str(MODEL),'--report',str(work/'parity.json')],check=True)
            report=json.loads((work/'parity.json').read_text())
            self.assertTrue(report['passed']);self.assertEqual(report['cases'],27)


if __name__=='__main__':unittest.main()
