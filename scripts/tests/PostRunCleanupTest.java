package ru.doublejoy.asylumhelper;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.*;
import java.lang.reflect.*;
import java.io.File;
import java.nio.file.Files;
import java.util.*;
import org.json.*;

/** Actual runner + actual report store, deterministic Android/engine/queue stubs. */
public class PostRunCleanupTest {
    static final byte[] JPEG={(byte)255,(byte)216,(byte)255,1};
    static HeroInspectorRunner runner; static HeroInspectorEngine engine; static DecisionReportStore store;
    static Looper work,main=Looper.getMainLooper(); static String session; static int finished; static String finishMessage; static boolean finishClean;
    static void ok(boolean v,String s){if(!v)throw new AssertionError(s);}
    /** Finding 42: a filler written behind the store's back stands for bytes that existed when the process measured
     * the folder; the store only re-walks the tree on its first write or at the quota. */
    static void forgetStoreSizeEstimate()throws Exception{java.lang.reflect.Field f=DecisionReportStore.class.getDeclaredField("SIZE_ESTIMATE");f.setAccessible(true);((java.util.Map<?,?>)f.get(null)).clear();}
    static void set(String name,Object x)throws Exception{Field f=HeroInspectorRunner.class.getDeclaredField(name);f.setAccessible(true);f.set(runner,x);}
    static Object get(String name)throws Exception{Field f=HeroInspectorRunner.class.getDeclaredField(name);f.setAccessible(true);return f.get(runner);}
    static Object call(String name,Class<?>[] types,Object... args)throws Exception{Method m=HeroInspectorRunner.class.getDeclaredMethod(name,types);m.setAccessible(true);return m.invoke(runner,args);}
    @SuppressWarnings("unchecked") static List<String> sessions()throws Exception{return (List<String>)get("runReportSessions");}
    static void init(boolean enabled)throws Exception {
        main.tasks.clear(); main.reject=false;work=new Looper();finished=0;finishMessage="";finishClean=false;AutoTapService.gestures=0;
        CaptureService.deletedMinis.clear();CaptureService.miniFail=null;CaptureService.deferMiniBarrier=true;CaptureService.pendingMiniBarrier=null;
        CaptureService.miniAccept=true;CaptureService.miniDefer=false;CaptureService.miniSuccess=true;CaptureService.miniCallback=null;
        ProfileDb.steps.clear();ProfileDb.changes.clear();ProfileDb.heroWrites=0;ProfileDb.rejectHeroWrite=false;ProfileDb.rejectChanges=false;
        runner=new HeroInspectorRunner(new Context(),new HeroInspectorRunner.Callback(){
            public boolean onOverlayHide(Object o){return true;}public void onOverlayRestore(Object o){}public void onStatusChanged(String s){}
            public void onFinished(boolean clean,String msg,int n){finished++;finishMessage=msg;finishClean=clean;}
        });
        engine=new HeroInspectorEngine(null,null,null,null,null);set("engine",engine);set("worker",new Handler(work));
        set("cleanupSuccessfulScreens",enabled);
        store=new DecisionReportStore(Files.createTempDirectory("postrun-cleanup").toFile());
        set("reportStore",store);session=store.createActiveSession();sessions().add(session);set("currentSessionId",session);
    }
    static int confirmed(boolean sensitive,String mini)throws Exception {
        int n=store.begin(session,JPEG,720,1280,"scene","decision","tap",sensitive?"Таблица параметров":"Звёзды");
        set("currentSessionSteps",n);set("inFlightStepNum",n);set("inFlightMiniName",mini);
        HeroInspectorEngine.ScreenshotExpectation e=new HeroInspectorEngine.ScreenshotExpectation();e.retainEvidence=sensitive;e.scene="HERO_CARD_STATS";set("inFlightExpectation",e);
        call("finishReportCaptured",new Class<?>[]{int.class,byte[].class,boolean.class,String.class},n,JPEG,true,"цель подтверждена");
        return n;
    }
    /** An executed step whose own after-frame could not be checked (no expectation / target not seen). */
    static int captured(String mini)throws Exception {
        int n=store.begin(session,JPEG,720,1280,"scene","decision","tap","Значок навыка 2");
        set("currentSessionSteps",n);set("inFlightStepNum",n);set("inFlightMiniName",mini);set("inFlightExpectation",null);
        call("finishReportCaptured",new Class<?>[]{int.class,byte[].class,boolean.class,String.class},n,JPEG,false,"цель пока не подтверждена");
        return n;
    }
    /** A WAIT frame: only a mini in the scan folder, no report step. Returns the mini name. */
    static String waitFrame(long frameId)throws Exception {
        engine.next=new HeroInspectorEngine.PlannedAction();engine.next.kind="wait";engine.next.durationMs=300;
        call("processCapturedFrame",new Class<?>[]{Bitmap.class,long.class,long.class,boolean.class},new Bitmap(720,1280),frameId,1000L,false);
        main.tasks.clear();
        JSONObject logged=ProfileDb.steps.get(ProfileDb.steps.size()-1);
        ok(logged.getString("tap").startsWith("ожидание")&&logged.has("screen"),"wait frame logged with a mini");
        return logged.getString("screen");
    }
    static String pruneReason(int step)throws Exception {
        File proof=new File(new File(new File((File)getRoot(),session),String.format("%06d",step)),"images_pruned.json");
        return new JSONObject(new String(Files.readAllBytes(proof.toPath()),"UTF-8")).getString("reason");
    }
    static void independentNext()throws Exception {
        set("currentFrameReused",false);HeroInspectorEngine.PlannedAction plan=new HeroInspectorEngine.PlannedAction();plan.kind="tap";
        Bitmap b=new Bitmap(720,1280);call("cleanupPreviousSuccessfulStep",new Class<?>[]{Bitmap.class,HeroInspectorEngine.PlannedAction.class},b,plan);b.recycle();
    }
    /** Finding 43: a next-frame-confirmed step is deleted only once it no longer belongs to the unfinished current
     * hero (the hero was saved or the walk moved on). Storage-failure cases below test the cleanup path itself. */
    @SuppressWarnings("unchecked") static void heroSegmentLeft()throws Exception { ((List<Object>)get("heroSegment")).clear(); }
    static void heroComplete()throws Exception {
        engine.next=new HeroInspectorEngine.PlannedAction();engine.next.kind="tap";engine.next.targetLabel="Стрелка следующего героя «>»";
        engine.next.completedHeroRecord=new JSONObject().put("name","A").put("inspection_complete",true);
        call("processCapturedFrame",new Class<?>[]{Bitmap.class,long.class,long.class,boolean.class},new Bitmap(720,1280),10L,1000L,false);
        ok(ProfileDb.heroWrites==1,"completed hero written before evidence promotion");main.tasks.clear(); // no actual game dispatch
    }
    /** The right-arrow step of heroComplete() gets its after-frame (it opens the next hero's segment). */
    static int finishArrow()throws Exception {
        int n=(Integer)get("inFlightStepNum");set("inFlightMiniName",null);set("inFlightExpectation",null);
        ok((Boolean)call("finishReportCaptured",new Class<?>[]{int.class,byte[].class,boolean.class,String.class},n,JPEG,false,"стрелка"),"arrow step finished");
        return n;
    }
    static void stopAndDrain()throws Exception { finishAndDrain(false); }
    static void finishAndDrain(boolean clean)throws Exception {
        if(clean)call("stopInternal",new Class<?>[]{boolean.class,String.class},true,"успех");
        else runner.stopByUser();
        while(!work.tasks.isEmpty())work.one();
        ok(CaptureService.pendingMiniBarrier!=null,"cleanup queues a mini deletion barrier");
        ok(finished==0,"no completion callback before mini writes/deletions are finished");
        for(String id:sessions())ok(!store.uploadableSessions().contains(id),"run reports stay leased until mini barrier");
        CaptureService.pendingMiniBarrier.run();CaptureService.pendingMiniBarrier=null;
        while(!main.tasks.isEmpty())main.one();ok(finished==1,"completion callback delivered once");
    }
    public static void main(String[] args)throws Exception {
        // Two runs can start with the same step and a repeated/adjusted wall clock.
        init(true);String firstName=(String)call("miniName",new Class<?>[]{long.class,int.class},123L,1);
        init(true);String secondName=(String)call("miniName",new Class<?>[]{long.class,int.class},123L,1);
        ok(!firstName.equals(secondName),"different runs must not publish the same mini name at the same time and step");
        // A queued write must not be reported as an existing file.
        init(true);CaptureService.miniDefer=true;Bitmap pendingBitmap=new Bitmap(720,1280);
        call("logStepToProfileDb",new Class<?>[]{Bitmap.class,int.class,String.class,String.class,String.class,boolean.class},pendingBitmap,0,"s","v","a",true);
        JSONObject pending=ProfileDb.steps.get(0);ok(pending.has("screen_pending")&&!pending.has("screen"),"pending mini is not advertised as saved");
        CaptureService.miniSuccess=false;CaptureService.miniCallback.run();pendingBitmap.recycle();
        ok(!pending.has("screen_pending")&&!pending.has("screen")&&pending.optBoolean("screen_save_failed"),"failed mini is not a dangling file reference");
        init(true);CaptureService.miniAccept=false;Bitmap rejectedBitmap=new Bitmap(720,1280);
        call("logStepToProfileDb",new Class<?>[]{Bitmap.class,int.class,String.class,String.class,String.class,boolean.class},rejectedBitmap,0,"s","v","a",true);rejectedBitmap.recycle();
        ok(ProfileDb.steps.size()==1&&ProfileDb.steps.get(0).optBoolean("screen_save_failed")&&!ProfileDb.steps.get(0).has("screen"),"rejected mini recorded as failure exactly once");
        init(true);Bitmap immediate=new Bitmap(720,1280);
        call("logStepToProfileDb",new Class<?>[]{Bitmap.class,int.class,String.class,String.class,String.class,boolean.class},immediate,0,"s","v","a",true);immediate.recycle();
        ok(ProfileDb.steps.size()==1&&ProfileDb.steps.get(0).has("screen")&&!ProfileDb.steps.get(0).has("screen_pending"),"synchronous completion after registration publishes saved mini");
        // Confirmed chart plus ordinary successful action, same hero verified and persisted.
        init(true);int chart=confirmed(true,"cnn_step_100_1.jpg");int ordinary=confirmed(false,"cnn_step_100_2.jpg");independentNext();
        ok(store.image(session,chart,false).length>0&&store.image(session,ordinary,false).length>0,"no early deletion");
        heroComplete();stopAndDrain();JSONArray steps=store.steps(session);
        ok(steps.getJSONObject(chart-1).getBoolean("images_pruned")&&steps.getJSONObject(ordinary-1).getBoolean("images_pruned"),"successful chart and independent action cleaned at stop");
        ok(CaptureService.deletedMinis.contains("cnn_step_100_1.jpg")&&CaptureService.deletedMinis.contains("cnn_step_100_2.jpg"),"only eligible minis deleted");
        ok(store.uploadableSessions().contains(session)&&steps.getJSONObject(chart-1).getString("decision").equals("decision"),"report made uploadable and text preserved");
        File proof=new File(new File(new File((File)getRoot(),session),String.format("%06d",chart)),"images_pruned.json");
        ok(new JSONObject(new String(Files.readAllBytes(proof.toPath()),"UTF-8")).getString("reason").equals("completed_hero_verified"),"truthful durable hero completion proof");

        // Normal clean completion uses the same finalizer as a user stop.
        init(true);int clean=confirmed(true,"cnn_step_150_1.jpg");heroComplete();finishAndDrain(true);
        ok(store.steps(session).getJSONObject(clean-1).getBoolean("images_pruned")&&CaptureService.deletedMinis.contains("cnn_step_150_1.jpg"),"normal finish also cleans eligible evidence");

        // Setting off: even a fully verified hero must keep both images and mini.
        init(false);int off=confirmed(true,"cnn_step_200_1.jpg");heroComplete();stopAndDrain();
        ok(!store.steps(session).getJSONObject(off-1).optBoolean("images_pruned")&&store.image(session,off,false).length>0&&CaptureService.deletedMinis.isEmpty(),"disabled setting keeps everything");

        // A confirmed visual transition isn't proof that the hero's stats were right.
        init(true);int incomplete=confirmed(true,"cnn_step_300_1.jpg");stopAndDrain();
        ok(!store.steps(session).getJSONObject(incomplete-1).optBoolean("images_pruned")&&store.image(session,incomplete,false).length>0&&CaptureService.deletedMinis.isEmpty(),"incomplete hero retains evidence");
        // Finding 43 (14.12, Шэдоу): an ordinary step confirmed by the next frame inside the hero the walk stopped on stays too.
        init(true);int heldStars=confirmed(false,"cnn_step_305_1.jpg");independentNext();
        ok(((List<?>)get("acceptedCleanup")).size()==1,"finding 43: the step really was confirmed by the next frame");
        stopAndDrain();
        ok(!store.steps(session).getJSONObject(heldStars-1).optBoolean("images_pruned")&&store.image(session,heldStars,false).length>0
            &&CaptureService.deletedMinis.isEmpty()&&!finishMessage.contains("Не удалось"),"finding 43: confirmed step of the stopped unfinished hero retained, no error");

        // Rejected hero then next successful hero must not inherit prior evidence.
        init(true);int rejected=confirmed(true,"cnn_step_400_1.jpg");engine.statDiagnostic=new JSONObject().put("name","bad").put("reason","sum mismatch");
        engine.next=new HeroInspectorEngine.PlannedAction();engine.next.kind="wait";
        call("processCapturedFrame",new Class<?>[]{Bitmap.class,long.class,long.class,boolean.class},new Bitmap(720,1280),20L,1000L,false);
        engine.statDiagnostic=null;heroComplete();stopAndDrain();
        ok(!store.steps(session).getJSONObject(rejected-1).optBoolean("images_pruned")&&store.image(session,rejected,false).length>0,"failed hero evidence survives later completion");
        ok(!CaptureService.deletedMinis.contains("cnn_step_400_1.jpg"),"failed hero mini retained");

        // Profile writer did not accept the record: never promote hero evidence.
        init(true);int unsaved=confirmed(true,"cnn_step_425_1.jpg");ProfileDb.rejectHeroWrite=true;
        engine.next=new HeroInspectorEngine.PlannedAction();engine.next.kind="tap";engine.next.targetLabel="Стрелка следующего героя «>»";
        engine.next.completedHeroRecord=new JSONObject().put("name","A").put("inspection_complete",true);
        call("processCapturedFrame",new Class<?>[]{Bitmap.class,long.class,long.class,boolean.class},new Bitmap(720,1280),23L,1000L,false);
        while(!main.tasks.isEmpty())main.one(); // catches failure and stops; no gesture posted
        while(!work.tasks.isEmpty())work.one();ok(CaptureService.pendingMiniBarrier!=null,"failed write still closes safely");CaptureService.pendingMiniBarrier.run();
        while(!main.tasks.isEmpty())main.one();
        ok(store.image(session,unsaved,false).length>0&&!store.steps(session).getJSONObject(unsaved-1).optBoolean("images_pruned"),"unsaved hero retains evidence");
        ok(!CaptureService.deletedMinis.contains("cnn_step_425_1.jpg"),"no mini cleanup on rejected DB write");

        // A step this runner did not record (no hero segment membership) is never promoted.
        init(true);int unknown=store.begin(session,JPEG,720,1280,"s","d","tap","unknown");store.finish(session,unknown,"executed",JPEG,"captured","unverified");set("currentSessionSteps",unknown);
        heroComplete();stopAndDrain();ok(store.image(session,unknown,false).length>0&&!store.steps(session).getJSONObject(unknown-1).optBoolean("images_pruned"),"foreign unverified result retained");

        // Finding 40: unchecked steps, waits and confirmed steps of a hero that is fully read AND saved are all
        // successful steps. Report images and minis go; the step text stays with an explicit hero proof.
        init(true);int skillTap=captured("cnn_step_350_1.jpg");String waitMini=waitFrame(24L);int tab=confirmed(false,"cnn_step_350_2.jpg");
        int chartPage=confirmed(true,"cnn_step_350_3.jpg");
        heroComplete();stopAndDrain();JSONArray seg=store.steps(session);
        ok(seg.getJSONObject(skillTap-1).getBoolean("images_pruned")&&seg.getJSONObject(tab-1).getBoolean("images_pruned")
            &&seg.getJSONObject(chartPage-1).getBoolean("images_pruned"),"completed hero cleans unchecked and confirmed steps");
        ok(pruneReason(skillTap).equals("completed_hero_segment")&&pruneReason(tab).equals("completed_hero_verified")
            &&pruneReason(chartPage).equals("completed_hero_verified"),"truthful per-step reason");
        ok(seg.getJSONObject(skillTap-1).getString("images_pruned_reason").equals("completed_hero_segment")
            &&seg.getJSONObject(skillTap-1).getString("decision").equals("decision")
            &&seg.getJSONObject(skillTap-1).getJSONObject("outcome").getString("verification").equals("captured"),"text and verification preserved");
        ok(CaptureService.deletedMinis.containsAll(Arrays.asList("cnn_step_350_1.jpg","cnn_step_350_2.jpg","cnn_step_350_3.jpg",waitMini))
            &&CaptureService.deletedMinis.size()==4,"step and wait minis of the hero deleted exactly once");
        boolean refused=false;try{store.image(session,skillTap,false);}catch(java.io.IOException e){refused=true;}
        ok(refused,"pruned unchecked step does not pretend to have images");

        // The arrow to the next hero opens the NEXT segment: if the run stops right after it, it stays.
        init(true);int lastOfHero=captured("cnn_step_360_1.jpg");heroComplete();
        int arrow=(Integer)get("currentSessionSteps");String arrowMini=(String)get("inFlightMiniName");
        ok(arrowMini!=null,"arrow step has its own mini");
        call("finishReportCaptured",new Class<?>[]{int.class,byte[].class,boolean.class,String.class},arrow,JPEG,false,"цель пока не подтверждена");
        String arrowWait=waitFrame(25L);stopAndDrain();
        ok(store.steps(session).getJSONObject(lastOfHero-1).getBoolean("images_pruned"),"finished hero cleaned");
        ok(!store.steps(session).getJSONObject(arrow-1).optBoolean("images_pruned")&&store.image(session,arrow,true).length>0
            &&!CaptureService.deletedMinis.contains(arrowMini)&&!CaptureService.deletedMinis.contains(arrowWait),"transition into the stopped hero retained");

        // The engine saved the finished hero but stopped on the next navigation (06b365cc/b5939146: right arrow
        // not confirmed). That hero's steps are successful; the stop frame and its mini stay.
        init(true);int savedThenStop=captured("cnn_step_365_1.jpg");String savedWait=waitFrame(30L);
        engine.next=new HeroInspectorEngine.PlannedAction();engine.next.kind="stop";
        engine.next.decisionReason="Правая стрелка следующего героя не подтверждена";
        engine.next.completedHeroRecord=new JSONObject().put("name","Джокер").put("inspection_complete",true);
        call("processCapturedFrame",new Class<?>[]{Bitmap.class,long.class,long.class,boolean.class},new Bitmap(720,1280),31L,1000L,false);
        ok(ProfileDb.heroWrites==1,"hero saved before the stop");
        String stopMini=ProfileDb.steps.get(ProfileDb.steps.size()-1).getString("screen");
        int stopStep=(Integer)get("currentSessionSteps");
        while(!main.tasks.isEmpty())main.one();while(!work.tasks.isEmpty())work.one();
        ok(CaptureService.pendingMiniBarrier!=null,"stop queues the mini barrier");CaptureService.pendingMiniBarrier.run();CaptureService.pendingMiniBarrier=null;
        while(!main.tasks.isEmpty())main.one();
        ok(store.steps(session).getJSONObject(savedThenStop-1).getBoolean("images_pruned")&&pruneReason(savedThenStop).equals("completed_hero_segment")
            &&CaptureService.deletedMinis.contains("cnn_step_365_1.jpg")&&CaptureService.deletedMinis.contains(savedWait),"hero saved at stop is cleaned");
        ok(!store.steps(session).getJSONObject(stopStep-1).optBoolean("images_pruned")&&store.image(session,stopStep,false).length>0
            &&!CaptureService.deletedMinis.contains(stopMini),"stop frame and its mini retained");

        // Finding 41: deletion DURING the run, as soon as the next NEW hero is confirmed on its card.
        init(true);int liveA=confirmed(true,"cnn_step_700_1.jpg");int liveCap=captured("cnn_step_700_2.jpg");String liveWait=waitFrame(70L);
        heroComplete();int liveArrow=finishArrow();
        ok(!store.steps(session).getJSONObject(liveA-1).optBoolean("images_pruned")&&store.image(session,liveA,false).length>0
            &&CaptureService.pendingMiniBarrier==null,"nothing deleted before the next hero is confirmed");
        engine.identity++;engine.next=new HeroInspectorEngine.PlannedAction();engine.next.kind="tap";engine.next.targetLabel="Кнопка диаграммы параметров";
        call("processCapturedFrame",new Class<?>[]{Bitmap.class,long.class,long.class,boolean.class},new Bitmap(720,1280),71L,1000L,false);
        main.tasks.clear(); // no actual game dispatch
        int liveCurrent=(Integer)get("currentSessionSteps");
        ok(runner.running()&&finished==0,"live cleanup happens while the run continues");
        ok(store.steps(session).getJSONObject(liveA-1).getBoolean("images_pruned")&&pruneReason(liveA).equals("completed_hero_verified")
            &&store.steps(session).getJSONObject(liveCap-1).getBoolean("images_pruned")&&pruneReason(liveCap).equals("completed_hero_segment"),
            "previous hero report images deleted during the run");
        ok(!store.uploadableSessions().contains(session),"report stays leased (not uploadable) during live cleanup");
        ok(CaptureService.pendingMiniBarrier!=null&&CaptureService.deletedMinis.isEmpty(),"minis deleted on the capture worker queue");
        CaptureService.pendingMiniBarrier.run();CaptureService.pendingMiniBarrier=null;
        ok(CaptureService.deletedMinis.containsAll(Arrays.asList("cnn_step_700_1.jpg","cnn_step_700_2.jpg",liveWait)),"previous hero minis deleted during the run");
        ok(((List<?>)get("acceptedCleanup")).isEmpty(),"live-cleaned candidates are not cleaned twice at stop");
        boolean liveJournal=false;for(String c:ProfileDb.changes)liveJournal|=c.startsWith("Очистка по ходу обхода: удалены снимки 3 успешных шагов");
        ok(liveJournal,"live cleanup is journaled");
        CaptureService.deletedMinis.clear();stopAndDrain();
        ok(!store.steps(session).getJSONObject(liveCurrent-1).optBoolean("images_pruned")&&store.image(session,liveCurrent,false).length>0,"new hero's first step retained");
        ok(!store.steps(session).getJSONObject(liveArrow-1).optBoolean("images_pruned")&&store.image(session,liveArrow,true).length>0,"transition into the unfinished new hero retained");
        ok(CaptureService.deletedMinis.isEmpty()&&!finishMessage.contains("Не удалось"),"stop after live cleanup: nothing more, no errors");

        // Finding 41: a repeated/unconfirmed next hero does not trigger live cleanup; stop still cleans as before.
        init(true);int repeatA=confirmed(false,"cnn_step_710_1.jpg");heroComplete();finishArrow();
        engine.next=new HeroInspectorEngine.PlannedAction();engine.next.kind="wait";
        call("processCapturedFrame",new Class<?>[]{Bitmap.class,long.class,long.class,boolean.class},new Bitmap(720,1280),72L,1000L,false);main.tasks.clear();
        ok(!store.steps(session).getJSONObject(repeatA-1).optBoolean("images_pruned")&&CaptureService.pendingMiniBarrier==null,"no live cleanup without a newly confirmed hero");
        stopAndDrain();
        ok(store.steps(session).getJSONObject(repeatA-1).getBoolean("images_pruned")&&CaptureService.deletedMinis.contains("cnn_step_710_1.jpg"),"cleaned at stop instead");

        // Finding 41: setting off - a confirmed next hero deletes nothing, during the run or at stop.
        init(false);int offLive=confirmed(true,"cnn_step_720_1.jpg");heroComplete();finishArrow();
        engine.identity++;engine.next=new HeroInspectorEngine.PlannedAction();engine.next.kind="wait";
        call("processCapturedFrame",new Class<?>[]{Bitmap.class,long.class,long.class,boolean.class},new Bitmap(720,1280),73L,1000L,false);main.tasks.clear();
        ok(CaptureService.pendingMiniBarrier==null,"disabled setting: no live mini deletion queued");
        stopAndDrain();
        ok(!store.steps(session).getJSONObject(offLive-1).optBoolean("images_pruned")&&store.image(session,offLive,false).length>0&&CaptureService.deletedMinis.isEmpty(),
            "disabled setting keeps everything with live cleanup too");

        // Finding 41: a live mini deletion failure is reported in the final message.
        init(true);confirmed(false,"cnn_step_730_1.jpg");heroComplete();finishArrow();CaptureService.miniFail="cnn_step_730_1.jpg";
        engine.identity++;engine.next=new HeroInspectorEngine.PlannedAction();engine.next.kind="wait";
        call("processCapturedFrame",new Class<?>[]{Bitmap.class,long.class,long.class,boolean.class},new Bitmap(720,1280),74L,1000L,false);main.tasks.clear();
        CaptureService.pendingMiniBarrier.run();CaptureService.pendingMiniBarrier=null;
        stopAndDrain();
        ok(finishMessage.contains("ошибок: 1")&&!finishClean,"live mini failure counted once in the final message");

        // Unchecked steps of a hero that was never completed stay, even though nothing failed explicitly.
        init(true);int openFirst=captured("cnn_step_370_1.jpg");String w=waitFrame(26L);stopAndDrain();
        ok(!store.steps(session).getJSONObject(openFirst-1).optBoolean("images_pruned")&&CaptureService.deletedMinis.isEmpty(),"incomplete hero keeps unchecked steps and waits");

        // Rejected (stat error) hero: its unchecked steps survive the next hero's completion.
        init(true);int badTap=captured("cnn_step_380_1.jpg");engine.statDiagnostic=new JSONObject().put("name","bad").put("reason","sum mismatch");
        engine.next=new HeroInspectorEngine.PlannedAction();engine.next.kind="wait";
        call("processCapturedFrame",new Class<?>[]{Bitmap.class,long.class,long.class,boolean.class},new Bitmap(720,1280),27L,1000L,false);
        String errorMini=ProfileDb.steps.get(ProfileDb.steps.size()-1).getString("screen");
        engine.statDiagnostic=null;heroComplete();stopAndDrain();
        ok(!store.steps(session).getJSONObject(badTap-1).optBoolean("images_pruned")&&!CaptureService.deletedMinis.contains("cnn_step_380_1.jpg")
            &&!CaptureService.deletedMinis.contains(errorMini),"rejected hero unchecked step and error frame retained");

        // Skip without a saved record (arrow without completedHeroRecord) drops the segment.
        init(true);int skippedTap=captured("cnn_step_390_1.jpg");
        engine.next=new HeroInspectorEngine.PlannedAction();engine.next.kind="tap";engine.next.targetLabel="Стрелка следующего героя «>»";
        call("processCapturedFrame",new Class<?>[]{Bitmap.class,long.class,long.class,boolean.class},new Bitmap(720,1280),28L,1000L,false);
        main.tasks.clear();set("inFlightStepNum",-1);heroComplete();stopAndDrain();
        ok(!store.steps(session).getJSONObject(skippedTap-1).optBoolean("images_pruned"),"skipped hero unchecked step retained");

        // Setting off: a completed hero still keeps unchecked steps and waits.
        init(false);int offTap=captured("cnn_step_395_1.jpg");waitFrame(29L);heroComplete();stopAndDrain();
        ok(!store.steps(session).getJSONObject(offTap-1).optBoolean("images_pruned")&&CaptureService.deletedMinis.isEmpty(),"disabled setting keeps unchecked steps");

        // A completed transition with no completed hero must not mix two heroes.
        init(true);int skipped=confirmed(true,"cnn_step_450_1.jpg");
        engine.next=new HeroInspectorEngine.PlannedAction();engine.next.kind="tap";engine.next.targetLabel="Стрелка следующего героя «>»";
        call("processCapturedFrame",new Class<?>[]{Bitmap.class,long.class,long.class,boolean.class},new Bitmap(720,1280),21L,1000L,false);
        main.tasks.clear();heroComplete();stopAndDrain();
        ok(store.image(session,skipped,false).length>0&&!store.steps(session).getJSONObject(skipped-1).optBoolean("images_pruned"),"uncompleted next hero boundary cannot donate evidence");

        // Corrupt evidence: fail closed. Do not delete its mini even after success.
        init(true);int corrupt=confirmed(true,"cnn_step_475_1.jpg");heroComplete();
        File bad=new File(new File(new File((File)getRoot(),session),String.format("%06d",corrupt)),"before.jpg");Files.write(bad.toPath(),new byte[]{1,2,3});
        stopAndDrain();ok(!CaptureService.deletedMinis.contains("cnn_step_475_1.jpg"),"corrupt evidence never authorizes mini deletion");
        ok(ProfileDb.changes.stream().anyMatch(x->x.contains("Не удалось очистить снимок")),"cleanup failure logged");
        ok(finishMessage.contains("Не удалось очистить часть снимков"),"cleanup failure is visible in final status");

        // The actual async mini deletion callback reports filesystem failures.
        init(true);int miniFail=confirmed(false,"cnn_step_480_1.jpg");independentNext();heroComplete(); // finding 43: only a saved hero's steps are deleted
        CaptureService.miniFail="cnn_step_480_1.jpg";finishAndDrain(true);
        ok(store.steps(session).getJSONObject(miniFail-1).getBoolean("images_pruned"),"report images pruned only with confirmed proof");
        ok(!CaptureService.deletedMinis.contains("cnn_step_480_1.jpg"),"failed mini remains on disk");
        ok(!finishClean&&finishMessage.contains("Не удалось очистить часть снимков")&&ProfileDb.changes.stream().anyMatch(x->x.contains("Не удалось удалить мини-снимок")),"mini deletion failure is visible and not clean success");
        ok(store.uploadableSessions().contains(session),"mini error still releases safely after callback barrier");

        // Worker rejection is not proof that its in-flight writes finished.
        init(true);int rejectedQueue=confirmed(true,"cnn_step_490_1.jpg");heroComplete();work.reject=true;runner.stopByUser();
        ok(store.image(session,rejectedQueue,false).length>0&&!store.steps(session).getJSONObject(rejectedQueue-1).optBoolean("images_pruned"),"rejected worker never prunes concurrently");
        ok(!store.uploadableSessions().contains(session)&&CaptureService.deletedMinis.isEmpty(),"unsettled report lease held; no mini deletion queued");
        while(!main.tasks.isEmpty())main.one();ok(finished==1,"queue failure informs completion callback");
        store.closeSession(session); // simulate process restart releasing its process-local lease

        // A run spanning multiple reports retains every lease through final cleanup.
        init(true);String first=session;int prior=confirmed(true,"cnn_step_500_1.jpg");set("currentSessionSteps",450);
        call("ensureReportSession",new Class<?>[]{});String second=(String)get("currentSessionId");ok(!first.equals(second)&&sessions().size()==2,"rollover created second active report");
        ok(!store.uploadableSessions().contains(first)&&!store.uploadableSessions().contains(second),"first report not released mid-run");
        session=second;heroComplete();stopAndDrain();ok(store.steps(first).getJSONObject(prior-1).getBoolean("images_pruned"),"completed hero cleans previous report part");
        ok(store.uploadableSessions().contains(first)&&store.uploadableSessions().contains(second),"both reports released after mini work");
        // Startup failure must reach the owner without claiming a cleanup failure.
        main.tasks.clear();main.reject=false;finished=0;finishMessage="";
        Context brokenContext=new Context(){@Override public File getFilesDir(){return new File("/path-that-does-not-exist-for-report-test");}};
        HeroInspectorRunner broken=new HeroInspectorRunner(brokenContext,new HeroInspectorRunner.Callback(){
            public boolean onOverlayHide(Object o){return true;}public void onOverlayRestore(Object o){}public void onStatusChanged(String x){}
            public void onFinished(boolean clean,String msg,int n){finished++;finishMessage=msg;finishClean=clean;}
        });
        ok(!broken.start()&&!broken.running(),"report storage startup error stops before any capture/action");
        while(!main.tasks.isEmpty())main.one();
        ok(finished==1&&!finishClean&&finishMessage.contains("Хранилище отчётов недоступно")&&!finishMessage.contains("Очистка не выполнена"),"startup error is shown without fake cleanup warning");

        // The actual capacity guard fails BEFORE dispatch: prior confirmed evidence
        // remains leased and is cleaned only after the regular stop barrier.
        init(true);int beforeFull=confirmed(false,"cnn_step_600_1.jpg");independentNext();heroSegmentLeft();
        File full=new File((File)getRoot(),"capacity-test.bin");
        try(java.io.RandomAccessFile r=new java.io.RandomAccessFile(full,"rw")){r.setLength(256L*1024*1024);}forgetStoreSizeEstimate();
        engine.next=new HeroInspectorEngine.PlannedAction();engine.next.kind="tap";engine.next.targetLabel="test";
        Bitmap attempt=new Bitmap(720,1280);
        call("processCapturedFrame",new Class<?>[]{Bitmap.class,long.class,long.class,boolean.class},attempt,30L,1000L,false);
        ok(AutoTapService.gestures==0&&main.tasks.size()==1,"full report prevents dispatch and queues stop");
        ok(!store.uploadableSessions().contains(session),"report lease retained while stopping after begin failure");
        main.one();while(!work.tasks.isEmpty())work.one();
        ok(CaptureService.pendingMiniBarrier!=null&&finished==0,"cleanup barrier retained after begin failure");
        ok(!store.uploadableSessions().contains(session),"no upload during failure cleanup");
        CaptureService.pendingMiniBarrier.run();CaptureService.pendingMiniBarrier=null;while(!main.tasks.isEmpty())main.one();
        ok(finished==1&&finishMessage.contains("Недостаточно места")&&finishMessage.contains("Обход остановлен"),"capacity failure displayed");
        ok(store.steps(session).getJSONObject(beforeFull-1).getBoolean("images_pruned")&&CaptureService.deletedMinis.contains("cnn_step_600_1.jpg"),"previous independent success cleaned even after begin failure");
        ok(store.uploadableSessions().contains(session),"report released only after barrier");

        // The same capacity failure AFTER an action: never plan/dispatch a next
        // action, never delete the unresolved action, keep earlier proven cleanup.
        init(true);int earlier=confirmed(false,"cnn_step_700_1.jpg");independentNext();heroSegmentLeft();
        int unresolved=store.begin(session,JPEG,720,1280,"s","d","tap","target");
        set("currentSessionSteps",unresolved);set("inFlightStepNum",unresolved);set("inFlightMiniName","cnn_step_700_2.jpg");
        HeroInspectorEngine.ScreenshotExpectation exp=new HeroInspectorEngine.ScreenshotExpectation();set("inFlightExpectation",exp);
        File fullAfter=new File((File)getRoot(),"capacity-test.bin");
        try(java.io.RandomAccessFile r=new java.io.RandomAccessFile(fullAfter,"rw")){r.setLength(256L*1024*1024);}forgetStoreSizeEstimate();
        CaptureService.next=new Bitmap(720,1280);HeroInspectorEngine.PlannedAction plan=new HeroInspectorEngine.PlannedAction();plan.kind="tap";plan.targetLabel="Вкладка «Пробуждение»";
        call("confirmAfterFrame",new Class<?>[]{int.class,HeroInspectorEngine.PlannedAction.class},unresolved,plan);
        main.one();main.one();work.one();
        ok(main.tasks.size()==1&&AutoTapService.gestures==0&&engine.calls==0,"after write failure stops, cannot reuse or dispatch next action");
        JSONObject failedAfter=ProfileDb.steps.get(ProfileDb.steps.size()-1);
        ok(failedAfter.getLong("frame_capture_id")==1&&failedAfter.has("screen")&&failedAfter.getString("tap").startsWith("СТОП"),"after failure saves a separate mini with actual capture provenance when possible");
        ok(!store.uploadableSessions().contains(session),"no premature release on after-write failure");
        main.one();while(!work.tasks.isEmpty())work.one();
        ok(CaptureService.pendingMiniBarrier!=null&&!store.uploadableSessions().contains(session),"lease through cleanup barrier");
        CaptureService.pendingMiniBarrier.run();CaptureService.pendingMiniBarrier=null;while(!main.tasks.isEmpty())main.one();
        JSONArray afterFailure=store.steps(session);
        ok(finished==1&&finishMessage.contains("Недостаточно места"),"after write failure explained to user");
        ok(afterFailure.getJSONObject(earlier-1).getBoolean("images_pruned")&&CaptureService.deletedMinis.contains("cnn_step_700_1.jpg"),"previous proven step still cleaned");
        ok(!afterFailure.getJSONObject(unresolved-1).optBoolean("images_pruned")&&store.image(session,unresolved,false).length>0&&!CaptureService.deletedMinis.contains("cnn_step_700_2.jpg"),"failed/unverified step and mini survive");
        ok(store.uploadableSessions().contains(session),"report released after cleanup even when outcome could not fit");

        // No opt-in cleanup on storage failure either.
        init(false);int disabledFull=confirmed(false,"cnn_step_800_1.jpg");independentNext();
        File offFull=new File((File)getRoot(),"capacity-test.bin");
        try(java.io.RandomAccessFile r=new java.io.RandomAccessFile(offFull,"rw")){r.setLength(256L*1024*1024);}forgetStoreSizeEstimate();
        engine.next=new HeroInspectorEngine.PlannedAction();engine.next.kind="tap";
        call("processCapturedFrame",new Class<?>[]{Bitmap.class,long.class,long.class,boolean.class},new Bitmap(720,1280),40L,1000L,false);
        main.one();while(!work.tasks.isEmpty())work.one();CaptureService.pendingMiniBarrier.run();CaptureService.pendingMiniBarrier=null;
        while(!main.tasks.isEmpty())main.one();
        ok(!store.steps(session).getJSONObject(disabledFull-1).optBoolean("images_pruned")&&CaptureService.deletedMinis.isEmpty(),"disabled setting always retains evidence on failure");

        // A full storage at the final step cannot be reported as clean completion.
        init(true);File terminalFull=new File((File)getRoot(),"capacity-test.bin");
        try(java.io.RandomAccessFile r=new java.io.RandomAccessFile(terminalFull,"rw")){r.setLength(256L*1024*1024);}forgetStoreSizeEstimate();
        engine.next=new HeroInspectorEngine.PlannedAction();engine.next.kind="finish";engine.next.decisionReason="finished";
        call("processCapturedFrame",new Class<?>[]{Bitmap.class,long.class,long.class,boolean.class},new Bitmap(720,1280),41L,1000L,false);
        main.one();while(!work.tasks.isEmpty())work.one();CaptureService.pendingMiniBarrier.run();CaptureService.pendingMiniBarrier=null;
        while(!main.tasks.isEmpty())main.one();
        ok(finished==1&&!finishClean&&finishMessage.contains("Недостаточно места"),"final report failure cannot claim a clean completion");

        // Disk full: the report AND the profile journal fail. Journal writes in failure
        // handlers and in stopInternal must not throw (main-thread crash, lost step log).
        init(true);File bothFull=new File((File)getRoot(),"capacity-test2.bin");
        try(java.io.RandomAccessFile r=new java.io.RandomAccessFile(bothFull,"rw")){r.setLength(256L*1024*1024);}forgetStoreSizeEstimate();
        ProfileDb.rejectChanges=true;
        engine.next=new HeroInspectorEngine.PlannedAction();engine.next.kind="finish";engine.next.decisionReason="finished";
        call("processCapturedFrame",new Class<?>[]{Bitmap.class,long.class,long.class,boolean.class},new Bitmap(720,1280),42L,1000L,false);
        main.one();while(!work.tasks.isEmpty())work.one();
        if(CaptureService.pendingMiniBarrier!=null){CaptureService.pendingMiniBarrier.run();CaptureService.pendingMiniBarrier=null;}
        while(!main.tasks.isEmpty())main.one();
        ok(finished==1&&!finishClean&&finishMessage.contains("Недостаточно места"),"disk-full stop keeps the real reason: "+finishMessage);
        init(true);ProfileDb.rejectChanges=true;
        HeroInspectorEngine.PlannedAction badPlan=new HeroInspectorEngine.PlannedAction();badPlan.kind="tap";badPlan.seenSummary="s";badPlan.decisionReason="d";badPlan.targetLabel="t";
        int num=(Integer)call("beginReportStep",new Class<?>[]{byte[].class,int.class,int.class,HeroInspectorEngine.PlannedAction.class},new byte[]{1,2,3},720,1280,badPlan);
        ok(num==-1,"report write failure with broken journal returns -1 instead of throwing");
        bothFull.delete();

        System.out.println("OK post-run cleanup: complete hero, ordinary, disabled, capacity failure before/after action, incomplete, unverified, deferred-mini barrier, rollover; actual runner/store");
    }
    static Object getRoot()throws Exception {Field f=DecisionReportStore.class.getDeclaredField("root");f.setAccessible(true);return f.get(store);}
}
