#!/usr/bin/env python3
"""Actual visibility methods + deterministic UI queues; no Android execution."""
from pathlib import Path
import shutil,subprocess,tempfile
root=Path(__file__).resolve().parents[1]
s=(root/'asylum_helper_apk/src/ru/doublejoy/asylumhelper/OverlayService.java').read_text()
methods=s[s.index('    static int hideInstallVisibility('):s.index('    @Override public void onDestroy()')]
files={
'ru/doublejoy/asylumhelper/CaptureVisibilityGuard.java':(root/'asylum_helper_apk/src/ru/doublejoy/asylumhelper/CaptureVisibilityGuard.java').read_text(),
'android/os/Looper.java':'package android.os;public class Looper {static final Looper MAIN=new Looper();public static boolean onMain=true;public static Looper myLooper(){return onMain?MAIN:new Looper();}public static Looper getMainLooper(){return MAIN;}}',
'android/os/Handler.java':'package android.os;public class Handler {static java.util.ArrayDeque<Runnable> q=new java.util.ArrayDeque<>();public Handler(Looper l){}public boolean post(Runnable r){q.add(r);return true;}public static void flush(){Looper.onMain=true;while(!q.isEmpty())q.remove().run();}}',
'android/view/View.java':'package android.view;public class View {public static final int VISIBLE=0,INVISIBLE=4;}',
'ru/doublejoy/asylumhelper/OverlayService.java':'''package ru.doublejoy.asylumhelper;
import android.view.View;import java.util.*;
class OverlayService {static OverlayService instance;final java.util.concurrent.atomic.AtomicLong visibilityEpoch=new java.util.concurrent.atomic.AtomicLong();static final Object visibilityLock=new Object();static final java.util.Map<Object,Object> processVisibilityOwners=new java.util.IdentityHashMap<Object,Object>();static final Object externalVisibilityLock=new Object();static final java.util.Map<String,Object> installVisibilityOwners=new java.util.HashMap<>();final java.util.Set<Object> visibilityOwners=java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Object,Boolean>());Root root=new Root();int renders;void render(){renders++;}
''' + methods + '''
 static class Root {int visibility=View.VISIBLE;boolean reject,failSet;ArrayDeque<Runnable> q=new ArrayDeque<>();void setVisibility(int v){if(failSet)throw new IllegalStateException("test failure");visibility=v;}boolean post(Runnable r){if(reject)return false;q.add(r);return true;}void flush(){while(!q.isEmpty())q.remove().run();}}
}''',
'ru/doublejoy/asylumhelper/VisibilityOwnershipTest.java':'''package ru.doublejoy.asylumhelper;
import android.view.View;import android.os.*;
class VisibilityOwnershipTest {static void ok(boolean b,String m){if(!b)throw new AssertionError(m);}static boolean hidden(OverlayService s){return s.root.visibility==View.INVISIBLE;}
 public static void main(String[]a){OverlayService.instance=null;Object absent=new Object();ok(OverlayService.hideForCapture(absent),"hide without overlay accepted");ok(CaptureVisibilityGuard.busy(),"hide without overlay blocks startup until its owner releases");OverlayService.restore(absent);ok(!CaptureVisibilityGuard.busy(),"owner releases startup guard without overlay");OverlayService.instance=null;Looper.onMain=false;ok(OverlayService.hideInstallVisibility("off-main")==0&&!CaptureVisibilityGuard.busy(),"off-main installer pending is rejected");Looper.onMain=true;ok(OverlayService.hideInstallVisibility("no-window")==1,"installer pending without overlay accepted");ok(OverlayService.hideInstallVisibility("no-window")==2,"duplicate no-window pending is deduplicated");ok(CaptureVisibilityGuard.busy(),"installer pending without overlay must block new overlay creation");OverlayService.releaseInstallVisibility("no-window");ok(!CaptureVisibilityGuard.busy(),"terminal installer result with no overlay releases startup guard");
 Object shared=new Object();CaptureVisibilityGuard.begin(shared);OverlayService.hideForCapture(shared);CaptureVisibilityGuard.end(shared);ok(CaptureVisibilityGuard.busy(),"shot completion cannot release its independent hide barrier");OverlayService.restore(shared);ok(!CaptureVisibilityGuard.busy(),"hide and shot barriers independently released");
 Object first=new Object(),second=new Object();OverlayService.hideForCapture(first);OverlayService.hideForCapture(second);OverlayService.restore(first);ok(CaptureVisibilityGuard.busy(),"late old release preserves newer no-overlay owner");OverlayService.restore(second);ok(!CaptureVisibilityGuard.busy(),"last no-overlay owner can release");
 OverlayService s=new OverlayService();OverlayService.instance=s;Object old=new Object(),next=new Object();
  s.root.failSet=true;ok(!OverlayService.hideForCapture(old),"UI hide exception is reported");ok(!CaptureVisibilityGuard.busy()&&s.visibilityOwners.isEmpty(),"failed UI hide does not retain owner");s.root.failSet=false;
  OverlayService.hideForCapture(old);s.root.failSet=true;ok(OverlayService.hideForCapture(old),"duplicate owner is idempotent");ok(CaptureVisibilityGuard.busy()&&hidden(s),"duplicate hide cannot roll back existing owner");s.root.failSet=false;OverlayService.hideForCapture(next);OverlayService.restore(old);s.root.flush();ok(hidden(s),"old owner cannot restore new hide");
  int before=s.renders;OverlayService.refresh();s.root.flush();ok(hidden(s)&&s.renders==before+1,"refresh updates controls without showing hidden overlay");
  OverlayService.restore(next);s.root.flush();ok(!hidden(s),"current owner can release");
  OverlayService.restore(next);s.root.flush();ok(!hidden(s),"duplicate release harmless");
  Looper.onMain=false;ok(!OverlayService.hideForCapture(old),"off-main hide refused rather than racing acquisition");ok(!CaptureVisibilityGuard.busy(),"refused hide leaves no owner");Looper.onMain=true;
  OverlayService.hideForCapture(old);OverlayService replacement=new OverlayService();OverlayService.instance=replacement;OverlayService.hideForCapture(next);OverlayService.restore(old);replacement.root.flush();ok(hidden(replacement),"old release cannot affect replacement");OverlayService.restore(next);replacement.root.flush();ok(!hidden(replacement),"replacement owner releases");
  ok(OverlayService.hideInstallVisibility("one")==1,"first installer hides");ok(OverlayService.hideInstallVisibility("two")==1,"second installer hides");OverlayService.releaseInstallVisibility("one");replacement.root.flush();ok(hidden(replacement),"older installer cannot show newer installer");OverlayService.releaseInstallVisibility("two");replacement.root.flush();ok(!hidden(replacement),"last installer release shows window");
  ok(OverlayService.hideInstallVisibility("same")==1&&OverlayService.hideInstallVisibility("same")==2,"duplicate installer pending reported separately");OverlayService.releaseInstallVisibility("same");replacement.root.flush();ok(!hidden(replacement),"duplicate pending for same installer has one owner");
  OverlayService.hideInstallVisibility("old-instance");OverlayService finalService=new OverlayService();OverlayService.instance=finalService;OverlayService.hideInstallVisibility("new-instance");OverlayService.releaseInstallVisibility("old-instance");finalService.root.flush();ok(hidden(finalService),"old install result cannot release replacement overlay");OverlayService.releaseInstallVisibility("new-instance");finalService.root.flush();ok(!hidden(finalService),"replacement installer releases");ok(!CaptureVisibilityGuard.busy(),"terminal results release cross-instance barriers");replacement=new OverlayService();OverlayService.instance=replacement;
  replacement.root.reject=true;OverlayService.hideForCapture(next);OverlayService.restore(next);ok(!hidden(replacement),"rejected root queue on UI thread restores directly");
  OverlayService.hideForCapture(next);Looper.onMain=false;OverlayService.restore(next);ok(hidden(replacement),"background fallback waits for UI queue");Handler.flush();ok(!hidden(replacement),"background fallback restores on UI thread");
  Looper.onMain=true;OverlayService.hideForCapture(next);Looper.onMain=false;OverlayService.restore(next);Object later=new Object();Looper.onMain=true;OverlayService.hideForCapture(later);Handler.flush();ok(hidden(replacement),"fallback show respects later owner");OverlayService.restore(later);ok(!hidden(replacement),"later owner may release");
  System.out.println("PASS actual overlay visibility ownership: stale/replaced, installer, duplicate and off-main rejection");
 }}'''
}
with tempfile.TemporaryDirectory(prefix='visibility-owner-') as t:
 p=Path(t)
 for name,text in files.items():
  f=p/name;f.parent.mkdir(parents=True,exist_ok=True);f.write_text(text)
 subprocess.run([shutil.which('javac'),'-encoding','UTF-8','-d',str(p/'classes'),*map(str,p.rglob('*.java'))],check=True)
 subprocess.run([shutil.which('java'),'-cp',str(p/'classes'),'ru.doublejoy.asylumhelper.VisibilityOwnershipTest'],check=True)
