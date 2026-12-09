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
    static Looper work,main=Looper.getMainLooper(); static String session; static int finished;
    static void ok(boolean v,String s){if(!v)throw new AssertionError(s);}
    static void set(String name,Object x)throws Exception{Field f=HeroInspectorRunner.class.getDeclaredField(name);f.setAccessible(true);f.set(runner,x);}
    static Object get(String name)throws Exception{Field f=HeroInspectorRunner.class.getDeclaredField(name);f.setAccessible(true);return f.get(runner);}
    static Object call(String name,Class<?>[] types,Object... args)throws Exception{Method m=HeroInspectorRunner.class.getDeclaredMethod(name,types);m.setAccessible(true);return m.invoke(runner,args);}
    @SuppressWarnings("unchecked") static List<String> sessions()throws Exception{return (List<String>)get("runReportSessions");}
    static void init(boolean enabled)throws Exception {
        main.tasks.clear(); main.reject=false;work=new Looper();finished=0;
        CaptureService.deletedMinis.clear();CaptureService.deferMiniBarrier=true;CaptureService.pendingMiniBarrier=null;
        ProfileDb.steps.clear();ProfileDb.changes.clear();ProfileDb.heroWrites=0;ProfileDb.rejectHeroWrite=false;
        runner=new HeroInspectorRunner(new Context(),new HeroInspectorRunner.Callback(){
            public void onOverlayHide(){}public void onOverlayRestore(){}public void onStatusChanged(String s){}
            public void onFinished(boolean clean,String msg,int n){finished++;}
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
    static void independentNext()throws Exception {
        set("currentFrameReused",false);HeroInspectorEngine.PlannedAction plan=new HeroInspectorEngine.PlannedAction();plan.kind="tap";
        Bitmap b=new Bitmap(720,1280);call("cleanupPreviousSuccessfulStep",new Class<?>[]{Bitmap.class,HeroInspectorEngine.PlannedAction.class},b,plan);b.recycle();
    }
    static void heroComplete()throws Exception {
        engine.next=new HeroInspectorEngine.PlannedAction();engine.next.kind="tap";engine.next.targetLabel="Стрелка следующего героя «>»";
        engine.next.completedHeroRecord=new JSONObject().put("name","A").put("inspection_complete",true);
        call("processCapturedFrame",new Class<?>[]{Bitmap.class,long.class,long.class,boolean.class},new Bitmap(720,1280),10L,1000L,false);
        ok(ProfileDb.heroWrites==1,"completed hero written before evidence promotion");main.tasks.clear(); // no actual game dispatch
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

        // Unverified result is never promoted even when another action is completed.
        init(true);int unknown=store.begin(session,JPEG,720,1280,"s","d","tap","unknown");store.finish(session,unknown,"executed",JPEG,"captured","unverified");set("currentSessionSteps",unknown);
        heroComplete();stopAndDrain();ok(store.image(session,unknown,false).length>0&&!store.steps(session).getJSONObject(unknown-1).optBoolean("images_pruned"),"unverified result retained");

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
        System.out.println("OK post-run cleanup: complete hero, ordinary, disabled, failure, incomplete, unverified, deferred-mini barrier, rollover; actual runner/store");
    }
    static Object getRoot()throws Exception {Field f=DecisionReportStore.class.getDeclaredField("root");f.setAccessible(true);return f.get(store);}
}
