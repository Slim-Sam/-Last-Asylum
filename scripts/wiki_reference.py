#!/usr/bin/env python3
"""Read the dated wiki snapshot; no network access required."""
import argparse,gzip,json,sys
from pathlib import Path
ROOT=Path(__file__).resolve().parents[1]/'data/wiki_last_asylum'
p=argparse.ArgumentParser(description=__doc__);p.add_argument('query',nargs='?',default='');p.add_argument('--language',choices=['ru','en']);p.add_argument('--tables',action='store_true');p.add_argument('--limit',type=int,default=10);p.add_argument('--url',action='store_true',help='show an exact URL with all its text and tables');args=p.parse_args()
with gzip.open(ROOT/'pages.jsonl.gz','rt',encoding='utf8') as f:
 matches=[]
 for line in f:
  a=json.loads(line)
  if args.language and not ('/'+args.language+'/' in a['url'] or a['url'].endswith('/'+args.language)):continue
  if args.query.lower() not in (a['url']+' '+a['title']+' '+a['text']).lower():continue
  if args.url and args.query.rstrip('/')!=a['url'].rstrip('/'):continue
  matches.append(a)
for a in matches[:args.limit]:
 print('\n###',a['title'],'\n',a['url'],'\nТаблиц:',len(a['tables']))
 if args.url:print('\n'+a['text'])
 if args.tables:
  for i,t in enumerate(a['tables'],1):
   print('\nТаблица',i,'—',t['heading'] or '(без заголовка)')
   for row in t['rows']: print(' | '.join(c['text'] for c in row))
print('\nСтраниц найдено:',len(matches),file=sys.stderr)
