package ru.doublejoy.asylumhelper;
import android.content.Context;
import android.graphics.Bitmap;
import android.os.*;
import java.lang.reflect.*;
import java.nio.file.Files;
import java.util.*;
import org.json.*;

/** Actual runner and report store; Android, recognizer and gestures are deterministic stubs. */
public class ChartNextFrameTest {
 static Looper main=Looper.getMainLooper(),work;static HeroInspectorRunner runner;static HeroInspectorEngine engine;static DecisionReportStore store;static String session;static int first;
 static void ok(boolean b,String why){if(!b)throw new AssertionError(why);}
 static void set(String n,Object v)throws Exception{Field f=HeroInspectorRunner.class.getDeclaredField(n);f.setAccessible(true);f.set(runner,v);}
 static Object get(String n)throws Exception{Field f=HeroInspectorRunner.class.getDeclaredField(n);f.setAccessible(true);return f.get(runner);}
 static Object call(String n,Class<?>[] t,Object... a)throws Exception{Method m=HeroInspectorRunner.class.getDeclaredMethod(n,t);m.setAccessible(true);return m.invoke(runner,a);}
 @SuppressWarnings("unchecked") static void init()throws Exception {
  for(Bitmap b:Bitmap.all)ok(b.recycles==1,"previous frame ownership: "+b.recycles);
  Bitmap.all.clear();main.tasks.clear();main.reject=false;work=new Looper();SystemClock.now=1000;
  CaptureService.grabs=0;CaptureService.next=null;CaptureService.ready=true;CaptureService.video=false;
  AutoTapService.fg="game";AutoTapService.gestures=0;ProfileDb.steps.clear();ProfileDb.heroWrites=0;ProfileDb.rejectHeroWrite=false;
  runner=new HeroInspectorRunner(new Context(),new HeroInspectorRunner.Callback(){public void onOverlayHide(){}public void onOverlayRestore(){}public void onStatusChanged(String s){}public void onFinished(boolean b,String s,int n){}});
  engine=new HeroInspectorEngine(null,null,null,null,null);set("engine",engine);set("worker",new Handler(work));
  store=new DecisionReportStore(Files.createTempDirectory("chart-next-frame").toFile());set("reportStore",store);
  session=store.createActiveSession();((List<String>)get("runReportSessions")).add(session);set("currentSessionId",session);
  first=store.begin(session,new byte[]{(byte)255,(byte)216,(byte)255,1},720,1280,"scene","decision","swipe","Таблица параметров (прокрутка вниз 1)");
  set("currentSessionSteps",first);set("inFlightStepNum",first);
  HeroInspectorEngine.ScreenshotExpectation exp=new HeroInspectorEngine.ScreenshotExpectation();exp.retainEvidence=true;set("inFlightExpectation",exp);
 }
 static void dispatch()throws Exception {
  HeroInspectorEngine.PlannedAction swipe=new HeroInspectorEngine.PlannedAction();swipe.kind="swipe";swipe.targetLabel="Таблица параметров (прокрутка вниз 1)";
  call("dispatchActionOnMain",new Class<?>[]{HeroInspectorEngine.PlannedAction.class,int.class},swipe,first);
  main.one(); // Android gesture completion schedules the ordinary next capture.
  ok(AutoTapService.gestures==1 && CaptureService.grabs==0,"gesture does not capture a separate confirmation frame");
  ok(Handler.lastDelay==1200,"wait for chart settle before next normal capture");
 }
 static void deliver(Bitmap frame)throws Exception {
  CaptureService.next=frame;main.one();main.one(); // normal cycle -> hide -> one capture
  ok(CaptureService.grabs==1,"exactly one fresh capture after chart swipe");work.one();
 }
 public static void main(String[] args)throws Exception {
  init();dispatch();engine.next.kind="tap";engine.next.targetLabel="next";
  Bitmap frame=new Bitmap(720,1280);deliver(frame);
  ok(engine.calls==1 && engine.checks==1 && engine.input==frame && frame.recycles==1,"same normal frame closes prior step and drives next decision");
  JSONArray steps=store.steps(session);ok(steps.length()==2,"previous result committed before next step");
  JSONObject prior=steps.getJSONObject(0),next=steps.getJSONObject(1);
  ok(prior.getJSONObject("outcome").getString("verification").equals("confirmed"),"motion proof recorded");
  ok(prior.getJSONObject("outcome").getString("after_sha256").equals(next.getString("before_sha256")),"report images correspond to same capture");
  JSONObject logged=ProfileDb.steps.get(0);ok(logged.getString("frame_origin").equals("fresh_capture") && logged.getBoolean("frame_shared_with_previous_outcome") && logged.getLong("frame_capture_id")==1,"truthful capture identity");
  ok(((List<?>)get("heroEvidence")).size()==1 && get("pendingCleanup")!=null,"same frame cannot prematurely delete retained evidence");

  init();dispatch();engine.next.kind="swipe";engine.next.targetLabel="Таблица параметров (прокрутка вниз 2)";
  frame=new Bitmap(720,1280);deliver(frame);
  main.one();main.one(); // dispatch next swipe and get gesture callback
  ok(CaptureService.grabs==1 && AutoTapService.gestures==2,"second swipe also schedules no confirmation capture");
  engine.next.kind="wait";CaptureService.next=new Bitmap(720,1280);main.one();main.one();work.one();
  ok(CaptureService.grabs==2 && engine.calls==2 && engine.source.endsWith(":frame:2"),"two swipes consume exactly two normal captures");
  steps=store.steps(session);ok(steps.length()==2 && steps.getJSONObject(1).getJSONObject("outcome").getString("verification").equals("confirmed"),"consecutive deferred outcomes committed before continuation");

  init();dispatch();engine.verified=false;engine.next.kind="wait";frame=new Bitmap(720,1280);deliver(frame);
  ok(engine.calls==1 && store.steps(session).getJSONObject(0).getJSONObject("outcome").getString("verification").equals("captured"),"unchanged chart reaches engine without claiming movement");
  ok(((List<?>)get("heroEvidence")).isEmpty(),"unconfirmed action is not cleanup evidence");
  main.one();main.one();CaptureService.next=new Bitmap(720,1280);main.one();work.one();
  ok(CaptureService.grabs==2 && engine.calls==2 && engine.source.endsWith(":frame:2"),"WAIT uses a genuinely new capture");

  init();dispatch();frame=new Bitmap(720,1280);frame.solid=true;frame.color=0;deliver(frame);
  ok(engine.checks==0 && engine.calls==0 && frame.recycles==1,"blank next capture never reaches model or action");
  steps=store.steps(session);ok(steps.length()==2 && steps.getJSONObject(0).getJSONObject("outcome").getString("verification").equals("captured") && steps.getJSONObject(1).getString("planned_action").equals("none"),"blank result and terminal diagnostic preserved");
  main.one();ok(!runner.running(),"blank frame stops safely");

  init();dispatch();set("reportStore",null);frame=new Bitmap(720,1280);deliver(frame);
  ok(engine.calls==0 && frame.recycles==1,"failure to commit prior report blocks next engine decision");
  main.one();ok(!runner.running(),"report failure stops instead of action");

  init();dispatch();
  Field rootField=DecisionReportStore.class.getDeclaredField("root");rootField.setAccessible(true);
  java.io.File filler=new java.io.File((java.io.File)rootField.get(store),"capacity-test.bin");
  try(java.io.RandomAccessFile f=new java.io.RandomAccessFile(filler,"rw")){f.setLength(256L*1024*1024);}
  frame=new Bitmap(720,1280);deliver(frame);
  ok(engine.calls==0 && AutoTapService.gestures==1 && frame.recycles==1,"real capacity failure prevents next decision or gesture");
  ok(ProfileDb.steps.get(ProfileDb.steps.size()-1).getString("tap").startsWith("СТОП"),"diagnostic preserved when outcome cannot be saved");
  main.one();while(!work.tasks.isEmpty())work.one();
  ok(!runner.running() && store.image(session,first,false).length>0 && !store.steps(session).getJSONObject(0).optBoolean("images_pruned"),"unresolved screenshot survives full report storage");

  init();dispatch();runner.stopByUser();work.one();
  ok(CaptureService.grabs==0 && store.steps(session).getJSONObject(0).getJSONObject("outcome").getString("verification").equals("unverified"),"stop before next capture retains unresolved report");

  init();
  HeroInspectorEngine.PlannedAction swipe=new HeroInspectorEngine.PlannedAction();swipe.kind="swipe";swipe.targetLabel="Таблица параметров (прокрутка вниз 1)";
  call("dispatchActionOnMain",new Class<?>[]{HeroInspectorEngine.PlannedAction.class,int.class},swipe,first);
  main.reject=true;main.one();work.one();
  ok(!runner.running() && CaptureService.grabs==0 && store.steps(session).getJSONObject(0).getJSONObject("outcome").getString("verification").equals("unverified"),"rejected scheduling stops and retains unresolved report");
  main.reject=false;
  init();dispatch();main.reject=true;main.one();work.one();
  ok(!runner.running() && CaptureService.grabs==0 && store.steps(session).getJSONObject(0).getJSONObject("outcome").getString("verification").equals("unverified"),"rejected hidden-capture scheduling stops and retains report");
  main.reject=false;

  init();dispatch();AutoTapService.fg="other.app";main.one();work.one();
  ok(CaptureService.grabs==0 && engine.calls==0 && !runner.running(),"foreground change prevents capture/continuation");
  ok(store.steps(session).getJSONObject(0).getJSONObject("outcome").getString("verification").equals("unverified"),"interruption retains unresolved report");
  System.out.println("OK chart swipe: no separate after-capture, single ordinary next frame, provenance/report/failure/stop guards; Android stubs");
 }
}
