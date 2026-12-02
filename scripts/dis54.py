#!/usr/bin/env python3
"""Дизассемблер Lua 5.4-fork (LuaT) клиента Last Asylum: функции, имена, строки, инструкции с константами."""
import sys, struct
import os
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from lua54_dump import R, lstr, num_from_bytes

OPS = ("MOVE LOADI LOADF LOADK LOADKX LOADFALSE LFALSESKIP LOADTRUE LOADNIL GETUPVAL SETUPVAL GETTABUP GETTABLE GETI "
       "GETFIELD SETTABUP SETTABLE SETI SETFIELD NEWTABLE SELF ADDI ADDK SUBK MULK MODK POWK DIVK IDIVK BANDK BORK BXORK "
       "SHRI SHLI ADD SUB MUL MOD POW DIV IDIV BAND BOR BXOR SHL SHR MMBIN MMBINI MMBINK UNM BNOT NOT LEN CONCAT CLOSE TBC "
       "JMP EQ LT LE EQK EQI LTI LEI GTI GEI TEST TESTSET CALL TAILCALL RETURN RETURN0 RETURN1 FORLOOP FORPREP TFORPREP "
       "TFORCALL TFORLOOP SETLIST CLOSURE VARARG VARARGPREP EXTRAARG").split()


class P:
    pass


def proto(r, psrc):
    p = P()
    p.src = lstr(r) or psrc
    p.line = r.size(); p.lastline = r.size()
    p.np = r.u8(); p.va = r.u8(); p.ms = r.u8()
    n = r.size(); p.code = [struct.unpack_from('<I', r.take(4))[0] for _ in range(n)]
    nk = r.size(); p.k = []
    for _ in range(nk):
        t = r.u8()
        if t == 0: p.k.append(None)
        elif t == 1: p.k.append(False)
        elif t == 17: p.k.append(True)
        elif t == 3: p.k.append(num_from_bytes(r.take(8)))
        elif t == 19: p.k.append(r.int64())
        elif t == 5: p.k.append(r.dbl())
        elif t in (4, 20): p.k.append(lstr(r))
        else: raise ValueError(f'tag {t:#x} @ {r.i-1}')
    nu = r.size(); p.uv = [tuple(r.take(3)) for _ in range(nu)]
    npr = r.size(); p.ch = [proto(r, p.src) for _ in range(npr)]
    nl = r.size(); p.li = list(r.take(nl))
    na = r.size(); p.ali = [(r.size(), r.size()) for _ in range(na)]
    nv = r.size(); p.loc = [(lstr(r), r.size(), r.size()) for _ in range(nv)]
    nun = r.size(); p.uvn = [lstr(r) for _ in range(nun)]
    return p


def load(path):
    b = open(path, 'rb').read(); r = R(b); r.i = 4
    r.u8(); r.u8(); r.take(6); r.take(3); r.int64(); r.dbl(); r.u8()

    return proto(r, '')


def lines(p):
    out, line = [], p.line
    ab = dict(p.ali)
    for pc, d in enumerate(p.li):
        if pc in ab: line = ab[pc]
        else:
            d = d - 256 if d > 127 else d
            line += d
        out.append(line)
    return out


def kname(p, i):
    v = p.k[i] if 0 <= i < len(p.k) else f'K?{i}'
    return repr(v)


def fmt(p, pc, w):
    op = w & 0x7F; a = (w >> 7) & 0xFF; k = (w >> 15) & 1; b = (w >> 16) & 0xFF; c = (w >> 24) & 0xFF
    bx = (w >> 15) & 0x1FFFF; sbx = bx - 65535; sj = ((w >> 7) & 0x1FFFFFF) - 16777215
    name = OPS[op] if op < len(OPS) else f'OP{op}'
    uvn = lambda i: (p.uvn[i] if i < len(p.uvn) and p.uvn[i] else f'U{i}')
    rk = lambda: kname(p, c) if k else f'R{c}'
    if name == 'GETTABUP': s = f'R{a} = {uvn(b)}[{kname(p, c)}]'
    elif name == 'GETFIELD': s = f'R{a} = R{b}.{p.k[c] if c < len(p.k) else c}'
    elif name == 'GETTABLE': s = f'R{a} = R{b}[R{c}]'
    elif name == 'GETI': s = f'R{a} = R{b}[{c}]'
    elif name == 'SETFIELD': s = f'R{a}.{p.k[b]} = {rk()}'
    elif name == 'SETTABUP': s = f'{uvn(a)}[{kname(p, b)}] = {rk()}'
    elif name == 'SETTABLE': s = f'R{a}[R{b}] = {rk()}'
    elif name == 'SELF': s = f'R{a+1}=R{b}; R{a} = R{b}:{p.k[c] if k else "R%d" % c}'
    elif name == 'LOADK': s = f'R{a} = {kname(p, bx)}'
    elif name in ('LOADI', 'LOADF'): s = f'R{a} = {sbx}'
    elif name == 'GETUPVAL': s = f'R{a} = {uvn(b)}'
    elif name == 'MOVE': s = f'R{a} = R{b}'
    elif name in ('ADD', 'SUB', 'MUL', 'DIV', 'MOD', 'IDIV', 'POW'): s = f'R{a} = R{b} {name} R{c}'
    elif name in ('ADDK', 'SUBK', 'MULK', 'DIVK', 'MODK', 'IDIVK', 'POWK'): s = f'R{a} = R{b} {name} {kname(p, c)}'
    elif name == 'ADDI': s = f'R{a} = R{b} + {c - 127}'
    elif name in ('EQK',): s = f'if (R{a} == {kname(p, b)}) ~= {k} skip'
    elif name in ('EQI', 'LTI', 'LEI', 'GTI', 'GEI'): s = f'if (R{a} {name} {b - 127}) ~= {k} skip'
    elif name in ('EQ', 'LT', 'LE'): s = f'if (R{a} {name} R{b}) ~= {k} skip'
    elif name in ('TEST',): s = f'if (not R{a}) == {k} skip'
    elif name == 'JMP': s = f'-> {pc + 1 + sj}'
    elif name == 'CALL': s = f'R{a}..R{a+c-2} = R{a}(R{a+1}..{b-1} args)'
    elif name == 'CLOSURE': s = f'R{a} = closure#{bx}'
    elif name in ('FORPREP', 'FORLOOP', 'TFORPREP', 'TFORLOOP'): s = f'R{a} bx={bx}'
    elif name in ('RETURN', 'RETURN1'): s = f'return R{a}..'
    else: s = f'A={a} B={b} C={c} k={k}'
    return f'{name:9} {s}'


def names(p):
    """Имя для каждого дочернего прото по SETFIELD/SETTABUP после CLOSURE."""
    res = {}
    for pc, w in enumerate(p.code):
        if w & 0x7F == 79:
            a = (w >> 7) & 0xFF; bx = (w >> 15) & 0x1FFFF
            for w2 in p.code[pc + 1:pc + 4]:
                op = w2 & 0x7F; k = (w2 >> 15) & 1; c = (w2 >> 24) & 0xFF; b = (w2 >> 16) & 0xFF
                if op in (18, 15) and not k and c == a:
                    res[bx] = p.k[b]; break
    return res


def dump(p, title='main', want=None, depth=0):
    nm = names(p)
    if want is None or any(w in title for w in want):
        ln = lines(p)
        print(f'\n=== {title} (строки {p.line}-{p.lastline}, параметров {p.np})')
        locs = ', '.join(f'{v[0]}' for v in p.loc[:30])
        if locs: print('   locals:', locs)
        for pc, w in enumerate(p.code):
            print(f'  {pc:4} [{ln[pc] if pc < len(ln) else "?":>4}] {fmt(p, pc, w)}')
    for i, ch in enumerate(p.ch):
        dump(ch, f'{title}/{nm.get(i, "#%d" % i)}', want, depth + 1)


if __name__ == '__main__':
    path = sys.argv[1]; want = sys.argv[2:] or None
    dump(load(path), 'main', want)
