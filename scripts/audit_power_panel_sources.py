"""Статическая проверка конфигурации панели БМ и коэффициентов Марлены.

Не выполняет Lua и не вычисляет серверную личную БМ героя.
Запуск: python3 scripts/audit_power_panel_sources.py /tmp/la/cache/dec
"""
import argparse
import hashlib
import struct
from pathlib import Path
from audit_hero_power import reconstruct


def data(path, expected_len, default_predicate):
    tables, _ = reconstruct(str(path))
    maps = [t for t in tables if len(t) == expected_len and
            all(isinstance(k, str) and isinstance(v, dict) for k, v in t.items())]
    defaults = [t for t in tables if default_predicate(t)]
    if len(maps) != 1 or len(defaults) != 1:
        raise ValueError(f'{path.name}: неоднозначная таблица или шаблон')
    return {int(k): {**defaults[0], **v} for k, v in maps[0].items()}


def double(value):
    return struct.unpack('<d', struct.pack('<q', value))[0]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('cache', type=Path)
    parser.add_argument('--raw', type=Path, help='необязательный каталог русской локализации')
    args = parser.parse_args()
    cache = args.cache
    for name in ('HeroInfo', 'StrongerAbilityItem', 'StrongerAbilitySource',
                 'UICommanderPowerPanel', 'TeamPowerCalculator'):
        path = cache / f'{name}.luac'
        print(f'{name} sha256={hashlib.sha256(path.read_bytes()).hexdigest()}')
    items = data(cache / 'StrongerAbilityItem.luac', 5,
                 lambda t: t.get('id') == 1 and 'abilityItem' in t and 'sources' in t)
    sources = data(cache / 'StrongerAbilitySource.luac', 15,
                   lambda t: t.get('id') == 1 and 'abilitySource' in t and 'unlockId' in t)
    print('\nПять групп: id источника → тип из ответа сервера / условие открытия')
    used = set()
    for item_id, item in sorted(items.items()):
        ids = list(item['sources'].values())
        if len(ids) != len(set(ids)):
            raise ValueError('Повтор источника в группе')
        used.update(ids)
        detail = [(i, sources[i]['abilitySource'], sources[i]['unlockId']) for i in ids]
        print(f"  группа {item_id}: {detail}")
    missing = set(sources) - used
    print('Источники конфигурации без ссылки из групп:', sorted(missing))
    if args.raw:
        from parse_basedb import parse_file
        path = args.raw / 'gamedata_basedb_f_ru.assetbundles__StrongerAbilitySource.txt'
        localized = parse_file(path)
        print('Русская локализация sha256=', hashlib.sha256(path.read_bytes()).hexdigest())
        for i in sorted(missing):
            row = localized[str(i)]
            print(f"  источник {i}: {row['desc']} (тип ответа {sources[i]['abilitySource']})")
    print('Это факт конфигурации, не доказательство наличия/отсутствия значения в ответе сервера.')
    hero_tables, _ = reconstruct(str(cache / 'HeroInfo.luac'))
    heroes = max(hero_tables, key=len)
    row = heroes['30006']
    print('\nМарлена 30006, levelTemplate:', row['levelTemplate'])
    for field in ('levelRatio', 'starRatio'):
        values = [(b['Source'], b['Type'], double(b['Value'])) for b in row[field].values()]
        print(f'  {field}: {values}')
    print('Эти значения — поля конфигурации; не полная формула уровня и не формула личной БМ.')


if __name__ == '__main__':
    main()
