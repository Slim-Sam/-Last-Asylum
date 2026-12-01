import sys,re,collections
from pathlib import Path
name=sys.argv[1];part=int(sys.argv[2]) if len(sys.argv)>2 else 0
root=Path(sys.argv[3]) if len(sys.argv)>3 else Path('/tmp/la/cache/raw')
p=root / ('gamedata_basedb_f_ru.assetbundles__'+name+'.txt')
lines=p.read_text().splitlines();assert lines[0]=='local data = {' and lines[-1]=='}return data'
patterns={
'UavLevel':re.compile(r'^\s*\["(\d+)"\] = \{\s*\["id"\] = (\d+),\s*\["skillName"\] = "((?:\\.|[^"\\])*)",\s*\["skillDes"\] = "((?:\\.|[^"\\])*)",\},$'),
'UavAdvance':re.compile(r'^\s*\["(\d+)"\] = \{\s*\["id"\] = (\d+),\s*\["Title"\] = "((?:\\.|[^"\\])*)",\s*\["Description1"\] = "((?:\\.|[^"\\])*)",(?:\s*\["Description2"\] = "((?:\\.|[^"\\])*)",)?\},$'),
'SlgArmyAttr':re.compile(r'^\s*\["(\d+)"\] = \{\s*\["id"\] = (\d+),(?:\s*\["name"\] = "((?:\\.|[^"\\])*)",)?\},$'),
'SlgMonsterAttr':re.compile(r'^\s*\["(\d+)"\] = \{\s*\["id"\] = (\d+),(?:\s*\["name"\] = "((?:\\.|[^"\\])*)",)?\},$'),
'RadarTask':re.compile(r'^\s*\["(\d+)"\] = \{\s*\["id"\] = (\d+),\s*\["name"\] = "((?:\\.|[^"\\])*)",\s*\["des"\] = "((?:\\.|[^"\\])*)",\},$')}
batch=int(sys.argv[4]) if len(sys.argv)>4 else 50
assert batch > 0
pattern=patterns[name];groups=collections.OrderedDict();seen=set()
for line_no,line in enumerate(lines[1:-1],2):
 m=pattern.fullmatch(line)
 if not m:raise ValueError(f'НЕРАСПОЗНАННАЯ строка {line_no}: {line}')
 k,ident,*vals=m.groups();assert k==ident and k not in seen,(line_no,k,ident);seen.add(k);groups.setdefault(tuple(vals),[]).append(int(k))
assert sum(map(len,groups.values()))==len(lines)-2

def runs(ids):
 ids=sorted(ids); out=[];a=prev=ids[0]
 for i in ids[1:]:
  if i!=prev+1:out.append(str(a) if a==prev else f'{a}–{prev}');a=i
  prev=i
 out.append(str(a) if a==prev else f'{a}–{prev}');return ','.join(out)
print(f'{name}: полностью проверены структура и значения {len(seen)} строк, {len(groups)} уникальных комбинаций полей; никаких иных полей нет. Группы {part*batch+1}–{min((part+1)*batch,len(groups))}:')
for n,(vals,ids) in enumerate(groups.items()):
 if part*batch<=n<(part+1)*batch:print(f'{n+1:03} | {len(ids)} | ID {runs(ids)} | {vals!r}')
