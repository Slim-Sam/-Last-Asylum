#!/usr/bin/env python3
"""Offline learning for hero-list entry, observation only. NEVER tap the game.

Trains scene and three-target detectors on a small, correlated, reviewed set.
A high score is not proof of visibility, safe action or successful transition.
"""
import argparse
from collections import Counter
import hashlib
import io
import json
import math
from pathlib import Path
import random
import zipfile

import numpy as np
from PIL import Image, ImageDraw, ImageEnhance, ImageOps
from sklearn.neural_network import MLPClassifier
import train_route_detector_probe as t

SCENES=('city_or_map','heroes_list','other')
TARGETS=('hero_navigation_button','all_tab_active','all_tab_inactive')
WIDTH=360
SCREEN_SIZE=(32,64)
SCALES=(.16,.20,.245,.30)
ASPECTS=(.50,.75,1.0)
THRESHOLD=.99  # Chosen before held-out evaluation; not a safety threshold.
MATCH_IOU=.30
SEED=9147


def read_frames(data,phone,previous,queue,video1,video2):
    if data.get('format')!='hero-entry-research-v1' or data.get('classes')!=list(TARGETS) or data.get('scenes')!=list(SCENES):raise ValueError('invalid manifest')
    roots={'phone':phone,'video1':video1,'video2':video2};seen=set();rows=[]
    with zipfile.ZipFile(previous) as old,zipfile.ZipFile(queue) as new:
        for row in data['samples']:
            source,name=row['source'],row['image']
            if source not in (*roots,'previous_archive','queue_archive'):raise ValueError('invalid source')
            t.valid_name(name,source in ('previous_archive','queue_archive'))
            if row['split'] not in ('train','holdout') or row['scene'] not in SCENES or row.get('scope')!='three_target_reviewed':raise ValueError('unreviewed or invalid frame')
            if source in roots:
                root=roots[source].resolve();path=(root/name).resolve()
                if path.parent!=root:raise ValueError('unsafe image path')
                blob=path.read_bytes()
            else:
                z=old if source=='previous_archive' else new
                matches=[i for i in z.infolist() if i.filename==name]
                if len(matches)!=1 or matches[0].file_size>30_000_000:raise ValueError('invalid archive member')
                blob=z.read(matches[0])
            digest=hashlib.sha256(blob).hexdigest()
            if digest!=row['sha256'] or digest in seen:raise ValueError('hash mismatch or duplicate image')
            seen.add(digest)
            with Image.open(io.BytesIO(blob)) as raw:
                if raw.width<40 or raw.height<40 or raw.width*raw.height>20_000_000:raise ValueError('bad image dimensions')
                height=round(raw.height*WIDTH/raw.width)
                if not 40<=height<=2000:raise ValueError('bad aspect ratio')
                im=raw.convert('RGB').resize((WIDTH,height),Image.Resampling.BILINEAR)
            boxes=[]
            for box in row['boxes']:
                cls,v=box['class'],box['xyxy']
                if cls not in TARGETS or not isinstance(v,list) or len(v)!=4 or any(isinstance(x,bool) or not isinstance(x,(float,int)) or not math.isfinite(x) for x in v):raise ValueError('invalid box')
                x,y,u,w=v
                if not(0<=x<u<=1 and 0<=y<w<=1):raise ValueError('box out of bounds')
                boxes.append((cls,(x*WIDTH,y*height,u*WIDTH,w*height)))
            labels=[c for c,_ in boxes]
            expected={'city_or_map':{'hero_navigation_button'},'heroes_list':{'all_tab_active','all_tab_inactive'},'other':set()}[row['scene']]
            if row['scene']=='other' and boxes:raise ValueError('other screen contains target')
            if row['scene']!='other' and (len(labels)!=1 or labels[0] not in expected):raise ValueError('scene-target inconsistency')
            rows.append((row,im,boxes))
    if not any(r['split']=='train' for r,_,_ in rows) or not any(r['split']=='holdout' for r,_,_ in rows):raise ValueError('missing split')
    return rows


def screen_features(im,rng=None):
    image=im.resize(SCREEN_SIZE,Image.Resampling.BILINEAR)
    if rng:
        image=ImageEnhance.Brightness(image).enhance(rng.uniform(.88,1.12))
        image=ImageEnhance.Contrast(image).enhance(rng.uniform(.90,1.10))
        image=ImageOps.expand(image,border=1,fill='black').crop((1+rng.choice((-1,0,1)),1+rng.choice((-1,0,1)),33+rng.choice((0,)),65+rng.choice((0,))))
        image=image.resize(SCREEN_SIZE,Image.Resampling.BILINEAR)
    return np.asarray(image,dtype=np.float32).reshape(-1)/255


def scene_training(train,each=500):
    if not train or any(r['split']!='train' for r,_,_ in train):raise ValueError('training on holdout forbidden')
    rng=random.Random(SEED); x=[];y=[];counts={c:[] for c in SCENES}
    for row,im,_ in train:
        counts[row['scene']].append(im)
        x.append(screen_features(im));y.append(row['scene'])
    if any(not v for v in counts.values()):raise ValueError('missing scene')
    for c,frames in counts.items():
        for _ in range(each):x.append(screen_features(rng.choice(frames),rng));y.append(c)
    # Explicit synthetic OTHER examples reduce (but cannot eliminate)
    # confident classifications on blank screens and heavy occlusions.
    all_images=[im for _,im,_ in train]
    for _ in range(240):
        rgb=tuple(rng.choice((0,64,128,192,255)) for _ in range(3))
        blank=Image.new('RGB',(WIDTH,720),rgb)
        x.append(screen_features(blank,rng));y.append('other')
    for _ in range(120):
        occluded=rng.choice(all_images).copy();draw=ImageDraw.Draw(occluded)
        w=int(occluded.width*rng.uniform(.62,.90));h=int(occluded.height*rng.uniform(.55,.85))
        ox=rng.randrange(max(1,occluded.width-w+1));oy=rng.randrange(max(1,occluded.height-h+1))
        draw.rectangle((ox,oy,ox+w,oy+h),fill=rng.choice(((0,0,0),(255,255,255),(45,45,45))))
        x.append(screen_features(occluded,rng));y.append('other')
    return np.asarray(x,dtype=np.float32),np.asarray(y)


def fit_scene(train):
    x,y=scene_training(train)
    model=MLPClassifier(hidden_layer_sizes=(48,),activation='relu',max_iter=180,batch_size=64,learning_rate_init=.001,random_state=SEED,tol=.0001,n_iter_no_change=15,early_stopping=False)
    model.fit(x,y)
    return model,len(y)


def clamp_rect(im,cx,cy,w,h):
    w=min(im.width,max(4,w));h=min(im.height,max(4,h))
    x=max(0,min(cx-w/2,im.width-w));y=max(0,min(cy-h/2,im.height-h))
    return (x,y,x+w,y+h)


def target_training(train,positive_each=1200,negative_count=4500):
    if not train or any(r['split']!='train' for r,_,_ in train):raise ValueError('training on holdout forbidden')
    rng=random.Random(SEED);pool={c:[] for c in TARGETS};x=[];y=[]
    for _,im,boxes in train:
        for c,rect in boxes:pool[c].append((im,rect))
    if any(not pool[c] for c in TARGETS):raise ValueError('missing target class')
    for c,items in pool.items():
        for _ in range(positive_each):
            im,(x1,y1,x2,y2)=rng.choice(items);w=x2-x1;h=y2-y1
            rect=clamp_rect(im,(x1+x2)/2+rng.uniform(-.07,.07)*w,(y1+y2)/2+rng.uniform(-.07,.07)*h,w*rng.uniform(.94,1.12),h*rng.uniform(.94,1.12))
            x.append(t.feat(im,rect,rng));y.append(c)
    made=0;attempt=0
    while made<negative_count and attempt<negative_count*50:
        attempt+=1;_,im,boxes=rng.choice(train)
        w=round(WIDTH*rng.choice(SCALES)*rng.uniform(.9,1.1));h=round(w*rng.choice(ASPECTS))
        if w>im.width or h>im.height or w<4 or h<4:continue
        x0=rng.randrange(im.width-w+1);y0=rng.randrange(im.height-h+1);rect=(x0,y0,x0+w,y0+h)
        if any(t.intersection(rect,b)>0 for _,b in boxes):continue
        x.append(t.feat(im,rect,rng));y.append('background');made+=1
    if made!=negative_count:raise ValueError('insufficient reviewed negatives')
    return np.asarray(x,dtype=np.float32),np.asarray(y),{c:len(v) for c,v in pool.items()}


def positions(extent,size,step):
    if size>extent:return []
    result=list(range(0,extent-size+1,step));edge=extent-size
    if not result or result[-1]!=edge:result.append(edge)
    return result


def scan(model,im,threshold=THRESHOLD,max_boxes=150):
    found=[];batch=[];rects=[];windows=0;classes=list(model.classes_)
    def flush():
        nonlocal windows
        if not batch:return
        probs=model.predict_proba(np.asarray(batch,dtype=np.float32));windows+=len(batch)
        for rect,p in zip(rects,probs):
            idx=int(np.argmax(p));label=classes[idx]
            if label!='background' and p[idx]>=threshold:found.append((label,rect,float(p[idx])))
        batch.clear();rects.clear()
    for scale in SCALES:
        w=max(4,round(im.width*scale))
        for aspect in ASPECTS:
            h=max(4,round(w*aspect))
            for y in positions(im.height,h,max(3,round(h*.35))):
                for x in positions(im.width,w,max(3,round(w*.35))):
                    rect=(x,y,x+w,y+h);batch.append(t.feat(im,rect));rects.append(rect)
                    if len(batch)>=512:flush()
    flush();kept=[]
    for label,rect,score in sorted(found,key=lambda v:-v[2]):
        if all(c!=label or t.iou(rect,b)<.3 for c,b,_ in kept):kept.append((label,rect,score))
    return kept[:max_boxes],windows,len(kept)>max_boxes


def mine(train,model):
    if not train or any(r['split']!='train' for r,_,_ in train):raise ValueError('mining on holdout forbidden')
    rng=random.Random(SEED+1);x=[];y=[];counts=Counter()
    for _,im,boxes in train:
        found,_,_=scan(model,im,threshold=.95)
        for pred,rect,_ in found:
            overlap=[(t.iou(rect,b),c) for c,b in boxes if t.intersection(rect,b)>0]
            if not overlap:actual='background'
            else:
                value,actual=max(overlap)
                if value<MATCH_IOU or sum(v>=MATCH_IOU for v,_ in overlap)!=1:continue
            if pred==actual:continue
            counts[actual]+=1
            for _ in range(5):x.append(t.feat(im,rect,rng));y.append(actual)
    return np.asarray(x,dtype=np.float32),np.asarray(y),dict(counts)


def evaluate(model,scene_model,frames):
    totals={c:{'ground_truth':0,'matched':0,'false_detections':0,'negative_frames':0,'negative_frames_with_detections':0} for c in TARGETS}
    scenes={'frames':0,'top1_correct':0,'accepted_correct':0,'accepted_incorrect':0,'abstained':0};details=[]
    for row,im,boxes in frames:
        probs=scene_model.predict_proba(screen_features(im).reshape(1,-1))[0];idx=int(np.argmax(probs));pred=str(scene_model.classes_[idx]);confidence=float(probs[idx]);accepted=confidence>=THRESHOLD
        scenes['frames']+=1;scenes['top1_correct']+=int(pred==row['scene'])
        scenes['accepted_correct' if accepted and pred==row['scene'] else 'accepted_incorrect' if accepted else 'abstained']+=1
        found,windows,truncated=scan(model,im)
        if truncated:raise RuntimeError('too many detections; fail closed rather than hiding errors')
        entry={'image':row['image'],'source':row['source'],'scene_expected':row['scene'],'scene_predicted':pred,'scene_score':round(confidence,6),'scene_accepted':accepted,'windows':windows,'classes':{}}
        for c in TARGETS:
            actual=[b for label,b in boxes if label==c];predicted=[(b,s) for label,b,s in found if label==c];unmatched=set(range(len(actual)));matches=0
            for rect,_ in predicted:
                scores=[(t.iou(rect,actual[i]),i) for i in unmatched]
                if scores:
                    score,idx=max(scores)
                    if score>=MATCH_IOU:unmatched.remove(idx);matches+=1
            d=totals[c];d['ground_truth']+=len(actual);d['matched']+=matches;d['false_detections']+=len(predicted)-matches
            if not actual:d['negative_frames']+=1;d['negative_frames_with_detections']+=int(bool(predicted))
            entry['classes'][c]={'expected':len(actual),'matched':matches,'detections':len(predicted),'false_detections':len(predicted)-matches,
                'boxes':[{'xyxy_normalized':[round(b[0]/im.width,5),round(b[1]/im.height,5),round(b[2]/im.width,5),round(b[3]/im.height,5)],'score':round(s,6)} for b,s in predicted]}
        details.append(entry)
    return scenes,totals,details


def save_model(path,model,size):
    arrays={'size':np.asarray(size,dtype=np.int32),'classes':np.asarray(model.classes_),'w0':model.coefs_[0].astype(np.float32),'b0':model.intercepts_[0].astype(np.float32),'w1':model.coefs_[1].astype(np.float32),'b1':model.intercepts_[1].astype(np.float32)}
    with path.open('xb') as f:np.savez_compressed(f,**arrays)
    with np.load(path,allow_pickle=False) as data:
        if set(data.files)!=set(arrays) or any(not np.array_equal(data[k],v) for k,v in arrays.items()):raise ValueError('model export failed')
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('--manifest',type=Path,default=Path(__file__).with_name('hero_entry_manifest.json'))
    for flag in ('phone-dir','previous-archive','queue-archive','video1-frames','video2-frames','scene-weights','target-weights','report'):p.add_argument('--'+flag,type=Path,required=True)
    a=p.parse_args(); outputs=(a.scene_weights,a.target_weights,a.report)
    if len(set(p.resolve() for p in outputs))!=3 or any(p.exists() for p in outputs) or a.scene_weights.suffix!='.npz' or a.target_weights.suffix!='.npz' or a.report.suffix!='.json':p.error('outputs must be three distinct new .npz/.npz/.json paths')
    data=json.loads(a.manifest.read_text(encoding='utf-8'));frames=read_frames(data,a.phone_dir,a.previous_archive,a.queue_archive,a.video1_frames,a.video2_frames)
    train=[x for x in frames if x[0]['split']=='train'];test=[x for x in frames if x[0]['split']=='holdout']
    scene,scene_crops=fit_scene(train)
    x,y,pool=target_training(train)
    targets=MLPClassifier(hidden_layer_sizes=(48,),activation='relu',max_iter=150,batch_size=128,learning_rate_init=.001,random_state=SEED,tol=.0001,n_iter_no_change=15,early_stopping=False)
    targets.fit(x,y);mined=[]
    for _ in range(2):
        hx,hy,counts=mine(train,targets);mined.append(counts)
        if not len(hy):break
        x=np.concatenate((x,hx));y=np.concatenate((y,hy));targets.fit(x,y)
    scenes,totals,details=evaluate(targets,scene,test)
    # Synthetic out-of-distribution sanity check: softmax must not be treated as calibrated unknown detection.
    ood=[]
    for value in (0,128,255):
        im=Image.new('RGB',(360,720),(value,value,value));probs=scene.predict_proba(screen_features(im).reshape(1,-1))[0];i=int(np.argmax(probs));ood.append({'gray':value,'forced_scene':str(scene.classes_[i]),'score':round(float(probs[i]),6)})
    for out in outputs:out.parent.mkdir(parents=True,exist_ok=True)
    scene_sha=save_model(a.scene_weights,scene,list(SCREEN_SIZE));target_sha=save_model(a.target_weights,targets,[t.SIZE,t.SIZE])
    report={'warning':'READ-ONLY: small same-player related frames, partially single-example classes, no independent validation, no taps or transition verification.',
      'manifest_sha256':hashlib.sha256(a.manifest.read_bytes()).hexdigest(),'scene_weight_sha256':scene_sha,'target_weight_sha256':target_sha,'threshold':THRESHOLD,'iou_match':MATCH_IOU,
      'train_frames':len(train),'holdout_frames':len(test),'scene_training_crops':scene_crops,'synthetic_other_examples':360,'target_training_crops':len(y),'target_train_original_boxes':pool,'mined_train_only':mined,
      'scene_iterations':int(scene.n_iter_),'target_iterations':int(targets.n_iter_),'scene_limit_reached':bool(scene.n_iter_>=scene.max_iter),'target_limit_reached':bool(targets.n_iter_>=targets.max_iter),
      'scene_evaluation':scenes,'target_evaluation':totals,'synthetic_ood':ood,'frames':details}
    with a.report.open('x',encoding='utf-8') as f:json.dump(report,f,ensure_ascii=False,indent=2);f.write('\n')
    print(json.dumps({k:v for k,v in report.items() if k!='frames'},ensure_ascii=False,indent=2))


if __name__=='__main__':main()
