#!/usr/bin/env python3
"""Предварительный условный прогноз, НЕ проверка серверной формулы.

Запуск: python3 scripts/predict_claire_equipment_test.py /tmp/la/cache/dec
Сопоставление с позднее полученным снимком: 365933, но исходный кадр старше
на 5 часов 20 минут, поэтому неизменность остальных условий не подтверждена.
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
    item_power = math.floor(sum(equipment_power(strengthen, strengthen_default,
                                                promotion, promotion_default,
                                                bid, level, star, stage)))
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
    print("Неизменность условий между кадрами и серверное округление не установлены.")


if __name__ == "__main__":
    main()
