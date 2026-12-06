#!/usr/bin/env python3
"""Offline hero-entry observations from one or two images; never game actions.

Scores/boxes are untrusted candidates. No OCR, overlay detection, Android
integration or permission to tap. Two pictures cannot prove an action occurred.
"""
import argparse
from collections import Counter
import hashlib
import io
import json
import math
from pathlib import Path
import zipfile

import numpy as np
from PIL import Image
import train_hero_entry_probe as h


class NumericModel:
    def __init__(self,path,kind):
        path=Path(path)
        if path.stat().st_size>3_000_000:raise ValueError('model too large')
        with zipfile.ZipFile(path) as z:
            infos=z.infolist();expected={'size.npy','classes.npy','w0.npy','b0.npy','w1.npy','b1.npy'}
            if len(infos)!=len(expected) or {i.filename for i in infos}!=expected or sum(i.file_size for i in infos)>4_000_000:raise ValueError('invalid model archive')
        with np.load(path,allow_pickle=False) as v:
            size=v['size'].copy();self.classes_=v['classes'].copy();self.w0=v['w0'].copy();self.b0=v['b0'].copy();self.w1=v['w1'].copy();self.b1=v['b1'].copy()
        if kind=='scene':
            dims=[32,64];inputs=6144;out=3;classes=set(h.SCENES)
        elif kind=='targets':
            dims=[16,16];inputs=768;out=4;classes=set(h.TARGETS)|{'background'}
        else:raise ValueError('invalid model kind')
        if list(size)!=dims or len(self.classes_)!=out or set(map(str,self.classes_))!=classes:raise ValueError('model class or dimensions mismatch')
        for arr,shape in ((self.w0,(inputs,48)),(self.b0,(48,)),(self.w1,(48,out)),(self.b1,(out,))):
            if arr.shape!=shape or arr.dtype.kind!='f' or not np.isfinite(arr).all() or np.max(np.abs(arr))>1000:raise ValueError('invalid numeric model')

    def predict_proba(self,x):
        hidden=np.maximum(x@self.w0+self.b0,0);logits=hidden@self.w1+self.b1;logits-=logits.max(axis=1,keepdims=True)
        probabilities=np.exp(logits);return probabilities/probabilities.sum(axis=1,keepdims=True)


def observe(scene,score,targets,truncated=False):
    """Produce a non-executable hypothesis; confidence cannot authorize a tap."""
    counts=Counter(c for c,_,_ in targets)
    if truncated or isinstance(score,bool) or not isinstance(score,(int,float)) or not math.isfinite(score) or not 0<=score<=1 or score<h.THRESHOLD:
        hypothesis='uncertain_stop'
    elif scene=='city_or_map':
        hypothesis='possible_hero_button' if counts['hero_navigation_button']==1 and counts['all_tab_active']==counts['all_tab_inactive']==0 else 'uncertain_stop'
    elif scene=='heroes_list':
        if counts['hero_navigation_button']:
            hypothesis='uncertain_stop'
        elif counts['all_tab_active']==1 and counts['all_tab_inactive']==0:
            hypothesis='possible_list_all_active'
        elif counts['all_tab_inactive']==1 and counts['all_tab_active']==0:
            hypothesis='possible_list_all_inactive'
        else:
            hypothesis='possible_list_tab_unknown_stop'
    else:
        hypothesis='other_or_unknown_stop'
    return {'hypothesis':hypothesis,'action_permitted':False,'action_executed':False,
            'overlay_checked':False,'transition_verified':False,
            'reason':'Экспериментальные кандидаты не подтверждают экран, доступность, отсутствие перекрытия или безопасность нажатия.'}


def inspect(path,scene_model,target_model):
    path=Path(path)
    if path.stat().st_size>30_000_000:raise ValueError('image too large')
    blob=path.read_bytes()
    if len(blob)>30_000_000:raise ValueError('image too large')
    with Image.open(io.BytesIO(blob)) as raw:
        if raw.width<40 or raw.height<40 or raw.width*raw.height>20_000_000:raise ValueError('bad image size')
        ratio=raw.height/raw.width
        if not 1.4<=ratio<=2.6:
            # Unknown aspect/cropped/landscape input is not a valid game frame.
            result={'image_sha256':hashlib.sha256(blob).hexdigest(),'scene_candidate':'unsupported_geometry','scene_score':0.,'windows':0,'truncated':False,'candidates':[]}
            result.update(observe('unsupported_geometry',0.,[]))
            result['reason']='Неизвестные пропорции или обрезанный кадр; анализ и действия остановлены.'
            return result
        height=round(raw.height*h.WIDTH/raw.width)
        if not 40<=height<=2000:raise ValueError('bad image aspect ratio')
        im=raw.convert('RGB').resize((h.WIDTH,height),Image.Resampling.BILINEAR)
    p=scene_model.predict_proba(h.screen_features(im).reshape(1,-1))[0];i=int(np.argmax(p));scene=str(scene_model.classes_[i]);score=float(p[i])
    found,windows,truncated=h.scan(target_model,im)
    result={'image_sha256':hashlib.sha256(blob).hexdigest(),'scene_candidate':scene,'scene_score':round(score,6),'windows':windows,'truncated':truncated,
            'candidates':[{'class':c,'xyxy_normalized':[round(b[0]/im.width,5),round(b[1]/im.height,5),round(b[2]/im.width,5),round(b[3]/im.height,5)],'score':round(s,6)} for c,b,s in found]}
    result.update(observe(scene,score,found,truncated))
    return result


def compare_pair(before,after):
    # Hypotheses on two supplied files cannot prove order, an actual tap or
    # game transition. Always withhold confirmation and action authorization.
    candidate=(before['hypothesis']=='possible_hero_button' and after['scene_candidate']=='heroes_list' and after['scene_score']>=h.THRESHOLD and not after['truncated'])
    return {'visual_resemblance_to_entry':candidate,'transition_verified':False,'action_executed':False,'action_permitted':False,
            'reason':'Два файла не доказывают выполненное нажатие, порядок кадров и отсутствие перекрытия.'}


def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('--image',type=Path,required=True);p.add_argument('--after-image',type=Path)
    p.add_argument('--scene-weights',type=Path,required=True);p.add_argument('--target-weights',type=Path,required=True);p.add_argument('--report',type=Path,required=True)
    a=p.parse_args()
    if a.report.exists() or a.report.suffix!='.json':p.error('report must be a new .json file')
    scene=NumericModel(a.scene_weights,'scene');targets=NumericModel(a.target_weights,'targets')
    before=inspect(a.image,scene,targets)
    result={'warning':'Only observations; models can be wrong with high confidence. Never use them for game actions.',
            'scene_model_sha256':hashlib.sha256(a.scene_weights.read_bytes()).hexdigest(),'target_model_sha256':hashlib.sha256(a.target_weights.read_bytes()).hexdigest(),'before':before}
    if a.after_image:
        after=inspect(a.after_image,scene,targets);result['after']=after;result['pair']=compare_pair(before,after)
    a.report.parent.mkdir(parents=True,exist_ok=True)
    with a.report.open('x',encoding='utf-8') as f:json.dump(result,f,ensure_ascii=False,indent=2);f.write('\n')
    print(json.dumps(result,ensure_ascii=False,indent=2))


if __name__=='__main__':main()
