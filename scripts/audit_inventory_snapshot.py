#!/usr/bin/env python3
"""Сверка сумок с историческими обзорами, не расчёт текущих запасов."""

def format_minutes(minutes):
    days, rem = divmod(minutes, 1440)
    hours, mins = divmod(rem, 60)
    return f'{days}д {hours}ч {mins}мин'

if __name__ == '__main__':
    energy = 319 * 10 + 65 * 50
    diamonds = 1 * 10000 + 10 * 5000 + 2 * 100 + 5 * 10 + 53 * 5 + 21539
    iron, charcoal = 14 * 1000, 18 * 10000 + 50 * 1000 + 350 * 100
    accel = {
        'универсальные': 10 * 480 + 25 * 180 + 45 * 60 + 153 * 5 + 22628,
        'строительство': 386 * 5 + 50,
        'исследование': 5 * 480 + 10 * 60 + 1033 * 5 + 1234,
        'обучение': 480 + 103 * 5 + 780,
        'лечение': 2348 * 5 + 212,
    }
    assert (energy, diamonds, iron, charcoal) == (6440, 82054, 14000, 265000)
    assert list(accel.values()) == [35393, 1980, 9399, 1775, 11952]
    print('энергия в предметах:', energy)
    print('алмазы в предметах:', diamonds, 'плюс 210 в наличии =', diamonds + 210)
    print('железная руда/уголь в предметах:', iron, charcoal)
    for k, v in accel.items():
        print(k, format_minutes(v))
