#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Экстрактор шаблонов CardMaster из AssetBundle игры Last Asylum: Plague.
Из .luac (XOR eyugame_lua_zombiesrpg, патченный Lua 5.4) извлекает записи
id -> refresh-строка ("цвет_кол-во|цвет_кол-во|...").

Формат констант в байткоде:
  int:  тег 0x03 + int64 LE (8 байт)
  str:  тег 0x04 + размер (LEB128-подобный, СТАРШИЙ БИТ ПОМЕЧАЕТ ПОСЛЕДНИЙ
        байт; значение = длина символов + 1) + байты (без NUL)
Запись данных: [ключ-строка ID][id-int == int(ключ)][refresh-строка шаблона].

Использование:
  python3 extract_cardmaster_templates.py CardMasterCard.luac card_map.json
"""
import struct, json, re, sys

TPL = re.compile(r'(?:[1-8]_\d{1,3})(?:\|[1-8]_\d{1,3})*')

def extract_stream(b):
    def read_size(i):  # старший бит = последний байт размера
        v = 0; sh = 0
        while True:
            c = b[i]; i += 1
            v |= (c & 0x7f) << sh; sh += 7
            if c & 0x80:
                return v, i
    stream = []
    i, n = 0, len(b)
    while i < n:
        c = b[i]
        if c == 0x03 and i + 9 <= n:
            stream.append(('int', struct.unpack('<q', b[i+1:i+9])[0])); i += 9
        elif c == 0x04:
            try:
                ln, j = read_size(i + 1); ln -= 1
                if 1 <= ln <= 400 and j + ln <= n:
                    stream.append(('str', b[j:j+ln].decode('utf-8', 'replace')))
                    i = j + ln; continue
            except Exception:
                pass
            i += 1
        else:
            i += 1
    return stream

def main(src, dst):
    stream = extract_stream(open(src, 'rb').read())
    mapping = {}
    k = 0
    while k < len(stream):
        t, v = stream[k]
        if t == 'str' and v.isdigit() and 4 <= len(v) <= 6:
            j, pair = k + 1, None
            while j < len(stream) and j <= k + 4:
                if stream[j][0] == 'int' and stream[j][1] == int(v):
                    pair = j; break
                if stream[j][0] == 'str' and stream[j][1].isdigit():
                    break
                j += 1
            if pair is not None:
                m, found = pair + 1, None
                while m < len(stream) and m <= pair + 6:
                    t2, v2 = stream[m]
                    if t2 == 'str' and TPL.fullmatch(v2):
                        found = v2; break
                    if t2 == 'str' and v2.isdigit() and len(v2) >= 4:
                        break
                    m += 1
                if found:
                    mapping[int(v)] = found
                k = (m if found else pair) + 1
                continue
        k += 1
    json.dump(mapping, open(dst, 'w'), ensure_ascii=False)
    print(f"OK: {len(mapping)} записей -> {dst}")

if __name__ == '__main__':
    main(sys.argv[1], sys.argv[2])
