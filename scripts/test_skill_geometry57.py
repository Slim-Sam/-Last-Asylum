#!/usr/bin/env python3
"""11.12 Гренвальд stop: device badge geometry + real report frames (JPEG, not native RGB)."""
import ast, subprocess, sys, tempfile
from pathlib import Path
from PIL import Image
from test_cnn_vision_and_route import write_raw_rgb
ROOT=Path(__file__).resolve().parents[1]; SRC=ROOT/'asylum_helper_apk/src/ru/doublejoy/asylumhelper'
JAR=Path(sys.argv[1] if len(sys.argv)>1 else '/tmp/helper-env/json.jar')
FIX=ROOT/'scripts/fixtures/skill_geometry57'
wanted={'android/graphics/Bitmap.java','android/content/res/AssetManager.java','android/content/Context.java','android/util/AtomicFile.java'}; stubs={}
for n in ast.walk(ast.parse((ROOT/'scripts/test_cnn_vision_and_route.py').read_text())):
    if isinstance(n,ast.Call) and isinstance(n.func,ast.Attribute) and n.func.attr=='write_text' and n.args:
        d=n.func.value
        if isinstance(d,ast.BinOp) and isinstance(d.right,ast.Constant) and d.right.value in wanted:stubs[d.right.value]=ast.literal_eval(n.args[0])
assert set(stubs)==wanted
with tempfile.TemporaryDirectory(prefix='skill-geometry57-') as tmp:
    work=Path(tmp)
    for name,text in stubs.items():
        p=work/name;p.parent.mkdir(parents=True,exist_ok=True);p.write_text(text)
    # Device captured 720x1280; the report JPEG is 640x1138.
    for src,dst in (('grenwald_437.jpg','gren.raw'),('lucius_288.jpg','lucius.raw')):
        write_raw_rgb(Image.open(FIX/src).convert('RGB').resize((720,1280),Image.Resampling.BILINEAR),work/dst)
    classes=work/'classes';classes.mkdir()
    files=[str(p) for p in work.rglob('*.java')]+[str(SRC/(n+'.java')) for n in ('ErrorPlate','HeroScreen','DigitOcr','CnnOps','HeroIdCnn','SceneUiCnn','RuTextOcrCnn','EquipmentObservationStore','VerifiedEquipmentCache','EquipmentTable','HeroInspectorEngine','ProfileDb')]+[str(ROOT/'scripts/tests/SkillGeometry57Test.java')]
    subprocess.run(['javac','-nowarn','-encoding','UTF-8','-source','8','-target','8','-cp',str(JAR),'-d',str(classes),*files],check=True)
    subprocess.run(['java','-cp',f'{classes}:{JAR}','ru.doublejoy.asylumhelper.SkillGeometry57Test',str(ROOT/'asylum_helper_apk/assets'),str(work),str(FIX/'device_badges.json'),str(FIX/'grenwald_native_audit.json')],check=True)
