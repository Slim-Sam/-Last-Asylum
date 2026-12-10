package ru.doublejoy.asylumhelper;
import android.content.Context;
import android.graphics.Bitmap;
import java.io.*;
import java.lang.reflect.*;
import java.util.*;
import org.json.*;

/** Partial route replay of original 640px report JPEGs, not native device captures. */
public class Griffith54RecoveryTest {
    static SceneUiCnn scene; static HeroIdCnn hero; static RuTextOcrCnn ocr; static File dir;
    static void ok(boolean x,String why){if(!x)throw new AssertionError(why);}
    static void set(Object o,String n,Object v)throws Exception{Field f=o.getClass().getDeclaredField(n);f.setAccessible(true);f.set(o,v);}
    static Bitmap load(String n)throws Exception{try(DataInputStream in=new DataInputStream(new FileInputStream(new File(dir,n+".raw")))){int w=in.readInt(),h=in.readInt();int[] p=new int[w*h];for(int i=0;i<p.length;i++)p[i]=0xff000000|in.readUnsignedByte()<<16|in.readUnsignedByte()<<8|in.readUnsignedByte();return new Bitmap(w,h,p);}}
    static HeroInspectorEngine engine()throws Exception{
        HeroInspectorEngine e=new HeroInspectorEngine(scene,hero,ocr,null,null);
        set(e,"enteredThroughRoster",true);set(e,"curHeroNameRu","Гриффит");set(e,"curHeroCode","H15");
        set(e,"subPhase",HeroInspectorEngine.HeroSubPhase.HERO_SUBTABS);set(e,"pendingHeroTab",2);
        JSONObject stats=new JSONObject();for(String k:new String[]{"attack","health","defense","leadership"})stats.put(k,new JSONObject().put("total",100).put("bonus_sum",100));
        set(e,"curHeroObs",new JSONObject().put("stat_popups",stats));return e;
    }
    static void empty(HeroInspectorEngine e,HeroInspectorEngine.PlannedAction p){ok(p.completedHeroRecord==null&&!e.currentPartialHeroRecord().has("skills"),"No completion or skill write: "+p.decisionReason);}
    static HeroInspectorEngine.PlannedAction analyzed(HeroInspectorEngine e,Bitmap b,SceneUiCnn.SceneResult r,String src)throws Exception{
        Method m=HeroInspectorEngine.class.getDeclaredMethod("stepAnalyzed",Bitmap.class,SceneUiCnn.SceneResult.class,String.class);m.setAccessible(true);return (HeroInspectorEngine.PlannedAction)m.invoke(e,b,r,src);
    }
    static SceneUiCnn.SceneResult altered(SceneUiCnn.SceneResult r,String trace,float[] flags,boolean err,boolean helper,Map<String,List<SceneUiCnn.UiBox>> boxes){
        return new SceneUiCnn.SceneResult(r.sceneIdx,r.scene,r.sceneConfidence,r.runnerUpConfidence,r.sceneProbs,flags,err,helper,boxes,trace,false);
    }
    public static void main(String[] args)throws Exception{
        Context c=new Context(new File(args[0]));scene=SceneUiCnn.get(c);hero=HeroIdCnn.get(c);ocr=RuTextOcrCnn.get(c);dir=new File(args[1]);
        for(String id:new String[]{"f1eb","041e","f22f"}){
            Bitmap first=load(id+"_after"), second=load(id+"_stop");
            HeroInspectorEngine e=engine();set(e,"pendingHeroTab",1);
            HeroInspectorEngine.PlannedAction stars=e.step(load(id+"_stars"),id+":stars");empty(e,stars);
            ok(stars.kind.equals("tap")&&stars.targetLabel.contains("Навык"),"Actual STARS dispatches SKILL: "+stars.decisionReason);
            SceneUiCnn.SceneResult r=scene.analyze(first),r2=scene.analyze(second);
            System.out.println(id+" first "+r.inputTrace+" second "+r2.inputTrace);
            ok(r.sceneConfidence<.55f && r.inputTrace.endsWith("no_agreement"),"Original model still reports uncertainty");
            ok("3:1/30:5:5:5:1".equals(EquipmentTable.strictSkillEvidenceKey(first,ocr,"Гриффит")),"Strict evidence on original JPEG");
            HeroInspectorEngine.PlannedAction p=e.step(first,id+":after");empty(e,p);ok(p.kind.equals("wait"),"First fresh proof waits: "+p.decisionReason);
            p=e.step(second,id+":stop");
            System.out.println(id+" action="+p.kind+" target="+p.targetLabel+" reason="+p.decisionReason);
            ok(p.kind.equals("tap")&&p.targetLabel.contains("Характеристики"),"Second fresh proof should safely advance: "+p.decisionReason);
            ok(!r2.isTapInsideDangerZone(p.x0,p.y0)&&!(p.x0>=.16f&&p.x0<=.84f&&p.y0>=.815f&&p.y0<=.895f),"Danger checks remain in force");
            ok(p.completedHeroRecord==null&&!e.currentPartialHeroRecord().optBoolean("inspection_complete"),"No invented full route");
            JSONObject sk=e.currentPartialHeroRecord().getJSONObject("skills");ok(sk.getJSONArray("levels").toString().equals("[5,5,5,1,1]")&&sk.getInt("max_level")==30,"Expected skill levels");
            ok(e.currentPartialHeroRecord().getJSONObject("skill_tab_confirmation").getInt("matching_observations")==2,"Two-frame audit");
            // Counterfactual continuation: this is the earlier STATS screenshot,
            // not an observed post-tap frame. Preceding hero details are simulated.
            Bitmap stats=load(id+"_stats_before");SceneUiCnn.SceneResult rs=scene.analyze(stats);
            set(e,"curHeroAllEquipSlotsVerified",true); // Synthetic prerequisite, not observed gear.
            p=e.step(stats,id+":simulated_return_stats");
            ok(p.kind.equals("tap")&&p.targetLabel.contains("следующего героя"),"On a confirmed stats screen proceed to next hero: "+p.decisionReason);
            ok(p.completedHeroRecord!=null&&p.completedHeroRecord.optBoolean("inspection_complete"),"Simulated record completes only after stats return");
            ok(!rs.isTapInsideDangerZone(p.x0,p.y0),"Next arrow must also pass danger veto");
        }
        Bitmap b=load("f1eb_after");SceneUiCnn.SceneResult r=scene.analyze(b);
        HeroInspectorEngine e=engine();HeroInspectorEngine.PlannedAction p=e.step(b,"same");empty(e,p);
        for(int i=0;i<4;i++){p=e.step(b,"same");empty(e,p);ok(p.kind.equals(i==3?"stop":"wait"),"Reused source bounded and cannot confirm");}
        // An intervening overlay invalidates the first proof; two later fresh
        // captures must establish it again. Replayed JPEGs, simulated sources.
        e=engine();p=e.step(b,"before_veto");empty(e,p);
        float[] blockedFlags=r.flagProbs.clone();blockedFlags[0]=.8f;
        p=analyzed(e,b,altered(r,r.inputTrace,blockedFlags,false,false,r.boxesByClass),"overlay_between");empty(e,p);ok(!p.kind.equals("tap"),"Overlay blocks the second observation");
        p=e.step(load("f1eb_stop"),"after_veto_1");empty(e,p);ok(p.kind.equals("wait"),"Overlay breaks evidence continuity");
        p=e.step(b,"after_veto_2");ok(p.kind.equals("tap")&&p.targetLabel.contains("Характеристики"),"Two fresh proofs required after veto");
        for(String state:new String[]{"no_stats","wrong_hero","no_code","not_roster","returning","wrong_pending","no_source"}){
            e=engine();if(state.equals("no_stats"))set(e,"curHeroObs",new JSONObject());if(state.equals("wrong_hero"))set(e,"curHeroNameRu","Люциус");if(state.equals("no_code"))set(e,"curHeroCode",null);if(state.equals("not_roster"))set(e,"enteredThroughRoster",false);if(state.equals("returning"))set(e,"returningToWorld",true);if(state.equals("wrong_pending"))set(e,"pendingHeroTab",1);
            p=e.step(b,state.equals("no_source")?null:state);empty(e,p);ok(p.kind.equals("wait")||p.kind.equals("stop"),"No tap without prerequisite: "+state);
        }
        for(String name:new String[]{"f1eb_stars","error_1019","marlena_awaken_banner","lucius_skill_a"}){
            e=engine();Bitmap neg=load(name);for(int i=0;i<5;i++){p=e.step(neg,name+i);empty(e,p);ok(p.kind.equals("wait")||p.kind.equals("stop"),"Negative cannot tap: "+name);if(p.kind.equals("stop"))break;}
        }
        for(int veto=0;veto<5;veto++){
            float[] flags=r.flagProbs.clone();if(veto<3)flags[veto]=.8f;
            SceneUiCnn.SceneResult bad=altered(r,r.inputTrace,flags,veto==3,veto==4,r.boxesByClass);
            e=engine();p=analyzed(e,b,bad,"veto");empty(e,p);ok(!p.kind.equals("tap"),"Error/overlay veto "+veto);
        }
        for(String trace:new String[]{"96x128:HERO_CARD_STARS@0.4;144x192:EQUIPMENT_DIALOG@0.8;192x256:HERO_CARD_SKILL@0.7;no_agreement","96x128:HERO_CARD_STARS@0.4;144x192:HERO_CARD_LOCKED@0.8;192x256:HERO_CARD_SKILL@0.7;no_agreement","96x128:HERO_CARD_STARS@0.4;144x192:HERO_CARD_SKILL@0.8;192x256:UNKNOWN@0.7;no_agreement","96x128:HERO_CARD_STARS@0.4;144x192:HERO_CARD_SKILL@NaN;192x256:HERO_CARD_SKILL@0.7;no_agreement"}){
            e=engine();SceneUiCnn.SceneResult bad=altered(r,trace,r.flagProbs,false,false,r.boxesByClass);for(int i=0;i<4;i++){p=analyzed(e,b,bad,"conflict"+i);empty(e,p);ok(p.kind.equals(i==3?"stop":"wait"),"Unsafe resolution conflict cannot bypass gate");}
        }
        e=engine();p=e.step(b,"danger1");empty(e,p);Map<String,List<SceneUiCnn.UiBox>> boxes=new HashMap<String,List<SceneUiCnn.UiBox>>(r.boxesByClass);boxes.put("danger_bottom_spend_btn",Arrays.asList(new SceneUiCnn.UiBox("danger_bottom_spend_btn",.99f,0f,.94f,1f,.99f)));p=analyzed(e,b,altered(r,r.inputTrace,r.flagProbs,false,false,boxes),"danger2");ok(p.kind.equals("stop")&&p.decisionReason.contains("ВЕТО"),"Danger veto after two proofs");
        System.out.println("PASS Griffith54: three recorded partial routes, distinct sources, identity/evidence, conflicts, overlays, safety veto; no device claim");
    }
}
