#!/usr/bin/env python3
"""Check exported NumPy weights against the recorded sklearn dev evaluation.

Numerical parity is NOT independent model validation or Android testing.
"""
import argparse
import hashlib
import json
from pathlib import Path

import train_hero_entry_probe as h
from inspect_hero_entry_probe import NumericModel


def compare(scenes,totals,frames,expected):
    if scenes!=expected['scene_evaluation'] or totals!=expected['target_evaluation'] or len(frames)!=len(expected['frames']):raise ValueError('evaluation totals mismatch')
    errors=[];boxes=0
    for a,b in zip(frames,expected['frames']):
        for key in ('image','source','scene_expected','scene_predicted','scene_accepted','windows'):
            if a[key]!=b[key]:raise ValueError('frame/scene mismatch')
        errors.append(abs(a['scene_score']-b['scene_score']))
        for cls in h.TARGETS:
            x,y=a['classes'][cls],b['classes'][cls]
            if any(x[k]!=y[k] for k in ('expected','matched','detections','false_detections')) or len(x['boxes'])!=len(y['boxes']):raise ValueError('detection counts mismatch')
            for u,v in zip(x['boxes'],y['boxes']):
                if u['xyxy_normalized']!=v['xyxy_normalized']:raise ValueError('detection coordinates mismatch')
                errors.append(abs(u['score']-v['score']));boxes+=1
    error=max(errors,default=0.)
    if error>0.00001:raise ValueError('probability mismatch')
    return len(frames),boxes,error


def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('--manifest',type=Path,default=Path(__file__).with_name('hero_entry_manifest.json'))
    for flag in ('phone-dir','previous-archive','queue-archive','video1-frames','video2-frames','scene-weights','target-weights','reference-report'):p.add_argument('--'+flag,type=Path,required=True)
    a=p.parse_args();report=json.loads(a.reference_report.read_text(encoding='utf-8'))
    for path,key in ((a.manifest,'manifest_sha256'),(a.scene_weights,'scene_weight_sha256'),(a.target_weights,'target_weight_sha256')):
        if hashlib.sha256(path.read_bytes()).hexdigest()!=report[key]:raise ValueError('manifest or model hash mismatch')
    data=json.loads(a.manifest.read_text(encoding='utf-8'));frames=h.read_frames(data,a.phone_dir,a.previous_archive,a.queue_archive,a.video1_frames,a.video2_frames)
    held=[x for x in frames if x[0]['split']=='holdout']
    scenes,totals,details=h.evaluate(NumericModel(a.target_weights,'targets'),NumericModel(a.scene_weights,'scene'),held)
    n,boxes,error=compare(scenes,totals,details,report)
    print(f'Numeric parity: {n} frames, {boxes} candidate boxes, max score difference {error:.8f}. Not independent validation or Android testing.')


if __name__=='__main__':main()
