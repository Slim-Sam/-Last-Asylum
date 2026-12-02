#!/usr/bin/env python3
"""Audit local v1.0.124 Frenzy configuration, not live server behaviour."""
import argparse, json, struct
from pathlib import Path
from lua54_dump import reconstruct_literal_tables

def fp(v):
    return struct.unpack('<d',struct.pack('<q',v))[0] if isinstance(v,int) and abs(v)>10**12 else v

def main():
    p=argparse.ArgumentParser();p.add_argument('--cache',default='/tmp/la/cache');a=p.parse_args(); dec=Path(a.cache)/'dec'
    war=reconstruct_literal_tables(dec/'Warfrenzy.luac');default=war[-1]['__index']; effects=default['benefit']; assert effects[1]['Type']==10017 and effects[2]['Type']==5001
    assert abs(fp(effects[1]['Value'])-.01)<1e-12 and default['time']==900000
    table=reconstruct_literal_tables(dec/'LordJobSkillLevelEffect.luac');defs=table[-1]['__index'];out={}
    for skill in (2005,2023):
        rows=sorted([t for t in table if t.get('skillId')==skill],key=lambda r:r.get('level',defs['level']))
        levels=[{'level':r.get('level',defs['level']),'benefit_type':r['benefits'][1]['Type'],'value':fp(r['benefits'][1]['Value'])} for r in rows]
        assert [r['level'] for r in levels]==[1,2,3,4,5] and all(abs(r['value']-r['level']/100)<1e-12 for r in levels)
        out[skill]=levels
    print(json.dumps({'warfrenzy_11_time_ms':default['time'],'warfrenzy_11_hero_damage_type':10017,'warfrenzy_11_hero_damage_value':fp(effects[1]['Value']),'level_effects':out,'caveat':'Super Frenzy 2023 description says hero ATK, but local effect type is 3000008, named Frenzy damage; runtime reconciliation is unknown.'},ensure_ascii=False,indent=2))
if __name__=='__main__': main()
