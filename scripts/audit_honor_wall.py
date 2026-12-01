import sys,struct,collections
from pathlib import Path
sys.path.insert(0,str(Path(__file__).resolve().parent));from lua54_dump import parse_main
if len(sys.argv) != 2:
 raise SystemExit('Usage: python audit_honor_wall.py /path/to/HonorWall.luac')
const,code=parse_main(sys.argv[1])
# Specific to client 1.0.124: skip optional createtable branch and stop before runtime metatables.
if len(code)//4 < 18428 or 'levelBenefit' not in const:
 raise ValueError('Unexpected HonorWall format')
r={};ts=[]
def reg(i):
 if i not in r:raise ValueError(f'undefined R{i}')
 return r[i]
for pc in list(range(801))+list(range(810,18428)):
 w=struct.unpack_from('<I',code,pc*4)[0];op=w&127;a=(w>>7)&255;k=w>>15&1;b=w>>16&255;c=w>>24&255;bx=w>>15&131071
 try:
  if op==0:r[a]=reg(b)
  elif op in (1,2):r[a]=bx-65535
  elif op==3:r[a]=const[bx]
  elif op==5:r[a]=False
  elif op==7:r[a]=True
  elif op==19:r[a]={};ts.append((pc,r[a]))
  elif op==12:r[a]=reg(b)[reg(c)]
  elif op==13:r[a]=reg(b)[c]
  elif op==16:reg(a)[reg(b)]=const[c] if k else reg(c)
  elif op==17:reg(a)[b]=const[c] if k else reg(c)
  elif op==18:reg(a)[const[b]]=const[c] if k else reg(c)
  elif op==78:
   if k or b==0:raise ValueError('setlist flags')
   for j in range(1,b+1):reg(a)[c+j]=reg(a+j)
  elif op in (81,82):pass
  else:raise ValueError('unsupported opcode '+str(op))
 except Exception as e:raise RuntimeError(f'pc={pc} op={op} a={a} b={b} c={c} k={k}: {e}') from e

assert len(r[161]) == 600
for level in (1, 18, 108, 113, 600):
    row = r[161][str(level)]
    print(level, row)
print('600 records recovered; missing fields use default:', r[162])
