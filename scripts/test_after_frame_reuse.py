#!/usr/bin/env python3
"""Compile the ACTUAL Android runner with deterministic queue/bitmap/engine doubles.
Not an APK build and not an on-device/recognition test. No sleeps or network.
"""
from pathlib import Path
import subprocess
import sys
import tempfile

REPO = Path(__file__).resolve().parents[1]
SRC = REPO / 'asylum_helper_apk/src/ru/doublejoy/asylumhelper'
JAR = Path(sys.argv[1] if len(sys.argv) > 1 else '/tmp/helper-env/json.jar')
STUBS = {
'android/os/SystemClock.java': '''package android.os; public class SystemClock {public static long now=1000;public static long elapsedRealtime(){return now;}}''',
'android/os/Looper.java': '''package android.os;import java.util.*;public class Looper {public static final Looper MAIN=new Looper();public final ArrayDeque<Runnable> tasks=new ArrayDeque<>();public boolean reject;public static boolean onMain=true;public static Looper myLooper(){return onMain?MAIN:new Looper();}public static Looper getMainLooper(){return MAIN;}public void one(){if(tasks.isEmpty())throw new AssertionError("empty queue");tasks.remove().run();}}''',
'android/os/Handler.java': '''package android.os; public class Handler {public static long lastDelay;public final Looper l;public Handler(Looper l){this.l=l;}public boolean post(Runnable r){if(l.reject)return false;l.tasks.add(r);return true;}public boolean postDelayed(Runnable r,long ms){lastDelay=ms;return post(r);}}''',
'android/os/HandlerThread.java': '''package android.os;public class HandlerThread {public HandlerThread(String s){}public void start(){}public Looper getLooper(){return new Looper();}public void quitSafely(){}}''',
'android/content/Context.java': '''package android.content;import java.io.*;public class Context {public static final String WINDOW_SERVICE="window";public Context getApplicationContext(){return this;}public Object getSystemService(String s){return new android.view.WindowManager();}public File getFilesDir(){return new File(".");}public SharedPreferences getSharedPreferences(String s,int m){return new SharedPreferences();}}''',
'android/content/SharedPreferences.java': '''package android.content;public class SharedPreferences {public int getInt(String s,int n){return n;}public boolean getBoolean(String s,boolean b){return b;}}''',
'android/util/DisplayMetrics.java': '''package android.util;public class DisplayMetrics {public int widthPixels=720,heightPixels=1280;}''',
'android/view/WindowManager.java': '''package android.view;public class WindowManager {public WindowManager getDefaultDisplay(){return this;}public void getRealMetrics(android.util.DisplayMetrics dm){}}''',
'android/graphics/Bitmap.java': '''package android.graphics;import java.io.*;import java.util.*;public class Bitmap {public static final List<Bitmap> all=new ArrayList<>();public final int w,h;public int recycles,quality=-1;public boolean solid;public int color;public int[] pixels;public Bitmap(int w,int h){this.w=w;this.h=h;all.add(this);}public int getWidth(){if(recycles>0)throw new AssertionError("read recycled");return w;}public int getHeight(){return h;}public void getPixels(int[] out,int off,int stride,int x,int y,int width,int height){if(isRecycled())throw new AssertionError("read recycled");for(int j=0;j<height;j++)for(int i=0;i<width;i++)out[off+j*stride+i]=pixels!=null?pixels[(y+j)*w+x+i]:solid?color:((x+i+y+j)%2==0?0xff000000:0xff334455);}public boolean isRecycled(){return recycles>0;}public void recycle(){if(++recycles!=1)throw new AssertionError("double recycle");}public static Bitmap createScaledBitmap(Bitmap b,int w,int h,boolean f){return new Bitmap(w,h);}public static class Config {public static final Config ARGB_8888=new Config();}public Bitmap copy(Config c,boolean m){if(isRecycled())throw new AssertionError("copy recycled");return new Bitmap(w,h);}public static class CompressFormat {public static final CompressFormat JPEG=new CompressFormat();}public boolean compress(CompressFormat f,int q,OutputStream o){if(isRecycled())throw new AssertionError("compress recycled");quality=q;try{o.write(new byte[]{(byte)255,(byte)216,(byte)255,1});}catch(Exception e){throw new RuntimeException(e);}return true;}}''',
}
PKG = 'ru/doublejoy/asylumhelper/'
STUBS[PKG+'Dependencies.java'] = '''package ru.doublejoy.asylumhelper;
import android.content.*;import android.graphics.*;import org.json.*;import java.io.*;import java.util.*;
class SceneUiCnn {static SceneUiCnn get(Context c){return new SceneUiCnn();}static boolean isSupportedInputWidth(int w){return w==96||w==144||w==192;}SceneUiCnn forInputWidth(int w){return this;}String inputResolution(){return "96x128";}}
class HeroIdCnn {static HeroIdCnn get(Context c){return new HeroIdCnn();}}
class RuTextOcrCnn {static RuTextOcrCnn get(Context c){return new RuTextOcrCnn();}}
class EquipmentObservationStore {EquipmentObservationStore(File f){}}
class VerifiedEquipmentCache {VerifiedEquipmentCache(File f){}}
class OverlayService {static Object owner;static boolean pass;static void passTouches(boolean b,Object token){if(b){owner=token;pass=true;}else if(owner==token){owner=null;pass=false;}}}
class AutoRoute {static final String GAME="game";}
class AutoTapService {static String fg="game";static int gestures,backs;static boolean enabled(){return true;}static String foreground(){return fg;}static boolean back(){backs++;return true;}interface Done{void done(boolean ok);}static boolean gesture(float a,float b,float c,float d,long ms,Done done){gestures++;done.done(true);return true;}}
class CaptureService {static final int CAP_MAX_W=720;static int grabs;static Bitmap next;static boolean ready=true,video;static int minis;static boolean deferMiniBarrier;static String miniFail;static Runnable pendingMiniBarrier;static List<String> deletedMinis=new ArrayList<>();static boolean isReady(){return ready;}static boolean isVideoMode(){return video;}interface TimedFrameDone{void done(Bitmap b,long acquiredAt);}static boolean deferFrame,acceptFrame=true;static TimedFrameDone pendingFrame;static boolean grabTimedFrame(TimedFrameDone cb){grabs++;if(!acceptFrame)return false;if(deferFrame){pendingFrame=cb;return true;}cb.done(next,android.os.SystemClock.elapsedRealtime());next=null;return true;}interface MiniDone{void done(boolean saved);}static boolean miniAccept=true,miniDefer=false,miniSuccess=true;static Runnable miniCallback;static boolean saveMini(Bitmap b,String n,MiniDone done){if(b.isRecycled())throw new AssertionError("saved recycled");if(!miniAccept)return false;minis++;if(miniDefer)miniCallback=()->done.done(miniSuccess);else done.done(miniSuccess);return true;}static boolean deleteConfirmedCnnMini(String s,Runnable r){deletedMinis.add(s);r.run();return true;}static boolean deleteConfirmedCnnMinis(List<String> names,java.util.function.Consumer<String> yes,java.util.function.Consumer<String> no,Runnable done){Runnable r=()->{for(String s:names){if(s.equals(miniFail)){no.accept(s);continue;}deletedMinis.add(s);yes.accept(s);}done.run();};if(deferMiniBarrier){Runnable prev=pendingMiniBarrier;pendingMiniBarrier=prev==null?r:()->{prev.run();r.run();};}else r.run();return true;}}
class ProfileDb {static final ProfileDb DB=new ProfileDb();static List<JSONObject> steps=new ArrayList<>();static List<String> changes=new ArrayList<>();static int heroWrites;static boolean rejectHeroWrite,rejectChanges;static ProfileDb get(Context c){return DB;}void addChange(String s){if(rejectChanges)throw new IllegalStateException("Не удалось сохранить профиль; прежний файл сохранён");changes.add(s);}void addStep(JSONObject s){steps.add(s);}void finishMiniStep(JSONObject s,String n,boolean saved){if(!n.equals(s.optString("screen_pending")))return;s.remove("screen_pending");try{if(saved)s.put("screen",n);else s.put("screen_save_failed",true);}catch(Exception e){throw new RuntimeException(e);}}void addTap(String s){}void markCnnScreenPruned(String s){}JSONObject upsertVerifiedHeroByName(String a,int b,String c,String d,String e,String f,String g,String h,String i,String j,JSONObject k){heroWrites++;return rejectHeroWrite?null:new JSONObject();}boolean updateSquadFromHeroInspection(String a,String b,String c,JSONObject d){return true;}}
class HeroInspectorEngine {
 static final String ACT_STOP="stop",ACT_WAIT="wait",ACT_FINISH="finish",ACT_TAP="tap",ACT_SWIPE="swipe",ACT_BACK="back";
 static class PlannedAction {String kind="wait",targetLabel="none",seenSummary="test",decisionReason="test";float x0,y0,x1,y1;long durationMs=10;JSONObject completedHeroRecord;}
 static class ScreenshotExpectation {boolean retainEvidence;String scene="HERO_CARD_STARS";}
 int calls,checks;String source;Bitmap input;JSONObject partial,statDiagnostic;boolean verified=true;long verifyDelay;PlannedAction next=new PlannedAction();
 HeroInspectorEngine(SceneUiCnn a,HeroIdCnn b,RuTextOcrCnn c,EquipmentObservationStore d,VerifiedEquipmentCache e){}
 PlannedAction step(Bitmap b,String src){calls++;input=b;source=src;return next;}int identity;int heroIdentityConfirmations(){return identity;}
 String currentSceneInputTrace(){return "96x128:test;standard";}JSONObject currentPartialHeroRecord(){return partial;}JSONObject currentSkillDiagnostic(){return null;}JSONObject currentStatReadDiagnostic(){return statDiagnostic;}int statReadErrorCount(){return 0;}int statReadSkippedCount(){return 0;}
 ScreenshotExpectation screenshotExpectation(PlannedAction p,Bitmap b){return new ScreenshotExpectation();}
 boolean screenshotExpectationObserved(ScreenshotExpectation e,Bitmap b,PlannedAction p){checks++;android.os.SystemClock.now+=verifyDelay;return e!=null && verified;}
}
'''
# Exercise the unchanged capture/save method bodies too (the full service needs Android).
cap = (SRC / 'CaptureService.java').read_text()
methods = cap[cap.index('    public static boolean grabFrame('):cap.index('    /** Мини-скрин шага')]
methods += cap[cap.index('    public interface MiniDone '):cap.index('    static boolean deleteConfirmedCnnMini(')]
methods += cap[cap.index('    static boolean deleteConfirmedCnnMini('):cap.index('    /** Как thumb(),')]
methods += cap[cap.index('    private void frame(TimedFrameDone cb)'):cap.index('    private static Bitmap toBitmap(')]
STUBS['capturetest/CaptureService.java'] = '''package capturetest;
import android.graphics.Bitmap;import android.os.*;import java.io.*;
class Image {Bitmap b;Image(Bitmap b){this.b=b;}void close(){}}
class Reader {Image image;Image acquireLatestImage(){Image result=image;image=null;return result;}}
public class CaptureService {
 static final int CAP_MAX_W=720;static CaptureService instance;
 boolean ready=true,closing,recording,capturing;Reader reader=new Reader();
 Handler worker=new Handler(new Looper()),main=new Handler(Looper.getMainLooper());byte[] lastThumb;long lastThumbAt=-1;
 File dir;CaptureService(File d){dir=d;instance=this;}
 File getExternalFilesDir(String k){return dir;}static Bitmap toBitmap(Image i){return i.b;}
 byte[] thumbOf(Bitmap b){return new byte[0];}
 public interface FrameDone{void done(Bitmap b);}
''' + methods + '}\n'
STUBS['capturetest/CaptureVisibilityGuard.java'] = (SRC / 'CaptureVisibilityGuard.java').read_text().replace('package ru.doublejoy.asylumhelper;', 'package capturetest;')
STUBS['capturetest/CaptureMethodsTest.java'] = (REPO / 'scripts/tests/CaptureMethodsTest.java').read_text()
STUBS[PKG+'TouchRunnerOwnershipTest.java'] = (REPO / 'scripts/tests/TouchRunnerOwnershipTest.java').read_text()
STUBS[PKG+'RunnerVisibilityOwnershipTest.java'] = (REPO / 'scripts/tests/RunnerVisibilityOwnershipTest.java').read_text()
STUBS[PKG+'SceneSettingsBridgeTest.java'] = (REPO / 'scripts/tests/SceneSettingsBridgeTest.java').read_text()
STUBS[PKG+'AfterFrameReuseTest.java'] = (REPO / 'scripts/tests/AfterFrameReuseTest.java').read_text()
STUBS[PKG+'PostRunCleanupTest.java'] = (REPO / 'scripts/tests/PostRunCleanupTest.java').read_text()
STUBS[PKG+'ChartNextFrameTest.java'] = (REPO / 'scripts/tests/ChartNextFrameTest.java').read_text()
with tempfile.TemporaryDirectory(prefix='after-frame-runner-') as tmp:
    root = Path(tmp)
    for name, text in STUBS.items():
        path = root / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text)
    originals = [SRC / (name + '.java') for name in ('HeroInspectorRunner', 'AfterFramePolicy', 'DecisionReportStore')]
    subprocess.run(['javac', '-encoding', 'UTF-8', '-cp', str(JAR), '-d', str(root / 'classes'),
                    *map(str, root.rglob('*.java')), *map(str, originals)], check=True)
    subprocess.run(['java', '-cp', f'{root / "classes"}:{JAR}', 'ru.doublejoy.asylumhelper.TouchRunnerOwnershipTest'], check=True)
    subprocess.run(['java', '-cp', f'{root / "classes"}:{JAR}', 'ru.doublejoy.asylumhelper.RunnerVisibilityOwnershipTest'], check=True)
    subprocess.run(['java', '-cp', f'{root / "classes"}:{JAR}', 'ru.doublejoy.asylumhelper.AfterFrameReuseTest', str(REPO / 'scripts/fixtures/return_to_world/world.png'), str(REPO / '.cache/roster56/cfe1_raw_000001_before.jpg')], check=True)

    subprocess.run(['java', '-cp', f'{root / "classes"}:{JAR}', 'ru.doublejoy.asylumhelper.ChartNextFrameTest'], check=True)
    subprocess.run(['java', '-cp', f'{root / "classes"}:{JAR}', 'ru.doublejoy.asylumhelper.PostRunCleanupTest'], check=True)
    subprocess.run(['java', '-cp', f'{root / "classes"}:{JAR}', 'capturetest.CaptureMethodsTest', str(root / 'scans')], check=True)
    subprocess.run(['java', '-cp', f'{root / "classes"}:{JAR}', 'ru.doublejoy.asylumhelper.SceneSettingsBridgeTest', str(REPO)], check=True)
