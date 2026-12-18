#!/usr/bin/env python3
"""Compare local JVM icon implementation with training Python on development frames.

This measures numerical/scan agreement, not safety, generalization or Android runtime.
Requires numpy, Pillow, sklearn and a JDK. Nothing is uploaded or saved in Git.
"""
import argparse
import json
from pathlib import Path
import subprocess
import tempfile
import numpy as np
from PIL import Image
import train_icon_probe as t

ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT/'asylum_helper_apk/src/ru/doublejoy/asylumhelper/ExperimentalIconDetector.java'
CLI = ROOT/'scripts/tests/IconProbeCli.java'
ASSET = ROOT/'asylum_helper_apk/assets/experimental_stats_icon.bin'

class NumpyModel:
    def __init__(self, path):
        with np.load(path, allow_pickle=False) as z:
            self.w0=z['w0']; self.b0=z['b0']; self.w1=z['w1']; self.b1=z['b1']
    def predict_proba(self, x):
        z=(np.maximum(x@self.w0+self.b0,0)@self.w1+self.b1).reshape(-1)
        p=1/(1+np.exp(-np.clip(z,-80,80)))
        return np.stack([1-p,p],axis=1)


def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('--weights',type=Path,required=True)
    p.add_argument('--manifest',type=Path,action='append',required=True)
    p.add_argument('--images',type=Path,action='append',required=True)
    p.add_argument('--output',type=Path,required=True)
    a=p.parse_args()
    if len(a.manifest)!=len(a.images) or a.output.exists():raise ValueError('Need matching inputs and new output')
    model=NumpyModel(a.weights); results=[]
    with tempfile.TemporaryDirectory(prefix='helper-icon-parity-') as tmp:
        td=Path(tmp); classes=td/'classes'; classes.mkdir()
        subprocess.run(['javac','-encoding','UTF-8','-source','8','-target','8','-d',str(classes),str(SOURCE),str(CLI)],check=True)
        for manifest,images in zip(a.manifest,a.images):
            for name,sha,group,im,boxes in t.load(manifest,images):
                # Identical decoded pixel buffer on both sides (PNG avoids JPEG decoder differences).
                path=td/'frame.png'; im.save(path)
                py=t.scan(model,im)
                proc=subprocess.run(['java','-cp',str(classes),'ru.doublejoy.asylumhelper.IconProbeCli',str(ASSET),str(path)],text=True,capture_output=True,check=True)
                lines=proc.stdout.strip().splitlines(); windows=int(lines[0].split()[1]); truncated=lines[0].endswith('true')
                j=[]
                for line in lines[1:]:
                    x,y,side,score=line.split();x=int(x);y=int(y);side=int(side)
                    j.append(((x,y,x+side,y+side),float(score)))
                py_boxes=[list(b) for b,_ in py]; j_boxes=[list(b) for b,_ in j]
                if truncated: raise RuntimeError('Candidate cap reached')
                exact=py_boxes==j_boxes
                tp=bool(boxes and any(t.iou(b,boxes[0])>=.3 for b,_ in j))
                fp=len(j)-(1 if tp else 0)
                results.append({'image':name,'group':group,'expected_icon':bool(boxes),'matched':tp,
                                'false_detections':fp,'windows':windows,'python_boxes':py_boxes,'java_boxes':j_boxes,
                                'boxes_exact':exact,'python_best':round(py[0][1],7) if py else None,
                                'java_best':round(j[0][1],7) if j else None})
    totals={'frames':len(results),'identical_boxes_frames':sum(x['boxes_exact'] for x in results),
            'positive_matched':sum(x['matched'] for x in results),
            'positive_frames':sum(x['expected_icon'] for x in results),
            'negative_frames':sum(not x['expected_icon'] for x in results),
            'negative_frames_with_false_detection':sum(not x['expected_icon'] and x['false_detections']>0 for x in results),
            'false_detections':sum(x['false_detections'] for x in results)}
    report={'warning':'Development frames already used for tuning; not an independent test, not Android runtime, not safe for taps.',
            'totals':totals,'frames':results}
    a.output.write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
    print(json.dumps(totals,ensure_ascii=False,indent=2))
    for item in results:
        if not item['boxes_exact']:print('Numerical mismatch:',item['image'],item['python_boxes'],item['java_boxes'])

if __name__=='__main__': main()
