#!/usr/bin/env python3
"""Эталон планировщика «Король демонов» (повторяет DemonKingPlanner.java).

Вход: профиль Помощника (cnn_heroes из журнала) и helper_data.json (hero_skills, demon_kit).
Выход: для каждого типа короля — пятёрка героев и раскладка мечей/наручей.

Модель (то же в Java):
  урон героя = атака в бою × Σ(значение навыка × попадания × число применений за бой)
               × личные бонусы × бонус события (+50% классу) × урон по монстрам;
  атака в бою = атака карточки − свои меч и наручи + назначенные меч и наручи,
               × (1 + бонус фракции + баффы атаки отряда).
  Бонус фракции: 5 одного класса +20%, 4 → +15%, 3+2 → +10%, 3 → +5%.
Король почти не бьёт (ЗНАНИЯ/37) — броня, сапоги, лечение и танки в расчёт не идут.

Из диаграммы характеристик героя (chart_sections обхода), если она прочитана:
  шанс крита = 5% (база Formula 50002) + «Шанс крита↑» без своего снаряжения + назначенный меч;
  крит бьёт ×(2 + «Урон крита↑») (Formula 50004: max(1, n9·(2+n10−n11))), сопротивления у короля нет;
  ожидание прямого удара = 1 + шанс × (1 + урон крита); на горение и кровотечение крит не действует (50007);
  «Скорость перезарядки навыков» делит КД навыков 2 и 3; «Урон монстрам↑» и «Урон героя-класса↑» — множители.
"""
import itertools
import json
import sys

KING_BONUS = {"Колдун": "Воин", "Рейнджер": "Колдун", "Воин": "Рейнджер"}  # король -> класс с +50%
BASE_CRIT = 0.05   # Formula 50002: max(0, 0.05 + n1 − n2)
CRIT_BASE_MULT = 2.0  # Formula 50004: крит ×(2 + урон крита − сопротивление)
LEVEL_GAMMA = 1.0
CAST_SECONDS = 1.5  # время применения навыка, автоатака в это время не идёт (допущение)


def faction_bonus(classes):
    counts = sorted((classes.count(c) for c in set(classes)), reverse=True)
    if counts[0] >= 5:
        return 0.20
    if counts[0] == 4:
        return 0.15
    if counts[0] == 3:
        return 0.10 if len(counts) > 1 and counts[1] == 2 else 0.05
    return 0.0


def scale_value(skill, level, tier, comp=None):
    sc = skill.get("scale")
    if not sc:
        return 0.0
    tiers = sc["tiers"]
    row = tiers[max(0, min(tier, len(tiers) - 1))]
    m = sc["maxLv"]
    lv = max(1, min(level, m))
    t = ((lv - 1) / (m - 1)) ** LEVEL_GAMMA if m > 1 else 1.0
    vals = [a + (b - a) * t for a, b in row]
    if comp is not None:
        return vals[min(comp, len(vals) - 1)]
    return max(vals)


def pct(v):
    try:
        return float(str(v).replace("%", "").replace(",", ".").strip()) / 100
    except ValueError:
        return 0.0


def chart(raw):
    """Нужные строки диаграммы характеристик: {заголовок: (итог, {источник: значение})}."""
    out = {}
    for sec in raw.get("chart_sections") or []:
        out[sec.get("title", "")] = (pct(sec.get("total")), {r.get("label"): pct(r.get("value")) for r in sec.get("rows") or []})
    return out


def by_tier(arr, tier):
    return arr[max(0, min(tier, len(arr) - 1))]


def casts(cd, init, fight):
    if fight < init:
        return 0
    return int((fight - init) // cd) + 1


class Hero:
    def __init__(self, raw, catalog, kit):
        self.name = raw["name"]
        key = f"{self.name} ({raw.get('rarity')})"
        self.key = key if key in catalog else self.name
        self.entry = catalog[self.key]
        self.kit = kit["heroes"][self.key]
        self.cls = self.entry["c"]
        self.atk = float(raw["attack"])
        s = raw.get("skills") or {}
        self.levels = (s.get("levels") or [1, 1, 1, 1, 0]) + [0] * 5
        self.stars = (s.get("stars") or [0, 0, 0, 0, 0]) + [0] * 5
        self.awaken = int(raw.get("awaken_level") or 0)
        self.squad = str(raw.get("squad") or "")
        self.gear = {}
        for slot in ("tl", "bl"):
            g = (raw.get("equipment_slots") or {}).get(slot) or {}
            if g.get("equipped"):
                self.gear[slot] = Item(self.name, slot, g)
        ch = chart(raw)
        crit_total, crit_rows = ch.get("Шанс крита ↑", (None, {}))
        gear_crit = crit_rows.get("Снаряжение")
        if gear_crit is not None and "tl" in self.gear:
            # в диаграмме — меч целиком, со звёздами и вехами уровней (в base_stats_summary их нет)
            self.gear["tl"].crit = max(0.0, gear_crit - (self.gear["bl"].crit if "bl" in self.gear else 0.0))
        self.crit_other = max(0.0, crit_total - (gear_crit or 0.0)) if crit_total is not None else 0.0
        self.crit_dmg = ch.get("Урон крита ↑", (0.0, {}))[0]
        self.cdr = ch.get("Скорость перезарядки навыков", (0.0, {}))[0]
        self.monster_chart = ch.get("Урон монстрам ↑", (0.0, {}))[0]
        self.class_dmg = next((v[0] for k, v in ch.items() if k.startswith("Урон героя-") and k.endswith("↑")), 0.0)

    def skill(self, slot):
        return next((x for x in self.entry["skills"] if x["slot"] == slot), None)

    def sval(self, slot, comp=None):
        s = self.skill(slot)
        if s is None:
            return 0.0
        return scale_value(s, self.levels[slot - 1], self.stars[slot - 1], comp)

    def own_gear_atk(self):
        return sum(i.atk for i in self.gear.values())

    def own_gear_crit(self):
        return sum(i.crit for i in self.gear.values())

    def cd(self, cd):
        return cd / (1 + self.cdr)

    def crit_mult(self, chance):
        return 1 + min(1.0, max(0.0, chance)) * (CRIT_BASE_MULT - 1 + self.crit_dmg)


class Item:
    def __init__(self, owner, slot, g):
        self.owner, self.slot = owner, slot
        self.atk = float(g.get("hero_bonus_atk_exact") or g.get("card_base_atk") or 0)
        self.crit = 0.0
        for part in (g.get("base_stats_summary") or "").split(";"):
            if "крит" in part.lower() and "%" in part:
                try:
                    self.crit += float(part.split("+")[-1].replace("%", "").replace(",", ".").strip()) / 100
                except ValueError:
                    pass
        self.label = f"{g.get('rarity', '?')} {g.get('level', '')}".strip()
        self.bm = g.get("bm")


def cast_count(h, fight):
    """Применения слотов 2 и 3 за бой, включая навыки без урона."""
    n = 0
    for slot in (2, 3):
        s = h.skill(slot)
        if s is None:
            continue
        row = h.kit["sk"].get(str(slot))
        cd = (row or {}).get("cd") or s.get("cd") or 5.0
        init = (row or {}).get("init") or cd
        n += casts(h.cd(cd), h.cd(init), fight)
    return n


def hero_multiplier(h, team, kit):
    """Сумма «% атаки × попадания» за бой (без атаки): прямые удары, горение/кровотечение; личный множитель."""
    fight = kit["fight_s"]
    total = 0.0
    dots = 0.0
    for slot_s, row in h.kit["sk"].items():
        slot = int(slot_s)
        tier = h.stars[slot - 1]
        hits = by_tier(row["h"], tier)
        aw = h.kit.get("aw") or {}
        if slot == 3 and h.awaken >= 10 and aw.get("lv10_slot3_hits"):
            hits = aw["lv10_slot3_hits"]
        per_hit = h.sval(slot)
        if slot == 3 and h.awaken >= 10 and aw.get("lv10_slot3_bonus"):
            per_hit *= 1 + aw["lv10_slot3_bonus"] / 100
        dot = by_tier(row["dot"], tier) if row.get("dot") else 0.0
        if slot == 1:
            n = max(0.0, fight - CAST_SECONDS * cast_count(h, fight)) / h.entry.get("atkCd", 1.0)
        else:
            n = casts(h.cd(row["cd"]), h.cd(row["init"]), fight)
        total += n * hits * per_hit
        dots += n * hits * dot
    aw = h.kit.get("aw") or {}
    same = sum(1 for x in team if x.cls == h.cls)
    if h.awaken >= 20 and aw.get("lv20_opening"):
        total += aw["lv20_opening"][0] * aw["lv20_opening"][1]
    if h.awaken >= 20 and aw.get("lv20_ult_extra"):
        ult = h.kit["sk"].get("2")
        if ult:
            total += casts(h.cd(ult["cd"]), h.cd(ult["init"]), fight) * aw["lv20_ult_extra"][0] * min(aw["lv20_ult_extra"][1], aw.get("charges_per_class", 0) * same)
    if h.awaken >= 1 and aw.get("burn_stack_per_class"):
        dots += aw["burn_stack_per_class"] * same * aw.get("burn_uptime", 1) * fight
    mult = 1.0
    if h.awaken >= 1 and aw.get("charges_per_class"):
        mult *= 1 + aw["charges_per_class"] * same * aw.get("charge_pct", 1) / 100 * 0.6
    return total / 100.0, dots / 100.0, mult


def self_crit(h):
    """Шанс крита от своих пассивов (средний по времени действия)."""
    return sum(h.sval(p["slot"], p.get("comp")) / 100 * p.get("uptime", 1.0) for p in h.kit.get("pas", []) if p["kind"] == "self_crit")


def evaluate(team, king, kit, items_tl, items_bl, fixed=None):
    """team: список Hero; items_*: список Item (пул). Возвращает (урон, раскладка, по героям)."""
    bonus_cls = KING_BONUS[king]
    classes = [h.cls for h in team]
    fb = faction_bonus(classes)
    base = {}
    for h in team:
        base[h.name] = hero_multiplier(h, team, kit)
    # баффы атаки отряда (в процентах)
    atk_buff = {h.name: fb for h in team}
    monster = {h.name: 0.0 for h in team}
    for src in team:
        for p in src.kit.get("pas", []):
            v = src.sval(p["slot"], p.get("comp")) / 100
            k = p["kind"]
            star2 = src.stars[p["slot"] - 1]
            if k == "atk_class":
                for h in team:
                    if h.cls == p["cls"]:
                        atk_buff[h.name] += v
            elif k == "atk_all_uptime":
                dur = p.get("dur3", p["dur"]) if star2 >= 3 else p["dur"]
                for h in team:
                    atk_buff[h.name] += v * min(1.0, dur / p["cd"])
            elif k == "monster_team":
                for h in team:
                    monster[h.name] += v
            elif k == "monster_class_uptime":
                dur = p.get("dur2", p["dur"]) if star2 >= 2 else p["dur"]
                for h in team:
                    if h.cls == p["cls"] and h is not src:
                        monster[h.name] += v * min(1.0, dur / p["cd"])
    # раскладка: лучшие предметы — героям с наибольшим уроном на единицу атаки
    def value_per_atk(h):
        m, dm, pm = base[h.name]
        cls_bonus = 1.5 if h.cls == bonus_cls else 1.0
        e = h.crit_mult(BASE_CRIT + h.crit_other + self_crit(h))
        return (m * e + dm) * pm * cls_bonus * (1 + atk_buff[h.name])
    order = sorted(team, key=value_per_atk, reverse=True)
    assign = {}
    for slot, pool in (() if fixed is not None else (("tl", items_tl), ("bl", items_bl))):
        best = sorted(pool, key=lambda i: (i.atk, i.crit), reverse=True)[:len(team)]
        for h, it in zip(order, best):
            assign[(h.name, slot)] = it
    if fixed is not None:
        assign = dict(fixed)
    atk_now = {}
    crit_now = {}
    for h in team:
        a = h.atk - h.own_gear_atk() + sum(assign[(h.name, s)].atk for s in ("tl", "bl") if (h.name, s) in assign)
        atk_now[h.name] = a
        crit_now[h.name] = sum(assign[(h.name, s)].crit for s in ("tl", "bl") if (h.name, s) in assign)
    # пассивы, зависящие от атаки (топ-N)
    for src in team:
        for p in src.kit.get("pas", []):
            k = p["kind"]
            if k not in ("monster_top", "atk_top_uptime"):
                continue
            v = src.sval(p["slot"], p.get("comp")) / 100
            cand = [h for h in team if k == "atk_top_uptime" or h.cls == p["cls"]]
            cand.sort(key=lambda h: atk_now[h.name], reverse=True)
            for h in cand[:p["n"]]:
                if k == "monster_top":
                    monster[h.name] += v
                else:
                    star2 = src.stars[p["slot"] - 1]
                    dur = p.get("dur2", p["dur"]) if star2 >= 2 else p["dur"]
                    atk_buff[h.name] += v * min(1.0, dur / p["cd"])
    per = {}
    total = 0.0
    for h in team:
        m, dm, pm = base[h.name]
        self_mult = pm
        for p in h.kit.get("pas", []):
            v = h.sval(p["slot"], p.get("comp")) / 100
            if p["kind"] == "self_dmg":
                self_mult *= 1 + v
            elif p["kind"] == "self_atk":
                self_mult *= 1 + v
        e = h.crit_mult(BASE_CRIT + h.crit_other + crit_now[h.name] + self_crit(h))
        cls_bonus = 1.5 if h.cls == bonus_cls else 1.0
        d = (atk_now[h.name] * (1 + atk_buff[h.name]) * (m * e + dm) * self_mult * cls_bonus
             * (1 + monster[h.name] + h.monster_chart) * (1 + h.class_dmg))
        per[h.name] = d
        total += d
    return total, assign, per


def load(log_path, data_path):
    data = json.load(open(data_path, encoding="utf-8"))
    doc = json.load(open(log_path, encoding="utf-8"))
    raw = doc["cnn_heroes"] if "cnn_heroes" in doc else doc["profile"]["cnn_heroes"]
    heroes = [Hero(r, data["hero_skills"], data["demon_kit"]) for r in raw if r.get("attack")]
    return heroes, data["demon_kit"]


def plan(heroes, kit, king, top=3):
    items_tl = [h.gear["tl"] for h in heroes if "tl" in h.gear]
    items_bl = [h.gear["bl"] for h in heroes if "bl" in h.gear]
    results = []
    for team in itertools.combinations(heroes, 5):
        total, assign, per = evaluate(list(team), king, kit, items_tl, items_bl)
        results.append((total, team, assign, per))
    results.sort(key=lambda r: r[0], reverse=True)
    return results[:top]


def expected(log, data_path, out_path):
    """Эталон для scripts/test_demon_king_planner.py: лучший состав каждого короля и оценки нескольких пятёрок."""
    heroes, kit = load(log, data_path)
    items_tl = [h.gear["tl"] for h in heroes if "tl" in h.gear]
    items_bl = [h.gear["bl"] for h in heroes if "bl" in h.gear]
    names = [h.name for h in heroes]
    probes = [
        ["Марлена", "Анни", "Синтия", "Клэр", "Харпер"],
        ["Марлена", "Клэр", "Даскал", "Артур", "Харпер"],
        ["Синтия", "Красная Леди", "Шэдоу", "Эш", "Луи"],
        ["Анни", "Джокер", "Хастар", "Стеллар", "Ульфрид"],
        ["Зоя", "Селия", "Кессо", "Сивир", "Белла"],
    ]
    out = {"kings": [], "probes": []}
    for king in KING_BONUS:
        total, team, assign, per = plan(heroes, kit, king, 1)[0]
        out["kings"].append({
            "king": king, "total": total, "team": [h.name for h in team],
            "assign": {f"{n}|{s}": it.owner for (n, s), it in assign.items()},
            "per": {k: v for k, v in per.items()},
        })
        for pr in probes:
            team = [heroes[names.index(n)] for n in pr]
            t, a, pe = evaluate(team, king, kit, items_tl, items_bl)
            out["probes"].append({"king": king, "team": pr, "total": t})
    json.dump(out, open(out_path, "w", encoding="utf-8"), ensure_ascii=False, indent=1)


if __name__ == "__main__" and len(sys.argv) > 1 and sys.argv[1] == "--expected":
    expected("scripts/fixtures/demon_king/profile_20261215.json", "asylum_helper_apk/assets/helper_data.json",
             "scripts/fixtures/demon_king/expected_plan.json")
    sys.exit(0)

if __name__ == "__main__":
    log = sys.argv[1] if len(sys.argv) > 1 else "scripts/fixtures/demon_king/profile_20261215.json"
    heroes, kit = load(log, "asylum_helper_apk/assets/helper_data.json")
    for king in ("Колдун", "Рейнджер", "Воин"):
        print(f"=== Король: {king} скверны (+50% {KING_BONUS[king]})")
        for total, team, assign, per in plan(heroes, kit, king):
            print(f"  {total/1e6:9.2f}  " + ", ".join(f"{h.name}({h.cls[0]}) {per[h.name]/1e6:.1f}" for h in team))
        total, team, assign, per = plan(heroes, kit, king, 1)[0]
        for (n, s), it in sorted(assign.items()):
            print(f"     {n:13} {s}: {it.label} от {it.owner}")

