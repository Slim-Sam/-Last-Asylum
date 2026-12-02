#!/usr/bin/env python3
"""Лаборатория (CollegeTech*) клиента v1.0.124: ветки, технологии, максимальные бонусы.

Запуск: PYTHONPATH=scripts python3 scripts/audit_college_tech.py /tmp/la/cache [--md]
Учитывает default-таблицы (литералы вне главной data), значения double в int64 (bit-cast),
paramType DefineBenefit (1 = процент, 2 = число). Структурный разбор, не исполнение сервера.
"""
import sys, struct, collections, hashlib
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parent))
from audit_hero_power import reconstruct
from parse_basedb import table_records


def main_and_default(path, probe):
    ts, _ = reconstruct(str(path))
    data = max(ts, key=len)
    inside = {id(x) for x in data.values()}
    defaults = [x for x in ts if id(x) not in inside and isinstance(x, dict) and probe(x)]
    if len(defaults) != 1:
        raise ValueError(f'{path.name}: ожидалась одна default-таблица, найдено {len(defaults)}')
    return data, defaults[0]


def num(v):
    if isinstance(v, int) and abs(v) > 2**53:
        return struct.unpack('<d', struct.pack('<q', v))[0]
    return v


def fmt(value, ptype):
    value = num(value)
    if ptype == 1:
        p = round(value * 100, 4)
        return (f'{p:g}' if p != int(p) else str(int(p))).replace('.', ',') + '%'
    return f'{value:,}'.replace(',', ' ') if isinstance(value, int) else str(value)


def sp(n):
    return f'{n:,}'.replace(',', ' ')


def hours(sec):
    return f'{sec/3600:,.0f} ч'.replace(',', ' ') if sec >= 3600 else f'{sec/60:.0f} мин'


# Ключи подборок снимков Помощника (research_<ключ>), порядок — sort ветки в игре.
BRANCH_KEYS = {1: 'develop', 2: 'economy', 3: 'hero', 4: 'soldier', 5: 'squad1', 6: 'squad2', 7: 'squad3',
               8: 'squad4', 9: 'duel', 10: 'caravan', 11: 'elite', 12: 'attack', 13: 'defense',
               14: 'full_develop', 15: 'prosper', 16: 'warrior', 17: 'ranger', 18: 'warlock'}


def branches(cache: Path):
    """Компактная структура для Помощника: ветка → условия → технологии (id, имя, макс. уровень)."""
    out = []
    for tid, name, lab, extra, items in run(cache, structured=True):
        out.append({'key': BRANCH_KEYS[tid], 'type': tid, 'name': name,
                    'open': f'лаб. {lab}' + (', ' + ', '.join(extra) if extra else ''),
                    'levels': sum(x[2] for x in items),
                    'techs': [[i, nm, mx] for i, nm, mx, *_ in items]})
    return out


def run(cache: Path, md=False, structured=False):
    dec, raw = cache / 'dec', cache / 'raw'
    tech, tdef = main_and_default(dec / 'CollegeTech.luac', lambda x: 'techType' in x and 'maxLevel' in x)
    lvl, ldef = main_and_default(dec / 'CollegeTechLevel.luac', lambda x: 'techId' in x and 'upgradeTime' in x)
    ttype, ydef = main_and_default(dec / 'CollegeTechType.luac', lambda x: 'sort' in x and 'pic' in x)
    ben, bdef = main_and_default(dec / 'DefineBenefit.luac', lambda x: x.get('id') == 5001 and 'paramType' in x)
    g = lambda row, d, k: row.get(k, d[k])
    ru = lambda name: {r['id']: r for r in table_records(str(raw / f'gamedata_basedb_f_ru.assetbundles__{name}.txt'))}
    tname, bname, yname = ru('CollegeTech'), ru('DefineBenefit'), ru('CollegeTechType')
    # EN: 10048 = Hero DEF↑ in PvP Battles (Attacker); RU-перевод ошибочно пишет «Защитник».
    bname[10048] = {'name': 'Защита героя↑ в PvP-боях (Атакующий; в RU ошибочно «Защитник»)'}

    yname_of = lambda x: yname.get(int(x), {}).get('name', f'ветка {x}')
    levels = collections.defaultdict(dict)
    for row in lvl.values():
        levels[g(row, ldef, 'techId')][g(row, ldef, 'level')] = row
    report = []
    totals = {}
    order = sorted(ttype.values(), key=lambda r: g(r, ydef, 'sort'))
    for trow in order:
        tid = g(trow, ydef, 'id')
        cond = g(trow, ydef, 'precondition')
        lab = next((int(c['param1'] == '7' and c['param2']) for c in cond.values() if c['id'] == 20107), None)
        extra = [f"«{yname_of(c['param1'])}» исследовано ≥ {c['param2']}%" for c in cond.values() if c['id'] == 20205]  # ConditionMeet: TechTypeProgress
        items, sum_time, scroll, power = [], 0, 0, 0
        for k, row in sorted(tech.items(), key=lambda kv: int(kv[0])):
            if g(row, tdef, 'techType') != tid:
                continue
            i = int(k)
            mx = g(row, tdef, 'maxLevel')
            ls = levels.get(i, {})
            if sorted(ls) != list(range(1, mx + 1)):
                raise ValueError(f'{i}: уровни {sorted(ls)} при maxLevel {mx}')
            top = g(ls[mx], ldef, 'benefit')
            effects = []
            for b in top.values():
                bt = b['Type']
                ptype = g(ben.get(str(bt), {}), bdef, 'paramType')
                effects.append((bname.get(bt, {}).get('name', f'тип {bt}') + f' [{bt}]', fmt(b['Value'], ptype)))
            if not effects:
                effects.append((tname.get(i, {}).get('des', '?'), ''))
            first = ls[1]
            req = [f"{tname.get(int(c['param1']), {}).get('name', c['param1'])} ({c['param1']}) ур. {c['param2']}"
                   for c in g(first, ldef, 'precondition').values() if c['id'] == 20201]
            lab_need = sorted({int(c['param2']) for r in ls.values() for c in g(r, ldef, 'precondition').values() if c['id'] == 20107})
            if g(row, tdef, 'maxValue') is not None and len(top) == 1:
                b = next(iter(top.values()))
                if num(b['Value']) != num(g(row, tdef, 'maxValue')) and g(ben.get(str(b['Type']), {}), bdef, 'paramType') == 1:
                    raise ValueError(f'{i}: значение последнего уровня ≠ maxValue')
            t = sum(g(r, ldef, 'upgradeTime') for r in ls.values())
            sc = sum(c.get('count', 0) for r in ls.values() for c in g(r, ldef, 'specialCost').values() if c.get('id') == 'item_research_info')
            pw = g(ls[mx], ldef, 'ability')
            sum_time += t; scroll += sc; power += pw
            items.append((i, tname.get(i, {}).get('name', '?'), mx, effects, req, lab_need, pw))
        totals[tid] = (len(items), sum(x[2] for x in items), sum_time, scroll, power)
        report.append((tid, yname.get(tid, {}).get('name', '?'), lab, extra, items))

    if structured:
        return report
    sha = {n: hashlib.sha256((dec / f'{n}.luac').read_bytes()).hexdigest()[:12] for n in ('CollegeTech', 'CollegeTechLevel', 'CollegeTechType')}
    out = [f'Проверено: CollegeTech {len(tech)}, CollegeTechLevel {len(lvl)}, типов {len(ttype)}; sha256 {sha}']
    for tid, name, lab, extra, items in report:
        n, lv, t, sc, pw = totals[tid]
        cond = f'лаборатория {lab}' + (', ' + ', '.join(extra) if extra else '')
        out.append(f'\n### {tid}. {name} — открытие: {cond}; технологий {n}, уровней {lv}, мощь на максимуме {sp(pw)}, базовое время ≈ {hours(t)}'
                   + (f', свитков обучения {sp(sc)}' if sc else ''))
        if md:
            out.append('| id | Технология | Макс. ур. | Бонус на максимуме [тип] | Требует для ур. 1 | Лаб. для ур. 1…макс |\n|---|---|---:|---|---|---|')
        for i, nm, mx, eff, req, labn, pw in items:
            e = '; '.join(f'{a} {b}'.strip() for a, b in eff)
            lb = '–'.join(map(str, (labn[0], labn[-1]))) if len(labn) > 1 else ''.join(map(str, labn))
            out.append(f'| {i} | {nm} | {mx} | {e} | {"; ".join(req)} | {lb} |' if md else f'  {i} {nm} [{mx}] {e} | req {req} | lab {lb}')
    return '\n'.join(out)


if __name__ == '__main__':
    args = [a for a in sys.argv[1:] if not a.startswith('--')]
    print(run(Path(args[0] if args else '/tmp/la/cache'), md='--md' in sys.argv))
