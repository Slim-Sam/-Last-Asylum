import sys,struct,collections
from pathlib import Path
sys.path.insert(0,str(Path(__file__).resolve().parent));from lua54_dump import parse_main

def reconstruct(path):
 c,b=parse_main(path);r={};out=[];pc=0
 def reg(i):
  if i not in r:raise ValueError(f'undefined R{i}')
  return r[i]
 while pc < len(b)//4:
  w=struct.unpack_from('<I',b,pc*4)[0];op=w&127;a=w>>7&255;k=w>>15&1;bb=w>>16&255;cc=w>>24&255;bx=w>>15&131071
  try:
   if op==9:break
   if op==11:
    if c[cc]=='createtable':
     if pc+9>=len(b)//4 or (struct.unpack_from('<I',b,(pc+9)*4)[0]&127)!=19:raise ValueError('unexpected createtable branch')
     pc+=9;continue
    break
   elif op==0:r[a]=reg(bb)
   elif op in (1,2):r[a]=bx-65535
   elif op==3:r[a]=c[bx]
   elif op==5:r[a]=False
   elif op==7:r[a]=True
   elif op==19:r[a]={};out.append(r[a])
   elif op==12:r[a]=reg(bb)[reg(cc)]
   elif op==13:r[a]=reg(bb)[cc]
   elif op==16:reg(a)[reg(bb)]=c[cc] if k else reg(cc)
   elif op==17:reg(a)[bb]=c[cc] if k else reg(cc)
   elif op==18:reg(a)[c[bb]]=c[cc] if k else reg(cc)
   elif op==78:
    if k or bb==0:raise ValueError('unsupported setlist')
    for j in range(1,bb+1):reg(a)[cc+j]=reg(a+j)
   elif op in (81,82):pass
   else:raise ValueError(f'unsupported opcode {op}')
  except Exception as e:raise RuntimeError(f'{path} pc={pc} op={op} a={a} b={bb} c={cc}: {e}') from e
  pc+=1
 return out,pc



def main():
 import argparse,hashlib
 parser=argparse.ArgumentParser(description='Структурный проход таблиц мощи клиента 1.0.124')
 parser.add_argument('dec', type=Path, help='папка с расшифрованными luac')
 parser.add_argument('--systems', action='store_true', help='дополнительно проверить таблицы технологий, реликвий и Ворона')
 parser.add_argument('--screens', type=Path, help='индекс снимков с вручную прочитанными характеристиками героев')
 args=parser.parse_args()
 expected={'HeroSkillBase':2127,'HeroAwakenLevel':600,'DefineBenefit':346,'Parameter':869,'EquipmentStrengthen':436,'EquipmentPromotion':88,'HeroUniqueEquipment':51,'HeroInfo':317}
 all_data={}; all_tables={}
 for name,count in expected.items():
  path=args.dec/(name+'.luac');tables,pc=reconstruct(str(path));data=max(tables,key=len)
  if len(data)!=count or not all(isinstance(row,dict) for row in data.values()):raise ValueError(f'{name}: неожиданная структура')
  bad=[(k,row['id']) for k,row in data.items() if 'id' in row and str(row['id'])!=str(k)]
  if name=='Parameter':
   if set((str(a),str(b)) for a,b in bad)!={('equip_promotion_need_buildinglv ','equip_promotion_need_buildinglv'),('report_max_num ','report_max_num')}:raise ValueError(f'{name}: неожиданные расхождения id: {bad}')
  elif bad:raise ValueError(f'{name}: несоответствие id: {bad[:5]}')
  fields=collections.Counter(k for row in data.values() for k in row)
  print(f'{name}: записей={len(data)} pc={pc} sha256={hashlib.sha256(path.read_bytes()).hexdigest()}')
  print('  Явные поля:', ', '.join(f'{k}:{v}' for k,v in sorted(fields.items())))
  all_data[name]=data;all_tables[name]=tables
 skills=all_data['HeroSkillBase']; ts=all_tables['HeroSkillBase']
 default=next(x for x in ts if x.get('id')==1001 and x.get('power')=='28000+1500*n1' and 'unlockLevel' in x)
 counts=collections.Counter(row.get('power',default['power']) for row in skills.values())
 if sum(counts.values())!=2127:raise ValueError('Не все выражения учтены')
 print('\nВСЕ ВЫРАЖЕНИЯ МОЩИ НАВЫКОВ, с учётом default:')
 for expr,n in sorted(counts.items()):print(f'  {expr}: {n}')
 rows=all_data['HeroAwakenLevel'];ts=all_tables['HeroAwakenLevel']
 default=next(x for x in ts if x.get('heroId')==10007 and x.get('id')==1 and x.get('awakenSkillPower')==320000 and 'level' in x)
 counts=collections.Counter(x.get('awakenSkillPower',default['awakenSkillPower']) for x in rows.values())
 pairs=collections.Counter((x.get('heroId',default['heroId']),x.get('level',default['level'])) for x in rows.values())
 heroes={hero for hero,_ in pairs}
 if len(heroes)!=15 or any(pairs[(hero,level)]!=1 for hero in heroes for level in range(1,41)):
  raise ValueError('Ожидались 15 героев, у каждого уровни 1–40 без пропусков')
 print('  Проверено 15 героев × 40 уровней')
 print('\nВСЕ ЗНАЧЕНИЯ awakenSkillPower, с учётом default:')
 for value,n in sorted(counts.items()):print(f'  {value}: {n}')
 vals=[x for x in rows.values() if x.get('heroId',default['heroId'])==30006 and x.get('level',default['level'])==21]
 if len(vals)!=1:raise ValueError('Неоднозначная строка пробуждения Марлены')
 print('\nМарлена 30006, пробуждение 21:', vals[0])
 print('\nМарлена: все данные power навыков')
 for k,row in skills.items():
  if row.get('heroId',10007)==30006:
   print(' ',k,'slot',row.get('skillSlot',1),'star',row.get('skillStar',0),'awaken',row.get('unlockAwaken',0),'power',row.get('power','28000+1500*n1'))
 print('\nСверка maxAbility c шестью предварительно просмотренными скриншотами 091–096:')
 previews=[(91,'Зоя',50003,918563),(92,'Луи',50005,1044341),(93,'Белл',50008,920570),(94,'Билли',50009,980246),(95,'Ульфрид',50010,1033739),(96,'Николь',50013,920570)]
 for n,name,hid,shown in previews:
  row=all_data['HeroInfo'][str(hid)]; value=row['maxAbility']
  if value!=shown:raise ValueError(f'скриншот {n}: ожидается {shown}, HeroInfo {value}')
  print(f'  {n:03d} {name} id={hid}: maxAbility={value} = значение, прочитанное со скриншота')
 print('  Числа скриншотов внесены вручную, не OCR; это предпросмотр, не поле ability принадлежащего героя.')
 print('\nDefineBenefit: все ненулевые явные powerFactor')
 for k,row in all_data['DefineBenefit'].items():
  if row.get('powerFactor',0)!=0:
   value=row['powerFactor']
   if isinstance(value,int) and abs(value)>2**53: value=struct.unpack('<d',struct.pack('<q',value))[0]
   print(' ',k,value,'specBattleAttr',row.get('specBattleAttr',0))
 if args.systems:
  expected2={'CollegeTechLevel':2287,'DecorateUpgrade':604,'UavComponent':2448,'UavComponentSuit':24,'UavAdvance':900,'UavModuleStar':188,'UavModuleSynthesis':32,'HeroBenefitDisplay':204}
  def beans(x):
   if isinstance(x,dict):
    if 'Type' in x and 'Value' in x:yield x
    for z in x.values():yield from beans(z)
  types={10002,10003,10004,10005,10006,10007,10014,10015,10016,10017,10022,10040,10037,10156,10157,10158}
  print('\nСВЯЗАННЫЕ СИСТЕМЫ: подсчёт явных вложенных полей, без подстановки дефолтов')
  for name,count in expected2.items():
   path=args.dec/(name+'.luac'); ts,pc=reconstruct(str(path)); data=max(ts,key=len)
   if len(data)!=count or not all(isinstance(row,dict) for row in data.values()):raise ValueError(f'{name}: неожиданные данные')
   bad=[(k,row['id']) for k,row in data.items() if 'id' in row and str(row['id'])!=str(k)]
   if bad:raise ValueError(f'{name}: расхождение id {bad[:5]}')
   fields=collections.Counter(); benefit=collections.Counter(); sources=collections.Counter()
   for row in data.values():
    fields.update(row.keys())
    for b in beans(row):
     benefit[b['Type']]+=1;sources[b.get('Source','default')]+=1
   print(f'{name}: записей={len(data)} pc={pc} sha256={hashlib.sha256(path.read_bytes()).hexdigest()}')
   print('  поля',dict(sorted(fields.items())), 'источники',dict(sources))
   print('  интересующие типы:',dict(sorted((k,v) for k,v in benefit.items() if k in types)))
 if args.screens:
  import json
  records=json.loads(args.screens.read_text(encoding='utf-8'))
  if not isinstance(records,list):raise ValueError('Индекс снимков должен быть списком')
  seen=set();ob=[]
  for r in records:
   n=r['n']
   if n in seen:raise ValueError(f'повтор номера снимка {n}')
   seen.add(n)
   if 'hero_observation' not in r:continue
   o=r['hero_observation'];fields=('level','personal_power','attack','health','defense','leadership')
   if o.get('method')!='manual_screen_read' or o.get('owned_screen') is not True or not o.get('name_on_screen'):raise ValueError(f'неподтверждённое наблюдение {n}')
   if any(type(o.get(k)) is not int or o[k]<0 for k in fields):raise ValueError(f'неверные значения {n}')
   # Всё в двадцатых единицы, чтобы не искажать гипотезу округлением float.
   weighted20=3*o['health']+250*o['attack']+140*o['defense']
   residual20=o['personal_power']*20-weighted20
   ob.append((n,o,weighted20,residual20))
  if not ob:raise ValueError('В индексе нет вручную прочитанных наблюдений')
  print('\nНАБЛЮДЕНИЯ СНИМКОВ: предположение трёх весов, НЕ серверная формула')
  for n,o,w,d in ob:
   print(f"  {n:03d} {o['name_on_screen']} ур={o['level']} БМ={o['personal_power']} HP={o['health']} ATK={o['attack']} DEF={o['defense']} лидерство={o['leadership']} сумма={w/20:.2f} разность={d/20:.2f}")
  print(f'Всего {len(ob)} наблюдений; разность не является доказанным вкладом навыков или других систем.')
  # Независимые экраны: сумма принадлежащих героев сопоставляется с
  # разновременными панелями аккаунта, а не считается серверной формулой.
  if len(ob)==25 and len({o['name_on_screen'] for _,o,_,_ in ob})==25:
   total=sum(o['personal_power'] for _,o,_,_ in ob)
   hero_group=58655087
   other_groups=44048250+9726000+5551866+8758813
   account_total=128591160
   gap=account_total-(hero_group+other_groups)
   print('\nСопоставление разновременных снимков аккаунта:')
   print(f'  сумма {len(ob)} персональных БМ={total}; группа герой={hero_group}; разница={total-hero_group}')
   print(f'  остальные четыре группы={other_groups}; общий итог={account_total}; незакрытый остаток={gap}')
   print(f'  сумма героев + прочие группы={total+other_groups}; расхождение с итогом={account_total-total-other_groups}')
   nearest=min(ob,key=lambda x:abs(x[1]['personal_power']-gap))
   print(f"  ближе всех к остатку: {nearest[1]['name_on_screen']} {nearest[1]['personal_power']}; отличие={gap-nearest[1]['personal_power']}")
   print('  Из равенства не следует причина: снимки разных моментов; пропуск героя не доказан.')
 print('\nПроверено структурно, не исполнено на сервере; двойную интерпретацию чисел надо проверять по полям.')
if __name__=='__main__':main()
