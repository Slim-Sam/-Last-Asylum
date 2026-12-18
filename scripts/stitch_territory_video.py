#!/usr/bin/env python3
"""Research recipe for the 1.0.38 territory video. Needs numpy, opencv-python-headless,
Pillow, imageio-ffmpeg. Extract original seven MP4s first; pass their parent folder.
Writes sampled frames, an unlabelled panorama and registration metadata into --work.
Uses SIFT, RANSAC scale/translation and maximum-confidence spanning tree.
No generative fill, no guarantee of complete coverage or metric accuracy.
Sampling intervals and masks are specific to this recording; not a generic navigator.
"""
from pathlib import Path
import json,subprocess,math,heapq
import cv2,numpy as np
import imageio_ffmpeg
import argparse
parser=argparse.ArgumentParser(description="Research panorama from this territory video, not an app navigation model")
parser.add_argument('--video-root',type=Path,required=True,help='Directory containing extracted MP4 files in subfolders')
parser.add_argument('--work',type=Path,required=True,help='Scratch directory, keep out of Git')
parser.add_argument('--manifest',type=Path,default=Path('helper_data/reviews/Обзор_территории_видео_1.0.38.json'))
args=parser.parse_args();root=args.video_root;work=args.work;work.mkdir(parents=True,exist_ok=True);records=[]
for row in json.load(open(args.manifest))['timeline']:
 f=next(root.glob('*/videos/'+row['file']));d=work/f"dense{row['part']}";d.mkdir(exist_ok=True)
 if not list(d.glob('*.jpg')):subprocess.run([imageio_ffmpeg.get_ffmpeg_exe(),'-v','error','-i',str(f),'-vf','fps=2','-q:v','2',str(d/'%03d.jpg')],check=True)
 for j,p in enumerate(sorted(d.glob('*.jpg'))):
  t=row['offset']+j*.5
  if 7<=t<=29 or 60<=t<=105:records.append(dict(path=str(p),t=t,part=row['part']))
cv2.setNumThreads(2);sift=cv2.SIFT_create(nfeatures=2500);ims=[];kps=[];des=[]
for r in records:
 im=cv2.imread(r['path']);h,w=im.shape[:2];mask=np.zeros((h,w),np.uint8);mask[int(.16*h):int(.80*h),int(.15*w):int(.82*w)]=255
 # Exclude fixed side widgets that intrude into the scene.
 mask[int(.16*h):int(.42*h),int(.70*w):]=0
 kp,de=sift.detectAndCompute(cv2.cvtColor(im,cv2.COLOR_BGR2GRAY),mask);ims.append(im);kps.append(kp);des.append(de)
print('frames',len(ims),flush=True)
matcher=cv2.BFMatcher();edges=[]
for i in range(len(ims)):
 for j in range(i+1,len(ims)):
  if abs(records[i]['t']-records[j]['t'])>5 and (i%4 or j%4):continue
  matches=matcher.knnMatch(des[i],des[j],k=2);good=[a for a,b in matches if a.distance<.74*b.distance]
  if len(good)<16:continue
  p=np.float32([kps[i][m.queryIdx].pt for m in good]);q=np.float32([kps[j][m.trainIdx].pt for m in good]);M,inl=cv2.estimateAffinePartial2D(p,q,method=cv2.RANSAC,ransacReprojThreshold=2.5,maxIters=1500)
  if M is None:continue
  ok=inl.ravel().astype(bool);n=int(ok.sum());scale=np.hypot(M[0,0],M[1,0]);angle=np.degrees(np.arctan2(M[1,0],M[0,0]))
  if n<16 or n/len(good)<.3 or abs(angle)>1.5 or not .4<scale<2.5:continue
  # Match a translation + positive uniform scale (camera keeps orientation).
  pp=p[ok];qq=q[ok];pc=pp-pp.mean(0);qc=qq-qq.mean(0);sc=float((pc*qc).sum()/(pc*pc).sum());tr=qq.mean(0)-sc*pp.mean(0)
  err=np.linalg.norm(pp*sc+tr-qq,axis=1);keep=err<3
  if keep.sum()<16:continue
  if abs(sc-1)<.008 and np.linalg.norm(tr)<8:
   valid=(cv2.cvtColor(ims[i],cv2.COLOR_BGR2GRAY).astype(float)-cv2.cvtColor(ims[j],cv2.COLOR_BGR2GRAY))
   if np.mean(np.abs(valid)[mask>0])>12:continue
  if np.ptp(pp[keep,0])<110 or np.ptp(pp[keep,1])<180:continue
  edges.append(dict(i=i,j=j,n=int(keep.sum()),scale=sc,tx=float(tr[0]),ty=float(tr[1]),p=pp[keep].tolist(),q=qq[keep].tolist()))
print('edges',len(edges),flush=True)
# Maximum confidence spanning tree anchored near central territory, not a screen edge.
ref=min(range(len(records)),key=lambda i:abs(records[i]['t']-75));adj=[[]for _ in records]
for e in edges:
 i,j=e['i'],e['j'];M=np.array([[e['scale'],0,e['tx']],[0,e['scale'],e['ty']],[0,0,1.]])
 adj[i].append((j,M,e['n']));adj[j].append((i,np.linalg.inv(M),e['n']))
T={ref:np.eye(3)};queue=[]
for j,M,n in adj[ref]:heapq.heappush(queue,(-n,ref,j,M.tolist()))
while queue:
 _,i,j,M=heapq.heappop(queue)
 if j in T:continue
 T[j]=T[i]@np.linalg.inv(np.array(M))
 for k,A,n in adj[j]:
  if k not in T:heapq.heappush(queue,(-n,j,k,A.tolist()))
print('connected',len(T),'of',len(ims),flush=True)
# Fixed HUD not part of terrain. Crop to safe interior with feathered edges.
polys=[]
for i in T:
 im=ims[i];h,w=im.shape[:2];p=np.array([[.07*w,.16*h],[.91*w,.16*h],[.91*w,.86*h],[.07*w,.86*h]])
 polys.append(p@T[i][:2,:2].T+T[i][:2,2])
allp=np.concatenate(polys);lo=allp.min(0);hi=allp.max(0);size=hi-lo
factor=min(1.5,6500/max(size));width,height=np.ceil(size*factor).astype(int)+4
print('canvas',width,height,flush=True)
canvas=np.zeros((height,width,3),np.uint8);best=np.zeros((height,width),np.float32)
shift=np.array([[factor,0,-lo[0]*factor+2],[0,factor,-lo[1]*factor+2],[0,0,1.]])
for i in T:
 im=ims[i];h,w=im.shape[:2];mask=np.zeros((h,w),np.uint8);mask[int(.16*h):int(.80*h),int(.15*w):int(.82*w)]=255;mask[int(.16*h):int(.42*h),int(.70*w):]=0
 feather=cv2.distanceTransform(mask,cv2.DIST_L2,3);feather=np.minimum(feather/80,1)
 # Prefer higher-resolution (zoomed-in) observations; modest edge feathering.
 quality=feather/(T[i][0,0]**.5)
 A=(shift@T[i])[:2];warped=cv2.warpAffine(im,A,(width,height));score=cv2.warpAffine(quality,A,(width,height));take=score>best;canvas[take]=warped[take];best[take]=score[take]
canvas[best==0]=(30,35,40)
cv2.imwrite(str(work/'panorama.png'),canvas)
(work/'registration.json').write_text(json.dumps(dict(records=records,reference=ref,connected=sorted(T),edges=[{k:v for k,v in e.items()if k not in ['p','q']}for e in edges],transforms={str(i):t.tolist()for i,t in T.items()},canvas=[int(width),int(height)]),indent=2))
print('DONE',flush=True)
