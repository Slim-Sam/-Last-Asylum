#!/usr/bin/env python3
"""Report 1.0.70 (15.12, BlueStacks 720x1280): the clean «Стеллар» card was read as covered by a system/helper panel
(overlay_system_or_helper 0.60-0.79 with no helper pixels and no banner) — both hero walks stopped «перекрытие не исчезло».
Only the residual system/helper head (scene_ui_cnn tensors 14-15) was re-fitted
(scripts/vision_detector/finetune_system_overlay_stellar.py); every other tensor is bitwise the model of f7d5572.
Actual Java SceneUiCnn on the recorded JPEGs (run 2 held out of the fit) + synthetic panels; no device/game, no APK build."""
import ast, hashlib, json, subprocess, sys, tempfile
from pathlib import Path
import numpy as np
from PIL import Image
from test_cnn_vision_and_route import write_raw_rgb

ROOT=Path(__file__).resolve().parents[1]
SRC=ROOT/'asylum_helper_apk/src/ru/doublejoy/asylumhelper'
JAR=Path(sys.argv[1] if len(sys.argv)>1 else '/tmp/helper-env/json.jar')
PREVIOUS='f7d5572'   # last commit with the previous scene model (dac04b22…51d5c8, finding 39 «Кафа»)
REPORT=ROOT/'scripts/vision_detector/research/scene_ui_cnn_stellar_report.json'

def check_lineage():
    sys.path.insert(0,str(ROOT/'scripts/vision_detector'))
    from cnn_ops import unpack_fp16_model
    raw=(ROOT/'asylum_helper_apk/assets/scene_ui_cnn.bin').read_bytes()
    old=subprocess.check_output(['git','show',PREVIOUS+':asylum_helper_apk/assets/scene_ui_cnn.bin'],cwd=ROOT)
    assert hashlib.sha256(old).hexdigest()=='dac04b22049074443e83906f43c8e2f888a664f46356d52dbcd2619d0351d5c8'
    report=json.loads(REPORT.read_text())
    sha=hashlib.sha256(raw).hexdigest(); assert sha==report['sha256'],'model differs from the gated report'
    assert report['base_sha256']==hashlib.sha256(old).hexdigest()
    java=(SRC/'SceneUiCnn.java').read_text(); assert f'ASSET_SHA256 = "{sha}"' in java,'SceneUiCnn pin not updated'
    t=unpack_fp16_model(raw,b'LASCEN01'); o=unpack_fp16_model(old,b'LASCEN01')
    assert len(t)==len(o)==16
    for i in range(14): np.testing.assert_array_equal(t[i],o[i])
    assert t[14].shape==(256,) and t[15].shape==(1,) and max(abs(t[14]).max(),abs(t[15]).max())<=4
    assert all(np.isfinite(x).all() for x in t)
    assert report['thresholds_unchanged'] and report['minimum_fp16_constraint_margin']>0
    assert report['stellar_train_max']<=.15 and report['stellar_overlay_min_96']>=.85 and report['stellar_holdout_max']<.55
    assert report['stellar_reviewed_max']<=.40
    assert all(c['kind'].startswith(('stellar','lucius')) for c in report['crossings']),'only reviewed frames changed their side of 0.55'
    c=report['counts']
    assert c['historical']==954 and c['scan']>=7000 and c['report']>=11000 and c['guard']>=900, c
    assert c['stellar_holdout']==38 and c['stellar_reviewed']==30 and c['stellar_helper_pill']==5 and c['lucius_reviewed']==4, c
    assert len(report['rows'])>=2000
    for row in report['rows']:
        kind,b,after,tag=row['kind'],row['before'],row['after'],row['tag']
        if kind=='stellar_holdout': assert after<.55,row; continue
        if kind=='stellar_reviewed': assert after<=.40,row
        elif kind=='lucius_reviewed': assert after<=.50,row
        elif kind=='stellar_helper_pill': assert after>=(.55 if b>=.55 else b-.01),row   # Helper's own pill: never weaker
        elif kind=='stellar_overlay' and not tag.endswith('@96'): assert after>=min(.85,b-.01),row
        elif kind.endswith('_clean'): assert after<=.15,row
        elif kind.endswith('_overlay'): assert after>=.85,row
        elif row['label']==1: assert after>=.60,row
        elif b>=.55: assert after>=.55,row
        else: assert after<.55,row
    print('OK  scene model: only the residual system/helper head 14-15 differs from',PREVIOUS,'; gated report matches')

def main():
    check_lineage()
    sys.path.insert(0,str(ROOT/'scripts/vision_detector'))
    from train_scene_ui_cnn import synthesize_overlays
    wanted={'android/graphics/Bitmap.java','android/content/res/AssetManager.java','android/content/Context.java','android/util/AtomicFile.java'}
    stubs={}
    for n in ast.walk(ast.parse((ROOT/'scripts/test_cnn_vision_and_route.py').read_text())):
        if isinstance(n,ast.Call) and isinstance(n.func,ast.Attribute) and n.func.attr=='write_text' and n.args:
            dest=n.func.value
            if isinstance(dest,ast.BinOp) and isinstance(dest.right,ast.Constant) and dest.right.value in wanted:
                stubs[dest.right.value]=ast.literal_eval(n.args[0])
    assert set(stubs)==wanted
    with tempfile.TemporaryDirectory(prefix='live70-stellar-') as temp:
        work=Path(temp)
        for name,text in stubs.items():
            p=work/name; p.parent.mkdir(parents=True,exist_ok=True); p.write_text(text)
        manifest=json.loads((ROOT/'scripts/fixtures/live70_stellar/manifest.json').read_text())
        assert len(manifest['samples'])==5 and {r['split'] for r in manifest['samples']}=={'train','holdout'}
        clean=[];panels=[]
        for row in manifest['samples']:
            p=ROOT/row['image']; assert hashlib.sha256(p.read_bytes()).hexdigest()==row['sha256']
            im=Image.open(p).convert('RGB')
            im=im.resize((720,1280),Image.Resampling.BILINEAR)  # BlueStacks 720x1280 (report 640x1138, scan 360x640 copies)
            write_raw_rgb(im,work/(p.stem+'.raw')); clean.append(p.stem)
            for kind in ('helper_pill','system_volume'):
                rgb=synthesize_overlays(np.asarray(im),np.random.default_rng(70),kind)
                write_raw_rgb(Image.fromarray(rgb),work/f'{p.stem}_{kind}.raw'); panels.append(f'{p.stem}_{kind}')
        classes=work/'classes'; classes.mkdir()
        files=[str(p) for p in work.rglob('*.java')]
        files+=[str(SRC/(n+'.java')) for n in ('ErrorPlate','HeroScreen','DigitOcr','CnnOps','SceneUiCnn')]
        files+=[str(ROOT/'scripts/tests/Live70StellarTest.java')]
        subprocess.run(['javac','-encoding','UTF-8','-source','8','-target','8','-nowarn','-cp',str(JAR),'-d',str(classes),*files],check=True)
        subprocess.run(['java','-Dfile.encoding=UTF-8','-cp',f'{classes}:{JAR}','ru.doublejoy.asylumhelper.Live70StellarTest',
                        str(ROOT/'asylum_helper_apk/assets'),str(work),','.join(clean),','.join(panels)],check=True)

if __name__=='__main__': main()
