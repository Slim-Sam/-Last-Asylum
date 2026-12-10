#!/usr/bin/env python3
"""CaptureService thumb method on deterministic queues and reader doubles, not Android."""
from pathlib import Path
import shutil,subprocess,tempfile
ROOT=Path(__file__).resolve().parents[1]
s=(ROOT/'asylum_helper_apk/src/ru/doublejoy/asylumhelper/CaptureService.java').read_text()
api=s[s.index('    public interface ThumbDone'):s.index('    /** Обход героев: полный кадр')]
files={
'ru/doublejoy/asylumhelper/CaptureVisibilityGuard.java':(ROOT/'asylum_helper_apk/src/ru/doublejoy/asylumhelper/CaptureVisibilityGuard.java').read_text(),
'android/os/Looper.java':'package android.os;public class Looper {public static boolean onMain=true;static final Looper M=new Looper(),W=new Looper();public static Looper myLooper(){return onMain?M:W;}public static Looper getMainLooper(){return M;}}',
'android/os/SystemClock.java':'package android.os;public class SystemClock {public static long now;public static long elapsedRealtime(){return now;}}',
'ru/doublejoy/asylumhelper/CaptureService.java':'''package ru.doublejoy.asylumhelper;
import android.os.Looper;public class CaptureService {
 static CaptureService instance;boolean ready=true,closing,recording,capturing;Handler worker=new Handler(),main=new Handler();Reader reader=new Reader();
 CaptureService(){instance=this;}Bitmap toBitmap(Image img){return new Bitmap();}static byte[] thumbOf(Bitmap b){return new byte[]{42};}
''' + api + '''}
class Handler {boolean defer;java.util.ArrayDeque<Runnable> q=new java.util.ArrayDeque<>();boolean post(Runnable r){if(defer)q.add(r);else r.run();return true;}void drain(){while(!q.isEmpty())q.remove().run();}}
class Reader {Image next;boolean fail;Image acquireLatestImage(){if(fail)throw new IllegalStateException();Image r=next;next=null;return r;}}
class Image {void close(){}}class Bitmap{void recycle(){}}
''',
'ru/doublejoy/asylumhelper/ThumbFreshnessTest.java':'''package ru.doublejoy.asylumhelper;
import android.os.SystemClock;
public class ThumbFreshnessTest {
 static void ok(boolean b,String s){if(!b)throw new AssertionError(s);}static byte[] grab(){final byte[][] x={null};ok(CaptureService.grabThumb(v->x[0]=v),"request queued");return x[0];}
 public static void main(String[] args){CaptureService c=new CaptureService();SystemClock.now=1000;c.reader.next=new Image();ok(grab()!=null,"fresh frame available");
  SystemClock.now=1500;ok(grab()!=null,"recent unchanged screen can reuse frame");
  c.reader.fail=true;ok(grab()==null,"reader exception must not return cached frame");c.reader.fail=false;ok(grab()==null,"reader recovery cannot revive invalidated cache");
  c.reader.next=new Image();ok(grab()!=null,"new frame after reader error");c.recording=true;ok(grab()==null,"video mode must not return cached frame");c.recording=false;ok(grab()==null,"video exit cannot revive cached frame");
  c.reader.next=new Image();ok(grab()!=null,"new frame after video");c.capturing=true;ok(grab()==null,"busy capture must not return cached frame");c.capturing=false;
  c.reader.next=new Image();ok(grab()!=null,"new frame after busy");c.closing=true;ok(grab()==null,"closing capture must not return cached frame");c.closing=false;
  c.reader.next=new Image();SystemClock.now=2000;ok(grab()!=null,"new frame before stale test");SystemClock.now=3500;ok(grab()!=null,"reuse allowed exactly at limit");
  SystemClock.now=3501;ok(grab()==null,"stale cached image must not authorize gesture after frames stop");
  SystemClock.now=1999;ok(grab()==null,"clock rollback cannot validate cache");
  SystemClock.now=6000;c.reader.next=new Image();ok(grab()!=null,"new frame restores availability");
  android.os.Looper.onMain=false;ok(!CaptureService.grabThumb(v->{}),"background thumb request rejected before overlay-creation race");ok(!CaptureVisibilityGuard.busy(),"background rejection has no gate leak");android.os.Looper.onMain=true;
  c.worker.defer=true;c.reader.next=new Image();ok(CaptureService.grabThumb(v->{}),"thumb work accepted");ok(CaptureVisibilityGuard.busy(),"queued thumb blocks overlay creation");c.worker.drain();ok(!CaptureVisibilityGuard.busy(),"thumb work releases guard after worker completes");c.worker.defer=false;
  c.main.defer=true;final byte[][] delayed={new byte[]{1}};ok(CaptureService.grabThumb(v->delayed[0]=v),"delayed callback queued");
  SystemClock.now=7501;c.main.drain();ok(delayed[0]==null,"main-queue delay must not deliver stale evidence");
  for(String state:new String[]{"stopped","recording","busy","replaced"}) {
   c.main.defer=false;c.ready=true;c.recording=false;c.capturing=false;CaptureService.instance=c;c.reader.next=new Image();ok(grab()!=null,"fresh for callback race");
   c.main.defer=true;delayed[0]=new byte[]{1};ok(CaptureService.grabThumb(v->delayed[0]=v),"queued before "+state);
   if(state.equals("stopped"))c.ready=false;if(state.equals("recording"))c.recording=true;if(state.equals("busy"))c.capturing=true;if(state.equals("replaced"))CaptureService.instance=new CaptureService();
   c.main.drain();ok(delayed[0]==null,"capture state changed before callback: "+state);
  }
  System.out.println("PASS actual thumbnail method: bounded reuse and fail-closed invalid capture state");
 }
}'''
}
with tempfile.TemporaryDirectory(prefix='capture-thumb-') as tmp:
 p=Path(tmp)
 for name,text in files.items():
  f=p/name;f.parent.mkdir(parents=True,exist_ok=True);f.write_text(text)
 subprocess.run([shutil.which('javac'),'-encoding','UTF-8','-d',str(p/'classes'),*map(str,p.rglob('*.java'))],check=True)
 subprocess.run([shutil.which('java'),'-cp',str(p/'classes'),'ru.doublejoy.asylumhelper.ThumbFreshnessTest'],check=True)
