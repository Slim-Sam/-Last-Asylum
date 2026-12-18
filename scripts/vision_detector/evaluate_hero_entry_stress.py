#!/usr/bin/env python3
"""Review unrelated/cropped local screenshots with an observation-only model.

These are small, same-user development examples, not independent validation.
"""
import argparse
from collections import Counter
import hashlib
import json
from pathlib import Path

from inspect_hero_entry_probe import NumericModel,inspect
from train_route_detector_probe import valid_name


def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('--manifest',type=Path,default=Path(__file__).with_name('hero_entry_stress_manifest.json'))
    for flag in ('images','scene-weights','target-weights','report'):p.add_argument('--'+flag,type=Path,required=True)
    a=p.parse_args()
    if a.report.exists() or a.report.suffix!='.json':p.error('report must be a new .json file')
    data=json.loads(a.manifest.read_text(encoding='utf-8'))
    if data.get('format')!='hero-entry-stress-v1' or not isinstance(data.get('samples'),list) or not data['samples']:raise ValueError('invalid stress manifest')
    scene=NumericModel(a.scene_weights,'scene');targets=NumericModel(a.target_weights,'targets');seen=set();frames=[];totals=Counter()
    root=a.images.resolve()
    for row in data['samples']:
        name=row['image'];valid_name(name,False);path=(root/name).resolve()
        if path.parent!=root or row.get('expected_scene')!='other_or_unsupported' or row.get('target_boxes')!=[]:raise ValueError('unreviewed stress frame')
        digest=hashlib.sha256(path.read_bytes()).hexdigest()
        if digest!=row['sha256'] or digest in seen:raise ValueError('hash mismatch or duplicate')
        seen.add(digest);v=inspect(path,scene,targets)
        if v['image_sha256']!=digest:raise ValueError('source changed during inspection')
        counts=Counter(d['class'] for d in v['candidates'])
        totals['frames']+=1;totals['unsupported_geometry']+=int(v['scene_candidate']=='unsupported_geometry')
        totals['possible_hero_button_hypotheses']+=int(v['hypothesis']=='possible_hero_button')
        totals['possible_list_hypotheses']+=int(v['hypothesis'].startswith('possible_list'))
        totals['actions_permitted']+=int(v['action_permitted']);totals['actions_executed']+=int(v['action_executed'])
        for c in ('hero_navigation_button','all_tab_active','all_tab_inactive'):totals['false_'+c]+=counts[c]
        frames.append({'image':name,'scene_candidate':v['scene_candidate'],'scene_score':v['scene_score'],'hypothesis':v['hypothesis'],'false_candidates':dict(counts),'truncated':v['truncated']})
    result={'warning':'Same-user development stress test, not independent; classifier may fail on other screens. No action authorized.',
            'manifest_sha256':hashlib.sha256(a.manifest.read_bytes()).hexdigest(),
            'scene_model_sha256':hashlib.sha256(a.scene_weights.read_bytes()).hexdigest(),'target_model_sha256':hashlib.sha256(a.target_weights.read_bytes()).hexdigest(),
            'totals':dict(totals),'frames':frames}
    a.report.parent.mkdir(parents=True,exist_ok=True)
    with a.report.open('x',encoding='utf-8') as f:json.dump(result,f,ensure_ascii=False,indent=2);f.write('\n')
    print(json.dumps({k:v for k,v in result.items() if k!='frames'},ensure_ascii=False,indent=2))


if __name__=='__main__':main()
