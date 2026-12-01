#!/usr/bin/env python3
"""Парсер Lua 5.4-fork ('LuaT') bytecode — Last Asylum v1.0.124+.
Валидирован на CardMasterCard (22602 конст) / Color / BuildingLevel / CollegeTechLevel / SlgArmyAttr.
Формат: header(31B) | доп.байт | proto: source, line1, line2 (size-enc), np/va/ms (RAW u8),
code(size-enc n + n*4), constants nk(size-enc) [теги: 0=nil 1=false 17=true 3=int64-or-double(auto)
19=int64 5=double 4/20=str(size-enc len+1, без \\0)]. Upvalues/дети/debug — не разбираются (для данных не нужны).
Size-enc: 7 бит/байт от старших, последний байт |0x80.
simulate() реконструирует `local data = {...}` из байткода (SETFIELD k-флаг: k=1 → значение из констант).
"""
import struct

class R:
    def __init__(self, b): self.b = b; self.i = 0
    def u8(self): v = self.b[self.i]; self.i += 1; return v
    def take(self, n): v = self.b[self.i:self.i+n]; self.i += n; return v
    def int64(self): v = struct.unpack_from('<q', self.b, self.i)[0]; self.i += 8; return v
    def dbl(self): v = struct.unpack_from('<d', self.b, self.i)[0]; self.i += 8; return v
    def size(self):
        x = 0
        while True:
            c = self.u8(); x = (x << 7) | (c & 0x7F)
            if c & 0x80: return x

def lstr(r):
    sz = r.size()
    if sz == 0: return None
    return r.take(sz - 1).decode('utf-8', 'replace')

def num_from_bytes(b8):
    i = struct.unpack_from('<q', b8, 0)[0]
    d = struct.unpack_from('<d', b8, 0)[0]
    if abs(i) <= 2**53 and (abs(d) < 1e-300 or abs(d) > 1e300):
        return i
    return d

def parse_main(path_or_bytes):
    b = path_or_bytes if isinstance(path_or_bytes, bytes) else open(path_or_bytes, 'rb').read()
    r = R(b); r.i = 4
    r.u8(); r.u8(); r.take(6); r.take(3); r.int64(); r.dbl(); r.u8()
    src = lstr(r); r.size(); r.size(); r.u8(); r.u8(); r.u8()
    n = r.size(); code = r.take(n * 4)
    nk = r.size(); consts = []
    for _ in range(nk):
        t = r.u8()
        if t == 0: consts.append(None)
        elif t == 1: consts.append(False)
        elif t == 17: consts.append(True)
        elif t == 3: consts.append(num_from_bytes(r.take(8)))
        elif t == 19: consts.append(r.int64())
        elif t == 5: consts.append(r.dbl())
        elif t in (4, 20): consts.append(lstr(r))
        else: raise ValueError(f'tag {t:#x} @ {r.i-1}')
    return consts, code

def simulate(consts, code):
    """Реконструкция `local data = {...}`: список таблиц в порядке NEWTABLE."""
    regs = {}; out = []; cur = None
    for pc in range(len(code) // 4):
        w = struct.unpack_from('<I', code, pc * 4)[0]
        op = w & 0x7F; A = (w >> 7) & 0xFF; k = (w >> 15) & 1
        B = (w >> 16) & 0xFF; C = (w >> 24) & 0xFF
        if op == 19:
            cur = {}; regs[A] = cur; out.append(cur)
        elif op in (18, 15):
            key = consts[B] if B < len(consts) else f'?{B}'
            val = consts[C] if (k and C < len(consts)) else regs.get(C)
            if cur is not None: cur[key] = val
        elif op == 16:
            key = consts[B] if (k and B < len(consts)) else regs.get(B)
            val = regs.get(C)
            if cur is not None: cur[key] = val
        elif op == 3:
            Bx = (w >> 15) & 0x1FFFF
            regs[A] = consts[Bx] if Bx < len(consts) else None
        elif op in (1, 2):
            regs[A] = ((w >> 15) & 0x1FFFF) - 65536
        elif op == 7: regs[A] = True
        elif op == 5: regs[A] = False
        elif op == 0: regs[A] = regs.get(B)
    return out

def table_from_luac(path):
    """Готовый словарь {ключ: {...}} из luac — главный результат."""
    consts, code = parse_main(path)
    tables = simulate(consts, code)
    big = max(tables, key=lambda t: len(t)) if tables else {}
    return {k: v for k, v in big.items() if k != '_reg'}

def records_from_luac(path, min_keys=2):
    """Все записи-таблицы из luac (каждая NEWTABLE с >=min_keys полями), без дублей."""
    consts, code = parse_main(path)
    tables = simulate(consts, code)
    seen = set(); recs = []
    for t in tables:
        t2 = {k: v for k, v in t.items() if k != '_reg'}
        if len(t2) < min_keys: continue
        sig = str(sorted(t2.items(), key=lambda x: str(x[0])))[:500]
        if sig in seen: continue
        seen.add(sig)
        recs.append(t2)
    return recs


def reconstruct_literal_tables(path):
    """Реконструировать прямолинейные литералы главного прототипа до первого runtime-кода.

    Для выборочного аудита: регистры Lua и вложенные таблицы, SETLIST, без исполнения
    циклов/вызовов/дочерних функций и без применения __index. Возвращает все таблицы
    в порядке создания. Неподдерживаемые инструкции вызывают ошибку. Эта функция
    не расшифровывает неоднозначные числовые константы тега 3 и не подтверждает
    текущую конфигурацию сервера. Результат дополнительно сверять с локализацией,
    ручной последовательностью инструкций и таблицей дефолтов (обычно __index).
    """
    consts, code = parse_main(path)
    regs, out = {}, []
    def reg(i):
        if i not in regs: raise ValueError(f'неинициализированный регистр R{i}')
        return regs[i]
    for pc in range(len(code) // 4):
        w = struct.unpack_from('<I', code, pc * 4)[0]
        op = w & 0x7f; a = (w >> 7) & 255; k = (w >> 15) & 1
        b = (w >> 16) & 255; c = (w >> 24) & 255; bx = (w >> 15) & 0x1ffff
        if op in (9, 11, 12):  # далее метатаблицы/вызовы/функции: не исполняем
            break
        if op == 19:
            regs[a] = {}; out.append(regs[a])
        elif op == 0: regs[a] = reg(b)
        elif op in (1, 2): regs[a] = bx - 65535
        elif op == 3: regs[a] = consts[bx]
        elif op == 5: regs[a] = False
        elif op == 7: regs[a] = True
        elif op == 18: reg(a)[consts[b]] = consts[c] if k else reg(c)
        elif op == 16: reg(a)[reg(b)] = consts[c] if k else reg(c)
        elif op == 17: reg(a)[b] = consts[c] if k else reg(c)
        elif op == 78:
            if k or b == 0: raise ValueError(f'неподдерживаемый SETLIST pc={pc}')
            for j in range(1, b + 1): reg(a)[c + j] = reg(a + j)
        elif op not in (81, 82):
            raise ValueError(f'неподдерживаемый opcode={op} pc={pc}')
    return out
