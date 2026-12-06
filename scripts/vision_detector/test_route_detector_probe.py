#!/usr/bin/env python3
import copy
import hashlib
import io
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import numpy as np
from PIL import Image
import train_route_detector_probe as d
from inspect_route_detector_probe import NumericModel
from verify_route_detector_probe import compare


def png(colour):
    buf=io.BytesIO();Image.new('RGB',(80,120),colour).save(buf,format='PNG');return buf.getvalue()


class ProbeTest(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory();self.root=Path(self.temp.name)
        a=png((255,5,5)); b=png((8,5,255))
        (self.root/'a.png').write_bytes(a)
        self.old=self.root/'old.zip';self.queue=self.root/'queue.zip'
        with zipfile.ZipFile(self.old,'w') as z:z.writestr('screens/b.png',b)
        with zipfile.ZipFile(self.queue,'w') as z:z.writestr('unused.png',png((5,255,5)))
        self.data={'format':'route-three-target-detection-v1','classes':list(d.CLASSES),'samples':[
            {'source':'phone','image':'a.png','sha256':hashlib.sha256(a).hexdigest(),'split':'train','group':'one','review_scope':'all_three_target_classes',
             'boxes':[{'class':'stats_chart','xyxy':[.1,.1,.2,.2]}, {'class':'equipment_slot','xyxy':[.3,.3,.5,.5]}, {'class':'equipment_info','xyxy':[.6,.6,.7,.7]}]},
            {'source':'previous_archive','image':'screens/b.png','sha256':hashlib.sha256(b).hexdigest(),'split':'holdout','group':'related','review_scope':'all_three_target_classes','boxes':[]} ]}

    def tearDown(self):self.temp.cleanup()

    def test_source_hash_and_box_validation(self):
        frames=d.load(self.data,self.root,self.old,self.queue)
        self.assertEqual(len(frames),2);self.assertEqual(frames[0][1].width,360)
        for change in ('bad_hash','bad_box','wrong_scope','traversal'):
            data=copy.deepcopy(self.data)
            if change=='bad_hash':data['samples'][0]['sha256']='0'*64
            if change=='bad_box':data['samples'][0]['boxes'][0]['xyxy']=[0,0,1,2]
            if change=='wrong_scope':data['samples'][0]['review_scope']='sparse_positive_only'
            if change=='traversal':data['samples'][0]['image']='../a.png'
            with self.assertRaises(ValueError,msg=change):d.load(data,self.root,self.old,self.queue)

    def test_training_crops_balanced_and_deterministic(self):
        frames=d.load(self.data,self.root,self.old,self.queue)
        train=[r for r in frames if r[0]['split']=='train']
        with self.assertRaises(ValueError):d.make_training(frames,positive_per_class=1,negative_count=1)
        with self.assertRaises(ValueError):d.mine_training_errors(frames,None)
        x,y,counts=d.make_training(train,positive_per_class=4,negative_count=5)
        self.assertEqual(x.shape,(17,768));self.assertEqual(counts,{c:1 for c in d.CLASSES})
        self.assertEqual(sum(y=='background'),5)
        again,labels,_=d.make_training(train,positive_per_class=4,negative_count=5)
        np.testing.assert_array_equal(x,again);np.testing.assert_array_equal(y,labels)

    def test_mining_uses_only_reviewed_train_frames_and_skips_ambiguous(self):
        row={'image':'train','source':'phone','split':'train'}
        im=Image.new('RGB',(100,100),(128,128,128))
        truth=[('stats_chart',(5,5,15,15))]
        detections=[('equipment_info',(5,5,15,15),.999),
                    ('equipment_info',(30,30,40,40),.999),
                    ('equipment_info',(10,10,20,20),.999),
                    ('stats_chart',(5,5,15,15),.999)]
        with patch.object(d,'scan',return_value=(detections,123,False)):
            x,y,counts=d.mine_training_errors([(row,im,truth)],None,repeats=3)
        self.assertEqual(len(y),6)
        self.assertEqual(counts,{'stats_chart':1,'background':1})
        self.assertEqual(sum(y=='stats_chart'),3)
        self.assertEqual(sum(y=='background'),3)

    def test_numeric_weights_safe_loading(self):
        path=self.root/'good.npz'
        arrays={'classes':np.asarray(['background','equipment_info','equipment_slot','stats_chart']),
                'size':np.asarray([16],dtype=np.int32),
                'w0':np.zeros((768,48),dtype=np.float32),'b0':np.zeros(48,dtype=np.float32),
                'w1':np.zeros((48,4),dtype=np.float32),'b1':np.zeros(4,dtype=np.float32)}
        np.savez_compressed(path,**arrays)
        model=NumericModel(path)
        np.testing.assert_allclose(model.predict_proba(np.zeros((2,768),dtype=np.float32)),.25)
        arrays['b0'][0]=np.nan
        bad=self.root/'bad.npz';np.savez_compressed(bad,**arrays)
        with self.assertRaises(ValueError):NumericModel(bad)

    def test_export_comparison_rejects_changed_box(self):
        row={'image':'test','source':'phone'};im=Image.new('RGB',(100,100));truth=[('stats_chart',(5,5,15,15))]
        with patch.object(d,'scan',return_value=([('stats_chart',(5,5,15,15),.999)],10,False)):
            totals,frames=d.evaluate([(row,im,truth)],None)
        report={'totals':copy.deepcopy(totals),'frames':copy.deepcopy(frames)}
        self.assertEqual(compare(totals,frames,report),(1,0.0))
        report['frames'][0]['classes']['stats_chart']['boxes'][0]['xyxy_normalized'][0]=.1
        with self.assertRaises(ValueError):compare(totals,frames,report)

    def test_iou_and_one_to_one_matching(self):
        self.assertAlmostEqual(d.iou((0,0,10,10),(0,0,10,10)),1)
        self.assertEqual(d.iou((0,0,10,10),(10,0,20,10)),0)
        row={'image':'test','source':'phone'};im=Image.new('RGB',(100,100));truth=[('stats_chart',(5,5,15,15))]
        detections=[('stats_chart',(5,5,15,15),.999),('stats_chart',(6,6,16,16),.998),('equipment_info',(30,30,40,40),.997)]
        with patch.object(d,'scan',return_value=(detections,123,False)):
            totals,rows=d.evaluate([(row,im,truth)],None)
        self.assertEqual(totals['stats_chart']['matched'],1)
        self.assertEqual(totals['stats_chart']['false_detections'],1)
        self.assertEqual(totals['equipment_info']['negative_frames_with_detections'],1)
        self.assertEqual(rows[0]['windows'],123)
        with patch.object(d,'scan',return_value=(detections,123,True)):
            with self.assertRaises(RuntimeError):d.evaluate([(row,im,truth)],None)


if __name__=='__main__':unittest.main()
