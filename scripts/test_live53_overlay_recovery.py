#!/usr/bin/env python3
"""Real53 report JPEGs + actual models/dispatcher. No device/game or APK build.
Tests the previously missing stats -> stars -> two skill observations chain.
Resized JPEGs and synthetic overlays are explicitly not native device captures.
"""
import ast
import hashlib
import json
from pathlib import Path
import subprocess
import tempfile
import sys
import zipfile
import io
from PIL import Image, ImageDraw
from test_cnn_vision_and_route import write_raw_rgb

ROOT=Path(__file__).resolve().parents[1]
SRC=ROOT/'asylum_helper_apk/src/ru/doublejoy/asylumhelper'
JAR=Path(sys.argv[1]if len(sys.argv)>1 else '/tmp/helper-env/json.jar')
BASE_COMMIT='0b3b5a290a95c60f503e656b03044b13b6eb8cea'


def main():
    wanted={'android/graphics/Bitmap.java','android/content/res/AssetManager.java','android/content/Context.java','android/util/AtomicFile.java'}
    stubs={}
    for n in ast.walk(ast.parse((ROOT/'scripts/test_cnn_vision_and_route.py').read_text())):
        if isinstance(n,ast.Call)and isinstance(n.func,ast.Attribute)and n.func.attr=='write_text'and n.args:
            dest=n.func.value
            if isinstance(dest,ast.BinOp)and isinstance(dest.right,ast.Constant)and dest.right.value in wanted:
                stubs[dest.right.value]=ast.literal_eval(n.args[0])
    assert set(stubs)==wanted
    with tempfile.TemporaryDirectory(prefix='live53-overlay-')as temp:
        work=Path(temp)
        for name,text in stubs.items():
            p=work/name;p.parent.mkdir(parents=True,exist_ok=True);p.write_text(text)
        manifest=json.loads((ROOT/'scripts/fixtures/live53_overlay/manifest.json').read_text())
        for row in manifest['samples']:
            p=ROOT/row['image'];assert hashlib.sha256(p.read_bytes()).hexdigest()==row['sha256']
            im=Image.open(p).convert('RGB')
            for width in (360,640,720,1080):
                resized=im.resize((width,round(im.height*width/im.width)),Image.Resampling.BILINEAR)
                write_raw_rgb(resized,work/(p.stem+'_'+str(width)+'.raw'))
            if p.stem=='lucius_stats_a':
                # Synthetic paired positives on the exact formerly false-positive
                # background. Label them honestly; not real Android panels.
                for kind in ('helper_pill','system_volume'):
                    changed=im.copy();draw=ImageDraw.Draw(changed);w,h=changed.size
                    if kind=='helper_pill':draw.rounded_rectangle((int(.18*w),int(.022*h),int(.76*w),int(.068*h)),radius=12,fill=(108,62,188))
                    else:
                        x0,y0,x1,y1=int(.82*w),int(.20*h),int(.95*w),int(.50*h)
                        draw.rounded_rectangle((x0,y0,x1,y1),radius=18,fill=(38,42,48))
                        draw.rounded_rectangle((x0+12,int(.32*h),x1-12,y1-14),radius=8,fill=(90,165,250))
                    write_raw_rgb(changed,work/('synthetic_'+kind+'.raw'))
        audit=[]
        for row in manifest['audit_frames']:
            p=ROOT/row['image'];assert hashlib.sha256(p.read_bytes()).hexdigest()==row['sha256']
            name='audit_'+p.stem+'.raw';audit.append(name)
            write_raw_rgb(Image.open(p).convert('RGB'),work/name)
        (work/'audit_names.json').write_text(json.dumps(audit))
        for p in [*(ROOT/'scripts/fixtures/live52_tabs').glob('*.jpg'),*(ROOT/'scripts/fixtures/live59_banner').glob('*.jpg')]:
            write_raw_rgb(Image.open(p).convert('RGB'),work/(p.stem+'.raw'))
        # Three real previously labelled overlay guards, not synthetic panels.
        with zipfile.ZipFile(ROOT/'helper_data/scans/screens_20261204_171016_ac3d53a4.zip')as z:
            for name,member in [('real_city_overlay','screens/step_1796378689327_1.jpg'),('real_daskal_overlay','screens/step_1796378715472_3.jpg'),('real_locked_overlay','screens/step_1796378960398_32.jpg')]:
                write_raw_rgb(Image.open(io.BytesIO(z.read(member))).convert('RGB'),work/(name+'.raw'))
        baseline=subprocess.check_output(['git','show',BASE_COMMIT+':asylum_helper_apk/assets/scene_ui_cnn.bin'],cwd=ROOT)
        (work/'baseline.bin').write_bytes(baseline)
        # The system-overlay repair as published (finding 39 later re-trained scene tensors 8-11 on top of it).
        (work/'repair.bin').write_bytes(subprocess.check_output(['git','show','e711057:asylum_helper_apk/assets/scene_ui_cnn.bin'],cwd=ROOT))
        from cnn_ops import unpack_fp16_model, pack_fp16_model
        import numpy as np
        tensors=unpack_fp16_model(baseline,b'LASCEN01')
        for name,bad in [('bad15',tensors+[np.zeros(256)]),('bad16',tensors+[np.zeros(255),np.zeros(1)]),('bad17',tensors+[np.zeros(256),np.zeros(1),np.zeros(1)])]:
            (work/(name+'.bin')).write_bytes(pack_fp16_model(b'LASCEN01',bad)[0])
        (work/'zero_residual.bin').write_bytes(pack_fp16_model(b'LASCEN01',tensors+[np.zeros(256),np.zeros(1)])[0])
        classes=work/'classes';classes.mkdir()
        files=[str(p)for p in work.rglob('*.java')]
        files += [str(SRC/(n+'.java'))for n in ('ErrorPlate','HeroScreen','DigitOcr','CnnOps','HeroIdCnn','SceneUiCnn','RuTextOcrCnn','EquipmentObservationStore','VerifiedEquipmentCache','EquipmentTable','HeroInspectorEngine','ProfileDb')]
        files += [str(ROOT/'scripts/tests/Live53OverlayRecoveryTest.java')]
        subprocess.run(['javac','-encoding','UTF-8','-source','8','-target','8','-cp',str(JAR),'-d',str(classes),*files],check=True)
        subprocess.run(['java','-cp',f'{classes}:{JAR}','ru.doublejoy.asylumhelper.Live53OverlayRecoveryTest',str(ROOT/'asylum_helper_apk/assets'),str(work)],check=True)


if __name__=='__main__':main()
