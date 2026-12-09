#!/usr/bin/env python3
"""Recorded native audits + report JPEGs; synthetic response is NOT native RGB/device."""
import ast, hashlib, json, subprocess, sys, tempfile
from pathlib import Path
from PIL import Image, ImageDraw
from test_cnn_vision_and_route import write_raw_rgb
ROOT=Path(__file__).resolve().parents[1]; SRC=ROOT/'asylum_helper_apk/src/ru/doublejoy/asylumhelper'
JAR=Path(sys.argv[1] if len(sys.argv)>1 else '/tmp/helper-env/json.jar')
FIX=ROOT/'scripts/fixtures/khastar55'
EXPECTED={'11a9.jpg':'3afe8258ab4e74db78c6b4bc6484982a05d10ea792777517fe18640b3a5e23d9', '7c81.jpg':'e0222805e3523f5cae2ce483918d8443dc8b6436cefecf3e4cc163e5ed6651d6', '11a9_native_audit.json':'3ffd7bcf2e5427f5301c269ee1a20ef0ea5580a871aff9c4edbaebd32f1b8e53','7c81_native_audit.json':'79a9e685b76242bef4d852249ab967021f5805f7b7f24483694431a5be2b0f4e'}
wanted={'android/graphics/Bitmap.java','android/content/res/AssetManager.java','android/content/Context.java','android/util/AtomicFile.java'};stubs={}
for n in ast.walk(ast.parse((ROOT/'scripts/test_cnn_vision_and_route.py').read_text())):
    if isinstance(n,ast.Call) and isinstance(n.func,ast.Attribute) and n.func.attr=='write_text' and n.args:
        d=n.func.value
        if isinstance(d,ast.BinOp) and isinstance(d.right,ast.Constant) and d.right.value in wanted:stubs[d.right.value]=ast.literal_eval(n.args[0])
assert set(stubs)==wanted
with tempfile.TemporaryDirectory(prefix='khastar55-') as tmp:
    work=Path(tmp)
    for name,text in stubs.items():
        p=work/name;p.parent.mkdir(parents=True,exist_ok=True);p.write_text(text)
    for name,digest in EXPECTED.items():
        data=(FIX/name).read_bytes();assert hashlib.sha256(data).hexdigest()==digest
        if name.endswith('.json'):(work/name).write_bytes(data)
    for name in ['11a9','7c81']:
        image=Image.open(FIX/(name+'.jpg')).convert('RGB').resize((720,1280),Image.Resampling.BILINEAR)
        write_raw_rgb(image,work/(name+'_start.raw'))
        # Synthetic response: copy four yellow corners from selected top-left
        # to top-right, and replace the old selected corners with ordinary ones
        # from the bottom-left. No claim this is the real result of a tap.
        chosen=image.copy()
        for x,y in [(30,148),(138,148),(30,260),(138,260)]:
            box=(x-14,y-14,x+14,y+14)
            selected=image.crop(box);normal=image.crop((x-14,y-14+164,x+14,y+14+164))
            chosen.paste(normal,(x-14,y-14));chosen.paste(selected,(x-14+550,y-14))
        write_raw_rgb(chosen,work/(name+'_chosen.raw'))
        write_raw_rgb(chosen.resize((360,640),Image.Resampling.BILINEAR),work/(name+'_chosen_360.raw'))
        blank=chosen.copy();ImageDraw.Draw(blank).rectangle((30,730,690,790),fill=(0,0,0));write_raw_rgb(blank,work/(name+'_blank.raw'))
    classes=work/'classes';classes.mkdir()
    files=[str(p) for p in work.rglob('*.java')]+[str(SRC/(n+'.java')) for n in ('ErrorPlate','HeroScreen','DigitOcr','CnnOps','HeroIdCnn','SceneUiCnn','RuTextOcrCnn','EquipmentObservationStore','VerifiedEquipmentCache','EquipmentTable','HeroInspectorEngine','ProfileDb')]+[str(ROOT/'scripts/tests/Khastar55SkillFallbackTest.java')]
    subprocess.run(['javac','-encoding','UTF-8','-source','8','-target','8','-cp',str(JAR),'-d',str(classes),*files],check=True)
    subprocess.run(['java','-cp',f'{classes}:{JAR}','ru.doublejoy.asylumhelper.Khastar55SkillFallbackTest',str(ROOT/'asylum_helper_apk/assets'),str(work)],check=True)
