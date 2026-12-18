package ru.doublejoy.asylumhelper;

import android.graphics.Bitmap;
import android.content.Context;
import java.io.*;
import java.lang.reflect.*;
import org.json.JSONObject;

/** Finding 39 on recorded 13.12 report JPEGs (1.0.62): Кафа read as a locked hero on a 16:9 phone,
 * a late roster tap that opened Марлена's sword dialog, and Гренвальд's health popup / short chart. */
public class Live63KafaTest {
    static File dir;
    static SceneUiCnn scene;
    static void ok(boolean b,String why){if(!b)throw new AssertionError(why);System.out.println("OK  "+why);}
    static Bitmap load(String n)throws Exception{try(DataInputStream in=new DataInputStream(new BufferedInputStream(new FileInputStream(new File(dir,n+".raw"))))){int w=in.readInt(),h=in.readInt();int[] p=new int[w*h];for(int i=0;i<p.length;i++)p[i]=0xff000000|in.readUnsignedByte()<<16|in.readUnsignedByte()<<8|in.readUnsignedByte();return new Bitmap(w,h,p);}}
    static Field f(String n)throws Exception{Field x=HeroInspectorEngine.class.getDeclaredField(n);x.setAccessible(true);return x;}
    static SceneUiCnn.SceneResult sceneOf(String n,String want,float min)throws Exception{
        SceneUiCnn.SceneResult r=scene.analyze(load(n));
        ok(want.equals(r.scene)&&r.sceneConfidence>=min,n+": "+want+" ≥ "+min+" (got "+r.scene+" "+r.sceneConfidence+")");
        return r;
    }
    public static void main(String[] a)throws Exception{
        Context c=new Context(new File(a[0]));scene=SceneUiCnn.get(c);HeroIdCnn hero=HeroIdCnn.get(c);RuTextOcrCnn ocr=RuTextOcrCnn.get(c);dir=new File(a[1]);
        Method locked=HeroInspectorEngine.class.getDeclaredMethod("confirmedLockedBoundary",SceneUiCnn.SceneResult.class,boolean.class);locked.setAccessible(true);
        HeroInspectorEngine probe=new HeroInspectorEngine(scene,hero,ocr,null,null);

        // 1. Кафа (owned, 16:9) — all three stops and the 4th session; 4d1447da was held out of the fine-tune.
        for(String n:new String[]{"kafa_878127de_130","kafa_8ed738e4_119","kafa_a82895dc_001","kafa_4d1447da_053"}){
            SceneUiCnn.SceneResult r=sceneOf(n,"HERO_CARD_STATS",.90f);
            ok(!(Boolean)locked.invoke(probe,r,false),n+": not a locked-roster boundary");
        }
        sceneOf("kafa209_16299962_031","HERO_CARD_STATS",.99f);   // 20:9 Кафа unchanged
        // 2. The real end of the roster (Луи before he was owned, 20:9) still finishes the walk.
        for(String n:new String[]{"louis_locked_16299962_034","louis_locked_ec0ade5c_225"}){
            SceneUiCnn.SceneResult r=sceneOf(n,"HERO_CARD_LOCKED",.90f);
            ok((Boolean)locked.invoke(probe,r,false),n+": confirmed locked boundary");
        }
        // ... and on a 16:9 screen (scan archive 04.12): a first candidate had lowered these to 0.64-0.80.
        for(String n:new String[]{"locked169_scan_171016_nicole","locked169_scan_171016_step32_360"}){
            SceneUiCnn.SceneResult r=sceneOf(n,"HERO_CARD_LOCKED",.90f);
            ok((Boolean)locked.invoke(probe,r,false),n+": 16:9 locked card is still a confirmed boundary");
        }
        // Кафа at 360x640: the held-out stop and an older capture under a banner are never a boundary.
        sceneOf("kafa_scan_4d1447da_060_360","HERO_CARD_STATS",.90f);
        SceneUiCnn.SceneResult k26=scene.analyze(load("kafa_scan_171016_step26_360"));
        ok(!(Boolean)locked.invoke(probe,k26,false),"kafa_scan_171016_step26_360: "+k26.scene+" "+k26.sceneConfidence+" is not a boundary");
        // Known weak LOCKED on Стеллар's skill tab (16:9) stays below the boundary threshold (unchanged by the fix).
        SceneUiCnn.SceneResult st=scene.analyze(load("stellar_skill_122e33c9_042"));
        ok(!(Boolean)locked.invoke(probe,st,false),"stellar_skill_122e33c9_042: weak "+st.scene+" "+st.sceneConfidence+" is never a boundary");

        // 3. a82895dc: the repeated roster tap landed on Марлена's weapon slot; the sword dialog opened a moment later.
        Field gate=f("enteredThroughRoster"),phase=f("subPhase"),retry=f("firstHeroRetryTapped");
        Bitmap card=load("marlena_a82895dc_014"),dialog=load("equip_dialog_a82895dc_015");
        sceneOf("equip_dialog_a82895dc_015","EQUIPMENT_DIALOG",.90f);
        HeroInspectorEngine e=new HeroInspectorEngine(scene,hero,ocr,null,null);
        gate.setBoolean(e,true);phase.set(e,HeroInspectorEngine.HeroSubPhase.SUMMARY_AND_ID);retry.setBoolean(e,true);
        HeroInspectorEngine.PlannedAction p=e.step(card,"a828_014");
        ok(HeroInspectorEngine.ACT_WAIT.equals(p.kind),"card right after the repeated tap: wait one settled frame, no tap on «>» ("+p.kind+" | "+p.decisionReason+")");
        p=e.step(dialog,"a828_015");
        boolean closeX="tap".equals(p.kind)&&p.x0>.80f&&p.y0<.30f;
        ok((closeX||"back".equals(p.kind))&&!p.targetLabel.contains("Экип")&&!p.targetLabel.contains("Замен")&&!p.targetLabel.contains("Удал"),
            "sword dialog: closed with «✕»/«Назад» only ("+p.kind+" "+p.x0+","+p.y0+" «"+p.targetLabel+"»)");
        p=e.step(dialog,"a828_015_again");
        ok("back".equals(p.kind),"still open: system «Назад» (2/2) ("+p.kind+")");
        p=e.step(dialog,"a828_015_third");
        ok(HeroInspectorEngine.ACT_STOP.equals(p.kind),"a dialog that never closes stops, no loop");
        // Without the late-tap flag a stray dialog in this phase is closed as well (was: stop).
        HeroInspectorEngine e2=new HeroInspectorEngine(scene,hero,ocr,null,null);
        gate.setBoolean(e2,true);phase.set(e2,HeroInspectorEngine.HeroSubPhase.SUMMARY_AND_ID);
        p=e2.step(dialog,"a828_015");
        ok(!HeroInspectorEngine.ACT_STOP.equals(p.kind)&&("back".equals(p.kind)||p.y0<.30f),"stray dialog without the flag: closed, not a stop ("+p.kind+")");
        p=e2.step(card,"a828_014_after_close");
        ok(!HeroInspectorEngine.ACT_WAIT.equals(p.kind)||!p.decisionReason.contains("повторного нажатия"),"ordinary card: no extra settle ("+p.kind+" | "+p.decisionReason+")");

        // 4. Гренвальд 878127de: the health popup did not open; after the repeated tap one more settled frame.
        Bitmap gren=load("grenwald_878127de_034");
        HeroInspectorEngine g=new HeroInspectorEngine(scene,hero,ocr,null,null);
        gate.setBoolean(g,true);phase.set(g,HeroInspectorEngine.HeroSubPhase.STAT_POPUPS);
        f("statPopupOpen").setBoolean(g,true);f("statPopupIndex").setInt(g,1);
        f("lastStatTapX").setFloat(g,.3861f);f("lastStatTapY").setFloat(g,.7303f);
        f("curHeroCode").set(g,HeroIdCnn.HERO_CODES[java.util.Arrays.asList(HeroIdCnn.HERO_NAMES_RU).indexOf("Гренвальд")]);
        f("curHeroNameRu").set(g,"Гренвальд");f("curHeroObs").set(g,new JSONObject().put("stat_popups",new JSONObject()));
        String[] want={"wait","wait","tap","wait"};
        for(int i=0;i<4;i++){
            p=g.step(gren,"gren_"+i);
            ok(want[i].equals(p.kind),"Гренвальд popup "+(i+1)+": "+want[i]+" ("+p.kind+" | "+p.decisionReason+")");
        }
        p=g.step(gren,"gren_4");
        ok(!"tap".equals(p.kind),"no third tap (it would close a late popup): "+p.kind);

        // 5. Гренвальд's chart: «opened at the bottom», top reached after 2 swipes although the previous hero
        //    closed it at the bottom -> rewind and read the whole chart top to bottom (was: point re-read).
        Bitmap top=load("grenwald_878127de_033");
        sceneOf("grenwald_878127de_033","HERO_STATS_DIALOG",.90f);
        HeroInspectorEngine ch=new HeroInspectorEngine(scene,hero,ocr,null,null);
        gate.setBoolean(ch,true);phase.set(ch,HeroInspectorEngine.HeroSubPhase.STATS_CHART_SCROLL);
        f("chartScrollDown").setBoolean(ch,false);f("chartScrollCount").setInt(ch,2);f("lastChartClosedAtBottom").set(ch,Boolean.TRUE);
        f("prevChartBottomFp").set(ch,HeroInspectorEngine.computeChartViewportFingerprint(top));
        f("curHeroCode").set(ch,f("curHeroCode").get(g));f("curHeroNameRu").set(ch,"Гренвальд");f("curHeroObs").set(ch,new JSONObject());
        p=ch.step(top,"gren_033");
        ok("swipe".equals(p.kind)&&p.y0>p.y1&&f("chartRewoundFromMiddle").getBoolean(ch)&&f("chartScrollDown").getBoolean(ch),
            "short climb to the top: full top-to-bottom pass ("+p.kind+" | "+p.decisionReason+")");
        // A real bottom-up read (4 swipes, as the 4-page route fixture) still ends at the top without a rewind.
        HeroInspectorEngine full=new HeroInspectorEngine(scene,hero,ocr,null,null);
        gate.setBoolean(full,true);phase.set(full,HeroInspectorEngine.HeroSubPhase.STATS_CHART_SCROLL);
        f("chartScrollDown").setBoolean(full,false);f("chartScrollCount").setInt(full,4);f("lastChartClosedAtBottom").set(full,Boolean.TRUE);
        f("prevChartBottomFp").set(full,HeroInspectorEngine.computeChartViewportFingerprint(top));
        f("curHeroCode").set(full,f("curHeroCode").get(g));f("curHeroNameRu").set(full,"Гренвальд");f("curHeroObs").set(full,new JSONObject());
        p=full.step(top,"gren_033_after_4");
        ok(!f("chartRewoundFromMiddle").getBoolean(full)&&!p.decisionReason.contains("из средней позиции"),
            "4-swipe climb is a complete read, no rewind ("+p.kind+" | "+p.decisionReason+")");
        System.out.println("Live63KafaTest PASS");
    }
}
