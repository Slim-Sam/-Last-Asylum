#!/usr/bin/env python3
"""Finding 36: real 13.12 1.0.62 report frames from a 20:9 phone (720x1560).
The right «>» arrow over Джокер's white playing card was not confirmed -> the walk stopped at hero 12.
Actual models + dispatcher on recorded JPEGs (restored to 720x1560); no device/game or APK build."""
import ast, hashlib, json, subprocess, sys, tempfile
from pathlib import Path
from PIL import Image
from test_cnn_vision_and_route import write_raw_rgb

ROOT=Path(__file__).resolve().parents[1]
SRC=ROOT/'asylum_helper_apk/src/ru/doublejoy/asylumhelper'
JAR=Path(sys.argv[1] if len(sys.argv)>1 else '/tmp/helper-env/json.jar')

def main():
    wanted={'android/graphics/Bitmap.java','android/content/res/AssetManager.java','android/content/Context.java','android/util/AtomicFile.java'}
    stubs={}
    for n in ast.walk(ast.parse((ROOT/'scripts/test_cnn_vision_and_route.py').read_text())):
        if isinstance(n,ast.Call) and isinstance(n.func,ast.Attribute) and n.func.attr=='write_text' and n.args:
            dest=n.func.value
            if isinstance(dest,ast.BinOp) and isinstance(dest.right,ast.Constant) and dest.right.value in wanted:
                stubs[dest.right.value]=ast.literal_eval(n.args[0])
    assert set(stubs)==wanted
    with tempfile.TemporaryDirectory(prefix='live63-arrow-') as temp:
        work=Path(temp)
        for name,text in stubs.items():
            p=work/name; p.parent.mkdir(parents=True,exist_ok=True); p.write_text(text)
        manifest=json.loads((ROOT/'scripts/fixtures/live63_arrow/manifest.json').read_text())
        for row in manifest['samples']:
            p=ROOT/row['image']; assert hashlib.sha256(p.read_bytes()).hexdigest()==row['sha256']
            im=Image.open(p).convert('RGB')
            if im.size!=(720,1560): im=im.resize((720,1560),Image.Resampling.BILINEAR)
            write_raw_rgb(im,work/(p.stem+'.raw'))
        # SYNTHETIC negative: Джокер 020 with only the blue-white «>» pixels repainted by the blue background
        # (the grey-white playing card stays). A card touching the window without an arrow must not pass.
        import numpy as np
        im=Image.open(ROOT/'scripts/fixtures/live63_arrow/joker_stats_b5939146_020.jpg').convert('RGB').resize((720,1560),Image.Resampling.BILINEAR)
        a=np.asarray(im).astype(int);H,W,_=a.shape;x0,x1,y0,y1=round(.88*W),round(.98*W),round(.43*H),round(.53*H)
        win=a[y0:y1,x0:x1];arrow=(win.min(2)>=120)&(win[...,2]-win[...,0]>=10)
        win[arrow]=np.array([66,98,128]);a[y0:y1,x0:x1]=win
        assert arrow.sum()>300,arrow.sum()
        write_raw_rgb(Image.fromarray(a.astype('uint8')),work/'synthetic_joker_no_arrow.raw')
        classes=work/'classes'; classes.mkdir()
        files=[str(p) for p in work.rglob('*.java')]
        files+=[str(SRC/(n+'.java')) for n in ('ErrorPlate','HeroScreen','DigitOcr','CnnOps','HeroIdCnn','SceneUiCnn','RuTextOcrCnn','EquipmentObservationStore','VerifiedEquipmentCache','EquipmentTable','HeroInspectorEngine','ProfileDb')]
        files+=[str(ROOT/'scripts/tests/Live63ArrowTest.java')]
        subprocess.run(['javac','-encoding','UTF-8','-source','8','-target','8','-nowarn','-cp',str(JAR),'-d',str(classes),*files],check=True)
        subprocess.run(['java','-cp',f'{classes}:{JAR}','ru.doublejoy.asylumhelper.Live63ArrowTest',str(ROOT/'asylum_helper_apk/assets'),str(work)],check=True)

if __name__=='__main__': main()
