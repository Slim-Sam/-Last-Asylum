#!/usr/bin/env python3
"""Replay compressed SR report and a synthetic selected response, not native RGB."""
import ast, hashlib, subprocess, sys, tempfile
from pathlib import Path
from PIL import Image, ImageDraw
from test_cnn_vision_and_route import write_raw_rgb
ROOT=Path(__file__).resolve().parents[1]; SRC=ROOT/'asylum_helper_apk/src/ru/doublejoy/asylumhelper'
JAR=Path(sys.argv[1] if len(sys.argv)>1 else '/tmp/helper-env/json.jar')
FIX=ROOT/'scripts/fixtures/duran_sr/start.jpg'
wanted={'android/graphics/Bitmap.java','android/content/res/AssetManager.java','android/content/Context.java','android/util/AtomicFile.java'}; stubs={}
for n in ast.walk(ast.parse((ROOT/'scripts/test_cnn_vision_and_route.py').read_text())):
    if isinstance(n,ast.Call) and isinstance(n.func,ast.Attribute) and n.func.attr=='write_text' and n.args:
        d=n.func.value
        if isinstance(d,ast.BinOp) and isinstance(d.right,ast.Constant) and d.right.value in wanted:stubs[d.right.value]=ast.literal_eval(n.args[0])
assert set(stubs)==wanted
with tempfile.TemporaryDirectory(prefix='duran-sr-') as tmp:
    work=Path(tmp)
    for name,text in stubs.items():
        p=work/name;p.parent.mkdir(parents=True,exist_ok=True);p.write_text(text)
    image=Image.open(FIX).convert('RGB').resize((720,1560),Image.Resampling.BILINEAR)
    write_raw_rgb(image,work/'start.raw')
    # Second real 1.0.56 stop (report 158c6b20 step 273, 10.12): same screen, other JPEG.
    write_raw_rgb(Image.open(FIX.parent/'start_158c6b20_273.jpg').convert('RGB').resize((720,1560),Image.Resampling.BILINEAR),work/'start2.raw')
    # Simulate the selection corners only; no claim about the game's response.
    chosen=image.copy()
    # Skill box corners in this aspect ratio: rows differ by 164 px.
    for x,y in [(30,262),(138,262),(30,370),(138,370)]:
        box=(x-14,y-14,x+14,y+14)
        selected=image.crop(box); normal=image.crop((x-14,y-14+164,x+14,y+14+164))
        chosen.paste(normal,(x-14,y-14));chosen.paste(selected,(x-14,y-14+164))
    write_raw_rgb(chosen,work/'chosen.raw')
    blank=chosen.copy();ImageDraw.Draw(blank).rectangle((30,860,690,940),fill=(0,0,0));write_raw_rgb(blank,work/'blank.raw')
    classes=work/'classes';classes.mkdir()
    files=[str(p) for p in work.rglob('*.java')]+[str(SRC/(n+'.java')) for n in ('ErrorPlate','HeroScreen','DigitOcr','CnnOps','HeroIdCnn','SceneUiCnn','RuTextOcrCnn','EquipmentObservationStore','VerifiedEquipmentCache','EquipmentTable','HeroInspectorEngine','ProfileDb')]+[str(ROOT/'scripts/tests/DuranSrSkillFallbackTest.java')]
    subprocess.run(['javac','-encoding','UTF-8','-source','8','-target','8','-cp',str(JAR),'-d',str(classes),*files],check=True)
    subprocess.run(['java','-cp',f'{classes}:{JAR}','ru.doublejoy.asylumhelper.DuranSrSkillFallbackTest',str(ROOT/'asylum_helper_apk/assets'),str(work)],check=True)
