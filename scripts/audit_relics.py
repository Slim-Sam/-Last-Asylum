#!/usr/bin/env python3
"""Реликвии (Зал реликвий) из кэша клиента v1.0.124: названия, качество, бонусы по уровню.

Формула повторяет DecorationData.GetDecorateTotalBenefit / GetCurrentLevelStarBenefit (ЗНАНИЯ/06):
- за каждый пройденный уровень 1..L-1 добавляется extrabenefit последней звезды этого уровня;
- уровень со звёздами: benefit звезды 0 + (benefit последней − benefit звезды 0) * cost / totalCost
  + extrabenefit достигнутой звезды (cost = вложенные фрагменты внутри уровня);
- уровень без звёзд: benefit + extrabenefit записи (L, 0).

Запуск: PYTHONPATH=scripts python3 -B scripts/audit_relics.py /tmp/la/cache [--json]
"""
import collections
import json
import os
import struct
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from audit_hero_power import reconstruct  # noqa: E402
from parse_basedb import table_records  # noqa: E402

# Запись __default_values таблицы DecorateUpgrade (в raw её нет).
DEFAULT = {'benefit': {1: {'Source': 501, 'Type': 10002, 'Value': 49300}}, 'cost': 0,
           'extrabenefit': {}, 'level': 4, 'quality': 4, 'star': 0}
QUALITY = {2: 'SR', 3: 'SSR', 4: 'UR'}


def num(v):
    """double в таблицах приходит как bit-cast int64."""
    if isinstance(v, int) and abs(v) > 10 ** 12:
        return struct.unpack('<d', struct.pack('<q', v))[0]
    return v


def load(cache):
    ts, _ = reconstruct(os.path.join(cache, 'dec', 'DecorateUpgrade.luac'))
    table = max(ts, key=len)
    cfg = collections.defaultdict(dict)
    for k, r in table.items():
        r = {**DEFAULT, **r}
        cfg[int(k) // 1000][(r['level'], r['star'])] = r
    names = {int(r['id']): r.get('name', '') for r in
             table_records(os.path.join(cache, 'raw', 'gamedata_basedb_f_ru.assetbundles__Building.txt'))}
    benefit = {int(r['id']): r for r in
               table_records(os.path.join(cache, 'raw', 'gamedata_basedb_f_ru.assetbundles__DefineBenefit.txt'))}
    return cfg, names, benefit


def pairs(x):
    return [(e['Type'], num(e['Value'])) for e in x.values()]


def stars(cfg, b, level):
    return sorted(s for (lv, s) in cfg[b] if lv == level)


def has_stars(cfg, b, level):
    return len(stars(cfg, b, level)) > 1


def level_cost(cfg, b, level):
    st = stars(cfg, b, level)
    return cfg[b][(level, st[-1])]['cost'] - cfg[b][(level, st[0])]['cost'] if len(st) > 1 else 0


def total(cfg, b, level, cost=0):
    acc = collections.Counter()
    c = cfg[b]
    for lv in range(1, level):
        st = stars(cfg, b, lv)
        if st:
            for t, v in pairs(c[(lv, st[-1])]['extrabenefit']):
                acc[t] += v
    st = stars(cfg, b, level)
    if len(st) > 1:
        first, last = c[(level, st[0])], c[(level, st[-1])]
        base, fin = dict(pairs(first['benefit'])), dict(pairs(last['benefit']))
        tc = last['cost'] - first['cost']
        for t in set(base) | set(fin):
            acc[t] += base.get(t, 0) + (fin.get(t, 0) - base.get(t, 0)) * cost / tc
        reached = st[0]
        for s in st:
            if cost >= c[(level, s)]['cost']:
                reached = s
        for t, v in pairs(c[(level, reached)]['extrabenefit']):
            acc[t] += v
    else:
        r = c[(level, 0)]
        for t, v in pairs(r['benefit']) + pairs(r['extrabenefit']):
            acc[t] += v
    return acc


def catalog(cache):
    cfg, names, benefit = load(cache)
    out = []
    for b in sorted(cfg):
        q = cfg[b][min(cfg[b])]['quality']
        levels = sorted({lv for (lv, _s) in cfg[b]})
        types = sorted({t for r in cfg[b].values() for t, _v in pairs(r['benefit']) + pairs(r['extrabenefit'])})
        out.append({'id': b, 'name': names.get(b, ''), 'quality': QUALITY.get(q, str(q)),
                    'max_level': levels[-1], 'star_levels': [lv for lv in levels if has_stars(cfg, b, lv)],
                    'types': [[t, benefit.get(t, {}).get('name', '')] for t in types]})
    return out


if __name__ == '__main__' and '--account' not in sys.argv and '--inject-map' not in sys.argv:
    cache = sys.argv[1] if len(sys.argv) > 1 else '/tmp/la/cache'
    cat = catalog(cache)
    if '--json' in sys.argv:
        print(json.dumps(cat, ensure_ascii=False, indent=1))
    else:
        for r in cat:
            print(r['id'], r['quality'], r['name'], 'макс.ур.', r['max_level'], 'звёзды на', r['star_levels'],
                  '; '.join(n for _t, n in r['types']))


# --- Аккаунт UID 1249841435: открытые реликвии по снимкам Зала реликвий 01.12.2026 -------------------
# Уровни — подписи Lv.N на карточках галереи (серия 90, кадры 038–045). Фрагменты внутри уровня нужны
# только реликвиям, у которых текущий уровень улучшается звёздами (на карточке есть полоска,
# DecorationCell: fillAmount = levelCost / cost последней звезды).
# Фрагменты восстановлены так, чтобы итог совпал с вкладкой «Обзор» (кадр 037: атака 3 133,
# здоровье 493 299, защита 4 441, урон по монстрам +1,54%; целые — math.floor, проценты — %.2f):
#   Эполет колдуна 22 — единственный вариант; Панацея+Эполет рейнджера: (8, 16) или (9, 0), полоска
#   рейнджера не пустая → 8 и 16; длины полосок согласуются с одним смещением заливки ≈7,5 px; Эполет воина + Зуб зверя = 86 (точно), деление 44/42 — по длине полосок (89 и 85 px).
def evidence_archive(frame):
    first = ('relics_1796114327162.png', 'relics_1796114332799.png')
    return 'helper_data/scans/' + ('screens_20261201_162246_6c88f621.zip' if frame in first
                                  else 'screens_20261201_162330_63ca19a1.zip')
ACCOUNT = [
    # id, уровень, фрагменты внутри уровня (None — уровень без звёзд), откуда фрагменты, кадр галереи
    (10002, 3, None, '', 'relics_1796114332799.png'),
    (10009, 3, None, '', 'relics_1796114332799.png'),
    (10016, 3, None, '', 'relics_1796114332799.png'),
    (10017, 3, None, '', 'relics_1796114332799.png'),
    (10018, 3, None, '', 'relics_1796114332799.png'),
    (10019, 3, None, '', 'relics_1796114332799.png'),
    (10020, 3, None, '', 'relics_1796114332799.png'),
    (10024, 4, None, '', 'relics_1796114332799.png'),
    (11004, 2, None, '', 'relics_1796114332799.png'),
    (11005, 4, 8, 'сверка с «Обзором»', 'relics_1796114338932.png'),
    (11010, 1, None, '', 'relics_1796114338932.png'),
    (11015, 2, None, '', 'relics_1796114337313.png'),
    (10013, 5, 44, 'полоска 89 px; сумма с Зубом зверя 86 — по «Обзору»', 'relics_1796114349156.png'),
    (10014, 5, 16, 'сверка с «Обзором»', 'relics_1796114349156.png'),
    (10015, 5, 22, 'сверка с «Обзором»', 'relics_1796114349156.png'),
    (10022, 5, 42, 'полоска 85 px; сумма с Эполетом воина 86 — по «Обзору»', 'relics_1796114349156.png'),
    (11007, 2, None, '', 'relics_1796114349156.png'),
    (11016, 1, None, '', 'relics_1796114349156.png'),
    (11018, 2, None, '', 'relics_1796114352369.png'),
    (11020, 3, None, '', 'relics_1796114352369.png'),
    (10005, 4, None, '', 'relics_1796114354943.png'),
    (10010, 4, None, '', 'relics_1796114354943.png'),
    (10011, 4, None, '', 'relics_1796114354943.png'),
    (10012, 4, None, '', 'relics_1796114354943.png'),
]
OVERVIEW = {10003: 3133, 10002: 493299, 10004: 4441, 10001: 2, 10026: 0.0154}


def account(cache):
    cfg, names, benefit = load(cache)
    rows, total_acc = [], collections.Counter()
    for b, level, frags, how, frame in ACCOUNT:
        acc = total(cfg, b, level, frags or 0)
        total_acc.update(acc)
        q = cfg[b][min(cfg[b])]['quality']
        rows.append({'id': b, 'name': names[b], 'quality': QUALITY.get(q, str(q)), 'level': level,
                     'fragments': frags, 'levelCost': level_cost(cfg, b, level) if has_stars(cfg, b, level) else None,
                     'fragmentsSource': how, 'evidence': {'archive': evidence_archive(frame), 'file': 'screens/' + frame},
                     'benefits': {str(t): v for t, v in sorted(acc.items())},
                     'benefitNames': {str(t): benefit.get(t, {}).get('name', '') for t in sorted(acc)}})
    return rows, total_acc


def show_value(t, v, benefit):
    """Как клиент показывает значение (DecorationUIUtils.GetBenefitDisplayValue)."""
    if str(benefit.get(t, {}).get('paramType1', '')) == '2' or t in (10001, 10002, 10003, 10004, 20006, 20010, 20064, 20065):
        import math
        return math.floor(v + 1e-9)
    return round(v * 100, 2)


def _main_account(cache, as_json):
    rows, acc = account(cache)
    if as_json:
        print(json.dumps(rows, ensure_ascii=False, indent=1))
        return
    for r in rows:
        print(r['id'], r['quality'], r['name'], 'ур.', r['level'],
              '' if r['fragments'] is None else f"фрагм. {r['fragments']}/{r['levelCost']}",
              {r['benefitNames'][t]: round(v, 4) for t, v in r['benefits'].items()})
    print('ИТОГ', {t: round(v, 4) for t, v in sorted(acc.items())}, 'Обзор:', OVERVIEW)


if __name__ == '__main__' and '--account' in sys.argv:
    _main_account(sys.argv[1] if len(sys.argv) > 1 and not sys.argv[1].startswith('--') else '/tmp/la/cache',
                  '--json' in sys.argv)


# --- Карта аккаунта: строки реликвий для «Бонус зданий» (КАРТА_АККАУНТА.html → Реликвии.relics) ---------
MAP_COLUMNS = {10003: 'atk', 10002: 'hp', 10004: 'def', 10001: 'lead'}
MAP_PERCENT = {10026: 'Урон по монстрам ↑', 10032: 'Урон крита ↑', 10017: 'Наносимый героем урон ↑'}


def _space(n):
    return f'{n:,}'.replace(',', ' ')


def map_rows(cache):
    import math
    rows, _acc = account(cache)
    _cfg, _names, benefit = load(cache)
    out = []
    for r in rows:
        e = {k: r[k] for k in ('id', 'name', 'quality', 'level', 'fragments', 'levelCost', 'fragmentsSource', 'evidence')}
        e.update(values={}, percent={}, exact={}, other=[])
        for t, v in r['benefits'].items():
            t = int(t)
            if t in MAP_COLUMNS:  # целые клиент показывает через math.floor
                e['values'][MAP_COLUMNS[t]] = _space(math.floor(v + 1e-9))
                e['exact'][MAP_COLUMNS[t]] = (f'{v:,.2f}'.replace(',', ' ').replace('.', ',')).removesuffix(',00')
            elif t in MAP_PERCENT:  # проценты — string.format('%.2f')
                e['percent'][MAP_PERCENT[t]] = f'{v * 100:.2f}'.replace('.', ',') + '%'
                e['exact'][MAP_PERCENT[t]] = f'{v * 100:.4f}'.rstrip('0').rstrip('.').replace('.', ',') + '%'
            else:
                e['other'].append(f"{benefit.get(t, {}).get('name', t)} +{_space(math.floor(v + 1e-9))}")
        out.append(e)
    return out


def inject_map(cache, path='КАРТА_АККАУНТА.html'):
    lines = open(path, encoding='utf-8').read().split('\n')
    i = next(n for n, line in enumerate(lines) if line.startswith('const tree='))
    data = json.loads(lines[i][len('const tree='):].rstrip(';'))
    systems = next(c for c in data[0]['children'] if c['name'] == 'Общие системы и усиления')
    relic = next(c for c in systems['children'] if c['name'] == 'Реликвии')
    relic['relics'] = map_rows(cache)
    relic['relicsSource'] = ('scripts/audit_relics.py: уровни — карточки галереи (кадры 038–045), формула '
                             'DecorationData.GetDecorateTotalBenefit, фрагменты сверены с «Обзором» (кадр 037)')
    lines[i] = 'const tree=' + json.dumps(data, ensure_ascii=False, separators=(',', ':')) + ';'
    open(path, 'w', encoding='utf-8').write('\n'.join(lines))
    return len(relic['relics'])


if __name__ == '__main__' and '--inject-map' in sys.argv:
    print('реликвий в карте:', inject_map(sys.argv[1] if not sys.argv[1].startswith('--') else '/tmp/la/cache'))
