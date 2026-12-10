#!/usr/bin/env python3
"""Actual legacy capture methods with fake main/capture queues and overlay owners, not Android."""
from pathlib import Path
import shutil,subprocess,tempfile
root=Path(__file__).resolve().parents[1]
s=(root/'asylum_helper_apk/src/ru/doublejoy/asylumhelper/AutoRoute.java').read_text()
s=s[s.index('    static final class HeroSweep {'):]
def method(start):
 a=s.index(start);p=s.index('{',a);n=0
 for i in range(p,len(s)):
  if s[i]=='{':n+=1
  elif s[i]=='}':
   n-=1
   if n==0:return s[a:i+1]
 raise ValueError(start)
methods='\n'.join(method(x) for x in ['        boolean start()', '        private Object beginFrameHide()', '        private void endFrameHide(Object owner)', '        void stop(String why)', '        private void grab()', '        private void verifiedTab(int index, String shotKey, Runnable next)'])
code='''package ru.doublejoy.asylumhelper;
import java.util.*;import android.graphics.Bitmap;
class Legacy {boolean stopped,needPanelTop;long startedAt;int token,tries,landingState;final Object hideLock=new Object();Object activeHide;Bitmap frame;Handler main=new Handler();Db db=new Db();Listener listener=new Listener();static final String GAME="game";
 void recycleFrame(){if(frame!=null){frame.recycle();frame=null;}}boolean expired(){return false;}void finish(String s){stop(s);}void land(){}void panelTop(){}void settle(){}String status(){return "test";}void tap(float x,float y,Runnable done){done.run();}
 void capture(){grab();}void tab(){verifiedTab(1,null,()->{});}
''' + methods + '''}
class Handler {boolean reject;ArrayDeque<Runnable> q=new ArrayDeque<>();boolean postDelayed(Runnable r,long t){if(reject)return false;q.add(r);return true;}void one(){q.remove().run();}}
class Db{void addChange(String s){}}class Listener{void ended(String s){}}
class AutoTapService {static boolean enabled(){return true;}static String foreground(){return "game";}}
class HeroScreen {static boolean helperOverlay(Bitmap b){return false;}static int[][] tabs(Bitmap b){return new int[][]{{1,2},{3,4},{5,6}};}static int active(Bitmap b,int[][] t){return 0;}}
class ErrorPlate {static boolean detect(Bitmap b){return false;}}
class OverlayService {static boolean reject;static Set<Object> owners=Collections.newSetFromMap(new IdentityHashMap<>());static boolean hideForCapture(Object o){if(reject)return false;owners.add(o);return true;}static void restore(Object o){owners.remove(o);}}
class CaptureService {static boolean isRecording(){return false;}interface Done{void done(Bitmap b);}interface Shot{void done(boolean b);}static boolean accept=true;static Done callback;static boolean grabFrame(Done d){if(!accept)return false;callback=d;return true;}static boolean saveVerifiedFrame(Bitmap b,String s,Shot d){return false;}}
class LegacyVisibilityTest {
 static void ok(boolean b,String s){if(!b)throw new AssertionError(s);}static void reset(){OverlayService.owners.clear();OverlayService.reject=false;CaptureService.accept=true;CaptureService.callback=null;}
 public static void main(String[]args){
  reset();Legacy first=new Legacy();first.main.reject=true;ok(!first.start()&&first.stopped,"rejected initial hero sweep must not report start");
  reset();first=new Legacy();first.main.reject=true;first.capture();ok(first.stopped&&OverlayService.owners.isEmpty(),"rejected 300ms handoff stops and releases");
  reset();first=new Legacy();first.capture();first.main.one();ok(CaptureService.callback!=null&&OverlayService.owners.size()==1,"frame pending owns hidden window");first.stop("cancel");ok(OverlayService.owners.isEmpty(),"stop releases own hide before callback");Object newer=new Object();OverlayService.hideForCapture(newer);CaptureService.callback.done(new Bitmap());ok(OverlayService.owners.contains(newer),"late old callback cannot restore new hide");
  reset();first=new Legacy();CaptureService.accept=false;first.capture();first.main.one();ok(first.stopped&&OverlayService.owners.isEmpty(),"rejected capture releases and stops");
  reset();first=new Legacy();OverlayService.reject=true;first.capture();ok(first.stopped&&OverlayService.owners.isEmpty(),"failed hide stops without capture");
  reset();first=new Legacy();first.frame=new Bitmap();first.tab();first.main.one();ok(OverlayService.owners.size()==1,"tab verification owns hide");first.main.one();first.stop("cancel");newer=new Object();OverlayService.hideForCapture(newer);CaptureService.callback.done(new Bitmap());ok(OverlayService.owners.contains(newer),"late tab verification callback cannot release newer hide");
  System.out.println("PASS actual legacy frame and tab visibility: ownership, stop and queue rejection");
 }
}
'''
with tempfile.TemporaryDirectory(prefix='legacy-visibility-') as t:
 p=Path(t);f=p/'ru/doublejoy/asylumhelper/LegacyVisibilityTest.java';f.parent.mkdir(parents=True);f.write_text(code)
 bm=p/'android/graphics/Bitmap.java';bm.parent.mkdir(parents=True);bm.write_text('package android.graphics;public class Bitmap {public int getWidth(){return 720;}public boolean isRecycled(){return false;}public void recycle(){}}')
 subprocess.run([shutil.which('javac'),'-encoding','UTF-8','-d',str(p/'classes'),str(f),str(bm)],check=True)
 subprocess.run([shutil.which('java'),'-cp',str(p/'classes'),'ru.doublejoy.asylumhelper.LegacyVisibilityTest'],check=True)
