#!/usr/bin/env python3
"""Actual overlay launch and ScanActivity completion on deterministic JVM doubles."""
from pathlib import Path
import shutil,subprocess,tempfile
root=Path(__file__).resolve().parents[1]
s=(root/'asylum_helper_apk/src/ru/doublejoy/asylumhelper/OverlayService.java').read_text()
activity=(root/'asylum_helper_apk/src/ru/doublejoy/asylumhelper/ScanActivity.java').read_text()
launch=s[s.index('    private void launch(String action)'):s.index('    /** Автопроход:',s.index('    private void launch(String action)'))]
methods=s[s.index('    public static boolean hideForCapture(final Object owner)'):s.index('    @Override public void onDestroy()')]
a=activity.index('    private void releaseVisibility()');b=activity.index('\n    @Override public void onBackPressed()',a)
finish=activity[a:b]
a=activity.index('    @Override protected void onDestroy()');b=activity.index('    private void updateJob()',a)
destroy=activity[a:b]
assert 'out.putString(OverlayService.SCAN_VISIBILITY_EXTRA, visibilityOwnerId)' in activity
assert 'state.getString(OverlayService.SCAN_VISIBILITY_EXTRA)' in activity
assert 'getIntent().getStringExtra(OverlayService.SCAN_VISIBILITY_EXTRA)' in activity
files={
'ru/doublejoy/asylumhelper/CaptureVisibilityGuard.java':(root/'asylum_helper_apk/src/ru/doublejoy/asylumhelper/CaptureVisibilityGuard.java').read_text(),
'android/os/Looper.java':'package android.os;public class Looper {static final Looper M=new Looper();public static Looper myLooper(){return M;}public static Looper getMainLooper(){return M;}}',
'android/os/Handler.java':'package android.os;public class Handler {public Handler(Looper l){}public boolean post(Runnable r){r.run();return true;}}',
'android/view/View.java':'package android.view;public class View {public static final int VISIBLE=0,INVISIBLE=4;}',
'android/content/Intent.java':'''package android.content;import java.util.*;public class Intent {public static final int FLAG_ACTIVITY_NEW_TASK=1;Map<String,String> extras=new HashMap<>();public Intent(Object c,Class<?> k){}public Intent setAction(String a){return this;}public Intent putExtra(String k,String v){extras.put(k,v);return this;}public String getStringExtra(String k){return extras.get(k);}public Intent addFlags(int f){return this;}}''',
'android/widget/Toast.java':'package android.widget;public class Toast {public static final int LENGTH_LONG=1;public static Toast makeText(Object o,String s,int n){return new Toast();}public void show(){}}',
'ru/doublejoy/asylumhelper/Test.java':'''package ru.doublejoy.asylumhelper;
import android.view.View;import android.content.Intent;import android.widget.Toast;import java.util.*;
class OverlayService {static OverlayService instance;final java.util.concurrent.atomic.AtomicLong visibilityEpoch=new java.util.concurrent.atomic.AtomicLong();static final Object visibilityLock=new Object();static final java.util.Map<Object,Object> processVisibilityOwners=new java.util.IdentityHashMap<Object,Object>();static final String SCAN_VISIBILITY_EXTRA="overlay_visibility_id";static final Object externalVisibilityLock=new Object();static final Map<String,Object> scanVisibilityOwners=new HashMap<>();final Set<Object> visibilityOwners=Collections.newSetFromMap(new IdentityHashMap<Object,Boolean>());Root root=new Root();boolean failLaunch;List<Intent> launches=new ArrayList<>();void render(){}String captureKey(){return "heroes";}void startActivity(Intent i){if(failLaunch)throw new RuntimeException("failed");launches.add(i);}void start(){launch("upload");}
''' + launch + methods + '''
 static class Root {int visibility=View.VISIBLE;ArrayDeque<Runnable> q=new ArrayDeque<>();void setVisibility(int v){visibility=v;}boolean post(Runnable r){q.add(r);return true;}void flush(){while(!q.isEmpty())q.remove().run();}}
}
class ActivityBase {protected void onDestroy(){}}
class TransferJob {void detach(ScanActivity a){}}
class ScanActivity extends ActivityBase {String visibilityOwnerId;TransferJob job;boolean finishing,changing;ScanActivity(Intent i){visibilityOwnerId=i==null?null:i.getStringExtra(OverlayService.SCAN_VISIBILITY_EXTRA);}void finish(){finishing=true;}boolean isFinishing(){return finishing;}boolean isChangingConfigurations(){return changing;}void close(){finishAndRestore();}void destroy(){onDestroy();}
''' + finish + destroy + '''
}
class ScanVisibilityTest {static void ok(boolean b,String m){if(!b)throw new AssertionError(m);}public static void main(String[]a){
 OverlayService s=new OverlayService();OverlayService.instance=s;s.start();ok(CaptureVisibilityGuard.busy(),"open ScanActivity must block overlay recreation");s.start();ScanActivity old=new ScanActivity(s.launches.get(0)),next=new ScanActivity(s.launches.get(1));old.close();s.root.flush();ok(s.root.visibility==View.INVISIBLE,"old ScanActivity finish must not show window hidden by newer activity");
 ScanActivity recreated=new ScanActivity(s.launches.get(1));next.changing=true;next.finishing=true;next.destroy();s.root.flush();ok(s.root.visibility==View.INVISIBLE,"rotation does not release activity owner");recreated.close();s.root.flush();ok(s.root.visibility==View.VISIBLE,"recreated activity releases original owner");recreated.destroy();
 s.start();ScanActivity external=new ScanActivity(null);external.close();s.root.flush();ok(s.root.visibility==View.INVISIBLE,"main-activity launch without owner must not release other activity");ScanActivity finishing=new ScanActivity(s.launches.get(2));finishing.finishing=true;finishing.destroy();s.root.flush();ok(s.root.visibility==View.VISIBLE,"system-finishing destruction releases owner");
 s.start();ScanActivity stale=new ScanActivity(s.launches.get(3));OverlayService replacement=new OverlayService();OverlayService.instance=replacement;replacement.start();stale.close();replacement.root.flush();ok(replacement.root.visibility==View.INVISIBLE,"old activity cannot release replacement overlay owner");new ScanActivity(replacement.launches.get(0)).close();replacement.root.flush();ok(replacement.root.visibility==View.VISIBLE,"replacement activity releases own owner");
 ok(!CaptureVisibilityGuard.busy(),"both replacement activities released global barriers");
 OverlayService lonely=new OverlayService();OverlayService.instance=lonely;lonely.start();ScanActivity closingWithoutService=new ScanActivity(lonely.launches.get(0));Object separate=new Object();CaptureVisibilityGuard.begin(separate);OverlayService.instance=null;closingWithoutService.close();ok(CaptureVisibilityGuard.busy(),"no-service close preserves unrelated barrier");CaptureVisibilityGuard.end(separate);ok(!CaptureVisibilityGuard.busy(),"no-service close releases its own barrier");
 OverlayService failure=new OverlayService();OverlayService.instance=failure;failure.failLaunch=true;failure.start();failure.root.flush();ok(!CaptureVisibilityGuard.busy()&&failure.root.visibility==View.VISIBLE,"failed launch releases its startup barrier");
 System.out.println("PASS actual launch and ScanActivity completion: overlap, recreation, main launch and replacement");}}

'''
}
with tempfile.TemporaryDirectory(prefix='scan-visibility-') as t:
 p=Path(t)
 for name,text in files.items():
  f=p/name;f.parent.mkdir(parents=True,exist_ok=True);f.write_text(text)
 subprocess.run([shutil.which('javac'),'-encoding','UTF-8','-d',str(p/'classes'),*map(str,p.rglob('*.java'))],check=True)
 subprocess.run([shutil.which('java'),'-cp',str(p/'classes'),'ru.doublejoy.asylumhelper.ScanVisibilityTest'],check=True)
