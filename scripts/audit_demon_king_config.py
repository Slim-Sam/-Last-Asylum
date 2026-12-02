#!/usr/bin/env python3
"""Extract and check specific client 1.0.124 data; NOT a combat simulator.

Input is the previously verified cache folder with dec/ and raw/ subfolders.
Lua createtable prelude is skipped; straight-line literal ops are interpreted.
Float-tag ambiguity and metatable defaults are handled only for selected fields.
"""
import argparse, ast, hashlib, json, struct
from pathlib import Path
from lua54_dump import parse_main, reconstruct_literal_tables


def large_literal(path, expected_key):
    const, code = parse_main(str(path)); regs = {}; tables = []; skip_until = -1
    for pc in range(len(code) // 4):
        w = struct.unpack_from('<I', code, pc * 4)[0]
        op = w & 127; a = (w >> 7) & 255; k = (w >> 15) & 1
        b = (w >> 16) & 255; c = (w >> 24) & 255; bx = (w >> 15) & 131071
        if pc < skip_until: continue
        if op == 11 and const[c] == 'createtable':
            # The emitted optional createtable / fallback block spans 9 ops.
            pattern = [struct.unpack_from('<I', code, i * 4)[0] & 127 for i in range(pc, pc + 9)]
            assert pattern == [11, 66, 56, 11, 1, 1, 68, 66, 56], (pc, pattern)
            skip_until = pc + 9; continue
        if op == 9: break  # later dynamic metatable loop is not executed
        if op == 19: regs[a] = {}; tables.append(regs[a])
        elif op == 0: regs[a] = regs[b]
        elif op in (1, 2): regs[a] = bx - 65535
        elif op == 3: regs[a] = const[bx]
        elif op == 5: regs[a] = False
        elif op == 7: regs[a] = True
        elif op == 18: regs[a][const[b]] = const[c] if k else regs[c]
        elif op == 16: regs[a][regs[b]] = const[c] if k else regs[c]
        elif op == 17: regs[a][b] = const[c] if k else regs[c]
        elif op == 12: regs[a] = regs[b][regs[c]]
        elif op == 13: regs[a] = regs[b][c]
        elif op == 78:
            assert not k and b
            for j in range(1, b + 1): regs[a][c + j] = regs[a + j]
        elif op not in (81, 82): raise ValueError(f'{path.name}: pc={pc}, op={op}')
    matches = [t for t in tables if expected_key in t]
    assert len(matches) == 1, (path.name, len(matches))
    return matches[0], tables


def calc(expr, n):
    tree = ast.parse(expr, mode='eval')
    def run(node):
        if isinstance(node, ast.Expression): return run(node.body)
        if isinstance(node, ast.Constant) and type(node.value) in (int, float): return node.value
        if isinstance(node, ast.Name) and node.id == 'n1': return n
        if isinstance(node, ast.BinOp):
            a, b = run(node.left), run(node.right)
            if isinstance(node.op, ast.Add): return a + b
            if isinstance(node.op, ast.Sub): return a - b
            if isinstance(node.op, ast.Mult): return a * b
            if isinstance(node.op, ast.Div): return a / b
        raise ValueError(ast.dump(node))
    return run(tree)


def main():
    ap = argparse.ArgumentParser(); ap.add_argument('--cache', default='/tmp/la/cache'); args = ap.parse_args()
    dec = Path(args.cache) / 'dec'
    skill, _ = large_literal(dec / 'HeroSkillBase.luac', '3000615')
    assert len(skill) == 2127
    tests = [(3000615, 35, 717.75), (5001115, 10, 373.5), (5002013, 25, 607.5), (5000213, 21, 510.45)]
    for key, level, expected in tests:
        assert abs(calc(skill[str(key)]['param1'], level) - expected) < 1e-8
    cases = [(3000615,35), (3000623,35), (3000635,35), (3000645,35), (5002013,25), (5002033,25), (5002043,30), (5000223,30), (5000243,30), (5001115,10), (5001122,9), (5001123,9), (5001133,9), (5001143,9)]
    rows = []
    for key, level in cases:
        entry = skill[str(key)]; expr = entry['param1']
        rows.append({'id': key, 'level': level, 'formula': expr, 'parameter': round(calc(expr, level), 5), 'skillIds': entry.get('skillId'), 'unlockAwaken': entry.get('unlockAwaken', 0)})
    attrs = reconstruct_literal_tables(dec/'HeroCampAttr.luac')[0]
    bonuses = {}
    for tier in ('3','4'):
        row = attrs[tier]; nums = [struct.unpack('<d', struct.pack('<q', x['percent']))[0] for x in row['attribute'].values()]
        bonuses[tier] = {'sameCampHeroCount':row['sameCampHeroCount'], 'raw_percent_values':nums}
    assert bonuses['3']['sameCampHeroCount'] == 4 and bonuses['4']['sameCampHeroCount'] == 5
    assert all(abs(v-.15)<1e-10 for v in bonuses['3']['raw_percent_values'])
    assert all(abs(v-.2)<1e-10 for v in bonuses['4']['raw_percent_values'])
    boss, _ = large_literal(dec/'SlgMonsterAttr.luac','70102'); enemy = boss['70102']; assert len(enemy['hero'])==5
    ids=[v['id'] for v in enemy['hero'].values()]; assert ids == [141001,141002,141003,141004,141005]
    hero_tables=reconstruct_literal_tables(dec/'HeroInfo.luac'); heroes=next(t for t in hero_tables if '141001' in t); default=hero_tables[-2]
    assert default['skillGroupIds']=={} and all('skillGroupIds' not in heroes[str(i)] for i in ids)
    fight_tables=reconstruct_literal_tables(dec/'FightSettle.luac'); fight=next(t for t in fight_tables if '31' in t and '9' in t)
    result={'version':'1.0.124 cached client', 'files_sha256':{p:hashlib.sha256((dec/p).read_bytes()).hexdigest() for p in ('HeroSkillBase.luac','HeroCampAttr.luac','SlgMonsterAttr.luac','HeroInfo.luac','FightSettle.luac')},'verified_screen_examples':tests,'parameters':rows,'camp_tiers':bonuses,'boss_attr_70102':enemy,'enemy_hero_ids_no_explicit_skillGroupIds':ids,'enemy_default_skillGroupIds':default['skillGroupIds'],'fight_settle_9_and_31_battleTime':{k:fight[k].get('battleTime') for k in ('9','31')},'caveat':'skillId link, cast intervals, runtime target count, damage resolution, boss-specific FightSettle type and server behavior are not established; not a damage simulation.'}
    print(json.dumps(result,ensure_ascii=False,indent=2))
if __name__ == '__main__': main()
