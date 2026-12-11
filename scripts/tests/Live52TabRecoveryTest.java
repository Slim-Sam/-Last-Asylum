package ru.doublejoy.asylumhelper;

import android.graphics.Bitmap;
import android.content.Context;
import java.io.*;
import java.lang.reflect.*;
import java.util.*;
import org.json.*;

/** Recorded report JPEGs are not native720 captures. Native audit replay below
 * validates the missing-slot decision only, never recreates RGB or accepts levels.
 */
public class Live52TabRecoveryTest {
    static SceneUiCnn scene;static HeroIdCnn hero;static RuTextOcrCnn ocr;
    static void ok(boolean b,String reason){if(!b)throw new AssertionError(reason);}
    static void set(HeroInspectorEngine e,String n,Object v)throws Exception{Field f=HeroInspectorEngine.class.getDeclaredField(n);f.setAccessible(true);f.set(e,v);}
    static Bitmap load(File f)throws Exception{try(DataInputStream in=new DataInputStream(new FileInputStream(f))){int w=in.readInt(),h=in.readInt();int[] p=new int[w*h];for(int i=0;i<p.length;i++)p[i]=0xff000000|in.readUnsignedByte()<<16|in.readUnsignedByte()<<8|in.readUnsignedByte();return new Bitmap(w,h,p);}}
    static HeroInspectorEngine engine(String name,String code,int tab)throws Exception{
        HeroInspectorEngine e=new HeroInspectorEngine(scene,hero,ocr,null,null);
        set(e,"enteredThroughRoster",true);set(e,"curHeroNameRu",name);set(e,"curHeroCode",code);
        set(e,"subPhase",HeroInspectorEngine.HeroSubPhase.HERO_SUBTABS);set(e,"pendingHeroTab",tab);
        JSONObject stats=new JSONObject();for(String k:new String[]{"attack","health","defense","leadership"})stats.put(k,new JSONObject().put("total",100).put("bonus_sum",100));
        set(e,"curHeroObs",new JSONObject().put("stat_popups",stats));return e;
    }
    static HeroInspectorEngine.PlannedAction analyzed(HeroInspectorEngine e,Bitmap b,SceneUiCnn.SceneResult r,String source)throws Exception{
        Method m=HeroInspectorEngine.class.getDeclaredMethod("stepAnalyzed",Bitmap.class,SceneUiCnn.SceneResult.class,String.class);m.setAccessible(true);
        return (HeroInspectorEngine.PlannedAction)m.invoke(e,b,r,source);
    }
    static SceneUiCnn.SceneResult awaken(){return new SceneUiCnn.SceneResult(8,"HERO_CARD_AWAKEN",.55684876f,.1f,new float[13],new float[6],false,false,new HashMap<String,List<SceneUiCnn.UiBox>>());}
    public static void main(String[] args)throws Exception{
        Context c=new Context(new File(args[0]));scene=SceneUiCnn.get(c);hero=HeroIdCnn.get(c);ocr=RuTextOcrCnn.get(c);File dir=new File(args[1]);
        JSONObject audit=new JSONObject(new String(java.nio.file.Files.readAllBytes(new File(dir,"lucius_native_audit.json").toPath()),"UTF-8"));
        ok(audit.getJSONArray("badges").getJSONObject(3).getInt("strict_value")==-1,"Native fourth badge really rejected");
        // 1.0.59: the rejected fourth badge no longer matters; skill 4 is selected and read
        // from its own description like every other skill.
        for(String name:new String[]{"lucius_skill_a","lucius_skill_b","lucius_skill_a_720","lucius_skill_b_720"}){
            Bitmap b=load(new File(dir,name+".raw"));SceneUiCnn.SceneResult r=scene.analyze(b);
            ok(r.inputTrace.contains("no_agreement")&&r.sceneConfidence>=.55f&&r.sceneConfidence<.75f,"Preserve real low-confidence CNN/no-agreement, not a fake scene score");
            // JPEG compression happens to clean the badge: the old strict optical
            // path already works on these derivatives. Do NOT call this native repro.
            ok(EquipmentTable.strictSkillEvidenceKey(b,ocr,"Люциус")!=null,"Derivative strict proof readable");
            HeroInspectorEngine e=engine("Люциус","H14",2);
            int[] sel=EquipmentTable.readSelectedSkillLevel(b,null);
            ok(sel!=null&&sel[0]==0&&sel[1]==11&&sel[2]==30,"Selected skill 1 description Lv.11/30");
            HeroInspectorEngine.PlannedAction a=e.step(b,"capture-a");ok(a.kind.equals("wait"),"First optical proof waits");
            a=e.step(b,"capture-b");ok(a.kind.equals("wait")&&e.currentPartialHeroRecord().has("skill_tab_confirmation"),"Two optical reads confirm the tab: "+a.decisionReason);
            a=e.step(b,"capture-c");ok(a.kind.equals("tap")&&a.targetLabel.equals("Значок навыка 2"),"Skill 1 confirmed from its description, select skill 2: "+a.decisionReason);
            ok(a.completedHeroRecord==null&&!e.currentPartialHeroRecord().has("skills"),"No skills before every skill is read");
        }
        Bitmap banner=load(new File(dir,"marlena_awaken_banner.raw"));
        ok(RuTextOcrCnn.hasScrollingTopBanner(banner),"Actual52 banner is detected optically, not injected");
        HeroInspectorEngine e=engine("Марлена","H01",3);HeroInspectorEngine.PlannedAction p=null;
        // After 1.0.59 (11.12): a scrolling banner gets its own slower budget (30 x 1 s), still bounded.
        for(int i=0;i<=HeroInspectorEngine.MAX_BANNER_WAITS;i++){
            p=analyzed(e,banner,awaken(),"banner:"+i);
            ok(p.kind.equals(i<HeroInspectorEngine.MAX_BANNER_WAITS?"wait":"stop")&&p.completedHeroRecord==null,"Banner budget is independent of tab-confidence retries, no gestures");
            ok(!e.currentPartialHeroRecord().has("awaken_level"),"Covered tab never supplies awakening data");
        }
        e=engine("Марлена","H01",3);ok(analyzed(e,banner,awaken(),"banner:first").kind.equals("wait"),"Transient banner waits");
        Bitmap clean=load(new File(dir,"marlena_awaken_clean.raw"));
        SceneUiCnn.SceneResult cleanScene=scene.analyze(clean);
        ok(cleanScene.scene.equals("HERO_CARD_AWAKEN")&&cleanScene.sceneConfidence>=.75f,"Real clean awakening scene confirms without fabricated confidence");
        p=analyzed(e,clean,cleanScene,"banner:gone");ok(p.kind.equals("tap")&&e.currentPartialHeroRecord().optInt("awaken_level",-1)==21,"After banner disappears, normal high-confidence awaken route resumes: "+p.decisionReason);
        Bitmap modal=load(new File(dir,"error_1019.raw"));e=engine("Люциус","H14",2);p=e.step(modal,"real1019");
        ok(p.kind.equals("stop")&&p.completedHeroRecord==null&&!e.currentPartialHeroRecord().has("skills"),"Real1019 remains blocking before any recovery");
        System.out.println("PASS live52 tabs: native audit target replay (not RGB), real JPEG derivatives/actual models, bounded optical banner wait, clean recovery, real1019 STOP");
    }
}
