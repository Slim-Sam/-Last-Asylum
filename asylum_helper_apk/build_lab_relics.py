#!/usr/bin/env python3
"""Данные игры для чтения Лаборатории и Зала реликвий (игрок 17.12) → asylum_helper_apk/assets/helper_data.json.

Только таблицы клиента v1.0.124, ничего из профиля игрока (правило 16.12: «зашивать можно только данные игры»).

* lab_branches[].techs — к [id, имя, макс. уровень] добавляются ряд и колонка узла в дереве ветки: поле `pos`
  CollegeTech «блок_ряд_колонка» (блок у всех 1, колонки 1…3, 2 — середина; ЗНАНИЯ/02). По ним LabTreeReader
  узнаёт, какая технология стоит под подписью «N/M» на экране ветки.
* relic_table — реликвии (DecorateUpgrade + Building): по уровню всё, что нужно формуле клиента
  DecorationData.GetDecorateTotalBenefit (ЗНАНИЯ/06, scripts/audit_relics.py):
    prev  — сумма extrabenefit последней звезды всех пройденных уровней (по типу бонуса);
    fix   — уровень без звёзд: benefit + extrabenefit записи (L, 0);
    b0/b1 — уровень со звёздами: benefit звезды 0 и последней; tc — фрагментов на весь уровень;
    stars — [порог фрагментов, extrabenefit звезды] по возрастанию (звезда 0 — порог 0).
  Бонус на уровне L с f фрагментами внутри уровня = prev + b0 + (b1 − b0)·f/tc + extrabenefit достигнутой звезды.
* relic_types — тип бонуса → подпись «Деталей бонусов» и показ (1 — процент «%.2f», 2 — целое floor).

Запуск: PYTHONPATH=scripts python3 asylum_helper_apk/build_lab_relics.py [/tmp/la/cache]
"""
import collections
import json
import os
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / 'scripts'))
from audit_college_tech import main_and_default  # noqa: E402
import audit_relics  # noqa: E402

CACHE = Path(sys.argv[1] if len(sys.argv) > 1 else '/tmp/la/cache')
OUT = ROOT / 'asylum_helper_apk' / 'assets' / 'helper_data.json'
# Как клиент показывает значения (DecorationUIUtils.GetBenefitDisplayValue): эти типы — целые, прочие — проценты.
INT_TYPES = {10001, 10002, 10003, 10004, 20006, 20010, 20064, 20065}


def lab_positions():
    tech, tdef = main_and_default(CACHE / 'dec' / 'CollegeTech.luac', lambda x: 'techType' in x and 'maxLevel' in x)
    out = {}
    for k, r in tech.items():
        b, row, col = map(int, r.get('pos', tdef['pos']).split('_'))
        assert b == 1 and 1 <= col <= 3, (k, b, col)
        out[int(k)] = (row, col)
    return out


def num(v):
    v = audit_relics.num(v)
    return int(v) if isinstance(v, float) and v.is_integer() else v


def pairs(x):
    return {str(t): num(v) for t, v in audit_relics.pairs(x)}


def relics():
    cfg, names, benefit = audit_relics.load(str(CACHE))
    table, types = [], set()
    for b in sorted(cfg):
        c = cfg[b]
        q = audit_relics.QUALITY.get(c[min(c)]['quality'])
        levels = sorted({lv for (lv, _s) in c})
        lv_out = {}
        prev = collections.Counter()
        for lv in levels:
            st = audit_relics.stars(cfg, b, lv)
            e = {'prev': {k: round(v, 6) for k, v in prev.items() if v}}
            if len(st) > 1:
                first, last = c[(lv, st[0])], c[(lv, st[-1])]
                e['b0'], e['b1'] = pairs(first['benefit']), pairs(last['benefit'])
                e['tc'] = last['cost'] - first['cost']
                e['stars'] = [[c[(lv, s)]['cost'] - first['cost'], pairs(c[(lv, s)]['extrabenefit'])] for s in st]
            else:
                r = c[(lv, 0)]
                fix = collections.Counter()
                for t, v in list(pairs(r['benefit']).items()) + list(pairs(r['extrabenefit']).items()):
                    fix[t] += v
                e['fix'] = dict(fix)
            for part in ('b0', 'b1', 'fix'):
                types.update(int(t) for t in e.get(part, {}))
            lv_out[str(lv)] = e
            if st:
                for t, v in audit_relics.pairs(c[(lv, st[-1])]['extrabenefit']):
                    prev[str(t)] += num(v)
        table.append({'id': b, 'name': names.get(b, ''), 'quality': q, 'max': levels[-1], 'levels': lv_out})
    tnames = {str(t): {'name': benefit.get(t, {}).get('name', ''), 'int': t in INT_TYPES} for t in sorted(types)}
    return table, tnames


def main():
    s = OUT.read_text(encoding='utf-8')
    data = json.loads(s)
    assert json.dumps(data, ensure_ascii=False, separators=(',', ':')) == s, 'helper_data.json: формат изменился'
    pos = lab_positions()
    n = 0
    for br in data['lab_branches']:
        for t in br['techs']:
            row, col = pos[t[0]]
            del t[3:]
            t += [row, col]
            n += 1
    assert n == 348
    data['relic_table'], data['relic_types'] = relics()
    OUT.write_text(json.dumps(data, ensure_ascii=False, separators=(',', ':')), encoding='utf-8')
    print('техн.', n, 'реликвий', len(data['relic_table']), 'типов', len(data['relic_types']), 'байт', OUT.stat().st_size)


if __name__ == '__main__':
    main()
