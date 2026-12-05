#!/usr/bin/env python3
"""Create approximate 720px/JPEG-85 development frames, NOT real Android capture."""
import argparse
import hashlib
import json
import math
from pathlib import Path
from PIL import Image


def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('--manifest',type=Path,required=True); p.add_argument('--images',type=Path,required=True)
    p.add_argument('--output',type=Path,required=True); a=p.parse_args()
    if a.output.exists():raise FileExistsError(a.output)
    data=json.loads(a.manifest.read_text(encoding='utf-8'))
    seen=set()
    for row in data['samples']:
        name=row['image']
        if Path(name).name!=name or name in seen:raise ValueError('Invalid or duplicate file name')
        seen.add(name); path=a.images/name
        if hashlib.sha256(path.read_bytes()).hexdigest()!=row['sha256']:raise ValueError('Input checksum mismatch')
    a.output.mkdir(parents=True)
    for row in data['samples']:
        with Image.open(a.images/row['image']) as original:
            im=original.convert('RGB')
        w,h=im.size;k=min(1,720/w)
        sw=max(2,(math.floor(w*k+.5)//2)*2);sh=max(2,(math.floor(h*k+.5)//2)*2)
        im=im.resize((sw,sh),Image.Resampling.BILINEAR)
        path=a.output/row['image'];im.save(path,format='JPEG',quality=85)
        row['sha256']=hashlib.sha256(path.read_bytes()).hexdigest()
    (a.output/'manifest.json').write_text(json.dumps(data,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
    print('Simulated',len(data['samples']),'frames; not a device test')

if __name__=='__main__':main()
