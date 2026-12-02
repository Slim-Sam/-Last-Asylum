#!/usr/bin/env python3
"""Validate every RU hero skill row and emit lossless groups (Lua literal subset)."""
import re, json, collections, hashlib, argparse
from pathlib import Path

LINE = re.compile(r'^\s*\["(\d+)"\] = \{(.*)\},$')
FIELD = re.compile(r'\s*\["([^"\\]+)"\] = ("(?:\\.|[^"\\])*"|-?\d+(?:\.\d+)?),')
ALLOWED = {
    'HeroSkillBase': {'id','skillName','typeDesc','dmgDesc','skillDesc','effectDesc','param1_unit','param2_unit','awakenSkillDesc'},
    'HeroAwakenShow': {'id','awakenSkillName','awakenSkillDesc'},
}
def load(path, table):
    raw = path.read_bytes()
    lines = raw.decode('utf-8').splitlines()
    if lines[0] != 'local data = {' or lines[-1] != '}return data': raise ValueError('unexpected wrapper')
    groups = collections.OrderedDict(); seen = set(); counts = collections.Counter()
    for n, line in enumerate(lines[1:-1], 2):
        m = LINE.fullmatch(line)
        if not m: raise ValueError(f'{path.name}:{n}: invalid row')
        key, body = m.groups(); pos=0; row={}
        while pos < len(body):
            if not body[pos:].strip(): break
            f = FIELD.match(body, pos)
            if not f: raise ValueError(f'{path.name}:{n}: invalid field at {body[pos:pos+60]!r}')
            field, literal = f.groups()
            if field not in ALLOWED[table] or field in row: raise ValueError(f'{n}: unexpected/duplicate field {field}')
            row[field] = json.loads(literal); counts[field] += 1; pos = f.end()
        if row.get('id') != int(key) or key in seen: raise ValueError(f'{n}: id mismatch or duplicate {key}')
        seen.add(key)
        sig = tuple(sorted((k,v) for k,v in row.items() if k != 'id'))
        groups.setdefault(sig, []).append(int(key))
    if sum(len(x) for x in groups.values()) != len(lines)-2: raise ValueError('row count mismatch')
    return hashlib.sha256(raw).hexdigest(), groups, counts, len(seen)

def main():
    ap=argparse.ArgumentParser();ap.add_argument('--raw',default='/tmp/la/cache/raw');ap.add_argument('--out',required=True);args=ap.parse_args()
    lines=['# Полная группировка текстов RU навыков героев v1.0.124','',
           'Все строки и поля исходников проверены парсером; строки с одинаковыми значениями кроме ID объединены. Приведены все идентификаторы и все значения без усечения; цветовые теги сохранены. Это полное покрытие **текста**, а не доказательство, что все группы вручную интерпретированы или что проверена логика боя.','']
    for table in ALLOWED:
        p=Path(args.raw)/f'gamedata_basedb_f_ru.assetbundles__{table}.txt'
        sha,groups,counts,n=load(p,table)
        lines += [f'## {table}', '',f'Строк: {n}; групп: {len(groups)}; SHA-256 исходника: `{sha}`. Частоты полей: `{json.dumps(dict(counts),ensure_ascii=False,sort_keys=True)}`.','']
        for i,(sig,ids) in enumerate(groups.items(),1):
            fields=json.dumps(dict(sig),ensure_ascii=False,sort_keys=True,separators=(',',':'))
            ids_s=','.join(map(str,ids))
            lines.append(f'{i:03}. ID {ids_s} — `{fields}`')
        lines.append('')
        print(f'{table}: {n} строк, {len(groups)} групп, SHA256 {sha}, поля {dict(counts)}')
    Path(args.out).write_text('\n'.join(lines)+'\n',encoding='utf-8')
if __name__=='__main__':main()
