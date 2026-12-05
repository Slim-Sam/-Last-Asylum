#!/usr/bin/env python3
"""JVM проверки OCR/вкладок. Опционально путь к пользовательскому ZIP со снимками (без сохранения в репо).
Нужен JDK 17. Не собирает APK и не подменяет тест на Android.
"""
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import zipfile

repo = Path(__file__).resolve().parents[1]
with tempfile.TemporaryDirectory(prefix='hero-screen-test-') as tmp:
    root = Path(tmp)
    stub = root / 'android/graphics/Bitmap.java'
    stub.parent.mkdir(parents=True)
    stub.write_text('''package android.graphics;
import java.awt.image.BufferedImage;
public class Bitmap {
 private final BufferedImage img; public Bitmap(BufferedImage i){img=i;}
 public int getWidth(){return img.getWidth();} public int getHeight(){return img.getHeight();}
 public void getPixels(int[] p,int off,int stride,int x,int y,int w,int h){img.getRGB(x,y,w,h,p,off,stride);}
}''')
    java = repo / 'asylum_helper_apk/src/ru/doublejoy/asylumhelper'
    classes = root / 'classes'
    classes.mkdir()
    subprocess.run(['javac','-encoding','UTF-8','-d',str(classes),str(stub),str(java/'HeroScreen.java'),str(java/'DigitOcr.java'),str(repo/'scripts/tests/HeroScreenTest.java')],check=True)
    shots = []
    if len(sys.argv)>1:
        with zipfile.ZipFile(sys.argv[1]) as archive:
            steps = {}
            for name in archive.namelist():
                m = re.fullmatch(r'step_\d+_(\d+)\.jpg', Path(name).name)
                if m:
                    n = int(m.group(1))
                    if n in steps: raise ValueError('duplicate step')
                    steps[n] = archive.read(name)
            if set(steps) != set(range(1,42)): raise ValueError('expected steps 1..41')
            for n in range(1,42):
                path = root / f'{n}.jpg'
                path.write_bytes(steps[n]); shots.append(str(path))
    subprocess.run(['java','-cp',str(classes),'ru.doublejoy.asylumhelper.HeroScreenTest',*shots],check=True)
