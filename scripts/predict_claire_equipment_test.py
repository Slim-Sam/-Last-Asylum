#!/usr/bin/env python3
"""Предварительный условный прогноз, НЕ проверка серверной формулы.

Запуск: python3 scripts/predict_claire_equipment_test.py /tmp/la/cache/dec
Сопоставление с позднее полученным снимком: 365933. Исходный кадр старше
на 5 часов 20 минут; игрок подтвердил, что изменений не было.
Источник базовых характеристик — внешняя вики.
"""
import math
import sys
from decimal import Decimal
from pathlib import Path

from audit_marlena_equipment import equipment_power, load_table, number


def main():
    root = Path(sys.argv[1])
    strengthen, strengthen_default = load_table(root / "EquipmentStrengthen.luac", 436)
    promotion, promotion_default = load_table(root / "EquipmentPromotion.luac", 88)
    # Внешняя вики: UR Claire, уровень 150 и полный звёздный ряд.
    atk = Decimal(22679)
    bid, level, star, stage = 100501, 60, 4, 0
    raw_item_power = sum(equipment_power(strengthen, strengthen_default,
                                         promotion, promotion_default,
                                         bid, level, star, stage))
    item_power = math.floor(raw_item_power)
    bonuses = {}
    for row, default in ((strengthen[str(bid * 1000 + level)], strengthen_default),
                         (promotion[str(bid * 100 + star * 10 + stage)], promotion_default)):
        for benefit in row.get("equipBenefit", default.get("equipBenefit", {})).values():
            t = benefit["Type"]
            bonuses[t] = bonuses.get(t, Decimal(0)) + number(benefit["Value"])
    percent = bonuses[10006]
    hypothetical_delta = Decimal(item_power) + percent * Decimal("12.5") * atk
    assert item_power == 324827 and percent == Decimal("0.145")
    assert hypothetical_delta == Decimal("365932.6875")
    print(f"Условный меч {bid}, уровень {level}, звёзды/этап {star}/{stage}:")
    print(f"Клиентская мощь {item_power}; бонус атаки {percent * 100}%")
    print(f"При базовой атаке {atk} предполагаемая дельта {hypothetical_delta} без округления")
    observed = Decimal(3665465 - 3299532)
    print(f"Разница разновременных кадров {observed}; остаток {observed - hypothetical_delta}")
    assert raw_item_power == Decimal('324827.5')
    # Это подгонка дробной части базового состояния, не наблюдаемая величина.
    example_baseline = Decimal('3299532.5')
    example_power = example_baseline + raw_item_power + percent * Decimal('12.5') * atk
    assert math.floor(example_power) == 3665465
    print(f"Подобранный пример с дробной мощью предмета {raw_item_power}: "
          f"{example_power} -> {math.floor(example_power)}")

    # Проверка характеристик — отдельная от проверки БМ: учтены накопленные
    # дополнительные бонусы всех пройденных уровней и этапов продвижения.
    extras = {}
    rows = [(strengthen.get(str(bid * 1000 + lv)), strengthen_default)
            for lv in range(level + 1)]
    rows += [(promotion.get(str(bid * 100 + st * 10 + sub)), promotion_default)
             for st in range(star + 1)
             for sub in range((stage if st == star else 4) + 1)]
    for row, default in rows:
        if row is not None:
            for benefit in row.get("equipAdditionalBenefit", default.get("equipAdditionalBenefit", {})).values():
                typ = benefit["Type"]
                extras[typ] = extras.get(typ, Decimal(0)) + number(benefit["Value"])
    assert bonuses[10003] == Decimal('10695.06')
    assert bonuses[10004] == Decimal('7190.75')
    assert extras[10003] == Decimal(1500)
    atk_loss = bonuses[10003] + extras[10003] + percent * atk
    def_loss = bonuses[10004] + extras.get(10004, Decimal(0))
    assert atk_loss == Decimal('15483.515') and def_loss == Decimal('7190.75')
    print(f"Прогноз потери ATK: {atk_loss}, разница экранных целых: {90347-74864}")
    print(f"Прогноз потери DEF: {def_loss}, разница экранных целых: {67785-60594}")
    print("Отклонения совместимы с floor по конечным значениям, но не доказывают его.")
    print("Игрок подтвердил неизменность других условий; серверное округление неизвестно.")


def transfer_prediction():
    """Conditional stat transfer; screen inputs are historical, not an observation."""
    D = Decimal
    # Exact candidate values from v1.0.124, consistent with item windows.
    old_flat = {'atk': D('20965.76'), 'hp': D('1247150.77'), 'def': D('11621.45')}
    new_flat = {'atk': D('22148.23'), 'hp': D('1280259.87'), 'def': D('12094.45')}
    base = {'atk': D('22679'), 'hp': D('1386507'), 'def': D('14694')}
    old_total = {'atk': D('90347'), 'hp': D('8072068'), 'def': D('67785')}
    # level + star from wiki; DEF rounded rows 11430 + 3264 = 14694.
    # HP and DEF equipment bonuses are both 17% in both observed sets.
    dp = {'atk': D('.01'), 'hp': D(0), 'def': D(0)}
    print('\nПеренос четырёх вещей: модель для Клэр (не проверка результата в игре):')
    for stat in ('atk', 'hp', 'def'):
        change = new_flat[stat] - old_flat[stat] + dp[stat] * base[stat]
        print(f'{stat}: {old_total[stat]} + ({new_flat[stat]} − {old_flat[stat]}) '
              f'+ {dp[stat]}×{base[stat]} = ~{old_total[stat] + change}')
    assert new_flat['atk'] - old_flat['atk'] + dp['atk'] * base['atk'] == D('1409.26')
    assert new_flat['hp'] - old_flat['hp'] == D('33109.10')
    assert new_flat['def'] - old_flat['def'] == D('473.00')
    # Independent Marlena before/after panel, rounded wiki base ATK 18511+5286.
    predicted = new_flat['atk'] + D('.30') * D('23797')
    observed = D(98534 - 69247)
    assert abs(predicted - observed) < 2
    print(f'Проверка Марлены: прогноз дельты ATK {predicted}; экран {observed}; '
          'скрытые дроби и другие изменения не установлены.')
    print('Клэр: предполагаем старые 60/4 меч и наручи, старые 44/0 броня и сапоги, '
          'неизменность прочих источников и совпадение экземпляров; сервер не проверен.')


if __name__ == "__main__":
    main()
    transfer_prediction()
