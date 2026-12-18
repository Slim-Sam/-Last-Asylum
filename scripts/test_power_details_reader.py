#!/usr/bin/env python3
"""Окно игры «Подробности мощи» → профиль Помощника (PowerDetailsReader.java).

Настоящие кадры игры (снимки 01.12, 1080×2340) в трёх размерах: исходный, 720 px и собранный 16:9 (720×1280,
как у эмулятора), настоящая сеть RuTextOcrCnn. Проверяется: 5 частей и все их строки читаются точно,
часть принимается только при совпадении суммы строк с заголовком, верх и низ окна объединяются,
чужие окна («Усиление», «Характеристики героя») не читаются. JVM, без телефона и без сборки APK.
"""
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

import numpy as np
from PIL import Image

REPO = Path(__file__).resolve().parents[1]
SRC = REPO / 'asylum_helper_apk/src/ru/doublejoy/asylumhelper'
ASSETS = REPO / 'asylum_helper_apk/assets'
FIX = REPO / 'scripts/fixtures/power_details'
JAR = Path(sys.argv[1] if len(sys.argv) > 1 and not sys.argv[1].startswith('--') else '/tmp/helper-env/json.jar')

BITMAP = '''package android.graphics;
public class Bitmap {
    private final int w, h; private final int[] px;
    public Bitmap(int w, int h, int[] px) { this.w = w; this.h = h; this.px = px; }
    public void recycle() {}
    public int getWidth() { return w; }
    public int getHeight() { return h; }
    public void getPixels(int[] out, int off, int stride, int x, int y, int width, int height) {
        for (int r = 0; r < height; r++) System.arraycopy(px, (y + r) * w + x, out, off + r * stride, width);
    }
    public static Bitmap createScaledBitmap(Bitmap s, int dw, int dh, boolean f) {
        int[] o = new int[dw * dh];
        for (int y = 0; y < dh; y++) for (int x = 0; x < dw; x++) o[y * dw + x] = s.px[(y * s.h / dh) * s.w + x * s.w / dw];
        return new Bitmap(dw, dh, o);
    }
}
'''
ASSET_MANAGER = '''package android.content.res;
import java.io.*;
public class AssetManager { private final File d; public AssetManager(File d){this.d=d;}
  public InputStream open(String n) throws IOException { return new FileInputStream(new File(d, n)); } }
'''
CONTEXT = '''package android.content;
public class Context { private final android.content.res.AssetManager am; private final java.io.File files;
  public Context(java.io.File d){ this(d, null); }
  public Context(java.io.File d, java.io.File f){ am = new android.content.res.AssetManager(d); files = f; }
  public Context getApplicationContext(){ return this; }
  public java.io.File getFilesDir(){ return files; }
  public android.content.res.AssetManager getAssets(){ return am; } }
'''
ATOMIC = '''package android.util;
import java.io.*;
public class AtomicFile { private final File base; public AtomicFile(File base){ this.base = base; }
  public FileInputStream openRead() throws FileNotFoundException { return new FileInputStream(base); }
  public FileOutputStream startWrite() throws IOException { return new FileOutputStream(base); }
  public void finishWrite(FileOutputStream s) throws IOException { if (s != null) s.close(); }
  public void failWrite(FileOutputStream s) { try { if (s != null) s.close(); } catch (Exception ignored) {} } }
'''


def write_raw(img: Image.Image, dst: Path) -> None:
    rgb = np.asarray(img.convert('RGB'), dtype=np.uint8)
    h, w = rgb.shape[:2]
    dst.write_bytes(np.array([w, h], dtype='>i4').tobytes() + rgb.tobytes())


def as_169(img: Image.Image) -> Image.Image:
    """Окно с настоящего кадра на тёмном фоне 720×1280 (как у эмулятора 16:9): масштаб окна по ширине, как в игре."""
    w, h = img.size
    dialog = img.crop((int(0.02 * w), int(0.215 * h), int(0.98 * w), int(0.825 * h)))
    canvas = Image.new('RGB', (720, 1280), (40, 50, 62))
    dw = int(0.96 * 720)
    dh = round(dialog.height * dw / dialog.width)
    canvas.paste(dialog.resize((dw, dh), Image.Resampling.BILINEAR), (int(0.02 * 720), (1280 - dh) // 2))
    return canvas


def main() -> int:
    javac = shutil.which('javac') or '/tmp/helper-env/bin/javac'
    java = shutil.which('java') or '/tmp/helper-env/bin/java'
    with tempfile.TemporaryDirectory(prefix='power-details-') as tmp:
        t = Path(tmp)
        frames = t / 'frames'
        frames.mkdir()
        (t / 'files').mkdir()
        for name in ('top', 'bottom', 'boost'):
            im = Image.open(FIX / f'{name}.jpg').convert('RGB')
            write_raw(im, frames / f'{name}_1080.raw')
            write_raw(im.resize((720, round(720 * im.height / im.width)), Image.Resampling.BILINEAR), frames / f'{name}_720.raw')
            write_raw(as_169(im), frames / f'{name}_169.raw')
        write_raw(Image.open(FIX / 'hero_chart_negative.jpg'), frames / 'hero_chart_negative.raw')
        for name in ('power_top', 'power_scrolled', 'profile', 'boost_top', 'boost_scrolled', 'city'):
            write_raw(Image.open(REPO / 'scripts/fixtures/profile_phone14' / f'{name}.jpg'), frames / f'prof14_{name}.raw')
        stubs = t / 'stubs'
        for rel, text in {'android/graphics/Bitmap.java': BITMAP, 'android/content/res/AssetManager.java': ASSET_MANAGER,
                          'android/content/Context.java': CONTEXT, 'android/util/AtomicFile.java': ATOMIC}.items():
            (stubs / rel).parent.mkdir(parents=True, exist_ok=True)
            (stubs / rel).write_text(text, encoding='utf-8')
        classes = t / 'classes'
        classes.mkdir()
        sources = [str(p) for p in stubs.rglob('*.java')] + [str(SRC / n) for n in (
            'CnnOps.java', 'HeroScreen.java', 'ErrorPlate.java', 'DigitOcr.java', 'HeroIdCnn.java', 'RuTextOcrCnn.java', 'PowerDetailsReader.java', 'ProfileDb.java')]
        sources.append(str(REPO / 'scripts/tests/PowerDetailsReaderTest.java'))
        subprocess.run([javac, '-encoding', 'UTF-8', '-source', '8', '-target', '8', '-nowarn', '-cp', str(JAR), '-d', str(classes)] + sources,
                       check=True, stderr=subprocess.DEVNULL if '--quiet' in sys.argv else None)
        res = subprocess.run([java, '-cp', f'{classes}:{JAR}', 'ru.doublejoy.asylumhelper.PowerDetailsReaderTest', str(ASSETS), str(frames), str(t / 'files')] + (['debug'] if '--debug' in sys.argv else []))
        return res.returncode


if __name__ == '__main__':
    sys.exit(main())
