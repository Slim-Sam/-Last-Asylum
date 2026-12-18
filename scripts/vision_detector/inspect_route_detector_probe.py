#!/usr/bin/env python3
"""Offline inspection with the experimental 3-class model. NEVER tap or act.

Output is a list of candidate boxes, not proof of a screen, object, identity,
safety, or absence. Designed for local research images, not Android runtime.
"""
import argparse
import hashlib
import io
import json
from pathlib import Path
import zipfile

import numpy as np
from PIL import Image
import train_route_detector_probe as t


class NumericModel:
    def __init__(self, path):
        path=Path(path)
        if path.stat().st_size > 2_000_000:raise ValueError('weights file too large')
        with zipfile.ZipFile(path) as z:
            infos=z.infolist()
            expected={'classes.npy','size.npy','w0.npy','b0.npy','w1.npy','b1.npy'}
            if {i.filename for i in infos}!=expected or len(infos)!=len(expected) or sum(i.file_size for i in infos)>3_000_000:
                raise ValueError('unexpected weight entries')
        with np.load(path,allow_pickle=False) as data:
            self.classes_=data['classes'].copy();self.w0=data['w0'].copy();self.b0=data['b0'].copy();self.w1=data['w1'].copy();self.b1=data['b1'].copy();size=data['size'].copy()
        if list(size)!=[t.SIZE] or set(map(str,self.classes_))!=set(t.CLASSES)|{'background'} or len(self.classes_)!=4:
            raise ValueError('invalid classes or size')
        for array,shape in [(self.w0,(768,48)),(self.b0,(48,)),(self.w1,(48,4)),(self.b1,(4,))]:
            if array.shape!=shape or array.dtype.kind!='f' or not np.isfinite(array).all() or np.max(np.abs(array))>1000:
                raise ValueError('invalid numeric model')

    def predict_proba(self, x):
        h=np.maximum(x @ self.w0+self.b0,0)
        logits=h @ self.w1+self.b1
        logits-=logits.max(axis=1,keepdims=True)
        p=np.exp(logits);return p/p.sum(axis=1,keepdims=True)


def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('--image',type=Path,required=True);p.add_argument('--weights',type=Path,required=True);p.add_argument('--report',type=Path,required=True)
    a=p.parse_args()
    if a.report.exists() or a.report.suffix!='.json':p.error('report must be a new .json file')
    model=NumericModel(a.weights)
    if a.image.stat().st_size>30_000_000:raise ValueError('image file too large')
    blob=a.image.read_bytes()
    if len(blob)>30_000_000:raise ValueError('image file too large')
    # The bytes analysed are exactly the bytes hashed in the report.
    with Image.open(io.BytesIO(blob)) as im:
        height=round(im.height*t.WIDTH/im.width) if im.width else 0
        if im.width*im.height>20_000_000 or im.width<40 or im.height<40 or not 40<=height<=2000:
            raise ValueError('invalid image size or aspect ratio')
        frame=im.convert('RGB').resize((t.WIDTH,height),Image.Resampling.BILINEAR)
    found,windows,truncated=t.scan(model,frame)
    report={'warning':'EXPERIMENTAL ONLY: false positives and missed objects; not screen recognition, not unknown detection, never use for actions.',
            'image_sha256':hashlib.sha256(blob).hexdigest(),'weight_sha256':hashlib.sha256(a.weights.read_bytes()).hexdigest(),
            'threshold':t.THRESHOLD,'windows':windows,'truncated':truncated,
            'candidates':[{'class':c,'xyxy_normalized':[round(b[0]/frame.width,5),round(b[1]/frame.height,5),round(b[2]/frame.width,5),round(b[3]/frame.height,5)],'score':round(s,6)} for c,b,s in found]}
    a.report.parent.mkdir(parents=True,exist_ok=True)
    with a.report.open('x',encoding='utf-8') as f:json.dump(report,f,ensure_ascii=False,indent=2);f.write('\n')
    print(json.dumps(report,ensure_ascii=False,indent=2))


if __name__=='__main__':main()
