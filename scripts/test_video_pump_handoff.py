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
 String videoCategory;List<File> savedParts=new ArrayList<>();Reader reader=new Reader();Display display=new Display();List<String> messages=new ArrayList<>();
 List<String> videoCodecs=new ArrayList<>();int videoCodecIndex;YuvFrames videoYuv;boolean videoYuvReady;long videoFeedMs,videoFeedOrigin;Prefs prefs=new Prefs();
 Prefs getSharedPreferences(String n,int m){return prefs;}
 void endVideo(boolean unused){stops++;recording=false;videoMode=false;video=null;}void toast(String m){messages.add(m);}
 File getExternalFilesDir(String key){return new File(".");}int maxParts(){return 2;}void checkPartForPlate(File f){}
''' + begin + method + '''
}
class Handler {boolean reject;ArrayDeque<Runnable> q=new ArrayDeque<>();boolean postDelayed(Runnable r,int delay){if(reject)return false;q.add(r);return true;}boolean post(Runnable r){return postDelayed(r,0);}void one(){q.remove().run();}}
class Display {Object surface;void resize(int w,int h,int dpi){}void setSurface(Object s){surface=s;}}
class Reader {Object surface=new Object();Image next;Object getSurface(){return surface;}Image acquireLatestImage(){Image i=next;next=null;return i;}}
class Image {static class Plane {java.nio.ByteBuffer b;Plane(java.nio.ByteBuffer b){this.b=b;}java.nio.ByteBuffer getBuffer(){return b;}int getRowStride(){return 16;}int getPixelStride(){return 4;}}
 boolean closed;java.nio.ByteBuffer b=java.nio.ByteBuffer.allocate(16*4);Plane[] getPlanes(){return new Plane[]{new Plane(b)};}int getWidth(){return 4;}int getHeight(){return 4;}void close(){closed=true;}}
class Prefs {Set<String> silent=new HashSet<>();Set<String> getStringSet(String k,Set<String> d){return silent.isEmpty()?d:silent;}Prefs edit(){return this;}Prefs putStringSet(String k,Set<String> v){silent=new HashSet<>(v);return this;}void apply(){}}
class VideoTimeline {static boolean belongs(Object active,Object owner,boolean recording){return recording&&active==owner;}}
class VideoDiagnostics {static void event(CaptureService c,String s,String event,String data){}}
class OverlayService {static boolean otherHide;static void restore(){otherHide=false;}static void refresh(){}}
class MainActivity {static MainActivity get(){return null;}void notifyScanDone(String s,String n){}}
class SurfaceVideoRecorder {interface Part {void accept(File file,int part);}static List<SurfaceVideoRecorder> made=new ArrayList<>();
 int pumps,events,queued;boolean fail,silent,abandoned,buffer;String name;List<Long> pts=new ArrayList<>();Object surface=new Object();
 SurfaceVideoRecorder(){}SurfaceVideoRecorder(CaptureService c,File dir,String key,int w,int h,int count,String name,boolean buffer,Part p){this.name=name;this.buffer=buffer;made.add(this);}
 Object surface(){return buffer?null:surface;}void start(){}void pump() throws Exception {pumps++;if(fail)throw new Exception("fake codec error");}int part(){return 1;}void event(String a,String b){events++;}
 boolean silentSinceStart(long now){return silent;}void abandon(String r){abandoned=true;}boolean buffered(){return buffer;}String codecName(){return name;}
 boolean queueFrame(YuvFrames f,long p){queued++;pts.add(p);return true;}}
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
  // 14.12: молчащий кодер с поверхностью → тот же кодер через буферы, попытка запоминается на устройстве.
  android.media.MediaCodecList.names=new String[]{"OMX.google.h264.encoder"};
  SystemClock.now=1000;c=new CaptureService();c.display=new Display();begin.invoke(c,"lesson_power");
  ok(c.recording&&c.videoCodecs.equals(Arrays.asList("OMX.google.h264.encoder|surface","OMX.google.h264.encoder|buffer")),"attempts "+c.videoCodecs);
  SurfaceVideoRecorder first=c.video;ok(first.name.equals("OMX.google.h264.encoder")&&!first.buffer&&c.display.surface==first.surface,"surface first");
  first.silent=true;c.worker.one();
  SurfaceVideoRecorder second=c.video;ok(first.abandoned&&second!=first&&second.buffer&&c.recording&&c.stops==0,"silent surface switches to buffer");
  ok(c.display.surface==c.reader.surface,"buffer mode keeps display on ImageReader");
  ok(c.prefs.silent.contains("OMX.google.h264.encoder|surface"),"silent attempt remembered");
  ok(c.messages.stream().anyMatch(m->m.contains("пробую")),"player told about the switch");
  Image img=new Image();c.reader.next=img;SystemClock.now=2000;c.videoYuv=new YuvFrames(4,4);c.videoFeedOrigin=2000;c.videoFeedMs=0;c.worker.one();
  ok(second.queued==1&&img.closed&&second.pumps==1,"new screen frame converted, queued, image closed");
  SystemClock.now=2050;c.worker.one();ok(second.queued==1,"no faster than BUFFER_FPS");
  SystemClock.now=2100;c.worker.one();ok(second.queued==2&&second.pts.get(1)==100_000L,"static screen: previous frame repeated, PTS "+second.pts);
  c.endVideo(false);
  CaptureService again=new CaptureService();again.display=new Display();again.prefs=c.prefs;begin.invoke(again,"heroes");
  ok(again.video.buffer&&again.videoCodecs.get(0).endsWith("|buffer"),"next recording starts with the working attempt");
  second.silent=false;
  System.out.println("PASS actual video pump scheduling: initial/recurrent queue rejection, stale owner, codec failure, silent codec → buffer");
 }
}
'''
with tempfile.TemporaryDirectory(prefix='video-pump-') as t:
 p=Path(t); f=p/'ru/doublejoy/asylumhelper/VideoPumpHandoffTest.java';f.parent.mkdir(parents=True);f.write_text(code)
 clock=p/'android/os/SystemClock.java';clock.parent.mkdir(parents=True);clock.write_text('package android.os;public class SystemClock {public static long now=1000;public static long elapsedRealtime(){return now;}}')
 media=p/'android/media';media.mkdir(parents=True)
 (media/'MediaCodecList.java').write_text('package android.media;public class MediaCodecList {public static final int REGULAR_CODECS=0;public static String[] names=new String[0];public MediaCodecList(int k){}public MediaCodecInfo[] getCodecInfos(){MediaCodecInfo[] r=new MediaCodecInfo[names.length];for(int i=0;i<r.length;i++)r[i]=new MediaCodecInfo(names[i]);return r;}}')
 (media/'MediaCodecInfo.java').write_text('package android.media;public class MediaCodecInfo {String n;MediaCodecInfo(String n){this.n=n;}public boolean isEncoder(){return true;}public String getName(){return n;}public String[] getSupportedTypes(){return new String[]{"video/avc"};}public CodecCapabilities getCapabilitiesForType(String t){return new CodecCapabilities();}public static class CodecCapabilities {public static final int COLOR_FormatSurface=0x7F000789;public int[] colorFormats={0x7F000789,19,21,0x7F420888};}}')
 for extra in ['YuvFrames.java','VideoCodecs.java']: shutil.copyfile(root/'asylum_helper_apk/src/ru/doublejoy/asylumhelper'/extra,f.parent/extra)
 subprocess.run([shutil.which('javac'),'-encoding','UTF-8','-d',str(p/'classes')]+[str(x) for x in p.rglob('*.java')],check=True)
 subprocess.run([shutil.which('java'),'-cp',str(p/'classes'),'ru.doublejoy.asylumhelper.VideoPumpHandoffTest'],check=True)
