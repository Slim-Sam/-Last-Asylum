#!/usr/bin/env python3
"""Actual CaptureService pump scheduling with deterministic queues; no Android codec."""
from pathlib import Path
import shutil, subprocess, tempfile
root = Path(__file__).resolve().parents[1]
s = (root/'asylum_helper_apk/src/ru/doublejoy/asylumhelper/CaptureService.java').read_text()
begin=s[s.index('    private void beginVideo(String key)'):s.index('    private void scheduleVideoPump(final SurfaceVideoRecorder owner)')]
a=s.index('    private void scheduleVideoPump(final SurfaceVideoRecorder owner)')
b=s.index('    /** Возвращает виртуальный экран',a)
method=s[a:b]
code='''package ru.doublejoy.asylumhelper;
import java.util.*;import java.io.*;import android.os.SystemClock;
class CaptureService {
 Handler worker=new Handler(),main=new Handler();SurfaceVideoRecorder video;boolean recording,closing,capturing,videoMode;int videoPart,stops,width=720,height=1280,videoW,videoH,density=320;long videoStartedMs,videoStartedElapsed;
 String videoCategory;List<File> savedParts=new ArrayList<>();Object reader=new Object();Display display=new Display();List<String> messages=new ArrayList<>();
 void endVideo(boolean unused){stops++;recording=false;videoMode=false;video=null;}void toast(String m){messages.add(m);}
 File getExternalFilesDir(String key){return new File(".");}int maxParts(){return 2;}void checkPartForPlate(File f){}
''' + begin + method + '''
}
class Handler {boolean reject;ArrayDeque<Runnable> q=new ArrayDeque<>();boolean postDelayed(Runnable r,int delay){if(reject)return false;q.add(r);return true;}boolean post(Runnable r){return postDelayed(r,0);}void one(){q.remove().run();}}
class Display {void resize(int w,int h,int dpi){}void setSurface(Object s){}}
class VideoTimeline {static boolean belongs(Object active,Object owner,boolean recording){return recording&&active==owner;}}
class VideoDiagnostics {static void event(CaptureService c,String s,String event,String data){}}
class OverlayService {static boolean otherHide;static void restore(){otherHide=false;}static void refresh(){}}
class MainActivity {static MainActivity get(){return null;}void notifyScanDone(String s,String n){}}
class SurfaceVideoRecorder {interface Part {void accept(File file,int part);}int pumps,events;boolean fail;SurfaceVideoRecorder(){}SurfaceVideoRecorder(CaptureService c,File dir,String key,int w,int h,int count,Part p){}Object surface(){return new Object();}void start(){}void pump() throws Exception {pumps++;if(fail)throw new Exception("fake codec error");}int part(){return 1;}void event(String a,String b){events++;}}
class VideoPumpHandoffTest {
 static void ok(boolean b,String m){if(!b)throw new AssertionError(m);}
 static void schedule(CaptureService c,SurfaceVideoRecorder o)throws Exception{java.lang.reflect.Method m=CaptureService.class.getDeclaredMethod("scheduleVideoPump",SurfaceVideoRecorder.class);m.setAccessible(true);m.invoke(c,o);}
 static CaptureService start(SurfaceVideoRecorder r){CaptureService c=new CaptureService();c.video=r;c.recording=true;return c;}
 public static void main(String[] args)throws Exception {
  OverlayService.otherHide=true;CaptureService overlap=new CaptureService();java.lang.reflect.Method overlapBegin=CaptureService.class.getDeclaredMethod("beginVideo",String.class);overlapBegin.setAccessible(true);overlapBegin.invoke(overlap,"heroes");
  ok(OverlayService.otherHide,"video start cannot release a different operation's hidden overlay");
  SurfaceVideoRecorder a=new SurfaceVideoRecorder();CaptureService c=start(a);c.worker.reject=true;schedule(c,a);
  ok(!c.recording&&c.stops==1&&a.events>0&&!c.messages.isEmpty(),"initial rejection must stop recording, log and warn");
  c=new CaptureService();c.worker.reject=true;java.lang.reflect.Method begin=CaptureService.class.getDeclaredMethod("beginVideo",String.class);begin.setAccessible(true);begin.invoke(c,"heroes");
  ok(!c.recording&&c.stops==1&&c.messages.stream().noneMatch(m->m.contains("непрерывная запись")),"begin must not claim recording started after failed scheduling");
  a=new SurfaceVideoRecorder();c=start(a);schedule(c,a);c.worker.reject=true;c.worker.one();
  ok(a.pumps==1&&!c.recording&&c.stops==1&&a.events>0,"recurring rejection must stop, not claim recording");
  a=new SurfaceVideoRecorder();c=start(a);schedule(c,a);SurfaceVideoRecorder newer=new SurfaceVideoRecorder();c.video=newer;c.worker.one();
  ok(c.recording&&c.stops==0&&a.pumps==0&&c.video==newer,"stale scheduled task does not stop a newer recording");
  c.worker.reject=true;schedule(c,a);ok(c.recording&&c.stops==0&&c.video==newer,"stale owner's rejected handoff cannot stop a newer recording");
  a=new SurfaceVideoRecorder();c=start(a);a.fail=true;schedule(c,a);c.worker.one();
  ok(!c.recording&&c.stops==1&&a.events==1,"pump failure still stops and logs");
  System.out.println("PASS actual video pump scheduling: initial/recurrent queue rejection, stale owner, codec failure");
 }
}
'''
with tempfile.TemporaryDirectory(prefix='video-pump-') as t:
 p=Path(t); f=p/'ru/doublejoy/asylumhelper/VideoPumpHandoffTest.java';f.parent.mkdir(parents=True);f.write_text(code)
 clock=p/'android/os/SystemClock.java';clock.parent.mkdir(parents=True);clock.write_text('package android.os;public class SystemClock {public static long elapsedRealtime(){return 1000;}}')
 subprocess.run([shutil.which('javac'),'-encoding','UTF-8','-d',str(p/'classes'),str(f),str(clock)],check=True)
 subprocess.run([shutil.which('java'),'-cp',str(p/'classes'),'ru.doublejoy.asylumhelper.VideoPumpHandoffTest'],check=True)
