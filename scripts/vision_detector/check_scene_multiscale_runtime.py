#!/usr/bin/env python3
"""Actual Java scene runtime audit: geometry, safety, three sizes AND automatic path.

This intentionally reports losses of old spatial veto coverage, including when
cell objectness retention passed. It never replaces the production model, never
writes profile records, and is not an Android/device or full route test.
"""
import argparse
import json
from pathlib import Path
import shutil
import struct
import subprocess
import tempfile
import numpy as np
from check_scene_multiscale_export import STUBS, ROOT


def summary(text):
    x=text.split(',')
    return dict(scene=x[0],confidence=float(x[1]),blocking_error=x[2]=='true',helper_overlay=x[3]=='true',
                flags=list(map(float,x[4:7])),recovered=x[7]=='true')


def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('--data',type=Path,required=True)
    p.add_argument('--base',type=Path,required=True)
    p.add_argument('--model',type=Path,required=True)
    p.add_argument('--report',type=Path,required=True)
    a=p.parse_args()
    rows=[r for r in json.loads((a.data/'dataset.json').read_text())['records']if r['split']!='train']
    results=[]
    with tempfile.TemporaryDirectory(prefix='scene-runtime-audit-')as tmp:
        work=Path(tmp);inputs=work/'inputs.bin'
        with inputs.open('wb')as f:
            f.write(struct.pack('>i',len(rows)))
            for r in rows:
                tag=r['tag'].encode('utf-8');assert b'\x00'not in tag and len(tag)<65536
                rgb=np.load(a.data/r['rgb']);h,w=rgb.shape[:2]
                f.write(struct.pack('>H',len(tag))+tag+struct.pack('>ii',w,h)+rgb.tobytes())
        sources=[]
        for name,text in STUBS.items():
            q=work/name;q.parent.mkdir(parents=True,exist_ok=True);q.write_text(text);sources.append(q)
        src=ROOT/'asylum_helper_apk/src/ru/doublejoy/asylumhelper'
        sources += [src/(n+'.java')for n in ('CnnOps','SceneUiCnn','ErrorPlate','HeroScreen')]
        sources += [ROOT/'scripts/tests/SceneMultiscaleRuntimeAudit.java']
        classes=work/'classes';classes.mkdir()
        subprocess.run([shutil.which('javac')or'/tmp/helper-env/bin/javac','-encoding','UTF-8','-d',str(classes),*map(str,sources)],check=True)
        proc=subprocess.run([shutil.which('java')or'/tmp/helper-env/bin/java','-cp',str(classes),
                             'ru.doublejoy.asylumhelper.SceneMultiscaleRuntimeAudit',str(a.base.resolve()),str(a.model.resolve()),str(inputs)],
                            check=True,capture_output=True,text=True)
        for line in proc.stdout.splitlines():
            parts=line.split('\t');index=int(parts[0]);r=rows[index]
            before,after=summary(parts[3]),summary(parts[4]);coverage=[]
            for name,text in zip(('danger_bm_zone','danger_bottom_spend_btn','danger_equip_remove_replace'),parts[5:]):
                old,new,lost,added=map(int,text.split(','))
                coverage.append(dict(name=name,baseline_points=old,candidate_points=new,lost=lost,added=added))
            results.append(dict(tag=r['tag'],split=r['split'],width=int(parts[2]),expected=r['scene'],baseline=before,candidate=after,
                                safety_positive_misses=[name for i,name in enumerate(('overlay_system_or_helper','overlay_error_modal','overlay_top_banner'))
                                    if r['flags'].get(name,0)>=.5 and after['flags'][i]<.55],
                                lost_blocking_error=before['blocking_error']and not after['blocking_error'],
                                new_safety_false_vetoes=[name for i,name in enumerate(('overlay_system_or_helper','overlay_error_modal','overlay_top_banner'))
                                    if r['flags'].get(name,0)<.5 and before['flags'][i]<.55 and after['flags'][i]>=.55],
                                lost_scene_thresholds=[t for t in (.55,.75,.90)if before['scene']==r['scene']and before['confidence']>=t
                                    and not(after['scene']==r['scene']and after['confidence']>=t)],
                                danger_coverage=coverage))
    retained=all(not(r['safety_positive_misses']or r['lost_blocking_error']or r['new_safety_false_vetoes']
                     or r['lost_scene_thresholds']or any(c['lost']for c in r['danger_coverage']))for r in results)
    report=dict(cases=len(results),frames=len(rows),widths=[96,144,192,'automatic'],finite_and_normalized=True,
                danger_objectness_threshold=.30,danger_tap_margin=.012,retention_gates_pass=retained,deployment_approved=False,
                rows=results,limitations=['Read-only Android doubles; actual production Java CNN and geometry.',
                    '61x81 spatial probe grid per danger class is not an exhaustive geometric proof.',
                    'Old danger predictions are a retention guard, not new ground truth.',
                    'This test does not run engine actions or prove complete route/device acceptance.'])
    a.report.write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n')
    print(json.dumps(dict(cases=len(results),lost_blocking_errors=sum(r['lost_blocking_error']for r in results),
                         danger_coverage_loss_rows=sum(any(c['lost']for c in r['danger_coverage'])for r in results))))


if __name__=='__main__':
    main()
