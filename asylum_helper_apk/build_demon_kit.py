#!/usr/bin/env python3
"""Генератор раздела demon_kit в asylum_helper_apk/assets/helper_data.json.

Это таблица «как герой наносит урон», нужная Помощнику, чтобы самому решить состав
против Короля демонов (DemonKingPlanner.java). В раздел не попадает ничего об аккаунте
игрока: только механика героев. Уровни навыков, звёзды, пробуждение, атака и снаряжение
Помощник берёт из своего профиля (то, что прочитал обход героев).

Источники:
  * hero_skills (тот же helper_data.json) — описания навыков, значения по уровням/звёздам;
  * data/wiki_last_asylum/hero_model.json — КД и первая перезарядка навыков (initCd), длина боя модели.

Таблица целей (HITS) составлена вручную по описаниям навыков. У короля 5 целей
(hero 141001–141005, ЗНАНИЯ/37). Допущения, проверить отчётами боёв:
  * «в радиусе / в области» — 3 цели из 5 (AREA);
  * «всем врагам» — 5 (ALL); «перед собой» — 2 (FRONT);
  * питомец Кессо бьёт раз в секунду 10 с.
Значение навыка из hero_skills.scale считается уроном одного попадания.
"""
import json
import os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
HELPER_DATA = os.path.join(ROOT, "asylum_helper_apk", "assets", "helper_data.json")
HERO_MODEL = os.path.join(ROOT, "data", "wiki_last_asylum", "hero_model.json")

AREA, ALL, FRONT = 3, 5, 2
FIGHT_SECONDS = 30  # как в hero_model.json; настоящая длина боя короля не показана

# герой -> слот -> попаданий за применение по звёздному ярусу (0★-ярус, 1, 2, 3[, 4])
# Последнее значение повторяется на старших ярусах.
HITS = {
    "Анни": {1: [1], 2: [2, 3], 3: [AREA]},
    "Артур": {1: [1], 2: [AREA]},
    "Эш": {1: [1], 2: [1], 3: [2]},
    "Эш (UR)": {1: [1], 2: [1], 3: [2]},
    "Белл": {1: [1]},
    "Белла": {1: [1], 2: [AREA]},
    "Бестар": {1: [1], 2: [AREA], 3: [1]},
    "Билли": {1: [1], 2: [AREA], 3: [1]},
    "Селия": {1: [1], 2: [3], 3: [2]},
    "Клэр": {1: [1], 2: [AREA], 3: [5]},
    "Клэр (UR)": {1: [1], 2: [AREA], 3: [5]},
    "Синтия": {1: [1], 2: [AREA, AREA, ALL], 3: [3]},
    "Даскал": {1: [1], 3: [1]},
    "Дюран": {1: [1], 2: [2 * FRONT], 3: [1]},
    "Гренвальд": {1: [1], 2: [AREA], 3: [1]},
    "Гриффит": {1: [1], 3: [1]},
    "Харпер": {1: [1]},
    "Хастар": {1: [1], 2: [FRONT], 3: [1]},
    "Джокер": {1: [1], 2: [2, 2, 2, 3], 3: [2]},
    "Кафа": {1: [1], 2: [AREA], 3: [1]},
    "Кессо": {1: [1], 2: [10], 3: [2, 2, 3]},
    "Луи": {1: [1], 2: [AREA]},
    "Люциус": {1: [1], 2: [1], 3: [1]},
    "Марлена": {1: [1], 2: [3, 4, 4, 5], 3: [AREA]},
    "Николь": {1: [1], 2: [ALL]},
    "Красная Леди": {1: [1], 2: [2, 2, 3], 3: [1]},
    "Робин": {1: [1], 2: [7], 3: [1]},
    "Шэдоу": {1: [3], 2: [ALL], 3: [AREA]},
    "Сивир": {1: [1], 2: [2, 2, 3], 3: [1]},
    "Стеллар": {1: [1], 3: [AREA]},
    "Ульфрид": {1: [1], 2: [1]},
    "Уильям": {1: [1], 2: [1], 3: [2]},
    "Зоя": {1: [1], 2: [3, 4, 4, 5], 3: [3 * AREA]},
}

# Периодический урон (% атаки на одно попадание за применение) по ярусу.
DOT = {
    "Анни": {2: [500, 500, 1400], 3: [200, 400]},   # Горение 100%/с × 5 с; ★2 +900% по горящей; Подарок 2 с, ★1 4 с
    "Бестар": {2: [105], 3: [90]},                     # Кровотечение 15%×7 с; 30%×3 с
    "Джокер": {3: [0, 0, 0, 1200]},                    # ★3 Горение 400%/с × 3 с
}

# Пассивы и баффы. kind:
#   self_dmg / self_atk / self_crit — самому герою; значение — scale слота (компонента comp);
#   atk_class — атака всем героям класса cls; monster_team — урон по монстрам всему отряду;
#   monster_top — урон по монстрам n героям класса cls с наибольшей атакой;
#   atk_all_uptime — атака всем на dur с из КД cd (dur3 — с ★3); atk_top_uptime — n с наибольшей атакой;
#   monster_class_uptime — урон по монстрам классу cls на dur с из cd.
PASSIVES = {
    "Марлена": [{"kind": "self_dmg", "slot": 4}],
    "Анни": [{"kind": "self_dmg", "slot": 4}],
    "Гренвальд": [{"kind": "self_dmg", "slot": 4}],
    "Бестар": [{"kind": "self_dmg", "slot": 4}],
    "Красная Леди": [{"kind": "self_atk", "slot": 4}],
    "Сивир": [{"kind": "self_atk", "slot": 4}],
    "Зоя": [{"kind": "self_crit", "slot": 4}],
    "Синтия": [{"kind": "self_crit", "slot": 4}, {"kind": "self_crit", "slot": 2, "comp": 0, "uptime": 0.5}],
    "Джокер": [{"kind": "self_crit", "slot": 4}],
    "Харпер": [{"kind": "atk_class", "slot": 4, "cls": "Воин"},
               {"kind": "atk_all_uptime", "slot": 2, "dur": 5, "dur3": 10, "cd": 14}],
    "Белл": [{"kind": "atk_class", "slot": 4, "cls": "Рейнджер"},
             {"kind": "atk_top_uptime", "slot": 2, "n": 2, "dur": 5, "dur2": 7, "cd": 14}],
    "Николь": [{"kind": "atk_class", "slot": 4, "cls": "Колдун"}],
    "Клэр": [{"kind": "monster_top", "slot": 4, "n": 3, "cls": "Воин"}],
    "Клэр (UR)": [{"kind": "monster_top", "slot": 4, "n": 3, "cls": "Воин"}],
    "Эш": [{"kind": "monster_top", "slot": 4, "n": 2, "cls": "Рейнджер"}],
    "Эш (UR)": [{"kind": "monster_top", "slot": 4, "n": 2, "cls": "Рейнджер"}],
    "Селия": [{"kind": "monster_team", "slot": 4, "comp": 0}],
    "Стеллар": [{"kind": "monster_class_uptime", "slot": 2, "cls": "Колдун", "dur": 5, "dur2": 7, "cd": 7}],
}

# Пробуждение (ЗНАНИЯ/35, awakenSkills): что учитывает планировщик.
AWAKEN = {
    "Марлена": {"charges_per_class": 2, "charge_pct": 1, "lv10_slot3_hits": ALL, "lv20_opening": [2500, 3]},
    "Синтия": {"charges_per_class": 4, "charge_pct": 1, "lv10_slot3_bonus": 20, "lv20_ult_extra": [60, 10]},
    "Анни": {"burn_stack_per_class": 35, "burn_uptime": 0.7, "lv10_slot3_bonus": 15},
}


def main():
    data = json.load(open(HELPER_DATA, encoding="utf-8"))
    skills = data["hero_skills"]
    model = json.load(open(HERO_MODEL, encoding="utf-8"))
    init_cd = {}
    for h in model["heroes"]:
        init_cd[h["name"]["ru"]] = {str(s["slot"]): s.get("initCd") for s in h.get("skills", []) if s.get("cd")}
    missing = sorted(set(skills) - set(HITS))
    if missing:
        raise SystemExit("нет таблицы целей для: " + ", ".join(missing))
    kit = {"fight_s": FIGHT_SECONDS, "area": AREA, "all": ALL, "heroes": {}}
    for name, entry in skills.items():
        base = name.split(" (")[0]
        sk = {}
        for slot, hits in HITS[name].items():
            s = next((x for x in entry["skills"] if x["slot"] == slot), None)
            if s is None or "scale" not in s:
                raise SystemExit(f"{name}: нет scale у слота {slot}")
            row = {"h": hits}
            if slot != 1:
                row["cd"] = s.get("cd") or 5.0
                ic = (init_cd.get(base) or {}).get(str(slot))
                row["init"] = ic if ic is not None else row["cd"]
            dot = DOT.get(name, {}).get(slot)
            if dot:
                row["dot"] = dot
            sk[str(slot)] = row
        h = {"sk": sk}
        if name in PASSIVES:
            h["pas"] = PASSIVES[name]
        if base in AWAKEN and name == base:
            h["aw"] = AWAKEN[base]
        kit["heroes"][name] = h
    data["demon_kit"] = kit
    with open(HELPER_DATA, "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, separators=(",", ":"))
    print("demon_kit:", len(kit["heroes"]), "героев")


if __name__ == "__main__":
    main()
