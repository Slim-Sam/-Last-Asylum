#!/usr/bin/env python3
"""Overlay hide/restore ordering on deterministic JVM doubles, not Android."""
from pathlib import Path
import shutil,subprocess,tempfile
root=Path(__file__).resolve().parents[1]
s=(root/'asylum_helper_apk/src/ru/doublejoy/asylumhelper/OverlayService.java').read_text()
methods=s[s.index('    public static boolean hideForCapture(final Object owner)'):s.index('    @Override public void onDestroy()')]
launch=s[s.index('    private void launch(String action)'):s.index('    /** Автопроход:',s.index('    private void launch(String action)'))]
files={
'ru/doublejoy/asylumhelper/CaptureVisibilityGuard.java':(root/'asylum_helper_apk/src/ru/doublejoy/asylumhelper/CaptureVisibilityGuard.java').read_text(),
'android/os/Looper.java':'package android.os;public class Looper {static final Looper MAIN=new Looper();public static boolean onMain=true;public static Looper myLooper(){return onMain?MAIN:new Looper();}public static Looper getMainLooper(){return MAIN;}}',
'android/os/Handler.java':'package android.os;public class Handler {static java.util.ArrayDeque<Runnable> q=new java.util.ArrayDeque<>();public Handler(Looper l){}public boolean post(Runnable r){q.add(r);return true;}public static void flush(){Looper.onMain=true;while(!q.isEmpty())q.remove().run();}}',
'android/view/View.java':'package android.view;public class View {public static final int VISIBLE=0,INVISIBLE=4;}',
'android/content/Intent.java':'package android.content;public class Intent {public static final int FLAG_ACTIVITY_NEW_TASK=1;public java.util.Map<String,String> extras=new java.util.HashMap<>();public Intent(Object c,Class<?> k){}public Intent setAction(String a){return this;}public Intent putExtra(String k,String v){extras.put(k,v);return this;}public Intent addFlags(int f){return this;}}',
'android/widget/Toast.java':'package android.widget;public class Toast {public static final int LENGTH_LONG=1;public static Toast makeText(Object o,String s,int n){return new Toast();}public void show(){}}',
'ru/doublejoy/asylumhelper/OverlayService.java':'''package ru.doublejoy.asylumhelper;
import android.view.View;import android.content.Intent;import android.widget.Toast;import java.util.*;
class ScanActivity {}
class OverlayService {static OverlayService instance;final java.util.concurrent.atomic.AtomicLong visibilityEpoch=new java.util.concurrent.atomic.AtomicLong();static final Object visibilityLock=new Object();static final java.util.Map<Object,Object> processVisibilityOwners=new java.util.IdentityHashMap<Object,Object>();static final String SCAN_VISIBILITY_EXTRA="overlay_visibility_id";static final Object externalVisibilityLock=new Object();static final Map<String,Object> scanVisibilityOwners=new HashMap<>();final java.util.Set<Object> visibilityOwners=java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Object,Boolean>());Root root=new Root();boolean failLaunch;int starts;Intent lastIntent;void render(){}String captureKey(){return "heroes";}void startActivity(Intent i){starts++;if(failLaunch)throw new RuntimeException("failed");lastIntent=i;}void start(String action){launch(action);}
''' + launch + methods + '''
 static class Root {int visibility=View.VISIBLE;ArrayDeque<Runnable> q=new ArrayDeque<>();void setVisibility(int v){visibility=v;}boolean post(Runnable r){q.add(r);return true;}void flush(){while(!q.isEmpty())q.remove().run();}}
}''',
'ru/doublejoy/asylumhelper/StaleRestoreProbe.java':'''package ru.doublejoy.asylumhelper;import android.view.View;import android.os.*;
class StaleRestoreProbe {static void ok(boolean b,String m){if(!b)throw new AssertionError(m);}public static void main(String[]args){OverlayService s=new OverlayService();OverlayService.instance=s;
 Object a=new Object(),b=new Object(),c=new Object(),d=new Object();
 OverlayService.hideForCapture(a);OverlayService.restore(a);s.root.flush();ok(s.root.visibility==View.VISIBLE,"current restore must show current overlay");
 OverlayService.hideForCapture(a);OverlayService.restore(a);OverlayService.hideForCapture(b);s.root.flush();ok(s.root.visibility==View.INVISIBLE,"older queued restore must not show a later hide");
 OverlayService.restore(b);OverlayService replacement=new OverlayService();OverlayService.instance=replacement;replacement.root.visibility=View.INVISIBLE;s.root.flush();ok(replacement.root.visibility==View.INVISIBLE,"old queued restore must not show replacement instance");
 Looper.onMain=false;ok(!OverlayService.hideForCapture(c),"background hide refused before capture can start");OverlayService third=new OverlayService();OverlayService.instance=third;Looper.onMain=true;ok(OverlayService.hideForCapture(d),"UI hide accepted");ok(third.root.visibility==View.INVISIBLE,"UI hide applied before return");
 OverlayService.restore(d);third.root.flush();ok(third.root.visibility==View.VISIBLE,"latest hide can be restored");
 s.start("upload");ok(s.starts==0&&third.root.visibility==View.VISIBLE,"stale overlay cannot start activity or hide the current window");
 OverlayService.hideForCapture(a);OverlayService.restore(a);third.start("upload");third.root.flush();ok(third.starts==1&&third.root.visibility==View.INVISIBLE,"queued restore cannot reveal overlay after opening files");
 OverlayService.releaseScanVisibility(third.lastIntent.extras.get(OverlayService.SCAN_VISIBILITY_EXTRA));third.root.flush();third.failLaunch=true;third.start("upload");third.root.flush();ok(third.root.visibility==View.VISIBLE,"failed activity launch restores overlay");
 Object captureOwner=new Object();OverlayService.hideForCapture(captureOwner);third.start("upload");third.root.flush();ok(third.root.visibility==View.INVISIBLE,"failed launch cannot reveal another operation's hidden capture");OverlayService.restore(captureOwner);third.root.flush();ok(third.root.visibility==View.VISIBLE,"capture owner can release after failed launch");
 System.out.println("PASS actual overlay visibility and launch: queued restore, newer hide, instance replacement and normal restore");}}
'''

}
with tempfile.TemporaryDirectory(prefix='stale-restore-') as t:
 p=Path(t)
 for name,text in files.items():
  f=p/name;f.parent.mkdir(parents=True,exist_ok=True);f.write_text(text)
 subprocess.run([shutil.which('javac'),'-encoding','UTF-8','-d',str(p/'classes'),*map(str,p.rglob('*.java'))],check=True)
 subprocess.run([shutil.which('java'),'-cp',str(p/'classes'),'ru.doublejoy.asylumhelper.StaleRestoreProbe'],check=True)
