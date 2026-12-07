#!/usr/bin/env python3
"""Генератор helper_data.json для «Помощник Last Asylum» из кэша /tmp/la/raw.
Воспроизводим при новых версиях игры: обновил кэш → перезапустил → данные свежие.
"""
import json, re, os, sys

RAW = "/tmp/la/raw" if os.path.isdir("/tmp/la/raw") else "/tmp/la/cache/raw"
DEC = os.path.join(os.path.dirname(RAW), "dec")
OUT = os.path.join(os.path.dirname(__file__), "assets", "helper_data.json")

def read(name, lang="ru"):
    p = f"{RAW}/gamedata_language_f_{lang}.assetbundles__{name}.txt"
    if not os.path.exists(p):
        p = f"{RAW}/gamedata_basedb_f_{lang}.assetbundles__{name}.txt"
    if not os.path.exists(p):
        return {}
    d = {}
    for line in open(p, encoding="utf-8"):
        line = line.strip().rstrip("\r")
        if "," in line:
            k, _, v = line.partition(",")
            d[k.strip()] = v.strip()
    return d

def luac_strings(path, minlen=2):
    """Достаёт строки из compiled LuaT (байт-код): size-байты со старшим битом-терминатором."""
    b = open(path, "rb").read()
    out, i, n = [], 0, len(b)
    while i < n:
        if b[i] == 0x04:
            try:
                v, j, sh = 0, i + 1, 0
                while True:
                    c = b[j]; j += 1; v |= (c & 0x7F) << sh; sh += 7
                    if c & 0x80:
                        break
                ln = v - 1
                if minlen <= ln <= 300 and j + ln <= n:
                    s = b[j:j + ln].decode("utf-8", "replace")
                    out.append(s); i = j + ln; continue
            except Exception:
                pass
        i += 1
    return out

data = {"meta": {"app": "Помощник Last Asylum", "v": "данные v1.0.124", "built": "2026-11-30"}}

# --- Классы героев ---
data["classes"] = {"1": "Воин", "2": "Колдун", "3": "Рейнджер"}
data["army_roles"] = {"1": "Танк", "2": "Нанесение урона", "3": "Поддержка"}

# --- Ростер ВСЕХ героев игры (HeroInfo: id, имя, ueName=название навыка/оружия) ---
hi = open(f"{RAW}/gamedata_basedb_f_ru.assetbundles__HeroInfo.txt", encoding="utf-8").read()
blocks = re.split(r'\},\s*\n', hi)
heroic = {}
for b in blocks:
    idm = re.search(r'\["id"\] = (\d+)', b)
    nm = re.search(r'\["name"\] = "([^"]*)"', b)
    ue = re.search(r'\["ueName"\] = "([^"]*)"', b)
    st = re.search(r'\["heroStory"\] = "([^"]*)"', b)
    if idm and nm and st and 'Герой' in st.group(1):
        heroic.setdefault(nm.group(1), {"id": int(idm.group(1)), "n": nm.group(1), "t": ue.group(1) if ue else ""})
data["hero_roster"] = sorted(heroic.values(), key=lambda x: x["id"])

# --- Ростер героев (известные на 30.11.2026:Season1+Season2 из вики/конфигов) ---
# Классы и редкости сверены 07.12 по значкам щитов на карточках HERO_CARD_* и HERO_STATS_DIALOG всех 31 героев.
data["heroes"] = [
    {"n": "Артур",   "c": 1, "q": "UR", "s2": "пробуждение"},
    {"n": "Шэдоу",   "c": 3, "q": "UR", "s2": "пробуждение"},
    {"n": "Джокер",  "c": 2, "q": "UR", "s2": "пробуждение"},
    {"n": "Красная Леди", "c": 3, "q": "UR", "s2": "эксклюзивка"},
    {"n": "Билли",   "c": 2, "q": "UR", "s2": "эксклюзивка"},
    {"n": "Зоя",     "c": 1, "q": "UR", "s2": "эксклюзивка, таверна, дамаг по монстрам сезона"},
    {"n": "Эш",      "c": 3, "q": "UR", "s2": "продвижение, таверна, дамаг по монстрам сезона"},
    {"n": "Луи",     "c": 3, "q": "SSR", "s2": "таверна"},
    {"n": "Ульфрид", "c": 2, "q": "UR", "s2": "таверна"},
]

# --- Пробуждение и доп. (эксклюзивное) оружие по HeroInfo.luac ---
# Включаем только системы с назначенным открытием (IsSeasonDay сезон/день); 9999 = не назначено.
# Нет записи = у героя этой системы нет — Помощник такой пункт не предлагает.
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "scripts"))
from audit_hero_power import reconstruct
_tables, _ = reconstruct(os.path.join(DEC, "HeroInfo.luac"))
_info = max(_tables, key=len)
def _opening(cond):
    c = (cond or {}).get(1) or {}
    if c.get("id") != 100012 or c.get("param2") in (None, "9999"):
        return None
    return f"сезон {c['param1']}, день {c['param2']}"
hero_systems = {}
for h in data["hero_roster"]:
    r = _info.get(str(h["id"])) or {}
    entry = {}
    if "unlockFragmentId" in r and _opening(r.get("seasonOpenCondition")):
        entry["awaken"] = _opening(r.get("seasonOpenCondition"))
    if "ueMedalId" in r and _opening(r.get("ueOpenCondition")):
        entry["weapon"] = _opening(r.get("ueOpenCondition"))
    if entry:
        hero_systems[h["n"]] = entry
data["hero_systems"] = hero_systems

# --- Открытые у игрока герои (личные экраны снимков 01.12.2026, ЗНАНИЯ/34). ---
# Зоя открыта: урок «Обход героев» 03.12 — вкладка воинов, ур. 150, 9★, «Фракция героя: Воин».
# Неоткрытые (на снимках с кнопкой «Получить»: Луи, Белл, Билли, Ульфрид, Николь) не выводим,
# пока игрок не попросит; новый герой добавляется сюда или вручную в чек-листе.
data["account_heroes"] = ["Марлена", "Даскал", "Артур", "Клэр", "Харпер", "Синтия", "Анни",
    "Красная Леди", "Шэдоу", "Джокер", "Белла", "Люциус", "Гриффит", "Селия", "Хастар", "Эш",
    "Стеллар", "Кессо", "Бестар", "Гренвальд", "Сивир", "Дюран", "Кафа", "Уильям", "Робин", "Зоя"]
_roster_names = {h["n"] for h in data["hero_roster"]}
assert set(data["account_heroes"]) <= _roster_names, set(data["account_heroes"]) - _roster_names

# --- Лаборатория: 18 веток → технологии (id, имя, макс. уровень) для подборок снимков research_<key> ---
from audit_college_tech import branches as _lab_branches
from pathlib import Path as _Path
data["lab_branches"] = _lab_branches(_Path(DEC).parent)
assert len(data["lab_branches"]) == 18 and sum(len(b["techs"]) for b in data["lab_branches"]) == 348
# Ветки, которые НЕ предлагаются для снимков (02.12.2026, «убери лишние ветки»): их состояние однозначно
# видно на «Обзоре веток» — MAX (все узлы на максимуме), 0% (все узлы 0) или «закрыто». Каталог веток
# остаётся полным; если такая ветка начнёт качаться (появится % на обзоре) — вернуть её, убрав ключ отсюда.
data["lab_skip"] = {
    "develop": "MAX на обзоре 02.12.2026",
    "squad1": "MAX на обзоре 02.12.2026",
    "duel": "MAX на обзоре 02.12.2026",
    "squad3": "закрыта: нужен «Отряд 2» ≥ 25% (на 02.12 — 10%)",
    "ranger": "0% на обзоре 02.12.2026",
    "warlock": "0% на обзоре 02.12.2026",
}
assert set(data["lab_skip"]) <= {b["key"] for b in data["lab_branches"]}

# --- Реликвии: с 02.12.2026 в Помощнике только «Обзор» (relics_overview) — каталог и уровни в данные APK
# не кладём; разбор реликвий — scripts/audit_relics.py.

# --- Технологии Колледжа: имена из language Tech ---
tech = read("Tech")
data["tech_notes"] = {k: v for k, v in list(tech.items())[:80] if not k.startswith("public_")}

# --- Здания: имена из language Building ---
bld = read("Building")
data["building_names"] = {k: v for k, v in list(bld.items())[:120] if not k.startswith("public_")}

# --- Сезон 2 (Era2 + Season2) ---
s2 = {}
for src in ("Era2", "Season2", "BurningFrost", "Temperature"):
    for k, v in read(src).items():
        if not k.startswith("public_"):
            s2[f"{src}:{k}"] = v
data["season2_strings"] = s2

# --- Шмот: 16 слотов из basedb EquipmentBase (en) ---
eq_raw = open(f"{RAW}/gamedata_basedb_f_en.assetbundles__EquipmentBase.txt", encoding="utf-8").read()
slots = re.findall(r'\["(\d+)"\] = \{\s*\["id"\] = \d+,\s*\["name"\] = "\[c\]\[[0-9a-f]+\]([^,\[]+)', eq_raw)
data["gear_slots"] = [{"id": i, "name": n.strip()} for i, n in slots]

# --- Короли Демонов ---
data["demon_kings"] = [
    # AbyssBoss.benefitType (+50% классу), клиент 1.0.124 и ayiskane v1.0.396.
    # Видео отчётов 03.12: «Силы фракций равны» — штрафа классов против короля нет (n6 = 1).
    # Дни — календарь klingo/last-asylum-plague (ноябрь–декабрь 2026), по серверному времени.
    {"id": 6400101, "type": "Воин",     "days": "ср и сб", "tip": "Рейнджеры: урон +50% от события. Штрафа классов против короля нет («Силы фракций равны»)"},
    {"id": 5400101, "type": "Рейнджер", "days": "вт и пт", "tip": "Колдуны: урон +50% от события. Штрафа классов против короля нет («Силы фракций равны»)"},
    {"id": 4400101, "type": "Колдун",   "days": "пн и чт", "tip": "Воины: урон +50% от события. Штрафа классов против короля нет («Силы фракций равны»)"},
]

# --- Календарь (правила сезона, известные 30.11.2026) ---
data["calendar"] = [
    {"t": "Объявление войны альянса", "when": "вт и пт", "note": "по правлению сервера"},
    {"t": "Бои войны", "when": "ср и сб", "note": "после объявления"},
    {"t": "Сезон 2 «Ледниковая эпоха» баннер/ивент-окно", "until": "2026-12-13", "note": "старт сезона 19.11.2026"},
]

os.makedirs(os.path.dirname(OUT), exist_ok=True)
json.dump(data, open(OUT, "w", encoding="utf-8"), ensure_ascii=False, indent=1)
import build_hero_skills_data as _bhs
_bhs.main()
print(f"OK: {OUT} ({os.path.getsize(OUT)} байт)")
print("героев:", len(data["heroes"]), "| слотов шмота:", len(data["gear_slots"]),
      "| tech:", len(data["tech_notes"]), "| зданий:", len(data["building_names"]),
      "| season2 строк:", len(data["season2_strings"]))
