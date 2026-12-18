#!/usr/bin/env python3
"""Finding 37: roster rewind kept swiping at the top (13.12, 1.0.62: 6 returns in b5939146).
Real report frames: 20:9 top start (b5939146), 20:9 start inside the list (047e4e56), 16:9 with a
return gesture the game did not take (a950c3ec). Actual models + dispatcher on recorded JPEGs
(restored to 720 wide); no device/game or APK build."""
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
    with tempfile.TemporaryDirectory(prefix='live63-roster-') as temp:
        work=Path(temp)
        for name,text in stubs.items():
            p=work/name; p.parent.mkdir(parents=True,exist_ok=True); p.write_text(text)
        manifest=json.loads((ROOT/'scripts/fixtures/live63_roster/manifest.json').read_text())
        for row in manifest['samples']:
            p=ROOT/row['image']; assert hashlib.sha256(p.read_bytes()).hexdigest()==row['sha256']
            im=Image.open(p).convert('RGB')
            size=(720,round(im.size[1]*720/im.size[0]/40)*40)  # 640x1387 -> 720x1560, 640x1138 -> 720x1280
            assert size in ((720,1560),(720,1280)),size
            if im.size!=size: im=im.resize(size,Image.Resampling.BILINEAR)
            write_raw_rgb(im,work/(p.stem+'.raw'))
        classes=work/'classes'; classes.mkdir()
        files=[str(p) for p in work.rglob('*.java')]
        files+=[str(SRC/(n+'.java')) for n in ('ErrorPlate','HeroScreen','DigitOcr','CnnOps','HeroIdCnn','SceneUiCnn','RuTextOcrCnn','EquipmentObservationStore','VerifiedEquipmentCache','EquipmentTable','HeroInspectorEngine','ProfileDb')]
        files+=[str(ROOT/'scripts/tests/Live63RosterTest.java')]
        subprocess.run(['javac','-encoding','UTF-8','-source','8','-target','8','-nowarn','-cp',str(JAR),'-d',str(classes),*files],check=True)
        subprocess.run(['java','-cp',f'{classes}:{JAR}','ru.doublejoy.asylumhelper.Live63RosterTest',str(ROOT/'asylum_helper_apk/assets'),str(work)],check=True)

if __name__=='__main__': main()
