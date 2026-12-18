package ru.doublejoy.asylumhelper;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.*;
import java.lang.reflect.*;
import org.json.JSONObject;

public class AfterFrameReuseTest {
    static final Looper MAIN=Looper.getMainLooper();
    static Looper work;
    static HeroInspectorEngine engine;
    static HeroInspectorRunner runner;
    static Bitmap after;
    static void ok(boolean b,String why){if(!b)throw new AssertionError(why);}
    static void set(String n,Object value)throws Exception{Field f=HeroInspectorRunner.class.getDeclaredField(n);f.setAccessible(true);f.set(runner,value);}
    static Object get(String n)throws Exception{Field f=HeroInspectorRunner.class.getDeclaredField(n);f.setAccessible(true);return f.get(runner);}
    static void call(String n,Class<?>[] types,Object... args)throws Exception{Method m=HeroInspectorRunner.class.getDeclaredMethod(n,types);m.setAccessible(true);m.invoke(runner,args);}
    static void reset()throws Exception {
        // Pending tasks own no additional bitmaps at scenario exit; discard only future capture requests.
        for(Bitmap b:Bitmap.all)ok(b.recycles==1,"all delivered/scaled frames released exactly once");
        Bitmap.all.clear();MAIN.tasks.clear();MAIN.reject=false;SystemClock.now=1000;
        work=new Looper();CaptureService.grabs=0;CaptureService.next=null;CaptureService.minis=0;
        CaptureService.ready=true;CaptureService.video=false;AutoTapService.fg="game";ProfileDb.steps.clear();ProfileDb.heroWrites=0;ProfileDb.rejectHeroWrite=false;
        runner=new HeroInspectorRunner(new Context(),new HeroInspectorRunner.Callback(){public boolean onOverlayHide(Object o){return true;}public void onOverlayRestore(Object o){}public void onStatusChanged(String s){}public void onFinished(boolean b,String s,int n){}});
        engine=new HeroInspectorEngine(null,null,null,null,null);set("engine",engine);set("worker",new Handler(work));
        set("reportStore",new DecisionReportStore(java.nio.file.Files.createTempDirectory("reuse-reports").toFile()));
        set("inFlightExpectation",new HeroInspectorEngine.ScreenshotExpectation());
        after=new Bitmap(720,1280);CaptureService.next=after;
    }
    static void capture(String target,boolean verified,boolean retain)throws Exception {
        captureAction("tap",target,verified,retain);
    }
    @SuppressWarnings("unchecked")
    static void captureAction(String kind,String target,boolean verified,boolean retain)throws Exception {
        engine.verified=verified;
        HeroInspectorEngine.ScreenshotExpectation ex=(HeroInspectorEngine.ScreenshotExpectation)get("inFlightExpectation");ex.retainEvidence=retain;
        HeroInspectorEngine.PlannedAction plan=new HeroInspectorEngine.PlannedAction();plan.kind=kind;plan.targetLabel=target;
        DecisionReportStore store=(DecisionReportStore)get("reportStore");String id=store.createActiveSession();
        ((java.util.List<String>)get("runReportSessions")).add(id);set("currentSessionId",id);
        int num=store.begin(id,new byte[]{(byte)255,(byte)216,(byte)255,1},720,1280,"scene","decision","tap",target);
        set("currentSessionSteps",num);set("inFlightStepNum",num);
        call("confirmAfterFrame",new Class<?>[]{int.class,HeroInspectorEngine.PlannedAction.class},num,plan);
        if(kind.equals("swipe") && target.startsWith("Таблица параметров (прокрутка"))
            ok(Handler.lastDelay==1200L,"chart scroll waits longer before after capture");
        MAIN.one();MAIN.one(); // settle, hide, actual after-capture callback
        ok(CaptureService.grabs==1,"post-action capture still required");work.one(); // verify/archive and hand off or release
    }
    static int reportItems(java.util.List<?> items)throws Exception{int n=0;for(Object o:items){Field f=o.getClass().getDeclaredField("step");f.setAccessible(true);if(f.getInt(o)>0)n++;}return n;}
    public static void main(String[] args)throws Exception {
        ok(AfterFramePolicy.fresh(0,750)&&!AfterFramePolicy.fresh(0,751)&&!AfterFramePolicy.fresh(5,4),"monotonic age bounds inclusive");
        for(String target:new String[]{"Кнопка «Герой»","Вкладка «Все»","Вкладка «Навык»","Вкладка «Пробуждение»","Кнопка «✕» таблицы параметров"})
            ok(AfterFramePolicy.reusable("tap",target,true,false,1000,1750),"navigation allowlist");
        for(String target:new String[]{"Стрелка следующего героя «>»","Карточка первого героя «Марлена»","Неизвестно","Кнопка «Мир»"})
            ok(!AfterFramePolicy.reusable("tap",target,true,false,0,1),"no sensitive/unknown targets");
        ok(!AfterFramePolicy.reusable("swipe","Кнопка диаграммы параметров",true,false,0,1),"unknown swipe never reused");
        ok(!AfterFramePolicy.reusable("swipe","Таблица параметров (прокрутка вниз 1)",false,true,0,1),"unconfirmed chart swipe not reused");
        ok(!AfterFramePolicy.reusable("swipe","Таблица параметров (прокрутка вниз 1)",true,true,0,1),"chart swipe bypasses confirmation capture entirely");
        ok(AfterFramePolicy.chartUsesNextFrame("swipe","Таблица параметров (прокрутка вниз 1)"),"normal next frame replaces separate confirmation");
        for(String target:new String[]{"Кнопка диаграммы параметров","Вкладка «Звёзды»","Вкладка «Характеристики»"}) {
            ok(AfterFramePolicy.usesNextFrame("tap",target),"audited tap uses ordinary next frame");
            ok(!AfterFramePolicy.reusable("tap",target,true,false,0,1),"audited tap bypasses separate confirmation");
        }
        ok(AfterFramePolicy.usesNextFrame("swipe","Прокрутка списка героев"),"roster next frame");
        ok(AfterFramePolicy.usesNextFrame("back","Системное «Назад»"),"back next frame");
        ok(!AfterFramePolicy.usesNextFrame("tap","Стрелка следующего героя «>»") && !AfterFramePolicy.usesNextFrame("tap","Выбор навыка") && !AfterFramePolicy.usesNextFrame("swipe","Неизвестно") && !AfterFramePolicy.usesNextFrame("back","Системное «Назад» (таблица параметров)"),"unreviewed paths unchanged");
        ok(AfterFramePolicy.settleDelayMs("swipe","Таблица параметров (прокрутка вниз 1)",720)==1200 && AfterFramePolicy.settleDelayMs("swipe","Список героев",720)==720,"longer settle only for chart");
        for(String target:new String[]{"Кнопка «Герой»","Вкладка «Все»"}) {
            reset();capture(target,true,false);MAIN.one();work.one();
            ok(CaptureService.grabs==1&&engine.calls==1&&engine.source.endsWith(":frame:1")&&after.recycles==1,"confirmed list navigation reuses the same fresh frame: "+target);
        }
        reset();capture("Кнопка «Герой»",false,false);ok(after.recycles==1&&engine.calls==0,"unconfirmed list arrival needs fresh capture");
        reset();capture("Вкладка «Пробуждение»",true,false);
        ok(after.recycles==0&&engine.checks==1&&engine.calls==0,"verification preserved, ownership transferred without analysis yet");
        MAIN.one();work.one(); // environment gate then consume same bitmap once; engine returns WAIT
        ok(engine.calls==1&&engine.input==after&&after.recycles==1&&CaptureService.grabs==1,"after serves as next before, no second capture or double recycle");
        JSONObject step=ProfileDb.steps.get(0);
        ok(step.getString("frame_origin").equals("after_reused")&&step.getLong("frame_capture_id")==1&&engine.source.endsWith(":frame:1"),"same capture provenance, no fake independent observation");
        ok(CaptureService.minis==1,"WAIT keeps legacy mini evidence");
        MAIN.one();MAIN.one(); // WAIT continuation/hide, new capture scheduled, never re-analyse old bitmap
        CaptureService.next=new Bitmap(720,1280);MAIN.one();work.one();
        ok(CaptureService.grabs==2&&engine.calls==2&&engine.source.endsWith(":frame:2"),"WAIT always obtains an independent capture");
        reset();capture("Вкладка «Пробуждение»",true,false);
        engine.next.kind="tap";engine.next.targetLabel="Вкладка «Пробуждение»";
        MAIN.one();work.one();ok(after.recycles==1,"reused frame consumed by next action plan");
        MAIN.one();MAIN.one();MAIN.one(); // dispatch, gesture completion, settle
        Bitmap nextAfter=new Bitmap(720,1280);CaptureService.next=nextAfter;MAIN.one();work.one();
        ok(CaptureService.grabs==2&&engine.checks==2,"each subsequent action still captures/verifies a NEW after");
        runner.stopByUser();MAIN.one();ok(nextAfter.recycles==1,"next owned after released on stop");
        reset();after.recycle();Bitmap critical=new Bitmap(720,1280);engine.next.kind="stop";
        call("processCapturedFrame",new Class<?>[]{Bitmap.class,long.class,long.class,boolean.class},critical,7L,1000L,false);
        ok(engine.input==critical&&critical.quality==-1&&critical.recycles==1,"STOP uses original RGB for recognition; diagnostic output is a scaled copy");
        ok(!ProfileDb.steps.get(0).has("screen_quality"),"no removed high-quality diagnostic mode");
        Bitmap stopJpeg=Bitmap.all.get(Bitmap.all.size()-1);ok(stopJpeg.w==640&&stopJpeg.quality==60&&stopJpeg.recycles==1,"STOP report stays legacy640/JPEG60");
        reset();capture("Вкладка «Пробуждение»",false,false);
        ok(after.recycles==1&&engine.calls==0&&after.quality==-1,"unconfirmed after never encoded at increased native quality, never reused");
        reset();capture("Вкладка «Пробуждение»",true,true);
        ok(after.recycles==0&&engine.calls==0&&after.quality==-1,"retained evidence stays available while bitmap is transferred");
        java.util.List<?> heroEvidence=(java.util.List<?>)get("heroSegment");
        ok(heroEvidence.size()==1,"sensitive outcome remains retained until hero is verified");
        MAIN.one();work.one();
        // Finding 40: the WAIT on the reused frame adds only its mini to the hero segment, no report step.
        ok(engine.calls==1 && CaptureService.grabs==1 && after.recycles==1 && reportItems(heroEvidence)==1 && heroEvidence.size()==2
            && ((java.util.List<?>)get("acceptedCleanup")).isEmpty(),"retained outcome reused once without early cleanup");
        for(String target:new String[]{"Вкладка «Навык»","Кнопка «✕» таблицы параметров", "Слот эксклюзивного оружия","Слот снаряжения «Шлем»", "Параметр «Атака»", "Кнопка «!» базовых характеристик", "Кнопка «✕» окна базовых характеристик", "Верхняя вкладка «Повысить»", "Кнопка «✕» окна снаряжения", "Кнопка «✕» эксклюзивного оружия", "Повторное нажатие «Атака»", "Повторное закрытие окна показателя"}) {
            reset();capture(target,true,true);MAIN.one();work.one();
            ok(CaptureService.grabs==1&&engine.calls==1&&engine.source.endsWith(":frame:1")&&after.recycles==1,"confirmed retained tap is reused once: "+target);
        }
        reset();capture("Вкладка «Навык»",false,true);ok(after.recycles==1&&engine.calls==0,"unconfirmed skill arrival not reused");
        reset();engine.verifyDelay=751;capture("Вкладка «Пробуждение»",true,false);
        ok(after.recycles==1&&engine.calls==0,"slow verification/encoding falls back to new capture");
        reset();capture("Вкладка «Пробуждение»",true,false);SystemClock.now+=751;MAIN.one();
        ok(after.recycles==1&&engine.calls==0,"expiry while queued on main releases frame");
        reset();capture("Вкладка «Пробуждение»",true,false);MAIN.one();SystemClock.now+=751;work.one();
        ok(after.recycles==1&&engine.calls==0,"expiry on worker also checked");
        reset();capture("Вкладка «Пробуждение»",true,false);runner.stopByUser();MAIN.one();
        ok(after.recycles==1&&engine.calls==0,"stop before main handoff releases frame");
        reset();capture("Вкладка «Пробуждение»",true,false);MAIN.one();runner.stopByUser();work.one();
        ok(after.recycles==1&&engine.calls==0,"stop after worker handoff releases frame");
        reset();capture("Вкладка «Пробуждение»",true,false);AutoTapService.fg="other.app";MAIN.one();
        ok(after.recycles==1&&engine.calls==0,"foreground change stops reuse");
        reset();capture("Вкладка «Пробуждение»",true,false);AutoTapService.fg="";MAIN.one();
        ok(after.recycles==1&&engine.calls==0&&!runner.running(),"unknown foreground stops instead of authorizing reuse");
        reset();capture("Вкладка «Пробуждение»",true,false);CaptureService.video=true;MAIN.one();
        ok(after.recycles==1&&engine.calls==0,"video change stops reuse");
        reset();capture("Вкладка «Пробуждение»",true,false);work.reject=true;MAIN.one();
        ok(after.recycles==1&&engine.calls==0,"rejected worker post releases frame");
        reset();work.reject=true;
        HeroInspectorEngine.PlannedAction rejectedPlan=new HeroInspectorEngine.PlannedAction();rejectedPlan.kind="tap";rejectedPlan.targetLabel="Вкладка «Пробуждение»";
        call("confirmAfterFrame",new Class<?>[]{int.class,HeroInspectorEngine.PlannedAction.class},-1,rejectedPlan);MAIN.one();MAIN.one();
        ok(after.recycles==1&&!runner.running(),"rejected initial after worker stops without leaking bitmap");
        reset();capture("Вкладка «Пробуждение»",true,false); // main queue receives owned frame
        Object expected=get("inFlightExpectation");
        Class<?> pc=Class.forName("ru.doublejoy.asylumhelper.HeroInspectorRunner$PendingCleanup");
        Constructor<?> ctor=pc.getDeclaredConstructor(String.class,int.class,String.class,Class.forName("ru.doublejoy.asylumhelper.HeroInspectorEngine$ScreenshotExpectation"));ctor.setAccessible(true);
        Object pending=ctor.newInstance("unused",1,null,expected);set("pendingCleanup",pending);
        java.io.File temp=java.nio.file.Files.createTempDirectory("runner-cleanup-boundary").toFile();
        DecisionReportStore reportStore=new DecisionReportStore(temp);set("reportStore",reportStore);set("currentFrameReused",true);
        call("cleanupPreviousSuccessfulStep",new Class<?>[]{Bitmap.class,HeroInspectorEngine.PlannedAction.class},after,rejectedPlan);
        ok(get("pendingCleanup")==pending,"same after-frame cannot authorize deletion as an independent next observation");
        set("reportStore",null);MAIN.one();work.one(); // consume/release owned frame before next scenario
        reset();engine.verified=true;MAIN.reject=true;
        // Test failed initial handoff without sending a gesture/capture through the main queue.
        boolean posted=(Boolean)invokeReuse(after,1,1000);ok(!posted,"rejected main post leaves ownership with caller");after.recycle();
        reset();after.recycle(); // no capture in this scenario
        Bitmap source=new Bitmap(720,1280);
        Method jpeg=HeroInspectorRunner.class.getDeclaredMethod("compressJpeg",Bitmap.class);jpeg.setAccessible(true);
        jpeg.invoke(null,source);Bitmap scaled=Bitmap.all.get(Bitmap.all.size()-1);
        ok(source.quality==-1&&!source.isRecycled()&&scaled.w==640&&scaled.quality==60&&scaled.recycles==1,"all report output stays legacy640/JPEG60; source owned by caller");source.recycle();
        for(int width:new int[]{240,360,1080}) {
            Bitmap input=new Bitmap(width,width*16/9);jpeg.invoke(null,input);
            Bitmap encoded=Bitmap.all.get(Bitmap.all.size()-1);
            ok(encoded.w==Math.min(width,640)&&encoded.quality==60,"report never upscales or increases quality");
            if(encoded!=input)ok(encoded.recycles==1,"scaled output released");
            input.recycle();
        }
        reset();after.recycle();
        // Actual runner writer boundary: partial observations are never published.
        reset();after.recycle();engine.partial=new JSONObject().put("name","bad").put("inspection_complete",false);
        call("processCapturedFrame",new Class<?>[]{Bitmap.class,long.class,long.class,boolean.class},new Bitmap(720,1280),11L,1000L,false);
        ok(ProfileDb.heroWrites==0,"partial hero must remain in engine, not profile DB");
        reset();after.recycle();engine.next.kind="tap";engine.next.completedHeroRecord=new JSONObject().put("inspection_complete",true);
        call("processCapturedFrame",new Class<?>[]{Bitmap.class,long.class,long.class,boolean.class},new Bitmap(720,1280),12L,1000L,false);
        ok(ProfileDb.heroWrites==1,"completed hero still reaches original writer exactly once");
        reset();after.recycle();engine.next.kind="tap";engine.next.completedHeroRecord=new JSONObject().put("inspection_complete",false);
        call("processCapturedFrame",new Class<?>[]{Bitmap.class,long.class,long.class,boolean.class},new Bitmap(720,1280),13L,1000L,false);
        ok(ProfileDb.heroWrites==0,"incomplete completed-record injection must fail closed");
        reset();after.recycle();
        java.io.File errorDir=java.nio.file.Files.createTempDirectory("runner-stat-error").toFile();
        DecisionReportStore errors=new DecisionReportStore(errorDir);set("reportStore",errors);
        engine.statDiagnostic=new JSONObject().put("name","bad").put("reason","sum mismatch").put("database_write",false);
        call("processCapturedFrame",new Class<?>[]{Bitmap.class,long.class,long.class,boolean.class},new Bitmap(720,1280),14L,1000L,false);
        String sid=(String)get("currentSessionId");
        JSONObject error=errors.steps(sid).getJSONObject(0);
        ok(error.getJSONObject("stat_read_error").getString("reason").equals("sum mismatch")
            &&error.getJSONObject("outcome").getString("actual").equals("none"),"WAIT failure has durable structured report and BEFORE, not a fake action");
        ok(errors.image(sid,1,false).length>0&&ProfileDb.heroWrites==0&&ProfileDb.steps.get(0).has("stat_read_error"),"full error retained in report and journal without DB write");
        errors.closeSession(sid);
        reset();after.recycle();set("reportStore",null);engine.statDiagnostic=new JSONObject().put("reason","disk unavailable");
        call("processCapturedFrame",new Class<?>[]{Bitmap.class,long.class,long.class,boolean.class},new Bitmap(720,1280),15L,1000L,false);
        ok(ProfileDb.heroWrites==0&&MAIN.tasks.size()==1,"no report storage means STOP queued, never a continuation");
        MAIN.one();ok(!runner.running(),"cannot silently continue after lost error report");
        reset();after.recycle();
        // Stable capture ID even across report rollover, changed step or clock.
        reset();after.recycle();set("currentSessionId","old-session");set("currentSessionSteps",3);
        call("processCapturedFrame",new Class<?>[]{Bitmap.class,long.class,long.class,boolean.class},new Bitmap(720,1280),42L,1000L,false);
        String sameCapture=engine.source;set("currentSessionId","new-session");set("currentSessionSteps",5);SystemClock.now+=100;
        call("processCapturedFrame",new Class<?>[]{Bitmap.class,long.class,long.class,boolean.class},new Bitmap(720,1280),42L,1000L,true);
        ok(sameCapture.equals(engine.source)&&sameCapture.endsWith(":frame:42"),"one capture keeps the same proof ID after rollover/step/time changes");
        // Invalid frames are vetoes, not classifications. Never let a model, a
        // hero write, an after-frame confirmation or a game action see them.
        reset(); after.recycle(); AutoTapService.gestures=0;
        java.awt.image.BufferedImage worldImage=javax.imageio.ImageIO.read(new java.io.File(args[0]));
        Bitmap world=new Bitmap(worldImage.getWidth(),worldImage.getHeight());
        world.pixels=worldImage.getRGB(0,0,world.w,world.h,null,0,world.w);
        ok(!HeroInspectorRunner.unusableFrame(world),"real game world fixture accepted by blank veto");world.recycle();
        java.io.File observedBlack=new java.io.File(args[1]);
        if(observedBlack.isFile()) {
            java.awt.image.BufferedImage im=javax.imageio.ImageIO.read(observedBlack);
            Bitmap observed=new Bitmap(im.getWidth(),im.getHeight());observed.pixels=im.getRGB(0,0,observed.w,observed.h,null,0,observed.w);
            ok(HeroInspectorRunner.unusableFrame(observed),"actual cfe1838b diagnostic JPEG rejected");observed.recycle();
            System.out.println("OK actual cfe1838b black JPEG");
        } else System.out.println("NOTE actual cfe1838b black JPEG absent; synthetic coverage remains");
        for(int color:new int[]{0x000000,0x080808,0xffffff,0xff0000}) {
            Bitmap blank=new Bitmap(720,1280); blank.solid=true; blank.color=color;
            ok(HeroInspectorRunner.unusableFrame(blank),"solid/dark capture rejected"); blank.recycle();
        }
        Bitmap patterned=new Bitmap(720,1280);
        ok(!HeroInspectorRunner.unusableFrame(patterned),"nonuniform dark scene is not automatically rejected"); patterned.recycle();
        Bitmap tooSmall=new Bitmap(20,20);ok(HeroInspectorRunner.unusableFrame(tooSmall),"tiny frame rejected");tooSmall.recycle();
        engine.next.kind="tap"; Bitmap black=new Bitmap(720,1280);black.solid=true;black.color=0;
        call("processCapturedFrame",new Class<?>[]{Bitmap.class,long.class,long.class,boolean.class},black,4L,1000L,false);
        ok(engine.calls==0&&engine.checks==0&&AutoTapService.gestures==0&&ProfileDb.heroWrites==0,"blank before vetoes model and all actions");
        ok(black.recycles==1&&ProfileDb.steps.get(0).getString("tap").startsWith("СТОП"),"blank before preserved diagnostically and recycled");
        DecisionReportStore blankStore=(DecisionReportStore)get("reportStore");String blankSession=(String)get("currentSessionId");
        ok(blankStore.image(blankSession,1,false).length>0&&blankStore.steps(blankSession).getJSONObject(0).getString("planned_action").equals("none"),"blank before is terminal report with no action");
        MAIN.one();while(!work.tasks.isEmpty())work.one();while(!MAIN.tasks.isEmpty())MAIN.one();
        ok(!runner.running(),"blank before stops run");
        reset();AutoTapService.gestures=0;after.solid=true;after.color=0;
        capture("Вкладка «Пробуждение»",true,false);
        ok(engine.checks==0&&engine.calls==0&&after.recycles==1&&AutoTapService.gestures==0,"blank after cannot confirm/reuse or trigger new action");
        DecisionReportStore afterStore=(DecisionReportStore)get("reportStore");String afterSession=(String)get("currentSessionId");
        ok(afterStore.image(afterSession,1,true).length>0&&!afterStore.steps(afterSession).getJSONObject(0).optBoolean("images_pruned"),"blank after retained in report");
        MAIN.one();while(!work.tasks.isEmpty())work.one();while(!MAIN.tasks.isEmpty())MAIN.one();
        ok(!runner.running(),"blank after stops run");
        System.out.println("OK actual runner: after->before once, verification/provenance, WAIT fresh, age/stop/environment/rejected-post guards, bitmap ownership, blank before/after veto; legacy diagnostic JPEG sizes/quality retained");
    }
    static Object invokeReuse(Bitmap b,long id,long t)throws Exception {Method m=HeroInspectorRunner.class.getDeclaredMethod("scheduleAfterFrameReuse",Bitmap.class,long.class,long.class);m.setAccessible(true);return m.invoke(runner,b,id,t);}
}
