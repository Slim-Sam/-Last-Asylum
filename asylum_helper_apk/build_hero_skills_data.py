#!/usr/bin/env python3
"""Генератор раздела hero_skills в asylum_helper_apk/assets/helper_data.json.
Источники (внутри репозитория, 100% воспроизводимо без внешних кэшей):
  1) data/wiki_last_asylum/pages.jsonl.gz — полные RU-страницы всех 31 героев + Клэр (UR),
     тир-лист, таблицы роста Lv.1..30/40 на 0★..4★, роль, приоритеты прокачки и эксклюзивное оружие.
  2) data/wiki_last_asylum/hero_model.json — боевой вклад (dmg/heal/shield), КД автоатаки и кастов.
  3) ЗНАНИЯ/35_Полные_RU_тексты_навыков_героев.md — HeroAwakenShow (Lv.1/10/20/30/40 для 6 UR)
     и продвинутый профиль Эш (UR) Сезона 2 (ID 5002111..5002151).
"""
import gzip
import json
import os
import re

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PAGES_GZ = os.path.join(ROOT, "data", "wiki_last_asylum", "pages.jsonl.gz")
HERO_MODEL = os.path.join(ROOT, "data", "wiki_last_asylum", "hero_model.json")
MD35_PATH = os.path.join(ROOT, "ЗНАНИЯ", "35_Полные_RU_тексты_навыков_героев.md")
HELPER_DATA = os.path.join(ROOT, "asylum_helper_apk", "assets", "helper_data.json")

SKIP_SLUGS = {
    "hero-skills", "hero-stars", "hero-awakening", "hero-unique-equipment",
    "hero-levels", "hero-shards", "hero-conversion", "hero-factions",
    "hero-gear", "hero-growth", "hero-honor", "hero-road", "hero-sources",
    "hero-teams", "hero-tier-list",
}

EW_NAMES = {
    "Шэдоу": "Призрачный кинжал",
    "Даскал": "Багровый двуручник",
    "Артур": "Каменный щит",
    "Луи": "Шипастые оковы",
    "Ульфрид": "Волчий коготь",
    "Билли": "Облик марионетки",
    "Харпер": "Рог барда",
    "Белл": "Крошечный барабан",
    "Николь": "Огненный плащ",
    "Зоя": "Лесной клинок",
    "Анни": "Леденцовая трость",
    "Синтия": "Лунный клинок",
    "Марлена": "Багровый меч",
    "Красная Леди": "Багровый клинок",
    "Джокер": "Карта иллюзий",
}

ROLE_RU = {"tank": "Танк", "dps": "Урон", "support": "Поддержка"}
CAMP_RU = {1: "Рейнджер", 2: "Колдун", 3: "Воин"}  # overridden by exact wiki faction below


def clean_wiki(s: str) -> str:
    s = re.sub(r":(?:skill|hero|item|building)-[a-z0-9-]+:\s*", "", s)
    s = re.sub(r"\[\[(?:[^|\]]+\|)?([^\]]+)\]\]", r"\1", s)
    s = re.sub(r"\[([^\]]+)\]\([^)]+\)", r"\1", s)
    s = s.replace("\u2009", " ").replace("\xa0", " ").replace("\\|", "|")
    s = re.sub(r"\*\*([^*]+)\*\*", r"\1", s)
    return re.sub(r"\s+", " ", s).strip()


def clean_color_tags(s: str) -> str:
    s = re.sub(r"\[c\]\[[0-9a-fA-F]+\]", "", s)
    s = s.replace("[-][/c]", "")
    return re.sub(r"\s+", " ", s).strip()


def parse_num_list(cell: str):
    """Parses '323,4% / 168%' or '1 183,88%' into [323.4, 168.0]."""
    cell = cell.replace("\u2009", "").replace("\xa0", "").replace(" ", "")
    parts = cell.split("/")
    vals = []
    for p in parts:
        m = re.search(r"-?\d+(?:[.,]\d+)?", p)
        if m:
            vals.append(round(float(m.group(0).replace(",", ".")), 2))
    return vals


def load_awaken_skills():
    """Extracts 6 x 5 HeroAwakenShow milestones (Lv.1, 10, 20, 30, 40) from MD35."""
    with open(MD35_PATH, encoding="utf-8") as f:
        md = f.read()
    idx = md.find("## HeroAwakenShow")
    end = md.find("\n## ", idx + 10)
    sec = md[idx:end if end > 0 else len(md)]

    by_id = {}
    for ln in sec.splitlines():
        m = re.match(r"^\d+\.\s+ID\s+([0-9,]+)\s+—\s+`(\{.*\})`", ln.strip())
        if not m:
            continue
        ids = [int(x) for x in m.group(1).split(",")]
        obj = json.loads(m.group(2))
        if not obj:
            continue
        for i in ids:
            by_id[i] = {
                "name": clean_color_tags(obj.get("awakenSkillName", "")),
                "desc": clean_color_tags(obj.get("awakenSkillDesc", "")),
            }

    hero_blocks = [
        ("Артур", 1),
        ("Марлена", 6),
        ("Шэдоу", 11),
        ("Синтия", 16),
        ("Анни", 21),
        ("Джокер", 26),
    ]
    milestones = [1, 10, 20, 30, 40]
    out = {}
    for hname, start_id in hero_blocks:
        arr = []
        for k, lv in enumerate(milestones):
            rec = by_id.get(start_id + k)
            if rec and rec["name"]:
                arr.append({"lv": lv, "name": rec["name"], "desc": rec["desc"]})
        if arr:
            out[hname] = arr
    return out


def parse_tier_list(md: str):
    tiers = {}
    cur_tier = None
    for ln in md.splitlines():
        mt = re.match(r"^##\s+Тир\s+([SABC])\b", ln.strip())
        if mt:
            cur_tier = mt.group(1)
            continue
        if ln.startswith("## ") and not ln.startswith("## Тир"):
            cur_tier = None
            continue
        if cur_tier and ln.strip().startswith("|") and "[[hero-" in ln:
            m = re.search(r"\[\[hero-[a-z0-9-]+\s*\\?\|\s*([^\]]+)\]\]", ln)
            if m:
                nm = m.group(1).strip()
                if nm == "Клэр (улучшенная)":
                    nm = "Клэр (UR)"
                tiers[nm] = cur_tier
    return tiers


def parse_hero_page(slug: str, md: str, model_by_ru: dict, tiers: dict, awaken_map: dict):
    m_name = re.search(r"^([^\n:]+):\s*навыки,\s*прокачка", md, re.M)
    ru_name = m_name.group(1).strip() if m_name else slug
    if ru_name == "Клэр (улучшенная)":
        ru_name = "Клэр (UR)"

    # Parse parameter table
    params = {}
    for ln in md.splitlines():
        if ln.startswith("|") and "---" not in ln:
            cells = [clean_wiki(c) for c in re.split(r"(?<!\\)\|", ln)[1:-1]]
            if len(cells) == 2 and cells[0] and cells[0] != "Параметр":
                params[cells[0]] = cells[1]

    faction_raw = params.get("Фракция", "").lower()
    if "воин" in faction_raw:
        faction = "Воин"
    elif "рейндж" in faction_raw:
        faction = "Рейнджер"
    elif "колдун" in faction_raw:
        faction = "Колдун"
    else:
        faction = ""

    role_raw = params.get("Роль", "").lower()
    if "танк" in role_raw:
        role = "Танк"
    elif "поддерж" in role_raw:
        role = "Поддержка"
    else:
        role = "Урон"

    rarity = params.get("Редкость", "SSR").strip()
    max_power_str = re.sub(r"\D", "", params.get("Максимальная мощь", "0"))
    max_power = int(max_power_str) if max_power_str else 0

    m_role_txt = re.search(r"\*\*Роль:\*\*\s*(.+)", md)
    m_worth_txt = re.search(r"\*\*Стоит ли качать:\*\*\s*(.+)", md)
    m_prio_txt = re.search(r"\*\*Приоритет навыков:\*\*\s*(.+)", md)

    base_lookup = "Клэр" if ru_name == "Клэр (UR)" else ru_name
    hm = model_by_ru.get(base_lookup, {})
    model_skills = {s["slot"]: s for s in hm.get("skills", [])}

    # Parse skills
    sec_splits = re.split(r"(?m)^###\s+(\d+)\.\s+", md)
    skills = []
    for i in range(1, len(sec_splits), 2):
        snum = int(sec_splits[i])
        body = re.split(r"(?m)^##\s+", sec_splits[i + 1])[0]
        lines = [ln.strip() for ln in body.splitlines() if ln.strip()]
        if not lines:
            continue
        sname = clean_wiki(lines[0])
        meta_parts = []
        desc_lines = []
        mode = "desc"
        star_rows = []
        scale_header = []
        scale_rows = []

        for ln in lines[1:]:
            if ln.startswith("!["):
                continue
            if ln.startswith("*Навык поддержки:"):
                continue
            if mode == "desc" and ln.startswith("*") and ln.endswith("*") and (
                "навык" in ln.lower() or "автоатака" in ln.lower()
            ):
                meta_parts = [p.strip() for p in ln.strip("* ").split("·")]
                continue
            if ln.startswith("Звёзды героя усиливают"):
                mode = "stars"
                continue
            if ln.startswith("**Как растёт"):
                mode = "scale"
                continue
            if ln.startswith("|"):
                if "---" in ln:
                    continue
                cells = [clean_wiki(c) for c in re.split(r"(?<!\\)\|", ln)[1:-1]]
                if mode == "stars" and len(cells) >= 2 and cells[0] != "Звёзды":
                    star_rows.append((cells[0], cells[1]))
                elif mode == "scale" and len(cells) >= 2:
                    if cells[0] == "Звёзды":
                        scale_header = cells
                    else:
                        scale_rows.append(cells)
                continue
            if mode == "desc":
                desc_lines.append(clean_wiki(ln))

        kind = meta_parts[0] if meta_parts else ("Навык поддержки" if "поддерж" in body.lower() else "Навык")
        dmg_type = ""
        cd = None
        unlock = ""
        for p in meta_parts[1:]:
            pl = p.lower()
            if "урон" in pl:
                dmg_type = p
            elif "перезарядка" in pl:
                mc = re.search(r"(\d+(?:[.,]\d+)?)", p)
                if mc:
                    cd = float(mc.group(1).replace(",", "."))
            elif "открывается" in pl:
                unlock = p.split(":", 1)[-1].strip()

        # True slot index in the 5-slot game grid (SR heroes without passive jump from 3 to 5!)
        if "автоатака" in kind.lower():
            true_slot = 1
        elif "высший" in kind.lower():
            true_slot = 2
        elif "активный" in kind.lower():
            true_slot = 3
        elif "пассивный" in kind.lower():
            true_slot = 4
        elif "поддерж" in kind.lower():
            true_slot = 5
        else:
            true_slot = snum

        if cd is None and true_slot in model_skills and model_skills[true_slot].get("cd"):
            cd = model_skills[true_slot]["cd"]

        # Format star upgrades (skip 'без звёзд'; 4th upgrade after 3rd is EW 4★!)
        stars_out = []
        non_zero_idx = 0
        ew_star_req = {1: "Оружие ★30", 2: "Оружие ★50", 3: "Оружие ★40", 4: "Оружие ★20"}.get(true_slot, "Оружие")
        for req, txt in star_rows:
            if req == "без звёзд":
                continue
            non_zero_idx += 1
            if txt in ("-", "—", ""):
                continue
            label_req = ew_star_req if non_zero_idx == 4 else req
            stars_out.append({"star": non_zero_idx, "req": label_req, "text": txt})

        # Format linear scaling endpoints [lv1, lvMax] per star tier (0★..4★)
        scale_out = None
        if scale_header and scale_rows:
            m_max = re.search(r"(\d+)\s*$", scale_header[-1])
            cap_lv = int(m_max.group(1)) if m_max else (30 if rarity == "SR" else 40)
            tiers_arr = []
            for rcells in scale_rows:
                v1 = parse_num_list(rcells[1])
                v_max = parse_num_list(rcells[-1])
                if v1 and len(v1) == len(v_max):
                    tiers_arr.append([[v1[k], v_max[k]] for k in range(len(v1))])
            # Drop duplicate 4★ row if hero has no 4★ EW change on this skill
            if len(tiers_arr) == 5 and tiers_arr[4] == tiers_arr[3] and not any(s["star"] == 4 for s in stars_out):
                tiers_arr = tiers_arr[:4]
            if tiers_arr:
                scale_out = {"maxLv": cap_lv, "tiers": tiers_arr}

        sk_obj = {
            "slot": true_slot,
            "name": sname,
            "kind": kind,
            "desc": " ".join(desc_lines),
        }
        if dmg_type:
            sk_obj["dmgType"] = dmg_type
        if cd is not None:
            sk_obj["cd"] = cd
        if unlock:
            sk_obj["unlock"] = unlock
        if stars_out:
            sk_obj["stars"] = stars_out
        if scale_out:
            sk_obj["scale"] = scale_out
        skills.append(sk_obj)

    entry = {
        "q": rarity,
        "c": faction,
        "role": role,
        "tier": tiers.get(ru_name, "B" if rarity == "SSR" else ("C" if rarity == "SR" else "A")),
        "maxPower": max_power or hm.get("power", 0),
        "atkCd": hm.get("attackCd", 1.0),
        "sim": {
            "dmg": round(hm.get("p", {}).get("dmg", 0)),
            "heal": round(hm.get("p", {}).get("heal", 0)),
            "shield": round(hm.get("p", {}).get("shield", 0)),
        },
        "summary": clean_wiki(m_role_txt.group(1)) if m_role_txt else "",
        "worth": clean_wiki(m_worth_txt.group(1)) if m_worth_txt else "",
        "prio": clean_wiki(m_prio_txt.group(1)) if m_prio_txt else "",
        "skills": skills,
    }
    if base_lookup in EW_NAMES and ru_name == base_lookup:
        entry["ew"] = {
            "name": EW_NAMES[base_lookup],
            "open": params.get("Эксклюзивное оружие", ""),
        }
    if params.get("Пробуждение открывается"):
        entry["awakenOpen"] = params["Пробуждение открывается"]
    if base_lookup in awaken_map and ru_name == base_lookup:
        entry["awakenSkills"] = awaken_map[base_lookup]
    return ru_name, entry


def build_ash_ur(ash_ssr: dict) -> dict:
    """Builds Season 2 promoted Ash (UR) profile from official HeroSkillBase IDs 5002111..5002151."""
    import copy
    ur = copy.deepcopy(ash_ssr)
    ur["q"] = "UR"
    ur["summary"] = (
        "Продвинутая UR-версия Эш (Сезон 2): получает UR-множители звёзд (+200% на автоатаке и двойном выстреле, "
        "+250% на высшем навыке) и усиленный навык поддержки (+20% Атк/ОЗ/Защ, +10% скорости перезарядки), "
        "сохраняя пассивное усиление урона рейнджеров по монстрам."
    )
    ur["prio"] = (
        "Первым идёт «Охота орлиного духа · Продвинутая» (до 4 452% урона на 3★ Lv.40). "
        "Второй — «Двойной выстрел · Продвинутый» (2 цели по 2 160%). "
        "Третий — пассивный «Фокусировка · Продвинутая» (до +30% урона монстрам у двух сильнейших рейнджеров), "
        "последний — автоатака «Точный выстрел · Продвинутый»."
    )
    # Multipliers relative to 0★ base row of SSR Ash
    mults = {
        1: ("Точный выстрел · Продвинутый", [1.0, 1.4, 2.0, 3.0], [
            ("★5", "Наносит на 40% больше урона."),
            ("★25", "Бонусный урон возрастает до 100%."),
            ("★50", "Дополнительный урон возрастает до 200%."),
        ]),
        2: ("Охота орлиного духа · Продвинутая", [1.0, 1.5, 2.2, 3.5], [
            ("★10", "Наносит на 50% больше урона."),
            ("★30", "Дополнительный урон возрастает до 120%."),
            ("★50", "Дополнительный урон увеличивается до 250%."),
        ]),
        3: ("Двойной выстрел · Продвинутый", [1.0, 1.4, 2.0, 3.0], [
            ("★15", "Наносит на 40% больше урона."),
            ("★35", "Бонусный урон возрастает до 100%."),
            ("★45", "Дополнительный урон возрастает до 200%."),
        ]),
        4: ("Фокусировка · Продвинутая", None, [
            ("★20", "Эффект усиливается на 4%."),
            ("★45", "Эффект усиливается на 5%."),
            ("★50", "Эффективность +6%."),
        ]),
    }
    for sk in ur["skills"]:
        sl = sk["slot"]
        if sl in mults:
            nm, mlist, st_list = mults[sl]
            sk["name"] = nm
            sk["stars"] = [{"star": idx + 1, "req": r, "text": t} for idx, (r, t) in enumerate(st_list)]
            if "scale" in sk and sk["scale"]["tiers"]:
                base0 = sk["scale"]["tiers"][0]
                if mlist is not None:
                    sk["scale"]["tiers"] = [
                        [[round(p[0] * m, 2), round(p[1] * m, 2)] for p in base0]
                        for m in mlist
                    ]
                else:
                    # Additive +4%, +5%, +6% over 0★ passive
                    sk["scale"]["tiers"] = [
                        [[round(p[0] + add, 2), round(p[1] + add, 2)] for p in base0]
                        for add in (0.0, 4.0, 5.0, 6.0)
                    ]
        elif sl == 5:
            sk["name"] = "Упорство (улучш.)"
            sk["desc"] = "Атака, здоровье и защита +20%; скорость перезарядки навыков +10%."
    return ur


def main():
    with open(HERO_MODEL, encoding="utf-8") as f:
        hm_raw = json.load(f)
    model_by_ru = {h["name"]["ru"]: h for h in hm_raw["heroes"]}

    pages = {}
    with gzip.open(PAGES_GZ, "rt", encoding="utf-8") as f:
        for line in f:
            rec = json.loads(line)
            url = rec.get("url", "")
            m = re.search(r"/ru/wiki/(hero-[a-z0-9-]+?)/source$", url)
            if m:
                pages[m.group(1)] = rec.get("text") or rec.get("markdown") or rec.get("content") or ""

    tiers = parse_tier_list(pages.get("hero-tier-list", ""))
    awaken_map = load_awaken_skills()

    hero_skills = {}
    for slug in sorted(pages):
        if slug in SKIP_SLUGS:
            continue
        ru_name, entry = parse_hero_page(slug, pages[slug], model_by_ru, tiers, awaken_map)
        hero_skills[ru_name] = entry

    if "Эш" in hero_skills:
        hero_skills["Эш (UR)"] = build_ash_ur(hero_skills["Эш"])

    assert len(hero_skills) == 33, f"Expected 33 profiles (31 heroes + Claire UR + Ash UR), got {len(hero_skills)}"

    with open(HELPER_DATA, encoding="utf-8") as f:
        data = json.load(f)
    data["hero_skills"] = hero_skills
    with open(HELPER_DATA, "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, separators=(",", ":"))

    sz = os.path.getsize(HELPER_DATA)
    print(f"Updated {HELPER_DATA}: {len(hero_skills)} hero profiles, total size = {sz:,} bytes ({sz/1024:.1f} KB)")


if __name__ == "__main__":
    main()
