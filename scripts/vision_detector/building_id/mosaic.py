import json, numpy as np
from PIL import Image
from common import load, WORK
d=load('frames_pos.json')
X0,X1,Y0,Y1=100,610,165,1045   # без интерфейса
items=[(v['key'],k,np.array(v['pos'])) for k,v in d.items()]
mn=np.min([p for _,_,p in items],axis=0)
W=int(max(p[0] for *_,p in items)-mn[0])+720; H=int(max(p[1] for *_,p in items)-mn[1])+1280
acc=np.zeros((H,W,3),np.float32); wsum=np.zeros((H,W,1),np.float32)
yy,xx=np.mgrid[Y0:Y1,X0:X1]; wt=(np.minimum(np.minimum(xx-X0,X1-xx),np.minimum(yy-Y0,Y1-yy))+1.0)[...,None]
for key,f,p in sorted(items):
    if key[0]!=0: continue
    im=np.asarray(Image.open(f).convert('RGB'),np.float32)[Y0:Y1,X0:X1]
    ox,oy=int(round(p[0]-mn[0]))+X0,int(round(p[1]-mn[1]))+Y0
    acc[oy:oy+Y1-Y0,ox:ox+X1-X0]+=im*wt; wsum[oy:oy+Y1-Y0,ox:ox+X1-X0]+=wt
M=(acc/np.maximum(wsum,1e-3)).clip(0,255).astype(np.uint8)
Image.fromarray(M).save(WORK/'mosaic.jpg',quality=88); print(M.shape,'offset',mn)
Image.fromarray(M).resize((W//2,H//2)).save(WORK/'mosaic_half.jpg',quality=82)
