package ru.doublejoy.asylumhelper;

import android.graphics.Bitmap;
import android.content.Context;
import java.io.*;
import java.lang.reflect.*;
import org.json.JSONObject;

/** Finding 43 on recorded 14.12 report JPEGs (1.0.63, 720x1280): Шэдоу's «Пробуждение» tab before awakening
 * (Lv.0) is read as HERO_CARD_STATS p<.75; the tab is proven by the active 4th bottom button + the Lv.N panel. */
public class Live64AwakenTest {
    static File dir; static SceneUiCnn scene; static HeroIdCnn hero; static RuTextOcrCnn ocr;
    static void ok(boolean b,String why){if(!b)throw new AssertionError(why);System.out.println("OK  "+why);}
    static Bitmap load(String n)throws Exception{try(DataInputStream in=new DataInputStream(new BufferedInputStream(new FileInputStream(new File(dir,n+".raw"))))){int w=in.readInt(),h=in.readInt();int[] p=new int[w*h];for(int i=0;i<p.length;i++)p[i]=0xff000000|in.readUnsignedByte()<<16|in.readUnsignedByte()<<8|in.readUnsignedByte();return new Bitmap(w,h,p);}}
    static void set(HeroInspectorEngine e,String n,Object v)throws Exception{Field f=HeroInspectorEngine.class.getDeclaredField(n);f.setAccessible(true);f.set(e,v);}
    static HeroInspectorEngine engine(String name,String code,int tab)throws Exception{
        HeroInspectorEngine e=new HeroInspectorEngine(scene,hero,ocr,null,null);
        set(e,"enteredThroughRoster",true);set(e,"curHeroNameRu",name);set(e,"curHeroCode",code);
        set(e,"subPhase",HeroInspectorEngine.HeroSubPhase.HERO_SUBTABS);set(e,"pendingHeroTab",tab);set(e,"subTabCursor",tab);
        set(e,"pendingTabX",.85f);
        set(e,"curHeroObs",new JSONObject().put("name",name));return e;
    }
    public static void main(String[] a)throws Exception{
        Context c=new Context(new File(a[0]));scene=SceneUiCnn.get(c);hero=HeroIdCnn.get(c);ocr=RuTextOcrCnn.get(c);dir=new File(a[1]);
        String[][] runs={{"sh_s1_203_after","sh_s1_204"},{"sh_s2_033_after","sh_s2_034"},{"sh_s3_035_after","sh_s3_036"}};
        // 1. The real failure, preserved: the model never confirms this tab; the pixels do.
        for(String[] r:runs)for(String n:r){
            Bitmap b=load(n);SceneUiCnn.SceneResult s=scene.analyze(b);int[][] t=HeroScreen.tabs(b);
            ok("HERO_CARD_STATS".equals(s.scene)&&s.sceneConfidence<.75f&&s.inputTrace.endsWith("no_agreement"),
                n+": model still reads STATS p="+s.sceneConfidence+" without agreement (unchanged model)");
            ok(t!=null&&t.length==4&&HeroScreen.active(b,t)==3,n+": 4 bottom tabs, the 4th («Пробуждение») is active");
            ok(EquipmentTable.readHeroAwakenLevel(b)==0,n+": awakening panel reads Lv.0");
        }
        for(String n:new String[]{"sh_stats_s3_030","sh_stars_s3_031","sh_skill_s3_035","marlena_stats_s3_007"}){
            Bitmap b=load(n);int[][] t=HeroScreen.tabs(b);
            ok(HeroScreen.active(b,t)!=3&&EquipmentTable.readHeroAwakenLevel(b)<0,n+": other tab active, no awakening panel");
        }
        // 2. Replay of each stop: two independent captures confirm the tab, awaken_level 0, next tab «Характеристики».
        for(String[] r:runs){
            HeroInspectorEngine e=engine("Шэдоу","H13",3);
            HeroInspectorEngine.PlannedAction p=e.step(load(r[0]),r[0]);
            ok("wait".equals(p.kind)&&p.decisionReason.contains("(1/2)"),r[0]+": first proof waits for a second capture ("+p.decisionReason+")");
            p=e.step(load(r[1]),r[1]);
            ok("tap".equals(p.kind)&&"Вкладка «Характеристики»".equals(p.targetLabel),r[1]+": tab confirmed, back to «Характеристики» ("+p.kind+" | "+p.decisionReason+")");
            JSONObject obs=e.currentPartialHeroRecord();
            ok(obs.optInt("awaken_level",-1)==0,r[1]+": awaken_level 0 recorded");
            JSONObject conf=obs.optJSONObject("awaken_tab_confirmation");
            ok(conf!=null&&conf.optInt("matching_observations")==2&&"HERO_CARD_STATS".equals(conf.optString("observed_scene")),r[1]+": confirmation records the real model scene and 2 observations");
        }
        // 3. One capture re-read is not a second observation.
        HeroInspectorEngine e=engine("Шэдоу","H13",3);Bitmap b=load("sh_s3_036");
        HeroInspectorEngine.PlannedAction p=e.step(b,"same");ok("wait".equals(p.kind),"same capture: first proof waits");
        p=e.step(b,"same");ok("wait".equals(p.kind)&&p.decisionReason.contains("независимый"),"same capture again: needs a new independent frame ("+p.decisionReason+")");
        ok(!e.currentPartialHeroRecord().has("awaken_level"),"no awakening data from a single capture");
        // 4. A tap that did not switch the tab (stats tab still open) is never accepted as «Пробуждение».
        e=engine("Шэдоу","H13",3);
        for(int i=0;i<3;i++){p=e.step(load("sh_stats_s3_030"),"stats"+i);
            ok(!"tap".equals(p.kind)||"Вкладка «Пробуждение»".equals(p.targetLabel),"stats tab still open: wait / repeat the same tab tap ("+p.kind+" "+p.targetLabel+")");}
        ok(!e.currentPartialHeroRecord().has("awaken_level")&&!e.currentPartialHeroRecord().has("awaken_tab_confirmation"),"stats tab never supplies awakening data");
        // ... nor while another tab is expected.
        e=engine("Шэдоу","H13",1);p=e.step(load("sh_s3_036"),"x");p=e.step(load("sh_s1_204"),"y");
        ok(!e.currentPartialHeroRecord().has("awaken_tab_confirmation"),"«Звёзды» expected: the awakening proof is not used ("+p.kind+" | "+p.decisionReason+")");
        // 5. Normal awakened hero (Марлена, 16:9, p .97) keeps the model path: accepted at once, Lv.23.
        e=engine("Марлена","H01",3);p=e.step(load("marlena_awaken_s3_006"),"m");
        ok("tap".equals(p.kind)&&"Вкладка «Характеристики»".equals(p.targetLabel)&&e.currentPartialHeroRecord().optInt("awaken_level",-1)==23
            &&!e.currentPartialHeroRecord().has("awaken_tab_confirmation"),"Марлена: confident model scene, awaken_level 23, no extra proof needed");
        System.out.println("PASS live64 awaken: Шэдоу Lv.0 tab confirmed by active button + Lv panel on two captures; negatives keep stopping");
    }
}
