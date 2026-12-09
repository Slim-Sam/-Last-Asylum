#!/usr/bin/env python3
"""Pipeline tests, not a replacement for trained-model or phone acceptance."""
import hashlib
import json
from pathlib import Path
import unittest
import numpy as np
import jax
import jax.numpy as jnp
from PIL import Image
from train_scene_multiscale import WIDTHS, SHAPES, model_shapes, prepare_input, box_targets, forward, predict, softmax, passes_gates, retention_loss, checkpoint_key, augment_notification, augment_helper_pill
from train_scene_ui_cnn import infer_quantized_numpy, BOX_NAMES
from cnn_ops import unpack_fp16_model, pack_fp16_model

ROOT=Path(__file__).resolve().parents[2]


class MultiscaleTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.raw=(ROOT/'asylum_helper_apk/assets/scene_ui_cnn.bin').read_bytes()
        cls.t=unpack_fp16_model(cls.raw,b'LASCEN01')
        cls.p=tuple(jnp.asarray(t.reshape(s))for t,s in zip(cls.t,model_shapes(cls.t)))
        cls.rgb=np.asarray(Image.open(ROOT/'scripts/fixtures/model_input/griffith_skill_stop_360.jpg').convert('RGB'))

    def test_actual_original_rgb_preparation_at_all_scales(self):
        for width in WIDTHS:
            x=prepare_input(self.rgb,width)
            self.assertEqual(x.shape,(width*4//3,width,5))
            self.assertAlmostEqual(float(x[0,0,3]),.5/(width*4//3),places=7)
            self.assertAlmostEqual(float(x[-1,-1,4]),(width-.5)/width,places=7)
            self.assertTrue(np.isfinite(x).all())
        with self.assertRaises(AssertionError):prepare_input(self.rgb,720)

    def test_dynamic_pooling_and_fp16_baseline_parity(self):
        roundtrip,sha=pack_fp16_model(b'LASCEN01',self.p)
        self.assertEqual(roundtrip,self.raw)
        self.assertEqual(sha,hashlib.sha256(self.raw).hexdigest())
        for width in WIDTHS:
            out,boxes=predict(self.p,prepare_input(self.rgb,width)[None])
            self.assertEqual(boxes.shape,(1,width//6,width//8,14,5))
            self.assertEqual(out.shape,(1,19))
            self.assertTrue(np.isfinite(out).all())
            if width==96:
                ref=infer_quantized_numpy(self.t,self.rgb)['scene_probs']
                np.testing.assert_allclose(softmax(np.asarray(out)[0,:13]),ref,atol=2e-5)

    def test_box_targets_remain_normalized_at_every_grid(self):
        row=dict(boxes=[('danger_bottom_spend_btn',[.3,.75,.7,.9])],supervised_boxes=[])
        for width in WIDTHS:
            t,m=box_targets(row,width,BOX_NAMES);gh,gw=width//6,width//8
            self.assertEqual(t.shape,(gh,gw,14,5));self.assertEqual(m.sum(),1)
            y,x,c=np.argwhere(t[...,0]>.5)[0]
            self.assertEqual(BOX_NAMES[c],'danger_bottom_spend_btn')
            self.assertAlmostEqual((x+float(t[y,x,c,1]))/gw,.5,delta=.01/gw+1e-7)
            self.assertAlmostEqual((y+float(t[y,x,c,2]))/gh,.825,delta=.01/gh+1e-7)
            np.testing.assert_allclose(t[y,x,c,3:],[.4,.15],atol=1e-7)

    def test_partial_annotations_do_not_label_unknown_boxes_absent(self):
        for width in WIDTHS:
            _,mask=box_targets(dict(boxes=[],supervised_boxes=[]),width,BOX_NAMES)
            self.assertEqual(float(mask.sum()),0)
            _,full=box_targets(dict(boxes=[],supervised_boxes=None),width,BOX_NAMES)
            self.assertEqual(float(full.sum()),14)

    def test_shared_feature_and_all_heads_have_gradient_paths(self):
        x=jnp.asarray(prepare_input(self.rgb,96)[None])
        def loss(p):
            a,b=forward(p,x)
            return jnp.mean(a*a)+jnp.mean(b*b)
        gradient=jax.grad(loss)(self.p)
        self.assertEqual(len(gradient),len(self.t))
        for g,shape in zip(gradient,model_shapes(self.t)):
            self.assertEqual(g.shape,shape)
            self.assertTrue(np.isfinite(g).all())
            self.assertTrue(np.any(np.asarray(g)!=0),str(shape))

    def test_rejection_gates_include_danger_and_confidence_regressions(self):
        row=dict(threshold_regressions={'0.75':dict(lost_correct=[],new_wrong=[])},
                 safety_positive_misses=[],lost_old_safety_vetoes=[],
                 danger_objectness_changes=[],count=5,accepted75=5)
        self.assertTrue(passes_gates([row],True))
        import copy
        for key in ('safety_positive_misses','lost_old_safety_vetoes','danger_objectness_changes'):
            bad=copy.deepcopy(row);bad[key]=[{'tag':'failure'}]
            self.assertFalse(passes_gates([bad],True),key)
        bad=copy.deepcopy(row);bad['threshold_regressions']['0.75']['lost_correct']=[0]
        self.assertFalse(passes_gates([bad],True))
        bad=copy.deepcopy(row);bad['accepted75']=4
        self.assertFalse(passes_gates([bad],True))
        self.assertFalse(passes_gates([],True))

    def test_asymmetric_retention_penalizes_erased_vetoes_and_coordinates(self):
        teacher = jnp.zeros((1,19)).at[:,13].set(2.)
        boxes = jnp.zeros((1,2,2,14,5)).at[...,11,0].set(2.)
        retained = retention_loss(teacher.at[:,13].set(3.), boxes.at[...,11:14,0].add(1.), teacher, boxes)
        self.assertTrue(all(float(x)==0 for x in retained))
        lost = retention_loss(teacher.at[:,13].set(-2.), boxes.at[...,11:14,0].set(-3.), teacher, boxes)
        self.assertGreater(float(lost[0]),0)
        self.assertGreater(float(lost[1]),0)
        moved = retention_loss(teacher, boxes.at[...,11,1:].set(2.), teacher, boxes)
        self.assertGreater(float(moved[2]),0)
        _, grad = jax.value_and_grad(lambda p: sum(retention_loss(p,boxes,teacher,boxes)))(teacher)
        self.assertLess(float(grad[0,13]),0)

    def test_danger_enclosure_loss_pushes_edges_outward_at_each_grid(self):
        out=jnp.zeros((1,19))
        for width in WIDTHS:
            grid=jnp.zeros((1,width//6,width//8,14,5))
            plain=retention_loss(out,grid,out,grid)[2]
            enclosed=retention_loss(out,grid,out,grid,.006)[2]
            self.assertEqual(float(plain),0)
            self.assertGreater(float(enclosed),0)
            grad=jax.grad(lambda p: retention_loss(out,p,out,grid,.006)[2])(grid)
            self.assertLess(float(grad[0,0,0,11,3]),0,'width update must expand, not shrink danger zone')
            self.assertLess(float(grad[0,0,0,11,4]),0,'height update must expand, not shrink danger zone')
            self.assertTrue(np.isfinite(np.asarray(grad)).all())

    def test_training_safety_augmentation_preserves_coordinates_and_seed(self):
        for width in WIDTHS:
            original=prepare_input(self.rgb,width)
            for augment in (augment_notification,augment_helper_pill):
                a=augment(original.copy(),np.random.default_rng(49))
                b=augment(original.copy(),np.random.default_rng(49))
                np.testing.assert_array_equal(a,b)
                np.testing.assert_array_equal(a[...,3:],original[...,3:])
                self.assertTrue(np.isfinite(a).all())
                self.assertGreaterEqual(float(a[...,:3].min()),0)
                self.assertLessEqual(float(a[...,:3].max()),1)
                self.assertFalse(np.array_equal(a[...,:3],original[...,:3]))

    def test_checkpoint_selection_prioritizes_hard_gates_over_scene_count(self):
        good=dict(threshold_regressions={'0.75':dict(lost_correct=[],new_wrong=[])},
                  safety_positive_misses=[],lost_old_safety_vetoes=[],danger_objectness_changes=[],accepted75=2)
        import copy
        bad=copy.deepcopy(good);bad['accepted75']=100;bad['danger_objectness_changes']=[{'lost_cells':1}]
        self.assertGreater(checkpoint_key([good]),checkpoint_key([bad]))
        bad['danger_objectness_changes']=[];bad['lost_old_safety_vetoes']=[{'flag':'overlay'}]
        self.assertGreater(checkpoint_key([good]),checkpoint_key([bad]))

    def test_manifest_splits_are_fixed_before_resizes(self):
        rows=json.loads((ROOT/'scripts/fixtures/scene_multiscale/manifest.json').read_text())['samples']
        groups={s:{r['group']for r in rows if r['split']==s}for s in ('train','validation','test')}
        hashes={s:{r['sha256']for r in rows if r['split']==s}for s in groups}
        for a,b in [('train','test'),('train','validation'),('validation','test')]:
            self.assertFalse(groups[a]&groups[b]);self.assertFalse(hashes[a]&hashes[b])
        unseen=[r for r in rows if r['group'].startswith('unseen51:')]
        self.assertEqual(len(unseen),3)
        self.assertTrue(all(r['split']=='test'for r in unseen))
        self.assertEqual(len({r['group']for r in unseen}),3)


if __name__=='__main__':
    unittest.main(verbosity=2)
