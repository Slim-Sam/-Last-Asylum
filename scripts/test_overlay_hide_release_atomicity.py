#!/usr/bin/env python3
"""Artificial UI-hide/background-release interleaving on extracted real methods, not Android."""
from pathlib import Path
import shutil,subprocess,tempfile
root=Path(__file__).resolve().parents[1]
s=(root/'asylum_helper_apk/src/ru/doublejoy/asylumhelper/OverlayService.java').read_text()
methods=s[s.index('    public static boolean hideForCapture(final Object owner)'):s.index('    @Override public void onDestroy()')]
needle='CaptureVisibilityGuard.begin(barrier);'
assert methods.count(needle)==1
methods=methods.replace(needle,needle+' Hooks.pauseAfterBegin();')
files={
'android/os/Looper.java':'package android.os;public class Looper {static final Looper M=new Looper();public static Looper myLooper(){return M;}public static Looper getMainLooper(){return M;}}',
'android/os/Handler.java':'package android.os;public class Handler {public Handler(Looper l){}public boolean post(Runnable r){r.run();return true;}}',
'android/view/View.java':'package android.view;public class View {public static final int VISIBLE=0,INVISIBLE=4;}',
'ru/doublejoy/asylumhelper/CaptureVisibilityGuard.java':(root/'asylum_helper_apk/src/ru/doublejoy/asylumhelper/CaptureVisibilityGuard.java').read_text(),
'ru/doublejoy/asylumhelper/Test.java':'''package ru.doublejoy.asylumhelper;
import android.view.View;import java.util.*;import java.util.concurrent.*;
class Hooks {static CountDownLatch entered=new CountDownLatch(1),resume=new CountDownLatch(1);static void pauseAfterBegin(){entered.countDown();try{if(!resume.await(5,TimeUnit.SECONDS))throw new AssertionError("hide not resumed");}catch(InterruptedException e){throw new RuntimeException(e);}}}
class OverlayService {static OverlayService instance;final java.util.concurrent.atomic.AtomicLong visibilityEpoch=new java.util.concurrent.atomic.AtomicLong();static final Object visibilityLock=new Object();static final java.util.Map<Object,Object> processVisibilityOwners=new java.util.IdentityHashMap<Object,Object>();final Set<Object> visibilityOwners=Collections.newSetFromMap(new IdentityHashMap<Object,Boolean>());Root root=new Root();void render(){}
''' + methods + '''
 static class Root {volatile int visibility=View.VISIBLE;Queue<Runnable> q=new ConcurrentLinkedQueue<>();void setVisibility(int v){visibility=v;}boolean post(Runnable r){q.add(r);return true;}void flush(){Runnable r;while((r=q.poll())!=null)r.run();}}
}
class HideReleaseAtomicityTest {public static void main(String[]a)throws Exception{
 OverlayService s=new OverlayService();OverlayService.instance=s;Object owner=new Object();CountDownLatch releaseStarted=new CountDownLatch(1),releaseDone=new CountDownLatch(1);
 Thread hide=new Thread(()->{if(!OverlayService.hideForCapture(owner))throw new AssertionError("hide rejected");});hide.start();if(!Hooks.entered.await(5,TimeUnit.SECONDS))throw new AssertionError("hide did not reach injected interleaving");
 Thread release=new Thread(()->{releaseStarted.countDown();OverlayService.restore(owner);releaseDone.countDown();});release.start();if(!releaseStarted.await(5,TimeUnit.SECONDS))throw new AssertionError("release not started");
 // Give an unlocked release an opportunity to complete before hide continues;
 // if it is correctly locked, it waits until the hide finishes instead.
 releaseDone.await(400,TimeUnit.MILLISECONDS);Hooks.resume.countDown();hide.join(5000);release.join(5000);
 if(hide.isAlive()||release.isAlive())throw new AssertionError("deadlocked ownership");s.root.flush();
 if(s.root.visibility!=View.VISIBLE||CaptureVisibilityGuard.busy()||!s.visibilityOwners.isEmpty())throw new AssertionError("release raced hide and left an unowned hidden window");
 System.out.println("PASS actual hide/release: injected interleaving serializes ownership and visibility");}}
'''
}
with tempfile.TemporaryDirectory(prefix='hide-release-atomicity-') as t:
 p=Path(t)
 for name,text in files.items():
  f=p/name;f.parent.mkdir(parents=True,exist_ok=True);f.write_text(text)
 subprocess.run([shutil.which('javac'),'-encoding','UTF-8','-d',str(p/'classes'),*map(str,p.rglob('*.java'))],check=True)
 subprocess.run([shutil.which('java'),'-cp',str(p/'classes'),'ru.doublejoy.asylumhelper.HideReleaseAtomicityTest'],check=True)
