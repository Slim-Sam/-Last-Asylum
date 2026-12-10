#!/usr/bin/env python3
"""Actual OverlayService touch ownership methods on deterministic JVM/Android stubs."""
from pathlib import Path
import shutil,subprocess,tempfile
root=Path(__file__).resolve().parents[1]
s=(root/'asylum_helper_apk/src/ru/doublejoy/asylumhelper/OverlayService.java').read_text()
part=s[s.index('    public static void passTouches('):s.index('    /** Update controls without releasing')]
files={
'android/os/Looper.java':'''package android.os;public class Looper {static Looper main=new Looper();public static boolean onMain=true;public static Looper myLooper(){return onMain?main:new Looper();}public static Looper getMainLooper(){return main;}}''',
'android/os/Handler.java':'''package android.os;public class Handler {public static java.util.ArrayDeque<Runnable> q=new java.util.ArrayDeque<>();public Handler(Looper l){}public boolean post(Runnable r){q.add(r);return true;}public static void flush(){Looper.onMain=true;while(!q.isEmpty())q.remove().run();}}''',
'android/view/WindowManager.java':'''package android.view;public class WindowManager {public int updates;public void updateViewLayout(Object root,LayoutParams lp){updates++;}public static class LayoutParams{public static final int FLAG_NOT_TOUCHABLE=16;public int flags;}}''',
'ru/doublejoy/asylumhelper/OverlayService.java':'''package ru.doublejoy.asylumhelper;
import android.view.WindowManager;
public class OverlayService {static volatile OverlayService instance;Object root=new Object();WindowManager wm=new WindowManager();WindowManager.LayoutParams lp=new WindowManager.LayoutParams();Object touchOwner;
''' + part + '''}
''',
'ru/doublejoy/asylumhelper/TouchOwnershipTest.java':'''package ru.doublejoy.asylumhelper;
import android.os.*;import android.view.WindowManager;
class TouchOwnershipTest {
 static void ok(boolean b,String why){if(!b)throw new AssertionError(why);}static boolean pass(OverlayService s){return (s.lp.flags&WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)!=0;}
 public static void main(String[] args){
  OverlayService a=new OverlayService();OverlayService.instance=a;Object old=new Object(),next=new Object();
  OverlayService.passTouches(true,old);ok(pass(a),"old owner acquires");OverlayService.passTouches(true,next);OverlayService.passTouches(false,old);
  ok(pass(a)&&a.touchOwner==next,"old release cannot cancel newer owner");OverlayService.passTouches(false,next);ok(!pass(a)&&a.touchOwner==null,"new owner releases");
  OverlayService.passTouches(true,old);OverlayService.passTouches(false,old);OverlayService.passTouches(false,old);ok(!pass(a),"duplicate release harmless");
  OverlayService.passTouches(true,next);OverlayService.passTouches(false,null);ok(pass(a),"null cannot release owner");
  Looper.onMain=false;OverlayService.passTouches(false,next);OverlayService b=new OverlayService();OverlayService.instance=b;
  Looper.onMain=true;OverlayService.passTouches(true,old);Handler.flush();ok(pass(b)&&b.touchOwner==old,"queued release for old service cannot affect new service");
  Looper.onMain=false;OverlayService.passTouches(true,next);OverlayService c=new OverlayService();OverlayService.instance=c;Handler.flush();ok(!pass(c),"queued acquisition for old service cannot affect new service");
  OverlayService.passTouches(true,next);Looper.onMain=false;OverlayService.passTouches(false,next);ok(pass(c),"release waits for main");Handler.flush();ok(!pass(c),"main applies correct release");
  System.out.println("PASS actual touch ownership: stale releases, replacement service, UI queue, duplicate and null");
 }
}'''
}
with tempfile.TemporaryDirectory(prefix='touch-ownership-') as tmp:
 p=Path(tmp)
 for name,text in files.items():
  f=p/name;f.parent.mkdir(parents=True,exist_ok=True);f.write_text(text)
 subprocess.run([shutil.which('javac'),'-encoding','UTF-8','-d',str(p/'classes'),*map(str,p.rglob('*.java'))],check=True)
 subprocess.run([shutil.which('java'),'-cp',str(p/'classes'),'ru.doublejoy.asylumhelper.TouchOwnershipTest'],check=True)
