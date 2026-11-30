#!/usr/bin/env python3
"""Генератор helper_data.json для «Помощник Last Asylum» из кэша /tmp/la/raw.
Воспроизводим при новых версиях игры: обновил кэш → перезапустил → данные свежие.
"""
import json, re, os, sys

RAW = "/tmp/la/raw"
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
data["heroes"] = [
    {"n": "Артур",   "c": 1, "q": "UR", "s2": "пробуждение"},
    {"n": "Шэдоу",   "c": 1, "q": "UR", "s2": "пробуждение"},
    {"n": "Джокер",  "c": 3, "q": "UR", "s2": "пробуждение"},
    {"n": "Красная Леди", "c": 2, "q": "UR", "s2": "эксклюзивка"},
    {"n": "Билли",   "c": 1, "q": "UR", "s2": "эксклюзивка"},
    {"n": "Зоя",     "c": 3, "q": "UR", "s2": "эксклюзивка, таверна, дамаг по монстрам сезона"},
    {"n": "Эш",      "c": 1, "q": "UR", "s2": "продвижение, таверна, дамаг по монстрам сезона"},
    {"n": "Луи",     "c": 2, "q": "SSR", "s2": "таверна"},
    {"n": "Ульфрид", "c": 1, "q": "SSR", "s2": "таверна"},
]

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
    {"id": 6400101, "type": "Воин",   "tip": "берите Колдунов/Рейнджеров, буст урона"},
    {"id": 5400101, "type": "Рейнджер", "tip": "берите Воинов/Колдунов"},
    {"id": 4400101, "type": "Колдун", "tip": "берите Воинов/Рейнджеров"},
]

# --- Календарь (правила сезона, известные 30.11.2026) ---
data["calendar"] = [
    {"t": "Объявление войны альянса", "when": "вт и пт", "note": "по правлению сервера"},
    {"t": "Бои войны", "when": "ср и сб", "note": "после объявления"},
    {"t": "Сезон 2 «Ледниковая эпоха» баннер/ивент-окно", "until": "2026-12-13", "note": "старт сезона 19.11.2026"},
]

os.makedirs(os.path.dirname(OUT), exist_ok=True)
json.dump(data, open(OUT, "w", encoding="utf-8"), ensure_ascii=False, indent=1)
print(f"OK: {OUT} ({os.path.getsize(OUT)} байт)")
print("героев:", len(data["heroes"]), "| слотов шмота:", len(data["gear_slots"]),
      "| tech:", len(data["tech_notes"]), "| зданий:", len(data["building_names"]),
      "| season2 строк:", len(data["season2_strings"]))
