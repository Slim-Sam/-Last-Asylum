#!/usr/bin/env python3
"""Парсер LuaJIT bytecode dump (формат xLua/LuaJIT, файлы *.luac игры Last Asylum).

Порядок в прототипе (эмпирически выверено на данных игры v1.0.124):
  flags(uleb), numparams(u8), framesize(u8), sizebc(uleb), instr(sizebc*4),
  sizeuv(uleb) + uv(sizeuv*2) [если PROTO_CHILD? — проверяемо],
  sizekn(uleb) + константы [теги: 0=nil 1=false 2=true 3=int64LE 4=str(uleb len+1) 5=doubleLE],
  sizechild(uleb) + дети (рекурсивно), [debug: sizedbg(uleb)+данные]
Валидация: CardMasterCard.luac = 7523 шаблона (известная истина).
"""
import struct, sys

class Reader:
    def __init__(self, b):
        self.b = b; self.i = 0
    def u8(self):
        v = self.b[self.i]; self.i += 1; return v
    def bytes(self, n):
        v = self.b[self.i:self.i+n]; self.i += n; return v
    def uleb(self):
        v = 0; sh = 0
        while True:
            c = self.b[self.i]; self.i += 1
            v |= (c & 0x7F) << sh; sh += 7
            if not (c & 0x80): return v
    def double(self):
        v = struct.unpack_from('<d', self.b, self.i)[0]; self.i += 8; return v
    def int64(self):
        v = struct.unpack_from('<q', self.b, self.i)[0]; self.i += 8; return v

K_NIL, K_FALSE, K_TRUE, K_INT, K_STR, K_NUM = 0, 1, 2, 3, 4, 5

class Proto:
    __slots__ = ('flags','numparams','framesize','nbc','constants','children','name')
    def __init__(self):
        self.constants = []; self.children = []; self.flags = 0
        self.numparams = 0; self.framesize = 0; self.nbc = 0; self.name = ''

def read_proto(r, depth=0, chunkname=''):
    p = Proto()
    p.flags = r.uleb()
    p.numparams = r.u8()
    p.framesize = r.u8()
    p.nbc = r.uleb()
    r.bytes(p.nbc * 4)                      # инструкции
    sizeuv = r.uleb()                       # upvalue refs
    r.bytes(sizeuv * 2)
    sizekn = r.uleb() + 1                   # констант на 1 больше записанного
    for _ in range(sizekn):
        tag = r.u8()
        if tag == K_NIL: p.constants.append(None)
        elif tag == K_FALSE: p.constants.append(False)
        elif tag == K_TRUE: p.constants.append(True)
        elif tag == K_INT: p.constants.append(r.int64())
        elif tag == K_STR:
            ln = r.uleb() - 1
            p.constants.append(r.bytes(ln).decode('utf-8', 'replace'))
        elif tag == K_NUM: p.constants.append(r.double())
        else:
            raise ValueError(f'tag {tag} @ {r.i-1} (depth {depth})')
    nch = r.uleb() + 1
    for _ in range(nch):
        p.children.append(read_proto(r, depth+1, chunkname))
    return p

def parse_dump(path):
    b = open(path, 'rb').read()
    if b[:3] != b'\x1bLJ': raise ValueError('не LuaJIT dump')
    r = Reader(b)
    r.i = 3
    version = r.u8()
    flags = r.uleb()                        # dump flags (strip и пр.)
    if not (flags & 1):                     # не stripped → chunkname
        ln = r.uleb()
        chunkname = r.bytes(ln).decode('utf-8', 'replace')
    else:
        chunkname = ''
    protos = []
    while r.i < len(b):
        protos.append(read_proto(r, 0, chunkname))
    return {'version': version, 'dumpflags': flags, 'chunkname': chunkname, 'protos': protos}

def walk(p, fn, depth=0):
    fn(p, depth)
    for c in p.children: walk(c, fn, depth+1)

def all_constants(dump):
    """Все константы (строки+числа) по всем прототипам, с подсчётом."""
    seen = []
    def fn(p, d):
        seen.append((p, d))
    for pr in dump['protos']: walk(pr, fn)
    return seen

if __name__ == '__main__':
    d = parse_dump(sys.argv[1])
    nstr = sum(1 for pr,_ in all_constants(d) for c in pr.constants if isinstance(c,str))
    nnum = sum(1 for pr,_ in all_constants(d) for c in pr.constants if isinstance(c,(int,float)))
    print(f"version={d['version']} flags={d['dumpflags']} protos={len(d['protos'])} строк={nstr} чисел={nnum}")
