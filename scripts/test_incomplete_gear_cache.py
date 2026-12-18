#!/usr/bin/env python3
"""Real engine/cache on a recorded, resized JPEG with injected scene/cache, not device."""
import ast,hashlib,io,json,sys,tempfile,subprocess,zipfile
from pathlib import Path
from PIL import Image
from test_cnn_vision_and_route import write_raw_rgb
ROOT=Path(__file__).resolve().parents[1];SRC=ROOT/'asylum_helper_apk/src/ru/doublejoy/asylumhelper'
JAR=Path(sys.argv[1] if len(sys.argv)>1 else '/tmp/helper-env/json.jar')
wanted={'android/graphics/Bitmap.java','android/content/res/AssetManager.java','android/content/Context.java','android/util/AtomicFile.java'};stubs={}
for n in ast.walk(ast.parse((ROOT/'scripts/test_cnn_vision_and_route.py').read_text())):
 if isinstance(n,ast.Call) and isinstance(n.func,ast.Attribute) and n.func.attr=='write_text' and n.args:
  d=n.func.value
  if isinstance(d,ast.BinOp) and isinstance(d.right,ast.Constant) and d.right.value in wanted:stubs[d.right.value]=ast.literal_eval(n.args[0])
assert set(stubs)==wanted
with tempfile.TemporaryDirectory(prefix='incomplete-gear-cache-') as tmp:
 p=Path(tmp)
 for name,text in stubs.items():
  f=p/name;f.parent.mkdir(parents=True,exist_ok=True);f.write_text(text)
 # Native 1080x2340 Harper card (Индекс_96 #25: four Lv.44 badges, read by eye) at the device
 # capture width 720. The former mini-JPEG fixture only had CNN-guessed badges (card_03 Lv.60 read as 40).
 e=next(x for x in json.loads((ROOT/'helper_data/scans/Индекс_96_снимков.json').read_text(encoding='utf-8')) if x['n']==25)
 with zipfile.ZipFile(ROOT/e['archive']) as z:data=z.read(e['file'])
 assert hashlib.sha256(data).hexdigest()==e['sha']
 im=Image.open(io.BytesIO(data)).convert('RGB')
 im=im.resize((720,round(im.height*720/im.width)),Image.Resampling.BILINEAR);write_raw_rgb(im,p/'card.raw')
 files=[str(f) for f in p.rglob('*.java')]+[str(SRC/(n+'.java')) for n in ('ErrorPlate','HeroScreen','DigitOcr','CnnOps','HeroIdCnn','SceneUiCnn','RuTextOcrCnn','EquipmentObservationStore','VerifiedEquipmentCache','EquipmentTable','HeroInspectorEngine','ProfileDb')]+[str(ROOT/'scripts/tests/IncompleteGearCacheTest.java')]
 subprocess.run(['javac','-encoding','UTF-8','-source','8','-target','8','-cp',str(JAR),'-d',str(p/'classes'),*files],check=True)
 subprocess.run(['java','-cp',f'{p/"classes"}:{JAR}','ru.doublejoy.asylumhelper.IncompleteGearCacheTest',str(ROOT/'asylum_helper_apk/assets'),str(p),*sys.argv[2:]],check=True)
