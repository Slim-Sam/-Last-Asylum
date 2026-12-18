# Глобальная склейка всех кадров трёх обходов 14.12: соседние кадры одного обхода (полная ширина, сдвиг>4)
# + одноимённые клетки разных обходов (маска без интерфейса). Надёжная МНК с отбрасыванием худших связей.
import cv2, numpy as np, glob, re, json, os, itertools
from common import RUNS, BLD, DATA
full=np.zeros((1280,720),np.uint8); full[150:1060,:]=255
core=np.zeros((1280,720),np.uint8); core[180:1030,110:600]=255
sift=cv2.SIFT_create(5000); bf=cv2.BFMatcher(); _c={}
def F(p,m):
    k=(p,m)
    if k not in _c: _c[k]=sift.detectAndCompute(cv2.imread(p,0),full if m=='full' else core)
    return _c[k]
def clusters(a,b,m,minshift):
    ka,da=F(a,m); kb,db=F(b,m)
    if da is None or db is None or len(da)<5 or len(db)<5: return []
    mm=bf.knnMatch(da,db,k=2); g=[x for x,*y in mm if y and x.distance<0.8*y[0].distance]
    d=np.array([np.subtract(ka[x.queryIdx].pt,kb[x.trainIdx].pt) for x in g]).reshape(-1,2)
    d=d[np.linalg.norm(d,axis=1)>minshift]; out=[]
    while len(d)>=6 and len(out)<2:
        bn=0
        for c in d:
            inl=np.linalg.norm(d-c,axis=1)<5
            if inl.sum()>bn: bn=int(inl.sum()); bi=inl
        out.append((bn,d[bi].mean(0))); d=d[~bi]
    return out
fr={}
for ri,R in enumerate(RUNS):
    for p in glob.glob(f'{BLD}/{R}/screens/city_r*.jpg'):
        r,c=map(int,re.findall(r'city_r(\d+)_c(\d+)',p)[0]); fr[(ri,r,c)]=p
keys=sorted(fr); idx={k:i for i,k in enumerate(keys)}
links=[]
def add(a,b,m,ms):
    cl=clusters(fr[a],fr[b],m,ms)
    if not cl: return
    n1,d1=cl[0]; n2=cl[1][0] if len(cl)>1 else 0
    if n1>=20 and n1>=1.6*n2: links.append([a,b,d1,n1])
for a,b in itertools.combinations(keys,2):
    if a[0]==b[0] and abs(a[1]-b[1])<=1 and abs(a[2]-b[2])<=1: add(a,b,'full',4)
    elif a[0]!=b[0] and a[1:]==b[1:]: add(a,b,'core',-1)
print('links',len(links))
def solve(L):
    A=[];B=[];W=[]
    for a,b,d,n in L:
        row=np.zeros(len(keys)); row[idx[b]]=1; row[idx[a]]=-1; A.append(row); B.append(d); W.append(np.sqrt(min(n,300)))
    row=np.zeros(len(keys)); row[idx[(0,1,1)]]=1; A.append(row); B.append(np.zeros(2)); W.append(100.)
    A=np.array(A)*np.array(W)[:,None]; B=np.array(B)*np.array(W)[:,None]
    P,res,rank,_=np.linalg.lstsq(A,B,rcond=None); return P,rank
while True:
    P,rank=solve(links)
    e=[np.linalg.norm(P[idx[b]]-P[idx[a]]-d) for a,b,d,n in links]; i=int(np.argmax(e))
    if e[i]<8: break
    print('drop',links[i][0],links[i][1],np.round(links[i][2]),links[i][3],'err',round(e[i]))
    links.pop(i)
# какие кадры не связаны
import collections
adj=collections.defaultdict(set)
for a,b,_,_ in links: adj[a].add(b); adj[b].add(a)
seen={(0,1,1)}; st=[(0,1,1)]
while st:
    k=st.pop()
    for j in adj[k]:
        if j not in seen: seen.add(j); st.append(j)
out={fr[k]:dict(key=list(k),pos=P[idx[k]].round(1).tolist()) for k in keys if k in seen}
print('connected',len(seen),'of',len(keys),'missing',[k for k in keys if k not in seen])
for k in keys:
    if k in seen: print(k,P[idx[k]].round())
json.dump({k.replace(BLD,'{BLD}'):v for k,v in out.items()},open(DATA/'frames_pos.json','w'),indent=0)
