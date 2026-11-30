#!/usr/bin/env python3
"""Универсальный парсер plain-Lua basedb-таблиц Last Asylum (v1.0.124+).

Формат: `local data = { ["key"] = { ["field"] = value, ... }, ... }`
Значения: числа, "строки" (с экранированием), true/false, вложенные {}.
Пишите в ЗНАНИЯ/ через build_reports.py. Использование:
    from parse_basedb import parse_file, table_records
    recs = table_records('/path/gamedata_basedb_f_ru.assetbundles__Building.txt')
"""
import json, re, sys

class P:
    def __init__(self, s):
        self.s = s; self.i = 0; self.n = len(s)
    def ws(self):
        while self.i < self.n and self.s[self.i] in ' \t\r\n': self.i += 1
    def parse(self):
        self.ws()
        v = self.value()
        return v
    def value(self):
        self.ws()
        if self.i >= self.n: return None
        c = self.s[self.i]
        if c == '{': return self.table()
        if c == '"': return self.string()
        m = re.match(r'-?\d+\.?\d*(?:[eE][+-]?\d+)?', self.s[self.i:])
        if m:
            t = m.group(0); self.i += len(t)
            return float(t) if ('.' in t or 'e' in t.lower()) else int(t)
        m = re.match(r'true|false|null', self.s[self.i:])
        if m:
            t = m.group(0); self.i += len(t)
            return {'true': True, 'false': False, 'null': None}[t]
        # что-то неизвестное — пропустить до , или }
        j = self.i
        while j < self.n and self.s[j] not in ',}': j += 1
        raw = self.s[self.i:j].strip(); self.i = j
        return raw
    def string(self):
        out = []; self.i += 1
        while self.i < self.n:
            c = self.s[self.i]
            if c == '\\' and self.i + 1 < self.n:
                nxt = self.s[self.i+1]
                esc = {'n':'\n','t':'\t','"':'"','\\':'\\',"'":"'",'r':'\r'}
                out.append(esc.get(nxt, nxt)); self.i += 2; continue
            if c == '"': self.i += 1; break
            out.append(c); self.i += 1
        return ''.join(out)
    def table(self):
        obj = {}; self.i += 1  # {
        while True:
            self.ws()
            if self.i >= self.n: break
            if self.s[self.i] == '}': self.i += 1; break
            if self.s[self.i] == ',': self.i += 1; continue
            # ключ: ["x"] или [123]
            m = re.match(r'\[\s*"([^"]*)"\s*\]|\[\s*(\d+)\s*\]', self.s[self.i:])
            if m:
                key = m.group(1) if m.group(1) is not None else int(m.group(2))
                self.i += m.end()
                self.ws()
                if self.i < self.n and self.s[self.i] == '=':
                    self.i += 1
                    obj[key] = self.value()
            else:
                self.i += 1
        return obj

def parse_file(path):
    txt = open(path, encoding='utf-8', errors='replace').read()
    i = txt.find('{')
    if i < 0: return {}
    return P(txt[i:]).parse()

def table_records(path):
    """Вернуть список записей-словарей (значения верхнего уровня)."""
    data = parse_file(path)
    out = []
    for k, v in data.items():
        if isinstance(v, dict): out.append(v)
    return out

def strip_colors(v):
    """Убрать [c][hex]...[-][/c] разметку из строк."""
    if isinstance(v, str):
        return re.sub(r'\[-\]|\[/c\]|\[c\]\[[0-9a-fA-F]+\]|\[c\]', '', v)
    return v

if __name__ == '__main__':
    p = sys.argv[1]
    recs = table_records(p)
    print(f"{p}: {len(recs)} записей")
    if recs:
        keys = {}
        for r in recs[:200]:
            for k in r: keys[k] = keys.get(k, 0) + 1
        print("поля:", list(keys.items())[:25])
        print("пример:", json.dumps(recs[0], ensure_ascii=False)[:400])
