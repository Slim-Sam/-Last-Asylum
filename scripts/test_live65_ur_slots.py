#!/usr/bin/env python3
"""Player request after finding 43: every UR hero will eventually get the «Пробуждение» tab and the exclusive
weapon slot, so both are searched on every UR hero and their absence is recorded explicitly. Real report JPEGs:
a notification covering Даскал's weapon slot, a clean Даскал card, Зоя without weapon (3 tabs), a 720x1560
card whose tab bar is unreadable, Шэдоу's 4-tab card. Actual models + dispatcher; no device/game, no APK build."""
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
    with tempfile.TemporaryDirectory(prefix='live65-ur-slots-') as temp:
        work=Path(temp)
        for name,text in stubs.items():
            p=work/name; p.parent.mkdir(parents=True,exist_ok=True); p.write_text(text)
        manifest=json.loads((ROOT/'scripts/fixtures/live65_ur_slots/manifest.json').read_text())
        assert len(manifest['samples'])==4
        for row in manifest['samples']:
            p=ROOT/row['image']; assert hashlib.sha256(p.read_bytes()).hexdigest()==row['sha256'],p
            im=Image.open(p).convert('RGB'); assert list(im.size)==row['size'],im.size
            write_raw_rgb(im.resize((720,round(im.height*720/im.width)),Image.Resampling.BILINEAR),work/(p.stem+'.raw'))
        shadow=json.loads((ROOT/'scripts/fixtures/live64_awaken/manifest.json').read_text())
        row=[r for r in shadow['samples'] if r['image'].endswith('sh_stats_s3_030.jpg')][0]
        p=ROOT/row['image']; assert hashlib.sha256(p.read_bytes()).hexdigest()==row['sha256'],p
        write_raw_rgb(Image.open(p).convert('RGB').resize((720,1280),Image.Resampling.BILINEAR),work/(p.stem+'.raw'))
        classes=work/'classes'; classes.mkdir()
        files=[str(p) for p in work.rglob('*.java')]
        files+=[str(SRC/(n+'.java')) for n in ('ErrorPlate','HeroScreen','DigitOcr','CnnOps','HeroIdCnn','SceneUiCnn','RuTextOcrCnn','EquipmentObservationStore','VerifiedEquipmentCache','EquipmentTable','HeroInspectorEngine','ProfileDb')]
        files+=[str(ROOT/'scripts/tests/Live65UrSlotsTest.java')]
        subprocess.run(['javac','-encoding','UTF-8','-source','8','-target','8','-nowarn','-cp',str(JAR),'-d',str(classes),*files],check=True)
        subprocess.run(['java','-Dfile.encoding=UTF-8','-cp',f'{classes}:{JAR}','ru.doublejoy.asylumhelper.Live65UrSlotsTest',str(ROOT/'asylum_helper_apk/assets'),str(work)],check=True)

if __name__=='__main__': main()
