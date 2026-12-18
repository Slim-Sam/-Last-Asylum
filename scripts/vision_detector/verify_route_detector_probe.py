#!/usr/bin/env python3
"""Re-run a recorded development evaluation with exported numeric weights.

This checks local numeric/scan parity, NOT model accuracy or Android runtime.
"""
import argparse
import hashlib
import json
from pathlib import Path

from inspect_route_detector_probe import NumericModel
import train_route_detector_probe as t


def compare(actual_totals, actual_frames, recorded):
    if actual_totals != recorded['totals'] or len(actual_frames)!=len(recorded['frames']):
        raise ValueError('totals or frame count mismatch')
    comparisons=0;max_error=0.0
    for actual, expected in zip(actual_frames,recorded['frames']):
        if actual['image']!=expected['image'] or actual['source']!=expected['source'] or actual['windows']!=expected['windows']:
            raise ValueError('frame mismatch')
        for cls in t.CLASSES:
            a,e=actual['classes'][cls],expected['classes'][cls]
            if any(a[k]!=e[k] for k in ('expected','matched','detections','false_detections')) or len(a['boxes'])!=len(e['boxes']):
                raise ValueError('detection counts mismatch')
            for x,y in zip(a['boxes'],e['boxes']):
                if x['xyxy_normalized']!=y['xyxy_normalized']:raise ValueError('detection box mismatch')
                err=abs(x['score']-y['score']);max_error=max(max_error,err);comparisons+=1
                if err>0.00001:raise ValueError('detection score mismatch')
    return comparisons,max_error


def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('--manifest',type=Path,default=Path(__file__).with_name('route_detection_manifest.json'))
    p.add_argument('--phone-dir',type=Path,required=True);p.add_argument('--previous-archive',type=Path,required=True);p.add_argument('--queue-archive',type=Path,required=True)
    p.add_argument('--weights',type=Path,required=True);p.add_argument('--reference-report',type=Path,required=True)
    a=p.parse_args()
    report=json.loads(a.reference_report.read_text(encoding='utf-8'))
    if hashlib.sha256(a.weights.read_bytes()).hexdigest()!=report['weight_sha256'] or hashlib.sha256(a.manifest.read_bytes()).hexdigest()!=report['manifest_sha256']:
        raise ValueError('weight or manifest hash mismatch')
    frames=t.load(json.loads(a.manifest.read_text(encoding='utf-8')),a.phone_dir,a.previous_archive,a.queue_archive)
    heldout=[f for f in frames if f[0]['split']=='holdout']
    totals,details=t.evaluate(heldout,NumericModel(a.weights))
    count,error=compare(totals,details,report)
    print(f'Numeric export parity: {len(details)} frames, {count} candidate boxes, max score difference {error:.8f}. Not an independent test or Android validation.')


if __name__=='__main__':main()
