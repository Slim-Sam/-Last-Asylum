#!/usr/bin/env python3
"""JVM replay of actual engine/model with synthetic scene/grid inputs, not a device test."""
import ast
from pathlib import Path
import subprocess
import tempfile
import sys
from PIL import Image
from test_cnn_vision_and_route import write_raw_rgb

ROOT=Path(__file__).resolve().parents[1]
SRC=ROOT/'asylum_helper_apk/src/ru/doublejoy/asylumhelper'
JAR=Path(sys.argv[1] if len(sys.argv)>1 else '/tmp/helper-env/json.jar')
wanted={'android/graphics/Bitmap.java','android/content/res/AssetManager.java','android/content/Context.java','android/util/AtomicFile.java'}
stubs={}
for n in ast.walk(ast.parse((ROOT/'scripts/test_cnn_vision_and_route.py').read_text())):
    if isinstance(n,ast.Call) and isinstance(n.func,ast.Attribute) and n.func.attr=='write_text' and n.args:
        dest=n.func.value
        if isinstance(dest,ast.BinOp) and isinstance(dest.right,ast.Constant) and dest.right.value in wanted:
            stubs[dest.right.value]=ast.literal_eval(n.args[0])
assert set(stubs)==wanted
with tempfile.TemporaryDirectory(prefix='roster-landing-test-') as temp:
    work=Path(temp)
    for name,text in stubs.items():
        p=work/name;p.parent.mkdir(parents=True,exist_ok=True);p.write_text(text)
    write_raw_rgb(Image.open(ROOT/'scripts/fixtures/return_to_world/world.png'),work/'world.raw')
    source=Image.open(ROOT/'scripts/fixtures/hero_card_fields/roster_top.jpg').convert('RGB')
    shifted=source.copy()
    # Synthetic one-row translation with neutral filler. Not a live observation.
    shifted.paste(source.crop((0,290,360,690)),(0,145))
    shifted.paste((197,205,215),(0,545,360,690))
    for name,im in [('fixture_top',source),('fixture_mid',shifted)]:
        write_raw_rgb(im.resize((720,1560),Image.Resampling.BILINEAR),work/(name+'.raw'))
    observed=ROOT/'.cache/roster56/407a_raw_000001_outcome_after.jpg'
    if observed.is_file():write_raw_rgb(Image.open(observed),work/'observed.raw')
    top=ROOT/'.cache/roster56/407a_raw_000001_before.jpg'
    if top.is_file():write_raw_rgb(Image.open(top),work/'top.raw')
    classes=work/'classes';classes.mkdir()
    files=[str(p) for p in work.rglob('*.java')]
    files += [str(SRC/(n+'.java')) for n in ('ErrorPlate','HeroScreen','DigitOcr','CnnOps','HeroIdCnn','SceneUiCnn','RuTextOcrCnn','EquipmentObservationStore','VerifiedEquipmentCache','EquipmentTable','HeroInspectorEngine','ProfileDb')]
    files += [str(ROOT/'scripts/tests/RosterAndLandingSafetyTest.java')]
    subprocess.run(['javac','-encoding','UTF-8','-source','8','-target','8','-cp',str(JAR),'-d',str(classes),*files],check=True)
    subprocess.run(['java','-cp',f'{classes}:{JAR}','ru.doublejoy.asylumhelper.RosterAndLandingSafetyTest',str(ROOT/'asylum_helper_apk/assets'),str(work)],check=True)
