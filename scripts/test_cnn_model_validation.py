#!/usr/bin/env python3
"""Exercise actual CNN loaders with Android JVM stubs, not an APK/device test."""
import ast, shutil, subprocess, sys, tempfile
from pathlib import Path
ROOT=Path(__file__).resolve().parents[1]
SRC=ROOT/'asylum_helper_apk/src/ru/doublejoy/asylumhelper'
jar=Path(sys.argv[1] if len(sys.argv)>1 else '/tmp/helper-env/json.jar')
if not jar.is_file(): raise SystemExit('org.json JAR required')
wanted={'android/graphics/Bitmap.java','android/content/res/AssetManager.java','android/content/Context.java'}
stubs={}
for n in ast.walk(ast.parse((ROOT/'scripts/test_cnn_vision_and_route.py').read_text())):
 if isinstance(n,ast.Call) and isinstance(n.func,ast.Attribute) and n.func.attr=='write_text' and n.args:
  d=n.func.value
  if isinstance(d,ast.BinOp) and isinstance(d.right,ast.Constant) and d.right.value in wanted: stubs[d.right.value]=ast.literal_eval(n.args[0])
assert set(stubs)==wanted
with tempfile.TemporaryDirectory(prefix='model-validation-') as tmp:
 work=Path(tmp)
 for name,text in stubs.items():
  p=work/name;p.parent.mkdir(parents=True,exist_ok=True);p.write_text(text)
 files=[str(p) for p in work.rglob('*.java')]
 files += [str(SRC/(name+'.java')) for name in ('CnnOps','HeroIdCnn','SceneUiCnn','RuTextOcrCnn','DigitOcr','HeroScreen','ErrorPlate')]
 files.append(str(ROOT/'scripts/tests/CnnModelValidationTest.java'))
 subprocess.run([shutil.which('javac'),'-encoding','UTF-8','-source','8','-target','8','-cp',str(jar),'-d',str(work/'classes'),*files],check=True)
 subprocess.run([shutil.which('java'),'-cp',f'{work/"classes"}:{jar}','ru.doublejoy.asylumhelper.CnnModelValidationTest',str(ROOT/'asylum_helper_apk/assets'),str(work/'assets')],check=True)
