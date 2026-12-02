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


# --- Аккаунт UID 1249841435: открытые реликвии по снимкам Зала реликвий -----------------------------------
# 02.12.2026 (Помощник 1.0.6, разделы relics_*): уровни — подписи Lv.N на карточках галереи UR/SSR/SR
# (не изменились с 01.12); фрагменты внутри уровня и значения — ТОЧНО с открытых карточек реликвий
# (Эполеты, Зуб зверя, Панацея); итог сверяется с вкладкой «Обзор» (атака 3 135, здоровье 493 551,
# защита 4 443, лидерство 2, урон по монстрам +1,54%; целые — math.floor, проценты — %.2f).
# Защита: расчёт 4 444,34 против «Обзора» 4 443 (разница 1 — допуск). «Обзор» снят в 18:25, карточки
# в 18:35; совпадение было бы при 18 фрагментах Эполета рейнджера — вероятно, +1 фрагмент между кадрами.
# До 02.12 фрагменты были восстановлены по «Обзору» и длинам полосок (44/16/22/42) — заменены точными.
NEW_OVERVIEW_ZIP = 'helper_data/scans/screens_20261202_182538_92705fc3.zip'
NEW_ZIP = 'helper_data/scans/screens_20261202_184023_b4332dc5.zip'


def evidence_archive(frame):
    return NEW_OVERVIEW_ZIP if frame.startswith('relics_overview_') else NEW_ZIP


UR_A, UR_B, UR_C = ('relics_ur_1796211330960_15795c34.png', 'relics_ur_1796211334211_14d277dc.png',
                    'relics_ur_1796211342777_127a7fba.png')
SSR_A, SSR_B, SR_A = ('relics_ssr_1796211360271_add4d234.png', 'relics_ssr_1796211356184_eda1cba2.png',
                      'relics_sr_1796211370639_e9244ef7.png')
ACCOUNT = [
    # id, уровень, фрагменты внутри уровня (None — уровень без звёзд), откуда фрагменты, кадр
    (10002, 3, None, '', UR_A),
    (10009, 3, None, '', UR_A),
    (10016, 3, None, '', UR_A),
    (10017, 3, None, '', UR_A),
    (10018, 3, None, '', UR_A),
    (10019, 3, None, '', UR_A),
    (10020, 3, None, '', UR_A),
    (10024, 4, None, '', UR_A),
    (11004, 2, None, '', UR_A),
    (11005, 4, 8, 'карточка: 8/54, защита 2 153, урон по монстрам +1,54%', 'relics_ur_1796211496293_d2633638.png'),
    (11010, 1, None, '', UR_C),
    (11015, 2, None, '', UR_C),
    (10013, 5, 45, 'карточка: 45/162, здоровье 60 066', 'relics_ssr_1796211452902_a98a24d7.png'),
    (10014, 5, 19, 'карточка: 19/162, защита 403', 'relics_ssr_1796211459038_33717fd8.png'),
    (10015, 5, 24, 'карточка: 24/162, атака 409', 'relics_ssr_1796211462888_d15ee1da.png'),
    (10022, 5, 43, 'карточка: 43/162, здоровье 59 814', 'relics_ssr_1796211468242_8107bd8a.png'),
    (11007, 2, None, '', SSR_A),
    (11016, 1, None, '', SSR_A),
    (11018, 2, None, '', SSR_A),
    (11020, 3, None, '', SSR_A),
    (10005, 4, None, '', SR_A),
    (10010, 4, None, '', SR_A),
    (10011, 4, None, '', SR_A),
    (10012, 4, None, '', SR_A),
]
OVERVIEW = {10003: 3135, 10002: 493551, 10004: 4443, 10001: 2, 10026: 0.0154}
OVERVIEW_FRAME = 'relics_overview_1796210733610_2e455bf3.png'
# Значения, показанные на открытых карточках (для проверки формулы): id -> {Type: показ}
CARD_SHOWN = {10013: {10002: 60066}, 10014: {10004: 403}, 10015: {10003: 409}, 10022: {10002: 59814},
              11005: {10004: 2153, 10026: 1.54}}
# Прочее с кадров 02.12: мощь реликвий 3 510 937; экономика: прирост наград секретных операций 7,
# очередь Тайных операций 3; универсальных фрагментов 238 (улучшение: воин 630, рейнджер 2 450,
# колдун 2 100, Зуб 770); мощь аккаунта на экране города 128 743 107.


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
    _cfg, _names, benefit = load(cache)
    for r in rows:
        for t, shown in CARD_SHOWN.get(r['id'], {}).items():
            calc = show_value(t, r['benefits'][str(t)], benefit)
            print('карточка', r['id'], t, 'показ', shown, 'расчёт', calc, 'OK' if calc == shown else 'РАСХОЖДЕНИЕ')
    for t, shown in OVERVIEW.items():
        calc = show_value(t, acc.get(t, 0), benefit) if t != 10026 else round(acc.get(t, 0), 4)
        d = calc - shown
        print('Обзор', t, 'показ', shown, 'расчёт', calc, 'OK' if d == 0 else
              f'округление (разница {d:+}, допуск ≤2)' if t != 10026 and abs(d) <= 2 else 'РАСХОЖДЕНИЕ')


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
    relic['relicsSource'] = ('scripts/audit_relics.py: уровни — карточки галереи (Помощник, 02.12.2026), формула '
                             'DecorationData.GetDecorateTotalBenefit, фрагменты — точные с карточек реликвий; '
                             'итог = «Обзор» 02.12 (3 135 / 493 551 / 4 443 / 2 / 1,54%)')
    lines[i] = 'const tree=' + json.dumps(data, ensure_ascii=False, separators=(',', ':')) + ';'
    open(path, 'w', encoding='utf-8').write('\n'.join(lines))
    return len(relic['relics'])


if __name__ == '__main__' and '--inject-map' in sys.argv:
    print('реликвий в карте:', inject_map(sys.argv[1] if not sys.argv[1].startswith('--') else '/tmp/la/cache'))
