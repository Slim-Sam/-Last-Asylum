#!/usr/bin/env python3
"""Reproduce a *conditional* comparison of four Marlena equipment power deltas.

Input: decrypted client 1.0.124 flat luac cache. This is a static reconstruction,
not execution of Lua or a calculation of the server hero ability. In particular,
level 44 promotion stage zero is an assumption, not confirmed by a detail screen.
"""
import argparse
import hashlib
import math
import struct
from decimal import Decimal
from pathlib import Path

from audit_hero_power import reconstruct


def number(value):
    # Some numeric constants in this fork are doubles encoded as int64 bit patterns.
    if isinstance(value, int) and not isinstance(value, bool) and abs(value) > 2**53:
        value = struct.unpack('<d', struct.pack('<q', value))[0]
    if not isinstance(value, (int, float)) or isinstance(value, bool):
        raise ValueError(f'Expected numeric constant, got {value!r}')
    return Decimal(str(value))


def load_table(path, expected_size):
    tables, _ = reconstruct(str(path))
    data = max(tables, key=len)
    if len(data) != expected_size or '__index' not in tables[-1]:
        raise ValueError(f'Unexpected table format: {path}')
    return data, tables[-1]['__index']


def field(row, defaults, name):
    return number(row.get(name, defaults.get(name, 0)))


def equipment_power(strength, s_default, promo, p_default, base_id, level, stars, stage):
    # Follows HeroEquipmentUtils 284–312 and HeroEquipmentObject 119–123.
    s = strength[str(base_id * 1000 + level)]
    p = promo[str(base_id * 100 + stars * 10 + stage)]
    strength_base = field(s, s_default, 'ability')
    promo_base = field(p, p_default, 'ability')
    strength_extra = sum(
        (field(strength[str(base_id * 1000 + lv)], s_default, 'extraAbility')
         for lv in range(level + 1) if str(base_id * 1000 + lv) in strength), Decimal(0)
    )
    promo_extra = Decimal(0)
    for lv in range(stars + 1):
        max_stage = stage if lv == stars else (4 if lv < 4 else 0)
        for substage in range(max_stage + 1):
            key = str(base_id * 100 + lv * 10 + substage)
            if key in promo:
                promo_extra += field(promo[key], p_default, 'extraAbility')
    return strength_base, promo_base, strength_extra, promo_extra


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('cache', type=Path, help='directory containing EquipmentStrengthen/Promotion.luac')
    args = parser.parse_args()
    sp = args.cache / 'EquipmentStrengthen.luac'
    pp = args.cache / 'EquipmentPromotion.luac'
    strength, sd = load_table(sp, 436)
    promo, pd = load_table(pp, 88)
    for path in (sp, pp):
        print(f'{path.name} sha256={hashlib.sha256(path.read_bytes()).hexdigest()}')
    # IDs, levels and stars are visual/configuration matches, not server instance IDs.
    # The two zero-star, zero-stage items are specifically unverified assumptions.
    candidates = [
        ('меч', 100501, 60, 5, 0, 400441),
        ('перчатки', 100503, 60, 5, 0, 462948),
        ('броня', 100502, 44, 0, 0, 218693),
        ('сапоги', 100504, 44, 0, 0, 188984),
    ]
    results = []
    for label, ident, level, stars, stage, observed in candidates:
        parts = equipment_power(strength, sd, promo, pd, ident, level, stars, stage)
        total = math.floor(sum(parts, Decimal(0)))
        results.append(total)
        print(f'{label}: id={ident}, уровень={level}, звёзды={stars}, этап={stage}; '
              f'компоненты={parts}; мощь предмета={total}; '
              f'наблюдаемая дельта={observed}; разница={observed-total}')
    assert results == [355823, 418328, 193507, 163798], results
    sword_buffs = {}
    for row in (strength['100501060'], promo['10050150']):
        for benefit in row['equipBenefit'].values():
            typ = benefit['Type']
            sword_buffs[typ] = sword_buffs.get(typ, Decimal(0)) + number(benefit['Value'])
    assert math.floor(sword_buffs[10003]) == 11404 and math.floor(sword_buffs[10004]) == 7663
    assert sword_buffs[10006] == Decimal('0.15') and sword_buffs[10030] == Decimal('0.30')
    print(f'Сверка старого экрана меча: ATK={sword_buffs[10003]} (экран 11404), '
          f'DEF={sword_buffs[10004]} (экран 7663), '
          f'ATK%/крит%={sword_buffs[10006]*100}%/{sword_buffs[10030]*100}%.')
    # Independent displayed item from the previous 90 screenshots, NOT Marlena's.
    # Stage 2 also matches the independently displayed base HP, DEF and percentages.
    armor52 = []
    for stage in range(5):
        parts = equipment_power(strength, sd, promo, pd, 100502, 52, 2, stage)
        armor52.append(math.floor(sum(parts, Decimal(0))))
    print(f'Другая броня 52/2★ по этапам 0–4: {armor52}; на её экране 325307.')
    assert armor52 == [322047, 324747, 325307, 328007, 328567]
    buffs = {}
    for row in (strength['100502052'], promo['10050222']):
        for benefit in row['equipBenefit'].values():
            typ = benefit['Type']
            buffs[typ] = buffs.get(typ, Decimal(0)) + number(benefit['Value'])
    assert buffs[10002] == Decimal('733747') and math.floor(buffs[10004]) == 2335
    assert buffs[10005] == Decimal('0.117') and buffs[10007] == Decimal('0.117')
    print(f'Независимая сверка базовых статов той же брони: HP={buffs[10002]}, '
          f'DEF={buffs[10004]} (на экране 2335), HP%/DEF%={buffs[10005]*100}%/{buffs[10007]*100}%.')
    print('Первый результат совпадает со старым экраном похожего меча (355823).')
    print('Остальные — расчётные кандидаты; тождество экземпляров и ступени не доказаны.')
    print('Разницы не являются доказанными слагаемыми формулы личной БМ.')


if __name__ == '__main__':
    main()
