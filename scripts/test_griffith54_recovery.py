#!/usr/bin/env python3
"""Replay recorded report JPEGs with the real Java models/dispatcher; no APK/device."""
import ast,hashlib,json,subprocess,tempfile,sys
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
            if isinstance(dest,ast.BinOp) and isinstance(dest.right,ast.Constant) and dest.right.value in wanted:stubs[dest.right.value]=ast.literal_eval(n.args[0])
    assert set(stubs)==wanted
    with tempfile.TemporaryDirectory(prefix='griffith54-') as d:
        work=Path(d)
        for name,text in stubs.items():
            p=work/name;p.parent.mkdir(parents=True,exist_ok=True);p.write_text(text)
        fixture=ROOT/'scripts/fixtures/griffith54'
        for row in json.loads((fixture/'manifest.json').read_text()):
            p=fixture/row['file'];assert hashlib.sha256(p.read_bytes()).hexdigest()==row['sha256']
            write_raw_rgb(Image.open(p).convert('RGB'),work/(p.stem+'.raw'))
        for name in ['error_1019','marlena_awaken_banner','lucius_skill_a']:
            p=ROOT/'scripts/fixtures/live52_tabs'/f'{name}.jpg'
            write_raw_rgb(Image.open(p).convert('RGB'),work/(p.stem+'.raw'))
        old=ROOT/'scripts/fixtures/model_input/griffith_skill_stop_360.jpg'
        write_raw_rgb(Image.open(old).convert('RGB'),work/'griffith_skill_stop_360.raw')
        classes=work/'classes';classes.mkdir()
        files=[str(p) for p in work.rglob('*.java')]
        files += [str(SRC/(n+'.java')) for n in ('ErrorPlate','HeroScreen','DigitOcr','CnnOps','HeroIdCnn','SceneUiCnn','RuTextOcrCnn','EquipmentObservationStore','VerifiedEquipmentCache','EquipmentTable','HeroInspectorEngine','ProfileDb')]
        files += [str(ROOT/'scripts/tests'/n) for n in ('Griffith54RecoveryTest.java','SceneInputSizeTest.java','GriffithSceneFailureTest.java','AutoSceneResolutionTest.java')]
        subprocess.run(['javac','-encoding','UTF-8','-source','8','-target','8','-cp',str(JAR),'-d',str(classes),*files],check=True)
        for test in ('Griffith54RecoveryTest','GriffithSceneFailureTest'):
            subprocess.run(['java','-cp',f'{classes}:{JAR}','ru.doublejoy.asylumhelper.'+test,str(ROOT/'asylum_helper_apk/assets'),str(work)],check=True)
if __name__=='__main__':main()
