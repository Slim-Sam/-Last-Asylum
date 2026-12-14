#!/usr/bin/env python3
"""Real AutoTapService foreground code with JVM Android doubles; not a device test."""
from pathlib import Path
import shutil,subprocess,tempfile
ROOT=Path(__file__).resolve().parents[1]
files={
'android/content/Intent.java':'package android.content; public class Intent {}',
'android/graphics/Path.java':'package android.graphics; public class Path {public void moveTo(float x,float y){} public void lineTo(float x,float y){}}',
'android/os/Looper.java':'package android.os; public class Looper {public static Looper getMainLooper(){return new Looper();}}',
'android/os/Build.java':'package android.os; public class Build {public static class VERSION {public static final int SDK_INT=34;}}',
'android/os/Handler.java':'package android.os; public class Handler {public Handler(Looper l){} public boolean post(Runnable r){r.run();return true;}}',
'android/view/accessibility/AccessibilityEvent.java':'package android.view.accessibility; public class AccessibilityEvent {public static final int TYPE_WINDOW_STATE_CHANGED=32;private final String p;public AccessibilityEvent(String p){this.p=p;}public int getEventType(){return TYPE_WINDOW_STATE_CHANGED;}public CharSequence getPackageName(){return p;}}',
'android/view/accessibility/AccessibilityNodeInfo.java':'package android.view.accessibility;public class AccessibilityNodeInfo {private final String p;public AccessibilityNodeInfo(String p){this.p=p;}public CharSequence getPackageName(){return p;}public void recycle(){}}',
'android/accessibilityservice/GestureDescription.java':'package android.accessibilityservice;import android.graphics.Path;public class GestureDescription {public static class StrokeDescription {public StrokeDescription(Path p,long s,long d){} public StrokeDescription(Path p,long s,long d,boolean c){} public StrokeDescription continueStroke(Path p,long s,long d,boolean c){return this;}} public static class Builder {public Builder addStroke(StrokeDescription s){return this;}public GestureDescription build(){return new GestureDescription();}}}',
'android/accessibilityservice/AccessibilityService.java':'''package android.accessibilityservice;
import android.content.Intent;import android.view.accessibility.*;public class AccessibilityService {
 public static AccessibilityNodeInfo root;public static final int GLOBAL_ACTION_BACK=1;
 protected void onServiceConnected(){} public void onAccessibilityEvent(AccessibilityEvent e){} public void onInterrupt(){} public boolean onUnbind(Intent i){return false;}public void onDestroy(){}
 public String getPackageName(){return "helper";}public AccessibilityNodeInfo getRootInActiveWindow(){return root;}
 public boolean performGlobalAction(int x){return true;}public boolean dispatchGesture(GestureDescription d,GestureResultCallback c,Object h){return true;}
 public static class GestureResultCallback {public void onCompleted(GestureDescription d){} public void onCancelled(GestureDescription d){}}
}''',
'ru/doublejoy/asylumhelper/ForegroundTest.java':'''package ru.doublejoy.asylumhelper;
import android.accessibilityservice.AccessibilityService;import android.view.accessibility.*;import android.content.Intent;
public class ForegroundTest {
 static void eq(String x,String y,String why){if(!x.equals(y))throw new AssertionError(why+": got "+x);}
 public static void main(String[] a){AutoTapService s=new AutoTapService();s.onServiceConnected();eq(AutoTapService.foreground(),"","unknown at startup");
  s.onAccessibilityEvent(new AccessibilityEvent("game"));eq(AutoTapService.foreground(),"game","fresh game event fallback");
  AccessibilityService.root=new AccessibilityNodeInfo("helper");eq(AutoTapService.foreground(),"helper","own active window cannot become cached game");
  AccessibilityService.root=null;s.onAccessibilityEvent(new AccessibilityEvent("com.android.systemui"));eq(AutoTapService.foreground(),"com.android.systemui","system window event invalidates old game");
  s.onAccessibilityEvent(new AccessibilityEvent("helper"));eq(AutoTapService.foreground(),"helper","own window event invalidates old game");
  s.onAccessibilityEvent(new AccessibilityEvent("game"));s.onUnbind(new Intent());AutoTapService next=new AutoTapService();next.onServiceConnected();eq(AutoTapService.foreground(),"","reconnected service must not inherit previous game event");
  s.onAccessibilityEvent(new AccessibilityEvent("game"));eq(AutoTapService.foreground(),"","old service events must not restore stale foreground");
  next.onAccessibilityEvent(new AccessibilityEvent("game"));next.onAccessibilityEvent(new AccessibilityEvent(null));eq(AutoTapService.foreground(),"","unknown window event invalidates game");
  next.onAccessibilityEvent(new AccessibilityEvent("game"));AccessibilityService.root=new AccessibilityNodeInfo(null);eq(AutoTapService.foreground(),"","unknown active root invalidates cached game");
  AccessibilityService.root=new AccessibilityNodeInfo("other");eq(AutoTapService.foreground(),"other","active root wins");
  AutoTapService.Done none=ok->{};
  for(float[] c:new float[][]{{Float.NaN,10,10,10},{10,Float.POSITIVE_INFINITY,10,10},{-1,10,-1,10},{10,10,10,-0.5f}})
   if(AutoTapService.gesture(c[0],c[1],c[2],c[3],60,none))throw new AssertionError("non-finite/negative gesture must be rejected, not clamped to the screen edge: "+java.util.Arrays.toString(c));
  if(!AutoTapService.gesture(0,0,10,20,60,none))throw new AssertionError("valid gesture accepted");
  if(AutoTapService.pinch(new float[]{10,10,Float.NaN,10},new float[]{20,20,15,15},600,none))throw new AssertionError("pinch with NaN rejected");
  if(AutoTapService.pinch(new float[]{10,10,12},new float[]{20,20,15,15},600,none))throw new AssertionError("pinch with a short stroke rejected");
  if(!AutoTapService.pinch(new float[]{100,100,300,300},new float[]{500,500,320,320},600,none))throw new AssertionError("valid pinch accepted");
  if(AutoTapService.swipeHold(10,10,-5,10,600,150,none))throw new AssertionError("swipeHold with negative coordinate rejected");
  boolean[] held={false};if(!AutoTapService.swipeHold(100,500,400,500,600,150,ok->held[0]=ok))throw new AssertionError("valid swipeHold accepted");
  System.out.println("PASS actual foreground: own/system windows and reconnect invalidate stale game; active root and fresh game event preserved");
 }
}'''
}
with tempfile.TemporaryDirectory(prefix='autotap-foreground-') as tmp:
 p=Path(tmp)
 for name,text in files.items():
  f=p/name;f.parent.mkdir(parents=True,exist_ok=True);f.write_text(text)
 subprocess.run([shutil.which('javac'),'-encoding','UTF-8','-d',str(p/'classes'),*map(str,p.rglob('*.java')),str(ROOT/'asylum_helper_apk/src/ru/doublejoy/asylumhelper/AutoTapService.java')],check=True)
 subprocess.run([shutil.which('java'),'-cp',str(p/'classes'),'ru.doublejoy.asylumhelper.ForegroundTest'],check=True)
