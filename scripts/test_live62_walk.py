#!/usr/bin/env python3
"""Findings 34–35: real 13.12 1.0.61 report frames from a 20:9 phone (720x1560).
Roster rewind that never confirmed the top; game ticker hiding the hero name during the skill walk.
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
    with tempfile.TemporaryDirectory(prefix='live62-walk-') as temp:
        work=Path(temp)
        for name,text in stubs.items():
            p=work/name; p.parent.mkdir(parents=True,exist_ok=True); p.write_text(text)
        manifest=json.loads((ROOT/'scripts/fixtures/live62_walk/manifest.json').read_text())
        for row in manifest['samples']:
            p=ROOT/row['image']; assert hashlib.sha256(p.read_bytes()).hexdigest()==row['sha256']
            im=Image.open(p).convert('RGB')
            if im.size!=(720,1560): im=im.resize((720,1560),Image.Resampling.BILINEAR)
            write_raw_rgb(im,work/(p.stem+'.raw'))
        # Ticker leaving: the real 1.0.61 ticker band of Луи 223 (rows 115-169 of 1387, both gold rules and the text)
        # laid over Клэр's clean skill-tab frame 204 from the same session -> same hero, banner on / banner off.
        fx=ROOT/'scripts/fixtures/live62_walk'
        base=Image.open(fx/'kler_skill_204.jpg').convert('RGB'); band=Image.open(fx/'louis_223.jpg').convert('RGB')
        assert base.size==band.size==(640,1387)
        base.paste(band.crop((0,115,640,170)),(0,115))
        write_raw_rgb(base.resize((720,1560),Image.Resampling.BILINEAR),work/'kler_skill_204_ticker.raw')
        classes=work/'classes'; classes.mkdir()
        files=[str(p) for p in work.rglob('*.java')]
        files+=[str(SRC/(n+'.java')) for n in ('ErrorPlate','HeroScreen','DigitOcr','CnnOps','HeroIdCnn','SceneUiCnn','RuTextOcrCnn','EquipmentObservationStore','VerifiedEquipmentCache','EquipmentTable','HeroInspectorEngine','ProfileDb')]
        files+=[str(ROOT/'scripts/tests/Live62WalkTest.java')]
        subprocess.run(['javac','-encoding','UTF-8','-source','8','-target','8','-nowarn','-cp',str(JAR),'-d',str(classes),*files],check=True)
        subprocess.run(['java','-cp',f'{classes}:{JAR}','ru.doublejoy.asylumhelper.Live62WalkTest',str(ROOT/'asylum_helper_apk/assets'),str(work)],check=True)

if __name__=='__main__': main()
