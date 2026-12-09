#!/usr/bin/env python3
"""Live52 report JPEGs and saved native audit: actual models/shared dispatcher.
JPEG resizes are synthetic; native audit replay is not a recovered RGB frame.
"""
import ast
from pathlib import Path
import subprocess
import tempfile
import sys
from PIL import Image
from test_cnn_vision_and_route import write_raw_rgb

ROOT=Path(__file__).resolve().parents[1]
SRC=ROOT/'asylum_helper_apk/src/ru/doublejoy/asylumhelper'
JAR=Path(sys.argv[1]if len(sys.argv)>1 else '/tmp/helper-env/json.jar')
wanted={'android/graphics/Bitmap.java','android/content/res/AssetManager.java','android/content/Context.java','android/util/AtomicFile.java'}
stubs={}
for n in ast.walk(ast.parse((ROOT/'scripts/test_cnn_vision_and_route.py').read_text())):
    if isinstance(n,ast.Call)and isinstance(n.func,ast.Attribute)and n.func.attr=='write_text'and n.args:
        dest=n.func.value
        if isinstance(dest,ast.BinOp)and isinstance(dest.right,ast.Constant)and dest.right.value in wanted:
            stubs[dest.right.value]=ast.literal_eval(n.args[0])
assert set(stubs)==wanted
with tempfile.TemporaryDirectory(prefix='live52-tabs-')as temp:
    work=Path(temp)
    for name,text in stubs.items():
        p=work/name;p.parent.mkdir(parents=True,exist_ok=True);p.write_text(text)
    for f in (ROOT/'scripts/fixtures/live52_tabs').glob('*.jpg'):
        im=Image.open(f).convert('RGB')
        write_raw_rgb(im,work/(f.stem+'.raw'))
        im=im.resize((720,round(720*im.height/im.width)),Image.Resampling.BILINEAR)
        write_raw_rgb(im,work/(f.stem+'_720.raw'))
    write_raw_rgb(Image.open(ROOT/'scripts/fixtures/hero_skills/awaken_marlena.png').convert('RGB'),work/'marlena_awaken_clean.raw')
    (work/'lucius_native_audit.json').write_bytes((ROOT/'scripts/fixtures/live52_tabs/lucius_native_audit.json').read_bytes())
    classes=work/'classes';classes.mkdir()
    files=[str(p)for p in work.rglob('*.java')]
    files += [str(SRC/(n+'.java'))for n in ('ErrorPlate','HeroScreen','DigitOcr','CnnOps','HeroIdCnn','SceneUiCnn','RuTextOcrCnn','EquipmentObservationStore','VerifiedEquipmentCache','EquipmentTable','HeroInspectorEngine','ProfileDb')]
    files += [str(ROOT/'scripts/tests/Live52TabRecoveryTest.java')]
    subprocess.run(['javac','-encoding','UTF-8','-source','8','-target','8','-cp',str(JAR),'-d',str(classes),*files],check=True)
    subprocess.run(['java','-cp',f'{classes}:{JAR}','ru.doublejoy.asylumhelper.Live52TabRecoveryTest',str(ROOT/'asylum_helper_apk/assets'),str(work)],check=True)
