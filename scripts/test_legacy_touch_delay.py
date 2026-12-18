#!/usr/bin/env python3
"""Actual legacy HeroSweep tap method on JVM stubs; no Android device/game."""
from pathlib import Path
import shutil,subprocess,tempfile
r=Path(__file__).resolve().parents[1]
s=(r/'asylum_helper_apk/src/ru/doublejoy/asylumhelper/AutoRoute.java').read_text()
def method(start):
 a=s.index(start);pos=s.index('{',a);depth=0
 for i in range(pos,len(s)):
  if s[i]=='{':depth+=1
  elif s[i]=='}':
   depth-=1
   if not depth:return s[a:i+1]
 raise ValueError(start)
tap=method('        private void tap(float fx, float fy, Runnable then)')
mini_name=method('        private String miniName(long time, int step)')
files={
'android/content/Context.java':'package android.content;public class Context {public static final String WINDOW_SERVICE="window";public Object getSystemService(String s){return new android.view.WindowManager();}}',
'android/view/WindowManager.java':'package android.view;public class WindowManager {}',
'android/util/DisplayMetrics.java':'package android.util;public class DisplayMetrics {public int widthPixels=720,heightPixels=1280;}',
'ru/doublejoy/asylumhelper/LegacyTouchTest.java':'''package ru.doublejoy.asylumhelper;
import android.content.Context;import android.view.WindowManager;
class LegacyTouchTest {
 static void ok(boolean b,String s){if(!b)throw new AssertionError(s);}
 public static void main(String[] args){Legacy sweep=new Legacy();sweep.main.reject=true;sweep.run();ok(!OverlayService.pass&&sweep.stopped&&AutoTapService.count==0,"rejected post must stop and release overlay");Legacy next=new Legacy();ok(!sweep.name(123,1).equals(next.name(123,1)),"two legacy runs with identical time and step need different mini names");System.out.println("PASS actual legacy tap and mini name: rejected main-queue handoff; independent run names");}
}
class Legacy {
 boolean stopped;final String miniRunId=java.util.UUID.randomUUID().toString().replace("-","");android.content.Context c=new android.content.Context();Handler main=new Handler();Db db=new Db();static final String GAME="game";
 static android.util.DisplayMetrics real(android.view.WindowManager wm){return new android.util.DisplayMetrics();}String phase(){return "test";}void stop(String s){stopped=true;}void run(){tap(.2f,.3f,()->{});}String name(long t,int n){return miniName(t,n);}
''' + tap + mini_name + '''}
class Handler{boolean reject;boolean postDelayed(Runnable r,long t){return !reject;}}
class Db{void addTap(String s){}}
class OverlayService{static boolean pass;static Object owner;static void passTouches(boolean b,Object o){if(b){owner=o;pass=true;}else if(owner==o){owner=null;pass=false;}}}
class AutoTapService{static int count;static String foreground(){return "game";}interface Done{void done(boolean b);}static boolean gesture(float a,float b,float c,float d,long ms,Done cb){count++;cb.done(true);return true;}}
'''
}
with tempfile.TemporaryDirectory(prefix='legacy-touch-') as t:
 p=Path(t)
 for name,text in files.items():
  f=p/name;f.parent.mkdir(parents=True,exist_ok=True);f.write_text(text)
 subprocess.run([shutil.which('javac'),'-encoding','UTF-8','-d',str(p/'classes'),*map(str,p.rglob('*.java'))],check=True)
 subprocess.run([shutil.which('java'),'-cp',str(p/'classes'),'ru.doublejoy.asylumhelper.LegacyTouchTest'],check=True)
