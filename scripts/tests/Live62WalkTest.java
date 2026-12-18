package ru.doublejoy.asylumhelper;

import android.graphics.Bitmap;
import android.content.Context;
import java.io.*;
import java.lang.reflect.*;
import org.json.*;

/** Findings 34–35 on recorded 13.12 report JPEGs (20:9 phone). Recorded order replayed, not a live device. */
public class Live62WalkTest {
    static File dir;
    static void ok(boolean b,String why){if(!b)throw new AssertionError(why);System.out.println("OK  "+why);}
    static Bitmap load(String n)throws Exception{try(DataInputStream in=new DataInputStream(new BufferedInputStream(new FileInputStream(new File(dir,n+".raw"))))){int w=in.readInt(),h=in.readInt();int[] p=new int[w*h];for(int i=0;i<p.length;i++)p[i]=0xff000000|in.readUnsignedByte()<<16|in.readUnsignedByte()<<8|in.readUnsignedByte();return new Bitmap(w,h,p);}}
    static void set(Object o,String n,Object v)throws Exception{Field f=HeroInspectorEngine.class.getDeclaredField(n);f.setAccessible(true);f.set(o,v);}
    static Object get(Object o,String n)throws Exception{Field f=HeroInspectorEngine.class.getDeclaredField(n);f.setAccessible(true);return f.get(o);}
    public static void main(String[] a)throws Exception{
        Context c=new Context(new File(a[0]));SceneUiCnn scene=SceneUiCnn.get(c);HeroIdCnn hero=HeroIdCnn.get(c);RuTextOcrCnn ocr=RuTextOcrCnn.get(c);dir=new File(a[1]);
        // 1. Ticker on 20:9: framed by two gold rules at y≈0.084/0.120 (text may only be entering).
        for(int i=12;i<=16;i++)ok(HeroScreen.hasScrollingTopBanner(load(String.format("roster_top_%02d",i))),"Roster frame "+i+": ticker found");
        for(int i=1;i<=11;i++)ok(!HeroScreen.hasScrollingTopBanner(load(String.format("roster_top_%02d",i))),"Roster frame "+i+": no ticker");
        for(String n:new String[]{"louis_220","louis_221","louis_222","louis_223","scan_kler_ticker"})ok(HeroScreen.hasScrollingTopBanner(load(n)),n+": ticker found");
        for(String n:new String[]{"louis_219","city_001","world_001"})ok(!HeroScreen.hasScrollingTopBanner(load(n)),n+": no ticker");
        // Solid gold panel under a white header: the new gold-rule test rejects it (the older text path
        // flagged this research-lab screen before this change too; it is not on the walk route).
        ok(!HeroScreen.hasTallTickerRules(load("scan_research_gold_panel")),"Research gold panel is not a ticker strip");

        // 2. Finding 35: recorded roster session (list already at the top) replayed in order.
        HeroInspectorEngine e=new HeroInspectorEngine(scene,hero,ocr,null,null);HeroInspectorEngine.PlannedAction p=null;int tapAt=-1;
        for(int i=1;i<=16;i++){
            p=e.step(load(String.format("roster_top_%02d",i)),"roster:"+i);
            System.out.println("    frame "+i+": "+p.kind+" "+p.targetLabel+" | "+p.decisionReason);
            if("tap".equals(p.kind)){tapAt=i;break;}
            ok("swipe".equals(p.kind)||"wait".equals(p.kind),"Frame "+i+": only list gestures or waits before the first hero");
        }
        ok(tapAt>0&&tapAt<=8&&p.targetLabel.contains("Марлена"),"Top confirmed within the recorded frames -> first hero «Марлена» (frame "+tapAt+")");
        ok(Boolean.TRUE.equals(get(e,"enteredThroughRoster")),"Entered through the roster");

        // 2b. Finding 35, session 71498a49: start on Марлена's card -> back -> list already at the top. On 1.0.61 the swipe of
        // step 7 hit the top edge and the game opened a hero card (also after steps 9 and 12). The top must be confirmed earlier.
        HeroInspectorEngine e2=new HeroInspectorEngine(scene,hero,ocr,null,null);int tap2=-1;
        for(int i=1;i<=7;i++){
            p=e2.step(load(String.format("roster_card_%02d",i)),"card:"+i);
            System.out.println("    71498a49 frame "+i+": "+p.kind+" "+p.targetLabel+" | "+p.decisionReason);
            if("tap".equals(p.kind)){tap2=i;break;}
            ok(i==1?"back".equals(p.kind):("swipe".equals(p.kind)||"wait".equals(p.kind)),"71498a49 frame "+i+": back, then list gestures only");
        }
        ok(tap2>0&&tap2<7&&p.targetLabel.contains("Марлена"),"71498a49: first hero opened before the swipe that hit the top edge (frame "+tap2+")");

        // 3. Unit: ±1 px settle is stillness; a one-row scroll is not.
        Method grid=HeroIdCnn.class.getDeclaredMethod("scanHeroListGrid",Bitmap.class,float.class);grid.setAccessible(true);
        java.util.List<HeroIdCnn.GridDetection> g10=hero.scanHeroListGrid(load("roster_top_10"),.78f),g12=hero.scanHeroListGrid(load("roster_top_12"),.78f),
            g01=hero.scanHeroListGrid(load("roster_top_01"),.78f),g02=hero.scanHeroListGrid(load("roster_top_02"),.78f);
        ok(HeroInspectorEngine.rosterStill(g10,g12)&&HeroInspectorEngine.rosterStill(g12,g10),"Alternating top settle frames are still");
        ok(!HeroInspectorEngine.rosterStill(g01,g02)&&HeroInspectorEngine.rosterMotion(g01,g02)!=0,"A real scroll is not still");
        ok(!HeroInspectorEngine.rosterStill(null,g10)&&!HeroInspectorEngine.rosterStill(g10,new java.util.ArrayList<HeroIdCnn.GridDetection>()),"Missing grid is never still");

        // 4. Finding 34: Луи skill tab with the ticker over the name. Banner budget, no tap, no data, bounded.
        HeroInspectorEngine w=new HeroInspectorEngine(scene,hero,ocr,null,null);
        set(w,"enteredThroughRoster",true);set(w,"curHeroNameRu","Луи");set(w,"curHeroCode","H20");
        set(w,"subPhase",HeroInspectorEngine.HeroSubPhase.HERO_SUBTABS);set(w,"pendingHeroTab",2);
        JSONObject stats=new JSONObject();for(String k:new String[]{"attack","health","defense","leadership"})stats.put(k,new JSONObject().put("total",100).put("bonus_sum",100));
        set(w,"curHeroObs",new JSONObject().put("stat_popups",stats));
        Bitmap louis=load("louis_223");SceneUiCnn.SceneResult sr=scene.analyze(louis);
        Method start=HeroInspectorEngine.class.getDeclaredMethod("startSkillWalk",Bitmap.class,SceneUiCnn.SceneResult.class,String.class,String.class);start.setAccessible(true);
        p=(HeroInspectorEngine.PlannedAction)start.invoke(w,louis,sr,"seen","l0");
        int waits=0;
        for(int i=1;i<=40&&!"stop".equals(p.kind);i++){
            ok("wait".equals(p.kind)&&p.durationMs==HeroInspectorEngine.BANNER_WAIT_MS,"Луи banner frame "+i+": banner wait "+p.durationMs+" ms ("+p.decisionReason+")");
            ok(!w.currentPartialHeroRecord().has("skills"),"No skills while the name is hidden");
            waits++;p=w.step(louis,"l"+i);
        }
        ok(waits>8,"More than the eight quick skill frames: "+waits);
        ok("stop".equals(p.kind)&&waits<=HeroInspectorEngine.MAX_BANNER_WAITS+1&&!w.currentPartialHeroRecord().has("skills"),"A ticker that never leaves still stops without data: "+p.decisionReason);
        // 5. Finding 34: the ticker leaves and the walk resumes. Клэр 204 with the real Луи 223 ticker band laid over
        // her name, then her clean frames 204/205/206 (skill 4/1/2 shown) from the same session.
        Bitmap kt=load("kler_skill_204_ticker"),k4=load("kler_skill_204"),k1=load("kler_skill_205"),k2=load("kler_skill_206");
        ok(HeroScreen.hasTallTickerRules(kt)&&!HeroScreen.hasTallTickerRules(k4),"Composite has the ticker, the clean frame does not");
        HeroInspectorEngine w2=new HeroInspectorEngine(scene,hero,ocr,null,null);
        set(w2,"enteredThroughRoster",true);set(w2,"curHeroNameRu","Клэр");set(w2,"curHeroCode","H08");
        set(w2,"subPhase",HeroInspectorEngine.HeroSubPhase.HERO_SUBTABS);set(w2,"pendingHeroTab",2);
        set(w2,"curHeroObs",new JSONObject().put("stat_popups",stats));
        p=(HeroInspectorEngine.PlannedAction)start.invoke(w2,kt,scene.analyze(kt),"seen","m0");
        for(int i=1;i<=4;i++){
            ok("wait".equals(p.kind)&&p.durationMs==HeroInspectorEngine.BANNER_WAIT_MS,"Клэр ticker frame "+i+" waits: "+p.decisionReason);
            p=w2.step(kt,"m"+i);
        }
        Bitmap shown=k4;String trail="";boolean read1=false,read2=false;
        for(int i=0;i<12&&!"stop".equals(p.kind);i++){
            trail+="\n    "+p.kind+" "+p.targetLabel+" | "+p.decisionReason;
            if(p.decisionReason.contains("навык 1: Lv.25/30"))read1=true;
            if(p.decisionReason.contains("навык 2: Lv.25/30"))read2=true;
            if(read2)break;
            if("tap".equals(p.kind)&&String.valueOf(p.targetLabel).contains("навыка 1"))shown=k1;
            if("tap".equals(p.kind)&&String.valueOf(p.targetLabel).contains("навыка 2"))shown=k2;
            p=w2.step(shown,"c"+i);
        }
        System.out.println("    after the ticker left:"+trail);
        ok(read1&&read2,"Skills 1 and 2 are read from the clean frames after the ticker leaves");
        System.out.println("Live62WalkTest PASS");
    }
}
