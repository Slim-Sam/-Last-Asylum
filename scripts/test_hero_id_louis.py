#!/usr/bin/env python3
"""Finding 38: HeroIdCnn called Луи's owned roster tile «Анни» (13.12). Only the dense head was re-trained
(scripts/vision_detector/finetune_hero_id_louis*.py); the conv layers must be byte-identical to the previous model.
Real report frames (restored to 720 wide), actual model in Java; no device/game or APK build."""
import ast, hashlib, json, subprocess, sys, tempfile
from pathlib import Path
from PIL import Image
from test_cnn_vision_and_route import write_raw_rgb

ROOT=Path(__file__).resolve().parents[1]
SRC=ROOT/'asylum_helper_apk/src/ru/doublejoy/asylumhelper'
JAR=Path(sys.argv[1] if len(sys.argv)>1 else '/tmp/helper-env/json.jar')

CONV_SHA256='1ecc59cc2eeae980bb4116368365e0a263e382d9f2172b8dec708bb3a403b0a6'  # conv tensors of 0e3904a7… (before finding 38)

def check_conv_unchanged():
    import struct
    raw=(ROOT/'asylum_helper_apk/assets/hero_id_cnn.bin').read_bytes()
    assert raw[:8]==b'LAHERO01'
    n=struct.unpack_from('<I',raw,12)[0]; counts=struct.unpack_from('<%dI'%n,raw,16); off=16+4*n
    assert n==12 and list(counts)==[648,24,8640,40,23040,64,55296,96,27648,96,3264,34],counts
    assert hashlib.sha256(raw[off:off+sum(counts[:8])*2]).hexdigest()==CONV_SHA256,'conv layers changed'
    print('OK  conv layers byte-identical to the previous model; only the dense head differs')

def main():
    check_conv_unchanged()
    wanted={'android/graphics/Bitmap.java','android/content/res/AssetManager.java','android/content/Context.java','android/util/AtomicFile.java'}
    stubs={}
    for n in ast.walk(ast.parse((ROOT/'scripts/test_cnn_vision_and_route.py').read_text())):
        if isinstance(n,ast.Call) and isinstance(n.func,ast.Attribute) and n.func.attr=='write_text' and n.args:
            dest=n.func.value
            if isinstance(dest,ast.BinOp) and isinstance(dest.right,ast.Constant) and dest.right.value in wanted:
                stubs[dest.right.value]=ast.literal_eval(n.args[0])
    assert set(stubs)==wanted
    with tempfile.TemporaryDirectory(prefix='hero-id-louis-') as temp:
        work=Path(temp)
        for name,text in stubs.items():
            p=work/name; p.parent.mkdir(parents=True,exist_ok=True); p.write_text(text)
        manifest=json.loads((ROOT/'scripts/fixtures/hero_id_louis/manifest.json').read_text())
        for row in manifest['samples']:
            p=ROOT/row['image']; assert hashlib.sha256(p.read_bytes()).hexdigest()==row['sha256']
            im=Image.open(p).convert('RGB')
            size=(720,round(im.size[1]*720/im.size[0]/40)*40)  # 640x1387 -> 720x1560, 640x1138 -> 720x1280
            assert size in ((720,1560),(720,1280)),size
            if im.size!=size: im=im.resize(size,Image.Resampling.BILINEAR)
            write_raw_rgb(im,work/(p.stem+'.raw'))
        classes=work/'classes'; classes.mkdir()
        files=[str(p) for p in work.rglob('*.java')]
        files+=[str(SRC/(n+'.java')) for n in ('ErrorPlate','HeroScreen','DigitOcr','CnnOps','HeroIdCnn','SceneUiCnn','RuTextOcrCnn','EquipmentObservationStore','VerifiedEquipmentCache','EquipmentTable','HeroInspectorEngine','ProfileDb')]
        files+=[str(ROOT/'scripts/tests/HeroIdLouisTest.java')]
        subprocess.run(['javac','-encoding','UTF-8','-source','8','-target','8','-nowarn','-cp',str(JAR),'-d',str(classes),*files],check=True)
        subprocess.run(['java','-cp',f'{classes}:{JAR}','ru.doublejoy.asylumhelper.HeroIdLouisTest',str(ROOT/'asylum_helper_apk/assets'),str(work)],check=True)

if __name__=='__main__': main()
