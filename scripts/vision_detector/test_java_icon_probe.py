#!/usr/bin/env python3
"""Cross-check Java numeric inference + model asset on a supplied local frame."""
import argparse, hashlib, random, subprocess, tempfile
from pathlib import Path
import numpy as np
from PIL import Image
from export_icon_probe import export

ROOT=Path(__file__).resolve().parents[2]
ASSET=ROOT/'asylum_helper_apk/assets/experimental_stats_icon.bin'
SOURCE=ROOT/'asylum_helper_apk/src/ru/doublejoy/asylumhelper/ExperimentalIconDetector.java'
TEST=ROOT/'scripts/tests/ExperimentalIconDetectorTest.java'
CLI=ROOT/'scripts/tests/IconProbeCli.java'

def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('--weights',type=Path,required=True);p.add_argument('--image',type=Path,required=True)
    a=p.parse_args()
    with tempfile.TemporaryDirectory(prefix='icon-java-test-') as tmp:
        td=Path(tmp); asset=td/'asset.bin';export(a.weights,asset)
        if asset.read_bytes()!=ASSET.read_bytes():raise AssertionError('Committed asset differs from export')
        try:export(a.weights,asset);raise AssertionError('Asset overwrite accepted')
        except FileExistsError:pass
        classes=td/'classes';classes.mkdir()
        subprocess.run(['javac','-encoding','UTF-8','-source','8','-target','8','-d',str(classes),str(SOURCE),str(TEST),str(CLI)],check=True)
        subprocess.run(['java','-cp',str(classes),'ru.doublejoy.asylumhelper.ExperimentalIconDetectorTest',str(ASSET)],check=True)
        im=Image.open(a.image).convert('RGB');path=td/'image.png';im.save(path)
        rng=random.Random(482);worst_pixels=0;worst_prob=0
        with np.load(a.weights,allow_pickle=False) as z:
            samples=[]
            if im.width>=1042 and im.height>=223: samples.append((966,147,76))
            for side in [20,31,50,76,83]*2:
                x=rng.randrange(0,im.width-side+1);y=rng.randrange(0,max(1,im.height//4-side))
                samples.append((x,y,side))
            for x,y,side in samples:
                expected=np.asarray(im.crop((x,y,x+side,y+side)).resize((16,16),Image.Resampling.BILINEAR),dtype=np.uint8).reshape(-1)
                cmd=['java','-cp',str(classes),'ru.doublejoy.asylumhelper.IconProbeCli',str(ASSET),str(path),str(x),str(y),str(side)]
                lines=subprocess.run(cmd,text=True,capture_output=True,check=True).stdout.splitlines()
                actual=np.asarray([int(v) for v in lines[1].split()])
                worst_pixels=max(worst_pixels,int(np.max(abs(expected.astype(int)-actual))))
                patch=expected.astype(np.float32)/255
                val=float((np.maximum(patch@z['w0']+z['b0'],0)@z['w1']+z['b1']).reshape(-1)[0])
                expected_score=1/(1+np.exp(-max(-80,min(80,val))))
                worst_prob=max(worst_prob,abs(expected_score-float(lines[0])))
        if worst_pixels>1 or worst_prob>0.003:raise AssertionError(f'Preprocessing or score diverged: {worst_pixels=} {worst_prob=}')
        print('OK',len(samples),'image patches vs Python; max pixel diff',worst_pixels,'max score difference',round(worst_prob,8))
        print('Asset bytes:',ASSET.stat().st_size,'SHA-256:',hashlib.sha256(ASSET.read_bytes()).hexdigest())

if __name__=='__main__':main()
