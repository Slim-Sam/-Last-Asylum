#!/usr/bin/env python3
"""Генератор раздела lord_skills в asylum_helper_apk/assets/helper_data.json (16.12).

Дерево «Навык специализации» лорда (Статуя лорда → «Специализация» → «Навык специализации»): какие узлы в каком
ряду и колонке, сколько у узла уровней и что он даёт на каждом уровне. Данных аккаунта здесь нет — уровни узлов
Помощник читает сам при обходе города (LordReader, account_route.lord) и подставляет к этому описанию.

Источники (кэш клиента v1.0.124, ЗНАНИЯ/18):
  * dec/LordJobSkill.luac — узел: профессия jobId (1 Умелец, 2 Командир легиона, 0 — узел эпохи в обоих деревьях),
    ряд jobLevel, эпоха eraExclusive, активный/пассивный type;
  * dec/LordJobSkillLevelEffect.luac — уровни узла: descParam (числа в описание), cd (мс), benefits (код эффекта);
  * raw/gamedata_basedb_f_ru…LordJobSkill.txt — название и описание с {0}.
Байткод декомпилируется unluac (как остальные таблицы), пропущенные поля берутся из __default_values.

Раскладка как на экране игры (скриншоты игрока 02.12, 11.12, 16.12): ряды снизу вверх 1, 5, 10 … 60; в ряду
слева два обычных узла (по возрастанию id), справа — узел эпохи.

Запуск: python3 asylum_helper_apk/build_lord_skills.py [папка с LordJobSkill.lua и LordJobSkillLevelEffect.lua]
"""
import json
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
HELPER_DATA = os.path.join(ROOT, "asylum_helper_apk", "assets", "helper_data.json")
LUA_DIR = sys.argv[1] if len(sys.argv) > 1 else "/tmp/lua"
RU = "/tmp/la/cache/raw/gamedata_basedb_f_ru.assetbundles__LordJobSkill.txt"
JOBS = {1: "Умелец", 2: "Командир легиона"}


# ---------- разбор декомпилированных таблиц Lua ----------
TOKEN = re.compile(r'\s*(?:(--[^\n]*)|("(?:[^"\\]|\\.)*")|(-?\d+(?:\.\d+)?(?:[eE][-+]?\d+)?)|([A-Za-z_][A-Za-z0-9_]*)|(.))')


def tokens(text):
    out = []
    for m in TOKEN.finditer(text):
        if m.group(1):
            continue
        if m.group(2) is not None:
            out.append(("s", json.loads(m.group(2))))
        elif m.group(3) is not None:
            v = m.group(3)
            out.append(("n", float(v) if any(c in v for c in ".eE") else int(v)))
        elif m.group(4) is not None:
            out.append(("id", m.group(4)))
        elif m.group(5) and not m.group(5).isspace():
            out.append(("p", m.group(5)))
    return out


class Parser:
    def __init__(self, toks, env):
        self.t, self.i, self.env = toks, 0, env

    def peek(self, k=0):
        return self.t[self.i + k] if self.i + k < len(self.t) else ("eof", None)

    def take(self, kind=None, val=None):
        tok = self.peek()
        if (kind and tok[0] != kind) or (val is not None and tok[1] != val):
            raise ValueError(f"ожидалось {kind} {val}, а {tok}")
        self.i += 1
        return tok

    def value(self):
        k, v = self.peek()
        if k == "p" and v == "{":
            return self.table()
        if k == "p" and v == "-":
            self.take()
            return -self.take("n")[1]
        self.take()
        if k in ("s", "n"):
            return v
        if v == "true":
            return True
        if v == "false":
            return False
        if v == "nil":
            return None
        return self.env[v]

    def table(self):
        self.take("p", "{")
        arr, obj = [], {}
        while self.peek() != ("p", "}"):
            if self.peek() == ("p", "["):
                self.take()
                key = self.value()
                self.take("p", "]")
                self.take("p", "=")
                obj[key] = self.value()
            elif self.peek()[0] == "id" and self.peek(1) == ("p", "="):
                key = self.take()[1]
                self.take("p", "=")
                obj[key] = self.value()
            else:
                arr.append(self.value())
            if self.peek() in (("p", ","), ("p", ";")):
                self.take()
        self.take("p", "}")
        return obj if obj else arr


def load_lua_table(path, name):
    """Главная таблица name из декомпилированного файла, с подставленными значениями по умолчанию."""
    text = open(path, encoding="utf-8").read()
    toks = tokens(text)
    env, p = {}, Parser(toks, {})
    p.env = env
    main = defaults = None
    while p.peek()[0] != "eof":
        if p.peek() == ("id", "local") and p.peek(1)[0] == "id" and p.peek(2) == ("p", "="):
            p.take()
            var = p.take()[1]
            p.take()
            if p.peek() == ("p", "{"):
                val = p.value()
                env[var] = val
                if var == name:
                    main = val
                elif var == "__default_values":
                    defaults = val
                continue
        p.i += 1
    if main is None:
        raise ValueError(f"нет таблицы {name} в {path}")
    out = {}
    for k, row in main.items():
        full = dict(defaults or {})
        full.update(row)
        out[str(k)] = full
    return out


def ru_texts(path):
    out = {}
    for line in open(path, encoding="utf-8"):
        m = re.match(r'\s*\["(\d+)"\] = \{(.*)\},\s*$', line)
        if not m:
            continue
        fields = dict((k, json.loads(v)) for k, v in re.findall(r'\["(\w+)"\] = ("(?:[^"\\]|\\.)*"|-?\d+)', m.group(2)))
        out[m.group(1)] = fields
    return out


def fmt_param(v):
    if isinstance(v, float) and v.is_integer():
        v = int(v)
    return str(v)


def build():
    skills = load_lua_table(os.path.join(LUA_DIR, "LordJobSkill.lua"), "LordJobSkill")
    levels = load_lua_table(os.path.join(LUA_DIR, "LordJobSkillLevelEffect.lua"), "LordJobSkillLevelEffect")
    texts = ru_texts(RU)
    by_skill = {}
    for row in levels.values():
        by_skill.setdefault(int(row["skillId"]), []).append(row)
    nodes = {}
    for sid_s, s in sorted(skills.items(), key=lambda kv: int(kv[0])):
        sid = int(sid_s)
        t = texts.get(sid_s, {})
        lv = sorted(by_skill.get(sid, []), key=lambda r: int(r["level"]))
        desc = t.get("desc", "")
        per_level = []
        for r in lv:
            params = [fmt_param(x) for x in (r.get("descParam") or [])]
            d = desc
            for i, prm in enumerate(params):
                d = d.replace("{%d}" % i, prm)
            per_level.append({"p": params, "text": d, "cd_h": round(int(r.get("cd", 0)) / 3.6e6, 2) if int(s.get("type", 0)) else 0})
        nodes[sid] = {
            "id": sid, "job": int(s["jobId"]), "row": int(s["jobLevel"]), "era": int(s.get("eraExclusive", 0)),
            "active": int(s.get("type", 0)) != 0, "name": t.get("name", ""), "desc": desc, "max": len(per_level),
            "levels": per_level,
        }
    trees = {}
    for job, title in JOBS.items():
        rows = {}
        for n in nodes.values():
            if n["job"] in (job, 0) and n["max"] > 0:
                rows.setdefault(n["row"], []).append(n)
        layout = []
        for r in sorted(rows):
            regular = sorted((n for n in rows[r] if not n["era"]), key=lambda n: n["id"])
            era = [n for n in rows[r] if n["era"]]
            cols = [n["id"] for n in regular[:2]] + [None] * (2 - min(2, len(regular)))
            cols.append(era[0]["id"] if era else None)
            layout.append({"row": r, "cols": cols})
        trees[title] = layout
    return {"source": "LordJobSkill / LordJobSkillLevelEffect / LordJobSkill.txt RU, клиент v1.0.124 (build_lord_skills.py)",
            "jobs": JOBS and {str(k): v for k, v in JOBS.items()},
            "trees": trees,
            "nodes": {str(k): v for k, v in nodes.items() if v["max"] > 0}}


def main():
    lord = build()
    text = open(HELPER_DATA, encoding="utf-8").read()
    data = json.loads(text)
    data["lord_skills"] = lord
    indent = None if "\n" not in text[:200] else 1
    with open(HELPER_DATA, "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, indent=indent, separators=(",", ":") if indent is None else None)
    n = len(lord["nodes"])
    print(f"lord_skills: {n} узлов; " + "; ".join(f"{t}: {len(v)} рядов" for t, v in lord["trees"].items()))


if __name__ == "__main__":
    main()
