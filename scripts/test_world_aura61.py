#!/usr/bin/env python3
"""Finding 33: real 13.12 WORLD frames (1.0.61 reports) where a castle aura shows through the translucent
chat strip. Actual models + dispatcher on recorded JPEGs; no device/game or APK build."""
import ast, hashlib, json, subprocess, sys, tempfile
from pathlib import Path
from PIL import Image, ImageDraw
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
    with tempfile.TemporaryDirectory(prefix='world-aura61-') as temp:
        work=Path(temp)
        for name,text in stubs.items():
            p=work/name; p.parent.mkdir(parents=True,exist_ok=True); p.write_text(text)
        manifest=json.loads((ROOT/'scripts/fixtures/world_aura61/manifest.json').read_text())
        for row in manifest['samples']:
            p=ROOT/row['image']; assert hashlib.sha256(p.read_bytes()).hexdigest()==row['sha256']
            im=Image.open(p).convert('RGB')
            for width in (640,720,1080):
                write_raw_rgb(im.resize((width,round(im.height*width/im.width)),Image.Resampling.BILINEAR),work/f'{p.stem}_{width}.raw')
            if p.stem=='world_aura_a':
                # Synthetic negatives (labelled as such): a modal-dimmed copy and a copy whose bottom-right
                # destination button is painted over with the surrounding map colour.
                w,h=im.size
                write_raw_rgb(im.point(lambda v:v*2//5),work/'synthetic_dimmed.raw')
                hidden=im.copy(); ImageDraw.Draw(hidden).rectangle((int(.78*w),int(h-.26*w),w,h),fill=(196,204,214))
                write_raw_rgb(hidden,work/'synthetic_no_destination.raw')
        for n in ('world_clean_1211','city_clean_1208'):
            write_raw_rgb(Image.open(ROOT/f'scripts/fixtures/live59_banner/{n}.jpg').convert('RGB'),work/f'{n}.raw')
        write_raw_rgb(Image.open(ROOT/'scripts/fixtures/return_to_world/roster.png').convert('RGB'),work/'roster.raw')
        classes=work/'classes'; classes.mkdir()
        files=[str(p) for p in work.rglob('*.java')]
        files+=[str(SRC/(n+'.java')) for n in ('ErrorPlate','HeroScreen','DigitOcr','CnnOps','HeroIdCnn','SceneUiCnn','RuTextOcrCnn','EquipmentObservationStore','VerifiedEquipmentCache','EquipmentTable','HeroInspectorEngine','ProfileDb')]
        files+=[str(ROOT/'scripts/tests/WorldAura61Test.java')]
        subprocess.run(['javac','-encoding','UTF-8','-source','8','-target','8','-nowarn','-cp',str(JAR),'-d',str(classes),*files],check=True)
        subprocess.run(['java','-cp',f'{classes}:{JAR}','ru.doublejoy.asylumhelper.WorldAura61Test',str(ROOT/'asylum_helper_apk/assets'),str(work)],check=True)

if __name__=='__main__': main()
