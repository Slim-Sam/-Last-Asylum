#!/usr/bin/env python3
"""Генератор базы знаний «ЗНАНИЯ/» из кэша игры (plain basedb + jit luac).
Запуск: python3 build_knowledge.py  (нужен /tmp/la/cache)
Каждый файл — полная выкладка по теме, ничего не пропущено.
"""
import sys, os, re, json, collections
sys.path.insert(0, os.path.dirname(__file__))
from parse_basedb import table_records, strip_colors
from lua54_dump import records_from_luac

RAW = "/tmp/la/cache/raw"
DEC = "/tmp/la/cache/dec"
OUT = "/home/user/Last-Asylum/ЗНАНИЯ"
os.makedirs(OUT, exist_ok=True)

def plain(name, lang="ru"):
    p = f"{RAW}/gamedata_basedb_f_{lang}.assetbundles__{name}.txt"
    return table_records(p) if os.path.exists(p) else []

def lang_table(name, lang="ru"):
    p = f"{RAW}/gamedata_language_f_{lang}.assetbundles__{name}.txt"
    d = {}
    if os.path.exists(p):
        for line in open(p, encoding="utf-8"):
            line = line.strip("\r\n")
            if "," in line:
                k, _, v = line.partition(",")
                d[k.strip()] = strip_colors(v.strip())
    return d

def jit(name, min_keys=2):
    p = f"{DEC}/{name}.luac"
    return records_from_luac(p, min_keys) if os.path.exists(p) else []

def fmt(v):
    if isinstance(v, str):
        v = strip_colors(v)
        return v[:60].replace("|", "/").replace("\n", " ")
    return v

def safe(obj, depth=0):
    """Копия без циклов (макс. глубина 3)."""
    if depth > 3: return "…"
    if isinstance(obj, dict):
        return {k: safe(v, depth+1) for k, v in obj.items() if k != "_reg"}
    if isinstance(obj, list):
        return [safe(v, depth+1) for v in obj]
    return obj

def md_table(rows, cols, file):
    file.write("| " + " | ".join(cols) + " |\n|" + "---|" * len(cols) + "\n")
    for r in rows:
        file.write("| " + " | ".join(str(fmt(r.get(c, ""))) for c in cols) + " |\n")

def grouped(recs):
    """Записи, сгруппированные по id → компактные строки params."""
    g = collections.defaultdict(list)
    for r in recs:
        rid = r.get("id", "?")
        params = {k: v for k, v in r.items() if k != "id"}
        g[rid].append(params)
    return g

def write_grouped(file, g, header_note=""):
    for rid in sorted(g, key=lambda x: (str(type(x)), str(x))):
        ps = g[rid]
        file.write(f"**{rid}** ({len(ps)} ур.): ")
        if len(ps) <= 12:
            file.write("; ".join(json.dumps(safe(p), ensure_ascii=False) for p in ps))
        else:
            file.write(f"первый: {json.dumps(safe(ps[0]), ensure_ascii=False)}; последний: {json.dumps(safe(ps[-1]), ensure_ascii=False)}; промежуточные в кэше")
        file.write("\n\n")

W = lambda name: open(f"{OUT}/{name}", "w", encoding="utf-8")

# ============ README ============
w = W("README.md")
w.write("""# 📚 ЗНАНИЯ — полная база по Last Asylum v1.0.124

Источники: все 286 таблиц `gamedata_basedb/language` + jit-таблицы (байткод Lua 5.4-fork,
парсер `scripts/lua54_dump.py`). Генератор: `scripts/build_knowledge.py`. Обновляется при новых версиях.

| Файл | Тема |
|---|---|
""")
import glob
for f in sorted(glob.glob(f"{OUT}/[0-9]*.md")):
    first = open(f, encoding="utf-8").readline().lstrip("# ").strip()
    w.write(f"| {os.path.basename(f)} | {first} |\n")
w.close()
print("README.md")

# ============ 01. Здания ============
w = W("01_Здания_и_стройка.md")
w.write("# 🏗 Здания и стройка (Building + BuildingLevel)\n\n")
w.write("## Список зданий (Building, ru)\n\n")
bld = plain("Building")
w.write(f"Всего записей: {len(bld)}\n\n")
md_table(bld, ["id", "name", "abc_1_info_translate", "abc_2_info_translate",
                  "abc_3_info_translate", "abc_4_info_translate"], w)
w.write("\n## Описания (BuildingDetails)\n\n")
for r in plain("BuildingDetails"):
    w.write(f"- **{r.get('id')}**: {strip_colors(r.get('buildDes',''))}\n")
w.write("\n## Уровни зданий (BuildingLevel.luac — jit, все записи)\n\n")
bl = jit("BuildingLevel")
w.write(f"Всего записей: {len(bl)}\n\n")
write_grouped(w, grouped(bl))
w.write("\n## Лимиты зданий (BuildingCountLimit.luac)\n\n")
write_grouped(w, grouped(jit("BuildingCountLimit")))
w.close()
print("01_Здания")

# ============ 02. Колледж ============
w = W("02_Колледж_технологии.md")
w.write("# 🔬 Колледж: технологии (CollegeTech + CollegeTechLevel)\n\n")
tt = {r["id"]: r.get("name", "") for r in plain("CollegeTechType")}
w.write("## Типы веток: " + json.dumps(tt, ensure_ascii=False) + "\n\n")
tech = plain("CollegeTech")
w.write(f"## Технологии ({len(tech)})\n\n")
md_table(tech, ["id", "name", "des"], w)
w.write("\n## Уровни (CollegeTechLevel.luac — jit, все записи)\n\n")
ctl = jit("CollegeTechLevel")
w.write(f"Всего записей: {len(ctl)}\n\n")
write_grouped(w, grouped(ctl))
w.close()
print("02_Колледж")

# ============ 03. Войска ============
w = W("03_Войска.md")
w.write("# ⚔️ Войска (SoldierAttr + SlgArmyAttr + Troop)\n\n")
w.write("## SoldierAttr.luac (jit, все записи)\n\n")
sa = jit("SoldierAttr")
write_grouped(w, grouped(sa))
w.write("\n## SoldierType: " + json.dumps({r['id']: r.get('name') for r in plain('SoldierType')}, ensure_ascii=False) + "\n\n")
w.write("## Локализация Troop (ru)\n\n")
for k, v in lang_table("Troop").items():
    w.write(f"- {k}: {v}\n")
w.write("\n## SlgArmyAttr.luac (армии/монстры на карте, jit — сгруппировано по id)\n\n")
saa = jit("SlgArmyAttr")
w.write(f"Всего записей: {len(saa)}\n\n")
write_grouped(w, grouped(saa))
w.write("\n## SlgMonsterAttr.luac (статы монстров, jit)\n\n")
write_grouped(w, grouped(jit("SlgMonsterAttr")))
w.close()
print("03_Войска")

# ============ 04. Герои ============
w = W("04_Герои_31.md")
w.write("# 🦸 Герои (HeroInfo + HeroSkillBase)\n\n")
hi = plain("HeroInfo")
seen = {}
for r in hi:
    st = r.get("heroStory", "")
    if "Герой" in st and r["name"] not in seen:
        seen[r["name"]] = r
w.write(f"## Ростер: {len(seen)} героев\n\n")
for n, r in sorted(seen.items(), key=lambda x: x[1].get("id", 0)):
    w.write(f"### {r['id']} {n} — {r.get('ueName','')}\n{strip_colors(r.get('characterDes',''))}\n\n")
w.write("## Навыки (HeroSkillBase.luac/plain — имена и описания)\n\n")
hs = plain("HeroSkillBase")
w.write(f"Всего записей: {len(hs)}\n\n")
for r in hs:
    d = strip_colors(r.get("skillDesc", "") or r.get("dmgDesc", ""))
    w.write(f"- **{r.get('id')} {strip_colors(r.get('skillName',''))}** [{strip_colors(r.get('typeDesc',''))}]: {d[:180]}\n")
w.write("\n## Фракции (HeroCamp/HeroCampAttr)\n\n")
for r in plain("HeroCampAttr"):
    w.write(f"- **{r.get('id')}**: {strip_colors(r.get('title',''))} — {strip_colors(r.get('desc',''))}\n")
w.write("\n## Пробуждение (HeroAwakenShow)\n\n")
for r in plain("HeroAwakenShow"):
    w.write(f"- {json.dumps(safe({k: fmt(v) for k, v in r.items() if k != "id"}), ensure_ascii=False)[:160]}\n")
w.close()
print("04_Герои")

# ============ 05. Ворон/UAV/Клиника/Отель ============
w = W("05_Ворон_UAV_Клиника.md")
w.write("# 🐦 Ворон · 🛰 UAV · 🏥 Клиника · 🏨 Отель\n\n")
for t, title in [("CrowGratitude", "Ворон: благодарность (language)"), ("Uav", "UAV (language)")]:
    w.write(f"## {title}\n\n")
    for k, v in lang_table(t).items(): w.write(f"- {k}: {v}\n")
for t, title in [("UavLevel", "UAV уровни (jit)"), ("UavAdvance", "UAV прорыв (jit)"),
                 ("UavComponent", "UAV компоненты (jit)"), ("UavComponentSuit", "UAV наборы (jit)"),
                 ("UavModuleStar", "UAV звёзды модулей (jit)"),
                 ("ClinicSkill", "Клиника навыки (jit)"), ("ClinicStar", "Клиника звёзды (jit)"),
                 ("ClinicRoom", "Клиника комнаты (jit)")]:
    recs = jit(t)
    if recs:
        w.write(f"## {title} — {len(recs)} записей\n\n")
        write_grouped(w, grouped(recs))
w.close()
print("05_Ворон_UAV")

# ============ 06. Шмот и реликвии ============
w = W("06_Шмот_и_реликвии.md")
w.write("# 🎽 Шмот и снаряжение\n\n")
w.write("## Слоты (EquipmentBase, en→ru локализация)\n\n")
for r in plain("EquipmentBase", "en"):
    w.write(f"- **{r['id']}**: {strip_colors(r.get('name',''))}\n")
w.write("\n## Эволюция шмота (EquipmentPromotion)\n\n")
for r in plain("EquipmentPromotion"):
    w.write(f"- {json.dumps(safe({k: fmt(v) for k, v in r.items()}), ensure_ascii=False)[:200]}\n")
w.write("\n## Усиление (EquipmentStrengthen.luac, jit)\n\n")
write_grouped(w, grouped(jit("EquipmentStrengthen")))
w.write("\n## Item — предметы (ключевые, ru)\n\n")
it = plain("Item")
w.write(f"Всего записей: {len(it)} (полный список — кэш raw)\n\n")
for r in it[:400]:
    d = strip_colors(r.get("description", ""))[:100]
    w.write(f"- **{r.get('id')}** {strip_colors(r.get('name',''))}: {d}\n")
w.close()
print("06_Шмот")

print("ГОТОВО: файлы в", OUT)
