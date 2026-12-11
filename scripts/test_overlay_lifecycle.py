#!/usr/bin/env python3
"""Actual OverlayService callback/method excerpts with deterministic Android doubles, not Android."""
from pathlib import Path
import shutil,subprocess,tempfile
ROOT=Path(__file__).resolve().parents[1]
s=(ROOT/'asylum_helper_apk/src/ru/doublejoy/asylumhelper/OverlayService.java').read_text()
def method(start):
 a=s.index(start);pos=s.index('{',a);depth=0
 for i in range(pos,len(s)):
  if s[i]=='{':depth+=1
  if s[i]=='}':
   depth-=1
   if depth==0:return s[a:i+1]
 raise ValueError(start)
finish=method('            public void onFinished(boolean clean,String msg,int saved)')
hide=method('            public boolean onOverlayHide(Object hideOwner)')
restore=method('            public void onOverlayRestore(Object hideOwner)')
frame=method('    private void captureReportFrame(Object owner, int attempt)')
release=method('    private void releaseReportHide(Object owner)')
fail=method('    private void failReportCapture(Object owner)')
start=method('    private void captureReport()')
files={
'android/os/Looper.java':'package android.os;public class Looper {public static Looper getMainLooper(){return new Looper();}}',
'android/os/Handler.java':'package android.os;public class Handler {public Handler(Looper l){}public boolean post(Runnable r){r.run();return true;}}',
'android/graphics/Bitmap.java':'''package android.graphics;import java.io.*;public class Bitmap {public boolean recycled;public void recycle(){recycled=true;}public int getWidth(){return 2;}public int getHeight(){return 2;}public enum CompressFormat{JPEG}public boolean compress(CompressFormat f,int q,OutputStream out){return true;}}''',
'android/widget/Toast.java':'''package android.widget;public class Toast {public static final int LENGTH_LONG=1,LENGTH_SHORT=0;public static Toast makeText(Object c,String s,int len){return new Toast();}public void show(){}}''',
'ru/doublejoy/asylumhelper/OverlayService.java':'''package ru.doublejoy.asylumhelper;
import android.widget.Toast;import java.io.*;
public class OverlayService {
 static OverlayService instance;Root root=new Root();int renders;void render(){renders++;}boolean reportCaptureBusy;Object reportHideOwner;Runnable reportHideTimeout;HeroInspectorRunner cnnInspector;File getFilesDir(){return new File(".");}
 static void restore(){if(instance!=null)instance.root.visible=true;}static void hideForCapture(){if(instance!=null)instance.root.visible=false;}
 static boolean hideForCapture(Object o){if(instance==null)return true;instance.root.visible=false;instance.hiddenOwner=o;return true;}static void restore(Object o){if(instance!=null&&instance.hiddenOwner==o){instance.hiddenOwner=null;instance.root.visible=true;}}Object hiddenOwner;
 String inspectChartCandidates(byte[] b){return "test";}
 interface Finish {void onFinished(boolean clean,String msg,int saved);boolean onOverlayHide(Object owner);void onOverlayRestore(Object owner);}
 Finish listener(HeroInspectorRunner[] owner){return new Finish(){
''' + finish + hide + restore + '''
 };}
''' + frame + release + fail + start + '''
 static class Root {boolean visible;boolean reject;int acceptBeforeReject=-1;long now;static class Task{Runnable r;long at;Task(Runnable r,long at){this.r=r;this.at=at;}}java.util.List<Task> tasks=new java.util.ArrayList<>();boolean postDelayed(Runnable r,int delay){if(reject||acceptBeforeReject==0)return false;if(acceptBeforeReject>0)acceptBeforeReject--;tasks.add(new Task(r,now+delay));return true;}void removeCallbacks(Runnable r){tasks.removeIf(t->t.r==r);}void one(){if(tasks.isEmpty())throw new AssertionError("empty queue");Task first=java.util.Collections.min(tasks,java.util.Comparator.comparingLong(t->t.at));tasks.remove(first);now=first.at;first.r.run();}void advance(long delay){long end=now+delay;while(!tasks.isEmpty()){Task first=java.util.Collections.min(tasks,java.util.Comparator.comparingLong(t->t.at));if(first.at>end)break;one();}now=end;}}
 void frame(int attempt){reportHideOwner=new Object();hideForCapture(reportHideOwner);captureReportFrame(reportHideOwner,attempt);}void beginReport(){captureReport();}void staleFrame(){captureReportFrame(reportHideOwner,0);}
}
class HeroInspectorRunner {}
class CaptureService {interface FrameDone{void done(android.graphics.Bitmap b);}static FrameDone pending;static boolean grabReportFrame(FrameDone cb){pending=cb;return true;}static boolean isReady(){return true;}static boolean isVideoMode(){return false;}}
class DecisionReportStore {DecisionReportStore(File f){}String createActiveSession(){return "x";}int begin(String s,byte[] j,int w,int h,String seen,String decision,String action,String target){return 1;}void finish(String s,int n,String a,byte[] b,String v,String d){}void closeSession(String s)throws IOException{}}
''',
'ru/doublejoy/asylumhelper/OverlayLifecycleTest.java':'''package ru.doublejoy.asylumhelper;
class OverlayLifecycleTest {
 static void ok(boolean b,String msg){if(!b)throw new AssertionError(msg);}
 public static void main(String[] args){
  OverlayService old=new OverlayService(),current=new OverlayService();OverlayService.instance=old;HeroInspectorRunner runner=new HeroInspectorRunner();old.cnnInspector=runner;
  OverlayService.Finish done=old.listener(new HeroInspectorRunner[]{runner});Object token=new Object();OverlayService.instance=current;current.root.visible=false;
  done.onOverlayRestore(token);ok(!current.root.visible,"old inspector restore must not affect new overlay");
  current.root.visible=true;done.onOverlayHide(token);ok(current.root.visible,"old inspector hide must not affect new overlay");
  current.root.visible=false;done.onFinished(false,"old",0);ok(!current.root.visible,"old inspector finish must not restore new overlay");
  OverlayService.instance=old;old.cnnInspector=runner;done.onOverlayHide(token);ok(!old.root.visible,"live inspector may hide own overlay");done.onOverlayRestore(token);ok(old.root.visible,"live inspector may restore own overlay");
  old.cnnInspector=new HeroInspectorRunner();old.root.visible=false;done.onFinished(false,"stale runner",0);ok(!old.root.visible&&old.cnnInspector!=null,"stale runner cannot end new runner in same overlay");
  HeroInspectorRunner live=old.cnnInspector;old.listener(new HeroInspectorRunner[]{live}).onFinished(true,"live",1);ok(!old.root.visible&&old.cnnInspector==null,"completion does not blindly show unrelated hidden window");\n  ok(old.renders==1&&current.renders==0,\"live completion redraws its own overlay (run bar removed); stale/replaced callbacks do not: old=\"+old.renders+\" current=\"+current.renders);
  OverlayService.instance=old;old.reportHideOwner=new Object();OverlayService.instance=current;current.root.visible=false;old.staleFrame();ok(!current.root.visible,"old queued report frame must not restore replacement overlay");
  OverlayService.instance=old;old.frame(0);android.graphics.Bitmap b=new android.graphics.Bitmap();OverlayService.instance=current;current.root.visible=false;CaptureService.pending.done(b);
  ok(b.recycled,"stale callback releases bitmap");ok(!current.root.visible,"old frame callback must not restore replacement overlay");
  current.reportCaptureBusy=true;current.frame(3);CaptureService.pending.done(null);ok(current.root.visible&&!current.reportCaptureBusy,"current failed capture restores and clears busy state");
  current.root.reject=true;current.beginReport();ok(current.root.visible&&!current.reportCaptureBusy&&current.reportHideOwner==null,"rejected initial delay releases owner");
  current.root.reject=false;current.beginReport();current.root.one();current.root.reject=true;CaptureService.pending.done(null);ok(current.root.visible&&!current.reportCaptureBusy&&current.reportHideOwner==null,"rejected retry releases owner");
  current.root.reject=false;current.root.acceptBeforeReject=1;current.beginReport();ok(current.root.visible&&!current.reportCaptureBusy&&current.reportHideOwner==null&&current.root.tasks.isEmpty(),"rejected frame delay cancels watchdog and releases hide");current.root.acceptBeforeReject=-1;
  current.root.reject=false;current.beginReport();current.root.one();CaptureService.FrameDone late=CaptureService.pending;current.root.advance(16000);ok(current.root.visible&&!current.reportCaptureBusy,"hung report frame eventually releases its own hide");
  current.beginReport();ok(!current.root.visible&&current.reportCaptureBusy,"new report owns its hide");android.graphics.Bitmap delayed=new android.graphics.Bitmap();late.done(delayed);ok(delayed.recycled&&!current.root.visible&&current.reportCaptureBusy,"old late report callback cannot affect new report");
  System.out.println("PASS actual overlay callbacks: stale instance cannot restore newer overlay; bitmap recycled");
 }
}'''
}
with tempfile.TemporaryDirectory(prefix='overlay-lifecycle-') as tmp:
 p=Path(tmp)
 for name,text in files.items():
  f=p/name;f.parent.mkdir(parents=True,exist_ok=True);f.write_text(text)
 subprocess.run([shutil.which('javac'),'-encoding','UTF-8','-d',str(p/'classes'),*map(str,p.rglob('*.java'))],check=True)
 subprocess.run([shutil.which('java'),'-cp',str(p/'classes'),'ru.doublejoy.asylumhelper.OverlayLifecycleTest'],check=True)
