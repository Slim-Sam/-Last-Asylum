#!/usr/bin/env python3
"""Actual CaptureService screenshot methods on deterministic fake queues, not Android."""
from pathlib import Path
import shutil, subprocess, tempfile
ROOT = Path(__file__).resolve().parents[1]
s = (ROOT / 'asylum_helper_apk/src/ru/doublejoy/asylumhelper/CaptureService.java').read_text()
api = s[s.index('    public static boolean takeScreenshot(String key)'):s.index('    /** Сохраняет именно проверенный кадр;')]
methods = s[s.index('    private synchronized void requestFrame('):s.index('    private void beginVideo(')]
methods += s[s.index('    private void cleanup()'):s.index('    private void toast(')]
methods += s[s.index('    @Override public void onDestroy()'):s.index('    @Override public IBinder onBind(')]
stubs = {
'ru/doublejoy/asylumhelper/CaptureVisibilityGuard.java':(ROOT/'asylum_helper_apk/src/ru/doublejoy/asylumhelper/CaptureVisibilityGuard.java').read_text(),
'android/os/SystemClock.java':'package android.os;public class SystemClock {public static long elapsedRealtime(){return 1000;}}',
'ru/doublejoy/asylumhelper/CaptureService.java': '''package ru.doublejoy.asylumhelper;
import java.io.*;import java.nio.ByteBuffer;
public class CaptureService extends Service {
 FakeThread captureThread=new FakeThread(),drainThread;static final int JPEG_QUALITY=85,FIRST_GRAB_MS=150,RETRY_MS=80,MAX_TRIES=12;static CaptureService instance;
 Handler worker=new Handler(),main=new Handler();boolean ready=true,closing,capturing;static boolean recording;
 Reader reader=new Reader();int tries;String category;byte[] lastThumb;long lastThumbAt=-1;File dir;boolean videoMode;Object video,callback;FakeDisplay display;FakeProjection projection;void endVideo(boolean b){}void stopForeground(boolean b){}
 CaptureService(File f){instance=this;dir=f;recording=false;}File getExternalFilesDir(String x){return dir;}void toast(String s){}static byte[] thumbOf(Bitmap b){return new byte[1];}
''' + api + methods + '''}
class Service {public void onDestroy(){}}class FakeThread{void quitSafely(){}}
class Handler {java.util.ArrayDeque<Runnable> q=new java.util.ArrayDeque<>();boolean reject;boolean post(Runnable r){if(reject)return false;q.add(r);return true;}boolean postDelayed(Runnable r,long ms){return post(r);}void one(){Runnable r=q.poll();if(r==null)throw new AssertionError("empty queue");r.run();}void drain(){int n=0;while(!q.isEmpty()){if(++n>100)throw new AssertionError("queue loop");one();}}}
class OverlayService {static int hides,restores;static boolean invalidateOnHide,rejectHide,legacyHidden;static final java.util.Set<Object> owners=java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Object,Boolean>());static void restore(){restores++;legacyHidden=false;}static void refresh(){}static void restore(Object owner){restores++;owners.remove(owner);}static void hideForCapture(){hides++;}static boolean hideForCapture(Object owner){if(rejectHide)return false;hides++;owners.add(owner);if(invalidateOnHide){invalidateOnHide=false;CaptureService.instance.ready=false;}return true;}}
class MainActivity {static MainActivity get(){return null;}void notifyScanDone(String key,String name){}void notifyAccountUpdated(){}}
class PowerDetailsReader {static int reads;static boolean readAndStore(CaptureService c,Bitmap b){reads++;return false;}}
class Reader {Image next;Runnable onAcquire;Image acquireLatestImage(){if(onAcquire!=null){Runnable r=onAcquire;onAcquire=null;r.run();}Image x=next;next=null;return x;}void close(){}}
class FakeDisplay{void release(){}}class FakeProjection{void unregisterCallback(Object c){}void stop(){}}
class Image {int getWidth(){return 2;}int getHeight(){return 2;}Plane[] getPlanes(){return new Plane[]{new Plane()};}void close(){}static class Plane{int getPixelStride(){return 4;}int getRowStride(){return 8;}ByteBuffer getBuffer(){return ByteBuffer.allocate(16);}}}
class Bitmap {static Runnable onCompress;static class Config {static final Config ARGB_8888=new Config();}static class CompressFormat {static final CompressFormat JPEG=new CompressFormat();}static Bitmap createBitmap(int w,int h,Config c){return new Bitmap();}static Bitmap createBitmap(Bitmap b,int a,int c,int d,int e){return new Bitmap();}int getWidth(){return 2;}void copyPixelsFromBuffer(ByteBuffer b){}void recycle(){}boolean compress(CompressFormat f,int q,OutputStream o)throws Exception{if(onCompress!=null){Runnable r=onCompress;onCompress=null;r.run();}o.write(1);return true;}}
''',
'ru/doublejoy/asylumhelper/ShotCallbacksTest.java': '''package ru.doublejoy.asylumhelper;
import java.io.*;import java.util.*;
class ShotCallbacksTest {
 static void ok(boolean b,String why){if(!b)throw new AssertionError(why);}static void deliver(CaptureService c){c.main.drain();}
 static void overlap(File dir){CaptureService c=new CaptureService(dir);List<String> got=new ArrayList<>();
  ok(CaptureService.takeScreenshot("first",v->got.add("A:"+v)),"first queued");
  ok(CaptureService.takeScreenshot("second",v->got.add("B:"+v)),"second queued");
  c.worker.one();c.worker.one();deliver(c);
  ok(got.equals(Arrays.asList("B:false")),"busy second must fail its own callback, not steal first: "+got);
  c.worker.one();c.reader.next=new Image();c.worker.one();deliver(c);
  ok(got.equals(Arrays.asList("B:false","A:true")),"first owns successful callback: "+got);
 }
 static void rejectStates(File dir){CaptureService c=new CaptureService(dir);List<Boolean> got=new ArrayList<>();
  ok(CaptureService.takeScreenshot("x",got::add),"queued before video starts");CaptureService.recording=true;c.worker.one();deliver(c);ok(got.equals(Arrays.asList(false)),"video rejection returns false");
  CaptureService.recording=false;got.clear();ok(CaptureService.takeScreenshot("x",got::add),"queued before closing");c.closing=true;c.worker.one();deliver(c);ok(got.equals(Arrays.asList(false)),"closing returns false");
  c.closing=false;got.clear();c.worker.reject=true;ok(!CaptureService.takeScreenshot("x",got::add),"rejected posting returns false");deliver(c);ok(got.isEmpty(),"no callback when API returns false");c.worker.reject=false;
 }
 static void cleanup(CaptureService c){try{java.lang.reflect.Method m=CaptureService.class.getDeclaredMethod("cleanup");m.setAccessible(true);m.invoke(c);}catch(Exception e){throw new RuntimeException(e);}}
 static void lifecycle(File dir){CaptureService c=new CaptureService(dir);List<Boolean> got=new ArrayList<>();
  ok(CaptureService.takeScreenshot("x",got::add),"queued");c.worker.one();cleanup(c);deliver(c);c.worker.drain();deliver(c);
  ok(got.equals(Arrays.asList(false))&&!c.capturing,"stop before UI: exactly one failure, no capture");
  c=new CaptureService(dir);got=new ArrayList<>();ok(CaptureService.takeScreenshot("x",got::add),"queued");c.worker.one();deliver(c);c.worker.one();cleanup(c);c.worker.drain();deliver(c);
  ok(got.equals(Arrays.asList(false))&&!c.capturing,"stop while grab delayed: exactly one failure");
  c=new CaptureService(dir);got=new ArrayList<>();ok(CaptureService.takeScreenshot("x",got::add),"queued");c.worker.one();c.worker.reject=true;deliver(c);deliver(c);
  ok(got.equals(Arrays.asList(false))&&!c.capturing,"worker rejection after hide returns failure and clears its capture state");cleanup(c);deliver(c);ok(got.size()==1,"cleanup must not duplicate callback");
  c=new CaptureService(dir);got=new ArrayList<>();ok(CaptureService.takeScreenshot("x",got::add),"queued before ready changes");c.worker.one();c.ready=false;c.worker.reject=true;deliver(c);
  ok(got.equals(Arrays.asList(false))&&!c.capturing,"worker rejection when capture became unavailable clears its capture state");cleanup(c);deliver(c);ok(got.size()==1,"unavailable cleanup still delivers only once");
  c=new CaptureService(dir);got=new ArrayList<>();ok(CaptureService.takeScreenshot("x",got::add),"queued before ready changes during hide");c.worker.one();c.worker.reject=true;OverlayService.invalidateOnHide=true;deliver(c);
  ok(got.equals(Arrays.asList(false))&&!c.capturing,"unavailable immediately after hide releases capture state");cleanup(c);deliver(c);ok(got.size()==1,"after-hide cleanup delivers only once");
  c=new CaptureService(dir);got=new ArrayList<>();ok(CaptureService.takeScreenshot("x",got::add),"queued");c.worker.one();deliver(c);c.worker.reject=true;c.worker.one();deliver(c);
  ok(got.equals(Arrays.asList(false))&&!c.capturing,"delayed grab rejected: completion and state cleanup");
 }
 static void inFlightGate(File dir){CaptureService c=new CaptureService(dir);List<Boolean> got=new ArrayList<>();java.util.Set<String> before=new HashSet<>(Arrays.asList(dir.list()));
  ok(!CaptureVisibilityGuard.busy(),"clean frame gate");ok(CaptureService.takeScreenshot("x",got::add),"shot queued");c.worker.one();ok(CaptureVisibilityGuard.busy(),"pending shot blocks a new overlay");deliver(c);c.worker.one();
  c.reader.next=new Image();c.reader.onAcquire=()->{cleanup(c);ok(CaptureVisibilityGuard.busy(),"in-flight grab still blocks after cleanup releases shot owner");};c.worker.one();deliver(c);
  ok(!CaptureVisibilityGuard.busy()&&got.equals(Arrays.asList(false)),"gate released after in-flight grab returns; callback remains failure");
  ok(before.equals(new HashSet<>(Arrays.asList(dir.list()))),"cancelled in-flight shot must not publish a new file");
 }
 static void cancelAtPublication(File dir){
  CaptureService c=new CaptureService(dir);List<Boolean> got=new ArrayList<>();Set<String> before=new HashSet<>(Arrays.asList(dir.list()));
  ok(CaptureService.takeScreenshot("cancel_during_compress",got::add),"queued");c.worker.one();deliver(c);c.worker.one();c.reader.next=new Image();final CaptureService compressing=c;Bitmap.onCompress=()->cleanup(compressing);c.worker.one();deliver(c);
  ok(got.equals(Arrays.asList(false))&&before.equals(new HashSet<>(Arrays.asList(dir.list())))&&!CaptureVisibilityGuard.busy(),"cleanup during compression cannot publish file or callback success");
  c=new CaptureService(dir);final CaptureService closing=c;got=new ArrayList<>();before=new HashSet<>(Arrays.asList(dir.list()));ok(CaptureService.takeScreenshot("cancel_destroy",got::add),"queued before destroy");c.worker.one();deliver(c);c.worker.one();c.reader.next=new Image();c.reader.onAcquire=()->{closing.onDestroy();ok(CaptureVisibilityGuard.busy(),"in-flight frame still blocks after onDestroy");};c.worker.one();c.worker.drain();deliver(c);
  ok(got.equals(Arrays.asList(false))&&before.equals(new HashSet<>(Arrays.asList(dir.list())))&&!CaptureVisibilityGuard.busy(),"onDestroy cancels in-flight frame without publishing");
  c=new CaptureService(dir);got=new ArrayList<>();ok(CaptureService.takeScreenshot("committed_first",got::add),"queued committed shot");c.worker.one();deliver(c);c.worker.one();c.reader.next=new Image();c.worker.one();cleanup(c);deliver(c);
  ok(got.equals(Arrays.asList(true)),"committed shot wins before later cleanup and reports success once");
 }
 static void noFrame(File dir){CaptureService c=new CaptureService(dir);List<Boolean> got=new ArrayList<>();ok(CaptureService.takeScreenshot("x",got::add),"queued");c.worker.one();deliver(c);c.worker.drain();deliver(c);ok(got.equals(Arrays.asList(false))&&!c.capturing,"no frames returns false once");}
 static void visibilityOwnership(File dir){OverlayService.owners.clear();CaptureService c=new CaptureService(dir);List<Boolean> got=new ArrayList<>();
  ok(CaptureService.takeScreenshot("x",got::add),"shot queued");c.worker.one();deliver(c);ok(OverlayService.owners.size()==1,"shot owns its hide");
  Object other=new Object();OverlayService.hideForCapture(other);c.worker.drain();deliver(c);
  ok(got.equals(Arrays.asList(false))&&!c.capturing&&OverlayService.owners.size()==1&&OverlayService.owners.contains(other),"shot failure cannot restore another hide");
  OverlayService.restore(other);OverlayService.legacyHidden=true;c=new CaptureService(dir);cleanup(c);ok(OverlayService.legacyHidden,"capture service cleanup cannot release unrelated legacy hide");
  OverlayService.rejectHide=true;c=new CaptureService(dir);got=new ArrayList<>();ok(CaptureService.takeScreenshot("x",got::add),"shot accepted before hide refusal");c.worker.one();deliver(c);OverlayService.rejectHide=false;
  ok(got.equals(Arrays.asList(false))&&!c.capturing&&c.worker.q.isEmpty(),"failed hide stops the shot and clears state");
 }
 public static void main(String[] a){File d=new File(a[0]);ok(d.mkdir(),"dir");overlap(d);rejectStates(d);noFrame(d);lifecycle(d);visibilityOwnership(d);inFlightGate(d);cancelAtPublication(d);ok(PowerDetailsReader.reads>0,"saved shot is offered to the power-details reader");System.out.println("PASS actual screenshot methods: overlap, owned visibility, rejection, no frame, stop and cleanup");}
}'''
}
with tempfile.TemporaryDirectory(prefix='capture-shot-') as tmp:
 p=Path(tmp)
 for name,text in stubs.items():
  f=p/name;f.parent.mkdir(parents=True,exist_ok=True);f.write_text(text)
 javac=shutil.which('javac');java=shutil.which('java')
 if not javac or not java:raise SystemExit('JDK required')
 subprocess.run([javac,'-encoding','UTF-8','-d',str(p/'classes'),*map(str,p.rglob('*.java'))],check=True)
 subprocess.run([java,'-cp',str(p/'classes'),'ru.doublejoy.asylumhelper.ShotCallbacksTest',str(p/'scan')],check=True)
