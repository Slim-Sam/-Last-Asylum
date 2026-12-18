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
 static void init()throws Exception {init("swipe","Таблица параметров (прокрутка вниз 1)");}
 @SuppressWarnings("unchecked") static void init(String kind,String target)throws Exception {
  for(Bitmap b:Bitmap.all)ok(b.recycles==1,"previous frame ownership: "+b.recycles);
  Bitmap.all.clear();main.tasks.clear();main.reject=false;work=new Looper();SystemClock.now=1000;
  CaptureService.grabs=0;CaptureService.next=null;CaptureService.ready=true;CaptureService.video=false;
  AutoTapService.fg="game";AutoTapService.gestures=0;AutoTapService.backs=0;ProfileDb.steps.clear();ProfileDb.heroWrites=0;ProfileDb.rejectHeroWrite=false;
  runner=new HeroInspectorRunner(new Context(),new HeroInspectorRunner.Callback(){public boolean onOverlayHide(Object o){return true;}public void onOverlayRestore(Object o){}public void onStatusChanged(String s){}public void onFinished(boolean b,String s,int n){}});
  engine=new HeroInspectorEngine(null,null,null,null,null);set("engine",engine);set("worker",new Handler(work));
  store=new DecisionReportStore(Files.createTempDirectory("chart-next-frame").toFile());set("reportStore",store);
  session=store.createActiveSession();((List<String>)get("runReportSessions")).add(session);set("currentSessionId",session);
  first=store.begin(session,new byte[]{(byte)255,(byte)216,(byte)255,1},720,1280,"scene","decision",kind,target);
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
 static int segmentStep(Object item)throws Exception{java.lang.reflect.Field f=item.getClass().getDeclaredField("step");f.setAccessible(true);return f.getInt(item);}
 static boolean segmentVerified(Object item)throws Exception{java.lang.reflect.Field f=item.getClass().getDeclaredField("verified");f.setAccessible(true);return f.getBoolean(item);}
 static void auditedAction(String kind,String target,boolean expectation)throws Exception {
  init(kind,target);if(!expectation)set("inFlightExpectation",null);
  HeroInspectorEngine.PlannedAction action=new HeroInspectorEngine.PlannedAction();action.kind=kind;action.targetLabel=target;
  call("dispatchActionOnMain",new Class<?>[]{HeroInspectorEngine.PlannedAction.class,int.class},action,first);
  if(!kind.equals("back"))main.one(); // gesture completion; Back is synchronous
  ok(CaptureService.grabs==0 && (kind.equals("back")?AutoTapService.backs==1:AutoTapService.gestures==1),"no separate capture for "+target);
  ok(Handler.lastDelay==720,"existing settle interval for "+target);
  engine.next.kind="tap";engine.next.targetLabel="next";
  Bitmap frame=new Bitmap(720,1280);deliver(frame);
  JSONArray steps=store.steps(session);
  ok(engine.calls==1 && engine.input==frame && frame.recycles==1,"ordinary fresh frame analyzed for "+target);
  ok(steps.getJSONObject(0).getJSONObject("outcome").getString("verification").equals(expectation?"confirmed":"captured"),"no invented verification for "+target);
  ok(steps.getJSONObject(0).getJSONObject("outcome").getString("after_sha256").equals(steps.getJSONObject(1).getString("before_sha256")),"one JPEG source for "+target);
  ok(ProfileDb.steps.get(0).getBoolean("frame_shared_with_previous_outcome") && ProfileDb.steps.get(0).getString("frame_origin").equals("fresh_capture"),"provenance for "+target);
  if(expectation)ok(get("pendingCleanup")!=null,"shared frame not independent cleanup proof for "+target);
  else ok(get("pendingCleanup")==null,"unknown outcome not cleanup proof for "+target);
 }
 public static void main(String[] args)throws Exception {
  auditedAction("tap","Кнопка диаграммы параметров",true);
  auditedAction("tap","Вкладка «Звёзды»",true);
  auditedAction("tap","Вкладка «Характеристики»",true);
  auditedAction("swipe","Прокрутка списка героев",false);
  auditedAction("back","Системное «Назад»",false);
  // Each roster swipe still delivers a distinct normal frame to the engine;
  // stable-boundary decisions must never count one image twice.
  init("swipe","Прокрутка списка героев");set("inFlightExpectation",null);
  HeroInspectorEngine.PlannedAction roster=new HeroInspectorEngine.PlannedAction();roster.kind="swipe";roster.targetLabel="Прокрутка списка героев";
  call("dispatchActionOnMain",new Class<?>[]{HeroInspectorEngine.PlannedAction.class,int.class},roster,first);main.one();
  engine.next.kind="swipe";engine.next.targetLabel="Прокрутка списка героев";
  Bitmap listFrame=new Bitmap(720,1280);deliver(listFrame);
  ok(engine.source.endsWith(":frame:1") && CaptureService.grabs==1,"first roster observation gets fresh source");
  main.one();main.one();engine.next.kind="wait";CaptureService.next=new Bitmap(720,1280);main.one();main.one();work.one();
  ok(engine.calls==2 && engine.source.endsWith(":frame:2") && CaptureService.grabs==2 && AutoTapService.gestures==2,"two roster swipes use two distinct normal captures");
  ok(ProfileDb.steps.get(0).getLong("frame_capture_id")!=ProfileDb.steps.get(1).getLong("frame_capture_id"),"roster observations keep distinct frame IDs");

  init();dispatch();engine.next.kind="tap";engine.next.targetLabel="next";
  Bitmap frame=new Bitmap(720,1280);deliver(frame);
  ok(engine.calls==1 && engine.checks==1 && engine.input==frame && frame.recycles==1,"same normal frame closes prior step and drives next decision");
  JSONArray steps=store.steps(session);ok(steps.length()==2,"previous result committed before next step");
  JSONObject prior=steps.getJSONObject(0),next=steps.getJSONObject(1);
  ok(prior.getJSONObject("outcome").getString("verification").equals("confirmed"),"motion proof recorded");
  ok(prior.getJSONObject("outcome").getString("after_sha256").equals(next.getString("before_sha256")),"report images correspond to same capture");
  JSONObject logged=ProfileDb.steps.get(0);ok(logged.getString("frame_origin").equals("fresh_capture") && logged.getBoolean("frame_shared_with_previous_outcome") && logged.getLong("frame_capture_id")==1,"truthful capture identity");
  ok(((List<?>)get("heroSegment")).size()==1 && get("pendingCleanup")!=null,"same frame cannot prematurely delete retained evidence");

  init();dispatch();engine.next.kind="swipe";engine.next.targetLabel="Таблица параметров (прокрутка вниз 2)";
  frame=new Bitmap(720,1280);deliver(frame);
  main.one();main.one(); // dispatch next swipe and get gesture callback
  ok(CaptureService.grabs==1 && AutoTapService.gestures==2,"second swipe also schedules no confirmation capture");
  engine.next.kind="wait";CaptureService.next=new Bitmap(720,1280);main.one();main.one();work.one();
  ok(CaptureService.grabs==2 && engine.calls==2 && engine.source.endsWith(":frame:2"),"two swipes consume exactly two normal captures");
  steps=store.steps(session);ok(steps.length()==2 && steps.getJSONObject(1).getJSONObject("outcome").getString("verification").equals("confirmed"),"consecutive deferred outcomes committed before continuation");

  init();dispatch();engine.verified=false;engine.next.kind="wait";frame=new Bitmap(720,1280);deliver(frame);
  ok(engine.calls==1 && store.steps(session).getJSONObject(0).getJSONObject("outcome").getString("verification").equals("captured"),"unchanged chart reaches engine without claiming movement");
  // Finding 40: the unconfirmed step joins the hero segment (deletable only after this hero is saved),
  // but it is never an independent next-frame cleanup proof.
  List<?> segment=(List<?>)get("heroSegment");
  ok(segment.size()==2 && segmentStep(segment.get(0))==1 && !segmentVerified(segment.get(0)) && segmentStep(segment.get(1))<0
    && get("pendingCleanup")==null,"unconfirmed action (and the WAIT mini) are only hero-segment evidence");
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
  {java.lang.reflect.Field est=DecisionReportStore.class.getDeclaredField("SIZE_ESTIMATE");est.setAccessible(true);((java.util.Map<?,?>)est.get(null)).clear();} // finding 42: filler bypasses the store
  frame=new Bitmap(720,1280);deliver(frame);
  ok(engine.calls==0 && AutoTapService.gestures==1 && frame.recycles==1,"real capacity failure prevents next decision or gesture");
  ok(ProfileDb.steps.get(ProfileDb.steps.size()-1).getString("tap").startsWith("СТОП"),"diagnostic preserved when outcome cannot be saved");
  main.one();while(!work.tasks.isEmpty())work.one();
  ok(!runner.running() && store.image(session,first,false).length>0 && !store.steps(session).getJSONObject(0).optBoolean("images_pruned"),"unresolved screenshot survives full report storage");

  init("tap","Вкладка «Звёзды»");
  HeroInspectorEngine.PlannedAction stars=new HeroInspectorEngine.PlannedAction();stars.kind="tap";stars.targetLabel="Вкладка «Звёзды»";
  call("dispatchActionOnMain",new Class<?>[]{HeroInspectorEngine.PlannedAction.class,int.class},stars,first);main.one();
  engine.verified=false;engine.next.kind="wait";frame=new Bitmap(720,1280);deliver(frame);
  ok(engine.calls==1 && store.steps(session).getJSONObject(0).getJSONObject("outcome").getString("verification").equals("captured"),"unconfirmed tab goes to engine without fabricated outcome or separate capture");
  main.one();main.one();CaptureService.next=new Bitmap(720,1280);main.one();work.one();
  ok(CaptureService.grabs==2 && engine.source.endsWith(":frame:2"),"tab WAIT still requires independent new frame");

  init("swipe","Прокрутка списка героев");set("inFlightExpectation",null);
  HeroInspectorEngine.PlannedAction list=new HeroInspectorEngine.PlannedAction();list.kind="swipe";list.targetLabel="Прокрутка списка героев";
  call("dispatchActionOnMain",new Class<?>[]{HeroInspectorEngine.PlannedAction.class,int.class},list,first);main.one();
  main.one();main.one();main.one();main.one();main.one(); // ordinary capture and three retries, all null
  work.one();
  ok(!runner.running() && CaptureService.grabs==4 && engine.calls==0 && store.steps(session).getJSONObject(0).getJSONObject("outcome").getString("verification").equals("unverified"),"missing next frame stops and preserves unresolved roster action");

  init("tap","Вкладка «Навык»");
  HeroInspectorEngine.PlannedAction other=new HeroInspectorEngine.PlannedAction();other.kind="tap";other.targetLabel="Вкладка «Навык»";
  call("dispatchActionOnMain",new Class<?>[]{HeroInspectorEngine.PlannedAction.class,int.class},other,first);main.one();
  CaptureService.next=new Bitmap(720,1280);main.one();main.one();work.one();
  ok(CaptureService.grabs==1 && engine.calls==0 && engine.checks==1,"nonselected tap still follows separate after/reuse path");
  runner.stopByUser();main.one();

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
  System.out.println("OK chart/list/back/tabs: ordinary next frame, no separate after-capture, provenance/report/failure/stop guards; Android stubs");
 }
}
