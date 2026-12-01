#!/usr/bin/env python3
"""Проверка УСЛОВНОЙ гипотезы на имеющейся серии, не серверная формула.

Входные БМ взяты с шести снимков; предметные мощности — кандидатные результаты
из audit_marlena_equipment.py, а базовые характеристики — две сторонние таблицы.
Округление намеренно не подбирается. Здесь только четыре перехода Марлены;
проверка на Клэр — отдельно в predict_claire_equipment_test.py. Параметры
предметов и числа вики не доказаны как вход сервера.
"""
from decimal import Decimal as D

# Отдельные публичные таблицы расходятся по округлению даже по базовым величинам.
# Источник A: wiki-last-asylum.com/en/wiki/hero-marlena — строка суммарных статов
# 150 уровня и 50 звёзд из last-asylum-wiki.vercel.app/heroes/marlena/.
# Источник B: lastasylum.gg/en/heroes/marlena — суммы напечатанных строк
# уровня 150 и 50 звёзд, не гарантируют равенства результату округления суммы.
SOURCES = {
    'A (сторонняя вики)': (D(1297055), D(23797), D(14534)),
    'B (сумма строк другой вики)': (D(1297054), D(23795), D(14533)),
}
OBSERVATIONS = (
    ('меч', 400441, 355823, 'atk'),
    ('перчатки', 462948, 418328, 'atk'),
    ('броня', 218693, 193507, 'hp_def'),
    ('сапоги', 188984, 163798, 'hp_def'),
)


def main():
    for label, (hp, atk, defense) in SOURCES.items():
        print(f'\n{label}: HP={hp}, ATK={atk}, DEF={defense}')
        for name, observed, item, kind in OBSERVATIONS:
            if kind == 'atk':
                extra = D('0.15') * D('12.5') * atk
            else:
                extra = D('0.085') * (D('0.15') * hp + D(7) * defense)
            prediction = D(item) + extra
            print(f'{name}: наблюдение={observed}; предмет={item}; '
                  f'предполагаемая добавка={extra}; прогноз={prediction}; '
                  f'отклонение={D(observed)-prediction}')
    print('\nПроверка простой общей floor-модели при условии известных целых БМ предметов:')
    residuals = [observed - item for _, observed, item, kind in OBSERVATIONS if kind == 'atk']
    print(f'  две добавки: {residuals}; разница {abs(residuals[1] - residuals[0])}')
    assert residuals == [44618, 44620]
    print('  При одной фиксированной добавке X и общем floor две дельты отличаются максимум на 1.')
    print('  Разница 2 отвергает такую простую модель при этих условных входах;')
    print('  это не исключает другие правила округления, взаимодействия или иные входы.')

    # Контрпример опровержению более широкой модели: используем НЕОКРУГЛЁННЫЕ
    # мощности предметов. ATK и дробная часть исходной БМ подобраны по тем же
    # кадрам, поэтому совпадение — проверка совместимости, а не предсказание.
    from decimal import ROUND_FLOOR
    floor = lambda x: int(x.to_integral_value(rounding=ROUND_FLOOR))
    unrounded_atk = D('23796.70')  # предположение, не измерено
    starting_power = D('3171346.900')  # предположение, не измерено
    extra_atk = D('0.15') * D('12.5') * unrounded_atk
    hp, _, defense = SOURCES['A (сторонняя вики)']
    extra_def = D('0.085') * (D('0.15') * hp + D(7) * defense)
    candidates = (
        ('сапоги', D('163798.55'), extra_def, 3360330),
        ('броня', D('193507.68'), extra_def, 3579023),
        ('перчатки', D('418328.76'), extra_atk, 4041971),
        ('меч', D('355823.00'), extra_atk, 4442412),
    )
    print('\nОдин подобранный контрпример с дробной мощью предметов:')
    print(f'  старт={starting_power}, условная базовая ATK={unrounded_atk}')
    power = starting_power
    for name, raw_item, extra, displayed in candidates:
        before = floor(power)
        power += raw_item + extra
        assert floor(power) == displayed
        print(f'  +{name}: до floor={power}; экран={floor(power)}; дельта={floor(power)-before}')
    print('  Это одна подгонка с неизвестными входами, не доказанная серверная формула.')
    print('\nГипотеза подмечена по этим четырём наблюдениям; проверка Клэр — отдельный скрипт.')
    print('Она не равна точной формуле: нет правила округления, доказательства входов и полной БМ.')


if __name__ == '__main__':
    main()
