package ru.doublejoy.asylumhelper;

import android.graphics.Bitmap;
import android.content.Context;
import java.io.*;
import java.lang.reflect.*;
import org.json.JSONObject;

/** Report 1.0.72 (phone 720x1560, 17.12): Шэдоу's «Пробуждение» tab before awakening (Lv.0) is read as STATS/AWAKEN
 * p<.55 without scale agreement — below the settle threshold. The narrow gate lets the pixel proof (active 4th button +
 * the Lv.N panel, two independent captures) decide; every other low-confidence frame still waits and stops. */
public class Live72AwakenTest {
    static File dir; static SceneUiCnn scene; static HeroIdCnn hero; static RuTextOcrCnn ocr;
    static void ok(boolean b,String why){if(!b)throw new AssertionError(why);System.out.println("OK  "+why);}
    static Bitmap load(String n)throws Exception{try(DataInputStream in=new DataInputStream(new BufferedInputStream(new FileInputStream(new File(dir,n+".raw"))))){int w=in.readInt(),h=in.readInt();int[] p=new int[w*h];for(int i=0;i<p.length;i++)p[i]=0xff000000|in.readUnsignedByte()<<16|in.readUnsignedByte()<<8|in.readUnsignedByte();return new Bitmap(w,h,p);}}
    static void set(HeroInspectorEngine e,String n,Object v)throws Exception{Field f=HeroInspectorEngine.class.getDeclaredField(n);f.setAccessible(true);f.set(e,v);}
    static HeroInspectorEngine engine(int tab)throws Exception{
        HeroInspectorEngine e=new HeroInspectorEngine(scene,hero,ocr,null,null);
        set(e,"enteredThroughRoster",true);set(e,"curHeroNameRu","Шэдоу");set(e,"curHeroCode","H13");
        set(e,"subPhase",HeroInspectorEngine.HeroSubPhase.HERO_SUBTABS);set(e,"pendingHeroTab",tab);set(e,"subTabCursor",tab);
        set(e,"pendingTabX",.85f);
        set(e,"curHeroObs",new JSONObject().put("name","Шэдоу"));return e;
    }
    public static void main(String[] a)throws Exception{
        Context c=new Context(new File(a[0]));scene=SceneUiCnn.get(c);hero=HeroIdCnn.get(c);ocr=RuTextOcrCnn.get(c);dir=new File(a[1]);
        String[] aw={"sh_phone_1","sh_phone_2"};
        // 1. The real failure, preserved: the model stays below the settle threshold; the pixels prove the tab.
        for(String n:aw){
            Bitmap b=load(n);SceneUiCnn.SceneResult s=scene.analyze(b);int[][] t=HeroScreen.tabs(b);
            ok(("HERO_CARD_STATS".equals(s.scene)||"HERO_CARD_AWAKEN".equals(s.scene))&&s.sceneConfidence<.75f&&s.inputTrace.endsWith("no_agreement"),
                n+": model unsure "+s.scene+" p="+s.sceneConfidence+" ("+s.inputTrace+")");
            ok(t!=null&&t.length==4&&HeroScreen.active(b,t)==3,n+": 4 bottom tabs, the 4th («Пробуждение») is active");
            ok(EquipmentTable.readHeroAwakenLevel(b)==0,n+": awakening panel reads Lv.0");
        }
        for(String n:new String[]{"sh_phone_stats","sh_phone_stars","sh_phone_skill"}){
            Bitmap b=load(n);int[][] t=HeroScreen.tabs(b);
            ok(HeroScreen.active(b,t)!=3&&EquipmentTable.readHeroAwakenLevel(b)<0,n+": other tab active, no awakening panel");
        }
        // 2. Replay of the stop: two independent captures confirm the tab, awaken_level 0, next tab «Характеристики».
        HeroInspectorEngine e=engine(3);
        HeroInspectorEngine.PlannedAction p=e.step(load(aw[0]),aw[0]);
        ok("wait".equals(p.kind)&&p.decisionReason.contains("(1/2)"),aw[0]+": first proof waits for a second capture ("+p.decisionReason+")");
        p=e.step(load(aw[1]),aw[1]);
        ok("tap".equals(p.kind)&&"Вкладка «Характеристики»".equals(p.targetLabel),aw[1]+": tab confirmed, back to «Характеристики» ("+p.kind+" | "+p.decisionReason+")");
        JSONObject obs=e.currentPartialHeroRecord();
        ok(obs.optInt("awaken_level",-1)==0,"awaken_level 0 recorded");
        JSONObject conf=obs.optJSONObject("awaken_tab_confirmation");
        ok(conf!=null&&conf.optInt("matching_observations")==2,"confirmation records 2 observations "+conf);
        // 3. One capture re-read is not a second observation.
        e=engine(3);Bitmap b=load(aw[1]);
        p=e.step(b,"same");ok("wait".equals(p.kind),"same capture: first proof waits");
        p=e.step(b,"same");ok("wait".equals(p.kind)&&p.decisionReason.contains("независимый"),"same capture again: needs a new independent frame ("+p.decisionReason+")");
        ok(!e.currentPartialHeroRecord().has("awaken_level"),"no awakening data from a single capture");
        // 4. The gate is only for the expected «Пробуждение» tab: with «Звёзды» expected the same frames still settle and stop.
        e=engine(1);String last="";
        for(int i=0;i<6&&!"stop".equals(p.kind);i++){p=e.step(load(aw[i%2]),"x"+i);last=p.kind+" | "+p.decisionReason;}
        ok("stop".equals(p.kind)&&!e.currentPartialHeroRecord().has("awaken_tab_confirmation")&&!e.currentPartialHeroRecord().has("awaken_level"),
            "«Звёзды» expected: low-confidence frames still stop, no awakening data ("+last+")");
        System.out.println("PASS live72 awaken: phone Шэдоу Lv.0 tab (p<.55) confirmed by active button + Lv panel on two captures; other tabs keep stopping");
    }
}
