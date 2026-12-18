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
import train_hero_entry_probe as h
from inspect_hero_entry_probe import NumericModel,observe,compare_pair,inspect
from prepare_hero_entry_video_frames import member_bytes
from verify_hero_entry_probe import compare


def png(rgb):
    b=io.BytesIO();Image.new('RGB',(80,160),rgb).save(b,format='PNG');return b.getvalue()


class HeroEntryProbeTest(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory();self.root=Path(self.temp.name)
        self.old=self.root/'old.zip';self.queue=self.root/'queue.zip'
        for p in (self.old,self.queue):
            with zipfile.ZipFile(p,'w') as z:z.writestr('unused.txt','x')
        self.data={'format':'hero-entry-research-v1','classes':list(h.TARGETS),'scenes':list(h.SCENES),'samples':[]}
        samples=[('city_or_map','hero_navigation_button'),('heroes_list','all_tab_active'),('heroes_list','all_tab_inactive'),('other',None),('other',None)]
        for i,(scene,cls) in enumerate(samples):
            blob=png((20+i*30,60+i,90));name=f'{i}.png';(self.root/name).write_bytes(blob)
            self.data['samples'].append({'source':'phone','image':name,'sha256':hashlib.sha256(blob).hexdigest(),'split':'holdout' if i==4 else 'train',
               'scene':scene,'group':'correlated','scope':'three_target_reviewed',
               'boxes':[{'class':cls,'xyxy':[.1,.1,.3,.2]}] if cls else []})

    def tearDown(self):self.temp.cleanup()

    def load(self,data=None):return h.read_frames(data or self.data,self.root,self.old,self.queue,self.root,self.root)

    def test_manifest_hash_scene_consistency_and_path(self):
        self.assertEqual(len(self.load()),5)
        for test in ('sha','scope','box','scene','path'):
            obj=copy.deepcopy(self.data);row=obj['samples'][0]
            if test=='sha':row['sha256']='0'*64
            if test=='scope':row['scope']='sparse_positive_only'
            if test=='box':row['boxes'][0]['xyxy']=[0,0,1,2]
            if test=='scene':row['scene']='heroes_list'
            if test=='path':row['image']='../0.png'
            with self.assertRaises(ValueError,msg=test):self.load(obj)

    def test_training_never_uses_holdout_and_seed(self):
        frames=self.load();train=frames[:-1]
        with self.assertRaises(ValueError):h.target_training(frames,positive_each=2,negative_count=5)
        with self.assertRaises(ValueError):h.scene_training(frames,each=2)
        with self.assertRaises(ValueError):h.mine(frames,None)
        x,y,pool=h.target_training(train,positive_each=2,negative_count=5)
        self.assertEqual(x.shape,(11,768));self.assertEqual(sum(y=='background'),5);self.assertEqual(pool,{c:1 for c in h.TARGETS})
        x2,y2,_=h.target_training(train,positive_each=2,negative_count=5)
        np.testing.assert_array_equal(x,x2);np.testing.assert_array_equal(y,y2)
        s,l=h.scene_training(train,each=2)
        self.assertEqual(s.shape,(4+6+360,6144));self.assertEqual(sum(l=='other'),1+2+360)

    def test_scan_includes_edges_and_clamp(self):
        self.assertEqual(h.positions(20,6,5),[0,5,10,14])
        self.assertEqual(h.positions(5,6,1),[])
        im=Image.new('RGB',(100,100));r=h.clamp_rect(im,-20,110,25,20)
        self.assertEqual(r,(0,80,25,100))

    def test_mining_background_and_true_other_class(self):
        row={'image':'x','split':'train'};im=Image.new('RGB',(100,100));boxes=[('hero_navigation_button',(5,5,15,15))]
        detections=[('all_tab_active',(5,5,15,15),.999),('all_tab_active',(30,30,40,40),.999),('all_tab_active',(10,10,20,20),.999)]
        with patch.object(h,'scan',return_value=(detections,20,False)):
            x,y,counts=h.mine([(row,im,boxes)],None)
        self.assertEqual(counts,{'hero_navigation_button':1,'background':1});self.assertEqual(x.shape,(10,768));self.assertEqual(len(y),10)

    def test_scene_and_target_metrics_are_one_to_one(self):
        class Fake:
            classes_=np.asarray(['city_or_map','heroes_list','other'])
            def predict_proba(self,x):return np.tile(np.asarray([.995,.003,.002]),(len(x),1))
        row={'source':'phone','image':'x','scene':'city_or_map'};im=Image.new('RGB',(100,100));boxes=[('hero_navigation_button',(5,5,15,15))]
        detections=[('hero_navigation_button',(5,5,15,15),.999),('hero_navigation_button',(6,6,16,16),.998),('all_tab_active',(30,30,40,40),.997)]
        with patch.object(h,'scan',return_value=(detections,42,False)):
            scenes,totals,details=h.evaluate(None,Fake(),[(row,im,boxes)])
        self.assertEqual(scenes['accepted_correct'],1);self.assertEqual(totals['hero_navigation_button']['matched'],1)
        self.assertEqual(totals['hero_navigation_button']['false_detections'],1);self.assertEqual(totals['all_tab_active']['negative_frames_with_detections'],1)
        with patch.object(h,'scan',return_value=(detections,42,True)):
            with self.assertRaises(RuntimeError):h.evaluate(None,Fake(),[(row,im,boxes)])

    def test_landscape_or_cropped_stops_before_model(self):
        path=self.root/'landscape.png';Image.new('RGB',(160,80)).save(path)
        class Fail:
            def predict_proba(self,*args):raise AssertionError('model must not run for unsupported geometry')
        result=inspect(path,Fail(),Fail())
        self.assertEqual(result['scene_candidate'],'unsupported_geometry')
        self.assertEqual(result['hypothesis'],'uncertain_stop')
        self.assertFalse(result['action_permitted']);self.assertFalse(result['action_executed'])
        self.assertEqual(result['windows'],0)

    def test_video_archive_extraction_is_hash_checked(self):
        blob=b'synthetic-video';archive=self.root/'video.zip'
        with zipfile.ZipFile(archive,'w') as z:z.writestr('videos/entry.mp4',blob)
        archive_hash=hashlib.sha256(archive.read_bytes()).hexdigest();video_hash=hashlib.sha256(blob).hexdigest()
        self.assertEqual(member_bytes(archive,archive_hash,'videos/entry.mp4',video_hash),blob)
        with self.assertRaises(ValueError):member_bytes(archive,'0'*64,'videos/entry.mp4',video_hash)
        with self.assertRaises(ValueError):member_bytes(archive,archive_hash,'videos/missing.mp4',video_hash)
        with self.assertRaises(ValueError):member_bytes(archive,archive_hash,'videos/entry.mp4','0'*64)

    def test_parity_comparison_rejects_mutated_coordinates(self):
        class Fake:
            classes_=np.asarray(['city_or_map','heroes_list','other'])
            def predict_proba(self,x):return np.tile(np.asarray([.995,.003,.002]),(len(x),1))
        row={'source':'phone','image':'x','scene':'city_or_map'};im=Image.new('RGB',(100,100));boxes=[('hero_navigation_button',(5,5,15,15))]
        with patch.object(h,'scan',return_value=([('hero_navigation_button',(5,5,15,15),.999)],42,False)):
            scenes,totals,frames=h.evaluate(None,Fake(),[(row,im,boxes)])
        reference={'scene_evaluation':copy.deepcopy(scenes),'target_evaluation':copy.deepcopy(totals),'frames':copy.deepcopy(frames)}
        self.assertEqual(compare(scenes,totals,frames,reference),(1,1,0.0))
        reference['frames'][0]['classes']['hero_navigation_button']['boxes'][0]['xyxy_normalized'][0]=.15
        with self.assertRaises(ValueError):compare(scenes,totals,frames,reference)

    def test_model_validation_and_no_actions(self):
        for kind,dims,ins,classes in [('scene',[32,64],6144,list(h.SCENES)),('targets',[16,16],768,['background']+list(h.TARGETS))]:
            out=len(classes);p=self.root/(kind+'.npz');weights={'size':np.asarray(dims),'classes':np.asarray(classes),'w0':np.zeros((ins,48),dtype=np.float32),'b0':np.zeros(48,dtype=np.float32),'w1':np.zeros((48,out),dtype=np.float32),'b1':np.zeros(out,dtype=np.float32)}
            np.savez_compressed(p,**weights);m=NumericModel(p,kind)
            np.testing.assert_allclose(m.predict_proba(np.zeros((2,ins),dtype=np.float32)),1/out)
            weights['b0'][0]=np.nan;bad=self.root/(kind+'-bad.npz');np.savez_compressed(bad,**weights)
            with self.assertRaises(ValueError):NumericModel(bad,kind)
        button=[('hero_navigation_button',(0,0,20,20),.999)]
        before=observe('city_or_map',.999,button);self.assertEqual(before['hypothesis'],'possible_hero_button')
        after=observe('heroes_list',.999,[('all_tab_active',(0,0,20,10),.999)])
        pair=compare_pair(before,dict(after,scene_candidate='heroes_list',scene_score=.999,truncated=False))
        self.assertTrue(pair['visual_resemblance_to_entry'])
        for item in (before,after,pair):
            self.assertFalse(item['action_permitted']);self.assertFalse(item['action_executed']);self.assertFalse(item['transition_verified'])
        self.assertEqual(observe('city_or_map',.8,button)['hypothesis'],'uncertain_stop')
        self.assertEqual(observe('city_or_map',float('nan'),button)['hypothesis'],'uncertain_stop')
        self.assertEqual(observe('city_or_map',1.01,button)['hypothesis'],'uncertain_stop')
        self.assertEqual(observe('city_or_map',.999,button,truncated=True)['hypothesis'],'uncertain_stop')
        self.assertEqual(observe('heroes_list',.999,[('all_tab_active',(0,0,1,1),1),('all_tab_inactive',(0,0,1,1),1)])['hypothesis'],'possible_list_tab_unknown_stop')


if __name__=='__main__':unittest.main()
