#!/usr/bin/env python3
"""Finding 39: real 13.12 1.0.62 report frames. Кафа's owned card on a 16:9 phone (720x1280) was read as a
locked hero (p .73-.79), three walks stopped there; a late repeated roster tap opened Марлена's sword dialog
(a82895dc); Гренвальд's chart was read in 2 swipes and his health popup was judged on the first frame.
Only scene_ui_cnn tensors 8-9 and the head columns 4-5 (STATS/LOCKED) were re-trained
(scripts/vision_detector/finetune_scene_kafa*.py). Actual models + dispatcher on recorded JPEGs; no device/game, no APK build."""
import ast, hashlib, json, subprocess, sys, tempfile
from pathlib import Path
import numpy as np
from PIL import Image
from test_cnn_vision_and_route import write_raw_rgb

ROOT=Path(__file__).resolve().parents[1]
SRC=ROOT/'asylum_helper_apk/src/ru/doublejoy/asylumhelper'
JAR=Path(sys.argv[1] if len(sys.argv)>1 else '/tmp/helper-env/json.jar')
PREVIOUS='e711057'   # last commit with the previous scene model (2ea02dfa…250cf, system-overlay repair)

def check_lineage():
    sys.path.insert(0,str(ROOT/'scripts/vision_detector'))
    from cnn_ops import unpack_fp16_model
    # The finding-39 model as published (f7d5572); the live asset later re-fitted only the residual system/helper head
    # 14-15 on top of it (report 1.0.70, «Стеллар», scripts/test_live70_stellar.py checks that lineage).
    raw=subprocess.check_output(['git','show','f7d5572:asylum_helper_apk/assets/scene_ui_cnn.bin'],cwd=ROOT)
    live=unpack_fp16_model((ROOT/'asylum_helper_apk/assets/scene_ui_cnn.bin').read_bytes(),b'LASCEN01')
    old=subprocess.check_output(['git','show',PREVIOUS+':asylum_helper_apk/assets/scene_ui_cnn.bin'],cwd=ROOT)
    assert hashlib.sha256(old).hexdigest()=='2ea02dfa542a6bcba6fe37a4299aec6b44a73e2f97a55ab5cec3ebe8116250cf'
    report=json.loads((ROOT/'scripts/vision_detector/research/scene_ui_cnn_kafa_report.json').read_text())
    sha=hashlib.sha256(raw).hexdigest(); assert sha==report['sha256'],'model differs from the gated report'
    t=unpack_fp16_model(raw,b'LASCEN01'); o=unpack_fp16_model(old,b'LASCEN01')
    assert len(t)==len(o)==len(live)==16
    for i in range(14): np.testing.assert_array_equal(live[i],t[i])  # dense/head of finding 39 still live
    for i in range(16):
        if i not in (8,9,10,11): np.testing.assert_array_equal(t[i],o[i])
    keep=[k for k in range(19) if k not in (4,5)]
    np.testing.assert_array_equal(t[10].reshape(80,19)[:,keep],o[10].reshape(80,19)[:,keep])
    np.testing.assert_array_equal(t[11][keep],o[11][keep])
    assert all(np.isfinite(x).all() for x in t)
    assert report['locked_boundary_frames_before']==report['locked_boundary_frames_after']==58
    assert not report['locked_boundary_lost'] and not report['locked_boundary_new']
    assert not report['confident_scene_changes'] and not report['unreviewed_crossings']
    assert report['kafa'][1]['set']=='holdout' and report['kafa'][1]['stats_after_min']>=.90
    assert report['scan_frames']>=6589 and report['locked_boundary_frames_before']==58  # 16 report + 42 scan locked cards
    print('OK  scene model: finding 39 changed only dense 256->80 and head columns STATS/LOCKED vs',PREVIOUS,'; still live under the 1.0.70 system head')

def main():
    check_lineage()
    wanted={'android/graphics/Bitmap.java','android/content/res/AssetManager.java','android/content/Context.java','android/util/AtomicFile.java'}
    stubs={}
    for n in ast.walk(ast.parse((ROOT/'scripts/test_cnn_vision_and_route.py').read_text())):
        if isinstance(n,ast.Call) and isinstance(n.func,ast.Attribute) and n.func.attr=='write_text' and n.args:
            dest=n.func.value
            if isinstance(dest,ast.BinOp) and isinstance(dest.right,ast.Constant) and dest.right.value in wanted:
                stubs[dest.right.value]=ast.literal_eval(n.args[0])
    assert set(stubs)==wanted
    with tempfile.TemporaryDirectory(prefix='live63-kafa-') as temp:
        work=Path(temp)
        for name,text in stubs.items():
            p=work/name; p.parent.mkdir(parents=True,exist_ok=True); p.write_text(text)
        manifest=json.loads((ROOT/'scripts/fixtures/live63_kafa/manifest.json').read_text())
        assert len(manifest['samples'])==16
        for row in manifest['samples']:
            p=ROOT/row['image']; assert hashlib.sha256(p.read_bytes()).hexdigest()==row['sha256']
            im=Image.open(p).convert('RGB')
            if im.width==640:  # report frames: restore the phone size (640x1138 -> 720x1280, 640x1387 -> 720x1560)
                size=(720,round(im.size[1]*720/im.size[0]/40)*40)
                assert size in ((720,1560),(720,1280)),size
                im=im.resize(size,Image.Resampling.BILINEAR)
            else:  # scan screenshots keep their own size
                assert im.size in ((720,1280),(360,640)),im.size
            write_raw_rgb(im,work/(p.stem+'.raw'))
        classes=work/'classes'; classes.mkdir()
        files=[str(p) for p in work.rglob('*.java')]
        files+=[str(SRC/(n+'.java')) for n in ('ErrorPlate','HeroScreen','DigitOcr','CnnOps','HeroIdCnn','SceneUiCnn','RuTextOcrCnn','EquipmentObservationStore','VerifiedEquipmentCache','EquipmentTable','HeroInspectorEngine','ProfileDb')]
        files+=[str(ROOT/'scripts/tests/Live63KafaTest.java')]
        subprocess.run(['javac','-encoding','UTF-8','-source','8','-target','8','-nowarn','-cp',str(JAR),'-d',str(classes),*files],check=True)
        subprocess.run(['java','-Dfile.encoding=UTF-8','-cp',f'{classes}:{JAR}','ru.doublejoy.asylumhelper.Live63KafaTest',str(ROOT/'asylum_helper_apk/assets'),str(work)],check=True)

if __name__=='__main__': main()
