#!/usr/bin/env python3
"""Exercise actual endVideo against another operation's hidden overlay (JVM doubles)."""
from pathlib import Path
import shutil, subprocess, tempfile
root=Path(__file__).resolve().parents[1]
s=(root/'asylum_helper_apk/src/ru/doublejoy/asylumhelper/CaptureService.java').read_text()
a=s.index('    private void endVideo(boolean unused)');b=s.index('    /** 03.12',a)
end=s[a:b]
code='''package ru.doublejoy.asylumhelper;
import java.io.*;import java.util.*;
class CaptureService {
 boolean videoMode=true,recording=true,closing;SurfaceVideoRecorder video=new SurfaceVideoRecorder();
 List<File> savedParts=new ArrayList<>();String videoCategory="heroes";
 Handler drain=null,worker=new Handler();int drainsPending;static boolean stopRequested;
 long recordingElapsedSeconds(){return 1;}void restoreReaderSurface(){SurfaceVideoRecorder.order.add("reader");}void toast(String s){}void checkRecordedLength(long s){}
 void stop(){endVideo(false);}
''' + end + '''
}
class SurfaceVideoRecorder {static List<String> order=new ArrayList<>();boolean finish(String why){order.add("finish");return true;}}
class Handler {boolean queue;java.util.ArrayDeque<Runnable> q=new java.util.ArrayDeque<>();boolean post(Runnable r){if(queue)q.add(r);else r.run();return true;}}
class OverlayService {static boolean otherHide;static int renders;static void restore(){otherHide=false;renders++;}static void refresh(){renders++;}}
class VideoVisibilityOwnershipTest {public static void main(String[]args){
 OverlayService.otherHide=true;new CaptureService().stop();
 if(!OverlayService.otherHide)throw new AssertionError("video stop released another operation's hide");
 if(OverlayService.renders<1)throw new AssertionError("video controls must refresh");
 // 16.12: «Стоп» не ждёт слива последнего куска; экран отключается от кодера ДО конца потока.
 CaptureService c=new CaptureService();c.drain=new Handler();c.drain.queue=true;SurfaceVideoRecorder.order.clear();c.stop();
 if(c.recording||c.videoMode||c.video!=null||c.drainsPending!=1||c.drain.q.size()!=1)throw new AssertionError("stop must return at once, last segment drains on its own thread");
 if(!SurfaceVideoRecorder.order.equals(Arrays.asList("reader")))throw new AssertionError("display detached before finish "+SurfaceVideoRecorder.order);
 c.drain.q.remove().run();
 if(!SurfaceVideoRecorder.order.equals(Arrays.asList("reader","finish"))||c.drainsPending!=0)throw new AssertionError("drained after detach "+SurfaceVideoRecorder.order);
 System.out.println("PASS actual video stop: refresh does not release another operation's hide");
}}
'''
with tempfile.TemporaryDirectory(prefix='video-visibility-') as t:
 p=Path(t);f=p/'ru/doublejoy/asylumhelper/Test.java';f.parent.mkdir(parents=True);f.write_text(code)
 subprocess.run([shutil.which('javac'),'-encoding','UTF-8','-d',str(p/'classes'),str(f)],check=True)
 subprocess.run([shutil.which('java'),'-cp',str(p/'classes'),'ru.doublejoy.asylumhelper.VideoVisibilityOwnershipTest'],check=True)
