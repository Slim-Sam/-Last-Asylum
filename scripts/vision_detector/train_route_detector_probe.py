#!/usr/bin/env python3
"""Read-only three-class sliding-window neural detector research.

Only use the explicitly reviewed three-target annotations in this manifest.
Not a general detector, not OCR, and never authorization for game actions.
The held-out screenshots are correlated with training and not independent.
"""
import argparse
from collections import Counter
import hashlib
import io
import json
import math
from pathlib import Path, PurePosixPath
import random
import zipfile

import numpy as np
from PIL import Image, ImageEnhance
from sklearn.neural_network import MLPClassifier

CLASSES = ('stats_chart', 'equipment_info', 'equipment_slot')
SIZE = 16
WIDTH = 360
SCALES = (.045, .055, .065, .075, .10, .125, .15, .18)
THRESHOLD = 0.99  # Fixed before seeing the held-out detection results.
IOU_MATCH = 0.30
SEED = 6031


def valid_name(name, nested):
    if not isinstance(name, str) or not name or '\\' in name or name.startswith('/'):
        raise ValueError('invalid source name')
    if any(s in ('', '.', '..') for s in name.split('/')):
        raise ValueError('unsafe source name')
    if not nested and len(PurePosixPath(name).parts) != 1:
        raise ValueError('phone source must be a basename')


def load(manifest, phone, previous, queue):
    if manifest.get('format') != 'route-three-target-detection-v1' or manifest.get('classes') != list(CLASSES):
        raise ValueError('invalid manifest format or classes')
    result, seen = [], set()
    with zipfile.ZipFile(previous) as old, zipfile.ZipFile(queue) as new:
        for row in manifest['samples']:
            source, name = row['source'], row['image']
            if source not in ('phone', 'previous_archive', 'queue_archive'):
                raise ValueError('unknown source')
            valid_name(name, source != 'phone')
            if row['split'] not in ('train', 'holdout') or row['review_scope'] != 'all_three_target_classes':
                raise ValueError('frame needs explicit reviewed three-class scope')
            if source == 'phone':
                root = phone.resolve()
                path = (root / name).resolve()
                if path.parent != root:
                    raise ValueError('source escapes directory')
                blob = path.read_bytes()
            else:
                z = old if source == 'previous_archive' else new
                items = [i for i in z.infolist() if i.filename == name]
                if len(items) != 1 or items[0].file_size > 30_000_000:
                    raise ValueError('invalid archive image')
                blob = z.read(items[0])
            digest = hashlib.sha256(blob).hexdigest()
            if digest != row['sha256'] or digest in seen:
                raise ValueError('hash mismatch or duplicate source frame')
            seen.add(digest)
            with Image.open(io.BytesIO(blob)) as decoded:
                im = decoded.convert('RGB')
            resized_h = max(1, round(im.height * WIDTH / im.width))
            im = im.resize((WIDTH, resized_h), Image.Resampling.BILINEAR)
            boxes = []
            for box in row['boxes']:
                cls, coords = box['class'], box['xyxy']
                if cls not in CLASSES or not isinstance(coords, list) or len(coords) != 4:
                    raise ValueError('invalid box')
                if any(isinstance(v, bool) or not isinstance(v, (float, int)) or not math.isfinite(v) for v in coords):
                    raise ValueError('invalid box coordinates')
                a,b,c,d=coords
                if not (0 <= a < c <= 1 and 0 <= b < d <= 1):
                    raise ValueError('box outside image')
                boxes.append((cls, (a*WIDTH,b*resized_h,c*WIDTH,d*resized_h)))
            result.append((row, im, boxes))
    if not any(r['split'] == 'train' for r, _, _ in result) or not any(r['split'] == 'holdout' for r, _, _ in result):
        raise ValueError('train and holdout frames required')
    return result


def intersection(a, b):
    return max(0, min(a[2],b[2])-max(a[0],b[0])) * max(0, min(a[3],b[3])-max(a[1],b[1]))


def iou(a, b):
    inter=intersection(a,b)
    area=(a[2]-a[0])*(a[3]-a[1])+(b[2]-b[0])*(b[3]-b[1])-inter
    return inter/area if area > 0 else 0


def feat(im, rect, rng=None):
    x,y,u,v=rect
    patch=im.crop((round(x),round(y),round(u),round(v))).resize((SIZE,SIZE),Image.Resampling.BILINEAR)
    if rng is not None:
        patch=ImageEnhance.Brightness(patch).enhance(rng.uniform(.85,1.15))
        patch=ImageEnhance.Contrast(patch).enhance(rng.uniform(.90,1.10))
    return np.asarray(patch,dtype=np.float32).reshape(-1)/255


def make_training(frames, positive_per_class=1200, negative_count=4000):
    if not frames or any(row.get('split')!='train' for row,_,_ in frames):
        raise ValueError('training must use reviewed train frames only')
    rng=random.Random(SEED)
    pool={c:[] for c in CLASSES}
    for _,im,boxes in frames:
        for cls,box in boxes:
            pool[cls].append((im,box))
    if any(not values for values in pool.values()):
        raise ValueError('every trained class needs annotated positives')
    features=[]; labels=[]
    for c,items in pool.items():
        for _ in range(positive_per_class):
            im,(x,y,u,v)=rng.choice(items)
            side=max(u-x,v-y)*rng.uniform(.92,1.18)
            cx=(x+u)/2+rng.uniform(-.08,.08)*(u-x)
            cy=(y+v)/2+rng.uniform(-.08,.08)*(v-y)
            features.append(feat(im,(cx-side/2,cy-side/2,cx+side/2,cy+side/2),rng));labels.append(c)
    # Negative windows are sampled ONLY on the explicitly reviewed train
    # frames and cannot overlap ANY of the three annotated target classes.
    made=0; attempts=0
    while made<negative_count and attempts<negative_count*50:
        attempts+=1
        _,im,boxes=rng.choice(frames)
        side=max(4,round(WIDTH*rng.choice(SCALES)*rng.uniform(.90,1.1)))
        if im.width <= side or im.height <= side: continue
        x=rng.randrange(0,im.width-side+1);y=rng.randrange(0,im.height-side+1)
        rect=(x,y,x+side,y+side)
        if any(intersection(rect,b)>0 for _,b in boxes):continue
        features.append(feat(im,rect,rng));labels.append('background');made+=1
    if made != negative_count:raise ValueError('could not sample reviewed background')
    return np.asarray(features,dtype=np.float32),np.asarray(labels),{c:len(v) for c,v in pool.items()}


def scan(model, im, threshold=THRESHOLD, max_boxes=150):
    found=[]; batch=[]; rects=[]; windows=0
    classes=list(model.classes_)
    def flush():
        nonlocal windows
        if not batch:return
        probs=model.predict_proba(np.asarray(batch,dtype=np.float32));windows+=len(batch)
        for box,p in zip(rects,probs):
            ix=int(np.argmax(p)); label=classes[ix]
            if label!='background' and p[ix]>=threshold:
                found.append((label,box,float(p[ix])))
        batch.clear();rects.clear()
    for fraction in SCALES:
        side=max(4,round(im.width*fraction));stride=max(3,round(side*.35))
        if side>im.height:continue
        for y in range(0,im.height-side+1,stride):
            for x in range(0,im.width-side+1,stride):
                rect=(x,y,x+side,y+side)
                batch.append(feat(im,rect));rects.append(rect)
                if len(batch)>=512:flush()
    flush()
    kept=[]
    for candidate in sorted(found,key=lambda item:-item[2]):
        label,box,_=candidate
        if all(label!=c or iou(box,existing)<.30 for c,existing,_ in kept):
            kept.append(candidate)
    truncated=len(kept)>max_boxes
    return kept[:max_boxes],windows,truncated


def mine_training_errors(frames, model, threshold=0.95, repeats=5):
    """Mine reviewed train frames only, never use held-out screenshots.

    Fully nonoverlapping predicted windows become backgrounds. Windows that
    overlap an annotated target by IoU >= .30 are used with its actual class.
    Ambiguous windows are ignored. All frames have been explicitly reviewed for
    the three targets; do not generalize this to the sparse route manifest.
    """
    if not frames or any(row.get('split')!='train' for row,_,_ in frames):
        raise ValueError('mining must use reviewed train frames only')
    rng=random.Random(SEED+1); features=[];labels=[];summary=Counter()
    for _,im,boxes in frames:
        found,_,_=scan(model,im,threshold=threshold,max_boxes=150)
        for label,rect,_ in found:
            overlaps=[(iou(rect,b),c) for c,b in boxes if intersection(rect,b)>0]
            if not overlaps:
                actual='background'
            else:
                best,c=max(overlaps)
                if best<IOU_MATCH or sum(score>=IOU_MATCH for score,_ in overlaps)!=1:continue
                actual=c
            if actual==label:continue
            summary[actual]+=1
            for _ in range(repeats):
                features.append(feat(im,rect,rng));labels.append(actual)
    return np.asarray(features,dtype=np.float32),np.asarray(labels),dict(summary)


def evaluate(frames, model):
    totals={c:{'ground_truth':0,'matched':0,'false_detections':0,'negative_frames':0,'negative_frames_with_detections':0} for c in CLASSES}
    reports=[]
    for row,im,boxes in frames:
        found,windows,truncated=scan(model,im)
        # A capped result cannot honestly be scored as if all candidates were seen.
        if truncated:raise RuntimeError('candidate cap reached; cannot report complete false positives')
        entry={'image':row['image'],'source':row['source'],'windows':windows,'classes':{}}
        for cls in CLASSES:
            truth=[b for c,b in boxes if c==cls]
            pred=[(b,s) for c,b,s in found if c==cls]
            unmatched=set(range(len(truth)));matches=0
            for b,_ in pred:
                choices=[(iou(b,truth[i]),i) for i in unmatched]
                if choices:
                    score,ix=max(choices)
                    if score>=IOU_MATCH:unmatched.remove(ix);matches+=1
            t=totals[cls];t['ground_truth']+=len(truth);t['matched']+=matches;t['false_detections']+=len(pred)-matches
            if not truth:
                t['negative_frames']+=1;t['negative_frames_with_detections']+=bool(pred)
            entry['classes'][cls]={'expected':len(truth),'matched':matches,'detections':len(pred),'false_detections':len(pred)-matches,
                                   'boxes':[{'xyxy_normalized':[round(b[0]/im.width,5),round(b[1]/im.height,5),round(b[2]/im.width,5),round(b[3]/im.height,5)],'score':round(s,6)} for b,s in pred]}
        reports.append(entry)
    return totals,reports


def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('--manifest',type=Path,default=Path(__file__).with_name('route_detection_manifest.json'))
    p.add_argument('--phone-dir',type=Path,required=True);p.add_argument('--previous-archive',type=Path,required=True);p.add_argument('--queue-archive',type=Path,required=True)
    p.add_argument('--weights',type=Path,required=True);p.add_argument('--report',type=Path,required=True)
    p.add_argument('--mining-rounds',type=int,choices=(0,1,2),default=2)
    a=p.parse_args()
    if a.weights.suffix!='.npz' or a.report.suffix!='.json' or a.weights.exists() or a.report.exists():p.error('outputs must be new .npz and .json files')
    manifest=json.loads(a.manifest.read_text(encoding='utf-8')); frames=load(manifest,a.phone_dir,a.previous_archive,a.queue_archive)
    train=[r for r in frames if r[0]['split']=='train']; test=[r for r in frames if r[0]['split']=='holdout']
    x,y,pool=make_training(train)
    model=MLPClassifier(hidden_layer_sizes=(48,),activation='relu',solver='adam',batch_size=128,learning_rate_init=.001,max_iter=150,random_state=SEED,tol=.0001,n_iter_no_change=15,early_stopping=False)
    model.fit(x,y)
    mined=[]
    for _ in range(a.mining_rounds):
        hard_x,hard_y,round_counts=mine_training_errors(train,model)
        mined.append(round_counts)
        if not len(hard_y):break
        x=np.concatenate((x,hard_x),axis=0);y=np.concatenate((y,hard_y),axis=0)
        model.fit(x,y)
    totals,details=evaluate(test,model)
    weights={'classes':np.asarray(model.classes_),'size':np.asarray([SIZE],dtype=np.int32),'w0':model.coefs_[0].astype(np.float32),'b0':model.intercepts_[0].astype(np.float32),'w1':model.coefs_[1].astype(np.float32),'b1':model.intercepts_[1].astype(np.float32)}
    a.weights.parent.mkdir(parents=True,exist_ok=True);a.report.parent.mkdir(parents=True,exist_ok=True)
    with a.weights.open('xb') as f:np.savez_compressed(f,**weights)
    with np.load(a.weights,allow_pickle=False) as saved:
        if set(saved.files)!=set(weights) or any(not np.array_equal(saved[k],v) for k,v in weights.items()):raise ValueError('weights failed round trip')
    report={'warning':'READ ONLY: related player/sessions; not independent, not action permission. Approximate labels; 3 classes only.',
            'manifest_sha256':hashlib.sha256(a.manifest.read_bytes()).hexdigest(),'weight_sha256':hashlib.sha256(a.weights.read_bytes()).hexdigest(),
            'threshold':THRESHOLD,'iou_match':IOU_MATCH,'resized_width':WIDTH,'scales':SCALES,'train_frames':len(train),'holdout_frames':len(test),'training_original_boxes':pool,
            'training_crops':len(y),'mining_rounds_requested':a.mining_rounds,'hard_negative_mining_train_only':mined,'hard_example_augmentations':5,'iterations':int(model.n_iter_),'iteration_limit_reached':bool(model.n_iter_>=model.max_iter),'final_loss':float(model.loss_),
            'totals':totals,'frames':details}
    with a.report.open('x',encoding='utf-8') as f:json.dump(report,f,ensure_ascii=False,indent=2);f.write('\n')
    print(json.dumps({k:v for k,v in report.items() if k!='frames'},ensure_ascii=False,indent=2))


if __name__=='__main__':main()
