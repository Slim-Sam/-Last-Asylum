#!/usr/bin/env python3
"""Cross-check an offline candidate with actual Java production model code.

Minimal read-only Android bitmap/asset doubles; no fake CNN or safety detectors.
No APK compilation, asset replacement or game actions. Requires javac/java.
"""
import argparse
import json
from pathlib import Path
import shutil
import struct
import subprocess
import tempfile
import numpy as np
import jax.numpy as jnp
from train_scene_multiscale import WIDTHS, SHAPES, model_shapes, prepare_input, predict, softmax
from cnn_ops import unpack_fp16_model

ROOT=Path(__file__).resolve().parents[2]
STUBS={
    'android/graphics/Bitmap.java': '''package android.graphics;
public class Bitmap {final int w,h;final int[] p;public Bitmap(int w,int h,int[] p){this.w=w;this.h=h;this.p=p;}
public int getWidth(){return w;}public int getHeight(){return h;}public void recycle(){}
public void getPixels(int[] out,int offset,int stride,int x,int y,int width,int height){for(int r=0;r<height;r++)System.arraycopy(p,(y+r)*w+x,out,offset+r*stride,width);}}
''',
    'android/content/Context.java': '''package android.content;public class Context {
public Context getApplicationContext(){return this;}public android.content.res.AssetManager getAssets(){return new android.content.res.AssetManager();}}
''',
    'android/content/res/AssetManager.java': '''package android.content.res;public class AssetManager {
public java.io.InputStream open(String s)throws java.io.IOException{return new java.io.FileInputStream(s);}}
''',
}


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--data',type=Path,required=True)
    parser.add_argument('--model',type=Path,required=True)
    parser.add_argument('--report',type=Path,required=True)
    a=parser.parse_args();document=json.loads((a.data/'dataset.json').read_text());rows=document['records']
    # All test frames plus representative training/validation scenes. No fitting here.
    ids=[i for i,r in enumerate(rows)if r['split']=='test']
    for scene in ('HERO_CARD_STARS','HERO_CARD_AWAKEN','HERO_CARD_LOCKED','UNKNOWN'):
        ids.append(next(i for i,r in enumerate(rows)if r['scene']==scene and r['split']=='validation'))
    ids.append(next(i for i,r in enumerate(rows)if r['tag'].startswith('Griffith50:')))
    tensors=unpack_fp16_model(a.model.read_bytes(),b'LASCEN01')
    params=tuple(jnp.asarray(t.reshape(shape))for t,shape in zip(tensors,model_shapes(tensors)))
    with tempfile.TemporaryDirectory(prefix='scene-multiscale-parity-')as tmp:
        work=Path(tmp);inputs=work/'cases.bin'
        with inputs.open('wb')as output:
            output.write(struct.pack('>i',len(ids)*len(WIDTHS)))
            for index in ids:
                row=rows[index];rgb=np.load(a.data/row['rgb']);h,w=rgb.shape[:2]
                for width in WIDTHS:
                    scores,_=predict(params,prepare_input(rgb,width)[None]);scores=np.asarray(scores)[0]
                    values=np.concatenate([softmax(scores[:13]),1/(1+np.exp(-scores[13:]))])
                    tag=row['tag'].encode('utf-8');assert b'\x00'not in tag and len(tag)<65536
                    output.write(struct.pack('>H',len(tag))+tag+struct.pack('>iii',width,w,h))
                    output.write(rgb.tobytes());output.write(np.asarray(values,dtype='>f4').tobytes())
        sources=[]
        for name,text in STUBS.items():
            path=work/name;path.parent.mkdir(parents=True,exist_ok=True);path.write_text(text);sources.append(path)
        src=ROOT/'asylum_helper_apk/src/ru/doublejoy/asylumhelper'
        sources += [src/(n+'.java')for n in ('CnnOps','SceneUiCnn','ErrorPlate','HeroScreen')]
        sources += [ROOT/'scripts/tests/SceneMultiscaleExportTest.java']
        classes=work/'classes';classes.mkdir()
        subprocess.run([shutil.which('javac')or'/tmp/helper-env/bin/javac','-encoding','UTF-8','-d',str(classes),*map(str,sources)],check=True)
        result=subprocess.run([shutil.which('java')or'/tmp/helper-env/bin/java','-cp',str(classes),
                               'ru.doublejoy.asylumhelper.SceneMultiscaleExportTest',str(a.model.resolve()),str(inputs)],
                              check=True,capture_output=True,text=True)
        print(result.stdout.strip())
        a.report.write_text(json.dumps(dict(passed=True,cases=len(ids)*3,frames=len(ids),widths=list(WIDTHS),
            probability_tolerance=.00005,output=result.stdout.strip(),
            limitations='Read-only bitmap doubles, actual Java model/safety code; core forward parity only, not Android or route acceptance.'),indent=2)+'\n')


if __name__=='__main__':
    main()
