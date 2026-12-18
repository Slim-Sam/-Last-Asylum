#!/usr/bin/env python3
"""Run actual AutoRoute.Player methods with deterministic Android doubles (not a device test)."""
from pathlib import Path
import os, shutil, subprocess, tempfile

ROOT = Path(__file__).resolve().parents[1]
src = (ROOT / 'asylum_helper_apk/src/ru/doublejoy/asylumhelper/AutoRoute.java').read_text()
player = src[src.index('    static final class Player {'):src.index('    // ---------- обход героев')]
comparison = src[src.index('    private static String enc('):src.index('    private static int overlayType()')]
jar = Path(os.environ.get('HELPER_JSON_JAR', '/tmp/helper-env/json.jar'))
if not jar.is_file():
    raise SystemExit('Set HELPER_JSON_JAR to org.json jar')
files = {
'android/content/Context.java': '''package android.content;public class Context {public static final String WINDOW_SERVICE="window";public Object getSystemService(String s){return new android.view.WindowManager();}}''',
'android/view/WindowManager.java': 'package android.view;public class WindowManager {}',
'android/util/DisplayMetrics.java': 'package android.util;public class DisplayMetrics {public int widthPixels=720,heightPixels=1280;}',
'android/util/Base64.java': '''package android.util; public class Base64 {public static final int NO_WRAP=2;public static byte[] decode(String s,int f){return java.util.Base64.getDecoder().decode(s);}public static String encodeToString(byte[] b,int f){return java.util.Base64.getEncoder().encodeToString(b);}}''',
'ru/doublejoy/asylumhelper/AutoRoute.java': '''package ru.doublejoy.asylumhelper;
import android.content.Context;import android.view.WindowManager;import android.util.*;import org.json.*;
final class AutoRoute {
 static final String GAME="game";private static final int CELL_DIFF=40,VERIFY_TRIES=6,VERIFY_RETRY_MS=700,SHOT_TIMEOUT_MS=8000;private static final double SCREEN_DIFF=.30;
 static Handler main=new Handler();static DisplayMetrics real(WindowManager w){return new DisplayMetrics();}static int count(JSONObject r,String t){return r.getJSONArray("steps").length();}
''' + comparison + player + '''}
class Handler {static class Entry {long at,order;Runnable r;Entry(long a,long o,Runnable b){at=a;order=o;r=b;}}long now,serial;boolean switchAtGesture,rejectGesture;long rejectDelay=-1;java.util.PriorityQueue<Entry> q=new java.util.PriorityQueue<>((a,b)->a.at==b.at?Long.compare(a.order,b.order):Long.compare(a.at,b.at));boolean postDelayed(Runnable r,long d){if((rejectGesture && d==60)||d==rejectDelay)return false;q.add(new Entry(now+d,serial++,r));return true;}void one(){Entry e=q.remove();now=e.at;e.r.run();}void run(){int n=0;while(!q.isEmpty()){if(++n>100)throw new AssertionError("queue loop");Entry e=q.remove();now=e.at;if(switchAtGesture && now==1560)AutoTapService.fg="other";e.r.run();}}}
class OverlayService {static Object owner;static boolean pass;static void passTouches(boolean v,Object o){if(v){owner=o;pass=true;}else if(owner==o){owner=null;pass=false;}}}
class AutoTapService {static int gestures;static boolean deferGesture;static Done pendingGesture;static String fg="game";static boolean enabled(){return true;}static String foreground(){return fg;}interface Done {void done(boolean b);}static boolean back(){gestures++;return true;}static boolean gesture(float a,float b,float c,float d,long ms,Done cb){gestures++;if(deferGesture)pendingGesture=cb;else cb.done(true);return true;}}
class CaptureService {static final int THUMB_W=18,THUMB_H=36;static byte[] thumb;static int shots;static boolean shotResult,switchOnThumb,deferShot;static ShotDone pendingShot;interface ThumbDone{void done(byte[] b);}interface ShotDone{void done(boolean b);}static boolean grabThumb(ThumbDone c){if(switchOnThumb)AutoTapService.fg="other";c.done(thumb);return true;}static boolean takeScreenshot(String k,ShotDone c){shots++;if(deferShot)pendingShot=c;else c.done(shotResult);return true;}}
''',
'ru/doublejoy/asylumhelper/RouteSafetyTest.java': '''package ru.doublejoy.asylumhelper;
import org.json.*;import android.content.Context;import java.util.Base64;
public class RouteSafetyTest {
 static void ok(boolean b,String s){if(!b)throw new AssertionError(s);}static int gestures;static String ended;
 static void run(String thumb,boolean shot,boolean saved)throws Exception {AutoRoute.main=new Handler();AutoTapService.gestures=0;AutoTapService.fg="game";CaptureService.switchOnThumb=false;ended=null;CaptureService.thumb=new byte[648];CaptureService.shotResult=saved;
 JSONObject step=new JSONObject().put("type",shot?"shot":"tap").put("x0",.2).put("x1",.2).put("y0",.2).put("y1",.2);if(thumb!=null)step.put("thumb",thumb);
 JSONArray steps=new JSONArray().put(step);if(shot)steps.put(new JSONObject().put("type","tap").put("thumb",Base64.getEncoder().encodeToString(new byte[648])).put("x0",.2).put("x1",.2).put("y0",.2).put("y1",.2));
 JSONArray routes=new JSONArray().put(new JSONObject().put("steps",steps));new AutoRoute.Player(new Context(),routes,new AutoRoute.Player.Listener(){public void changed(){}public void ended(String m,int s){ended=m;}}).start();AutoRoute.main.run();gestures=AutoTapService.gestures;}
 static void race(String type,boolean afterThumb,boolean beforeGesture)throws Exception {
  AutoRoute.main=new Handler();AutoRoute.main.switchAtGesture=beforeGesture;AutoTapService.fg="game";AutoTapService.gestures=0;CaptureService.shots=0;CaptureService.switchOnThumb=afterThumb;CaptureService.thumb=new byte[648];ended=null;
  JSONObject st=new JSONObject().put("type",type).put("thumb",Base64.getEncoder().encodeToString(new byte[648])).put("x0",.2).put("x1",.3).put("y0",.2).put("y1",.3);
  new AutoRoute.Player(new Context(),new JSONArray().put(new JSONObject().put("steps",new JSONArray().put(st))),new AutoRoute.Player.Listener(){public void changed(){}public void ended(String m,int shots){ended=m;}}).start();
  AutoRoute.main.run();ok(AutoTapService.gestures==0 && CaptureService.shots==0 && ended!=null && !ended.startsWith("Автопроход завершён"),"no "+type+" when foreground changes, afterThumb="+afterThumb+" delay="+beforeGesture+" ended="+ended);
 }
 static void rejectedGestureDelay()throws Exception {
  AutoRoute.main=new Handler();AutoRoute.main.rejectGesture=true;AutoTapService.fg="game";AutoTapService.gestures=0;CaptureService.switchOnThumb=false;CaptureService.thumb=new byte[648];ended=null;
  JSONObject st=new JSONObject().put("type","tap").put("thumb",Base64.getEncoder().encodeToString(new byte[648])).put("x0",.2).put("x1",.2).put("y0",.2).put("y1",.2);
  AutoRoute.Player p=new AutoRoute.Player(new Context(),new JSONArray().put(new JSONObject().put("steps",new JSONArray().put(st))),new AutoRoute.Player.Listener(){public void changed(){}public void ended(String m,int n){ended=m;}});
  p.start();AutoRoute.main.run();ok(!OverlayService.pass&&!p.running()&&AutoTapService.gestures==0&&ended!=null,"rejected gesture queue must release passthrough and stop");
 }
 static void rejectedDelays()throws Exception {
  for(long delay:new long[]{1200,300,700,1000,8000}){
   AutoRoute.main=new Handler();AutoRoute.main.rejectDelay=delay;AutoTapService.fg="game";AutoTapService.gestures=0;ended=null;CaptureService.switchOnThumb=false;CaptureService.thumb=new byte[648];CaptureService.deferShot=delay==8000;CaptureService.pendingShot=null;
   if(delay==700)java.util.Arrays.fill(CaptureService.thumb,(byte)255);
   JSONObject st=new JSONObject().put("type",delay==8000?"shot":"tap").put("thumb",Base64.getEncoder().encodeToString(new byte[648])).put("x0",.2).put("x1",.2).put("y0",.2).put("y1",.2);
   JSONArray steps=delay==1000?new JSONArray():new JSONArray().put(st);
   AutoRoute.Player p=new AutoRoute.Player(new Context(),new JSONArray().put(new JSONObject().put("steps",steps)),new AutoRoute.Player.Listener(){public void changed(){}public void ended(String m,int n){ended=m;}});
   boolean started=p.start();ok(started==(delay!=1200),"start result matches initial queue acceptance");AutoRoute.main.run();ok(!p.running() && AutoTapService.gestures==0,"rejected delay must stop safely: "+delay);
   if(delay==1200)ok(ended==null,"failed initial start must not invoke Duty callback synchronously");else ok(ended!=null,"rejected active delay reports stop: "+delay);
   if(CaptureService.pendingShot!=null){CaptureService.pendingShot.done(true);ok(AutoTapService.gestures==0,"late shot cannot continue stopped route");}
   CaptureService.deferShot=false;
  }
 }
 static void rejectedStaleShotWatchdog()throws Exception {
  AutoRoute.main=new Handler();AutoRoute.main.rejectDelay=8000;AutoTapService.fg="game";AutoTapService.gestures=0;CaptureService.switchOnThumb=false;CaptureService.thumb=new byte[648];CaptureService.shotResult=true;CaptureService.deferShot=false;ended=null;
  String thumb=Base64.getEncoder().encodeToString(new byte[648]);JSONObject shot=new JSONObject().put("type","shot").put("thumb",thumb);JSONObject tap=new JSONObject().put("type","tap").put("thumb",thumb).put("x0",.2).put("x1",.2).put("y0",.2).put("y1",.2);
  AutoRoute.Player p=new AutoRoute.Player(new Context(),new JSONArray().put(new JSONObject().put("steps",new JSONArray().put(shot).put(tap))),new AutoRoute.Player.Listener(){public void changed(){}public void ended(String m,int n){ended=m;}});
  ok(p.start(),"synchronous shot test started");AutoRoute.main.run();ok(AutoTapService.gestures==1&&ended.startsWith("Автопроход завершён"),"rejected obsolete shot watchdog cannot stop already completed shot");
 }
 static void stopDuringGesture()throws Exception {
  AutoRoute.main=new Handler();AutoTapService.fg="game";AutoTapService.gestures=0;AutoTapService.deferGesture=true;AutoTapService.pendingGesture=null;CaptureService.switchOnThumb=false;CaptureService.thumb=new byte[648];
  JSONObject st=new JSONObject().put("type","tap").put("thumb",Base64.getEncoder().encodeToString(new byte[648])).put("x0",.2).put("x1",.2).put("y0",.2).put("y1",.2);
  AutoRoute.Player p=new AutoRoute.Player(new Context(),new JSONArray().put(new JSONObject().put("steps",new JSONArray().put(st))),new AutoRoute.Player.Listener(){public void changed(){}public void ended(String m,int n){}});
  p.start();AutoRoute.main.one();AutoRoute.main.one();AutoRoute.main.one();ok(OverlayService.pass&&AutoTapService.pendingGesture!=null,"gesture pending owns passthrough");p.stop("stop");ok(!OverlayService.pass,"stop releases passthrough while gesture callback is pending");
  Object newer=new Object();OverlayService.passTouches(true,newer);AutoTapService.pendingGesture.done(true);ok(OverlayService.pass&&OverlayService.owner==newer,"late gesture callback cannot release newer owner");OverlayService.passTouches(false,newer);AutoTapService.deferGesture=false;
 }
 static void staleRelease()throws Exception {
  AutoRoute.main=new Handler();AutoTapService.fg="game";CaptureService.switchOnThumb=false;CaptureService.thumb=new byte[648];
  JSONObject st=new JSONObject().put("type","tap").put("thumb",Base64.getEncoder().encodeToString(new byte[648])).put("x0",.2).put("x1",.2).put("y0",.2).put("y1",.2);
  AutoRoute.Player old=new AutoRoute.Player(new Context(),new JSONArray().put(new JSONObject().put("steps",new JSONArray().put(st))),new AutoRoute.Player.Listener(){public void changed(){}public void ended(String m,int n){}});
  old.start();AutoRoute.main.one();AutoRoute.main.one();ok(OverlayService.pass,"old player armed passthrough");old.stop("stop");ok(!OverlayService.pass,"stopping player immediately releases its own passthrough");
  Object next=new Object();OverlayService.passTouches(true,next);AutoRoute.main.one();ok(OverlayService.pass&&OverlayService.owner==next,"stale player must not release newer passthrough");
  OverlayService.passTouches(false,next);ok(!OverlayService.pass,"new owner may release its own passthrough");
 }
 static void corruptCoordinates()throws Exception {
  // A corrupted/old saved step must not become a tap at the screen edge (NaN, missing, negative, >1).
  Object[][] bad={{"x0",Double.NaN},{"y1",-0.01},{"x1",1.2},{"y0",null}};
  for(String type:new String[]{"tap","swipe"})for(Object[] b:bad){
   AutoRoute.main=new Handler();AutoTapService.fg="game";AutoTapService.gestures=0;CaptureService.switchOnThumb=false;CaptureService.thumb=new byte[648];ended=null;
   JSONObject st=new JSONObject().put("type",type).put("thumb",Base64.getEncoder().encodeToString(new byte[648])).put("x0",.2).put("x1",.3).put("y0",.2).put("y1",.3);
   if(b[1]==null)st.remove((String)b[0]);else if(((Double)b[1]).isNaN())st.put((String)b[0],"NaN");else st.put((String)b[0],(double)(Double)b[1]);
   AutoRoute.Player p=new AutoRoute.Player(new Context(),new JSONArray().put(new JSONObject().put("steps",new JSONArray().put(st))),new AutoRoute.Player.Listener(){public void changed(){}public void ended(String m,int n){ended=m;}});
   p.start();AutoRoute.main.run();
   ok(AutoTapService.gestures==0 && !OverlayService.pass && ended!=null && !ended.startsWith("Автопроход завершён"),"corrupt "+type+" "+b[0]+"="+b[1]+" must stop without gesture: "+ended);
  }
 }
 public static void main(String[] a)throws Exception {String valid=Base64.getEncoder().encodeToString(new byte[648]);
 corruptCoordinates();rejectedDelays();rejectedStaleShotWatchdog();rejectedGestureDelay();stopDuringGesture();staleRelease();for(String type:new String[]{"tap","swipe","back","shot"})race(type,true,false);
 for(String type:new String[]{"tap","swipe"})race(type,false,true);
 run(valid,true,false);ok(gestures==0 && !ended.startsWith("Автопроход завершён"),"failed shot must stop before next tap");
 run("not-base64!",false,false);ok(gestures==0 && !ended.startsWith("Автопроход завершён"),"invalid thumb must stop");
 run(Base64.getEncoder().encodeToString(new byte[1]),false,false);ok(gestures==0 && !ended.startsWith("Автопроход завершён"),"wrong thumb size must stop");
 byte[] different=new byte[648];java.util.Arrays.fill(different,(byte)255);run(Base64.getEncoder().encodeToString(different),false,false);ok(gestures==0 && !ended.startsWith("Автопроход завершён"),"mismatching screen must stop");
 run(valid,false,false);ok(gestures==1 && ended.startsWith("Автопроход завершён"),"matching valid thumb proceeds");
 run(null,false,false);ok(gestures==0 && !ended.startsWith("Автопроход завершён"),"missing thumb must stop before gesture");
 run(valid,true,true);ok(gestures==1 && ended.startsWith("Автопроход завершён"),"successful shot proceeds");
 System.out.println("PASS actual Player: foreground races, absent/invalid thumb, matched thumb, failed/successful screenshot");}
}'''
}
with tempfile.TemporaryDirectory(prefix='recorded-route-safety-') as d:
    p=Path(d)
    for name, text in files.items():
        f=p/name; f.parent.mkdir(parents=True,exist_ok=True); f.write_text(text)
    javac=shutil.which('javac'); java=shutil.which('java')
    if not javac or not java: raise SystemExit('JDK required')
    subprocess.run([javac,'-encoding','UTF-8','-cp',str(jar),'-d',str(p/'classes'),*map(str,p.rglob('*.java'))],check=True)
    subprocess.run([java,'-cp',f'{p / "classes"}:{jar}','ru.doublejoy.asylumhelper.RouteSafetyTest'],check=True)
