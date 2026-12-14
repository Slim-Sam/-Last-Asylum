#!/usr/bin/env python3
"""Actual overlay startup gate/destruction on JVM doubles; not an Android Service test."""
from pathlib import Path
import shutil,subprocess,tempfile
root=Path(__file__).resolve().parents[1]
s=(root/'asylum_helper_apk/src/ru/doublejoy/asylumhelper/OverlayService.java').read_text()
def method(start):
 a=s.index(start);b=s.index('{',a);depth=0
 for i in range(b,len(s)):
  if s[i]=='{':depth+=1
  elif s[i]=='}':
   depth-=1
   if depth==0:return s[a:i+1]
 raise ValueError(start)
defer=method('    private boolean deferOverlayDuringCapture()')
destroy=method('    @Override public void onDestroy()')
create=method('    @Override public void onCreate()')
assert create.index('deferOverlayDuringCapture()') < create.index('root=new LinearLayout(this)') < create.index('wm.addView(root,lp)')
files={
'android/widget/Toast.java':'package android.widget; public class Toast {public static final int LENGTH_LONG=1;public static Toast makeText(Object c,String m,int n){return new Toast();}public void show(){}}',
'android/content/Intent.java':'package android.content; public class Intent {public Intent(Object c,Class<?> t){}}',
'ru/doublejoy/asylumhelper/CaptureVisibilityGuard.java':(root/'asylum_helper_apk/src/ru/doublejoy/asylumhelper/CaptureVisibilityGuard.java').read_text(),
'ru/doublejoy/asylumhelper/Test.java':'''package ru.doublejoy.asylumhelper;
import android.widget.Toast;import android.content.Intent;
class BaseService {public void onDestroy(){}}
class CaptureService {}
class Sweep {void stop(String s){}}class Duty {void destroy(){}}class Inspector {void stopByUser(){}}class Player {void stop(String s){}}class Teacher {void finish(boolean b){}}
class Root {void removeCallbacks(Runnable r){}}class WM {void removeView(Root r){}}
class OverlayService extends BaseService {static boolean running;static OverlayService instance;boolean preserveCaptureOnDestroy,stopped,captureStopped,reportCaptureBusy;Object reportHideOwner;Sweep heroSweep;Duty duty;Inspector cnnInspector,scriptRunner;Player player;Teacher teacher;Root root;WM wm;Runnable tick=()->{};
 void releaseReportHide(Object o){CaptureVisibilityGuard.end(o);reportHideOwner=null;}void stopSelf(){stopped=true;}void stopService(Intent i){captureStopped=true;}boolean attempt(){return deferOverlayDuringCapture();}
''' + defer + destroy + '''
}
class OverlayCaptureStartGuardTest {static void ok(boolean b,String m){if(!b)throw new AssertionError(m);}public static void main(String[]a){
 Object pending=new Object(),inFlight=new Object();CaptureVisibilityGuard.begin(pending);CaptureVisibilityGuard.begin(inFlight);
 OverlayService blocked=new OverlayService();OverlayService.instance=blocked;ok(blocked.attempt()&&blocked.stopped,"new overlay is refused before it becomes visible");blocked.onDestroy();ok(!blocked.captureStopped,"refused overlay must not stop active capture service");
 CaptureVisibilityGuard.end(pending);ok(CaptureVisibilityGuard.busy(),"an in-flight task remains a barrier after earlier cancellation");CaptureVisibilityGuard.end(inFlight);ok(!CaptureVisibilityGuard.busy(),"all completed work releases barrier");
 OverlayService normal=new OverlayService();OverlayService.instance=normal;normal.root=new Root();normal.wm=new WM();ok(!normal.attempt(),"overlay can start after the last task completes");normal.onDestroy();ok(normal.captureStopped,"normal overlay shutdown still stops capture");
 OverlayService stale=new OverlayService(),replacement=new OverlayService();Object abandonedReport=new Object();stale.reportHideOwner=abandonedReport;stale.reportCaptureBusy=true;CaptureVisibilityGuard.begin(abandonedReport);OverlayService.instance=replacement;OverlayService.running=true;stale.onDestroy();ok(!CaptureVisibilityGuard.busy()&&stale.reportHideOwner==null&&!stale.reportCaptureBusy,"destroy releases stale report barrier");ok(OverlayService.instance==replacement&&OverlayService.running&&!stale.captureStopped,"old service teardown must not clear replacement or stop its capture");
 System.out.println("PASS actual overlay start guard and teardown: pending, in-flight, refusal and retry");}}
'''
}
with tempfile.TemporaryDirectory(prefix='overlay-start-gate-') as t:
 p=Path(t)
 for name,text in files.items():
  f=p/name;f.parent.mkdir(parents=True,exist_ok=True);f.write_text(text)
 subprocess.run([shutil.which('javac'),'-encoding','UTF-8','-d',str(p/'classes'),*map(str,p.rglob('*.java'))],check=True)
 subprocess.run([shutil.which('java'),'-cp',str(p/'classes'),'ru.doublejoy.asylumhelper.OverlayCaptureStartGuardTest'],check=True)
