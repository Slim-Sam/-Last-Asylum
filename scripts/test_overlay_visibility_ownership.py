#!/usr/bin/env python3
"""Actual visibility methods + deterministic UI queues; no Android execution."""
from pathlib import Path
import shutil,subprocess,tempfile
root=Path(__file__).resolve().parents[1]
s=(root/'asylum_helper_apk/src/ru/doublejoy/asylumhelper/OverlayService.java').read_text()
methods=s[s.index('    public static void refresh()'):s.index('    @Override public void onDestroy()')]
files={
'android/os/Looper.java':'package android.os;public class Looper {static final Looper MAIN=new Looper();public static boolean onMain=true;public static Looper myLooper(){return onMain?MAIN:new Looper();}public static Looper getMainLooper(){return MAIN;}}',
'android/os/Handler.java':'package android.os;public class Handler {static java.util.ArrayDeque<Runnable> q=new java.util.ArrayDeque<>();public Handler(Looper l){}public boolean post(Runnable r){q.add(r);return true;}public static void flush(){Looper.onMain=true;while(!q.isEmpty())q.remove().run();}}',
'android/view/View.java':'package android.view;public class View {public static final int VISIBLE=0,INVISIBLE=4;}',
'ru/doublejoy/asylumhelper/OverlayService.java':'''package ru.doublejoy.asylumhelper;
import android.view.View;import java.util.*;
class OverlayService {static OverlayService instance;final java.util.concurrent.atomic.AtomicLong visibilityEpoch=new java.util.concurrent.atomic.AtomicLong();final Object visibilityLock=new Object();static final Object LEGACY_VISIBILITY_OWNER=new Object();final java.util.Set<Object> visibilityOwners=java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Object,Boolean>());Root root=new Root();int renders;void render(){renders++;}
''' + methods + '''
 static class Root {int visibility=View.VISIBLE;boolean reject;ArrayDeque<Runnable> q=new ArrayDeque<>();void setVisibility(int v){visibility=v;}boolean post(Runnable r){if(reject)return false;q.add(r);return true;}void flush(){while(!q.isEmpty())q.remove().run();}}
}''',
'ru/doublejoy/asylumhelper/VisibilityOwnershipTest.java':'''package ru.doublejoy.asylumhelper;
import android.view.View;import android.os.*;
class VisibilityOwnershipTest {static void ok(boolean b,String m){if(!b)throw new AssertionError(m);}static boolean hidden(OverlayService s){return s.root.visibility==View.INVISIBLE;}
 public static void main(String[]a){OverlayService s=new OverlayService();OverlayService.instance=s;Object old=new Object(),next=new Object();
  OverlayService.hideForCapture(old);OverlayService.hideForCapture(next);OverlayService.restore(old);s.root.flush();ok(hidden(s),"old owner cannot restore new hide");
  int before=s.renders;OverlayService.refresh();s.root.flush();ok(hidden(s)&&s.renders==before+1,"refresh updates controls without showing hidden overlay");
  OverlayService.restore();s.root.flush();ok(hidden(s),"legacy restore cannot release an owned hide");
  OverlayService.restore(next);s.root.flush();ok(!hidden(s),"current owner can release");
  OverlayService.restore(next);s.root.flush();ok(!hidden(s),"duplicate release harmless");
  OverlayService.hideForCapture(old);OverlayService.hideForCapture();OverlayService.restore(old);s.root.flush();ok(hidden(s),"old owner cannot undo newer legacy hide");
  OverlayService.restore();s.root.flush();ok(!hidden(s),"legacy hide can still restore");
  Looper.onMain=false;OverlayService.hideForCapture(old);OverlayService.restore(old);Handler.flush();s.root.flush();ok(!hidden(s),"release before queued hide leaves window visible");
  OverlayService.hideForCapture(old);OverlayService replacement=new OverlayService();OverlayService.instance=replacement;OverlayService.hideForCapture(next);OverlayService.restore(old);replacement.root.flush();ok(hidden(replacement),"old release cannot affect replacement");OverlayService.restore(next);replacement.root.flush();ok(!hidden(replacement),"replacement owner releases");
  replacement.root.reject=true;OverlayService.hideForCapture(next);OverlayService.restore(next);ok(!hidden(replacement),"rejected root queue on UI thread restores directly");
  OverlayService.hideForCapture(next);Looper.onMain=false;OverlayService.restore(next);ok(hidden(replacement),"background fallback waits for UI queue");Handler.flush();ok(!hidden(replacement),"background fallback restores on UI thread");
  Looper.onMain=true;OverlayService.hideForCapture(next);Looper.onMain=false;OverlayService.restore(next);Object later=new Object();Looper.onMain=true;OverlayService.hideForCapture(later);Handler.flush();ok(hidden(replacement),"fallback show respects later owner");OverlayService.restore(later);ok(!hidden(replacement),"later owner may release");
  System.out.println("PASS actual overlay visibility ownership: stale/legacy/replaced, duplicate and delayed hide");
 }}'''
}
with tempfile.TemporaryDirectory(prefix='visibility-owner-') as t:
 p=Path(t)
 for name,text in files.items():
  f=p/name;f.parent.mkdir(parents=True,exist_ok=True);f.write_text(text)
 subprocess.run([shutil.which('javac'),'-encoding','UTF-8','-d',str(p/'classes'),*map(str,p.rglob('*.java'))],check=True)
 subprocess.run([shutil.which('java'),'-cp',str(p/'classes'),'ru.doublejoy.asylumhelper.VisibilityOwnershipTest'],check=True)
